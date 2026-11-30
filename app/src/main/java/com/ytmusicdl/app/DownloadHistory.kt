package com.ytmusicdl.app

import android.content.Context
import android.provider.MediaStore
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject

/**
 * Remembers which tracks were published successfully and checks whether their
 * files are still present in the current destination, so repeat runs of the
 * same playlist can skip them.
 */
object DownloadHistory {

    private const val TAG = "DownloadHistory"
    private const val PREFS = "download_history"
    private const val KEY_ENTRIES = "entries"

    private data class Entry(val fileName: String, val mode: DownloadMode)

    fun record(context: Context, videoId: String, fileName: String, mode: DownloadMode) {
        if (videoId.isBlank() || fileName.isBlank()) return
        runCatching {
            val entries = readEntries(context)
            entries[videoId] = Entry(fileName, mode)
            writeEntries(context, entries)
        }
    }

    fun fileNameOf(context: Context, videoId: String): String? = readEntries(context)[videoId]?.fileName

    /**
     * Video IDs whose files exist in `<destination>/<playlist folder>` right now
     * for the requested [mode]. Uses recorded history first, then falls back to
     * matching `Artist - Title` file names.
     */
    fun existingVideoIds(
        context: Context,
        playlistName: String?,
        tracks: List<Track> = emptyList(),
        mode: DownloadMode = DownloadMode.AUDIO
    ): Set<String> {
        val folder = DownloadSettings.playlistFolder(playlistName)
        val presentNames = runCatching { namesInDestination(context, folder) }
            .getOrDefault(emptySet())
        if (presentNames.isEmpty()) return emptySet()

        val downloaded = mutableSetOf<String>()
        readEntries(context).forEach { (videoId, entry) ->
            if (entry.mode == mode && entry.fileName in presentNames) downloaded += videoId
        }

        if (tracks.isNotEmpty()) {
            tracks.forEach { track ->
                if (track.videoId in downloaded) return@forEach
                val expected = sanitizeFileName("${track.artist} - ${track.title}")
                val titleOnly = sanitizeFileName(track.title)
                val match = presentNames.firstOrNull { name ->
                    modeMatchesFile(mode, name) && nameMatches(name, expected, titleOnly)
                }
                if (match != null) {
                    downloaded += track.videoId
                    // Persist the real file name so later lookups don't rely on naming.
                    record(context, track.videoId, match, mode)
                }
            }
        }
        return downloaded
    }

    private fun modeMatchesFile(mode: DownloadMode, fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (mode) {
            DownloadMode.AUDIO -> ext in setOf("m4a", "mp3", "opus", "ogg", "flac", "wav")
            DownloadMode.VIDEO -> ext in setOf("mp4", "webm", "mkv")
        }
    }

    private fun nameMatches(fileName: String, expected: String, titleOnly: String): Boolean {
        val base = fileName.substringBeforeLast('.', fileName)
        return base == expected || base.startsWith("$expected (") ||
            (titleOnly.isNotBlank() && (base == titleOnly || base.startsWith("$titleOnly (")))
    }

    private fun namesInDestination(context: Context, folder: String?): Set<String> {
        val tree = DownloadSettings.treeUri(context)
        if (tree != null) {
            val root = DocumentFile.fromTreeUri(context, tree) ?: return emptySet()
            val dir = if (folder == null) root else root.findFile(folder)?.takeIf { it.isDirectory } ?: return emptySet()
            return dir.listFiles().mapNotNull { it.name }.toSet()
        }

        val names = mutableSetOf<String>()
        val relativePath = if (folder == null) "${DownloadSettings.DEFAULT_ROOT}/" else "${DownloadSettings.DEFAULT_ROOT}/$folder/"
        val projection = arrayOf(MediaStore.Audio.Media.DISPLAY_NAME)
        val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} = ?"
        val args = arrayOf(relativePath)
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            null
        )?.use { cursor ->
            val column = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                cursor.getString(column)?.let { names += it }
            }
        }
        return names
    }

    private fun readEntries(context: Context): MutableMap<String, Entry> {
        val raw = prefs(context).getString(KEY_ENTRIES, null)
            ?: return mutableMapOf()
        return runCatching {
            val json = JSONObject(raw)
            buildMap {
                json.keys().forEach { key ->
                    val value = json.opt(key)
                    val entry = when (value) {
                        is String -> if (value.isNotBlank()) Entry(value, guessMode(value)) else null
                        is JSONObject -> {
                            val f = value.optString("f")
                            val m = runCatching { DownloadMode.valueOf(value.optString("m")) }
                                .getOrDefault(guessMode(f))
                            if (f.isNotBlank()) Entry(f, m) else null
                        }
                        else -> null
                    }
                    if (entry != null) put(key, entry)
                }
            }.toMutableMap()
        }.getOrElse { e ->
            Log.w(TAG, "Failed to parse download history; starting fresh", e)
            mutableMapOf()
        }
    }

    private fun guessMode(fileName: String): DownloadMode {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return if (ext in setOf("mp4", "mkv")) DownloadMode.VIDEO else DownloadMode.AUDIO
    }

    private fun writeEntries(context: Context, entries: Map<String, Entry>) {
        val json = JSONObject()
        entries.forEach { (id, entry) ->
            json.put(id, JSONObject().apply {
                put("f", entry.fileName)
                put("m", entry.mode.name)
            })
        }
        prefs(context).edit()
            .putString(KEY_ENTRIES, json.toString())
            .apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
