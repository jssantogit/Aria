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

/** Shared bounded score composition for both experimental readers. */
internal fun RankedRecordingCandidate.withTasteAdjustment(
    prior: MusicTasteProfileScore,
    scorePolicy: PersonalRankerPolicy,
): RankedRecordingCandidate {
    require(prior.adjustment.isFinite())
    if (prior.adjustment == 0.0) return this
    val total = (score + prior.adjustment).coerceIn(scorePolicy.minimumScore, scorePolicy.maximumScore)
    return copy(
        score = total,
        components = components.copy(total = total, tasteProfileAdjustment = total - score),
        tasteProfileScore = prior,
    )
}

internal fun List<RankedRecordingCandidate>.validateTasteBase(): List<String> {
    val ids = map { it.recordingId }
    require(ids.distinct().size == ids.size)
    require(all { it.recordingId == it.features.recordingId && it.score.isFinite() &&
        it.components.total == it.score && it.tasteProfileScore == null &&
        it.components.tasteProfileAdjustment == 0.0 })
    return ids
}

internal fun List<RankedRecordingCandidate>.matchesTasteRatings(
    ratings: Map<String, MusicTasteDirectRating>,
): Boolean = all { candidate ->
    val historical = ratings[candidate.recordingId]
    historical?.stars == candidate.features.explicitRating &&
        (historical?.stars == null || historical.changedAtEpochMs == candidate.features.explicitRatedAtEpochMs)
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
    private val guard: MusicTasteMatchGuard = MusicTasteMatchGuard(),
) : ExperimentalPersonalReranker {
    init { require(maxCandidates in 1..2_000) }

    override suspend fun rerank(base: List<RankedRecordingCandidate>): List<RankedRecordingCandidate> {
        if (base.isEmpty()) return base
        val ids = base.validateTasteBase()
        // Optional enrichment must not break playback/library ranking on large libraries.
        // Preserve the complete baseline, never silently truncate eligible candidates.
        if (ids.size > maxCandidates) return base
        val snapshot = readSnapshot(ids)
        require(snapshot.semanticEvidence.keys == ids.toSet())
        require(snapshot.directRatings.keys.all { it in snapshot.semanticEvidence })
        if (!base.matchesTasteRatings(snapshot.directRatings)) return base

        val result = base.map { candidate ->
            currentCoroutineContext().ensureActive()
            val affinity = builder.match(snapshot.semanticEvidence.getValue(candidate.recordingId),
                snapshot.profiles.profiles, excludeOwnContribution = excludeOwnContribution, guard = guard)
            candidate.withTasteAdjustment(scorer.score(affinity, candidate.features.explicitRating), scorePolicy)
        }
        return result.sortedWith(compareByDescending<RankedRecordingCandidate> { it.score }
            .thenBy { it.recordingId })
    }
}
