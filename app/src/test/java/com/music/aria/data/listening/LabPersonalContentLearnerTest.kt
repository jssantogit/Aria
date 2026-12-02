package com.music.aria.data.listening

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LabPersonalContentLearnerTest {
    private val cutoff = SyntheticListeningScenario.END
    private val day = SyntheticListeningScenario.DAY
    private fun row(id: String, group: String = "a", coverage: MusicSemanticCoverage = MusicSemanticCoverage.COMPLETE) =
        MusicSemanticEvidence(id, mapOf(
            MusicSemanticField.GENRE to MusicSemanticLabels(setOf("genre-$group"), coverage),
            MusicSemanticField.STYLE to MusicSemanticLabels(setOf("style-$group"), coverage),
        ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
    private fun rating(id: String, daysAgo: Long, value: Double?) =
        LabRatingAction(id, cutoff - daysAgo * day, value)
    private fun event(id: String, at: Long, outcome: LabOutcome) =
        LabObservation(id, at, at + 180_000L, true, outcome)

    @Test fun learnsFromOneListenerAndAbstainsOnUnknownOrUncorroboratedMetadata() = runTest {
        val metadata = listOf(row("a"), row("b"), row("new"), row("other", "b"),
            row("partial", coverage = MusicSemanticCoverage.PARTIAL),
            MusicSemanticEvidence("unknown", emptyMap(), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN)))
            .associateBy { it.recordingId }
        val learner = LabPersonalContentLearner()
        val ratings = listOf(rating("a", 10, 5.0), rating("b", 9, 5.0))
        val result = learner.predict(cutoff, emptyList(), ratings, metadata)
        assertEquals(setOf("new"), result.keys)
        assertEquals(2.0 / 3.0, result.getValue("new").affinity, 1e-12)
        assertEquals(2, result.getValue("new").olderSupport)
        assertNull(result.getValue("new").recentAffinity)
        assertEquals(result, learner.predict(cutoff, emptyList(), ratings, metadata.entries.reversed().associate { it.toPair() }))
        assertTrue(learner.predict(cutoff, emptyList(), emptyList(), metadata).isEmpty())
        assertTrue(learner.predict(cutoff, emptyList(), ratings.take(1), metadata).isEmpty())
    }

    @Test fun recentTasteShiftAndLatestRatingClearDoNotResurrectOldPreference() = runTest {
        val metadata = listOf("a", "b", "c", "d", "new").associateWith { row(it) }
        val learner = LabPersonalContentLearner()
        val history = listOf(rating("a", 10, 5.0), rating("b", 9, 5.0),
            rating("c", 3, 1.0), rating("d", 2, 1.0))
        val changed = learner.predict(cutoff, emptyList(), history, metadata).getValue("new")
        assertTrue(requireNotNull(changed.olderAffinity) > 0.0)
        assertTrue(requireNotNull(changed.recentAffinity) < 0.0)
        assertTrue(changed.affinity < 0.0)
        val cleared = history + rating("a", 1, null)
        val result = learner.predict(cutoff, emptyList(), cleared, metadata).getValue("new")
        assertNull(result.olderAffinity)
        assertEquals(2, result.recentSupport)
        assertTrue(result.affinity < 0.0)
    }

    @Test fun interruptionAndSingleCompletionAreNotSeedsAndCurrentStarsOverrideBehavior() = runTest {
        val metadata = listOf("a", "b", "new").associateWith { row(it) }
        val learner = LabPersonalContentLearner()
        val at = cutoff - 2 * day
        val events = listOf(event("a", at, LabOutcome.COMPLETED), event("a", at + 200_000, LabOutcome.INTERRUPTED),
            event("b", at + 400_000, LabOutcome.COMPLETED), event("b", at + 600_000, LabOutcome.COMPLETED))
        assertTrue(learner.predict(cutoff, events, emptyList(), metadata).isEmpty())
        val positive = events + event("a", at + 800_000, LabOutcome.COMPLETED)
        assertTrue(learner.predict(cutoff, positive, emptyList(), metadata).getValue("new").affinity > 0.0)
        val negative = listOf(rating("a", 1, 1.0), rating("b", 1, 1.0))
        assertTrue(learner.predict(cutoff, positive, negative, metadata).getValue("new").affinity < 0.0)
        try {
            learner.predict(cutoff, positive + event("a", cutoff, LabOutcome.COMPLETED), emptyList(), metadata)
            fail("Future observation accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun boundedDistinctSeedsKeepDeterministicSupport() = runTest {
        val metadata = (0 until 140).associate { "s$it" to row("s$it") } + ("new" to row("new"))
        val ratings = (0 until 140).map { LabRatingAction("s$it", cutoff - day + it, 5.0) }
        val result = LabPersonalContentLearner().predict(cutoff, emptyList(), ratings, metadata)
        assertEquals(128, result.getValue("new").recentSupport)
        assertTrue(result.values.all { it.recentSupport <= 128 })
        assertEquals(128.0 / 129.0, result.getValue("new").affinity, 1e-12)
    }
}
