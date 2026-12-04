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
    validateDiscoveryCandidates(rows)
    return rows.asSequence().filter {
        !it.observed && it.stars == null && it.personalAdjustment > 0.0
    }.map { it.recordingId }.toList()
}


private fun validateDiscoveryCandidates(rows: List<LabPersonalDiscoveryCandidate>) {
    require(rows.map { it.recordingId }.distinct().size == rows.size)
    require(rows.all { it.recordingId.isNotBlank() && it.personalAdjustment.isFinite() &&
        (it.stars == null || (it.stars.isFinite() && it.stars in 1.0..5.0)) })
}

/**
 * Discovery is an explicitly requested view, not a change to automatic
 * playback. Unknown affinity remains eligible; negative affinity is a soft
 * ordering signal, never an exclusion. Explicitly rated and already heard
 * tracks belong to the normal library views instead.
 */
internal fun labPersonalDiscoveryPriority(rows: List<LabPersonalDiscoveryCandidate>): List<String> {
    validateDiscoveryCandidates(rows)
    val positive = ArrayList<String>()
    val unknownOrNeutral = ArrayList<String>()
    val negative = ArrayList<String>()
    for (row in rows) {
        if (row.observed || row.stars != null) continue
        when {
            row.personalAdjustment > 0.0 -> positive.add(row.recordingId)
            row.personalAdjustment < 0.0 -> negative.add(row.recordingId)
            else -> unknownOrNeutral.add(row.recordingId)
        }
    }
    // Stable within each tier; no magnitude-based extrapolation or new metadata.
    return positive + unknownOrNeutral + negative
}
