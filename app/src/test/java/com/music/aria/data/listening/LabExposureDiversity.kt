package com.music.aria.data.listening

import kotlin.math.ln

/** Lab diagnostics on actual exposures and the displayed top-K, not latent preferences. */
internal data class LabExposureDiversity(
    val exposures: Int,
    val uniqueRecordings: Int,
    val uniqueArtists: Int,
    val normalizedArtistEntropy: Double,
    val consecutiveArtistRepeatRate: Double?,
    val meanTopKArtistCoverage: Double,
)

internal fun labExposureDiversity(report: LabSimulationReport, credits: Map<String, String>, k: Int = 10): LabExposureDiversity {
    require(k > 0 && credits.isNotEmpty() && credits.values.all { it.isNotBlank() })
    require(report.eligibleCount == credits.size && report.decisions.isNotEmpty())
    require(report.decisions.all { decision ->
        decision.ranking.distinct().size == decision.ranking.size &&
            decision.ranking.all { it in credits } &&
            (decision.response == null || decision.response.recordingId == decision.ranking.firstOrNull())
    })
    val exposed = report.decisions.mapNotNull { it.response?.recordingId }
    val artists = exposed.map { credits.getValue(it) }
    val possibleArtists = credits.values.toSet().size
    val counts = artists.groupingBy { it }.eachCount()
    val entropy = if (artists.isEmpty() || possibleArtists <= 1) 0.0 else
        (-counts.values.sumOf { count ->
            val fraction = count.toDouble() / artists.size
            fraction * ln(fraction)
        } / ln(possibleArtists.toDouble())).coerceIn(0.0, 1.0)
    val repeat = if (artists.size < 2) null else
        artists.zipWithNext().count { (a, b) -> a == b }.toDouble() / (artists.size - 1)
    val depth = minOf(k, credits.size)
    val artistCeiling = minOf(depth, possibleArtists)
    val topCoverage = report.decisions.map { decision ->
        decision.ranking.take(depth).map { credits.getValue(it) }.distinct().size.toDouble() / artistCeiling
    }.average()
    return LabExposureDiversity(exposed.size, exposed.toSet().size, counts.size, entropy, repeat, topCoverage)
}

/** A diagnostic can share the exact same closed-loop exposures as the paired relevance report. */
internal data class LabDiversityComparison(
    val relevance: LabPairedComparison,
    val reference: LabExposureDiversity,
    val challenger: LabExposureDiversity,
)
