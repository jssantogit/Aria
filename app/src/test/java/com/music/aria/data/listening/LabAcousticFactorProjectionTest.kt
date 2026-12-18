package com.music.aria.data.listening

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class LabAcousticFactorProjectionTest {
    private val key = LabSharedCatalogKey(555L)
    private val cutoff = SyntheticListeningScenario.DRIFT_AT

    private fun descriptor(hz: Double, gain: Double = 0.4): LabAcousticDescriptorV1 {
        val rate = LabAcousticDescriptorExtractor.SAMPLE_RATE
        return requireNotNull(LabAcousticDescriptorExtractor.extract(
            FloatArray(rate) { (gain * sin(2 * PI * hz * it / rate)).toFloat() }, rate))
    }

    private val model = LabLatentFactorModel(
        key, cutoff, LabLatentFactorPolicy(dimensions = 2),
        (0 until 12).associate { "known-$it" to if (it < 6) listOf(1.0, 0.0) else listOf(-1.0, 0.0) },
        (0 until 12).associate { "known-$it" to 2 }, 24, null, null,
    )

    private fun training() = (0 until 12).associate { i ->
        "known-$i" to descriptor(if (i < 6) 340.0 + 5 * i else 2200.0 + 10 * i)
    }

    @Test
    fun learnsFromPcmAndProjectsUnseenItemsOnlyWithinTrainingDomain() {
        val data = training()
        val projection = requireNotNull(LabAcousticFactorProjection.fit(model, data))
        val cold = mapOf("low" to descriptor(365.0, 0.2), "high" to descriptor(2250.0),
            "outside" to descriptor(6900.0), "known-0" to descriptor(2250.0))
        val eligible = model.itemFactors.keys + cold.keys
        val inferred = projection.project(model, eligible, cold)
        assertEquals(setOf("low", "high"), inferred.keys)
        assertTrue(inferred.getValue("low")[0] > 0.8)
        assertTrue(inferred.getValue("high")[0] < -0.8)
        assertEquals(data.keys, projection.trainingIds)
        val reversed = requireNotNull(LabAcousticFactorProjection.fit(model, data.toList().reversed().toMap()))
        assertEquals(inferred, reversed.project(model, eligible, cold))
        assertNull(LabAcousticFactorProjection.fit(model, data.entries.take(11).associate { it.key to it.value }))
        rejected { LabAcousticFactorProjection.fit(model, data + ("low" to cold.getValue("low"))) }
        rejected { projection.project(model.copy(catalogKey = LabSharedCatalogKey(556L)), eligible, cold) }
        rejected { projection.project(model, eligible - "high", cold) }
    }

    @Test
    fun inferredFactorsDoNotAffectKnownPredictionsOrTrainListenerFromColdFeedback() {
        val projection = requireNotNull(LabAcousticFactorProjection.fit(model, training()))
        val eligible = model.itemFactors.keys + setOf("low", "high")
        val projected = projection.project(model, eligible, mapOf("low" to descriptor(365.0),
            "high" to descriptor(2250.0)))
        val at = cutoff + 8 * SyntheticListeningScenario.DAY
        val history = LabCollaborativeHistory("unseen", emptyList(),
            listOf(LabRatingAction("known-0", cutoff + 1, 5.0)))
        val predictor = LabTemporalFactorPredictor(model)
        val baseline = predictor.predict(key, at, history, eligible)
        val estimated = predictor.predict(key, at, history, eligible, projected)
        assertEquals(baseline.combined, estimated.combined.filterKeys { it in model.itemFactors })
        assertTrue(estimated.combined.getValue("low") > estimated.combined.getValue("high"))
        assertTrue(estimated.combined.getValue("low") in 0.0..0.5)
        val unsupported = history.copy(ratings = listOf(LabRatingAction("low", cutoff + 1, 5.0)))
        assertTrue(predictor.predict(key, at, unsupported, eligible, projected).combined.isEmpty())
        rejected { predictor.predict(key, at, history, eligible, projected + ("known-0" to listOf(0.0, 1.0))) }
        assertEquals(estimated, predictor.predict(key, at, history, eligible, projected))
    }

    @Test
    fun dynamicAblationKeepsSupportAndRejectsWrongFeatureVersion() {
        // Deliberately controlled target: temporal variation carries the label,
        // while static spectra vary independently of the label.
        fun row(index: Int, highVariation: Boolean): LabAcousticDescriptorV2 {
            val static = descriptor(if (index % 2 == 0) 360.0 else 390.0)
            val variation = if (highVariation) 0.45 else 0.01
            return LabAcousticDescriptorV2(static, List(8) { variation },
                variation, variation, 0.0, 60)
        }
        val train = (0 until 12).associate { "known-$it" to row(it, it < 6) }
        val v1 = requireNotNull(LabAcousticFactorProjection.fit(model, train.mapValues { it.value.static }))
        val v2 = requireNotNull(LabAcousticFactorProjection.fitV2(model, train))
        val cold = mapOf("variable" to row(0, true), "steady" to row(0, false),
            "outside" to row(0, true).copy(static = descriptor(6900.0)))
        val eligible = model.itemFactors.keys + cold.keys
        val static = v1.project(model, eligible, cold.mapValues { it.value.static })
        val dynamic = v2.projectV2(model, eligible, cold)
        assertEquals(setOf("variable", "steady"), static.keys)
        assertEquals(static.keys, dynamic.keys)
        assertEquals(v1.trainingIds, v2.trainingIds)
        assertEquals(static.getValue("variable"), static.getValue("steady"))
        assertTrue(dynamic.getValue("variable")[0] > 0.8)
        assertTrue(dynamic.getValue("steady")[0] < -0.8)
        rejected { v1.projectV2(model, eligible, cold) }
        rejected { v2.project(model, eligible, cold.mapValues { it.value.static }) }
        rejected { v2.projectV2(model.copy(catalogKey = LabSharedCatalogKey(556L)), eligible, cold) }
    }

    private fun rejected(action: () -> Unit) {
        try { action(); fail("Invalid projection accepted") } catch (_: IllegalArgumentException) { }
    }
}
