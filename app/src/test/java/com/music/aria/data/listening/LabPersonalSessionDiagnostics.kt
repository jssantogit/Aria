package com.music.aria.data.listening

/** Diagnostic of the same closed-loop decisions, not a new recommender or simulation. */
internal data class LabPersonalSessionDiagnostics(
    val steps: Int,
    val relevantExposures: Int,
    val firstHalfRelevant: Int,
    val secondHalfRelevant: Int,
    /** Zero-based first index of three consecutive relevant actual exposures; null if never achieved. */
    val sustainedRelevantAt: Int?,
    val unseenExposures: Int,
    val unseenRelevantExposures: Int,
    val unseenRelevantCompletions: Int,
)

internal fun labPersonalSessionDiagnostics(
    report: LabSimulationReport,
    eligible: Set<String>,
    prior: List<LabObservation>,
    relevantAt: (Long) -> Set<String>,
): LabPersonalSessionDiagnostics {
    require(report.eligibleCount == eligible.size && eligible.isNotEmpty())
    val decisions = report.decisions
    require(decisions.size in 2..112 && decisions.size % 2 == 0)
    require(decisions.zipWithNext().all { (a, b) -> a.at < b.at })
    require(prior.all { it.recordingId in eligible && it.endedAt < decisions.first().at })
    val observed = prior.mapTo(hashSetOf()) { it.recordingId }
    val hits = ArrayList<Boolean>(decisions.size)
    var unseen = 0
    var unseenRelevant = 0
    var unseenCompleted = 0
    for (decision in decisions) {
        require(decision.ranking.distinct().size == decision.ranking.size && decision.ranking.all { it in eligible })
        val relevant = relevantAt(decision.at)
        require(relevant.all { it in eligible })
        val response = decision.response
        require(response == null || (response.recordingId == decision.ranking.firstOrNull() &&
            response.startedAt == decision.at))
        val hit = response != null && response.recordingId in relevant
        hits.add(hit)
        if (response != null && observed.add(response.recordingId)) {
            unseen++
            if (hit) {
                unseenRelevant++
                if (response.outcome == LabOutcome.COMPLETED) unseenCompleted++
            }
        }
    }
    val half = hits.size / 2
    val sustained = hits.windowed(3).indexOfFirst { window -> window.all { it } }.takeIf { it >= 0 }
    return LabPersonalSessionDiagnostics(hits.size, hits.count { it }, hits.take(half).count { it },
        hits.drop(half).count { it }, sustained, unseen, unseenRelevant, unseenCompleted)
}

internal data class LabPersonalSessionComparison(
    val relevance: LabPairedComparison,
    val reference: LabPersonalSessionDiagnostics,
    val challenger: LabPersonalSessionDiagnostics,
)
