package com.music.aria.data.catalog.metadata

import org.junit.Assert.*
import org.junit.Test

class LastFmGenreTrackEvidenceTest {
    private val mbid = "11111111-1111-4111-8111-111111111111"
    private fun row(rank: Int, id: String, title: String = "Song") =
        """{"name":"$title","mbid":"$id","artist":{"name":"Artist"},"@attr":{"rank":"$rank"}}"""
    private fun response(rows: String, tag: String = "Jazz", page: Int = 1) =
        """{"tracks":{"track":[$rows],"@attr":{"tag":"$tag","page":"$page"}}}"""

    @Test fun missingIdentifiersDoNotInventRecordingOrCompressRank() {
        val hints = requireNotNull(parseLastFmGenreTrackHints("jazz",
            response(row(1, "") + "," + row(2, mbid))))
        assertEquals(listOf(LastFmGenreTrackHint(mbid, "Song", "Artist", 2)), hints)
        assertEquals(2, lastFmGenreTrackHintRank(hints, mbid, "song", "artist"))
        assertNull(lastFmGenreTrackHintRank(hints, mbid, "Other", "Artist"))
        assertNull(lastFmGenreTrackHintRank(hints, mbid, "Song", "Other"))
    }

    @Test fun responseMustMatchTagPageAndOrderedRanks() {
        assertNull(parseLastFmGenreTrackHints("pop", response(row(1, mbid))))
        assertNull(parseLastFmGenreTrackHints("jazz", response(row(1, mbid), page = 2)))
        assertNull(parseLastFmGenreTrackHints("jazz", response(row(2, mbid))))
        assertNull(parseLastFmGenreTrackHints("jazz", """{"error":29}"""))
    }

    @Test fun duplicateMbidIsRejectedEvenWhenAnAlternateRowHasInvalidCredits() {
        val different = "22222222-2222-4222-8222-222222222222"
        val malformed = row(2, mbid).replace("Artist", "")
        val hints = requireNotNull(parseLastFmGenreTrackHints("jazz",
            response(listOf(row(1, mbid), malformed, row(3, different)).joinToString(","))))
        assertEquals(listOf(LastFmGenreTrackHint(different, "Song", "Artist", 3)), hints)
    }

    @Test fun numericOrBooleanCreditsAreNotConvertedToTrackNames() {
        val numeric = row(1, mbid).replace("\"Song\"", "123")
        val boolean = row(1, mbid).replace("\"Artist\"", "true")
        for (invalid in listOf(numeric, boolean)) {
            assertTrue(requireNotNull(parseLastFmGenreTrackHints("jazz", response(invalid))).isEmpty())
        }
        assertEquals(1, requireNotNull(parseLastFmGenreTrackHints("jazz",
            response(row(1, mbid, "123")))).size)
    }

    @Test fun competingResponseEnvelopesAreNotEvidence() {
        val first = response(row(1, mbid))
        val other = response(row(1, mbid, "Other")).replace("\"tracks\"", "\"toptracks\"")
        assertNull(parseLastFmGenreTrackHints("jazz", first.dropLast(1) + "," + other.drop(1)))
        assertEquals(1, requireNotNull(parseLastFmGenreTrackHints("jazz", other)).size)
    }

    @Test fun contradictoryOrRepeatedIdentifiersAreNotHints() {
        val hints = requireNotNull(parseLastFmGenreTrackHints("jazz",
            response(row(1, mbid) + "," + row(2, mbid, "Other"))))
        assertTrue(hints.isEmpty())
    }
}
