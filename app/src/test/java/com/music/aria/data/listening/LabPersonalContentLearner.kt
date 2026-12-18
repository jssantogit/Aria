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
    val contextAffinity: Double? = null,
    val contextSupport: Int = 0,
)

internal class LabPersonalContentLearner {
    suspend fun predict(
        cutoff: Long,
        observed: List<LabObservation>,
        ratings: List<LabRatingAction>,
        metadata: Map<String, MusicSemanticEvidence>,
        artistIds: Map<String, String>? = null,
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
            val ordered = samples(recent).filter { it.target != 0.0 }.sortedWith(
                compareByDescending<LabFactorSample> { it.recordingId in direct }
                    .thenByDescending { ratingTimes[it.recordingId] ?: newest[it.recordingId] ?: 0L }
                    .thenBy { it.recordingId },
            )
            return if (artistIds == null) ordered.take(128) else {
                val identified = ordered.filter {
                    artistIds[it.recordingId]?.isNotBlank() == true
                }
                if (identified.size <= 128) identified else {
                    val counts = mutableMapOf<Pair<String, Int>, Int>()
                    identified.filter { sample ->
                        val key = artistIds.getValue(sample.recordingId) to if (sample.target > 0.0) 1 else -1
                        val count = counts.getOrDefault(key, 0)
                        if (count >= 2) false else {
                            counts[key] = count + 1
                            true
                        }
                    }.take(128)
                }
            }
        }
        val older = bounded(false)
        val recent = bounded(true)
        if (older.isEmpty() && recent.isEmpty()) return emptyMap()
        fun seeds(samples: List<LabFactorSample>) = samples.map {
            LabPersonalEvidenceSeed(it.recordingId, it.target, it.weight, it.recordingId in direct)
        }
        val donorIds = (older + recent).mapTo(hashSetOf()) { it.recordingId }
        val donorArtistIds = artistIds?.let { supplied ->
            donorIds.associateWith { supplied.getValue(it) }
        }
        val profile = LabPersonalContentProfile(seeds(older), seeds(recent),
            metadata.filterKeys { it in donorIds }, artistIds = donorArtistIds)
        return metadata.toSortedMap().mapNotNull { (id, row) ->
            currentCoroutineContext().ensureActive()
            profile.predict(row)?.let { id to it }
        }.toMap()
    }
}
