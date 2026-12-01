package com.music.aria.data.listening

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LabPairedEvaluatorTest {
    @Test
    fun identicalIndependentPoliciesProduceZeroDeltaAcrossAllRatingModes() = runTest {
        val evaluator = LabPairedEvaluator()
        for (mode in LabRatingMode.values()) {
            val key = LabComparisonKey(LabSplit.VALIDATION, 23, LabProfile.DRIFT, mode)
            val paired = evaluator.compare(
                key, SyntheticListeningScenario.DRIFT_AT, 8,
                reference = LabControlPolicies::explicitStars,
                challenger = LabControlPolicies::explicitStars,
            )
            assertEquals(paired.reference, paired.challenger)
            assertEquals(0.0, paired.precisionDelta, 0.0)
            assertEquals(0.0, requireNotNull(paired.ndcgDelta), 0.0)
        }
    }

    @Test
    fun pairedComparisonDetectsExposureConcentrationAndDoesNotLeakPolicyState() = runTest {
        val evaluator = LabPairedEvaluator()
        val key = LabComparisonKey(LabSplit.VALIDATION, 24, LabProfile.MULTI_CLUSTER, LabRatingMode.ACTIVE)
        suspend fun compare() = evaluator.compare(
            key, SyntheticListeningScenario.DRIFT_AT, 8,
            reference = LabControlPolicies::lexical,
            challenger = LabControlPolicies::rotation,
        )
        val result = compare()
        assertEquals(result, compare())
        assertEquals(1.0 / 48, result.reference.coverage, 1e-12)
        assertEquals(8.0 / 48, result.challenger.coverage, 1e-12)
        assertTrue(result.challenger.coverage > result.reference.coverage)
        assertEquals(8, result.reference.exposures)
        assertEquals(8, result.challenger.exposures)
        assertEquals(8, result.reference.definedNdcgCount)
    }

    @Test
    fun starsControlHonorsLatestRatingAndClearWithoutTreatingMissingAsDislike() = runTest {
        val rank = LabControlPolicies.explicitStars()
        val ids = setOf("a", "b", "c", "d")
        val t = SyntheticListeningScenario.START
        val actions = listOf(
            LabRatingAction("a", t, 5.0),
            LabRatingAction("b", t + 1, 4.5),
            LabRatingAction("d", t + 2, 1.5),
            LabRatingAction("a", t + 3, null),
        )
        assertEquals(listOf("b", "a", "c", "d"), rank(LabDecisionRequest(t + 4, ids, emptyList(), actions)))
    }

    @Test
    fun targetMetricsUseOriginalPositionsWithoutChangingAnyExposureOrPolicyRequest() = runTest {
        val key = LabComparisonKey(LabSplit.CALIBRATION, 311, LabProfile.FOCUSED, LabRatingMode.NONE)
        val catalog = LabSharedCatalogKey(12345L)
        val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
        val start = SyntheticListeningScenario.DRIFT_AT
        val target = scenario.relevantAt(start).sorted().take(2).toSet()
        assertTrue(target.isNotEmpty())
        val evaluator = LabPairedEvaluator()
        val regular = evaluator.compareSharedCatalog(key, catalog, start, 8,
            LabControlPolicies::lexical, LabControlPolicies::rotation)
        val (overall, subset) = evaluator.compareSharedCatalogWithTarget(key, catalog, start, 8,
            target, LabControlPolicies::lexical, LabControlPolicies::rotation)
        assertEquals(regular, overall)
        assertEquals(overall.reference.exposures, subset.reference.exposures)
        assertEquals(overall.challenger.completionRate, subset.challenger.completionRate)
        assertTrue(subset.reference.meanPrecision <= overall.reference.meanPrecision)
        assertTrue(subset.challenger.meanPrecision <= overall.challenger.meanPrecision)
        val ids = scenario.catalog.map { it.recordingId }.toSet()
        val chosen = target.first()
        val irrelevant = (ids - target).sorted().take(4)
        val rank = irrelevant + chosen
        val targeted = labRankingMetrics(rank, ids, setOf(chosen), 10)
        assertEquals(0.1, targeted.precision, 1e-12)
        assertEquals(1.0, requireNotNull(targeted.recall), 1e-12)
        assertEquals(kotlin.math.ln(2.0) / kotlin.math.ln(6.0),
            requireNotNull(targeted.ndcg), 1e-12)
    }
}
