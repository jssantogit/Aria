package com.music.aria.data.listening

/** Temporal fold-in uses the same frozen item space and independently observed windows. */
internal data class LabTemporalFactorPolicy(
    val recentWindowMs: Long = 7 * SyntheticListeningScenario.DAY,
    val recentWeight: Double = 0.65,
    val supportWeighted: Boolean = false,
    val supplementManualCompletion: Boolean = false,
) {
    init {
        require(recentWindowMs in SyntheticListeningScenario.DAY..28 * SyntheticListeningScenario.DAY)
        require(recentWeight.isFinite() && recentWeight in 0.0..1.0)
    }
}

internal data class LabTemporalFactorPrediction(
    val older: Map<String, Double>,
    val recent: Map<String, Double>,
    val combined: Map<String, Double>,
)

internal class LabTemporalFactorPredictor(
    private val model: LabLatentFactorModel,
    private val policy: LabTemporalFactorPolicy = LabTemporalFactorPolicy(),
) {
    fun predict(
        catalogKey: LabSharedCatalogKey,
        cutoff: Long,
        history: LabCollaborativeHistory,
        eligible: Set<String>,
        projectedFactors: Map<String, List<Double>> = emptyMap(),
    ): LabTemporalFactorPrediction {
        require(catalogKey == model.catalogKey && cutoff >= model.trainedBefore)
        require(cutoff >= policy.recentWindowMs)
        // Validate the entire history before partitioning. Do not hide future rows in a filter.
        require(history.observations.all { it.recordingId in eligible && it.endedAt < cutoff })
        require(history.ratings.all { it.recordingId in eligible && it.at < cutoff })
        require(history.ratings.zipWithNext().all { (a, b) -> a.at <= b.at })
        val boundary = cutoff - policy.recentWindowMs
        // Keep only the latest direct change per ID, including CLEAR. A superseded
        // older SET is never resurrected by partitioning into two horizons.
        val latest = history.ratings.associateBy { it.recordingId }.values
            .sortedWith(compareBy<LabRatingAction> { it.at }.thenBy { it.recordingId })
        val currentRatedIds = latest.filter { it.value != null }.mapTo(hashSetOf()) { it.recordingId }
        fun samples(recent: Boolean): List<LabFactorSample> {
            val partition = LabCollaborativeHistory(
                history.listenerId,
                history.observations.filter { (it.endedAt >= boundary) == recent },
                latest.filter { (it.at >= boundary) == recent },
            )
            val baseline = labFactorSamples(partition, eligible, cutoff)
            return if (!policy.supplementManualCompletion) baseline else
                labSupplementManualCompletionSamples(baseline, partition, currentRatedIds, model.itemFactors.keys)
        }
        val olderSamples = samples(false)
        val recentSamples = samples(true)
        val older = model.predictSamples(olderSamples, eligible, projectedFactors)
        val recent = model.predictSamples(recentSamples, eligible, projectedFactors)
        val combined = when {
            older.isEmpty() -> recent
            recent.isEmpty() -> older
            else -> {
                check(older.keys == recent.keys)
                // Only supported observations contribute confidence. Saturation prevents a
                // long history from permanently overwhelming a genuine recent shift.
                fun confidence(samples: List<LabFactorSample>): Double {
                    val mass = samples.filter { it.recordingId in model.itemFactors }.sumOf { it.weight }
                    return mass / (1.0 + mass)
                }
                val weight = if (policy.supportWeighted) {
                    val oldMass = (1.0 - policy.recentWeight) * confidence(olderSamples)
                    val newMass = policy.recentWeight * confidence(recentSamples)
                    check(oldMass + newMass > 0.0)
                    newMass / (oldMass + newMass)
                } else policy.recentWeight
                older.mapValues { (id, value) ->
                    ((1.0 - weight) * value + weight * recent.getValue(id))
                        .coerceIn(-1.0, 1.0)
                }
            }
        }
        return LabTemporalFactorPrediction(older, recent, combined)
    }
}
