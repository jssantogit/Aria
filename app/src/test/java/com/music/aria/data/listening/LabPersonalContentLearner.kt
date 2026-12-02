package com.music.aria.data.listening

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
    fun predict(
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
        val newest = observed.groupBy { it.recordingId }.mapValues { (_, rows) -> rows.maxOf { it.endedAt } }
        val ratingTimes = latest.filter { it.value != null }.associate { it.recordingId to it.at }
        fun bounded(rows: List<LabFactorSample>) = rows.sortedWith(
            compareByDescending<LabFactorSample> { it.recordingId in direct }
                .thenByDescending { ratingTimes[it.recordingId] ?: newest[it.recordingId] ?: 0L }
                .thenBy { it.recordingId },
        ).take(128)
        val older = bounded(samples(false))
        val recent = bounded(samples(true))
        if (older.isEmpty() && recent.isEmpty()) return emptyMap()
        fun similarity(a: MusicSemanticEvidence, b: MusicSemanticEvidence): Double? {
            val comparable = a.compareTo(b).fields.values.filter { it.complete && it.overlap != null }
            // Two corroborating channels. Missing metadata never implies dislike.
            val matching = comparable.mapNotNull { it.overlap }.filter { it >= 0.5 }
            if (matching.size < 2) return null
            return matching.average()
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
