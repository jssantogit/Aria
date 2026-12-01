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
        fun averageDefined(values: List<Double>): Double? = values.takeIf { it.isNotEmpty() }?.average()
        return LabAcousticRegressionSummary(
            validation.size, predicted.size,
            predicted.map { (id, vector) -> mse(vector, truth.getValue(id)) }.average(),
            predicted.keys.map { mse(mean, truth.getValue(it)) }.average(),
            averageDefined(predicted.mapNotNull { (id, vector) -> cosine(vector, truth.getValue(id)) }),
            averageDefined(predicted.keys.mapNotNull { cosine(mean, truth.getValue(it)) }),
        )
    }
}
