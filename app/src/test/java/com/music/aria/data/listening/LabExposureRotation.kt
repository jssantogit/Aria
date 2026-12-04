package com.music.aria.data.listening

/** Lab-only candidate reorder; original ranking evidence is not modified. */
internal data class LabExposureRotationCandidate(
    val recordingId: String,
    val score: Double,
    val explicitRating: Double?,
    val earlySkipDominant: Boolean,
)

/**
 * Repeated artists across separate automatic decisions are not addressed by
 * within-list diversity alone. Try at most one nearby alternative.
 * Never cross a nonneutral star-rating boundary, or promote an early-skip-dominant item.
 */
internal object LabExposureRotation {
    private const val LOOKAHEAD = 4
    private const val MAX_GAP = 6.0
    private const val WINDOW_MS = 24 * 60 * 60 * 1000L
    private const val RECENT_COUNT = 3

    fun reorder(rows: List<LabExposureRotationCandidate>, credits: Map<String, String>,
        history: List<LabObservation>, cutoff: Long): List<String> {
        val ids = rows.map { it.recordingId }
        require(ids.size == ids.toSet().size && ids.all { it in credits })
        require(rows.all { it.score.isFinite() && (it.explicitRating == null ||
            (it.explicitRating.isFinite() && it.explicitRating in 1.0..5.0)) })
        require(history.all { it.endedAt < cutoff && it.recordingId in credits })
        require(history.zipWithNext().all { (a, b) -> a.endedAt <= b.endedAt })
        if (rows.size < 2) return ids
        val recentArtists = history.asReversed().asSequence()
            .filter { !it.manual && it.outcome != LabOutcome.INTERRUPTED && cutoff - it.endedAt <= WINDOW_MS }
            .take(RECENT_COUNT).map { credits.getValue(it.recordingId) }.toSet()
        val head = rows.first()
        fun neutral(row: LabExposureRotationCandidate) = row.explicitRating == null || row.explicitRating == 3.0
        if (!neutral(head) || credits.getValue(head.recordingId) !in recentArtists) return ids
        val prefix = rows.take(LOOKAHEAD).takeWhile(::neutral)
        val choice = prefix.drop(1).firstOrNull {
            !it.earlySkipDominant && credits.getValue(it.recordingId) !in recentArtists &&
                head.score - it.score <= MAX_GAP
        } ?: return ids
        return listOf(choice.recordingId) + ids.filterNot { it == choice.recordingId }
    }
}
