package com.music.aria.data.listening

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Optional experimental layer between the personal and session stages.
 * No persistence, candidate generation, queue mutation or rating propagation.
 * Snapshot construction remains caller-controlled and bounded.
 */
internal fun interface ExperimentalPersonalReranker {
    suspend fun rerank(base: List<RankedRecordingCandidate>): List<RankedRecordingCandidate>
}

/**
 * Apply the multi-interest prior without recalculating or replacing the first-party
 * score components. If explicit ratings disagree across reads, abstain for the
 * entire request rather than mixing a stale taste profile with the current rank.
 */
internal class ExperimentalMusicTasteReranker(
    private val readSnapshot: suspend (List<String>) -> MusicTasteSnapshot,
    private val builder: MusicTasteProfileBuilder = MusicTasteProfileBuilder(),
    private val scorer: MusicTasteProfileScorer = MusicTasteProfileScorer(),
    private val scorePolicy: PersonalRankerPolicy = PersonalRankerPolicy(),
    private val excludeOwnContribution: Boolean = false,
    private val maxCandidates: Int = 2_000,
) : ExperimentalPersonalReranker {
    init { require(maxCandidates in 1..2_000) }

    override suspend fun rerank(base: List<RankedRecordingCandidate>): List<RankedRecordingCandidate> {
        if (base.isEmpty()) return base
        val ids = base.map { it.recordingId }
        require(ids.distinct().size == ids.size)
        require(base.all { it.recordingId == it.features.recordingId && it.score.isFinite() &&
            it.components.total == it.score && it.tasteProfileScore == null &&
            it.components.tasteProfileAdjustment == 0.0 })
        // Optional enrichment must not break playback/library ranking on large libraries.
        // Preserve the complete baseline, never silently truncate eligible candidates.
        if (ids.size > maxCandidates) return base
        val snapshot = readSnapshot(ids)
        require(snapshot.semanticEvidence.keys == ids.toSet())
        require(snapshot.directRatings.keys.all { it in snapshot.semanticEvidence })
        if (base.any { candidate ->
            val historical = snapshot.directRatings[candidate.recordingId]
            historical?.stars != candidate.features.explicitRating ||
                (historical?.stars != null && historical.changedAtEpochMs != candidate.features.explicitRatedAtEpochMs)
        }) return base

        val result = base.map { candidate ->
            currentCoroutineContext().ensureActive()
            val affinity = builder.match(snapshot.semanticEvidence.getValue(candidate.recordingId),
                snapshot.profiles.profiles, excludeOwnContribution = excludeOwnContribution)
            val prior = scorer.score(affinity, candidate.features.explicitRating)
            require(prior.adjustment.isFinite())
            if (prior.adjustment == 0.0) candidate else {
                val total = (candidate.score + prior.adjustment)
                    .coerceIn(scorePolicy.minimumScore, scorePolicy.maximumScore)
                candidate.copy(
                    score = total,
                    components = candidate.components.copy(total = total,
                        tasteProfileAdjustment = total - candidate.score),
                    tasteProfileScore = prior,
                )
            }
        }
        return result.sortedWith(compareByDescending<RankedRecordingCandidate> { it.score }
            .thenBy { it.recordingId })
    }
}
