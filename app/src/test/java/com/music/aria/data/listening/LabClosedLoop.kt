package com.music.aria.data.listening

import kotlin.math.ln

/** Independent metrics, with undefined relevance represented explicitly. */
internal data class LabRankingMetrics(
    val precision: Double,
    val recall: Double?,
    val ndcg: Double?,
)

internal fun labRankingMetrics(
    ranking: List<String>,
    eligible: Set<String>,
    relevant: Set<String>,
    k: Int,
): LabRankingMetrics {
    require(k > 0 && eligible.isNotEmpty())
    require(ranking.size == ranking.toSet().size && ranking.all { it in eligible })
    require(relevant.all { it in eligible })
    val depth = minOf(k, eligible.size)
    val top = ranking.take(depth)
    val hits = top.count { it in relevant }
    fun discount(index: Int) = ln(2.0) / ln(index + 2.0)
    val dcg = top.mapIndexed { index, id -> if (id in relevant) discount(index) else 0.0 }.sum()
    val ideal = (0 until minOf(depth, relevant.size)).sumOf { discount(it) }
    return LabRankingMetrics(
        precision = hits.toDouble() / depth,
        recall = if (relevant.isEmpty()) null else hits.toDouble() / relevant.size,
        ndcg = if (ideal == 0.0) null else dcg / ideal,
    )
}

/** Only observable history and candidate availability cross into the policy. */
internal data class LabDecisionRequest(
    val cutoff: Long,
    val eligible: Set<String>,
    val observed: List<LabObservation>,
    val ratingActions: List<LabRatingAction> = emptyList(),
    val entityRatingActions: List<LabEntityRatingAction> = emptyList(),
)

internal data class LabDecision(
    val at: Long,
    val ranking: List<String>,
    val response: LabObservation?,
    val relevance: LabRankingMetrics,
    val ratingAction: LabRatingAction? = null,
    val entityRatingActions: List<LabEntityRatingAction> = emptyList(),
    val targetRelevance: LabRankingMetrics? = null,
)

internal data class LabSimulationReport(val decisions: List<LabDecision>, val eligibleCount: Int) {
    val exposures: Int get() = decisions.count { it.response != null }
    val abstentions: Int get() = decisions.size - exposures
    val distinctExposures: Int get() = decisions.mapNotNull { it.response?.recordingId }.toSet().size
    val coverage: Double get() = distinctExposures.toDouble() / eligibleCount
    val interruptions: Int get() = decisions.count { it.response?.outcome == LabOutcome.INTERRUPTED }
    val completions: Int get() = decisions.count { it.response?.outcome == LabOutcome.COMPLETED }
    val skips: Int get() = decisions.count {
        it.response?.outcome in setOf(LabOutcome.EARLY_SKIP, LabOutcome.LATE_SKIP)
    }
    val completionRate: Double? get() = (exposures - interruptions).takeIf { it > 0 }
        ?.let { completions.toDouble() / it }
    val skipRate: Double? get() = (exposures - interruptions).takeIf { it > 0 }
        ?.let { skips.toDouble() / it }
}

/**
 * Closed-loop simulator, not production recommendation code. Each decision exposes
 * only the first ranked candidate; empty rankings are counted as abstentions.
 * Subsequent requests see the observed response, not the latent oracle.
 */
internal class LabClosedLoop(private val scenario: SyntheticListeningScenario) {
    suspend fun run(
        start: Long,
        steps: Int,
        intervalMs: Long = 6 * 3_600_000L,
        k: Int = 10,
        ratingMode: LabRatingMode = LabRatingMode.NONE,
        includeEntityRatings: Boolean = false,
        targetSubset: Set<String>? = null,
        policy: suspend (LabDecisionRequest) -> List<String>,
    ): LabSimulationReport {
        require(start in SyntheticListeningScenario.START..SyntheticListeningScenario.END)
        require(steps in 1..112 && intervalMs >= 180_001L && k > 0)
        val last = Math.addExact(start, Math.multiplyExact((steps - 1).toLong(), intervalMs))
        require(last <= SyntheticListeningScenario.END - 180_000L)
        val eligible = scenario.catalog.mapTo(linkedSetOf()) { it.recordingId }
        require(targetSubset == null || (targetSubset.isNotEmpty() && targetSubset.all { it in eligible }))
        val history = scenario.observedBefore(start).toMutableList()
        val ratings = mutableListOf<LabRatingAction>()
        val entityRatings = mutableListOf<LabEntityRatingAction>()
        // Reconstruct only actions from the completed warmup, in chronological order.
        history.forEachIndexed { index, observation ->
            val prior = history.subList(0, index)
            scenario.ratingAfter(observation, prior, ratings, ratingMode)?.let(ratings::add)
            if (includeEntityRatings) entityRatings.addAll(scenario.entityRatingsAfter(observation, prior, entityRatings, ratingMode))
        }
        val decisions = ArrayList<LabDecision>(steps)
        repeat(steps) { index ->
            val at = start + index * intervalMs
            check(history.all { it.endedAt < at })
            check(ratings.all { it.at < at })
            check(entityRatings.all { it.at < at })
            val ranking = policy(LabDecisionRequest(at, eligible.toSet(), history.toList(), ratings.toList(), entityRatings.toList())).toList()
            val relevant = scenario.relevantAt(at)
            val metrics = labRankingMetrics(ranking, eligible, relevant, k)
            // Target recall/NDCG judge only relevant withheld IDs at their actual full-list positions.
            val targeted = targetSubset?.let { labRankingMetrics(ranking, eligible, relevant.intersect(it), k) }
            val response = ranking.firstOrNull()?.let { scenario.react(it, at, history) }
            val rating = response?.let { scenario.ratingAfter(it, history, ratings, ratingMode) }
            val entityActions = if (includeEntityRatings && response != null)
                scenario.entityRatingsAfter(response, history, entityRatings, ratingMode) else emptyList()
            if (response != null) history.add(response)
            if (rating != null) ratings.add(rating)
            entityRatings.addAll(entityActions)
            decisions.add(LabDecision(at, ranking, response, metrics, rating, entityActions, targeted))
        }
        return LabSimulationReport(decisions.toList(), eligible.size)
    }
}
