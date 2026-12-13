package com.ytmusicdl.app

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistLibraryTest {
    @Test
    fun normalizeUrl_keepsPlaylistListAndDropsTrackingParams() {
        assertEquals(
            "https://music.youtube.com/playlist?list=PL123",
            PlaylistLibrary.normalizeUrl("https://music.youtube.com/playlist?list=PL123&si=abc&feature=share"),
        )
    }

    @Test
    fun normalizeUrl_prefersListWhenVideoAndListPresent() {
        assertEquals(
            "https://www.youtube.com/watch?list=PL123",
            PlaylistLibrary.normalizeUrl("https://www.youtube.com/watch?v=abcDEF12345&list=PL123&index=2&si=x"),
        )
    }

    @Test
    fun normalizeUrl_keepsVideoIdWhenNoList() {
        assertEquals(
            "https://www.youtube.com/watch?v=abcDEF12345",
            PlaylistLibrary.normalizeUrl("https://www.youtube.com/watch?v=abcDEF12345&si=x&pp=abc"),
        )
    }

    @Test
    fun normalizeUrl_returnsOriginalForInvalidUri() {
        assertEquals("not a uri %%%", PlaylistLibrary.normalizeUrl("not a uri %%%"))
    }
}
