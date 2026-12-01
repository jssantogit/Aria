package com.music.aria.data.listening

import androidx.room.withTransaction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class TemporalTasteEvidenceRow(
    val recordingId: String,
    val recentCompletions: Long,
    val recentEarlySkips: Long,
    val recentLateSkips: Long,
    val olderCompletions: Long,
    val olderEarlySkips: Long,
    val olderLateSkips: Long,
)

internal data class TasteWindowEvidence(
    val completions: Long,
    val earlySkips: Long,
    val lateSkips: Long,
) {
    init { require(completions >= 0 && earlySkips >= 0 && lateSkips >= 0) }
    val observations: Double get() = completions.toDouble() + earlySkips.toDouble() + lateSkips.toDouble()

    // Experimental signed evidence, shrinkage toward unknown with two pseudo-observations.
    // Not a probability, a star rating, or a claim of the person's actual preference.
    val balance: Double? get() = if (observations == 0.0) null else
        (completions.toDouble() - earlySkips.toDouble() - 0.5 * lateSkips.toDouble()) / (observations + 2.0)
}

internal data class TemporalTasteEvidence(
    val recordingId: String,
    val recent: TasteWindowEvidence,
    val older: TasteWindowEvidence,
) {
    /** No drift inference from an absent history or a single isolated interaction. */
    val change: Double? get() {
        if (recent.observations < 2 || older.observations < 2) return null
        return requireNotNull(recent.balance) - requireNotNull(older.balance)
    }
}

internal class RoomTemporalTasteEvidenceReader(
    private val database: ListeningEventDatabase,
    private val chunkSize: Int = 500,
) {
    init { require(chunkSize in 1..500) }

    /** Half-open windows [cutoff-28d, cutoff-7d) and [cutoff-7d, cutoff). */
    suspend fun read(recordingIds: List<String>, cutoff: Long): Map<String, TemporalTasteEvidence> {
        val day = 86_400_000L
        require(cutoff >= 28 * day)
        require(recordingIds.none { it.isBlank() })
        val output = linkedMapOf<String, TemporalTasteEvidence>()
        val empty = TasteWindowEvidence(0, 0, 0)
        for (chunk in recordingIds.distinct().chunked(chunkSize)) {
            currentCoroutineContext().ensureActive()
            val rows = database.withTransaction {
                database.listeningEventDao().temporalTasteEvidence(chunk, cutoff - 28 * day, cutoff - 7 * day, cutoff)
            }.associateBy { it.recordingId }
            for (id in chunk) {
                val row = rows[id]
                output[id] = if (row == null) TemporalTasteEvidence(id, empty, empty) else
                    TemporalTasteEvidence(
                        id,
                        TasteWindowEvidence(row.recentCompletions, row.recentEarlySkips, row.recentLateSkips),
                        TasteWindowEvidence(row.olderCompletions, row.olderEarlySkips, row.olderLateSkips),
                    )
            }
        }
        return output
    }
}
