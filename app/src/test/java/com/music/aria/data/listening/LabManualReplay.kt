package com.music.aria.data.listening

import kotlin.math.ln

/**
 * Open-loop positive-only diagnostic. A manual completed choice is one observed
 * item, not exhaustive relevance; absent/unplayed candidates are not negatives.
 * No causal satisfaction, completion or skip estimates are produced.
 */
internal data class LabManualReplaySummary(
    val observedChoices: Int,
    val rankedChoices: Int,
    val hitRateAtK: Double?,
    val reciprocalRankAtK: Double?,
    val discountedHitAtK: Double?,
    val unselectedAutomatic: Int,
    val unselectedIncomplete: Int,
)

/** The partitions describe only history strictly before each observed manual choice. */
internal enum class LabManualChoiceFamiliarity {
    NO_PRIOR_OBSERVATION, OBSERVED_WITHOUT_COMPLETION, PRIOR_COMPLETION,
}

internal enum class LabManualChoiceRating {
    UNRATED, NEGATIVE, NEUTRAL, POSITIVE,
}

internal data class LabManualChoiceMetrics(
    val choices: Int,
    val rankedChoices: Int,
    val hitRateAtK: Double?,
    val reciprocalRankAtK: Double?,
    val discountedHitAtK: Double?,
)

/** Paired changes, treating ranks beyond K (and absent ranks) as misses. */
internal data class LabManualChoiceTransitions(
    val bothHit: Int,
    val gainedHit: Int,
    val lostHit: Int,
    val bothMiss: Int,
    val rankWins: Int,
    val rankTies: Int,
    val rankLosses: Int,
)

internal data class LabManualChoiceSlice(
    val reference: LabManualChoiceMetrics,
    val challenger: LabManualChoiceMetrics,
    val transitions: LabManualChoiceTransitions,
)

internal data class LabManualReplayPair(
    val reference: LabManualReplaySummary,
    val challenger: LabManualReplaySummary,
    val familiarity: Map<LabManualChoiceFamiliarity, LabManualChoiceSlice>,
    val currentRating: Map<LabManualChoiceRating, LabManualChoiceSlice>,
    val transitions: LabManualChoiceTransitions,
    val discovery: LabDiscoverySummary,
)

internal object LabManualReplay {
    suspend fun compare(
        history: List<LabObservation>,
        ratings: List<LabRatingAction>,
        eligible: Set<String>,
        start: Long,
        endExclusive: Long,
        k: Int = 10,
        reference: suspend (LabDecisionRequest) -> List<String>,
        challenger: suspend (LabDecisionRequest) -> List<String>,
    ): LabManualReplayPair {
        require(start >= 0 && endExclusive > start && eligible.isNotEmpty() && k in 1..100)
        require(eligible.size <= 20_000 && history.size <= 10_000 && ratings.size <= 10_000)
        require(history.all { it.recordingId in eligible && it.startedAt >= 0 && it.startedAt < it.endedAt && it.endedAt < endExclusive })
        require(history.zipWithNext().all { (a, b) -> a.endedAt < b.startedAt })
        require(ratings.zipWithNext().all { (a, b) -> a.at <= b.at })
        require(ratings.map { it.recordingId to it.at }.distinct().size == ratings.size)
        val eventEnds = history.map { it.recordingId to it.endedAt }.toSet()
        require(ratings.all { (it.recordingId to it.at) in eventEnds })
        val window = history.withIndex().filter { it.value.startedAt >= start }
        val targets = window.filter { it.value.manual && it.value.outcome == LabOutcome.COMPLETED }
        require(targets.size <= 112)
        val automatic = window.count { !it.value.manual }
        val incomplete = window.count { it.value.manual && it.value.outcome != LabOutcome.COMPLETED }
        data class PairedChoice(
            val familiarity: LabManualChoiceFamiliarity,
            val rating: LabManualChoiceRating,
            val referencePosition: Int?,
            val challengerPosition: Int?,
        )
        val pairs = ArrayList<PairedChoice>(targets.size)
        val discovery = ArrayList<LabDiscoveryChoice>()
        for ((index, choice) in targets) {
            val prior = history.take(index)
            val priorRatings = ratings.filter { it.at < choice.startedAt }
            val priorChoice = prior.filter { it.recordingId == choice.recordingId }
            val familiarity = when {
                priorChoice.isEmpty() -> LabManualChoiceFamiliarity.NO_PRIOR_OBSERVATION
                priorChoice.any { it.outcome == LabOutcome.COMPLETED } -> LabManualChoiceFamiliarity.PRIOR_COMPLETION
                else -> LabManualChoiceFamiliarity.OBSERVED_WITHOUT_COMPLETION
            }
            // Latest CLEAR remains unrated; an earlier positive action is not resurrected.
            val stars = priorRatings.lastOrNull { it.recordingId == choice.recordingId }?.value
            val rating = when {
                stars == null -> LabManualChoiceRating.UNRATED
                stars < 3.0 -> LabManualChoiceRating.NEGATIVE
                stars == 3.0 -> LabManualChoiceRating.NEUTRAL
                else -> LabManualChoiceRating.POSITIVE
            }
            // Identical causal evidence, copied separately. Neither policy receives
            // the target identity, its stratum, its outcome or generated feedback.
            fun request() = LabDecisionRequest(choice.startedAt, eligible.toSet(),
                prior.toList(), priorRatings.toList())
            fun position(ranking: List<String>): Int? {
                require(ranking.size == ranking.toSet().size && ranking.all { it in eligible })
                val position = ranking.indexOf(choice.recordingId)
                return if (position >= 0) position + 1 else null
            }
            val referenceRanking = reference(request()).toList()
            val challengerRanking = challenger(request()).toList()
            val referencePosition = position(referenceRanking)
            val challengerPosition = position(challengerRanking)
            labUnobservedChoice(eligible, prior, choice.recordingId, referenceRanking, challengerRanking)?.let(discovery::add)
            pairs.add(PairedChoice(familiarity, rating, referencePosition, challengerPosition))
        }
        fun metrics(positions: List<Int?>): LabManualChoiceMetrics {
            val hits = positions.map { it?.takeIf { rank -> rank <= k } }
            return LabManualChoiceMetrics(positions.size, positions.count { it != null },
                hits.takeIf { it.isNotEmpty() }?.let { rows -> rows.count { it != null }.toDouble() / rows.size },
                hits.takeIf { it.isNotEmpty() }?.map { if (it == null) 0.0 else 1.0 / it }?.average(),
                hits.takeIf { it.isNotEmpty() }?.map { if (it == null) 0.0 else ln(2.0) / ln(it + 1.0) }?.average())
        }
        fun summarize(rows: List<PairedChoice>): LabManualChoiceSlice {
            val ranks = rows.map { (it.referencePosition?.coerceAtMost(k + 1) ?: k + 1) to
                (it.challengerPosition?.coerceAtMost(k + 1) ?: k + 1) }
            val transitions = LabManualChoiceTransitions(
                bothHit = ranks.count { (a, b) -> a <= k && b <= k },
                gainedHit = ranks.count { (a, b) -> a > k && b <= k },
                lostHit = ranks.count { (a, b) -> a <= k && b > k },
                bothMiss = ranks.count { (a, b) -> a > k && b > k },
                rankWins = ranks.count { (a, b) -> b < a },
                rankTies = ranks.count { (a, b) -> b == a },
                rankLosses = ranks.count { (a, b) -> b > a },
            )
            check(transitions.bothHit + transitions.gainedHit + transitions.lostHit + transitions.bothMiss == rows.size)
            check(transitions.rankWins + transitions.rankTies + transitions.rankLosses == rows.size)
            return LabManualChoiceSlice(metrics(rows.map { it.referencePosition }),
                metrics(rows.map { it.challengerPosition }), transitions)
        }
        val total = summarize(pairs)
        fun overall(row: LabManualChoiceMetrics) = LabManualReplaySummary(
            row.choices, row.rankedChoices, row.hitRateAtK, row.reciprocalRankAtK, row.discountedHitAtK,
            automatic, incomplete,
        )
        // Include empty slices explicitly. Marginal partitions overlap one another;
        // do not sum familiarity totals and rating totals as independent choices.
        val familiarity = LabManualChoiceFamiliarity.values().associateWith { group ->
            summarize(pairs.filter { it.familiarity == group })
        }
        val currentRating = LabManualChoiceRating.values().associateWith { group ->
            summarize(pairs.filter { it.rating == group })
        }
        check(familiarity.values.sumOf { it.reference.choices } == pairs.size)
        check(currentRating.values.sumOf { it.reference.choices } == pairs.size)
        check(discovery.size == familiarity.getValue(LabManualChoiceFamiliarity.NO_PRIOR_OBSERVATION).reference.choices)
        return LabManualReplayPair(overall(total.reference), overall(total.challenger), familiarity, currentRating,
            total.transitions, labSummarizeDiscovery(discovery, k))
    }
}
