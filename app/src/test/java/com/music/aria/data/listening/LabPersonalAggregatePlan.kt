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
internal class LabPersonalSeedSelector(
    private val capacity: Int = 128,
    // Experimental opt-in. Two is the scorer's minimum corroboration count,
    // not a fitted preference ratio. Default zero preserves the reference.
    private val reservePerPolarity: Int = 0,
) {
    init {
        require(capacity in 1..128)
        require(reservePerPolarity in 0..2 && reservePerPolarity * 2 <= capacity)
    }
    private val bestFirst = compareByDescending<LabPersonalEvidenceSeed> { it.explicit }
        .thenByDescending { abs(it.target) * it.weight }.thenBy { it.recordingId }
    private val queue = PriorityQueue(bestFirst.reversed())
    private val positive = PriorityQueue(bestFirst.reversed())
    private val negative = PriorityQueue(bestFirst.reversed())
    var available: Int = 0
        private set

    private fun offer(heap: PriorityQueue<LabPersonalEvidenceSeed>, limit: Int, seed: LabPersonalEvidenceSeed) {
        if (limit == 0) return
        if (heap.size < limit) heap.add(seed)
        else if (bestFirst.compare(seed, heap.element()) < 0) {
            heap.remove()
            heap.add(seed)
        }
    }

    // Reader calls once per canonical recording per window.
    fun add(seed: LabPersonalEvidenceSeed) {
        available++
        offer(queue, capacity, seed)
        if (reservePerPolarity > 0) {
            offer(if (seed.target > 0.0) positive else negative, reservePerPolarity, seed)
        }
    }

    fun selected(): List<LabPersonalEvidenceSeed> {
        val reference = queue.sortedWith(bestFirst)
        if (reservePerPolarity == 0 || available <= capacity) return reference
        // Reserve only observed signed evidence. Fill every remaining slot
        // using the reference order; no synthetic seeds or changed weights.
        val reserved = (positive + negative).sortedWith(bestFirst)
        val ids = reserved.mapTo(hashSetOf()) { it.recordingId }
        val result = reserved + reference.filterNot { it.recordingId in ids }.take(capacity - reserved.size)
        check(result.size == capacity && result.map { it.recordingId }.distinct().size == capacity)
        return result.sortedWith(bestFirst)
    }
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
    private val reservePerPolarity: Int = 0,
) {
    init {
        require(scanLimit in 1..100_000 && chunkSize in 1..500)
        require(reservePerPolarity in 0..2)
    }

    suspend fun read(recordingIds: List<String>, cutoff: Long): LabPersonalAggregatePlan {
        require(cutoff >= 7 * 86_400_000L && recordingIds.none { it.isBlank() })
        val ids = recordingIds.distinct().sorted()
        if (ids.size > scanLimit) return LabPersonalAggregatePlan(cutoff, ids.size, false,
            emptyList(), emptyList(), emptyMap(), 0, 0)
        val older = LabPersonalSeedSelector(reservePerPolarity = reservePerPolarity)
        val recent = LabPersonalSeedSelector(reservePerPolarity = reservePerPolarity)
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
