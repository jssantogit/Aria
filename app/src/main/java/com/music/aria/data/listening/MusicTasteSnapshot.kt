package com.music.aria.data.listening

import androidx.room.withTransaction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A direct historical rating is separate from any inferred preference. */
internal data class MusicTasteDirectRating(
    val recordingId: String,
    val stars: Double?,
    val changedAtEpochMs: Long,
)

/** Ephemeral evidence with a single causal cutoff. Metadata is current, not historical. */
internal data class MusicTasteSnapshot(
    val cutoff: Long,
    val directRatings: Map<String, MusicTasteDirectRating>,
    val profiles: MusicTasteProfileBuildResult,
    val semanticEvidence: Map<String, MusicSemanticEvidence>,
)

internal class MusicTasteEvidenceAssembler(
    private val builder: MusicTasteProfileBuilder = MusicTasteProfileBuilder(),
) {
    fun assemble(
        cutoff: Long,
        semantics: Map<String, MusicSemanticEvidence>,
        temporal: Map<String, TemporalTasteEvidence>,
        ratings: Map<String, MusicTasteDirectRating>,
    ): MusicTasteSnapshot {
        val day = 86_400_000L
        require(cutoff >= 28 * day)
        require(semantics.all { (id, row) -> id.isNotBlank() && id == row.recordingId })
        require(temporal.keys == semantics.keys &&
            temporal.all { (id, row) -> id == row.recordingId })
        require(ratings.all { (id, row) ->
            id in semantics && id == row.recordingId && row.changedAtEpochMs in 0 until cutoff &&
                (row.stars == null || row.stars.isFinite())
        })
        val seeds = mutableListOf<MusicTasteSeed>()
        for ((id, evidence) in semantics.toSortedMap()) {
            val rating = ratings[id]
            val history = temporal.getValue(id)
            val ratingHorizon = rating?.let {
                if (it.changedAtEpochMs >= cutoff - 7 * day) MusicTasteHorizon.RECENT
                else MusicTasteHorizon.LONG_TERM
            }
            // Latest CLEAR is represented explicitly, but never reintroduces an old rating.
            val explicit = ratingHorizon?.let {
                MusicTasteSeedFactory.explicitRating(evidence, rating?.stars, horizon = it)
            }
            explicit?.let(seeds::add)
            // Non-neutral explicit feedback takes precedence in its own horizon.
            // Other horizons retain independent observed behavior, not a fabricated rating.
            if (explicit?.horizon != MusicTasteHorizon.LONG_TERM) {
                MusicTasteSeedFactory.listeningBehavior(evidence, history.older,
                    MusicTasteHorizon.LONG_TERM)?.let(seeds::add)
            }
            if (explicit?.horizon != MusicTasteHorizon.RECENT) {
                MusicTasteSeedFactory.listeningBehavior(evidence, history.recent,
                    MusicTasteHorizon.RECENT)?.let(seeds::add)
            }
        }
        return MusicTasteSnapshot(cutoff, ratings.toMap(), builder.build(seeds), semantics.toMap())
    }
}

/**
 * Experimental read-only adapter. The caller supplies independently eligible canonical IDs.
 * Listening history is read in one bounded transaction; catalog metadata is current and
 * source scoped, not an as-of snapshot. No cross-database atomicity is claimed.
 */
internal class RoomMusicTasteSnapshotReader(
    private val listening: ListeningEventDatabase,
    private val semanticReader: MusicSemanticEvidenceReader,
    private val assembler: MusicTasteEvidenceAssembler = MusicTasteEvidenceAssembler(),
    private val maxCandidates: Int = 2_000,
) {
    init { require(maxCandidates in 1..2_000) }

    suspend fun read(recordingIds: List<String>, cutoff: Long): MusicTasteSnapshot {
        require(recordingIds.none { it.isBlank() })
        require(cutoff >= 28 * 86_400_000L)
        val ids = recordingIds.distinct()
        require(ids.size <= maxCandidates) { "Taste snapshot exceeds bounded read scope" }
        // Do not hold the Listening database transaction while accessing Catalog.
        val semantics = semanticReader.read(ids)
        require(semantics.keys == ids.toSet())
        val (temporal, ratings) = listening.withTransaction {
            val temporal = RoomTemporalTasteEvidenceReader(listening).read(ids, cutoff)
            val ratings = linkedMapOf<String, MusicTasteDirectRating>()
            for (chunk in ids.chunked(500)) {
                currentCoroutineContext().ensureActive()
                val changes = listening.recordingRatingDao().latestChangesBeforeForIds(chunk, cutoff)
                require(changes.map { it.recordingId }.distinct().size == changes.size)
                for (change in changes) {
                    require(change.recordingId in chunk && change.changedAtEpochMs in 0 until cutoff)
                    val stars = when (change.operation) {
                        RecordingRatingDao.OPERATION_SET -> requireNotNull(change.newRatingValue)
                        RecordingRatingDao.OPERATION_CLEAR -> {
                            require(change.newRatingValue == null)
                            null
                        }
                        else -> error("Unknown rating operation")
                    }
                    ratings[change.recordingId] = MusicTasteDirectRating(
                        change.recordingId, stars, change.changedAtEpochMs,
                    )
                }
            }
            temporal to ratings
        }
        currentCoroutineContext().ensureActive()
        return assembler.assemble(cutoff, semantics, temporal, ratings)
    }
}
