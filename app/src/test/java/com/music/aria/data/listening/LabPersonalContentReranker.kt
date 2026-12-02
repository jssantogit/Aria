package com.music.aria.data.listening

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Lab-only adapter to the existing native personal ranking stage. */
internal class LabPersonalContentReranker(
    private val history: () -> Pair<List<LabObservation>, List<LabRatingAction>>,
    private val now: () -> Long,
    private val openScope: () -> MusicSemanticReadScope?,
    private val policy: PersonalRankerPolicy = PersonalRankerPolicy(),
    private val chunkSize: Int = 400,
) : ExperimentalPersonalReranker {
    init { require(chunkSize in 1..500) }

    override suspend fun rerank(base: List<RankedRecordingCandidate>): List<RankedRecordingCandidate> {
        if (base.isEmpty()) return base
        val ids = base.validateTasteBase()
        if (ids.size > 2_000) return base // Preserve full ranking, never truncate library.
        val (events, ratings) = history()
        if (events.size > 10_000 || ratings.size > 10_000) return base
        val direct = ratings.associate { it.recordingId to MusicTasteDirectRating(it.recordingId, it.value, it.at) }
        if (!base.matchesTasteRatings(direct)) return base
        val cutoff = now()
        val scope = openScope() ?: return base
        val metadata = linkedMapOf<String, MusicSemanticEvidence>()
        for (chunk in ids.sorted().chunked(chunkSize)) {
            currentCoroutineContext().ensureActive()
            if (!scope.isCurrent()) return base
            val rows = scope.read(chunk)
            if (!scope.isCurrent()) return base
            require(rows.keys == chunk.toSet() && rows.all { (id, row) -> id == row.recordingId })
            metadata.putAll(rows)
        }
        val predictions = LabPersonalContentLearner().predict(cutoff, events, ratings, metadata)
        if (predictions.isEmpty() || !scope.isCurrent()) return base
        val ranked = base.map { candidate ->
            currentCoroutineContext().ensureActive()
            val prediction = predictions[candidate.recordingId]
            if (prediction == null || candidate.components.explicitPreference != 0.0) candidate else {
                val older = prediction.olderAffinity ?: 0.0
                val recent = prediction.recentAffinity ?: 0.0
                val prior = MusicTasteProfileScore(
                    adjustment = 12.0 * prediction.affinity,
                    longTermPositive = older.coerceAtLeast(0.0),
                    longTermNegative = (-older).coerceAtLeast(0.0),
                    recentPositive = recent.coerceAtLeast(0.0),
                    recentNegative = (-recent).coerceAtLeast(0.0),
                    protectedByDirectRating = false,
                )
                candidate.withTasteAdjustment(prior, policy)
            }
        }
        if (!scope.isCurrent()) return base
        return ranked.sortedWith(compareByDescending<RankedRecordingCandidate> { it.score }.thenBy { it.recordingId })
    }
}
