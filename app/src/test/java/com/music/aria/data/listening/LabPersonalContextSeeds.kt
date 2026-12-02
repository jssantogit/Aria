package com.music.aria.data.listening

/**
 * Short-lived intent signal, not a persisted taste or rating.
 * Use actual manual completions, never self-generated automatic positives.
 * The latest audible outcome for a recording must still be a manual completion.
 */
internal fun labPersonalContextSeeds(
    history: List<LabObservation>,
    ratings: Map<String, MusicTasteDirectRating>,
    eligible: Set<String>,
    cutoff: Long,
): List<LabPersonalEvidenceSeed> {
    val window = 2 * 86_400_000L
    require(cutoff >= window)
    require(history.all { it.recordingId in eligible && it.startedAt >= 0 &&
        it.startedAt < it.endedAt && it.endedAt < cutoff })
    require(history.zipWithNext().all { (a, b) -> a.endedAt < b.startedAt })
    require(ratings.all { (id, row) -> id in eligible && id == row.recordingId &&
        row.changedAtEpochMs in 0 until cutoff &&
        (row.stars == null || (row.stars.isFinite() && row.stars in 1.0..5.0)) })
    val latest = hashSetOf<String>()
    return history.asReversed().asSequence()
        .takeWhile { cutoff - it.endedAt < window }
        .filter { it.outcome != LabOutcome.INTERRUPTED }
        .filter { latest.add(it.recordingId) }
        .filter { it.manual && it.outcome == LabOutcome.COMPLETED &&
            (ratings[it.recordingId]?.stars?.let { stars -> stars > 3.0 } ?: true) }
        .take(16)
        .map {
            val recency = 1.0 - (cutoff - it.endedAt).toDouble() / window
            LabPersonalEvidenceSeed(it.recordingId, 1.0, 0.5 * recency, false)
        }
        .toList()
}
