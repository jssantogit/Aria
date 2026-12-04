package com.music.aria.data.listening

/**
 * Lab-only session recovery. Repeated automatic early skips are evidence
 * of a poor current sequence, not proof that durable taste has changed.
 * Keep normal scores and ratings untouched; try one eligible alternative.
 */
internal data class LabPersonalRecoveryCandidate(
    val recordingId: String,
    val score: Double,
    val explicitRating: Double?,
    val earlySkipDominant: Boolean,
)

internal object LabPersonalRecovery {
    private const val WINDOW_MS = 24 * 60 * 60 * 1000L
    private const val REQUIRED_SKIPS = 3
    private const val LOOKAHEAD = 12
    private const val MAX_GAP = 18.0

    fun reorder(
        rows: List<LabPersonalRecoveryCandidate>,
        credits: Map<String, String>,
        history: List<LabObservation>,
        cutoff: Long,
    ): List<String> {
        val ids = rows.map { it.recordingId }
        require(ids.distinct().size == ids.size && ids.all { it in credits })
        require(credits.values.all { it.isNotBlank() })
        require(rows.all { it.score.isFinite() && (it.explicitRating == null ||
            (it.explicitRating.isFinite() && it.explicitRating in 1.0..5.0)) })
        require(cutoff >= WINDOW_MS && history.all { it.recordingId in credits &&
            it.startedAt >= 0 && it.startedAt < it.endedAt && it.endedAt < cutoff })
        require(history.zipWithNext().all { (a, b) -> a.endedAt < b.startedAt })
        if (rows.size < 2) return ids
        // Manual choices, completion, late skip or interruption break the
        // sequence. Do not read a hidden taste shift or infer new stars.
        val streak = history.asReversed().takeWhile {
            !it.manual && it.outcome == LabOutcome.EARLY_SKIP && cutoff - it.endedAt <= WINDOW_MS
        }.take(REQUIRED_SKIPS)
        if (streak.size < REQUIRED_SKIPS) return ids
        val skipped = streak.mapTo(hashSetOf()) { it.recordingId }
        val skippedArtists = skipped.mapTo(hashSetOf()) { credits.getValue(it) }
        if (skipped.size < 2) return ids
        val head = rows.first()
        // Recovery is restricted to the unrated/neutral prefix. A direct
        // nonneutral rating remains authoritative, even during recovery.
        fun neutral(row: LabPersonalRecoveryCandidate) =
            row.explicitRating == null || row.explicitRating == 3.0
        if (!neutral(head) || credits.getValue(head.recordingId) !in skippedArtists) return ids
        val recentlyObserved = history.asReversed().takeWhile {
            cutoff - it.endedAt <= WINDOW_MS
        }.mapTo(hashSetOf()) { it.recordingId }
        val alternative = rows.take(LOOKAHEAD).takeWhile(::neutral).drop(1).firstOrNull {
            it.recordingId !in recentlyObserved && credits.getValue(it.recordingId) !in skippedArtists &&
                !it.earlySkipDominant && head.score - it.score <= MAX_GAP
        } ?: return ids
        return listOf(alternative.recordingId) + ids.filterNot { it == alternative.recordingId }
    }
}
