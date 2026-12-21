package com.ytmusicdl.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadQueueStoreTest {
    private val snapshot =
        DownloadQueueStore.Snapshot(
            tracks =
                listOf(
                    Track("a", "https://youtu.be/a", "Title", "Artist", 123, null),
                    Track("b", "u", "Other", "Artist", 45, "https://img"),
                ),
            playlistName = "My List",
            mode = DownloadMode.VIDEO,
            videoQuality = "720p",
            items =
                mapOf(
                    "a" to DownloadQueueStore.Item("DONE", 1f, null),
                    "b" to DownloadQueueStore.Item("PAUSED", 0.5f, "Paused"),
                ),
            savedAt = 1234567890L,
        )

    @Test
    fun snapshot_roundTrips() {
        assertEquals(snapshot, DownloadQueueStore.fromJson(DownloadQueueStore.toJson(snapshot)))
    }

    @Test
    fun fromJson_rejectsBrokenOrEmptyQueues() {
        assertNull(DownloadQueueStore.fromJson("not json"))
        assertNull(DownloadQueueStore.fromJson("{}"))
        assertNull(
            DownloadQueueStore.fromJson(
                DownloadQueueStore.toJson(snapshot.copy(tracks = emptyList())),
            ),
        )
    }

    @Test
    fun fromJson_keepsUnknownItemStatusForTheRestoreFilter() {
        val json = DownloadQueueStore.toJson(snapshot).replace("\"DONE\"", "\"WHATEVER\"")
        val decoded = DownloadQueueStore.fromJson(json)!!
        assertEquals(setOf("a", "b"), decoded.items.keys)
        assertEquals("WHATEVER", decoded.items["a"]!!.status)
    }
}
