package com.ytmusicdl.app

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A playlist the user has fetched and wants to keep around. */
data class SavedPlaylist(
    val url: String,
    val name: String,
    val owner: String?,
    val treeUri: String?,
    val treeName: String?,
    val savedAt: Long = System.currentTimeMillis()
) {
    /** Display label requested by the user: "username(owner)/playlist_name". */
    val label: String
        get() = "${owner ?: "Unknown"}/$name"
}

/** Persists the list of saved playlists in a small JSON file in app storage. */
object PlaylistLibrary {

    private const val FILE_NAME = "saved_playlists.json"

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun load(context: Context): List<SavedPlaylist> {
        return runCatching {
            val text = file(context).takeIf { it.exists() }?.readText().orEmpty()
            if (text.isBlank()) return emptyList()
            val arr = JSONArray(text)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                SavedPlaylist(
                    url = o.getString("url"),
                    name = o.optString("name", "Playlist"),
                    owner = o.optString("owner").takeIf { it.isNotBlank() },
                    treeUri = o.optString("treeUri").takeIf { it.isNotBlank() },
                    treeName = o.optString("treeName").takeIf { it.isNotBlank() },
                    savedAt = o.optLong("savedAt", System.currentTimeMillis())
                )
            }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, playlist: SavedPlaylist) {
        val current = load(context).toMutableList()
        val index = current.indexOfFirst { it.url == playlist.url }
        if (index >= 0) current[index] = playlist else current.add(0, playlist)
        // Keep most recently used first.
        current.sortByDescending { it.savedAt }
        write(context, current)
    }

    fun delete(context: Context, url: String) {
        val current = load(context).filterNot { it.url == url }
        write(context, current)
    }

    fun updateDestination(context: Context, url: String, treeUri: String?, treeName: String?) {
        val current = load(context).toMutableList()
        val index = current.indexOfFirst { it.url == url }
        if (index < 0) return
        current[index] = current[index].copy(treeUri = treeUri, treeName = treeName, savedAt = System.currentTimeMillis())
        write(context, current)
    }

    private fun write(context: Context, list: List<SavedPlaylist>) {
        val arr = JSONArray()
        list.forEach { sp ->
            arr.put(JSONObject().apply {
                put("url", sp.url)
                put("name", sp.name)
                put("owner", sp.owner ?: "")
                put("treeUri", sp.treeUri ?: "")
                put("treeName", sp.treeName ?: "")
                put("savedAt", sp.savedAt)
            })
        }
        file(context).writeText(arr.toString(2))
    }
}
