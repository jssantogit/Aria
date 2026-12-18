package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabExposureDiversityTest {
    private val credits = mapOf("a" to "x", "b" to "x", "c" to "y", "d" to "z")
    private fun decision(id: String?, index: Int, ranking: List<String>): LabDecision {
        val at = SyntheticListeningScenario.START + index * SyntheticListeningScenario.DAY
        val response = id?.let { LabObservation(it, at, at + 180_000L, false, LabOutcome.COMPLETED) }
        return LabDecision(at, ranking, response, LabRankingMetrics(0.0, null, null))
    }

    @Test fun distinguishesRepeatedArtistFromUniqueTracks() {
        val report = LabSimulationReport(listOf(
            decision("a", 0, listOf("a", "b", "c", "d")),
            decision("b", 1, listOf("b", "a", "c", "d")),
            decision("c", 2, listOf("c", "d", "a", "b")),
        ), credits.size)
        val row = labExposureDiversity(report, credits, 2)
        assertEquals(3, row.uniqueRecordings)
        assertEquals(2, row.uniqueArtists)
        assertEquals(0.5, requireNotNull(row.consecutiveArtistRepeatRate), 1e-12)
        assertEquals(2.0 / 3.0, row.meanTopKArtistCoverage, 1e-12)
        assertTrue(row.normalizedArtistEntropy in 0.0..1.0)
    }

    @Test fun abstentionsDoNotInventArtistsOrTransitions() {
        val report = LabSimulationReport(listOf(decision(null, 0, emptyList())), credits.size)
        val row = labExposureDiversity(report, credits)
        assertEquals(0, row.exposures)
        assertEquals(0, row.uniqueArtists)
        assertNull(row.consecutiveArtistRepeatRate)
        assertEquals(0.0, row.normalizedArtistEntropy, 0.0)
        assertEquals(0.0, row.meanTopKArtistCoverage, 0.0)
        try {
            labExposureDiversity(LabSimulationReport(listOf(decision("a", 0, listOf("b"))), credits.size), credits)
            fail("Invalid exposure accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
