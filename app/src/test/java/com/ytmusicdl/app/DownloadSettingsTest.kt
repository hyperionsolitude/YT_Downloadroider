package com.ytmusicdl.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSettingsTest {
    @Test
    fun estimateBytes_audioUsesFallbackForUnknownDuration() {
        assertEquals(3L * 1024 * 1024, DownloadSettings.estimateBytes(0, DownloadMode.AUDIO))
    }

    @Test
    fun estimateBytes_videoUsesFallbackForUnknownDuration() {
        assertEquals(15L * 1024 * 1024, DownloadSettings.estimateBytes(-1, DownloadMode.VIDEO, "720p"))
    }

    @Test
    fun estimateBytes_audioScalesWithDuration() {
        assertEquals(60L * 16_000L + 220_000L, DownloadSettings.estimateBytes(60, DownloadMode.AUDIO))
    }

    @Test
    fun estimateBytes_videoQualityAffectsEstimate() {
        val low = DownloadSettings.estimateBytes(60, DownloadMode.VIDEO, "144p")
        val high = DownloadSettings.estimateBytes(60, DownloadMode.VIDEO, "720p")
        val best = DownloadSettings.estimateBytes(60, DownloadMode.VIDEO, "best")
        assertTrue(low < high)
        assertTrue(high < best)
        assertEquals(60L * (250 * 1_000L / 8L) + 300_000L, low)
    }
}
