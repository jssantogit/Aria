package com.music.aria.ui

import com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialCandidate
import org.junit.Assert.*
import org.junit.Test

class DiscogsGenreRecordingMemoTest {
    private fun release(id: Long) = DiscogsEditorialCandidate(
        id, id + 100, "Album $id", "Artist", 2026, listOf("CD"),
    )
    private fun proof(candidate: DiscogsEditorialCandidate) = DiscogsGenreRecordingProof(
        candidate.releaseId, "1", "11111111-1111-4111-8111-111111111111",
        "Song", candidate.artist,
    )

    @Test fun navigationAndFailedProbesCannotResetBudget() {
        var now = 0L
        val memo = DiscogsGenreRecordingMemo { now }
        val candidates = (1L..10L).map(::release)
        repeat(2) { assertEquals(candidates[it], memo.reserve("jazz", candidates)) }
        assertNull(memo.reserve("jazz", candidates))
        assertEquals(candidates[2], memo.reserve("pop", candidates))
        now += 6L * 60 * 60 * 1000
        assertEquals(candidates[0], memo.reserve("jazz", candidates))
    }

    @Test fun proofCannotSurviveEditionChangeOrRevocation() {
        val memo = DiscogsGenreRecordingMemo { 1L }
        val release = release(1)
        var authorized = true
        memo.record(release, listOf(proof(release))) { authorized }
        assertEquals(listOf(proof(release)), memo.current(listOf(release)))
        assertTrue(memo.current(listOf(release.copy(title = "Other"))).isEmpty())
        assertTrue(memo.current(emptyList()).isEmpty())
        authorized = false
        assertTrue(memo.current(listOf(release)).isEmpty())
        memo.purgeRevoked()
        authorized = true
        assertTrue(memo.current(listOf(release)).isEmpty())
    }

    @Test fun foreignAndContradictoryProofsAreRejected() {
        val memo = DiscogsGenreRecordingMemo { 1L }
        val release = release(1)
        val first = proof(release)
        memo.record(release, listOf(proof(release(2)))) { true }
        assertTrue(memo.current(listOf(release)).isEmpty())
        memo.record(release, listOf(first)) { true }
        memo.record(release, listOf(first.copy(title = "Other"))) { true }
        assertTrue(memo.current(listOf(release)).isEmpty())
    }
}
