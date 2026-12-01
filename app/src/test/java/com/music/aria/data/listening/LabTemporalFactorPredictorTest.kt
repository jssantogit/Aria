package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabTemporalFactorPredictorTest {
    private val catalog = LabSharedCatalogKey(12345L)
    private val cutoff = SyntheticListeningScenario.END
    private val boundary = cutoff - 7 * SyntheticListeningScenario.DAY
    private val ids = setOf("old", "new", "similar-old", "similar-new", "cold")
    private val model = LabLatentFactorModel(
        catalog, SyntheticListeningScenario.DRIFT_AT,
        LabLatentFactorPolicy(dimensions = 2),
        mapOf("old" to listOf(1.0, 0.0), "similar-old" to listOf(1.0, 0.0),
            "new" to listOf(-1.0, 0.0), "similar-new" to listOf(-1.0, 0.0)),
        mapOf("old" to 2, "similar-old" to 2, "new" to 2, "similar-new" to 2),
        8, null, null,
    )

    @Test
    fun conflictingInterestsRemainSeparateAndRecentEvidenceCanChangeOrdering() {
        val history = LabCollaborativeHistory("unseen", emptyList(), listOf(
            LabRatingAction("old", boundary - 1, 5.0),
            LabRatingAction("new", boundary, 5.0),
        ))
        val prediction = LabTemporalFactorPredictor(model).predict(catalog, cutoff, history, ids)
        assertTrue(prediction.older.getValue("similar-old") > prediction.older.getValue("similar-new"))
        assertTrue(prediction.recent.getValue("similar-new") > prediction.recent.getValue("similar-old"))
        assertTrue(prediction.combined.getValue("similar-new") > prediction.combined.getValue("similar-old"))
        assertEquals(prediction.older.keys, prediction.combined.keys)
        assertFalse(prediction.combined.containsKey("cold"))
        assertEquals(prediction, LabTemporalFactorPredictor(model).predict(catalog, cutoff, history, ids.reversed().toSet()))
    }

    @Test
    fun newestClearNeverResurrectsAnOlderRatingAndUnknownHorizonAbstains() {
        val old = LabRatingAction("old", boundary - 1, 5.0)
        val predictor = LabTemporalFactorPredictor(model)
        val history = LabCollaborativeHistory("unseen", emptyList(), listOf(old))
        val one = predictor.predict(catalog, cutoff, history, ids)
        assertTrue(one.recent.isEmpty())
        assertEquals(one.older, one.combined)
        val cleared = predictor.predict(catalog, cutoff,
            history.copy(ratings = listOf(old, LabRatingAction("old", boundary, null))), ids)
        assertTrue(cleared.older.isEmpty())
        assertTrue(cleared.recent.isEmpty())
        assertTrue(cleared.combined.isEmpty())
        val replacement = predictor.predict(catalog, cutoff,
            history.copy(ratings = listOf(old, LabRatingAction("old", boundary, 1.0))), ids)
        assertTrue(replacement.older.isEmpty())
        assertTrue(replacement.recent.getValue("similar-old") < 0.0)
        assertEquals(replacement.recent, replacement.combined)
        try {
            predictor.predict(catalog, cutoff,
                history.copy(ratings = listOf(old, LabRatingAction("new", cutoff, 5.0))), ids)
            fail("Future ratings must not disappear into a temporal filter")
        } catch (_: IllegalArgumentException) { }
    }

    @Test
    fun recentCompletedAndSkippedWindowsDoNotChangeTheFrozenItemSpace() {
        val recent = boundary + 1000L
        val observations = listOf(
            LabObservation("old", boundary - 2000L, boundary - 1000L, true, LabOutcome.COMPLETED),
            LabObservation("old", boundary - 500L, boundary - 1, true, LabOutcome.COMPLETED),
            LabObservation("old", recent, recent + 100, true, LabOutcome.EARLY_SKIP),
            LabObservation("old", recent + 200, recent + 300, true, LabOutcome.EARLY_SKIP),
        )
        val history = LabCollaborativeHistory("unseen", observations, emptyList())
        val before = model.itemFactors.mapValues { it.value.toList() }
        val prediction = LabTemporalFactorPredictor(model).predict(catalog, cutoff, history, ids)
        assertTrue(prediction.older.getValue("similar-old") > 0.0)
        assertTrue(prediction.recent.getValue("similar-old") < 0.0)
        assertEquals(before, model.itemFactors)
    }
}
