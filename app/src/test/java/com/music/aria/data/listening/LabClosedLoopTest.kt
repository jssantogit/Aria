package com.music.aria.data.listening

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LabClosedLoopTest {
    @Test
    fun identicalPoliciesReplayIdenticallyAndSeeOnlyPriorObservations() = runTest {
        val scenario = SyntheticListeningScenario.generate(LabSplit.VALIDATION, 12, LabProfile.DRIFT)
        val loop = LabClosedLoop(scenario)
        val start = SyntheticListeningScenario.DRIFT_AT
        suspend fun runPolicy(): LabSimulationReport {
            val snapshots = mutableListOf<LabDecisionRequest>()
            val report = loop.run(start, steps = 12) { request ->
                assertTrue(request.observed.all { it.endedAt < request.cutoff })
                snapshots.add(request)
                listOf(request.eligible.sorted().first())
            }
            val warmup = scenario.observedBefore(start)
            for ((index, request) in snapshots.withIndex()) {
                assertEquals(warmup + report.decisions.take(index).mapNotNull { it.response }, request.observed)
            }
            return report
        }
        val a = runPolicy()
        val b = runPolicy()
        assertEquals(a, b)
        assertEquals(12, a.exposures)
        assertEquals(1, a.distinctExposures)
        assertEquals(1.0 / 48, a.coverage, 1e-12)
        assertEquals(a.exposures, a.completions + a.skips + a.interruptions)
    }

    @Test
    fun rotationAndAbstentionHaveDifferentExposureCoverage() = runTest {
        val scenario = SyntheticListeningScenario.generate(LabSplit.CALIBRATION, 8, LabProfile.ECLECTIC)
        val loop = LabClosedLoop(scenario)
        val start = SyntheticListeningScenario.START
        val abstain = loop.run(start, steps = 8) { emptyList() }
        var index = 0
        val rotate = loop.run(start, steps = 8) { request ->
            listOf(request.eligible.sorted()[index++])
        }
        assertEquals(8, abstain.abstentions)
        assertEquals(0, abstain.exposures)
        assertEquals(0.0, abstain.coverage, 1e-12)
        assertNull(abstain.completionRate)
        assertNull(abstain.skipRate)
        assertEquals(8, rotate.distinctExposures)
        assertEquals(8.0 / 48, rotate.coverage, 1e-12)
    }

    @Test
    fun rejectsDuplicateAndIneligibleOutputs() = runTest {
        val scenario = SyntheticListeningScenario.generate(LabSplit.VALIDATION, 0, LabProfile.FOCUSED)
        val loop = LabClosedLoop(scenario)
        for (kind in 0..1) {
            try {
                loop.run(SyntheticListeningScenario.START, steps = 1) { request ->
                    if (kind == 0) listOf("not-in-catalog")
                    else List(2) { request.eligible.first() }
                }
                fail("Invalid ranking was accepted")
            } catch (_: IllegalArgumentException) {
                // Expected: the evaluator does not repair or silently discard invalid outputs.
            }
        }
    }

    @Test
    fun ratingActionsAreOptionalReproducibleAndOnlyVisibleAfterTheirTimestamp() = runTest {
        val scenario = SyntheticListeningScenario.generate(LabSplit.VALIDATION, 19, LabProfile.DRIFT)
        val start = SyntheticListeningScenario.DRIFT_AT
        suspend fun simulate(mode: LabRatingMode): Pair<LabSimulationReport, List<LabDecisionRequest>> {
            val requests = mutableListOf<LabDecisionRequest>()
            val report = LabClosedLoop(scenario).run(start, steps = 12, ratingMode = mode) { request ->
                requests.add(request)
                assertTrue(request.ratingActions.all { it.at < request.cutoff })
                assertTrue(request.ratingActions.all { action ->
                    request.observed.any { it.recordingId == action.recordingId && it.endedAt == action.at }
                })
                listOf(request.eligible.sorted().first())
            }
            return report to requests.toList()
        }
        val (offReport, offRequests) = simulate(LabRatingMode.NONE)
        val (activeReport, activeRequests) = simulate(LabRatingMode.ACTIVE)
        assertTrue(offRequests.all { it.ratingActions.isEmpty() })
        assertTrue(offReport.decisions.all { it.ratingAction == null })
        assertTrue(activeRequests.first().ratingActions.isNotEmpty())
        assertEquals(activeReport to activeRequests, simulate(LabRatingMode.ACTIVE))
        // Holding recommendations fixed, adding explicit feedback must not alter the
        // playback random stream or retrospectively change observed playback.
        assertEquals(offReport.decisions.map { it.response }, activeReport.decisions.map { it.response })
        val warmup = activeRequests.first().ratingActions
        activeRequests.forEachIndexed { index, request ->
            assertEquals(warmup + activeReport.decisions.take(index).mapNotNull { it.ratingAction },
                request.ratingActions)
        }
    }

    @Test
    fun rankingMetricsPenalizeMissingSlotsAndReportUndefinedTruth() {
        val eligible = setOf("a", "b", "c")
        val m = labRankingMetrics(listOf("a"), eligible, setOf("a", "b"), 2)
        assertEquals(0.5, m.precision, 1e-12)
        assertEquals(0.5, requireNotNull(m.recall), 1e-12)
        assertTrue(requireNotNull(m.ndcg) in 0.0..1.0)
        val noTruth = labRankingMetrics(emptyList(), eligible, emptySet(), 10)
        assertEquals(0.0, noTruth.precision, 1e-12)
        assertNull(noTruth.recall)
        assertNull(noTruth.ndcg)
    }
}
