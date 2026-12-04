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
        require(if (response == null) decision.ranking.isEmpty() else
            response.recordingId == decision.ranking.firstOrNull() && response.startedAt == decision.at)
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

/** No identities, rating values or raw listening events cross the CI output boundary. */
internal fun LabPersonalSessionComparison.metricLine(condition: String): String {
    val key = relevance.key
    require(key.split == LabSplit.CALIBRATION && key.ordinal == 390)
    require(condition in setOf("clean", "sparse", "noisy", "absent", "taste"))
    require(reference.steps == 8 && challenger.steps == 8)
    fun cells(d: LabPersonalSessionDiagnostics, summary: LabPolicySummary): List<Int?> {
        require(d.relevantExposures in 0..summary.exposures)
        require(d.firstHalfRelevant in 0..4 && d.secondHalfRelevant in 0..4 &&
            d.firstHalfRelevant + d.secondHalfRelevant == d.relevantExposures)
        require(d.sustainedRelevantAt == null || (d.sustainedRelevantAt in 0..5 && d.relevantExposures >= 3))
        require(d.unseenExposures in 0..summary.exposures && d.unseenRelevantExposures in 0..d.unseenExposures &&
            d.unseenRelevantExposures <= d.relevantExposures &&
            d.unseenRelevantCompletions in 0..d.unseenRelevantExposures)
        return listOf(d.relevantExposures, d.firstHalfRelevant, d.secondHalfRelevant, d.sustainedRelevantAt,
            d.unseenExposures, d.unseenRelevantExposures, d.unseenRelevantCompletions)
    }
    return (listOf("ARIA_PERSONAL_SESSION_V1", key.ordinal, key.profile, key.ratingMode, condition, 8) +
        cells(reference, relevance.reference) + cells(challenger, relevance.challenger))
        .joinToString(",") { it?.toString() ?: "" }
}
