package com.music.aria.data.listening

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Single-listener, memory-based experiment. No fitted item space, external
 * listener corpus, network request, user identity or persistent model.
 * Inputs are strictly observed events, current stars and authorized metadata.
 */
internal data class LabPersonalContentPrediction(
    val affinity: Double,
    val olderAffinity: Double?,
    val recentAffinity: Double?,
    val olderSupport: Int,
    val recentSupport: Int,
)

internal class LabPersonalContentLearner {
    suspend fun predict(
        cutoff: Long,
        observed: List<LabObservation>,
        ratings: List<LabRatingAction>,
        metadata: Map<String, MusicSemanticEvidence>,
    ): Map<String, LabPersonalContentPrediction> {
        require(cutoff >= 7 * SyntheticListeningScenario.DAY)
        require(metadata.size <= 2_000 && observed.size <= 10_000 && ratings.size <= 10_000)
        require(metadata.all { (id, row) -> id == row.recordingId })
        val eligible = metadata.keys
        require(observed.all { it.recordingId in eligible && it.endedAt < cutoff })
        require(ratings.all { it.recordingId in eligible && it.at < cutoff })
        require(ratings.zipWithNext().all { (a, b) -> a.at <= b.at })
        val boundary = cutoff - 7 * SyntheticListeningScenario.DAY
        val latest = ratings.associateBy { it.recordingId }.values
            .sortedWith(compareBy<LabRatingAction> { it.at }.thenBy { it.recordingId })
        val direct = latest.filter { it.value != null }.mapTo(hashSetOf()) { it.recordingId }
        fun samples(recent: Boolean): List<LabFactorSample> {
            val events = observed.filter {
                (it.endedAt >= boundary) == recent && it.recordingId !in direct
            }
            val actions = latest.filter { (it.at >= boundary) == recent }
            // Reuse the fixed native-star/implicit target formula, NOT factor training.
            return labFactorSamples(LabCollaborativeHistory("local", events, actions), eligible, cutoff)
        }
        // Bound work by recent distinct evidence, not number of users. Direct
        // ratings precede implicit samples within each horizon, then recency.
        val ratingTimes = latest.filter { it.value != null }.associate { it.recordingId to it.at }
        fun bounded(recent: Boolean): List<LabFactorSample> {
            val newest = observed.filter { (it.endedAt >= boundary) == recent }
                .groupBy { it.recordingId }.mapValues { (_, rows) -> rows.maxOf { it.endedAt } }
            return samples(recent).filter { it.target != 0.0 }.sortedWith(
                compareByDescending<LabFactorSample> { it.recordingId in direct }
                    .thenByDescending { ratingTimes[it.recordingId] ?: newest[it.recordingId] ?: 0L }
                    .thenBy { it.recordingId },
            ).take(128)
        }
        val older = bounded(false)
        val recent = bounded(true)
        if (older.isEmpty() && recent.isEmpty()) return emptyMap()
        val fields = MusicSemanticField.values()
        fun similarity(a: MusicSemanticEvidence, b: MusicSemanticEvidence): Double? {
            // Match complete channels only. Avoid constructing pairwise maps/sets
            // in the bounded candidate×seed hot loop.
            var count = 0
            var sum = 0.0
            for (field in fields) {
                val left = a.labels[field] ?: continue
                val right = b.labels[field] ?: continue
                if (left.coverage != MusicSemanticCoverage.COMPLETE ||
                    right.coverage != MusicSemanticCoverage.COMPLETE ||
                    left.values.isEmpty() || right.values.isEmpty()) continue
                val intersection = left.values.count { it in right.values }
                val overlap = intersection.toDouble() / (left.values.size + right.values.size - intersection)
                if (overlap >= 0.5) {
                    count++
                    sum += overlap
                }
            }
            return if (count < 2) null else sum / count
        }
        data class Window(val affinity: Double, val support: Int)
        fun window(candidate: MusicSemanticEvidence, rows: List<LabFactorSample>): Window? {
            var numerator = 0.0
            var mass = 0.0
            var support = 0
            for (seed in rows) {
                // Leave own contribution out; direct preference already enters native scoring.
                if (seed.recordingId == candidate.recordingId || seed.target == 0.0) continue
                val match = similarity(candidate, metadata.getValue(seed.recordingId)) ?: continue
                val weight = match * seed.weight
                numerator += weight * seed.target
                mass += weight
                support++
            }
            if (support < 2) return null
            return Window((numerator / (1.0 + mass)).coerceIn(-1.0, 1.0), support)
        }
        return metadata.toSortedMap().mapNotNull { (id, row) ->
            currentCoroutineContext().ensureActive()
            val a = window(row, older)
            val b = window(row, recent)
            if (a == null && b == null) null else {
                val affinity = when {
                    a == null -> requireNotNull(b).affinity
                    b == null -> a.affinity
                    else -> 0.35 * a.affinity + 0.65 * b.affinity
                }
                id to LabPersonalContentPrediction(affinity, a?.affinity, b?.affinity, a?.support ?: 0, b?.support ?: 0)
            }
        }.toMap()
    }
}
