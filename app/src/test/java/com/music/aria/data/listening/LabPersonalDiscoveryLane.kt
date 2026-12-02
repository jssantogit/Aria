package com.music.aria.data.listening

/**
 * Separate optional discovery view, never a mutation of the automatic queue.
 * The full personal ranking must be computed first so familiar music remains
 * available as evidence. Missing evidence does not qualify a recommendation.
 */
internal data class LabPersonalDiscoveryCandidate(
    val recordingId: String,
    val observed: Boolean,
    val stars: Double?,
    val personalAdjustment: Double,
)

internal fun labPersonalDiscoveryLane(rows: List<LabPersonalDiscoveryCandidate>): List<String> {
    require(rows.map { it.recordingId }.distinct().size == rows.size)
    require(rows.all { it.recordingId.isNotBlank() && it.personalAdjustment.isFinite() &&
        (it.stars == null || (it.stars.isFinite() && it.stars in 1.0..5.0)) })
    return rows.asSequence().filter {
        !it.observed && it.stars == null && it.personalAdjustment > 0.0
    }.map { it.recordingId }.toList()
}
