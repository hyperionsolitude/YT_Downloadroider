package com.ytmusicdl.app

import android.media.MediaCodec
import android.media.MediaExtractor
import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** A single track shown in the playlist list. */
@Immutable
data class Track(
    val videoId: String,
    val url: String,
    val title: String,
    val artist: String,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
)

@Immutable
data class PlaylistResult(
    val name: String,
    val owner: String? = null,
    val tracks: List<Track>,
    /** Subfolder name inside the selected destination; null means save directly in it. */
    val folderName: String? = name,
)

enum class DownloadMode { AUDIO, VIDEO }

/** Order of the track list; [PLAYLIST] keeps the source order. */
enum class SortMode { PLAYLIST, TITLE, DURATION }

internal fun sortTracks(
    tracks: List<Track>,
    mode: SortMode,
): List<Track> =
    when (mode) {
        SortMode.PLAYLIST -> tracks
        SortMode.TITLE -> tracks.sortedBy { it.title.lowercase(Locale.US) }
        // Unknown durations go last.
        SortMode.DURATION -> tracks.sortedBy { if (it.durationSeconds > 0) it.durationSeconds else Long.MAX_VALUE }
    }

/** User-selected UI theme; [SYSTEM] follows the device setting. */
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    ;

    companion object {
        fun from(raw: String?): ThemeMode = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SYSTEM
    }
}

/** Fully resolved track data right before download (metadata + direct media URL). */
@Immutable
data class ResolvedTrack(
    val title: String,
    val artist: String,
    val mediaUrl: String,
    val extension: String,
    val thumbnailUrl: String?,
    val durationSeconds: Long,
    val isVideo: Boolean = false,
    /** When set, [mediaUrl] is video-only and must be muxed with this audio stream. */
    val audioUrl: String? = null,
)

/** User agent for YouTube media requests. */
internal const val DEFAULT_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

internal fun cleanArtist(name: String?): String {
    val n = (name ?: "").trim()
    return if (n.endsWith(" - Topic", ignoreCase = true)) {
        n.dropLast(" - Topic".length).trim()
    } else {
        n
    }
}

internal fun videoIdFromUrl(url: String): String {
    val lower = url.lowercase(Locale.US)

    fun after(marker: String): String {
        val idx = lower.indexOf(marker)
        return if (idx >= 0) url.substring(idx + marker.length) else url.substringAfterLast("/")
    }
    val raw =
        when {
            "youtu.be/" in lower -> after("youtu.be/")
            "/shorts/" in lower -> after("/shorts/")
            "/live/" in lower -> after("/live/")
            "/embed/" in lower -> after("/embed/")
            "/v/" in lower -> after("/v/")
            "v=" in lower -> after("v=")
            else -> url.substringAfterLast("/")
        }
    return raw
        .substringBefore('?')
        .substringBefore('&')
        .substringBefore('#')
        .substringBefore('/')
        .trim()
}

internal fun looksLikeYouTubeUrl(text: String): Boolean {
    val uri = runCatching { java.net.URI(text.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase(Locale.US)
    if (scheme != "https" && scheme != "http") return false
    val host = uri.host?.lowercase(Locale.US) ?: return false
    return host == "youtube.com" || host == "youtu.be" || host.endsWith(".youtube.com")
}

/** YouTube `list=` id, if the link points into a playlist. */
internal fun playlistIdFromUrl(url: String): String? = Regex("""[?&]list=([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)

private val VIDEO_ID_REGEX = Regex("[A-Za-z0-9_-]{11}")

/**
 * Canonical link handed to NewPipe: playlists as `/playlist?list=...`, videos as
 * `/watch?v=...`. Non-YouTube or unrecognised input is returned trimmed.
 */
internal fun normalizeYouTubeLink(url: String): String {
    val trimmed = url.trim()
    if (!looksLikeYouTubeUrl(trimmed)) return trimmed
    playlistIdFromUrl(trimmed)?.let { return "https://www.youtube.com/playlist?list=$it" }
    val videoId = videoIdFromUrl(trimmed)
    return if (VIDEO_ID_REGEX.matches(videoId)) "https://www.youtube.com/watch?v=$videoId" else trimmed
}

internal fun extractYouTubeUrl(text: String): String? =
    Regex("""https?://\S+""")
        .findAll(text)
        .map { it.value.trimEnd(')', '.', ',', ']', '>', '"', '\'').replace("&amp;", "&") }
        .firstOrNull { looksLikeYouTubeUrl(it) }

/** Filesystem-safe track file name (without extension). */
internal fun sanitizeFileName(name: String): String {
    val cleaned =
        name
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
    val limited = if (cleaned.length > 120) cleaned.take(120).trim() else cleaned
    return limited.ifBlank { "track" }
}

/**
 * MediaExtractor and MediaCodec define different flag constants with overlapping
 * values; translate explicitly so lint and future API changes cannot mix them up.
 */
internal fun mediaCodecFlags(sampleFlags: Int): Int {
    var flags = 0
    if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
        flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
    }
    if (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0) {
        flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
    }
    return flags
}

/** True when every selectable (not downloaded) track is selected. */
internal fun allSelectableSelected(
    tracks: List<Track>,
    selected: Set<String>,
    downloaded: Set<String>,
): Boolean {
    val selectable = tracks.filter { it.videoId !in downloaded }
    return selectable.isNotEmpty() && selectable.all { it.videoId in selected }
}

/**
 * Download actions must wait while the app is fetching metadata or checking
 * which tracks already exist, otherwise a stale scan could overwrite state
 * mid-operation or two queues could start at once.
 */
internal fun canStartDownload(
    loading: Boolean,
    checkingDownloads: Boolean,
    running: Boolean,
    selectedCount: Int,
    enoughSpace: Boolean,
): Boolean = !loading && !checkingDownloads && !running && selectedCount > 0 && enoughSpace

internal fun canStartQueue(
    loading: Boolean,
    checkingDownloads: Boolean,
    running: Boolean,
): Boolean = !loading && !checkingDownloads && !running

internal fun canRetryFailed(
    loading: Boolean,
    checkingDownloads: Boolean,
    running: Boolean,
): Boolean = canStartQueue(loading, checkingDownloads, running)

/** A restored queue must not overwrite a fetch the user already started. */
internal fun canApplyRestoredQueue(
    tracksEmpty: Boolean,
    loading: Boolean,
): Boolean = tracksEmpty && !loading

/** Pause stays usable while busy, Resume waits until the check finishes. */
internal fun canToggleRunning(
    loading: Boolean,
    checkingDownloads: Boolean,
    paused: Boolean,
): Boolean = !paused || canResumeDownload(loading, checkingDownloads, paused)

/** Folder, rename and recheck controls are frozen while busy. */
internal fun canEditPlaylist(
    loading: Boolean,
    checkingDownloads: Boolean,
    running: Boolean,
): Boolean = !loading && !checkingDownloads && !running

internal fun canResumeDownload(
    loading: Boolean,
    checkingDownloads: Boolean,
    paused: Boolean,
): Boolean = !loading && !checkingDownloads && paused

/**
 * Selection after a folder scan. Edits the user made while the scan was running
 * always win, otherwise the selection follows what is not downloaded yet.
 */
internal fun selectionAfterScan(
    selected: Set<String>,
    trackIds: Set<String>,
    downloaded: Set<String>,
    preserveSelection: Boolean,
    editedDuringScan: Boolean,
): Set<String> =
    when {
        preserveSelection -> selected - downloaded
        editedDuringScan -> selected.intersect(trackIds) - downloaded
        else -> trackIds - downloaded
    }

/** Tracks whose title or artist contains [query] (case-insensitive). */
internal fun filterTracks(
    tracks: List<Track>,
    query: String,
): List<Track> {
    val q = query.trim()
    if (q.isBlank()) return tracks
    return tracks.filter {
        it.title.contains(q, ignoreCase = true) || it.artist.contains(q, ignoreCase = true)
    }
}

/** Compact JSON form of a track list, used by intents and queue persistence. */
internal fun encodeTracks(tracks: List<Track>): String {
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
            },
        )
    }
    return array.toString()
}

internal fun decodeTracks(raw: String?): List<Track> {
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
                        thumbnailUrl = o.optString("thumb").ifBlank { null },
                    ),
                )
            }
        }
    }.getOrElse { emptyList() }
}

/**
 * Rough remaining time for the running queue based on this session's rate.
 * Null while there is not enough data to estimate.
 */
internal fun estimateRemainingMs(
    elapsedMs: Long,
    finishedSinceStart: Int,
    remaining: Int,
): Long? {
    if (elapsedMs <= 0L || finishedSinceStart <= 0 || remaining <= 0) return null
    return elapsedMs / finishedSinceStart * remaining
}

internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 MB"
    val kb = 1024.0
    val mb = kb * 1024
    val gb = mb * 1024
    return when {
        bytes >= gb -> String.format(Locale.US, "%.1f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        else -> String.format(Locale.US, "%.0f KB", bytes / kb)
    }
}

internal fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return "--:--"
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val remaining = seconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, remaining)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, remaining)
    }
}

/** First free variant of [base] ("name (1).ext", "name (2).ext", ...) not in [taken]. */
internal fun uniqueFileName(
    base: String,
    taken: Set<String>,
): String {
    if (base !in taken) return base
    val stem = base.substringBeforeLast('.', base)
    val extension = base.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
    var index = 1
    while (true) {
        val candidate = "$stem ($index)$extension"
        if (candidate !in taken) return candidate
        index++
    }
}

/**
 * Canonical form used only for comparing file names that came from different metadata
 * fetches. Saved file names are left untouched; this only affects recognition.
 */
internal fun canonicalName(name: String): String {
    val unescaped =
        name
            .replace("&nbsp;", " ")
            .replace("&#160;", " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    val normalized = java.text.Normalizer.normalize(unescaped, java.text.Normalizer.Form.NFC)
    // \p{Z} covers Unicode separators such as the ideographic space (U+3000) and
    // non-breaking space that appear in some YouTube Music titles.
    return normalized.lowercase().replace(Regex("[\\s\\p{Z}]+"), " ").trim()
}
