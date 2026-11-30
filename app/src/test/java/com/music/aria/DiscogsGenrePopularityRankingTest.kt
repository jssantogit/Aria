package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import org.junit.Assert.*
import org.junit.Test

class DiscogsGenrePopularityRankingTest {
    private val a = "11111111-1111-4111-8111-111111111111"
    private val b = "22222222-2222-4222-8222-222222222222"
    private val first = DiscogsGenreRecordingProof(101, "1", a, "First", "Artist")
    private val second = DiscogsGenreRecordingProof(101, "2", b, "Second", "Artist")
    private val duplicate = first.copy(releaseId = 202)
    private val rows = listOf(first, second, duplicate)
    private val snapshot = DiscogsGenrePopularitySnapshot("jazz", rows, listOf(
        ListenBrainzPopularityEvidence.Known(a, 40, 20),
        ListenBrainzPopularityEvidence.Known(b, 80, 40),
    ))

    @Test fun measuredRecordingsAreDeduplicatedAndKeepNativeReleasePosition() {
        assertEquals(listOf(a, b), discogsGenrePopularityIds(rows))
        val ranking = currentDiscogsGenreRanking("jazz", snapshot, rows, true)
        assertEquals(listOf(second, first), ranking.map { it.proof })
        assertEquals(listOf(second, duplicate), currentDiscogsGenreRanking(
            "jazz", snapshot, listOf(second, duplicate), true,
        ).map { it.proof })
    }

    @Test fun revocationChangedGenreAndMissingProofCannotPublish() {
        assertTrue(currentDiscogsGenreRanking("pop", snapshot, rows, true).isEmpty())
        assertTrue(currentDiscogsGenreRanking("jazz", snapshot, rows, false).isEmpty())
        assertTrue(currentDiscogsGenreRanking("jazz", snapshot, emptyList(), true).isEmpty())
        assertEquals(listOf(second), currentDiscogsGenreRanking("jazz", snapshot,
            listOf(first.copy(title = "Changed"), second), true).map { it.proof })
    }

    @Test fun conflictingPositionsAndRepeatedMetricsAreRejected() {
        assertEquals(listOf(b), discogsGenrePopularityIds(listOf(
            first, first.copy(recordingMbid = b), second,
        )))
        val disputed = snapshot.copy(observations = snapshot.observations +
            ListenBrainzPopularityEvidence.Known(a, 40, 20))
        assertEquals(listOf(second), currentDiscogsGenreRanking(
            "jazz", disputed, rows, true,
        ).map { it.proof })
    }
}
