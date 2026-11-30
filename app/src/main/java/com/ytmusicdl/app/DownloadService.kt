package com.ytmusicdl.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.max

/**
 * Foreground service that downloads the selected tracks, embeds metadata and cover art,
 * and publishes the finished files into Music/YtMusicDL via MediaStore.
 */
class DownloadService : Service() {

    enum class Status { QUEUED, RUNNING, DONE, FAILED }

    data class ItemProgress(
        val status: Status,
        val progress: Float = 0f,
        val message: String? = null
    )

    data class UiState(
        val running: Boolean = false,
        val total: Int = 0,
        val finished: Int = 0,
        val current: String? = null,
        val items: Map<String, ItemProgress> = emptyMap()
    )

    companion object {
        private const val TAG = "DownloadService"
        const val ACTION_START = "com.ytmusicdl.app.action.START_DOWNLOADS"
        const val EXTRA_TRACKS = "extra_tracks"

        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 42
        private const val MAX_COVER_SIDE = 1000
        private const val MAX_ATTEMPTS = 3
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

        private val _state = MutableStateFlow(UiState())
        val state: StateFlow<UiState> = _state.asStateFlow()

        fun start(context: Context, tracks: List<Track>) {
            if (tracks.isEmpty()) return
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TRACKS, encodeTracks(tracks))
            }
            ContextCompat.startForegroundService(context, intent)
        }

        private fun encodeTracks(tracks: List<Track>): String {
            val array = JSONArray()
            tracks.forEach { track ->
                array.put(
                    JSONObject().apply {
                        put("id", track.videoId)
                        put("url", track.url)
                        put("title", track.title)
                        put("artist", track.artist)
                        put("duration", track.durationSeconds)
                        put("thumb", track.thumbnailUrl ?: "")
                    }
                )
            }
            return array.toString()
        }

        private fun decodeTracks(raw: String?): List<Track> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                buildList {
                    for (i in 0 until array.length()) {
                        val o = array.getJSONObject(i)
                        add(
                            Track(
                                videoId = o.optString("id"),
                                url = o.optString("url"),
                                title = o.optString("title"),
                                artist = o.optString("artist"),
                                durationSeconds = o.optLong("duration"),
                                thumbnailUrl = o.optString("thumb").ifBlank { null }
                            )
                        )
                    }
                }
            }.getOrElse { emptyList() }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotificationAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notification_channel_downloads),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        val tracks = decodeTracks(intent.getStringExtra(EXTRA_TRACKS))
        if (tracks.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }

        acquireWakeLock()
        startForeground(
            NOTIFICATION_ID,
            notification(
                text = "Preparing ${tracks.size} track(s)…",
                progress = 0,
                indeterminate = true,
                ongoing = true
            )
        )

        worker?.cancel()
        worker = scope.launch { runQueue(tracks) }
        return START_NOT_STICKY
    }

    private suspend fun runQueue(tracks: List<Track>) {
        _state.value = UiState(
            running = true,
            total = tracks.size,
            items = tracks.associate { it.videoId to ItemProgress(Status.QUEUED) }
        )

        var finished = 0
        tracks.forEachIndexed { index, track ->
            setItem(track.videoId, ItemProgress(Status.RUNNING, 0f))
            _state.update { it.copy(current = track.title, finished = finished) }
            publishNotification(
                text = "Track ${index + 1}/${tracks.size} • ${track.title}",
                progress = 0,
                indeterminate = true,
                ongoing = true,
                force = true
            )

            try {
                downloadOne(track) { fraction ->
                    setItem(track.videoId, ItemProgress(Status.RUNNING, fraction))
                    publishNotification(
                        text = "Track ${index + 1}/${tracks.size} • ${track.title}",
                        progress = (fraction * 100).toInt(),
                        indeterminate = false,
                        ongoing = true
                    )
                }
                setItem(track.videoId, ItemProgress(Status.DONE, 1f))
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to download ${track.title}", t)
                setItem(
                    track.videoId,
                    ItemProgress(Status.FAILED, 0f, t.message ?: "Download failed")
                )
            }

            finished++
            _state.update { it.copy(finished = finished) }
        }

        val failed = _state.value.items.values.count { it.status == Status.FAILED }
        val ok = tracks.size - failed
        _state.update { it.copy(running = false, current = null) }

        publishNotification(
            text = if (failed == 0) {
                "Finished • $ok track(s) saved to Music/YtMusicDL"
            } else {
                "Finished • $ok saved, $failed failed"
            },
            progress = 100,
            indeterminate = false,
            ongoing = false,
            force = true
        )

        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun downloadOne(track: Track, onProgress: (Float) -> Unit) {
        var lastError: Throwable? = null
        for (attempt in 0 until MAX_ATTEMPTS) {
            try {
                downloadAttempt(track, onProgress)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastError = t
                Log.w(TAG, "Attempt ${attempt + 1} failed for ${track.title}", t)
                if (attempt < MAX_ATTEMPTS - 1) {
                    delay(1_500L * (attempt + 1))
                }
            }
        }
        throw lastError ?: IOException("Download failed")
    }

    private suspend fun downloadAttempt(track: Track, onProgress: (Float) -> Unit) {
        val resolved = MusicExtractor.resolve(track.url)
        val title = resolved.title.ifBlank { track.title }
        val artist = resolved.artist.ifBlank { track.artist }
        val extension = resolved.extension
        val fileName = "${sanitize("$artist - $title")}.$extension"
        val raw = File(cacheDir, "raw_${track.videoId}.$extension")
        val tagged = File(cacheDir, "tagged_${track.videoId}.m4a")

        try {
            downloadToFile(resolved.audioUrl, raw, onProgress)

            if (extension == "m4a") {
                val cover = runCatching { downloadCover(resolved.thumbnailUrl, track.videoId) }
                    .getOrNull()
                val taggedOk = Mp4Tagger.remuxAndTag(raw, tagged, title, artist, cover)
                if (taggedOk && tagged.exists()) {
                    publishFile(tagged, fileName, extension)
                } else {
                    Log.w(TAG, "Publishing ${track.title} without embedded tags")
                    publishFile(raw, fileName, extension)
                }
            } else {
                Log.w(TAG, "Track ${track.title} only has a WebM stream; saving without tags")
                publishFile(raw, fileName, extension)
            }
        } finally {
            raw.delete()
            tagged.delete()
        }
    }

    private fun downloadToFile(url: String, destination: File, onProgress: (Float) -> Unit) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()

        MusicExtractor.http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} for audio stream")
            val body = response.body ?: throw IOException("Empty audio response")
            val total = body.contentLength()

            body.byteStream().use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    var lastPercent = -1

                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) {
                            val percent = (written * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
        }
    }

    /** Downloads the cover and re-encodes it to JPEG (thumbnails are often WebP). */
    private fun downloadCover(thumbnailUrl: String?, videoId: String): ByteArray? {
        val candidates = buildList {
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
            bytes = runCatching {
                val request = Request.Builder().url(candidate).header("User-Agent", USER_AGENT).build()
                MusicExtractor.http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null else response.body?.bytes()
                }
            }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) break
        }
        if (bytes == null) return null

        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val largestSide = max(bitmap.width, bitmap.height)
        val scaled = if (largestSide > MAX_COVER_SIDE) {
            val ratio = MAX_COVER_SIDE.toFloat() / largestSide
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).toInt().coerceAtLeast(1),
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true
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

    /** Copies the tagged temp file into the shared Music library. */
    private fun publishFile(temp: File, fileName: String, extension: String) {
        val mimeType = if (extension == "m4a") "audio/mp4" else "audio/webm"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/YtMusicDL")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val uri: Uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Could not create MediaStore entry")
            try {
                resolver.openOutputStream(uri)?.use { output ->
                    temp.inputStream().use { input -> input.copyTo(output) }
                } ?: throw IOException("Could not open MediaStore output")
                val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
        } else {
            @Suppress("DEPRECATION")
            val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            val targetDir = File(musicDir, "YtMusicDL").apply { if (!exists()) mkdirs() }
            val target = File(targetDir, fileName)
            temp.copyTo(target, overwrite = true)
            MediaScannerConnection.scanFile(
                this,
                arrayOf(target.absolutePath),
                arrayOf(mimeType),
                null
            )
        }
    }

    private fun sanitize(name: String): String {
        val cleaned = name
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
        val limited = if (cleaned.length > 120) cleaned.take(120).trim() else cleaned
        return limited.ifBlank { "track" }
    }

    private fun setItem(videoId: String, progress: ItemProgress) {
        _state.update { state ->
            state.copy(items = state.items + (videoId to progress))
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        try {
            val power = getSystemService(PowerManager::class.java)
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "YtMusicDL:downloads").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Could not acquire wake lock", t)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
    }

    private fun publishNotification(
        text: String,
        progress: Int,
        indeterminate: Boolean,
        ongoing: Boolean,
        force: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotificationAt < 400) return
        lastNotificationAt = now
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, notification(text, progress, indeterminate, ongoing))
    }

    private fun notification(
        text: String,
        progress: Int,
        indeterminate: Boolean,
        ongoing: Boolean
    ): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("YT Music DL")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)

        if (indeterminate) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setProgress(100, progress.coerceIn(0, 100), false)
        }
        return builder.build()
    }

    override fun onDestroy() {
        worker?.cancel()
        scope.cancel()
        releaseWakeLock()
        _state.update { it.copy(running = false, current = null) }
        super.onDestroy()
    }
}
