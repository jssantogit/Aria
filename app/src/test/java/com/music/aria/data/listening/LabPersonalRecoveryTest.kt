package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class LabPersonalRecoveryTest {
    private val cutoff = SyntheticListeningScenario.DRIFT_AT
    private val credits = mapOf("a" to "x", "b" to "x", "c" to "y", "d" to "z", "e" to "w")
    private fun row(id: String, score: Double, stars: Double? = null, skip: Boolean = false) =
        LabPersonalRecoveryCandidate(id, score, stars, skip)
    private val ranking = listOf(row("a", 30.0), row("b", 28.0), row("c", 20.0),
        row("d", 16.0), row("e", 5.0))
    private fun event(id: String, index: Int, manual: Boolean = false, outcome: LabOutcome = LabOutcome.EARLY_SKIP) =
        LabObservation(id, cutoff - (6 - index) * 1_000_000L, cutoff - (6 - index) * 1_000_000L + 15_000L, manual, outcome)
    private val streak = listOf(event("a", 0), event("b", 1), event("a", 2))

    @Test fun oneNearbyFreshAlternativeDoesNotChangeRelativeOrderOrScores() {
        val ids = ranking.map { it.recordingId }
        assertEquals(listOf("c", "a", "b", "d", "e"), LabPersonalRecovery.reorder(ranking, credits, streak, cutoff))
        assertEquals(ids, ranking.map { it.recordingId })
        val tried = streak + event("c", 3)
        assertEquals(listOf("d", "a", "b", "c", "e"), LabPersonalRecovery.reorder(ranking, credits, tried, cutoff))
        val completed = tried + event("d", 4, outcome = LabOutcome.COMPLETED)
        assertEquals(ids, LabPersonalRecovery.reorder(ranking, credits, completed, cutoff))
    }

    @Test fun doesNotCrossExplicitRatingsOrTreatIsolatedSkipsAsChangedTaste() {
        val ids = ranking.map { it.recordingId }
        for (history in listOf(streak.take(2), streak.map { it.copy(recordingId = "a") },
            streak + event("a", 3, manual = true),
            streak + event("a", 3, outcome = LabOutcome.INTERRUPTED),
            streak + event("a", 3, outcome = LabOutcome.LATE_SKIP),
            streak.map { it.copy(startedAt = it.startedAt - 86_400_000L, endedAt = it.endedAt - 86_400_000L) })) {
            assertEquals(ids, LabPersonalRecovery.reorder(ranking, credits, history, cutoff))
        }
        for (i in listOf(0, 1, 2)) {
            val rated = ranking.mapIndexed { index, candidate -> if (index == i) candidate.copy(explicitRating = 4.5) else candidate }
            assertEquals(ids, LabPersonalRecovery.reorder(rated, credits, streak, cutoff))
        }
        val bad = ranking.map { if (it.recordingId in setOf("c", "d")) it.copy(earlySkipDominant = true) else it }
        assertEquals(ids, LabPersonalRecovery.reorder(bad, credits, streak, cutoff))
        assertEquals(ids, LabPersonalRecovery.reorder(ranking, credits, listOf(event("c", 0), event("d", 1), event("c", 2)), cutoff))
    }

    @Test fun boundedPromotionPreservesCandidateSetAndNeverCrossesNonneutralPrefix() {
        val random = Random(192)
        repeat(100) {
            val rows = ranking.shuffled(random).map { row ->
                row.copy(explicitRating = listOf(null, 1.0, 3.0, 5.0)[random.nextInt(4)])
            }
            val ids = rows.map { it.recordingId }
            val output = LabPersonalRecovery.reorder(rows, credits, streak, cutoff)
            assertEquals(ids.toSet(), output.toSet())
            assertEquals(ids.size, output.size)
            if (output != ids) {
                val promoted = rows.single { it.recordingId == output.first() }
                val at = ids.indexOf(promoted.recordingId)
                assertTrue(at in 1..11)
                assertTrue(rows.take(at + 1).all { it.explicitRating == null || it.explicitRating == 3.0 })
                assertEquals(ids.filterNot { it == promoted.recordingId }, output.drop(1))
                assertTrue(rows.first().score - promoted.score <= 18.0)
            }
        }
        try {
            LabPersonalRecovery.reorder(ranking, credits, streak + event("c", 3).copy(endedAt = cutoff), cutoff)
            fail("Future observation accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
