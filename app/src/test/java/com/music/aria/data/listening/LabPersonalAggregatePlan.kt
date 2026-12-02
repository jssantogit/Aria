package com.music.aria.data.listening

import androidx.room.withTransaction
import java.util.PriorityQueue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs

internal data class LabPersonalAggregatePlan(
    val cutoff: Long,
    val candidateCount: Int,
    val complete: Boolean,
    val older: List<LabPersonalEvidenceSeed>,
    val recent: List<LabPersonalEvidenceSeed>,
    val directRatings: Map<String, MusicTasteDirectRating>,
    val olderAvailable: Int,
    val recentAvailable: Int,
) {
    init {
        require(candidateCount >= 0 && cutoff >= 7 * 86_400_000L)
        require(older.size <= 128 && recent.size <= 128)
        require(olderAvailable in older.size..candidateCount && recentAvailable in recent.size..candidateCount)
        require(directRatings.size <= candidateCount)
        require(complete || (older.isEmpty() && recent.isEmpty() && directRatings.isEmpty()))
    }
}

/**
 * Query-local bounded selection. No user count, raw event retention, or model
 * persistence. At the cap this deliberately prioritizes explicit stars, then
 * stronger evidence, then canonical identity, rather than raw-event recency.
 */
internal class LabPersonalSeedSelector(private val capacity: Int = 128) {
    init { require(capacity in 1..128) }
    private val bestFirst = compareByDescending<LabPersonalEvidenceSeed> { it.explicit }
        .thenByDescending { abs(it.target) * it.weight }.thenBy { it.recordingId }
    private val queue = PriorityQueue(bestFirst.reversed())
    var available: Int = 0
        private set
    // Reader calls once per canonical recording per window.
    fun add(seed: LabPersonalEvidenceSeed) {
        available++
        if (queue.size < capacity) queue.add(seed)
        else if (bestFirst.compare(seed, queue.element()) < 0) {
            queue.remove()
            queue.add(seed)
        }
    }
    fun selected(): List<LabPersonalEvidenceSeed> = queue.sortedWith(bestFirst)
}

/**
 * One native Listening read transaction, two indexed aggregate queries per
 * chunk. All prior terminal history in older window, last 7 days in recent.
 * No new DAO, schema, event replay, or cross-database atomicity assumption.
 */
internal class LabPersonalAggregateReader(
    private val listening: ListeningEventDatabase,
    private val scanLimit: Int = 50_000,
    private val chunkSize: Int = 500,
) {
    init { require(scanLimit in 1..100_000 && chunkSize in 1..500) }

    suspend fun read(recordingIds: List<String>, cutoff: Long): LabPersonalAggregatePlan {
        require(cutoff >= 7 * 86_400_000L && recordingIds.none { it.isBlank() })
        val ids = recordingIds.distinct().sorted()
        if (ids.size > scanLimit) return LabPersonalAggregatePlan(cutoff, ids.size, false,
            emptyList(), emptyList(), emptyMap(), 0, 0)
        val older = LabPersonalSeedSelector()
        val recent = LabPersonalSeedSelector()
        val direct = linkedMapOf<String, MusicTasteDirectRating>()
        val boundary = cutoff - 7 * 86_400_000L
        val zero = TasteWindowEvidence(0, 0, 0)
        return listening.withTransaction {
            for (chunk in ids.chunked(chunkSize)) {
                currentCoroutineContext().ensureActive()
                val changes = listening.recordingRatingDao().latestChangesBeforeForIds(chunk, cutoff)
                val rows = listening.listeningEventDao().temporalTasteEvidence(chunk, 0, boundary, cutoff)
                val ratings = changes.associate { it.recordingId to it.toTasteDirectRating(cutoff) }
                val byId = rows.associateBy { it.recordingId }
                require(changes.size == ratings.size && rows.size == byId.size)
                require(ratings.keys.all { it in chunk } && byId.keys.all { it in chunk })
                direct.putAll(ratings)
                for (id in (ratings.keys + byId.keys).sorted()) {
                    val row = byId[id]
                    val a = if (row == null) zero else TasteWindowEvidence(row.olderCompletions,
                        row.olderEarlySkips, row.olderLateSkips)
                    val b = if (row == null) zero else TasteWindowEvidence(row.recentCompletions,
                        row.recentEarlySkips, row.recentLateSkips)
                    labPersonalWindowSeed(id, cutoff, false, a, ratings[id])?.let(older::add)
                    labPersonalWindowSeed(id, cutoff, true, b, ratings[id])?.let(recent::add)
                }
            }
            LabPersonalAggregatePlan(cutoff, ids.size, true, older.selected(), recent.selected(),
                direct.toMap(), older.available, recent.available)
        }
    }
}
