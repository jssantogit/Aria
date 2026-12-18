package com.music.aria.data.listening

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LabDiscoveryReplayTest {
    private val start = SyntheticListeningScenario.START
    private fun event(id: String, index: Int, outcome: LabOutcome = LabOutcome.COMPLETED) =
        LabObservation(id, start + index * 1_000_000L, start + index * 1_000_000L + 180_000L, true, outcome)

    @Test fun candidatePoolIsCausalAndDoesNotPromoteOrInventMissingRanks() {
        val ids = setOf("a", "b", "c", "d")
        val past = listOf(event("a", 0), event("b", 1, LabOutcome.INTERRUPTED))
        val a = listOf("a", "b", "d", "c")
        val b = listOf("b", "a", "c", "d")
        assertEquals(LabDiscoveryChoice(2, 2, 1), labUnobservedChoice(ids, past, "c", a, b))
        assertNull(labUnobservedChoice(ids, past, "b", a, b))
        assertEquals(LabDiscoveryChoice(2, null, 1), labUnobservedChoice(ids, past, "c", listOf("a"), b))
        val row = labSummarizeDiscovery(listOf(LabDiscoveryChoice(2, 2, 1), LabDiscoveryChoice(4, null, 4)), 1)
        assertEquals(2, row.choices)
        assertEquals(3.0, requireNotNull(row.meanPoolSize), 0.0)
        assertEquals(0.375, requireNotNull(row.uniformHitAtK), 0.0)
        assertEquals(0.375, requireNotNull(row.uniformMrrAtK), 0.0)
        assertEquals(0, row.poolsAtMostK)
        val saturated = labSummarizeDiscovery(listOf(LabDiscoveryChoice(2, 2, 1)), 10)
        assertEquals(1, saturated.poolsAtMostK)
        assertEquals(1.0, requireNotNull(saturated.uniformHitAtK), 0.0)
        assertEquals(0.75, requireNotNull(saturated.uniformMrrAtK), 0.0)
        assertEquals(1.0, requireNotNull(saturated.referenceHitAtK), 0.0)
        assertEquals(0.5, requireNotNull(saturated.referenceMrrAtK), 0.0)
        assertEquals(0.0, requireNotNull(row.referenceHitAtK), 0.0)
        assertEquals(0.5, requireNotNull(row.challengerHitAtK), 0.0)
        assertEquals(LabManualChoiceTransitions(0, 1, 0, 1, 1, 1, 0), row.transitions)
        assertNull(labSummarizeDiscovery(emptyList(), 10).uniformHitAtK)
    }

    @Test fun sameReplayRankingsYieldGlobalAndConditionalMetrics() = runTest {
        val ids = setOf("a", "b", "c", "d")
        val history = listOf(event("a", 0), event("b", 1, LabOutcome.INTERRUPTED), event("c", 2), event("c", 3))
        val requests = mutableListOf<LabDecisionRequest>()
        val result = LabManualReplay.compare(history, emptyList(), ids, history[2].startedAt,
            history.last().endedAt + 1, k = 1,
            reference = { requests.add(it); listOf("a", "b", "d", "c") },
            challenger = { requests.add(it); listOf("a", "b", "c", "d") })
        assertEquals(4, requests.size)
        assertEquals(requests[0], requests[1])
        assertEquals(requests[2], requests[3])
        assertEquals(0.0, requireNotNull(result.reference.hitRateAtK), 0.0)
        assertEquals(0.0, requireNotNull(result.challenger.hitRateAtK), 0.0)
        assertEquals(1, result.discovery.choices)
        assertEquals(1.0, requireNotNull(result.discovery.challengerHitAtK), 0.0)
        assertEquals(0.0, requireNotNull(result.discovery.referenceHitAtK), 0.0)
        assertEquals(0.5, requireNotNull(result.discovery.uniformHitAtK), 0.0)
    }

    @Test fun rejectsForeignAndDuplicateRankings() {
        val ids = setOf("a", "b")
        for (bad in listOf(listOf("a", "a"), listOf("foreign"))) {
            try {
                labUnobservedChoice(ids, emptyList(), "a", bad, listOf("a"))
                fail("Invalid ranking accepted")
            } catch (_: IllegalArgumentException) { }
        }
    }
}
