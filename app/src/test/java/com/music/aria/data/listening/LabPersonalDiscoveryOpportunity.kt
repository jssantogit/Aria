package com.music.aria.data.listening

/** An optional discovery projection, never a playback or rating mutation. */
internal data class LabPersonalOpportunityCandidate(
    val recordingId: String,
    val observed: Boolean,
    val stars: Double?,
    val personalAdjustment: Double,
    val finalScore: Double,
)

internal data class LabPersonalOpportunity(
    val original: List<String>,
    val projected: List<String>,
    val promotedFromRank: Int?,
) {
    init {
        require(original.size == original.toSet().size && projected.size == original.size)
        require(projected.toSet() == original.toSet())
        require(promotedFromRank == null || promotedFromRank in 11..original.size)
    }
}

/**
 * Post-hoc diagnostic layered AFTER the existing production ControlledExplorationReranker.
 * It is not a replacement for that stage and never mutates the pipeline output.
 *
 * A zero personal adjustment means no signed model adjustment, NOT a different
 * genre, musical match, or preference. Never promote negative adjustments.
 * Protect the first four unseen/unrated candidates; at most one unsigned
 * candidate may move to slot five when all first ten have positive adjustment.
 * Reuse the existing ten-point score-gap ceiling while scanning beyond its
 * bounded lookahead. This measures whether semantic concentration is a
 * separate problem from ordinary listening-history underexposure.
 */
internal fun labPersonalDiscoveryOpportunity(rows: List<LabPersonalOpportunityCandidate>): LabPersonalOpportunity {
    require(rows.map { it.recordingId }.distinct().size == rows.size)
    require(rows.all { it.recordingId.isNotBlank() && it.personalAdjustment.isFinite() && it.finalScore.isFinite() &&
        (it.stars == null || (it.stars.isFinite() && it.stars in 1.0..5.0)) })
    val pool = rows.filter { !it.observed && it.stars == null }
    val original = pool.map { it.recordingId }
    fun unchanged() = LabPersonalOpportunity(original, original, null)
    if (pool.size <= 10 || pool.take(10).any { it.personalAdjustment <= 0.0 }) return unchanged()
    val displaced = pool[4]
    val index = (10 until pool.size).firstOrNull { i ->
        val candidate = pool[i]
        candidate.personalAdjustment == 0.0 && displaced.finalScore - candidate.finalScore <= 10.0
    } ?: return unchanged()
    val projected = original.toMutableList()
    projected.add(4, projected.removeAt(index))
    return LabPersonalOpportunity(original, projected, index + 1)
}

/** Current eligibility follows the latest explicit action; a terminal CLEAR is not a rating. */
internal fun labCurrentlyRatedRecordingIds(actions: List<LabRatingAction>): Set<String> =
    actions.associate { it.recordingId to it.value }.filterValues { it != null }.keys
