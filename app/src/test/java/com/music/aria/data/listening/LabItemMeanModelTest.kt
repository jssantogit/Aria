package com.music.aria.data.listening

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LabItemMeanModelTest {
    @Test
    fun itemMeanUsesSameSupportAndIsIndependentOfListenerHistory() {
        val key = LabSharedCatalogKey(12345L)
        val cutoff = SyntheticListeningScenario.DRIFT_AT
        val ids = setOf("a", "b", "rare", "missing")
        val histories = listOf(
            LabCollaborativeHistory("one", emptyList(), listOf(
                LabRatingAction("a", cutoff - 1, 5.0), LabRatingAction("b", cutoff - 1, 3.0),
                LabRatingAction("rare", cutoff - 1, 5.0))),
            LabCollaborativeHistory("two", emptyList(), listOf(
                LabRatingAction("a", cutoff - 1, 5.0), LabRatingAction("b", cutoff - 1, 3.0))),
        )
        val corpus = LabCollaborativeTrainingCorpus(key, cutoff, ids, histories)
        val model = LabItemMeanModel.train(corpus)
        val factors = LabLatentFactorTrainer().train(corpus)
        assertEquals(factors.itemSupport, model.itemSupport)
        assertEquals(mapOf("a" to 0.5, "b" to 0.0), model.predictions)
        assertEquals(model, LabItemMeanModel.train(corpus.copy(listeners = histories.reversed())))
        assertEquals(mapOf("a" to 0.5), model.predict(key, cutoff, setOf("a", "missing")))
        try {
            model.predict(key, cutoff - 1, ids)
            fail("Future population mean must be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test
    fun personalizedFactorsAreComparedWithMatchedCommunityMeanOnCalibrationListeners() = runTest {
        val catalog = LabSharedCatalogKey(12345L)
        val cutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val corpus = buildLabCollaborativeTrainingCorpus(catalog, specs, cutoff)
        val mean = LabItemMeanModel.train(corpus)
        val model = LabLatentFactorTrainer().train(corpus)
        assertEquals(mean.itemSupport, model.itemSupport)
        val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(270, 271, 272))
        require(plan.ordinals.none { ordinal -> specs.any { it.ordinal == ordinal } })
        val policy = PersonalRankerPolicy()
        fun rank(request: LabDecisionRequest, predictions: Map<String, Double>): List<String> {
            val current = request.ratingActions.associate { it.recordingId to it.value }
            return request.eligible.sortedWith(compareByDescending<String> { id ->
                val explicit = policy.explicitPreference(current[id])
                explicit + if (explicit != 0.0) 0.0 else 12.0 * (predictions[id] ?: 0.0)
            }.thenBy { it })
        }
        val start = cutoff + 7 * SyntheticListeningScenario.DAY
        val evaluator = LabPairedEvaluator()
        val report = LabMatrixEvaluator().run(plan) { key ->
            evaluator.compareSharedCatalog(key, catalog, start, 8,
                reference = {
                    { request -> rank(request, mean.predict(catalog, request.cutoff, request.eligible)) }
                },
                challenger = {
                    { request -> rank(request, model.predict(catalog, request.cutoff,
                        LabCollaborativeHistory("evaluation", request.observed, request.ratingActions),
                        request.eligible)) }
                })
        }
        assertEquals(45, report.rows.size)
        assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
        report.metricLines("item-mean-vs-collaborative-factors", start, 8).forEach(::println)
    }
}
