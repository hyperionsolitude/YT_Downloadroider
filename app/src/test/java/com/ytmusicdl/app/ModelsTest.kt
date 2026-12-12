package com.ytmusicdl.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelsTest {
    @Test
    @Suppress("StringShouldBeRawString")
    fun sanitizeFileName_replacesUnsafeCharsAndNormalizesWhitespace() {
        val input = "a\\b/c:d*e?f\"g<h>i|j  \n k"
        assertEquals("a_b_c_d_e_f_g_h_i_j k", sanitizeFileName(input))
    }

    @Test
    fun sanitizeFileName_trimsDotsAndFallsBack() {
        assertEquals("track", sanitizeFileName(" ... "))
        assertEquals("track", sanitizeFileName(""))
    }

    @Test
    fun sanitizeFileName_limitsLength() {
        val longName = "a".repeat(130)
        assertEquals(120, sanitizeFileName(longName).length)
    }

    @Test
    fun playlistFolder_sanitizesAndLimits() {
        assertEquals("My Playlist", DownloadSettings.playlistFolder("My Playlist"))
        assertEquals("A_B_C", DownloadSettings.playlistFolder("A/B:C"))
        assertEquals("Playlist", DownloadSettings.playlistFolder(" ... "))
        assertNull(DownloadSettings.playlistFolder(null))
    }

    @Test
    fun playlistFolder_limitsLength() {
        val longName = "b".repeat(90)
        assertEquals(80, DownloadSettings.playlistFolder(longName)?.length)
    }

    @Test
    fun canonicalName_decodesEntitiesAndNormalizes() {
        assertEquals("rock & roll", canonicalName(" Rock  &amp;  Roll "))
    }

    @Test
    fun canonicalName_normalizesUnicodeSeparators() {
        assertEquals("bay city", canonicalName("BAY\u3000CITY"))
        assertEquals("two words", canonicalName("two\u00a0words"))
    }

    @Test
    fun videoIdFromUrl_extractsFromCommonUrlForms() {
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=abc"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("dQw4w9WgXcQ"))
    }
}
