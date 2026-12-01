package com.music.aria.data.listening

import kotlin.math.sqrt

/** Descriptor regression on held-out recordings, NOT a listening satisfaction metric. */
internal data class LabAcousticRegressionSummary(
    val eligible: Int,
    val predicted: Int,
    val meanSquaredError: Double?,
    val meanControlSquaredError: Double?,
    val meanCosine: Double?,
    val meanControlCosine: Double?,
    val definedCosinePairs: Int = 0,
    val permutationCount: Int = 0,
    val meanPermutedMse: Double? = null,
    val bestPermutedMse: Double? = null,
    val permutationsAtLeastAsGood: Int = 0,
)

internal object LabAcousticRegressionBenchmark {
    /**
     * The full reference model supplies evaluation labels only. Mask evaluation
     * item coordinates before fitting the projector. The collaborative model
     * itself may have learned all these coordinates jointly; this measures
     * acoustic regression to its existing space, not a cold collaborative model.
     */
    fun evaluateValidation(
        reference: LabLatentFactorModel,
        assignments: List<LabAcousticCorpusAssignment>,
        calibrationEvidence: Map<String, LabAcousticRecordingEvidence>,
        validationEvidence: Map<String, LabAcousticRecordingEvidence>,
    ): LabAcousticRegressionSummary {
        LabAcousticCorpusSplitGate.verify(assignments)
        // Validate numerical limits of the reference labels before evaluating errors.
        LabFactorArtifactCodec.encode(reference)
        val trainingIds = assignments.filter { it.split == LabSplit.CALIBRATION }
            .map { it.entry.recordingId }.toSet()
        val validation = assignments.filter { it.split == LabSplit.VALIDATION }
            .associateBy { it.entry.recordingId }
        require(validation.isNotEmpty())
        require(validation.keys.all { it in reference.itemFactors })
        require(trainingIds.all { it in reference.itemFactors })
        require(validationEvidence.all { (id, evidence) ->
            val entry = validation[id]?.entry
            entry != null && evidence.recordingId == id && evidence.sourceRevisionSha256 == entry.sourceRevisionSha256 &&
                evidence.clipSha256 == entry.clipSha256 && evidence.submittedClips == entry.clipSha256.size &&
                evidence.usableClips in 2..evidence.submittedClips
        })
        val masked = reference.copy(
            itemFactors = reference.itemFactors.filterKeys { it in trainingIds },
            itemSupport = reference.itemSupport.filterKeys { it in trainingIds },
            initialWeightedMse = null, finalWeightedMse = null,
        )
        val projector = LabAcousticCorpusSplitGate.fitCalibration(masked, assignments, calibrationEvidence)
            ?: return LabAcousticRegressionSummary(validation.size, 0, null, null, null, null)
        val predicted = projector.project(masked, trainingIds + validation.keys,
            validationEvidence.mapValues { it.value.descriptor })
        if (predicted.isEmpty()) return LabAcousticRegressionSummary(validation.size, 0, null, null, null, null)
        val mean = List(masked.policy.dimensions) { d ->
            projector.trainingIds.sorted().map { masked.itemFactors.getValue(it)[d] }.average()
        }
        fun mse(a: List<Double>, b: List<Double>) = a.indices.map { (a[it] - b[it]) * (a[it] - b[it]) }.average()
        fun cosine(a: List<Double>, b: List<Double>): Double? {
            val denominator = sqrt(a.sumOf { it * it }) * sqrt(b.sumOf { it * it })
            return if (denominator <= 1e-12) null else
                (a.indices.sumOf { a[it] * b[it] } / denominator).coerceIn(-1.0, 1.0)
        }
        val truth = predicted.keys.associateWith { reference.itemFactors.getValue(it) }
        val pairedCosines = predicted.mapNotNull { (id, vector) ->
            val a = cosine(vector, truth.getValue(id))
            val b = cosine(mean, truth.getValue(id))
            if (a == null || b == null) null else a to b
        }
        fun averageDefined(values: List<Double>): Double? = values.takeIf { it.isNotEmpty() }?.average()
        val alignedMse = predicted.map { (id, vector) -> mse(vector, truth.getValue(id)) }.average()
        // Shuffle only the fitted calibration descriptors, never the held-out labels.
        // The support/domain is identical by construction. This is a descriptive
        // negative-control distribution, not an independent-sample p-value.
        val ids = projector.trainingIds.sorted()
        val trainingRows = ids.map { calibrationEvidence.getValue(it).descriptor }
        val validationDescriptors = validationEvidence.mapValues { it.value.descriptor }
        val errors = (0 until 31).map { trial ->
            val shuffled = trainingRows.toMutableList()
            java.util.Collections.shuffle(shuffled, java.util.Random(721090L + trial))
            val control = requireNotNull(LabAcousticFactorProjection.fit(masked, ids.zip(shuffled).toMap()))
            val estimates = control.project(masked, trainingIds + validation.keys, validationDescriptors)
            check(estimates.keys == predicted.keys)
            estimates.map { (id, vector) -> mse(vector, truth.getValue(id)) }.average()
        }
        return LabAcousticRegressionSummary(
            validation.size, predicted.size,
            alignedMse,
            predicted.keys.map { mse(mean, truth.getValue(it)) }.average(),
            averageDefined(pairedCosines.map { it.first }),
            averageDefined(pairedCosines.map { it.second }),
            pairedCosines.size,
            errors.size, errors.average(), errors.minOrNull(), errors.count { it <= alignedMse + 1e-12 },
        )
    }
}
