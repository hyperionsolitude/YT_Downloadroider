package com.ytmusicdl.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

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
        private const val MAX_COVER_SIDE = 1000
        private const val MAX_ATTEMPTS = 3

        // Binder transactions are capped at ~1MB; very large playlists fall back
        // to the in-process lastTracks copy instead of passing tracks in the intent.
        private const val MAX_INTENT_TRACKS_CHARS = 400_000
        private const val STALE_CACHE_MAX_AGE_MS = 24L * 60 * 60 * 1000
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

        private val _state = MutableStateFlow(UiState())
        val state: StateFlow<UiState> = _state.asStateFlow()

        @Volatile private var lastTracks: List<Track> = emptyList()

        @Volatile private var lastPlaylistName: String? = null

        @Volatile private var lastMode: DownloadMode = DownloadMode.AUDIO

        @Volatile private var lastVideoQuality: String? = null

        @Volatile private var restoredOnly = false

        /** Restores a persisted queue as paused; returns it so the UI can show it too. */
        fun restore(context: Context): DownloadQueueStore.Snapshot? {
            if (_state.value.running) return null
            val snapshot = DownloadQueueStore.load(context) ?: return null
            // A queue may have started while the file was being read.
            if (_state.value.running) return null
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
        when (intent?.action) {
            ACTION_START -> startQueue(intent, resume = false)
            ACTION_RESUME -> startQueue(intent, resume = true)
            ACTION_PAUSE -> pauseQueue()
            ACTION_STOP -> stopQueue()
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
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
            _state.update { it.copy(running = false, paused = false, current = null) }
            releaseWakeLock()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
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
        pausedByUser = false
        stoppedByUser = false
        if (!resume) {
            // Fresh start: clear any stale partial temp files for these tracks.
            cleanupStaleCacheFiles()
            cleanupTempFiles(tracks)
        }

        acquireWakeLock()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(
                text =
                    if (resume) {
                        getString(R.string.notification_resuming)
                    } else {
                        resources.getQuantityString(R.plurals.notification_preparing, tracks.size, tracks.size)
                    },
                progress = 0,
                indeterminate = true,
                ongoing = true,
            ),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )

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

        worker?.cancel()
        // Drop any in-flight requests so the cancelled queue lets go quickly.
        runCatching { MusicExtractor.http.dispatcher.cancelAll() }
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
            // Stale notification action: this process was started as a foreground
            // service, so stop instead of leaving the start request unpromoted.
            stopSelf()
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
            stopSelf()
            return
        }
        stoppedByUser = true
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
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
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
                            gate.withPermit {
                                active.incrementAndGet()
                                // The wake lock has a safety timeout; renew it for long queues.
                                acquireWakeLock()
                                setItem(track.videoId, ItemProgress(Status.RUNNING, 0f, mode = mode))
                                _state.update { it.copy(current = track.title) }
                                notifyProgress(force = true)

                                try {
                                    var lastProgressAt = 0L
                                    downloadOne(track, playlistName, mode, videoQuality) { fraction ->
                                        checkCanceled()
                                        // Progress arrives per percent; ~4 updates/s is smooth
                                        // enough and avoids churning the shared state map.
                                        val now = android.os.SystemClock.elapsedRealtime()
                                        if (fraction >= 1f || now - lastProgressAt >= 250L) {
                                            lastProgressAt = now
                                            setItem(track.videoId, ItemProgress(Status.RUNNING, fraction, mode = mode))
                                            notifyProgress()
                                        }
                                    }
                                    checkCanceled()
                                    setItem(track.videoId, ItemProgress(Status.DONE, 1f, mode = mode))
                                    val done = finished.incrementAndGet()
                                    _state.update { it.copy(finished = done) }
                                    persistQueue()
                                    notifyProgress(force = true)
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
                                            if (unavailable) getString(R.string.message_unavailable_youtube) else (t.message ?: getString(R.string.download_failed)),
                                            mode = mode,
                                        ),
                                    )
                                    val done = finished.incrementAndGet()
                                    _state.update { it.copy(finished = done) }
                                    persistQueue()
                                    notifyProgress(force = true)
                                } finally {
                                    active.decrementAndGet()
                                }
                            }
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
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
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
        onProgress: (Float) -> Unit,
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
        onProgress: (Float) -> Unit,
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

                fun report() {
                    val p = (vProgress.get() + aProgress.get()) / 200f * 0.9f
                    onProgress(p.coerceIn(0f, 0.9f))
                }
                coroutineScope {
                    val v =
                        async(Dispatchers.IO) {
                            FileDownloader.download(resolved.mediaUrl, raw) { p ->
                                vProgress.set((p * 100).toInt().coerceIn(0, 100))
                                report()
                            }
                        }
                    val a =
                        async(Dispatchers.IO) {
                            FileDownloader.download(resolved.audioUrl, rawAudio) { p ->
                                aProgress.set((p * 100).toInt().coerceIn(0, 100))
                                report()
                            }
                        }
                    v.await()
                    a.await()
                }
                val ok = muxVideoAudio(raw, rawAudio, muxed)
                onProgress(0.95f)
                if (!ok || !muxed.exists()) throw IOException("Could not mux video and audio streams")
                checkCanceled()
                publishedName = publishFile(muxed, fileName, extension, playlistName, true, track.videoId, mode)
            } else {
                FileDownloader.download(resolved.mediaUrl, raw, onProgress)
                checkCanceled()
                if (resolved.isVideo) {
                    publishedName = publishFile(raw, fileName, extension, playlistName, resolved.isVideo, track.videoId, mode)
                } else if (extension == "m4a") {
                    val cover =
                        runCatching { downloadCover(resolved.thumbnailUrl ?: track.thumbnailUrl, track.videoId) }
                            .getOrNull()
                    val taggedOk = Mp4Tagger.remuxAndTag(raw, tagged, title, artist, cover)
                    checkCanceled()
                    publishedName =
                        if (taggedOk && tagged.exists()) {
                            publishFile(tagged, fileName, extension, playlistName, false, track.videoId, mode)
                        } else {
                            Log.w(TAG, "Publishing ${track.title} without embedded tags")
                            publishFile(raw, fileName, extension, playlistName, resolved.isVideo, track.videoId, mode)
                        }
                } else {
                    Log.w(TAG, "Track ${track.title} only has a WebM stream; saving without tags")
                    publishedName = publishFile(raw, fileName, extension, playlistName, resolved.isVideo, track.videoId, mode)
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
    private fun downloadCover(
        thumbnailUrl: String?,
        videoId: String,
    ): ByteArray? {
        val candidates =
            buildList {
                if (!thumbnailUrl.isNullOrBlank()) {
                    add(thumbnailUrl)
                    if (thumbnailUrl.contains("maxresdefault")) {
                        add(thumbnailUrl.replace("maxresdefault", "hqdefault"))
                    }
                }
                add("https://i.ytimg.com/vi/$videoId/maxresdefault.jpg")
                add("https://i.ytimg.com/vi/$videoId/hqdefault.jpg")
            }

        var bytes: ByteArray? = null
        for (candidate in candidates.distinct()) {
            bytes =
                runCatching {
                    val request =
                        Request
                            .Builder()
                            .url(candidate)
                            .header("User-Agent", USER_AGENT)
                            .build()
                    MusicExtractor.http.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) null else response.body?.bytes()
                    }
                }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) break
        }
        if (bytes == null) return null

        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val largestSide = max(bitmap.width, bitmap.height)
        val scaled =
            if (largestSide > MAX_COVER_SIDE) {
                val ratio = MAX_COVER_SIDE.toFloat() / largestSide
                bitmap.scale(
                    (bitmap.width * ratio).toInt().coerceAtLeast(1),
                    (bitmap.height * ratio).toInt().coerceAtLeast(1),
                )
            } else {
                bitmap
            }

        return ByteArrayOutputStream().use { output ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 90, output)
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
            output.toByteArray()
        }
    }

    /**
     * Stores the finished file in the chosen folder. If the user picked a folder through the
     * Storage Access Framework it is written there, otherwise it goes to
     * `Music/<playlist name>` through MediaStore so music players index it.
     *
     * Returns the final file name as reported by the storage provider.
     */
    private fun publishFile(
        temp: File,
        fileName: String,
        extension: String,
        playlistName: String?,
        isVideo: Boolean,
        videoId: String,
        mode: DownloadMode,
    ): String {
        val mimeType =
            when {
                extension == "m4a" -> "audio/mp4"
                extension == "mp3" -> "audio/mpeg"
                isVideo && extension == "mp4" -> "video/mp4"
                isVideo -> "video/webm"
                else -> "audio/webm"
            }
        val folder = DownloadSettings.playlistFolder(playlistName)

        val tree = DownloadSettings.treeUri(this)
        if (tree != null) {
            publishToTree(tree, temp, fileName, mimeType, folder, videoId, mode)?.let { return it }
        }

        return publishToMediaStore(temp, fileName, mimeType, folder, isVideo, videoId, mode) ?: fileName
    }

    private fun publishToTree(
        tree: Uri,
        temp: File,
        fileName: String,
        mimeType: String,
        folderName: String?,
        videoId: String,
        mode: DownloadMode,
    ): String? =
        runCatching {
            val root = DocumentFile.fromTreeUri(this, tree) ?: return@runCatching null
            val folder =
                if (folderName == null) {
                    root
                } else {
                    root.findFile(folderName)?.takeIf { it.isDirectory }
                        ?: root.createDirectory(folderName)
                        ?: return@runCatching null
                }

            val existing = folder.findFile(fileName)
            // Only overwrite a file that belongs to this track; otherwise pick a free name
            // so two tracks with the same artist/title cannot destroy each other.
            val targetName =
                if (existing != null && DownloadHistory.ownerOf(this, fileName, mode) != videoId) {
                    uniqueFileName(fileName, folder.listFiles().mapNotNull { it.name }.toSet())
                } else {
                    fileName
                }
            val document =
                existing?.takeIf { targetName == fileName }
                    ?: folder.createFile(mimeType, targetName)
                    ?: return@runCatching null
            val written =
                runCatching {
                    // Not every DocumentsProvider supports the "t" (truncate) mode.
                    val output =
                        runCatching { contentResolver.openOutputStream(document.uri, "wt") }.getOrNull()
                            ?: contentResolver.openOutputStream(document.uri, "w")
                            ?: error("No output stream")
                    output.use { stream ->
                        temp.inputStream().use { it.copyTo(stream) }
                    }
                }
            if (written.isFailure) {
                if (existing == null) runCatching { document.delete() }
                throw written.exceptionOrNull() ?: IOException("Failed to write file")
            }
            val finalName = document.name ?: fileName

            // Let MediaStore know about the file so music players and cover views pick it up.
            DownloadSettings.treeFilePath(this, tree)?.let { rootPath ->
                val written =
                    if (folderName == null) {
                        File(rootPath, finalName)
                    } else {
                        File(File(rootPath, folderName), finalName)
                    }
                MediaScannerConnection.scanFile(this, arrayOf(written.absolutePath), arrayOf(mimeType), null)
            }
            finalName
        }.getOrElse { t ->
            val dest = folderName ?: "selected folder"
            Log.w(TAG, "Could not write to the selected folder, using Music/$dest", t)
            null
        }

    private fun publishToMediaStore(
        temp: File,
        fileName: String,
        mimeType: String,
        folderName: String?,
        isVideo: Boolean,
        videoId: String,
        mode: DownloadMode,
    ): String? {
        // MediaStore only allows video under Movies, so keep video in its own root.
        val rootDir = if (isVideo) "Movies" else DownloadSettings.DEFAULT_ROOT
        val relativePath = if (folderName == null) "$rootDir/" else "$rootDir/$folderName/"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection =
                if (isVideo) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                }
            val storedPath = relativePath.removeSuffix("/")
            val values =
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, storedPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            val resolver = contentResolver
            // Overwrite only this track's previous file. Unknown files with the same
            // name are left alone and MediaStore renames the new one.
            if (DownloadHistory.ownerOf(this, fileName, mode) == videoId) {
                runCatching {
                    resolver.delete(
                        collection,
                        "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                        arrayOf(storedPath, fileName),
                    )
                }
            }
            val uri: Uri =
                resolver.insert(collection, values)
                    ?: throw IOException("Could not create MediaStore entry")
            try {
                resolver.openOutputStream(uri)?.use { output ->
                    temp.inputStream().use { input -> input.copyTo(output) }
                } ?: throw IOException("Could not open MediaStore output")
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
            // MediaStore may append " (1)" or normalize the name on insert.
            return runCatching {
                resolver
                    .query(
                        uri,
                        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    }
            }.getOrNull() ?: fileName
        } else {
            @Suppress("DEPRECATION")
            val rootDir =
                Environment.getExternalStoragePublicDirectory(
                    if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC,
                )
            val targetDir = if (folderName == null) rootDir else File(rootDir, folderName)
            targetDir.apply { if (!exists()) mkdirs() }
            val existingOwner = DownloadHistory.ownerOf(this, fileName, mode)
            val targetName =
                if (File(targetDir, fileName).exists() && existingOwner != videoId) {
                    uniqueFileName(fileName, targetDir.list()?.toSet().orEmpty())
                } else {
                    fileName
                }
            val target = File(targetDir, targetName)
            temp.copyTo(target, overwrite = true)
            MediaScannerConnection.scanFile(
                this,
                arrayOf(target.absolutePath),
                arrayOf(mimeType),
                null,
            )
            return target.name
        }
    }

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
    private fun muxVideoAudio(
        video: File,
        audio: File,
        output: File,
    ): Boolean =
        runCatching {
            val videoExtractor = MediaExtractor()
            val audioExtractor = MediaExtractor()
            val format =
                if (output.extension.equals("webm", ignoreCase = true)) {
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                } else {
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                }
            val muxer = MediaMuxer(output.absolutePath, format)
            try {
                videoExtractor.setDataSource(video.absolutePath)
                audioExtractor.setDataSource(audio.absolutePath)

                val vTrack =
                    (0 until videoExtractor.trackCount).firstOrNull { i ->
                        videoExtractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                    } ?: throw IOException("No video track in mux input")
                val aTrack =
                    (0 until audioExtractor.trackCount).firstOrNull { i ->
                        audioExtractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                    } ?: throw IOException("No audio track in mux input")

                videoExtractor.selectTrack(vTrack)
                audioExtractor.selectTrack(aTrack)

                val videoFormat = videoExtractor.getTrackFormat(vTrack)
                val audioFormat = audioExtractor.getTrackFormat(aTrack)
                val outVideo = muxer.addTrack(videoFormat)
                val outAudio = muxer.addTrack(audioFormat)

                videoFormat.getIntegerOrNull(MediaFormat.KEY_ROTATION)?.let { muxer.setOrientationHint(it) }
                muxer.start()

                val buffer = java.nio.ByteBuffer.allocateDirect(1024 * 1024)
                val info = MediaCodec.BufferInfo()

                fun copy(
                    extractor: MediaExtractor,
                    outTrack: Int,
                ) {
                    while (true) {
                        info.offset = 0
                        info.size = extractor.readSampleData(buffer, 0)
                        if (info.size < 0) break
                        info.presentationTimeUs = extractor.sampleTime
                        info.flags = mediaCodecFlags(extractor.sampleFlags)
                        muxer.writeSampleData(outTrack, buffer, info)
                        if (!extractor.advance()) break
                    }
                }

                copy(videoExtractor, outVideo)
                copy(audioExtractor, outAudio)
                muxer.stop()
            } finally {
                runCatching { muxer.release() }
                runCatching { videoExtractor.release() }
                runCatching { audioExtractor.release() }
            }
            true
        }.getOrElse { t ->
            Log.w(TAG, "Could not mux video+audio", t)
            output.delete()
            false
        }

    private fun MediaFormat.getIntegerOrNull(key: String): Int? = if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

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
        _state.update { it.copy(running = false, paused = false, current = null) }
        super.onDestroy()
    }
}
