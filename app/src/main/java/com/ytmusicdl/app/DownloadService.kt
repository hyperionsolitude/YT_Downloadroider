package com.ytmusicdl.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Foreground service that downloads the selected tracks, embeds metadata and cover art,
 * and publishes the finished files into Music/YtMusicDL via MediaStore.
 */
class DownloadService : Service() {
    enum class Status { QUEUED, RUNNING, DONE, FAILED, UNAVAILABLE, PAUSED, CANCELED }

    @androidx.compose.runtime.Immutable
    data class ItemProgress(
        val status: Status,
        val progress: Float = 0f,
        val message: String? = null,
        val mode: DownloadMode = DownloadMode.AUDIO,
        val bytesPerSecond: Long = 0L,
    )

    @androidx.compose.runtime.Immutable
    data class UiState(
        val running: Boolean = false,
        val paused: Boolean = false,
        val total: Int = 0,
        val finished: Int = 0,
        val current: String? = null,
        val items: Map<String, ItemProgress> = emptyMap(),
        /** Session start used for the remaining-time estimate. */
        val startedAt: Long = 0L,
        val finishedAtStart: Int = 0,
    )

    companion object {
        private const val TAG = "DownloadService"
        const val ACTION_START = "com.ytmusicdl.app.action.START_DOWNLOADS"
        const val ACTION_PAUSE = "com.ytmusicdl.app.action.PAUSE_DOWNLOADS"
        const val ACTION_RESUME = "com.ytmusicdl.app.action.RESUME_DOWNLOADS"
        const val ACTION_STOP = "com.ytmusicdl.app.action.STOP_DOWNLOADS"
        const val EXTRA_TRACKS = "extra_tracks"
        const val EXTRA_PLAYLIST_NAME = "extra_playlist_name"
        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_VIDEO_QUALITY = "extra_video_quality"

        private const val CHANNEL_ID = "downloads_progress"
        private const val NOTIFICATION_ID = 42
        private const val MAX_ATTEMPTS = 3

        // Binder transactions are capped at ~1MB; very large playlists fall back
        // to the in-process lastTracks copy instead of passing tracks in the intent.
        private const val MAX_INTENT_TRACKS_CHARS = 400_000
        private const val STALE_CACHE_MAX_AGE_MS = 24L * 60 * 60 * 1000

        private val _state = MutableStateFlow(UiState())
        val state: StateFlow<UiState> = _state.asStateFlow()

        @Volatile private var lastTracks: List<Track> = emptyList()

        @Volatile private var lastPlaylistName: String? = null

        @Volatile private var lastMode: DownloadMode = DownloadMode.AUDIO

        @Volatile private var lastVideoQuality: String? = null

        @Volatile private var restoredOnly = false

        /** Set between start() and the service accepting ACTION_START. */
        @Volatile private var startRequested = false

        /** Restores a persisted queue as paused; returns it so the UI can show it too. */
        fun restore(context: Context): DownloadQueueStore.Snapshot? {
            if (_state.value.running || startRequested) return null
            val snapshot = DownloadQueueStore.load(context) ?: return null
            // A queue or download request may have arrived while the file was read.
            if (_state.value.running || startRequested) return null
            lastTracks = snapshot.tracks
            lastPlaylistName = snapshot.playlistName
            lastMode = snapshot.mode
            lastVideoQuality = snapshot.videoQuality
            restoredOnly = true
            _state.value =
                UiState(
                    running = true,
                    paused = true,
                    total = snapshot.tracks.size,
                    finished =
                        snapshot.items.values.count {
                            it.status in setOf("DONE", "FAILED", "UNAVAILABLE", "CANCELED")
                        },
                    items =
                        snapshot.items
                            .mapNotNull { (id, item) ->
                                val status =
                                    runCatching { Status.valueOf(item.status) }.getOrNull()
                                        ?: return@mapNotNull null
                                // Nothing is executing after a process kill.
                                val restored =
                                    if (status == Status.RUNNING || status == Status.QUEUED) {
                                        Status.PAUSED
                                    } else {
                                        status
                                    }
                                id to ItemProgress(restored, item.progress, item.message, snapshot.mode)
                            }.toMap(),
                )
            return snapshot
        }

        /** True when the paused queue exists only in memory (no service running). */
        fun isRestoredOnly(): Boolean = restoredOnly

        /** Drops a restored queue without starting the service. */
        fun clearRestored(context: Context) {
            if (!restoredOnly) return
            restoredOnly = false
            DownloadQueueStore.clear(context)
            _state.value = UiState()
        }

        fun start(
            context: Context,
            tracks: List<Track>,
            playlistName: String? = null,
            mode: DownloadMode = DownloadMode.AUDIO,
            videoQuality: String? = null,
        ) {
            if (tracks.isEmpty()) return
            restoredOnly = false
            startRequested = true
            lastTracks = tracks
            lastPlaylistName = playlistName
            lastMode = mode
            lastVideoQuality = videoQuality
            val encoded = encodeTracks(tracks)
            val intent =
                Intent(context, DownloadService::class.java).apply {
                    action = ACTION_START
                    if (encoded.length <= MAX_INTENT_TRACKS_CHARS) putExtra(EXTRA_TRACKS, encoded)
                    putExtra(EXTRA_PLAYLIST_NAME, playlistName)
                    putExtra(EXTRA_MODE, mode.name)
                    putExtra(EXTRA_VIDEO_QUALITY, videoQuality)
                }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pause(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DownloadService::class.java).apply { action = ACTION_PAUSE },
            )
        }

        fun resume(context: Context) {
            val encoded = encodeTracks(lastTracks)
            val intent =
                Intent(context, DownloadService::class.java).apply {
                    action = ACTION_RESUME
                    if (encoded.length <= MAX_INTENT_TRACKS_CHARS) putExtra(EXTRA_TRACKS, encoded)
                    putExtra(EXTRA_PLAYLIST_NAME, lastPlaylistName)
                    putExtra(EXTRA_MODE, lastMode.name)
                    putExtra(EXTRA_VIDEO_QUALITY, lastVideoQuality)
                }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DownloadService::class.java).apply { action = ACTION_STOP },
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null

    @Volatile private var lastNotificationAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundActive = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        // Notification channels exist at minSdk (26), so no version guard is needed.
        // Remove legacy channel from pre-lockscreen-visible builds.
        runCatching { manager.deleteNotificationChannel("downloads") }
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }

    @Volatile private var pausedByUser = false

    @Volatile private var stoppedByUser = false
    private var activeTracks: List<Track> = emptyList()

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val action = intent?.action
        if (!isKnownAction(action)) {
            if (!foregroundActive) ensureForeground()
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }
        val state = _state.value
        // A stale notification action or a fast double tap must not restart a
        // finished queue, cancel an active one, or leave an unpromoted service.
        val stale =
            when (action) {
                ACTION_START -> state.running
                ACTION_RESUME -> !(state.running && state.paused)
                ACTION_PAUSE -> !state.running || state.paused
                ACTION_STOP -> !state.running
                else -> false
            }
        if (stale) {
            if (action == ACTION_START) startRequested = false
            if (!foregroundActive) {
                // Started via startForegroundService: promote briefly so Android
                // never raises ForegroundServiceDidNotStartInTimeException.
                ensureForeground()
                stopForegroundAndSelf()
            }
            return START_NOT_STICKY
        }
        ensureForeground()
        when (action) {
            ACTION_START -> startQueue(intent, resume = false)
            ACTION_RESUME -> startQueue(intent, resume = true)
            ACTION_PAUSE -> pauseQueue()
            ACTION_STOP -> stopQueue()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("InlinedApi")
    private fun startQueue(
        intent: Intent,
        resume: Boolean,
    ) {
        // lastTracks is the in-process fallback for oversized or missing extras.
        val tracks = decodeTracks(intent.getStringExtra(EXTRA_TRACKS)).ifEmpty { lastTracks }
        if (tracks.isEmpty()) {
            startRequested = false
            _state.update { it.copy(running = false, paused = false, current = null) }
            releaseWakeLock()
            stopForegroundAndSelf()
            return
        }
        val playlistName = intent.getStringExtra(EXTRA_PLAYLIST_NAME) ?: if (resume) lastPlaylistName else null
        val mode =
            runCatching { DownloadMode.valueOf(intent.getStringExtra(EXTRA_MODE).orEmpty()) }
                .getOrElse { if (resume) lastMode else DownloadMode.AUDIO }
        val videoQuality = intent.getStringExtra(EXTRA_VIDEO_QUALITY) ?: if (resume) lastVideoQuality else null

        activeTracks = tracks
        lastTracks = tracks
        lastPlaylistName = playlistName
        lastMode = mode
        lastVideoQuality = videoQuality
        restoredOnly = false
        startRequested = false
        pausedByUser = false
        stoppedByUser = false
        if (!resume) {
            // Fresh start: clear any stale partial temp files for these tracks.
            cleanupStaleCacheFiles()
            cleanupTempFiles(tracks)
        }
        // Mark the queue accepted synchronously so a double tap cannot launch it twice
        // while the initial destination scan is still running.
        _state.update { current ->
            if (resume) {
                current.copy(running = true, paused = false, current = null)
            } else {
                UiState(running = true, paused = false, total = tracks.size)
            }
        }

        acquireWakeLock()
        enterForeground(
            text =
                if (resume) {
                    getString(R.string.notification_resuming)
                } else {
                    resources.getQuantityString(R.plurals.notification_preparing, tracks.size, tracks.size)
                },
            progress = 0,
            indeterminate = true,
            ongoing = true,
        )

        worker?.cancel()
        // Drop any in-flight requests so the cancelled queue lets go quickly.
        runCatching { MusicExtractor.http.dispatcher.cancelAll() }

        if (DownloadSettings.wifiOnly(this) && !isOnUnmeteredNetwork()) {
            val items =
                tracks.associate { track ->
                    val prev = _state.value.items[track.videoId]
                    track.videoId to
                        ItemProgress(
                            status = Status.PAUSED,
                            progress = if (resume) prev?.progress ?: 0f else 0f,
                            mode = mode,
                        )
                }
            _state.value = UiState(running = true, paused = true, total = tracks.size, items = items)
            persistQueue()
            releaseWakeLock()
            publishNotification(
                text = getString(R.string.notification_waiting_wifi),
                progress = 0,
                indeterminate = true,
                ongoing = false,
                force = true,
            )
            return
        }

        val previous = worker
        worker =
            scope.launch {
                // Resume right after pause: let the cancelled queue finish touching
                // temp files before the new one starts on the same paths.
                previous?.join()
                runQueue(tracks, playlistName, mode, videoQuality, resume)
            }
    }

    private fun pauseQueue() {
        if (!_state.value.running) {
            // Stale notification action: we were promoted in onStartCommand.
            stopForegroundAndSelf()
            return
        }
        if (_state.value.paused) return
        pausedByUser = true
        worker?.cancel()
        runCatching { MusicExtractor.http.dispatcher.cancelAll() }
        _state.update { state ->
            state.copy(
                running = true,
                paused = true,
                current = null,
                items =
                    state.items.mapValues { (_, item) ->
                        if (item.status == Status.RUNNING || item.status == Status.QUEUED) {
                            item.copy(status = Status.PAUSED, message = getString(R.string.status_paused))
                        } else {
                            item
                        }
                    },
            )
        }
        releaseWakeLock()
        val failed =
            _state.value.items.values
                .count { it.status == Status.FAILED }
        val pausedText =
            if (failed > 0) {
                getString(
                    R.string.notification_paused_failed,
                    _state.value.finished,
                    _state.value.total,
                    failed,
                )
            } else {
                getString(R.string.notification_paused, _state.value.finished, _state.value.total)
            }
        publishNotification(
            text = pausedText,
            progress = overallPercent(_state.value.total),
            indeterminate = false,
            ongoing = false,
            force = true,
        )
        persistQueue()
    }

    private fun stopQueue() {
        val tracks = activeTracks.ifEmpty { lastTracks }
        if (!_state.value.running && tracks.isEmpty()) {
            stopForegroundAndSelf()
            return
        }
        stoppedByUser = true
        restoredOnly = false
        DownloadQueueStore.clear(this)
        worker?.cancel()
        runCatching { MusicExtractor.http.dispatcher.cancelAll() }
        cleanupTempFiles(tracks)
        _state.update { state ->
            state.copy(
                running = false,
                paused = false,
                current = null,
                items =
                    state.items.mapValues { (_, item) ->
                        if (item.status == Status.RUNNING || item.status == Status.QUEUED || item.status == Status.PAUSED) {
                            item.copy(status = Status.CANCELED, message = getString(R.string.status_stopped), progress = 0f)
                        } else {
                            item
                        }
                    },
            )
        }
        publishNotification(
            text = getString(R.string.notification_stopped, _state.value.finished, _state.value.total),
            progress = overallPercent(_state.value.total),
            indeterminate = false,
            ongoing = false,
            force = true,
        )
        releaseWakeLock()
        stopForegroundAndSelf()
    }

    /**
     * Android 15+ caps dataSync foreground services at 6 hours per day. Pause the
     * queue gracefully instead of letting the system crash the app; the user can
     * resume later.
     */
    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        Log.w(TAG, "Foreground service timeout (type=$fgsType); pausing queue")
        pausedByUser = true
        worker?.cancel()
        runCatching { MusicExtractor.http.dispatcher.cancelAll() }
        _state.update { state ->
            state.copy(
                running = true,
                paused = true,
                current = null,
                items =
                    state.items.mapValues { (_, item) ->
                        if (item.status == Status.RUNNING || item.status == Status.QUEUED) {
                            item.copy(status = Status.PAUSED, message = getString(R.string.status_paused))
                        } else {
                            item
                        }
                    },
            )
        }
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregroundActive = false
        publishNotification(
            text = getString(R.string.notification_timeout),
            progress = overallPercent(_state.value.total),
            indeterminate = false,
            ongoing = false,
            force = true,
        )
        persistQueue()
        stopSelf(startId)
    }

    private fun cleanupTempFiles(tracks: List<Track>) {
        val ids = tracks.map { it.videoId }.toHashSet()
        if (ids.isEmpty()) return
        cacheDir.listFiles()?.forEach { file ->
            val name = file.name
            val owned =
                ids.any { id ->
                    name.startsWith("raw_$id.") ||
                        name.startsWith("raw_audio_$id.") ||
                        name.startsWith("muxed_$id.") ||
                        name.startsWith("tagged_$id.") ||
                        name.startsWith("cover_$id.") ||
                        name == "$id.parts"
                }
            if (owned) {
                runCatching { if (file.isDirectory) file.deleteRecursively() else file.delete() }
            }
        }
    }

    /** Removes old orphaned temp files left behind by crashes/kills. */
    private fun cleanupStaleCacheFiles(maxAgeMs: Long = STALE_CACHE_MAX_AGE_MS) {
        val now = System.currentTimeMillis()
        cacheDir.listFiles()?.forEach { file ->
            val name = file.name
            val ownedPrefix =
                name.startsWith("raw_") ||
                    name.startsWith("muxed_") ||
                    name.startsWith("tagged_") ||
                    name.startsWith("cover_")
            if (!ownedPrefix) return@forEach
            val mtime = file.lastModified()
            if (mtime <= 0L) return@forEach
            if (now - mtime > maxAgeMs) {
                runCatching { if (file.isDirectory) file.deleteRecursively() else file.delete() }
            }
        }
    }

    private fun isOnUnmeteredNetwork(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Saves the queue so it can be restored after a process kill. */
    private fun persistQueue() {
        val state = _state.value
        // A stop or a completed queue must not resurrect its file.
        if (stoppedByUser || !state.running) return
        DownloadQueueStore.save(
            this,
            DownloadQueueStore.Snapshot(
                tracks = activeTracks.ifEmpty { lastTracks },
                playlistName = lastPlaylistName,
                mode = lastMode,
                videoQuality = lastVideoQuality,
                items =
                    state.items.mapValues { (_, item) ->
                        DownloadQueueStore.Item(item.status.name, item.progress, item.message)
                    },
                savedAt = System.currentTimeMillis(),
            ),
        )
    }

    private fun checkCanceled(cause: Throwable? = null) {
        if (pausedByUser || stoppedByUser) throw CancellationException("Download canceled by user", cause)
    }

    private suspend fun runQueue(
        tracks: List<Track>,
        playlistName: String?,
        mode: DownloadMode,
        videoQuality: String?,
        resume: Boolean = false,
    ) {
        val playlistIds = tracks.map { it.videoId }.toSet()
        val alreadyDownloaded =
            runCatching {
                DownloadHistory.existingVideoIds(this, playlistName, tracks, mode)
            }.getOrDefault(emptySet()).intersect(playlistIds)
        // Pause/stop may have been requested while the blocking destination scan ran;
        // do not overwrite the paused/stopped state with a ghost running queue.
        currentCoroutineContext().ensureActive()
        checkCanceled()

        val previous = _state.value.items
        val initialItems =
            tracks.associate { track ->
                val prev = previous[track.videoId]
                val status =
                    when {
                        track.videoId in alreadyDownloaded -> Status.DONE
                        resume && prev?.status == Status.DONE -> Status.DONE
                        resume && prev?.status == Status.UNAVAILABLE -> Status.UNAVAILABLE
                        resume && prev?.status == Status.CANCELED -> Status.CANCELED
                        else -> Status.QUEUED
                    }
                track.videoId to
                    ItemProgress(
                        status = status,
                        progress =
                            when {
                                status == Status.DONE -> 1f
                                resume && prev?.status == Status.PAUSED -> prev.progress
                                else -> 0f
                            },
                        message = prev?.message?.takeIf { status == Status.UNAVAILABLE || status == Status.CANCELED },
                        mode = mode,
                    )
            }
        val pending = tracks.filter { initialItems[it.videoId]?.status == Status.QUEUED }
        val finishedCount = initialItems.values.count { it.status == Status.DONE || it.status == Status.UNAVAILABLE || it.status == Status.CANCELED }

        _state.value =
            UiState(
                running = true,
                paused = false,
                total = tracks.size,
                finished = finishedCount,
                items = initialItems,
                startedAt = android.os.SystemClock.elapsedRealtime(),
                finishedAtStart = finishedCount,
            )
        persistQueue()

        val gate = Semaphore(DownloadSettings.parallelDownloads(this))
        val finished = AtomicInteger(finishedCount)
        val active = AtomicInteger(0)

        fun notifyProgress(force: Boolean = false) {
            // A track can finish just as the user pauses/stops; never overwrite the
            // paused/stopped notification with a running one after that.
            if (pausedByUser || stoppedByUser) return
            val failed =
                _state.value.items.values
                    .count { it.status == Status.FAILED }
            val text =
                if (failed > 0) {
                    getString(
                        R.string.notification_progress_failed,
                        finished.get(),
                        tracks.size,
                        active.get(),
                        failed,
                    )
                } else {
                    getString(R.string.notification_progress, finished.get(), tracks.size, active.get())
                }
            publishNotification(
                text = text,
                progress = overallPercent(tracks.size),
                indeterminate = false,
                ongoing = true,
                force = force,
            )
        }

        try {
            coroutineScope {
                pending
                    .map { track ->
                        async {
                            runTrack(
                                track = track,
                                playlistName = playlistName,
                                mode = mode,
                                videoQuality = videoQuality,
                                gate = gate,
                                active = active,
                                finished = finished,
                                notifyProgress = ::notifyProgress,
                            )
                        }
                    }.awaitAll()
            }
        } catch (e: CancellationException) {
            if (pausedByUser || stoppedByUser) return
            throw e
        }

        val failed =
            _state.value.items.values
                .count { it.status == Status.FAILED }
        val unavailable =
            _state.value.items.values
                .count { it.status == Status.UNAVAILABLE }
        val saved = pending.size - failed - unavailable
        DownloadQueueStore.clear(this)
        _state.update { it.copy(running = false, paused = false, current = null) }

        val parts =
            buildList {
                if (saved > 0) add(getString(R.string.summary_downloaded, saved))
                val alreadyPresent = tracks.count { it.videoId in alreadyDownloaded }
                if (alreadyPresent > 0) add(getString(R.string.summary_already_present, alreadyPresent))
                if (unavailable > 0) add(getString(R.string.summary_unavailable, unavailable))
                if (failed > 0) add(getString(R.string.summary_failed, failed))
            }
        val summary = parts.joinToString(", ").ifBlank { getString(R.string.summary_nothing_new) }

        publishNotification(
            text = getString(R.string.notification_finished, summary),
            progress = 100,
            indeterminate = false,
            ongoing = false,
            force = true,
        )

        releaseWakeLock()
        stopForegroundAndSelf()
    }

    /**
     * Downloads one track with retries, keeping the shared queue state and the
     * persisted queue in sync.
     */
    @Suppress("LongMethod")
    private suspend fun runTrack(
        track: Track,
        playlistName: String?,
        mode: DownloadMode,
        videoQuality: String?,
        gate: Semaphore,
        active: AtomicInteger,
        finished: AtomicInteger,
        notifyProgress: (Boolean) -> Unit,
    ) {
        gate.withPermit {
            active.incrementAndGet()
            // The wake lock has a safety timeout; renew it for long queues.
            acquireWakeLock()
            setItem(track.videoId, ItemProgress(Status.RUNNING, 0f, mode = mode))
            _state.update { it.copy(current = track.title) }
            notifyProgress(true)

            try {
                var lastProgressAt = 0L
                downloadOne(track, playlistName, mode, videoQuality) { fraction, bytesPerSecond ->
                    checkCanceled()
                    // Progress arrives per percent; ~4 updates/s is smooth
                    // enough and avoids churning the shared state map.
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (fraction >= 1f || now - lastProgressAt >= 250L) {
                        lastProgressAt = now
                        setItem(
                            track.videoId,
                            ItemProgress(
                                Status.RUNNING,
                                fraction,
                                mode = mode,
                                bytesPerSecond = bytesPerSecond,
                            ),
                        )
                        notifyProgress(false)
                    }
                }
                checkCanceled()
                setItem(track.videoId, ItemProgress(Status.DONE, 1f, mode = mode))
                val done = finished.incrementAndGet()
                _state.update { it.copy(finished = done) }
                persistQueue()
                notifyProgress(true)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                checkCanceled(t)
                Log.e(TAG, "Failed to download ${track.title}", t)
                val unavailable =
                    t is org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException ||
                        (t.message?.contains("not available", ignoreCase = true) == true) ||
                        (t.message?.contains("UNPLAYABLE", ignoreCase = true) == true)
                setItem(
                    track.videoId,
                    ItemProgress(
                        if (unavailable) Status.UNAVAILABLE else Status.FAILED,
                        0f,
                        if (unavailable) {
                            getString(R.string.message_unavailable_youtube)
                        } else {
                            (t.message ?: getString(R.string.download_failed))
                        },
                        mode = mode,
                    ),
                )
                val done = finished.incrementAndGet()
                _state.update { it.copy(finished = done) }
                persistQueue()
                notifyProgress(true)
            } finally {
                active.decrementAndGet()
            }
        }
    }

    /** Overall queue progress: completed tracks plus the partial progress of running/paused ones. */
    private fun overallPercent(total: Int): Int {
        if (total <= 0) return 0
        val items = _state.value.items.values
        val done = items.count { it.status == Status.DONE || it.status == Status.FAILED || it.status == Status.UNAVAILABLE || it.status == Status.CANCELED }
        val partial = items.filter { it.status == Status.RUNNING || it.status == Status.PAUSED }.sumOf { it.progress.toDouble() }
        return (((done + partial) / total) * 100).toInt().coerceIn(0, 100)
    }

    private suspend fun downloadOne(
        track: Track,
        playlistName: String?,
        mode: DownloadMode,
        videoQuality: String?,
        onProgress: (Float, Long) -> Unit,
    ) {
        var lastError: Throwable? = null
        for (attempt in 0 until MAX_ATTEMPTS) {
            try {
                downloadAttempt(track, playlistName, mode, videoQuality, onProgress)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                checkCanceled(t)
                lastError = t
                Log.w(TAG, "Attempt ${attempt + 1} failed for ${track.title}", t)
                val unavailable =
                    t is org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException ||
                        (t.message?.contains("not available", ignoreCase = true) == true) ||
                        (t.message?.contains("UNPLAYABLE", ignoreCase = true) == true)
                if (unavailable || attempt >= MAX_ATTEMPTS - 1) break
                delay(1_500L * (attempt + 1))
            }
        }
        throw lastError ?: IOException("Download failed")
    }

    private suspend fun downloadAttempt(
        track: Track,
        playlistName: String?,
        mode: DownloadMode,
        videoQuality: String?,
        onProgress: (Float, Long) -> Unit,
    ) {
        val resolved = MusicExtractor.resolve(track.url, mode, videoQuality)
        val title = resolved.title.ifBlank { track.title }
        val artist = resolved.artist.ifBlank { track.artist }
        val extension = resolved.extension
        val base =
            listOf(artist, title)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" - ")
                .ifBlank { track.videoId }
        val fileName = "${sanitizeFileName(base)}.$extension"
        var publishedName = fileName
        val raw = File(cacheDir, "raw_${track.videoId}.$extension")
        val rawAudio = File(cacheDir, "raw_audio_${track.videoId}.${if (extension == "webm") "webm" else "m4a"}")
        val muxed = File(cacheDir, "muxed_${track.videoId}.$extension")
        val tagged = File(cacheDir, "tagged_${track.videoId}.m4a")

        try {
            if (resolved.isVideo && resolved.audioUrl != null) {
                val vProgress = AtomicInteger(0)
                val aProgress = AtomicInteger(0)
                val vSpeed = AtomicLong(0)
                val aSpeed = AtomicLong(0)

                fun report() {
                    val p = (vProgress.get() + aProgress.get()) / 200f * 0.9f
                    onProgress(p.coerceIn(0f, 0.9f), vSpeed.get() + aSpeed.get())
                }
                coroutineScope {
                    val v =
                        async(Dispatchers.IO) {
                            FileDownloader.download(resolved.mediaUrl, raw) { progress ->
                                vProgress.set((progress.fraction * 100).toInt().coerceIn(0, 100))
                                vSpeed.set(progress.bytesPerSecond)
                                report()
                            }
                        }
                    val a =
                        async(Dispatchers.IO) {
                            FileDownloader.download(resolved.audioUrl, rawAudio) { progress ->
                                aProgress.set((progress.fraction * 100).toInt().coerceIn(0, 100))
                                aSpeed.set(progress.bytesPerSecond)
                                report()
                            }
                        }
                    v.await()
                    a.await()
                }
                val ok = MediaPublisher.muxVideoAudio(raw, rawAudio, muxed)
                onProgress(0.95f, 0L)
                if (!ok || !muxed.exists()) throw IOException("Could not mux video and audio streams")
                checkCanceled()
                publishedName = MediaPublisher.publishFile(this, muxed, fileName, extension, playlistName, true, track.videoId, mode)
            } else {
                FileDownloader.download(resolved.mediaUrl, raw) { progress ->
                    onProgress(progress.fraction, progress.bytesPerSecond)
                }
                checkCanceled()
                if (resolved.isVideo) {
                    publishedName = MediaPublisher.publishFile(this, raw, fileName, extension, playlistName, resolved.isVideo, track.videoId, mode)
                } else if (extension == "m4a") {
                    val cover =
                        runCatching { MediaPublisher.downloadCover(resolved.thumbnailUrl ?: track.thumbnailUrl, track.videoId) }
                            .getOrNull()
                    val taggedOk = Mp4Tagger.remuxAndTag(raw, tagged, title, artist, cover)
                    checkCanceled()
                    publishedName =
                        if (taggedOk && tagged.exists()) {
                            MediaPublisher.publishFile(this, tagged, fileName, extension, playlistName, false, track.videoId, mode)
                        } else {
                            Log.w(TAG, "Publishing ${track.title} without embedded tags")
                            MediaPublisher.publishFile(this, raw, fileName, extension, playlistName, resolved.isVideo, track.videoId, mode)
                        }
                } else {
                    Log.w(TAG, "Track ${track.title} only has a WebM stream; saving without tags")
                    publishedName = MediaPublisher.publishFile(this, raw, fileName, extension, playlistName, resolved.isVideo, track.videoId, mode)
                }
            }

            // Record the name the storage provider actually used; it may rename on conflict.
            DownloadHistory.record(this, track.videoId, publishedName, mode)
        } finally {
            raw.delete()
            rawAudio.delete()
            muxed.delete()
            tagged.delete()
        }
    }

    /** Downloads the cover and re-encodes it to JPEG (thumbnails are often WebP). */
    private fun setItem(
        videoId: String,
        progress: ItemProgress,
    ) {
        _state.update { state ->
            state.copy(items = state.items + (videoId to progress))
        }
    }

    private fun publishNotification(
        text: String,
        progress: Int,
        indeterminate: Boolean,
        ongoing: Boolean,
        force: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        // One update per second is enough for a progress notification and lowers
        // SystemUI wake-ups versus updating on every percent.
        if (!force && now - lastNotificationAt < 1000) return
        lastNotificationAt = now
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, notification(text, progress, indeterminate, ongoing))
        }
    }

    /**
     * Muxes a video-only file and an audio-only file into a single container.
     * Output format is inferred from [output] extension (.mp4 -> MPEG4, else WebM).
     */

    private fun isKnownAction(action: String?): Boolean = action == ACTION_START || action == ACTION_RESUME || action == ACTION_PAUSE || action == ACTION_STOP

    private fun enterForeground(
        text: String,
        progress: Int,
        indeterminate: Boolean,
        ongoing: Boolean,
    ) {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(text, progress, indeterminate, ongoing),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        foregroundActive = true
    }

    /** Promotes a freshly started service before any action is validated. */
    private fun ensureForeground() {
        if (foregroundActive) return
        enterForeground(
            text = resources.getQuantityString(R.plurals.notification_preparing, 1, 1),
            progress = 0,
            indeterminate = true,
            ongoing = true,
        )
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregroundActive = false
        stopSelf()
    }

    private fun actionPendingIntent(
        action: String,
        requestCode: Int,
    ): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, DownloadService::class.java).apply { this.action = action },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun notification(
        text: String,
        progress: Int,
        indeterminate: Boolean,
        ongoing: Boolean,
    ): Notification {
        val contentIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val builder =
            NotificationCompat
                .Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setSubText(_state.value.current?.takeIf { it.isNotBlank() })
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(contentIntent)
                .setOnlyAlertOnce(true)
                .setOngoing(ongoing)
                .setSilent(true)
                .setShowWhen(false)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)

        if (indeterminate) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setProgress(100, progress.coerceIn(0, 100), false)
        }

        val state = _state.value
        when {
            state.running && state.paused -> {
                builder.addAction(0, getString(R.string.action_resume), actionPendingIntent(ACTION_RESUME, 1))
                builder.addAction(0, getString(R.string.action_stop), actionPendingIntent(ACTION_STOP, 2))
            }
            state.running -> {
                builder.addAction(0, getString(R.string.action_pause), actionPendingIntent(ACTION_PAUSE, 3))
                builder.addAction(0, getString(R.string.action_stop), actionPendingIntent(ACTION_STOP, 4))
            }
        }
        return builder.build()
    }

    @Synchronized
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock =
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "YtMusicDL:DownloadService").apply {
                setReferenceCounted(false)
                runCatching { acquire(2 * 60 * 60 * 1000L) } // safety cap: renewed per track
            }
    }

    @Synchronized
    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    override fun onDestroy() {
        worker?.cancel()
        scope.cancel()
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregroundActive = false
        startRequested = false
        // Keep paused queues (restored after process death or paused by the
        // Android 15 timeout) visible in the UI even though the service stopped.
        if (!restoredOnly && !_state.value.paused) {
            _state.update { it.copy(running = false, paused = false, current = null) }
        }
        super.onDestroy()
    }
}
