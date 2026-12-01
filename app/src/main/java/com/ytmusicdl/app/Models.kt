package com.ytmusicdl.app

/** A single track shown in the playlist list. */
data class Track(
    val videoId: String,
    val url: String,
    val title: String,
    val artist: String,
    val durationSeconds: Long,
    val thumbnailUrl: String?
)

data class PlaylistResult(
    val name: String,
    val owner: String? = null,
    val tracks: List<Track>,
    /** Subfolder name inside the selected destination; null means save directly in it. */
    val folderName: String? = name
)

enum class DownloadMode { AUDIO, VIDEO }

/** Fully resolved track data right before download (metadata + direct media URL). */
data class ResolvedTrack(
    val title: String,
    val artist: String,
    val mediaUrl: String,
    val extension: String,
    val thumbnailUrl: String?,
    val durationSeconds: Long,
    val isVideo: Boolean = false,
    /** When set, [mediaUrl] is video-only and must be muxed with this audio stream. */
    val audioUrl: String? = null
)

internal fun cleanArtist(name: String?): String {
    val n = (name ?: "").trim()
    return if (n.endsWith(" - Topic", ignoreCase = true)) {
        n.dropLast(" - Topic".length).trim()
    } else {
        n
    }
}

internal fun videoIdFromUrl(url: String): String {
    return when {
        url.contains("v=") -> url.substringAfter("v=").substringBefore("&")
        url.contains("youtu.be/") -> url.substringAfter("youtu.be/").substringBefore("?")
        else -> url.substringAfterLast("/")
    }
}

/** Filesystem-safe track file name (without extension). */
internal fun sanitizeFileName(name: String): String {
    val cleaned = name
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('.')
    val limited = if (cleaned.length > 120) cleaned.take(120).trim() else cleaned
    return limited.ifBlank { "track" }
}

/**
 * Canonical form used only for comparing file names that came from different metadata
 * fetches. Saved file names are left untouched; this only affects recognition.
 */
internal fun canonicalName(name: String): String {
    val unescaped = name
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
    val normalized = java.text.Normalizer.normalize(unescaped, java.text.Normalizer.Form.NFC)
    return normalized.lowercase().replace(Regex("\\s+"), " ").trim()
}
