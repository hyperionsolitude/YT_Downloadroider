package com.ytmusicdl.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the name-similarity fallback used when a downloaded file has no history
 * entry. Real names are taken from the yoyoyo1 playlist, where YouTube Music
 * metadata (multiple artists, "(feat. ...)", ideographic spaces) differs from the
 * metadata used when the file was first written.
 */
class DownloadHistoryMatchTest {
    private fun score(
        fileArtist: String,
        fileTitle: String,
        trackArtist: String,
        trackTitle: String,
    ) = DownloadHistory.nameMatchScore(fileArtist, fileTitle, trackArtist, trackTitle)

    @Test
    fun isConfidentNameMatch_rejectsWeakTitleEvenWithArtist() {
        assertFalse(DownloadHistory.isConfidentNameMatch(0.9, 0.8, 1.0, 0.5, "Song"))
    }

    @Test
    fun nameMatchScore_emptyTokensStayZero() {
        val result = score("", "", "", "")
        assertEquals(0.0, result.titleScore, 0.0001)
        assertEquals(0.0, result.artistScore, 0.0001)
    }

    @Test
    fun isConfidentNameMatch_rejectsSmallMargin() {
        assertFalse(
            DownloadHistory.isConfidentNameMatch(
                score = 0.95,
                titleScore = 1.0,
                artistScore = 0.8,
                margin = 0.05,
                trackTitle = "Some Distinctive Title",
                titleTokensIdentical = true,
            ),
        )
    }

    @Test
    fun isConfidentNameMatch_titleOnlyNeedsDistinctiveTitle() {
        assertFalse(DownloadHistory.isConfidentNameMatch(0.7, 1.0, 0.0, 0.5, "You"))
        assertTrue(DownloadHistory.isConfidentNameMatch(0.7, 1.0, 0.0, 0.5, "Midnight City Lights"))
    }

    @Test
    fun isConfidentNameMatch_artistHintAcceptsLowerTitle() {
        assertTrue(DownloadHistory.isConfidentNameMatch(0.8, 0.9, 0.5, 0.2, "Song"))
        assertFalse(DownloadHistory.isConfidentNameMatch(0.8, 0.9, 0.2, 0.2, "Song"))
    }

    @Test
    fun featuredArtistOnlyInTrackTitle_stillMatches() {
        val result = score("Eminem", "Godzilla", "Eminem", "Godzilla (feat. Juice WRLD)")
        assertTrue(result.titleScore >= 0.85)
        assertTrue(result.score >= 0.78)
    }

    @Test
    fun artistWithoutSpaces_matchesSpacedArtist() {
        val result = score("CJTOPOFF", "Heaven's Gate", "Cj TopOff", "Heaven's Gate")
        assertEquals(1.0, result.titleScore, 0.0001)
        assertEquals(1.0, result.artistScore, 0.0001)
    }

    @Test
    fun ideographicSpaceInTitle_isNormalized() {
        val result =
            score(
                "Anri",
                "悲しみがとまらない I CAN'T STOP THE LONELINESS",
                "Anri",
                "悲しみがとまらない\u3000I CAN'T STOP THE LONELINESS - Kanashimi ga Tomaranai I CAN'T STOP THE LONELINESS",
            )
        assertEquals(1.0, result.titleScore, 0.0001)
        assertTrue(result.score >= 0.78)
    }

    @Test
    fun cyrillicTitle_matches() {
        val result = score("Bula", "Тлеет", "BULA", "Тлеет (feat. SVNV)")
        assertEquals(1.0, result.titleScore, 0.0001)
        assertEquals(1.0, result.artistScore, 0.0001)
    }

    @Test
    fun genericTitleWithDifferentArtist_staysBelowThreshold() {
        val result = score("Some Uploader", "You", "Different Artist", "You")
        assertEquals(1.0, result.titleScore, 0.0001)
        assertEquals(0.0, result.artistScore, 0.0001)
        assertTrue(result.score < 0.78)
    }

    @Test
    fun musicNoiseWordsAreIgnored() {
        val result = score("Artist", "Song (Official Video) [HD]", "Artist", "Song (Lyrics)")
        assertEquals(1.0, result.titleScore, 0.0001)
        assertEquals(1.0, result.artistScore, 0.0001)
    }

    @Test
    fun exactDistinctiveTitle_acceptedWhenPlaylistUsesChannelName() {
        // NewPipe exposes the uploader (stranglersofficial) as the artist, so the
        // artist score is zero while the title is an exact match.
        val accepted =
            DownloadHistory.isConfidentNameMatch(
                score = 0.7,
                titleScore = 1.0,
                artistScore = 0.0,
                margin = 0.4,
                trackTitle = "Golden Brown",
            )
        assertTrue(accepted)
    }

    @Test
    fun exactGenericTitleWithNoArtistMatch_rejected() {
        val accepted =
            DownloadHistory.isConfidentNameMatch(
                score = 0.7,
                titleScore = 1.0,
                artistScore = 0.0,
                margin = 0.4,
                trackTitle = "You",
            )
        assertFalse(accepted)
    }

    @Test
    fun shortSameTitleDifferentSong_rejectedWithoutArtistMatch() {
        // Real bug: "NO FEAR" (SAPFIR MADE IT, 1:03) in a different playlist was
        // falsely matched to a same-titled file already in the yoyoyo1 folder.
        val accepted =
            DownloadHistory.isConfidentNameMatch(
                score = 0.7,
                titleScore = 1.0,
                artistScore = 0.0,
                margin = 0.4,
                trackTitle = "NO FEAR",
            )
        assertFalse(accepted)
    }

    @Test
    fun ambiguousCandidate_rejectedEvenWithExactTitle() {
        val accepted =
            DownloadHistory.isConfidentNameMatch(
                score = 0.7,
                titleScore = 1.0,
                artistScore = 0.0,
                margin = 0.01,
                trackTitle = "Golden Brown",
            )
        assertFalse(accepted)
    }

    @Test
    fun titleOnlyException_requiresIdenticalTitleTokens() {
        // "Fear" is contained by "NO FEAR" (titleScore 1.0) but tokens differ;
        // must not be accepted as a title-only channel-name match.
        val accepted =
            DownloadHistory.isConfidentNameMatch(
                score = 0.7,
                titleScore = 1.0,
                artistScore = 0.0,
                margin = 0.4,
                trackTitle = "Fear",
                titleTokensIdentical = false,
            )
        assertFalse(accepted)
    }

    @Test
    fun durationTolerance_allowsSmallMetadataDrift() {
        // Old tolerance (max 4s / 8%) rejected 30s vs 36s (diff 6s).
        assertTrue(DownloadHistory.durationMatches(30L, 36L))
        // ~12% drift is allowed; larger drift is not.
        assertTrue(DownloadHistory.durationMatches(200L, 224L))
        assertFalse(DownloadHistory.durationMatches(200L, 230L))
    }

    @Test
    fun durationTolerance_acceptsMissingDuration() {
        assertTrue(DownloadHistory.durationMatches(null, 180L))
        assertTrue(DownloadHistory.durationMatches(180L, null))
        assertTrue(DownloadHistory.durationMatches(null, null))
        assertTrue(DownloadHistory.durationMatches(0L, 180L))
        assertTrue(DownloadHistory.durationMatches(180L, 0L))
    }

    @Test
    fun channelArtistName_doesNotBlockIdenticalTitleMatchScore() {
        // Common case: file was saved with YouTube channel/uploader artist while
        // playlist metadata provides the real song artist.
        val result = score("NFrealmusic", "The Search", "NF", "The Search")
        assertEquals(1.0, result.titleScore, 0.0001)
        // Artist differs, but the title is an exact distinctive match.
        assertTrue(result.artistScore < 0.3)
        val accepted =
            DownloadHistory.isConfidentNameMatch(
                score = result.score,
                titleScore = result.titleScore,
                artistScore = result.artistScore,
                margin = 0.4,
                trackTitle = "The Search",
                titleTokensIdentical = true,
            )
        assertTrue(accepted)
    }
}
