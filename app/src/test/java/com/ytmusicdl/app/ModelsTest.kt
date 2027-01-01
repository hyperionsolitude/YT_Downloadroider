package com.ytmusicdl.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    @Test
    fun cleanArtist_removesTopicSuffix() {
        assertEquals("Artist Name", cleanArtist("Artist Name - Topic"))
        assertEquals("Artist Name", cleanArtist("Artist Name - topic"))
        assertEquals("Artist Name", cleanArtist("  Artist Name  "))
        assertEquals("", cleanArtist(null))
    }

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
    fun sanitizeFileName_preservesUnicodeText() {
        assertEquals("Café ☕", sanitizeFileName("Café ☕"))
        assertEquals("東京 song", sanitizeFileName("東京 song"))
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
        assertEquals("a b", canonicalName("a&nbsp;b"))
        assertEquals("a b", canonicalName("a&#160;b"))
    }

    @Test
    fun canonicalName_decodesQuotedAndBracketEntities() {
        assertEquals("he said \"hi\"", canonicalName("he said &quot;hi&quot;"))
        assertEquals("it's fine", canonicalName("it&#39;s fine"))
        assertEquals("it's fine", canonicalName("it&apos;s fine"))
        assertEquals("<tag>", canonicalName("&lt;tag&gt;"))
    }

    @Test
    fun canonicalName_normalizesUnicodeSeparators() {
        assertEquals("bay city", canonicalName("BAY\u3000CITY"))
        assertEquals("two words", canonicalName("two\u00a0words"))
    }

    @Test
    fun canonicalName_handlesEmptyAndPunctuation() {
        assertEquals("", canonicalName(""))
        assertEquals("ac/dc", canonicalName("AC/DC"))
        assertEquals("don't stop", canonicalName("Don't Stop"))
    }

    @Test
    fun videoIdFromUrl_extractsFromCommonUrlForms() {
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=abc"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://www.youtube.com/watch?si=x&v=dQw4w9WgXcQ&list=PLy"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://youtu.be/dQw4w9WgXcQ?si=abc"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://www.youtube.com/shorts/dQw4w9WgXcQ?feature=share"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://www.youtube.com/live/dQw4w9WgXcQ?si=abc"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://www.youtube.com/embed/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("https://www.youtube.com/v/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", videoIdFromUrl("dQw4w9WgXcQ"))
    }

    @Test
    fun looksLikeYouTubeUrl_acceptsCommonHosts() {
        assertTrue(looksLikeYouTubeUrl("https://www.youtube.com/watch?v=abc"))
        assertTrue(looksLikeYouTubeUrl("https://music.youtube.com/playlist?list=PLx"))
        assertTrue(looksLikeYouTubeUrl("https://youtu.be/abc"))
        assertTrue(looksLikeYouTubeUrl("https://m.youtube.com/shorts/abc"))
        assertTrue(looksLikeYouTubeUrl("https://WWW.YOUTUBE.COM/watch?v=abc"))
        assertFalse(looksLikeYouTubeUrl("https://example.com/watch?v=abc"))
        assertFalse(looksLikeYouTubeUrl("https://notyoutube.com/watch?v=abc"))
        assertFalse(looksLikeYouTubeUrl("https://youtube.com.evil.com/watch?v=abc"))
        assertFalse(looksLikeYouTubeUrl("file://youtube.com/watch?v=abc"))
    }

    @Test
    fun extractYouTubeUrl_findsUrlInSharedText() {
        assertEquals(
            "https://www.youtube.com/watch?v=abc123",
            extractYouTubeUrl("Check this out https://www.youtube.com/watch?v=abc123"),
        )
        assertEquals(
            "https://youtu.be/abc123",
            extractYouTubeUrl("https://youtu.be/abc123)"),
        )
        assertEquals(
            "https://music.youtube.com/playlist?list=PL123",
            extractYouTubeUrl("<https://music.youtube.com/playlist?list=PL123>"),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=abc123&list=PL1",
            extractYouTubeUrl("Check https://www.youtube.com/watch?v=abc123&amp;list=PL1 now"),
        )
        assertEquals(
            "http://www.youtube.com/watch?v=abc123",
            extractYouTubeUrl("http://www.youtube.com/watch?v=abc123"),
        )
        assertNull(extractYouTubeUrl("no link here"))
    }

    @Test
    fun themeMode_parsesStoredValues() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.from(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.from("nonsense"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.from("system"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.from("LIGHT"))
        assertEquals(ThemeMode.DARK, ThemeMode.from(" dark "))
    }

    @Test
    fun normalizeYouTubeLink_canonicalizesLinks() {
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            normalizeYouTubeLink("https://youtu.be/dQw4w9WgXcQ?si=abc"),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            normalizeYouTubeLink("https://music.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
        assertEquals(
            "https://www.youtube.com/playlist?list=PL123",
            normalizeYouTubeLink("https://music.youtube.com/playlist?list=PL123&si=xyz"),
        )
        assertEquals(
            "https://www.youtube.com/playlist?list=PL123",
            normalizeYouTubeLink("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PL123"),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            normalizeYouTubeLink("https://www.youtube.com/shorts/dQw4w9WgXcQ?feature=share"),
        )
        assertEquals("https://example.com/x", normalizeYouTubeLink("https://example.com/x"))
        assertEquals("not a link", normalizeYouTubeLink("  not a link  "))
    }

    @Test
    fun sortTracks_ordersByMode() {
        val a = Track("a", "u", "Beta", "x", 300, null)
        val b = Track("b", "u", "alpha", "x", 100, null)
        val c = Track("c", "u", "Gamma", "x", 0, null)
        val tracks = listOf(a, b, c)
        assertEquals(tracks, sortTracks(tracks, SortMode.PLAYLIST))
        assertEquals(listOf(b, a, c), sortTracks(tracks, SortMode.TITLE))
        assertEquals(listOf(b, a, c), sortTracks(tracks, SortMode.DURATION))
    }

    @Test
    fun allSelectableSelected_ignoresDownloadedTracks() {
        val tracks =
            listOf(
                Track("a", "u", "A", "x", 1, null),
                Track("b", "u", "B", "x", 1, null),
            )
        assertFalse(allSelectableSelected(tracks, emptySet(), emptySet()))
        assertTrue(allSelectableSelected(tracks, setOf("a", "b"), emptySet()))
        assertFalse(allSelectableSelected(tracks, setOf("a"), emptySet()))
        assertTrue(allSelectableSelected(tracks, setOf("a"), setOf("b")))
        assertFalse(allSelectableSelected(tracks, emptySet(), setOf("a", "b")))
    }

    @Test
    fun filterTracks_matchesTitleOrArtist() {
        val tracks =
            listOf(
                Track("a", "u", "Golden Brown", "The Stranglers", 200, null),
                Track("b", "u", "NO FEAR", "SAPFIR MADE IT", 60, null),
            )
        assertEquals(tracks, filterTracks(tracks, "  "))
        assertEquals(listOf(tracks[0]), filterTracks(tracks, "golden"))
        assertEquals(listOf(tracks[1]), filterTracks(tracks, "sapfir"))
        assertEquals(emptyList<Track>(), filterTracks(tracks, "nothing"))
    }

    @Test
    fun trackJson_roundTrips() {
        val tracks =
            listOf(
                Track("a", "https://youtu.be/a", "Title", "Artist", 123, null),
                Track("b", "u", "T", "", 45, "https://img"),
            )
        assertEquals(tracks, decodeTracks(encodeTracks(tracks)))
    }

    @Test
    fun decodeTracks_handlesMissingOrBrokenInput() {
        assertEquals(emptyList<Track>(), decodeTracks(null))
        assertEquals(emptyList<Track>(), decodeTracks(""))
        assertEquals(emptyList<Track>(), decodeTracks("not json"))
    }

    @Test
    fun formatDuration_handlesMinutesAndHours() {
        assertEquals("--:--", formatDuration(0))
        assertEquals("0:05", formatDuration(5))
        assertEquals("3:07", formatDuration(187))
        assertEquals("1:02:03", formatDuration(3723))
    }

    @Test
    fun estimateRemainingMs_needsProgress() {
        assertNull(estimateRemainingMs(0, 1, 9))
        assertNull(estimateRemainingMs(1000, 0, 9))
        assertNull(estimateRemainingMs(1000, 1, 0))
        assertEquals(18_000L, estimateRemainingMs(2_000, 1, 9))
        assertEquals(4_000L, estimateRemainingMs(4_000, 2, 2))
    }

    @Test
    fun formatBytes_usesReadableUnits() {
        assertEquals("0 MB", formatBytes(0))
        assertEquals("512 KB", formatBytes(512L * 1024))
        assertEquals("1.5 MB", formatBytes((1.5 * 1024 * 1024).toLong()))
        assertEquals("2.0 GB", formatBytes(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun uniqueFileName_avoidsTakenNames() {
        assertEquals("song.m4a", uniqueFileName("song.m4a", emptySet()))
        assertEquals("song (1).m4a", uniqueFileName("song.m4a", setOf("song.m4a")))
        assertEquals("song (2).m4a", uniqueFileName("song.m4a", setOf("song.m4a", "song (1).m4a")))
        assertEquals("song (1)", uniqueFileName("song", setOf("song")))
    }

    @Test
    fun downloadGuards_blockWhileCheckingOrLoading() {
        assertTrue(canStartDownload(false, false, false, 3, true))
        assertFalse(canStartDownload(true, false, false, 3, true))
        assertFalse(canStartDownload(false, true, false, 3, true))
        assertFalse(canStartDownload(false, false, true, 3, true))
        assertFalse(canStartDownload(false, false, false, 0, true))
        assertFalse(canStartDownload(false, false, false, 3, false))

        assertTrue(canRetryFailed(false, false, false))
        assertFalse(canRetryFailed(true, false, false))
        assertFalse(canRetryFailed(false, true, false))
        assertFalse(canRetryFailed(false, false, true))

        assertTrue(canResumeDownload(false, false, true))
        assertFalse(canResumeDownload(true, false, true))
        assertFalse(canResumeDownload(false, true, true))
        assertFalse(canResumeDownload(false, false, false))

        assertTrue(canStartQueue(false, false, false))
        assertFalse(canStartQueue(true, false, false))
        assertFalse(canStartQueue(false, true, false))
        assertFalse(canStartQueue(false, false, true))

        assertTrue(canToggleRunning(false, false, paused = false))
        assertTrue(canToggleRunning(true, true, paused = false))
        assertTrue(canToggleRunning(false, false, paused = true))
        assertFalse(canToggleRunning(true, false, paused = true))
        assertFalse(canToggleRunning(false, true, paused = true))

        assertTrue(canEditPlaylist(false, false, false))
        assertFalse(canEditPlaylist(true, false, false))
        assertFalse(canEditPlaylist(false, true, false))
        assertFalse(canEditPlaylist(false, false, true))
    }

    @Test
    fun selectionAfterScan_keepsEditsMadeDuringTheScan() {
        val ids = setOf("a", "b", "c")
        // User cleared or picked tracks while the folder scan was running.
        assertEquals(emptySet<String>(), selectionAfterScan(emptySet(), ids, setOf("a"), preserveSelection = false, editedDuringScan = true))
        assertEquals(setOf("b"), selectionAfterScan(setOf("a", "b"), ids, setOf("a"), preserveSelection = false, editedDuringScan = true))
        // No edits: reset to everything missing, or keep the old selection.
        assertEquals(setOf("b", "c"), selectionAfterScan(setOf("a"), ids, setOf("a"), preserveSelection = false, editedDuringScan = false))
        assertEquals(setOf("b"), selectionAfterScan(setOf("a", "b"), ids, setOf("a"), preserveSelection = true, editedDuringScan = false))
        // Downloaded tracks are never selected.
        assertEquals(setOf("b", "c"), selectionAfterScan(setOf("a", "b", "c"), ids, setOf("a"), preserveSelection = true, editedDuringScan = false))
    }

    @Test
    fun canApplyRestoredQueue_doesNotOverwriteAFetch() {
        assertTrue(canApplyRestoredQueue(tracksEmpty = true, loading = false))
        assertFalse(canApplyRestoredQueue(tracksEmpty = false, loading = false))
        assertFalse(canApplyRestoredQueue(tracksEmpty = true, loading = true))
        assertFalse(canApplyRestoredQueue(tracksEmpty = false, loading = true))
    }

    @Test
    fun extractYouTubeUrl_skipsNonYouTubeLinks() {
        assertEquals(
            "https://youtu.be/second",
            extractYouTubeUrl("first https://example.com/a then https://youtu.be/second"),
        )
    }
}
