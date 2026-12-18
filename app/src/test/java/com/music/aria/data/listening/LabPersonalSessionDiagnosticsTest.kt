package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabPersonalSessionDiagnosticsTest {
    @Test fun actualExposuresNotTopKDetermineOnsetAndNovelty() {
        val start = SyntheticListeningScenario.DRIFT_AT
        val ids = setOf("a", "b", "c", "d")
        val prior = listOf(LabObservation("a", start - 200_000, start - 20_000, true, LabOutcome.COMPLETED))
        val choices = listOf("b", null, "b", "c", "d", "a", "d", "c")
        val outcomes = listOf(LabOutcome.INTERRUPTED, null, LabOutcome.COMPLETED, LabOutcome.COMPLETED,
            LabOutcome.EARLY_SKIP, LabOutcome.COMPLETED, LabOutcome.COMPLETED, LabOutcome.COMPLETED)
        val decisions = choices.mapIndexed { i, id ->
            val at = start + i * 1_000_000L
            val ranking = if (id == null) emptyList() else listOf(id) + (ids - id).sorted()
            val response = id?.let { LabObservation(it, at, at + 15_000, false, requireNotNull(outcomes[i])) }
            LabDecision(at, ranking, response, LabRankingMetrics(1.0, 1.0, 1.0))
        }
        val summary = labPersonalSessionDiagnostics(LabSimulationReport(decisions, ids.size), ids, prior) {
            if (it < start + 5_000_000L) setOf("b", "c", "d") else setOf("a", "c", "d")
        }
        assertEquals(LabPersonalSessionDiagnostics(8, 7, 3, 4, 2, 3, 3, 1), summary)
    }

    @Test fun noExposureDoesNotBecomeSuccessfulRecovery() {
        val start = SyntheticListeningScenario.START
        val ids = setOf("a")
        val decisions = (0 until 4).map { i ->
            LabDecision(start + i * 1_000_000L, emptyList(), null, LabRankingMetrics(0.0, 0.0, 0.0))
        }
        val summary = labPersonalSessionDiagnostics(LabSimulationReport(decisions, 1), ids, emptyList()) { ids }
        assertEquals(LabPersonalSessionDiagnostics(4, 0, 0, 0, null, 0, 0, 0), summary)
        try {
            labPersonalSessionDiagnostics(LabSimulationReport(decisions, 1), ids,
                listOf(LabObservation("a", start, start + 1, true, LabOutcome.COMPLETED))) { ids }
            fail("Future warmup accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
