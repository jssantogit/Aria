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
}
