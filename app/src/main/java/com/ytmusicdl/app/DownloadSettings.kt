package com.ytmusicdl.app

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File

/**
 * Remembers where finished tracks should go. By default they land in
 * `Music/<playlist name>` via MediaStore; the user can pick any folder
 * through the Storage Access Framework instead.
 */
object DownloadSettings {

    private const val PREFS = "download_settings"
    private const val KEY_TREE_URI = "tree_uri"
    private const val KEY_TREE_NAME = "tree_name"

    const val DEFAULT_ROOT = "Music"

    fun treeUri(context: Context): Uri? {
        val raw = prefs(context).getString(KEY_TREE_URI, null)
        return raw?.takeIf { it.isNotBlank() }?.let(Uri::parse)
    }

    fun folderName(context: Context): String? = prefs(context).getString(KEY_TREE_NAME, null)

    fun setDestination(context: Context, uri: Uri?, name: String?) {
        prefs(context).edit().apply {
            if (uri == null) {
                remove(KEY_TREE_URI)
                remove(KEY_TREE_NAME)
            } else {
                putString(KEY_TREE_URI, uri.toString())
                putString(KEY_TREE_NAME, name)
            }
        }.apply()
    }

    fun resolveFolderName(context: Context, uri: Uri): String? =
        runCatching { DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull()

    /**
     * Best-effort filesystem path for a SAF tree on primary or removable storage.
     * Used only to ask the media scanner to index files written through SAF.
     */
    fun treeFilePath(context: Context, uri: Uri): String? = runCatching {
        val docId = android.provider.DocumentsContract.getTreeDocumentId(uri)
        val volume = docId.substringBefore(':', "")
        val relative = docId.substringAfter(':', "")
        if (volume.isBlank()) return@runCatching null

        val root = if (volume.equals("primary", ignoreCase = true)) {
            android.os.Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume"
        }
        val path = File(root, relative)
        if (path.exists()) path.absolutePath else null
    }.getOrNull()

    /** Directory name derived from the playlist title. */
    fun playlistFolder(playlistName: String?): String {
        val cleaned = (playlistName ?: "")
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
        val limited = if (cleaned.length > 80) cleaned.take(80).trim() else cleaned
        return limited.ifBlank { "Playlist" }
    }

    /** Human readable destination shown in the UI and notifications. */
    fun displayPath(context: Context, playlistName: String?): String {
        val folder = playlistFolder(playlistName)
        val root = folderName(context)?.takeIf { it.isNotBlank() } ?: DEFAULT_ROOT
        return "$root/$folder"
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
