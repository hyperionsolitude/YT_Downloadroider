package com.ytmusicdl.app

import android.content.Context
import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A playlist the user has fetched and wants to keep around. */
@Immutable
data class SavedPlaylist(
    val url: String,
    val name: String,
    val owner: String?,
    val treeUri: String?,
    val treeName: String?,
    val savedAt: Long = System.currentTimeMillis(),
) {
    /** Display label: "owner/name", or just name when they are the same. */
    val label: String
        get() = if (!owner.isNullOrBlank() && owner != name) "$owner/$name" else name
}

/** Persists the list of saved playlists in a small JSON file in app storage. */
object PlaylistLibrary {
    private const val FILE_NAME = "saved_playlists.json"
    private val writeLock = Any()

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun normalizeUrl(url: String): String =
        runCatching {
            val u = java.net.URI(url)
            val params =
                u.query
                    ?.split('&')
                    ?.filter { it.isNotBlank() }
                    .orEmpty()
            val list = params.filter { it.startsWith("list=", ignoreCase = true) }
            val query =
                when {
                    list.isNotEmpty() -> list.joinToString("&")
                    else -> {
                        val v = params.filter { it.startsWith("v=", ignoreCase = true) }
                        if (v.isNotEmpty()) v.joinToString("&") else u.query
                    }
                }
            java.net.URI(u.scheme, u.authority, u.path, query?.takeIf { it.isNotBlank() }, null).toString()
        }.getOrDefault(url)

    fun load(context: Context): List<SavedPlaylist> {
        return runCatching {
            val text = file(context).takeIf { it.exists() }?.readText().orEmpty()
            if (text.isBlank()) return emptyList()
            val arr = JSONArray(text)
            val list =
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    SavedPlaylist(
                        url = normalizeUrl(o.getString("url")),
                        name = o.optString("name", "Playlist"),
                        owner = o.optString("owner").takeIf { it.isNotBlank() },
                        treeUri = o.optString("treeUri").takeIf { it.isNotBlank() },
                        treeName = o.optString("treeName").takeIf { it.isNotBlank() },
                        savedAt = o.optLong("savedAt", System.currentTimeMillis()),
                    )
                }
            val seen = mutableSetOf<String>()
            list.sortedByDescending { it.savedAt }.filter { sp ->
                val key = "${sp.label}|${sp.url}|${sp.treeUri}|${sp.treeName}"
                if (key in seen) {
                    false
                } else {
                    seen.add(key)
                    true
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(
        context: Context,
        playlist: SavedPlaylist,
    ) {
        val normalized = playlist.copy(url = normalizeUrl(playlist.url))
        val current = load(context).toMutableList()
        val index =
            current.indexOfFirst {
                it.label == normalized.label &&
                    normalizeUrl(it.url) == normalized.url &&
                    it.treeUri == normalized.treeUri &&
                    it.treeName == normalized.treeName
            }
        if (index >= 0) {
            current[index] = normalized.copy(savedAt = System.currentTimeMillis())
        } else {
            current.add(0, normalized)
        }
        current.sortByDescending { it.savedAt }
        write(context, current)
    }

    fun delete(
        context: Context,
        url: String,
    ) {
        val normalized = normalizeUrl(url)
        val current = load(context).filterNot { normalizeUrl(it.url) == normalized }
        write(context, current)
    }

    fun updateDestination(
        context: Context,
        url: String,
        treeUri: String?,
        treeName: String?,
    ) {
        val normalized = normalizeUrl(url)
        val current = load(context).toMutableList()
        val index = current.indexOfFirst { normalizeUrl(it.url) == normalized }
        if (index < 0) return
        current[index] = current[index].copy(treeUri = treeUri, treeName = treeName, savedAt = System.currentTimeMillis())
        write(context, current)
    }

    private fun write(
        context: Context,
        list: List<SavedPlaylist>,
    ) {
        val arr = JSONArray()
        list.forEach { sp ->
            arr.put(
                JSONObject().apply {
                    put("url", sp.url)
                    put("name", sp.name)
                    put("owner", sp.owner ?: "")
                    put("treeUri", sp.treeUri ?: "")
                    put("treeName", sp.treeName ?: "")
                    put("savedAt", sp.savedAt)
                },
            )
        }
        val target = file(context)
        val text = arr.toString(2)
        // Atomic replace: readers (and a second writer) never see a partial file.
        synchronized(writeLock) {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.writeText(text)
                tmp.delete()
            }
        }
    }
}
