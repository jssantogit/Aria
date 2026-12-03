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
 * persistence. Unsaturated windows preserve all seeds. At saturation the global
 * set keeps at most two recordings per canonical artist and polarity, ordered
 * by explicit stars, evidence strength and canonical recording ID. This retains
 * mixed feedback from one artist without letting its catalog dominate. Optional
 * polarity reserves are selected from distinct artists per sign.
 */
internal class LabPersonalSeedSelector(
    private val capacity: Int = 128,
    // Experimental opt-in. Two independent artists per sign, not a fitted ratio.
    private val reservePerPolarity: Int = 0,
) {
    init {
        require(capacity in 1..128)
        require(reservePerPolarity in 0..2 && reservePerPolarity * 2 <= capacity)
    }
    private val bestFirst = compareByDescending<LabPersonalEvidenceSeed> { it.explicit }
        .thenByDescending { abs(it.target) * it.weight }.thenBy { it.recordingId }

    /** Bounded top-K with a per-artist cap; all state is O(capacity). */
    private class ArtistBoundedTopK(
        private val limit: Int,
        private val perArtist: Int,
        private val order: Comparator<LabPersonalEvidenceSeed>,
    ) {
        private val queue = PriorityQueue(order.reversed())
        private val byArtistPolarity = linkedMapOf<Pair<String, Int>, MutableList<LabPersonalEvidenceSeed>>()
        private val artistPolarityByRecording = hashMapOf<String, Pair<String, Int>>()

        private fun insert(seed: LabPersonalEvidenceSeed, key: Pair<String, Int>) {
            queue.add(seed)
            byArtistPolarity.getOrPut(key) { mutableListOf() }.add(seed)
            artistPolarityByRecording[seed.recordingId] = key
        }

        private fun remove(seed: LabPersonalEvidenceSeed) {
            queue.remove(seed)
            val key = artistPolarityByRecording.remove(seed.recordingId) ?: return
            val rows = byArtistPolarity.getValue(key)
            rows.remove(seed)
            if (rows.isEmpty()) byArtistPolarity.remove(key)
        }

        fun add(seed: LabPersonalEvidenceSeed, artistId: String, polarity: Int = 0) {
            if (limit == 0) return
            val key = artistId to polarity
            val artistRows = byArtistPolarity[key].orEmpty()
            if (artistRows.size < perArtist) {
                if (queue.size < limit) {
                    insert(seed, key)
                } else {
                    val worst = queue.element()
                    if (order.compare(seed, worst) < 0) {
                        remove(worst)
                        insert(seed, key)
                    }
                }
                return
            }
            val worstForArtist = artistRows.maxWithOrNull(order) ?: return
            if (order.compare(seed, worstForArtist) < 0) {
                remove(worstForArtist)
                insert(seed, key)
            }
        }

        fun selected(): List<LabPersonalEvidenceSeed> = queue.toList().sortedWith(order)
    }

    private val unsaturated = mutableListOf<LabPersonalEvidenceSeed>()
    private val global = ArtistBoundedTopK(capacity, perArtist = 2, order = bestFirst)
    private val positive = ArtistBoundedTopK(reservePerPolarity, perArtist = 1, order = bestFirst)
    private val negative = ArtistBoundedTopK(reservePerPolarity, perArtist = 1, order = bestFirst)
    var available: Int = 0
        private set

    /** Missing canonical artist identity is counted but never treated as a new artist. */
    fun add(seed: LabPersonalEvidenceSeed, artistId: String? = seed.recordingId) {
        available++
        if (available > capacity) unsaturated.clear()
        else if (!artistId.isNullOrBlank()) unsaturated.add(seed)
        if (artistId.isNullOrBlank()) return
        global.add(seed, artistId, if (seed.target > 0.0) 1 else -1)
        if (reservePerPolarity > 0) {
            (if (seed.target > 0.0) positive else negative).add(seed, artistId)
        }
    }

    fun selected(): List<LabPersonalEvidenceSeed> {
        // Preserve exact raw evidence when the recording-level window is not saturated.
        if (available <= capacity) return unsaturated.sortedWith(bestFirst)
        val reference = global.selected()
        if (reservePerPolarity == 0) return reference
        val reserved = (positive.selected() + negative.selected())
            .distinctBy { it.recordingId }.sortedWith(bestFirst)
        val ids = reserved.mapTo(hashSetOf()) { it.recordingId }
        val result = reserved + reference.filterNot { it.recordingId in ids }
            .take((capacity - reserved.size).coerceAtLeast(0))
        check(result.size <= capacity && result.map { it.recordingId }.distinct().size == result.size)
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
    private val artistIds: (() -> Map<String, String>)? = null,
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
        val suppliedArtistIds = artistIds?.invoke()
        fun artistFor(id: String): String? =
            if (suppliedArtistIds == null) id else suppliedArtistIds[id]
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
                    labPersonalWindowSeed(id, cutoff, false, a, ratings[id])?.let { older.add(it, artistFor(id)) }
                    labPersonalWindowSeed(id, cutoff, true, b, ratings[id])?.let { recent.add(it, artistFor(id)) }
                }
            }
            LabPersonalAggregatePlan(cutoff, ids.size, true, older.selected(), recent.selected(),
                direct.toMap(), older.available, recent.available)
        }
    }
}
