package com.music.aria.data.listening

import androidx.room.withTransaction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Ephemeral, first-party evidence only. No learned preference or persisted score. */
internal data class RecommendationEvidence(
    val rating: ExplicitRecordingRatingSignal,
    val summary: RecordingBehaviorSummary,
    val recentEvents: List<ListeningEvent>,
    val hasFutureEvents: Boolean = false,
)

internal fun interface RecommendationEvidenceReader {
    suspend fun read(recordingIds: List<String>, recentEventLimit: Int): Map<String, RecommendationEvidence>

    /**
     * Readers must enforce the cutoff before applying their per-recording limit. The default
     * fails closed; Room provides the bounded SQL implementation below.
     */
    suspend fun readAtOrBefore(
        recordingIds: List<String>,
        recentEventLimit: Int,
        cutoffEpochMs: Long,
    ): Map<String, RecommendationEvidence> = throw UnsupportedOperationException(
        "Recommendation evidence readers must apply the cutoff before LIMIT",
    )

    /** Optional scope spanning all ranker chunks; default readers retain their existing contract. */
    suspend fun <T> withReadScope(recordingCount: Int, block: suspend () -> T): T = block()
}

internal enum class RecommendationSnapshotConsistency { PER_CHUNK, WHOLE_REQUEST }

/**
 * Experimental reader, not wired to the production pipeline. Each bounded chunk is
 * coherent within one Room transaction. Different chunks may observe different
 * database revisions by default. An explicitly bounded WHOLE_REQUEST transaction
 * can isolate all listening/rating reads in one database; catalog/provider state and
 * historical as-of time are not covered by that transaction.
 *
 * Keep the exact per-recording recent-event query (including tie ordering), avoiding
 * framework SQLite window functions on older supported Android versions. Cold tracks
 * require no event read; populated tracks remain bounded by the requested top K.
 */
internal class RoomRecommendationEvidenceReader(
    private val database: ListeningEventDatabase,
    private val chunkSize: Int = 500,
    private val consistency: RecommendationSnapshotConsistency = RecommendationSnapshotConsistency.PER_CHUNK,
    private val maxConsistentCandidates: Int = 2_000,
) : RecommendationEvidenceReader {
    init {
        require(chunkSize in 1..500)
        require(maxConsistentCandidates in 1..2_000)
    }

    /** Whole-request Room transaction is opt-in and bounded; never silently downgrade. */
    override suspend fun <T> withReadScope(recordingCount: Int, block: suspend () -> T): T {
        require(recordingCount >= 0)
        if (consistency == RecommendationSnapshotConsistency.PER_CHUNK || recordingCount == 0) return block()
        require(recordingCount <= maxConsistentCandidates) { "Consistent recommendation request exceeds bound" }
        return database.withTransaction { block() }
    }

    override suspend fun read(
        recordingIds: List<String>,
        recentEventLimit: Int,
    ): Map<String, RecommendationEvidence> = readInternal(recordingIds, recentEventLimit, null)

    override suspend fun readAtOrBefore(
        recordingIds: List<String>,
        recentEventLimit: Int,
        cutoffEpochMs: Long,
    ): Map<String, RecommendationEvidence> = readInternal(recordingIds, recentEventLimit, cutoffEpochMs)

    private suspend fun readInternal(
        recordingIds: List<String>,
        recentEventLimit: Int,
        cutoffEpochMs: Long?,
    ): Map<String, RecommendationEvidence> {
        require(recordingIds.all { it.isNotBlank() })
        require(recentEventLimit > 0)
        val unique = recordingIds.distinct()
        return withReadScope(unique.size) { readChunks(unique, recentEventLimit, cutoffEpochMs) }
    }

    private suspend fun readChunks(
        unique: List<String>,
        recentEventLimit: Int,
        cutoffEpochMs: Long?,
    ): Map<String, RecommendationEvidence> {
        val result = LinkedHashMap<String, RecommendationEvidence>(unique.size)
        val ratingDao = database.recordingRatingDao()
        val eventDao = database.listeningEventDao()
        val events = RoomListeningEventStore(eventDao)
        for (ids in unique.chunked(chunkSize)) {
            currentCoroutineContext().ensureActive()
            val chunk = database.withTransaction {
                val current = ratingDao.currentRatingsForIds(ids).associateBy { it.recordingId }
                val latest = ratingDao.latestChangesForIds(ids).associateBy { it.recordingId }
                val temporalSummaries = if (cutoffEpochMs == null) {
                    emptyMap()
                } else {
                    eventDao.recommendationSummariesForIdsAtOrBefore(ids, cutoffEpochMs)
                        .associate { row -> row.recordingId to row.toTemporalSummary() }
                }
                val summaries = if (cutoffEpochMs == null) {
                    eventDao.recommendationSummariesForIds(ids).associateBy { it.recordingId }
                } else {
                    temporalSummaries.mapValues { (_, temporal) -> temporal.summary }
                }
                ids.associateWith { id ->
                    val summary = summaries[id] ?: RecordingBehaviorSummary(
                        recordingId = id,
                        starts = 0,
                        completions = 0,
                        earlySkips = 0,
                        lateSkips = 0,
                        interruptions = 0,
                        totalListenedMs = 0,
                        lastEventAtEpochMs = null,
                    )
                    RecommendationEvidence(
                        rating = RecordingRatingSnapshotRows(current[id], latest[id]).toExplicitRatingSignal(id),
                        summary = summary,
                        recentEvents = if (id !in summaries) {
                            emptyList()
                        } else if (cutoffEpochMs == null) {
                            events.recentEventsForRecording(id, recentEventLimit)
                        } else {
                            events.recentEventsForRecordingAtOrBefore(id, cutoffEpochMs, recentEventLimit)
                        },
                        hasFutureEvents = temporalSummaries[id]?.hasFutureEvents ?: false,
                    )
                }
            }
            result.putAll(chunk)
        }
        return result
    }
}
