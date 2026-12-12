package com.ytmusicdl.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSettingsTest {
    @Test
    fun maxParallelDownloads_isWithinExpectedBounds() {
        val max = DownloadSettings.maxParallelDownloads()
        val cores = Runtime.getRuntime().availableProcessors()
        assertTrue(max >= DownloadSettings.DEFAULT_PARALLEL_DOWNLOADS)
        assertTrue(max >= cores)
        assertTrue(max <= 16)
        assertEquals(max.coerceIn(DownloadSettings.DEFAULT_PARALLEL_DOWNLOADS, 16), max)
    }
}
