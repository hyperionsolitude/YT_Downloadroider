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

    fun record(context: Context, videoId: String, fileName: String) {
        if (videoId.isBlank() || fileName.isBlank()) return
        runCatching {
            val entries = readEntries(context)
            entries[videoId] = fileName
            val json = JSONObject()
            entries.forEach { (id, name) -> json.put(id, name) }
            prefs(context).edit()
                .putString(KEY_ENTRIES, json.toString())
                .apply()
        }
    }

    fun fileNameOf(context: Context, videoId: String): String? = readEntries(context)[videoId]

    /**
     * Video IDs whose files exist in `<destination>/<playlist folder>` right now.
     * Uses the recorded history first, then falls back to matching `Artist - Title`
     * so files downloaded before history existed are recognised as well.
     */
    fun existingVideoIds(
        context: Context,
        playlistName: String?,
        tracks: List<Track> = emptyList()
    ): Set<String> {
        val folder = DownloadSettings.playlistFolder(playlistName)
        val presentNames = runCatching { namesInDestination(context, folder) }
            .getOrDefault(emptySet())
        if (presentNames.isEmpty()) return emptySet()

        val downloaded = mutableSetOf<String>()
        readEntries(context).forEach { (videoId, fileName) ->
            if (fileName in presentNames) downloaded += videoId
        }

        if (tracks.isNotEmpty()) {
            tracks.forEach { track ->
                if (track.videoId in downloaded) return@forEach
                val expected = sanitizeFileName("${track.artist} - ${track.title}")
                val titleOnly = sanitizeFileName(track.title)
                val match = presentNames.firstOrNull {
                    val base = it.substringBeforeLast('.', it)
                    base == expected || base.startsWith("$expected (") ||
                        (titleOnly.isNotBlank() && (base == titleOnly || base.startsWith("$titleOnly (")))
                }
                if (match != null) {
                    downloaded += track.videoId
                    // Persist the real file name so later lookups don't rely on naming.
                    record(context, track.videoId, match)
                }
            }
        }
        return downloaded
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

    private fun readEntries(context: Context): MutableMap<String, String> {
        val raw = prefs(context).getString(KEY_ENTRIES, null)
            ?: return mutableMapOf()
        return runCatching {
            val json = JSONObject(raw)
            buildMap {
                json.keys().forEach { key ->
                    val value = json.optString(key)
                    if (value.isNotBlank()) put(key, value)
                }
            }.toMutableMap()
        }.getOrElse { e ->
            Log.w(TAG, "Failed to parse download history; starting fresh", e)
            mutableMapOf()
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
