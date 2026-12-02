package com.music.aria.data.listening

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LabManualReplayStrataTest {
    @Test fun causalFamiliarityAndCurrentStarsPartitionTheSameTargets() = runTest {
        val start = SyntheticListeningScenario.START
        fun event(id: String, index: Int, manual: Boolean, outcome: LabOutcome = LabOutcome.COMPLETED): LabObservation {
            val at = start + index * 1_000_000L
            return LabObservation(id, at, at + 180_000L, manual, outcome)
        }
        val history = listOf(
            event("a", 0, false),
            event("b", 1, false, LabOutcome.EARLY_SKIP),
            event("d", 2, false),
            event("d", 3, false),
            event("c", 4, true),
            event("b", 5, true),
            event("a", 6, true),
            event("d", 7, true),
            event("c", 8, true),
        )
        val ratings = listOf(
            LabRatingAction("a", history[0].endedAt, 5.0),
            LabRatingAction("b", history[1].endedAt, 2.0),
            LabRatingAction("d", history[2].endedAt, 4.0),
            LabRatingAction("d", history[3].endedAt, null),
            LabRatingAction("c", history[4].endedAt, 3.0),
        )
        val eligible = setOf("a", "b", "c", "d")
        val requestsA = mutableListOf<LabDecisionRequest>()
        val requestsB = mutableListOf<LabDecisionRequest>()
        val result = LabManualReplay.compare(history, ratings, eligible,
            history[4].startedAt, history.last().endedAt + 1, 2,
            reference = { requestsA.add(it); listOf("a", "b", "c", "d") },
            challenger = { requestsB.add(it); listOf("c", "d", "b", "a") })
        assertEquals(requestsA, requestsB)
        assertEquals(5, requestsA.size)
        assertTrue(requestsA.all { request -> request.observed.all { it.endedAt < request.cutoff } &&
            request.ratingActions.all { it.at < request.cutoff } })
        assertEquals(5, result.reference.observedChoices)
        val lines = result.strataMetricLines(LabComparisonKey(LabSplit.CALIBRATION, 350, LabProfile.FOCUSED, LabRatingMode.ACTIVE))
        assertEquals(7, lines.size)
        assertTrue(lines.all { it.split(',').size == 22 })
        assertEquals(5, lines.filter { it.contains(",FAMILIARITY,") }.sumOf { it.split(',')[6].toInt() })
        assertEquals(5, lines.filter { it.contains(",RATING,") }.sumOf { it.split(',')[6].toInt() })
        assertTrue(lines.none { it.contains(",a,") || it.contains(",b,") || it.contains(",c,") || it.contains(",d,") })

        assertEquals(LabManualChoiceTransitions(0, 3, 2, 0, 3, 0, 2), result.transitions)
        val unseen = result.familiarity.getValue(LabManualChoiceFamiliarity.NO_PRIOR_OBSERVATION)
        val incomplete = result.familiarity.getValue(LabManualChoiceFamiliarity.OBSERVED_WITHOUT_COMPLETION)
        val familiar = result.familiarity.getValue(LabManualChoiceFamiliarity.PRIOR_COMPLETION)
        assertEquals(1, unseen.reference.choices)
        assertEquals(1, incomplete.reference.choices)
        assertEquals(3, familiar.reference.choices)
        assertEquals(0.0, requireNotNull(unseen.reference.hitRateAtK), 1e-12)
        assertEquals(1.0, requireNotNull(unseen.challenger.hitRateAtK), 1e-12)
        assertEquals(1.0, requireNotNull(incomplete.reference.hitRateAtK), 1e-12)
        assertEquals(0.0, requireNotNull(incomplete.challenger.hitRateAtK), 1e-12)
        assertEquals(2, result.currentRating.getValue(LabManualChoiceRating.UNRATED).reference.choices)
        assertEquals(1, result.currentRating.getValue(LabManualChoiceRating.NEGATIVE).reference.choices)
        assertEquals(1, result.currentRating.getValue(LabManualChoiceRating.NEUTRAL).reference.choices)
        assertEquals(1, result.currentRating.getValue(LabManualChoiceRating.POSITIVE).reference.choices)
        for (partition in listOf(result.familiarity.values, result.currentRating.values)) {
            assertEquals(5, partition.sumOf { it.reference.choices })
            assertEquals(5, partition.sumOf { it.challenger.choices })
            assertEquals(result.transitions.gainedHit, partition.sumOf { it.transitions.gainedHit })
            assertEquals(result.transitions.lostHit, partition.sumOf { it.transitions.lostHit })
            assertEquals(result.transitions.rankWins, partition.sumOf { it.transitions.rankWins })
            assertEquals(requireNotNull(result.reference.hitRateAtK), partition.sumOf {
                it.reference.choices * (it.reference.hitRateAtK ?: 0.0)
            } / 5, 1e-12)
        }
    }

    @Test fun noTargetsLeaveEveryStratumUndefined() = runTest {
        val start = SyntheticListeningScenario.START
        val result = LabManualReplay.compare(emptyList(), emptyList(), setOf("a"), start, start + 1,
            reference = { error("no target") }, challenger = { error("no target") })
        assertEquals(0, result.reference.observedChoices)
        assertEquals(LabManualChoiceTransitions(0, 0, 0, 0, 0, 0, 0), result.transitions)
        assertEquals(3, result.familiarity.size)
        assertEquals(4, result.currentRating.size)
        for (slice in result.familiarity.values + result.currentRating.values) {
            assertEquals(0, slice.reference.choices)
            assertNull(slice.reference.hitRateAtK)
            assertNull(slice.challenger.reciprocalRankAtK)
        }
    }

    @Test fun randomizedHistoriesPreservePairedDenominatorsAndTransitions() = runTest {
        val start = SyntheticListeningScenario.START
        for (seed in 0L until 100L) {
            val random = java.util.Random(seed)
            val ids = (0..7).map { "r$it" }.toSet()
            val history = (0..59).map { i ->
                val at = start + i * 1_000_000L
                LabObservation(ids.elementAt(random.nextInt(ids.size)), at, at + 180_000L,
                    random.nextBoolean(), LabOutcome.values()[random.nextInt(LabOutcome.values().size)])
            }
            val ratings = history.mapNotNull { event ->
                if (random.nextDouble() < 0.25) LabRatingAction(event.recordingId, event.endedAt,
                    listOf(null, 1.0, 3.0, 5.0)[random.nextInt(4)]) else null
            }
            val left = mutableListOf<LabDecisionRequest>()
            val right = mutableListOf<LabDecisionRequest>()
            val result = LabManualReplay.compare(history, ratings, ids, history[10].startedAt,
                history.last().endedAt + 1, 3,
                reference = { left.add(it); ids.sorted() }, challenger = { right.add(it); ids.sortedDescending() })
            assertEquals(left, right)
            val n = result.reference.observedChoices
            assertEquals(n, left.size)
            val t = result.transitions
            assertEquals(n, t.bothHit + t.gainedHit + t.lostHit + t.bothMiss)
            assertEquals(n, t.rankWins + t.rankTies + t.rankLosses)
            for (partition in listOf(result.familiarity.values, result.currentRating.values)) {
                assertEquals(n, partition.sumOf { it.reference.choices })
                assertEquals(n, partition.sumOf { it.challenger.choices })
                assertEquals(t, LabManualChoiceTransitions(
                    partition.sumOf { it.transitions.bothHit }, partition.sumOf { it.transitions.gainedHit },
                    partition.sumOf { it.transitions.lostHit }, partition.sumOf { it.transitions.bothMiss },
                    partition.sumOf { it.transitions.rankWins }, partition.sumOf { it.transitions.rankTies },
                    partition.sumOf { it.transitions.rankLosses }))
                for ((overall, slices) in listOf(result.reference to partition.map { it.reference },
                    result.challenger to partition.map { it.challenger })) {
                    for (slice in slices.filter { it.choices == 0 }) {
                        assertNull(slice.hitRateAtK)
                        assertNull(slice.reciprocalRankAtK)
                        assertNull(slice.discountedHitAtK)
                    }
                    if (n > 0) {
                        assertEquals(requireNotNull(overall.hitRateAtK),
                            slices.sumOf { it.choices * (it.hitRateAtK ?: 0.0) } / n, 1e-12)
                        assertEquals(requireNotNull(overall.reciprocalRankAtK),
                            slices.sumOf { it.choices * (it.reciprocalRankAtK ?: 0.0) } / n, 1e-12)
                        assertEquals(requireNotNull(overall.discountedHitAtK),
                            slices.sumOf { it.choices * (it.discountedHitAtK ?: 0.0) } / n, 1e-12)
                    }
                }
            }
            if (n > 0) assertEquals((t.gainedHit - t.lostHit).toDouble() / n,
                requireNotNull(result.challenger.hitRateAtK) - requireNotNull(result.reference.hitRateAtK), 1e-12)
        }
    }

}
