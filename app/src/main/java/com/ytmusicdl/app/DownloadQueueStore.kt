package com.ytmusicdl.app

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Persists the active download queue (tracks, mode and per-item status) so a
 * process kill does not lose it. The restored queue is shown as paused and can
 * be resumed from the UI; partial `.parts`/`.single` data is reused.
 */
object DownloadQueueStore {
    private const val FILE_NAME = "download_queue.json"
    private const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    private val writeLock = Any()

    data class Item(
        val status: String,
        val progress: Float,
        val message: String?,
    )

    data class Snapshot(
        val tracks: List<Track>,
        val playlistName: String?,
        val mode: DownloadMode,
        val videoQuality: String?,
        val items: Map<String, Item>,
        val savedAt: Long,
    )

    fun save(
        context: Context,
        snapshot: Snapshot,
    ) {
        runCatching {
            val target = File(context.filesDir, FILE_NAME)
            val text = toJson(snapshot)
            // Atomic replace so a kill mid-write cannot leave a broken file.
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

    /** Last queue if it is recent; older leftovers are discarded. */
    fun load(context: Context): Snapshot? =
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (!file.exists()) return null
            val snapshot = fromJson(file.readText()) ?: return null
            if (System.currentTimeMillis() - snapshot.savedAt > MAX_AGE_MS) {
                file.delete()
                return null
            }
            snapshot
        }.getOrNull()

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }

    internal fun toJson(snapshot: Snapshot): String =
        JSONObject()
            .apply {
                put("savedAt", snapshot.savedAt)
                put("playlist", snapshot.playlistName ?: "")
                put("mode", snapshot.mode.name)
                put("quality", snapshot.videoQuality ?: "")
                put("tracks", encodeTracks(snapshot.tracks))
                put(
                    "items",
                    JSONObject().apply {
                        snapshot.items.forEach { (id, item) ->
                            put(
                                id,
                                JSONObject().apply {
                                    put("status", item.status)
                                    put("progress", item.progress.toDouble())
                                    if (item.message != null) put("message", item.message)
                                },
                            )
                        }
                    },
                )
            }.toString()

    internal fun fromJson(raw: String): Snapshot? =
        runCatching {
            val json = JSONObject(raw)
            val tracks = decodeTracks(json.optString("tracks"))
            if (tracks.isEmpty()) return null
            val mode =
                runCatching { DownloadMode.valueOf(json.optString("mode", "AUDIO")) }
                    .getOrDefault(DownloadMode.AUDIO)
            val itemsJson = json.optJSONObject("items") ?: JSONObject()
            val items =
                buildMap {
                    itemsJson.keys().forEach { id ->
                        val o = itemsJson.optJSONObject(id) ?: return@forEach
                        val status = o.optString("status").takeIf { it.isNotBlank() } ?: return@forEach
                        put(
                            id,
                            Item(
                                status = status,
                                progress = o.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f),
                                message = o.optString("message").takeIf { it.isNotBlank() },
                            ),
                        )
                    }
                }
            Snapshot(
                tracks = tracks,
                playlistName = json.optString("playlist").takeIf { it.isNotBlank() },
                mode = mode,
                videoQuality = json.optString("quality").takeIf { it.isNotBlank() },
                items = items,
                savedAt = json.optLong("savedAt", 0L),
            )
        }.getOrNull()
}
