package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabManualCompletionSamplesTest {
    private val cutoff = SyntheticListeningScenario.END
    private val ids = setOf("manual", "automatic", "skip", "interrupted", "rated", "unsupported", "repeated")
    private fun event(id: String, manual: Boolean = true, outcome: LabOutcome = LabOutcome.COMPLETED) =
        LabObservation(id, cutoff - 2000L, cutoff - 1000L, manual, outcome)

    @Test fun onlySupportedUnratedSingletonManualCompletionAddsWeakEvidence() {
        val observations = listOf(event("manual"), event("automatic", false), event("skip", outcome = LabOutcome.EARLY_SKIP),
            event("interrupted", outcome = LabOutcome.INTERRUPTED), event("rated"), event("unsupported"),
            event("repeated"), event("repeated", outcome = LabOutcome.EARLY_SKIP))
        val history = LabCollaborativeHistory("u", observations, emptyList())
        val baseline = labFactorSamples(history, ids, cutoff)
        assertEquals(setOf("repeated"), baseline.map { it.recordingId }.toSet())
        val next = labSupplementManualCompletionSamples(baseline, history, setOf("rated"), ids - "unsupported")
        assertEquals(setOf("repeated", "manual"), next.map { it.recordingId }.toSet())
        assertEquals(baseline.single(), next.single { it.recordingId == "repeated" })
        assertEquals(LabFactorSample("u", "manual", 1.0 / 3.0, 1.0 / 5.0), next.single { it.recordingId == "manual" })
        assertEquals(next, labSupplementManualCompletionSamples(next, history, setOf("rated"), ids - "unsupported"))
    }

    @Test fun predictorDoesNotResurrectOrOverrideCurrentExplicitRatings() {
        val catalog = LabSharedCatalogKey(12345L)
        val model = LabLatentFactorModel(catalog, SyntheticListeningScenario.DRIFT_AT,
            LabLatentFactorPolicy(dimensions = 2),
            mapOf("manual" to listOf(1.0, 0.0), "similar" to listOf(1.0, 0.0)),
            mapOf("manual" to 2, "similar" to 2), 4, null, null)
        val eligible = setOf("manual", "similar")
        val history = LabCollaborativeHistory("u", listOf(event("manual")), emptyList())
        val reference = LabTemporalFactorPredictor(model)
        val challenger = LabTemporalFactorPredictor(model, LabTemporalFactorPolicy(supplementManualCompletion = true))
        val frozen = model.itemFactors.mapValues { it.value.toList() }
        assertTrue(reference.predict(catalog, cutoff, history, eligible).combined.isEmpty())
        val result = challenger.predict(catalog, cutoff, history, eligible)
        assertTrue(result.older.isEmpty())
        assertTrue(result.combined.getValue("similar") > 0.0)
        val rated = history.copy(ratings = listOf(LabRatingAction("manual", cutoff - 8 * SyntheticListeningScenario.DAY, 1.0)))
        assertEquals(reference.predict(catalog, cutoff, rated, eligible), challenger.predict(catalog, cutoff, rated, eligible))
        val cleared = rated.copy(ratings = rated.ratings + LabRatingAction("manual", cutoff - 500L, null))
        assertEquals(result, challenger.predict(catalog, cutoff, cleared, eligible))
        assertEquals(frozen, model.itemFactors)
        val future = history.copy(observations = listOf(event("manual").copy(endedAt = cutoff)))
        try {
            challenger.predict(catalog, cutoff, future, eligible)
            fail("Future completion accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
