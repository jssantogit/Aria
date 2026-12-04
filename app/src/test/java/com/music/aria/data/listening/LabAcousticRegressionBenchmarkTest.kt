package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabAcousticRegressionBenchmarkTest {
    private fun hash(n: Int) = n.toString(16).padStart(64, '0')
    private fun assignment(n: Int, split: LabSplit) = LabAcousticCorpusAssignment(
        LabAcousticCorpusEntry("track-$n", "artist-$n", hash(n),
            setOf(hash(100 + n * 2), hash(101 + n * 2)), "synthetic:fixture"), split)
    private val training = (0 until 12).map { assignment(it + 1, LabSplit.CALIBRATION) }
    private val validation = (13..15).map { assignment(it, LabSplit.VALIDATION) }
    private val holdout = assignment(16, LabSplit.HOLDOUT)
    private val plan = training + validation + holdout
    private fun positive(n: Int) = n % 2 == 1
    private val reference = LabLatentFactorModel(
        LabSharedCatalogKey(1L), SyntheticListeningScenario.DRIFT_AT,
        LabLatentFactorPolicy(dimensions = 2),
        plan.associate { row ->
            row.entry.recordingId to listOf(if (positive(row.entry.recordingId.substringAfterLast('-').toInt())) 1.0 else -1.0, 0.1)
        },
        plan.associate { it.entry.recordingId to 2 }, 32, null, null,
    )
    private fun evidence(row: LabAcousticCorpusAssignment, outside: Boolean = false): LabAcousticRecordingEvidence {
        val id = row.entry.recordingId
        val n = id.substringAfterLast('-').toInt()
        val bands = List(8) { index ->
            if (index == (if (outside) 7 else if (positive(n)) 2 else 5)) 1.0 else 0.0
        }
        return LabAcousticRecordingEvidence(id, row.entry.sourceRevisionSha256,
            LabAcousticDescriptorV1(bands, if (outside) 0.9 else if (positive(n)) 0.05 else 0.28, 0.2, 1.0),
            2, 2, row.entry.clipSha256)
    }

    @Test
    fun heldOutRegressionComparesIdenticalSupportAndReportsAbstentions() {
        val train = training.associate { it.entry.recordingId to evidence(it) }
        val eval = validation.associate { it.entry.recordingId to evidence(it, it == validation.last()) }
        val result = LabAcousticRegressionBenchmark.evaluateValidation(reference, plan, train, eval)
        assertEquals(3, result.eligible)
        assertEquals(2, result.predicted)
        assertTrue(requireNotNull(result.meanSquaredError) < 0.01)
        assertTrue(requireNotNull(result.meanControlSquaredError) > 0.4)
        assertTrue(requireNotNull(result.meanCosine) > 0.95)
        assertEquals(2, result.definedCosinePairs)
        assertEquals(31, result.permutationCount)
        assertTrue(requireNotNull(result.meanPermutedMse) > requireNotNull(result.meanSquaredError))
        assertTrue(result.permutationsAtLeastAsGood < result.permutationCount)
        assertEquals(result, LabAcousticRegressionBenchmark.evaluateValidation(reference,
            plan.reversed(), train.toList().reversed().toMap(), eval.toList().reversed().toMap()))
        val absent = LabAcousticRegressionBenchmark.evaluateValidation(reference, plan, train, emptyMap())
        assertEquals(3, absent.eligible)
        assertEquals(0, absent.predicted)
        assertNull(absent.meanSquaredError)
        assertNull(absent.meanControlSquaredError)
        assertEquals(0, absent.definedCosinePairs)
        assertEquals(0, absent.permutationCount)
        assertNull(absent.meanPermutedMse)
        assertNull(absent.bestPermutedMse)
    }

    @Test
    fun evaluationLabelsCannotEnterAcousticFitAndHoldoutCannotBeEvaluated() {
        val train = training.associate { it.entry.recordingId to evidence(it) }
        val eval = validation.associate { it.entry.recordingId to evidence(it) }
        val baseline = LabAcousticRegressionBenchmark.evaluateValidation(reference, plan, train, eval)
        val perturbed = reference.copy(itemFactors = reference.itemFactors.mapValues { (id, v) ->
            if (id in eval) v.map { -it } else v
        })
        val changed = LabAcousticRegressionBenchmark.evaluateValidation(perturbed, plan, train, eval)
        assertEquals(baseline.predicted, changed.predicted)
        assertTrue(requireNotNull(changed.meanSquaredError) > requireNotNull(baseline.meanSquaredError))
        rejected { LabAcousticRegressionBenchmark.evaluateValidation(reference, plan, train + eval, eval) }
        rejected { LabAcousticRegressionBenchmark.evaluateValidation(reference, plan, train,
            eval + (holdout.entry.recordingId to evidence(holdout))) }
    }

    private fun rejected(action: () -> Unit) {
        try { action(); fail("Invalid regression corpus accepted") } catch (_: IllegalArgumentException) { }
    }
}
