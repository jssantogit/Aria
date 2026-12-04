package com.music.aria.data.listening

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LabManualReplayTest {
    private val ids = setOf("a", "b", "c")
    private val start = SyntheticListeningScenario.START
    private fun event(id: String, index: Int, manual: Boolean = true, outcome: LabOutcome = LabOutcome.COMPLETED): LabObservation {
        val at = start + index * 1_000_000L
        return LabObservation(id, at, at + 180_000, manual, outcome)
    }

    @Test fun onlyManualCompletionsAreTargetsAndBothArmsSeeIdenticalCausalHistory() = runTest {
        val history = listOf(event("a", 0), event("b", 1, false), event("c", 2, outcome = LabOutcome.EARLY_SKIP),
            event("b", 3), event("c", 4))
        val ratings = listOf(LabRatingAction("a", history[0].endedAt, 5.0),
            LabRatingAction("b", history[3].endedAt, 4.0))
        val seenA = mutableListOf<LabDecisionRequest>()
        val seenB = mutableListOf<LabDecisionRequest>()
        val pair = LabManualReplay.compare(history, ratings, ids, history[1].startedAt, history.last().endedAt + 1, k = 2,
            reference = { request -> seenA.add(request); listOf("a", "b", "c") },
            challenger = { request -> seenB.add(request); listOf("b", "c", "a") })
        assertEquals(seenA, seenB)
        assertEquals(listOf(history[3].startedAt, history[4].startedAt), seenA.map { it.cutoff })
        assertEquals(history.take(3), seenA.first().observed)
        assertEquals(ratings.take(1), seenA.first().ratingActions)
        assertEquals(ratings, seenA.last().ratingActions)
        assertEquals(2, pair.reference.observedChoices)
        assertEquals(1, pair.reference.unselectedAutomatic)
        assertEquals(1, pair.reference.unselectedIncomplete)
        assertEquals(0.5, requireNotNull(pair.reference.hitRateAtK), 1e-12)
        assertEquals(1.0, requireNotNull(pair.challenger.hitRateAtK), 1e-12)
        assertEquals(0.25, requireNotNull(pair.reference.reciprocalRankAtK), 1e-12)
        assertEquals(0.75, requireNotNull(pair.challenger.reciprocalRankAtK), 1e-12)
    }

    @Test fun absentTargetsAndIncompleteRankingsDoNotInventNegatives() = runTest {
        val history = listOf(event("a", 0, false), event("b", 1, outcome = LabOutcome.INTERRUPTED))
        val empty = LabManualReplay.compare(history, emptyList(), ids, start, history.last().endedAt + 1,
            reference = { error("No target") }, challenger = { error("No target") })
        assertEquals(0, empty.reference.observedChoices)
        assertNull(empty.reference.hitRateAtK)
        assertNull(empty.reference.reciprocalRankAtK)
        val chosen = listOf(event("a", 0))
        val pair = LabManualReplay.compare(chosen, emptyList(), ids, start, chosen.last().endedAt + 1,
            reference = { emptyList() }, challenger = { listOf("a") })
        assertEquals(0, pair.reference.rankedChoices)
        assertEquals(0.0, requireNotNull(pair.reference.hitRateAtK), 0.0)
        assertEquals(1.0, requireNotNull(pair.challenger.hitRateAtK), 0.0)
    }

    @Test fun rejectsRewrittenOrUnlinkedHistoryAndForeignRankings() = runTest {
        val history = listOf(event("a", 0), event("b", 1))
        suspend fun rejected(block: suspend () -> Unit) {
            try { block(); fail("Invalid replay accepted") } catch (_: IllegalArgumentException) { }
        }
        rejected { LabManualReplay.compare(history.reversed(), emptyList(), ids, start, history.last().endedAt + 1,
            reference = { ids.toList() }, challenger = { ids.toList() }) }
        rejected { LabManualReplay.compare(history, listOf(LabRatingAction("a", history[0].endedAt + 1, 5.0)), ids,
            start, history.last().endedAt + 1, reference = { ids.toList() }, challenger = { ids.toList() }) }
        rejected { LabManualReplay.compare(history, emptyList(), ids, start, history.last().endedAt + 1,
            reference = { listOf("a", "a") }, challenger = { ids.toList() }) }
        rejected { LabManualReplay.compare(history, emptyList(), ids, start, history.last().endedAt + 1,
            reference = { listOf("foreign") }, challenger = { ids.toList() }) }
    }
}
