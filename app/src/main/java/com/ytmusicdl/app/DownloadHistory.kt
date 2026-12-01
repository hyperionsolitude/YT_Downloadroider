package com.ytmusicdl.app

import android.content.Context
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.edit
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

    private data class Entry(
        val fileName: String,
        val mode: DownloadMode,
    )

    /** One entry per video and mode, so an audio and video copy can coexist. */
    private fun keyOf(
        videoId: String,
        mode: DownloadMode,
    ) = "$videoId:${mode.name}"

    @Synchronized
    fun record(
        context: Context,
        videoId: String,
        fileName: String,
        mode: DownloadMode,
    ) {
        if (videoId.isBlank() || fileName.isBlank()) return
        runCatching {
            val entries = readEntries(context)
            entries[keyOf(videoId, mode)] = Entry(fileName, mode)
            writeEntries(context, entries)
        }.onFailure { Log.w(TAG, "Could not record downloaded file $fileName", it) }
    }

    fun fileNameOf(
        context: Context,
        videoId: String,
    ): String? {
        val entries = readEntries(context)
        return entries[keyOf(videoId, DownloadMode.AUDIO)]?.fileName
            ?: entries[keyOf(videoId, DownloadMode.VIDEO)]?.fileName
            ?: entries[videoId]?.fileName
    }

    /**
     * Drops entries whose files no longer exist anywhere in the current destination.
     * Called once when the UI starts so deleted test downloads do not linger as
     * phantom "downloaded" entries. A failed/empty scan never rewrites history.
     */
    @Synchronized
    fun pruneMissing(context: Context) {
        runCatching {
            val allNames = allNamesInDestination(context)
            if (allNames.isEmpty()) {
                Log.d(TAG, "Skipping history cleanup: destination scan returned no files")
                return
            }
            val keys = allNames.map { canonicalName(it) }.toSet()
            val entries = readEntries(context)
            val kept =
                entries.filter { (_, entry) ->
                    entry.fileName in allNames || canonicalName(entry.fileName) in keys
                }
            if (kept.size != entries.size) {
                writeEntries(context, kept)
                Log.i(TAG, "Pruned ${entries.size - kept.size} stale history entries")
            }
        }.onFailure { Log.w(TAG, "Could not clean download history", it) }
    }

    /**
     * Video IDs whose files exist in `<destination>/<playlist folder>` right now
     * for the requested [mode]. Uses recorded history first, then falls back to
     * matching `Artist - Title` file names.
     */
    fun existingVideoIds(
        context: Context,
        playlistName: String?,
        tracks: List<Track> = emptyList(),
        mode: DownloadMode = DownloadMode.AUDIO,
    ): Set<String> {
        val folder = DownloadSettings.playlistFolder(playlistName)
        val presentNames =
            runCatching { namesInDestination(context, folder, mode) }
                .getOrDefault(emptySet())
        if (presentNames.isEmpty()) {
            Log.d(TAG, "Destination folder '$folder' has no files; nothing can be recognized")
            return emptySet()
        }

        // Canonical keys absorb naming drift between separate metadata fetches:
        // HTML entities, Unicode composition and letter case.
        val presentByKey = presentNames.associateBy { canonicalName(it) }
        val entries = readEntries(context)
        val wanted = tracks.takeIf { it.isNotEmpty() }?.map { it.videoId }?.toSet()
        val downloaded = mutableSetOf<String>()
        entries.forEach { (key, entry) ->
            if (entry.mode != mode) return@forEach
            // New keys are "<videoId>:<MODE>"; plain keys are legacy entries.
            val videoId = key.substringBeforeLast(':', key)
            if (wanted != null && videoId !in wanted) return@forEach
            val actual =
                if (entry.fileName in presentNames) {
                    entry.fileName
                } else {
                    presentByKey[canonicalName(entry.fileName)]
                }
            if (actual != null && modeMatchesFile(mode, actual)) downloaded += videoId
        }

        if (tracks.isNotEmpty()) {
            tracks.forEach { track ->
                if (track.videoId in downloaded) return@forEach
                val expected = canonicalName(sanitizeFileName("${track.artist} - ${track.title}"))
                val titleOnly = canonicalName(sanitizeFileName(track.title))
                val match =
                    presentNames.firstOrNull { name ->
                        modeMatchesFile(mode, name) && nameMatches(name, expected, titleOnly)
                    }
                if (match != null) {
                    downloaded += track.videoId
                    // Persist the real file name so later lookups don't rely on naming.
                    record(context, track.videoId, match, mode)
                }
            }
        }
        Log.d(TAG, "folder='$folder' files=${presentNames.size} history=${entries.size} recognized=${downloaded.size}")
        return downloaded
    }

    private fun modeMatchesFile(
        mode: DownloadMode,
        fileName: String,
    ): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (mode) {
            DownloadMode.AUDIO -> ext in setOf("m4a", "mp3", "opus", "ogg", "flac", "wav")
            DownloadMode.VIDEO -> ext in setOf("mp4", "webm", "mkv")
        }
    }

    private fun nameMatches(
        fileName: String,
        expected: String,
        titleOnly: String,
    ): Boolean {
        val base = canonicalName(fileName.substringBeforeLast('.', fileName))
        return base == expected ||
            base.startsWith("$expected (") ||
            (titleOnly.isNotBlank() && (base == titleOnly || base.startsWith("$titleOnly (")))
    }

    /** All file names under the current destination tree (used only for cleanup). */
    private fun allNamesInDestination(context: Context): Set<String> {
        val tree = DownloadSettings.treeUri(context)
        if (tree != null) {
            val root = DocumentFile.fromTreeUri(context, tree) ?: return emptySet()
            val names = mutableSetOf<String>()

            fun walk(
                dir: DocumentFile,
                depth: Int,
            ) {
                if (depth > 4) return
                dir.listFiles().forEach { file ->
                    if (file.isDirectory) walk(file, depth + 1) else file.name?.let { names += it }
                }
            }
            walk(root, 0)
            return names
        }

        val names = mutableSetOf<String>()
        context.contentResolver
            .query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val column = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) cursor.getString(column)?.let { names += it }
            }
        return names
    }

    private fun namesInDestination(
        context: Context,
        folder: String?,
        mode: DownloadMode,
    ): Set<String> {
        val tree = DownloadSettings.treeUri(context)
        if (tree != null) {
            val root = DocumentFile.fromTreeUri(context, tree) ?: return emptySet()
            val dir = if (folder == null) root else root.findFile(folder)?.takeIf { it.isDirectory } ?: return emptySet()
            return dir.listFiles().mapNotNull { it.name }.toSet()
        }

        val names = mutableSetOf<String>()
        val root = if (mode == DownloadMode.VIDEO) "Movies" else DownloadSettings.DEFAULT_ROOT
        val relativePath = if (folder == null) "$root/" else "$root/$folder/"
        val projection = arrayOf(MediaStore.Files.FileColumns.DISPLAY_NAME)
        val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ?"
        val args = arrayOf(relativePath)
        context.contentResolver
            .query(
                MediaStore.Files.getContentUri("external"),
                projection,
                selection,
                args,
                null,
            )?.use { cursor ->
                val column = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    cursor.getString(column)?.let { names += it }
                }
            }
        return names
    }

    private fun readEntries(context: Context): MutableMap<String, Entry> {
        val raw =
            prefs(context).getString(KEY_ENTRIES, null)
                ?: return mutableMapOf()
        return runCatching {
            val json = JSONObject(raw)
            buildMap {
                json.keys().forEach { key ->
                    val value = json.opt(key)
                    val entry =
                        when (value) {
                            is String -> if (value.isNotBlank()) Entry(value, guessMode(value)) else null
                            is JSONObject -> {
                                val f = value.optString("f")
                                val m =
                                    runCatching { DownloadMode.valueOf(value.optString("m")) }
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

    private fun writeEntries(
        context: Context,
        entries: Map<String, Entry>,
    ) {
        val json = JSONObject()
        entries.forEach { (id, entry) ->
            json.put(
                id,
                JSONObject().apply {
                    put("f", entry.fileName)
                    put("m", entry.mode.name)
                },
            )
        }
        // Synchronous write: downloads run in parallel, and a kill right after a
        // successful publish must not lose the entry for that track.
        prefs(context).edit(commit = true) {
            putString(KEY_ENTRIES, json.toString())
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
