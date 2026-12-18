package com.music.aria.data.listening

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LabLatentFactorModelTest {
    @Test
    fun learnsLowRankRelationshipsFromExplicitStarsAndFoldsInAnUnseenListener() {
        val catalog = LabSharedCatalogKey(12345L)
        val cutoff = SyntheticListeningScenario.DRIFT_AT
        val ids = setOf("a", "b", "c", "d", "cold", "rare")
        val histories = (0 until 20).map { index ->
            val preferred = if (index < 10) 5.0 else 1.0
            val rejected = if (index < 10) 1.0 else 5.0
            val ratings = listOf("a" to preferred, "b" to preferred, "c" to rejected, "d" to rejected) +
                if (index == 0) listOf("rare" to 5.0) else emptyList()
            LabCollaborativeHistory("training-$index", emptyList(),
                ratings.map { (id, stars) -> LabRatingAction(id, cutoff - 1, stars) })
        }
        val corpus = LabCollaborativeTrainingCorpus(catalog, cutoff, ids, histories)
        val trainer = LabLatentFactorTrainer()
        val model = trainer.train(corpus)
        assertEquals(model, trainer.train(corpus.copy(listeners = histories.reversed())))
        assertEquals(setOf("a", "b", "c", "d"), model.itemFactors.keys)
        assertEquals(80, model.observedSamples)
        assertTrue(requireNotNull(model.finalWeightedMse) < requireNotNull(model.initialWeightedMse))
        assertTrue(model.itemFactors.values.all { it.size == 8 })
        val unseen = LabCollaborativeHistory("unseen", emptyList(),
            listOf(LabRatingAction("a", cutoff, 5.0)))
        val predictions = model.predict(catalog, cutoff + 1, unseen, ids)
        assertTrue(predictions.getValue("b") > predictions.getValue("c"))
        assertFalse(predictions.containsKey("cold"))
        assertFalse(predictions.containsKey("rare"))
        assertTrue(model.predict(catalog, cutoff + 1,
            unseen.copy(ratings = emptyList()), ids).isEmpty())
        try {
            model.predict(LabSharedCatalogKey(12346L), cutoff + 1, unseen, ids)
            fail("Wrong item space must be rejected")
        } catch (_: IllegalArgumentException) { }
        try {
            model.predict(catalog, cutoff - 1, unseen.copy(ratings = emptyList()), ids)
            fail("Model trained in the future must be rejected")
        } catch (_: IllegalArgumentException) { }
        assertEquals(model, trainer.train(corpus))
    }

    @Test
    fun targetProjectionPreservesNeutralClearAndUnknownRatherThanManufacturingDislikes() {
        val cutoff = SyntheticListeningScenario.DRIFT_AT
        val at = cutoff - 1_000_000
        val ids = setOf("favorite", "neutral", "cleared", "skip", "once", "interrupted", "cold")
        fun observation(id: String, index: Int, outcome: LabOutcome) =
            LabObservation(id, at + index * 1000L, at + index * 1000L + 100L, false, outcome)
        val history = LabCollaborativeHistory("listener",
            listOf(
                observation("favorite", 0, LabOutcome.EARLY_SKIP),
                observation("favorite", 1, LabOutcome.EARLY_SKIP),
                observation("cleared", 2, LabOutcome.COMPLETED),
                observation("cleared", 3, LabOutcome.COMPLETED),
                observation("skip", 4, LabOutcome.EARLY_SKIP),
                observation("skip", 5, LabOutcome.LATE_SKIP),
                observation("once", 6, LabOutcome.COMPLETED),
                observation("interrupted", 7, LabOutcome.INTERRUPTED),
            ),
            listOf(
                LabRatingAction("favorite", at + 10_000, 5.0),
                LabRatingAction("neutral", at + 11_000, 3.0),
                LabRatingAction("cleared", at + 12_000, 1.0),
                LabRatingAction("cleared", at + 13_000, null),
            ))
        val samples = labFactorSamples(history, ids, cutoff).associateBy { it.recordingId }
        assertEquals(setOf("favorite", "neutral", "cleared", "skip"), samples.keys)
        assertEquals(1.0, samples.getValue("favorite").target, 0.0)
        assertEquals(0.0, samples.getValue("neutral").target, 0.0)
        assertTrue(samples.getValue("cleared").target > 0.0)
        assertTrue(samples.getValue("skip").target < 0.0)
        assertEquals(1.0, samples.getValue("neutral").weight, 0.0)
        assertTrue(samples.getValue("cleared").weight < 1.0)
        try {
            labFactorSamples(history.copy(ratings = history.ratings + LabRatingAction("cold", cutoff, 5.0)), ids, cutoff)
            fail("Future rating leaked")
        } catch (_: IllegalArgumentException) { }
    }

    @Test
    fun frozenFactorModelIsEvaluatedOnSeparateSharedCatalogValidationListeners() = runTest {
        val catalog = LabSharedCatalogKey(12345L)
        val trainingCutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val corpus = buildLabCollaborativeTrainingCorpus(catalog, specs, trainingCutoff)
        val model = LabLatentFactorTrainer().train(corpus)
        assertTrue(model.itemFactors.isNotEmpty())
        val frozen = model.itemFactors.mapValues { it.value.toList() }
        val plan = LabMatrixPlan(LabSplit.VALIDATION, listOf(220, 221, 222))
        val evaluator = LabPairedEvaluator()
        val ratingPolicy = PersonalRankerPolicy()
        val start = trainingCutoff + 7 * SyntheticListeningScenario.DAY
        val report = LabMatrixEvaluator().run(plan) { key ->
            evaluator.compareSharedCatalog(key, catalog, start, 8,
                reference = {
                    { request ->
                        val current = request.ratingActions.associate { it.recordingId to it.value }
                        request.eligible.sortedWith(compareByDescending<String> {
                            ratingPolicy.explicitPreference(current[it])
                        }.thenBy { it })
                    }
                },
                challenger = {
                    { request ->
                        val current = request.ratingActions.associate { it.recordingId to it.value }
                        val predicted = model.predict(catalog, request.cutoff,
                            LabCollaborativeHistory("evaluation", request.observed, request.ratingActions),
                            request.eligible)
                        request.eligible.sortedWith(compareByDescending<String> { id ->
                            val explicit = ratingPolicy.explicitPreference(current[id])
                            explicit + if (explicit != 0.0) 0.0 else 12.0 * (predicted[id] ?: 0.0)
                        }.thenBy { it })
                    }
                })
        }
        assertEquals(45, report.rows.size)
        assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
        assertEquals(frozen, model.itemFactors)
        report.metricLines("stars-vs-collaborative-factors", start, 8).forEach(::println)
    }
}
