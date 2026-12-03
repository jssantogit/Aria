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
 * Conservative full-pool discovery alternative. A zero personal adjustment is
 * lack of a signed model adjustment, NOT evidence of a different genre, a
 * musical match, or preference. Never promote negatively adjusted recordings.
 * The original top four are protected; at most one unheard, unrated candidate
 * can move into slot five when all first ten have positive adjustment.
 * The existing ten-point exploration score-gap ceiling is reused, but scanning
 * the full discovery pool is a separate opt-in experiment, not the queue policy.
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
