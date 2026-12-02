package com.music.aria.data.listening

/**
 * Fold-in-only ablation: retain reference multi-event and explicit-rating samples.
 * A single deliberate completed choice can be weak positive evidence, but one
 * automatic completion, skip or interruption is not sufficient. No model retraining.
 */
internal fun labSupplementManualCompletionSamples(
    baseline: List<LabFactorSample>,
    partition: LabCollaborativeHistory,
    currentRatedIds: Set<String>,
    supportedIds: Set<String>,
): List<LabFactorSample> {
    require(baseline.map { it.recordingId }.distinct().size == baseline.size)
    require(baseline.all { it.listenerId == partition.listenerId })
    val existing = baseline.mapTo(hashSetOf()) { it.recordingId }
    val events = partition.observations.filter { it.outcome != LabOutcome.INTERRUPTED }
        .groupBy { it.recordingId }
    val additional = events.mapNotNull { (id, rows) ->
        if (id in existing || id in currentRatedIds || id !in supportedIds) return@mapNotNull null
        val event = rows.singleOrNull() ?: return@mapNotNull null
        if (!event.manual || event.outcome != LabOutcome.COMPLETED) return@mapNotNull null
        // Exactly the existing implicit-target smoothing extrapolated to one
        // observation. Fixed beforehand; do not tune against validation.
        LabFactorSample(partition.listenerId, id, 1.0 / 3.0, 1.0 / 5.0)
    }
    return (baseline + additional).sortedBy { it.recordingId }
}
