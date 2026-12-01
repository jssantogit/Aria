package com.music.aria.data.listening

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LabMatrixEvaluatorTest {
    @Test
    fun allProfilesAndRatingModesAreEvaluatedAcrossThreeSeeds() = runTest {
        val plan = LabMatrixPlan(LabSplit.VALIDATION, listOf(40, 41, 42))
        val evaluator = LabPairedEvaluator()
        val report = LabMatrixEvaluator().run(plan) { key ->
            evaluator.compare(key, SyntheticListeningScenario.DRIFT_AT, 8,
                reference = LabControlPolicies::lexical, challenger = LabControlPolicies::rotation)
        }
        assertEquals(45, report.rows.size)
        assertEquals(15, report.strata.size)
        assertTrue(report.strata.all { it.pairs == 3 && it.definedNdcgPairs == 3 })
        assertTrue(report.strata.all { it.ndcgWins + it.ndcgTies + it.ndcgLosses == 3 })
        assertTrue(report.strata.all { it.meanCoverageDelta > 0.0 })
        assertTrue(report.rows.filter { it.key.ratingMode == LabRatingMode.NONE }.all {
            it.reference.ratingActions == 0 && it.challenger.ratingActions == 0
        })
        val csv = report.csv().trimEnd().lines()
        assertEquals(46, csv.size)
        assertTrue(csv.all { it.split(',').size == 25 })
        assertEquals(45, csv.drop(1).map { it.split(',').take(4) }.distinct().size)
    }

    @Test
    fun missingDuplicateAndForeignPairsAreRejected() = runTest {
        val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(1, 2),
            profiles = listOf(LabProfile.FOCUSED), ratingModes = listOf(LabRatingMode.ACTIVE))
        val evaluator = LabPairedEvaluator()
        val report = LabMatrixEvaluator().run(plan) { key ->
            evaluator.compare(key, SyntheticListeningScenario.DRIFT_AT, 2,
                reference = LabControlPolicies::explicitStars, challenger = LabControlPolicies::explicitStars)
        }
        assertEquals(0.0, requireNotNull(report.strata.single().meanNdcgDelta), 0.0)
        val rows = report.rows
        val foreign = rows[1].copy(key = rows[1].key.copy(split = LabSplit.HOLDOUT))
        for (bad in listOf(rows.take(1), listOf(rows.first(), rows.first()), listOf(rows.first(), foreign))) {
            try {
                LabMatrixReport(plan, bad)
                fail("Invalid experiment matrix accepted")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test
    fun undefinedPairedOutcomesRemainUndefinedAndNotZero() {
        val plan = LabMatrixPlan(LabSplit.VALIDATION, listOf(2),
            profiles = listOf(LabProfile.PASSIVE), ratingModes = listOf(LabRatingMode.NONE))
        val absent = LabPolicySummary(0.0, null, null, 0, 0, 0.0,
            null, null, 0, 1, 0, 0)
        val report = LabMatrixReport(plan, listOf(LabPairedComparison(plan.keys().single(), absent, absent)))
        val row = report.strata.single()
        assertNull(row.meanNdcgDelta)
        assertNull(row.worstNdcgDelta)
        assertNull(row.meanCompletionDelta)
        assertNull(row.meanSkipDelta)
        assertEquals(0, row.definedNdcgPairs)
        assertEquals(0, row.definedCompletionPairs)
        assertEquals(0, row.definedSkipPairs)
        assertEquals(0, row.ndcgTies)
        assertEquals(1, row.challengerAbstentions)
    }
}
