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

internal data class LabManualReplayPair(val reference: LabManualReplaySummary, val challenger: LabManualReplaySummary)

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
        val a = mutableListOf<Int?>()
        val b = mutableListOf<Int?>()
        for ((index, choice) in targets) {
            // Copy causal evidence separately for each arm. No next ID, outcome or
            // model-generated feedback enters either policy's history.
            fun request() = LabDecisionRequest(choice.startedAt, eligible.toSet(),
                history.take(index), ratings.filter { it.at < choice.startedAt })
            fun position(ranking: List<String>): Int? {
                require(ranking.size == ranking.toSet().size && ranking.all { it in eligible })
                val index = ranking.indexOf(choice.recordingId)
                return if (index >= 0) index + 1 else null
            }
            a.add(position(reference(request())))
            b.add(position(challenger(request())))
        }
        fun summarize(positions: List<Int?>): LabManualReplaySummary {
            val hits = positions.map { it?.takeIf { rank -> rank <= k } }
            return LabManualReplaySummary(positions.size, positions.count { it != null },
                hits.takeIf { it.isNotEmpty() }?.let { rows -> rows.count { it != null }.toDouble() / rows.size },
                hits.takeIf { it.isNotEmpty() }?.map { if (it == null) 0.0 else 1.0 / it }?.average(),
                hits.takeIf { it.isNotEmpty() }?.map { if (it == null) 0.0 else ln(2.0) / ln(it + 1.0) }?.average(),
                automatic, incomplete)
        }
        return LabManualReplayPair(summarize(a), summarize(b))
    }
}
