package com.music.aria.data.listening

import androidx.room.withTransaction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class MusicTasteSeedInput(
    val temporal: TemporalTasteEvidence,
    val rating: MusicTasteDirectRating?,
)

internal enum class MusicTasteSeedPlanStatus { COMPLETE, SCAN_LIMIT, SEED_LIMIT }

/** Only evidence-bearing canonical recordings, never a truncated lexicographic prefix. */
internal data class MusicTasteSeedPlan(
    val cutoff: Long,
    val candidateCount: Int,
    val status: MusicTasteSeedPlanStatus,
    val inputs: Map<String, MusicTasteSeedInput>,
    /** All historical direct changes, including neutral and clear, for stale-base checks. */
    val directRatings: Map<String, MusicTasteDirectRating> = emptyMap(),
) {
    init {
        require(candidateCount >= 0)
        require(inputs.size <= candidateCount)
        require(directRatings.size <= candidateCount)
        require(status == MusicTasteSeedPlanStatus.COMPLETE || (inputs.isEmpty() && directRatings.isEmpty()))
    }
}

/**
 * First phase of a larger-library experiment: discover seed recordings independently
 * of how many candidates need matching. This does not retrieve catalog metadata,
 * score candidates, or activate the experimental reranker.
 *
 * Bounded transaction across listening/rating batches. Large reads may delay writes;
 * measure on Android before considering this for a production path.
 */
internal class RoomMusicTasteSeedPlanReader(
    private val listening: ListeningEventDatabase,
    private val scanLimit: Int = 50_000,
    private val seedLimit: Int = 2_000,
    private val chunkSize: Int = 500,
) {
    init {
        require(scanLimit in 1..100_000)
        require(seedLimit in 1..2_000)
        require(chunkSize in 1..500)
    }

    suspend fun read(recordingIds: List<String>, cutoff: Long): MusicTasteSeedPlan {
        val day = 86_400_000L
        require(cutoff >= 28 * day)
        require(recordingIds.none { it.isBlank() })
        val ids = recordingIds.distinct().sorted()
        fun result(status: MusicTasteSeedPlanStatus, inputs: Map<String, MusicTasteSeedInput> = emptyMap(),
            ratings: Map<String, MusicTasteDirectRating> = emptyMap()) =
            MusicTasteSeedPlan(cutoff, ids.size, status, inputs, ratings)
        if (ids.size > scanLimit) return result(MusicTasteSeedPlanStatus.SCAN_LIMIT)
        if (ids.isEmpty()) return result(MusicTasteSeedPlanStatus.COMPLETE)
        return listening.withTransaction {
            val output = linkedMapOf<String, MusicTasteSeedInput>()
            val allRatings = linkedMapOf<String, MusicTasteDirectRating>()
            val empty = TasteWindowEvidence(0, 0, 0)
            for (chunk in ids.chunked(chunkSize)) {
                currentCoroutineContext().ensureActive()
                val ratings = listening.recordingRatingDao().latestChangesBeforeForIds(chunk, cutoff)
                    .associate { it.recordingId to it.toTasteDirectRating(cutoff) }
                val temporal = listening.listeningEventDao()
                    .temporalTasteEvidence(chunk, cutoff - 28 * day, cutoff - 7 * day, cutoff)
                    .associateBy { it.recordingId }
                require(ratings.keys.all { it in chunk } && temporal.keys.all { it in chunk })
                allRatings.putAll(ratings)
                // Cold IDs are not expanded into thousands of synthetic zero-evidence objects.
                for (id in (ratings.keys + temporal.keys).sorted()) {
                    val row = temporal[id]
                    val history = if (row == null) TemporalTasteEvidence(id, empty, empty)
                    else TemporalTasteEvidence(id,
                        TasteWindowEvidence(row.recentCompletions, row.recentEarlySkips, row.recentLateSkips),
                        TasteWindowEvidence(row.olderCompletions, row.olderEarlySkips, row.olderLateSkips))
                    val rating = ratings[id]
                    // The shared seed factory does not require metadata to decide if a signal
                    // is usable. Actual semantics must be acquired later in an authorized scope.
                    val placeholder = MusicSemanticEvidence(id, emptyMap(),
                        MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
                    if (musicTasteSeedsForRecording(cutoff, placeholder, history, rating).isEmpty()) continue
                    if (output.size >= seedLimit) return@withTransaction result(MusicTasteSeedPlanStatus.SEED_LIMIT)
                    output[id] = MusicTasteSeedInput(history, rating)
                }
            }
            result(MusicTasteSeedPlanStatus.COMPLETE, output.toMap(), allRatings.toMap())
        }
    }
}
