package com.music.aria.ui.screens

import com.music.aria.data.listening.PreparedCatalogRating
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.playback.AmsPreviewRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

internal object PreparedAmsRatingProjection {
    private fun CatalogLibraryTrackReference.preparedKey(): String? =
        if (providerKey == "apple_music_web" && AmsPreviewRoute.fromScopedId(externalId) != null)
            SymfoniumCatalogRatingEvidence.matchKey(title, artist, albumTitle)
        else null

    fun observe(
        references: List<CatalogLibraryTrackReference>,
        query: (List<String>) -> Flow<List<PreparedCatalogRating>>,
    ): Flow<List<PreparedCatalogRating>> {
        val chunks = references.mapNotNull { it.preparedKey() }.distinct().chunked(400)
        if (chunks.isEmpty()) return flowOf(emptyList())
        if (chunks.size == 1) return query(chunks.single())
        return combine(chunks.map(query)) { batches -> batches.flatMap { it } }
    }

    internal enum class Outcome(val metric: String) {
        ELIGIBLE("preparedMatched"),
        CONFLICTING_REFERENCE("conflictingReference"),
        NON_AMS_REFERENCE("nonAmsReference"),
        MISSING_ARTIST("missingArtist"),
        MISSING_ALBUM("missingAlbum"),
        INVALID_METADATA("invalidMetadata"),
        NO_PREPARED_TRIPLET("noPreparedTriplet"),
        TRACK_POSITION_CONFLICT("trackPositionConflict"),
        DISC_POSITION_CONFLICT("discPositionConflict"),
        AMBIGUOUS_SOURCE_PATHS("ambiguousSourcePaths"),
        AMBIGUOUS_CATALOG_ROWS("ambiguousCatalogRows"),
        IDENTITY_UNAVAILABLE("identityUnavailable"),
        IDENTITY_CONFLICT("identityConflict"),
        EXPLICIT_RATING_OR_CLEAR("explicitRatingOrClear"),
    }

    internal data class Projection(
        val ratings: Map<String, Double>,
        val outcomes: Map<Outcome, Int>,
        val evidence: Map<String, PreparedCatalogRating> = emptyMap(),
    ) {
        val ambiguous: Int get() =
            (outcomes[Outcome.AMBIGUOUS_SOURCE_PATHS] ?: 0) + (outcomes[Outcome.AMBIGUOUS_CATALOG_ROWS] ?: 0)

        /** Fixed metric names and counts only; never return keys, hashes or scores. */
        fun diagnosticCounts(): Map<String, String> = Outcome.entries.associate {
            it.metric to (outcomes[it] ?: 0).toString()
        }
    }

    fun project(
        references: List<CatalogLibraryTrackReference>,
        identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>,
        pending: List<PreparedCatalogRating>,
        explicitOrCleared: Set<String>,
    ): Projection {
        val byKey = pending.groupBy { it.matchKey }
        val outcomes = mutableMapOf<Outcome, Int>()
        fun count(outcome: Outcome) {
            outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
        }
        val candidates = references.groupBy { it.externalId }.mapNotNull { (id, group) ->
            val reference = group.distinct().singleOrNull()
            fun reject(outcome: Outcome): Nothing? { count(outcome); return null }
            if (reference == null) return@mapNotNull reject(Outcome.CONFLICTING_REFERENCE)
            if (reference.providerKey != "apple_music_web" || AmsPreviewRoute.fromScopedId(id) == null)
                return@mapNotNull reject(Outcome.NON_AMS_REFERENCE)
            if (reference.artist.isBlank()) return@mapNotNull reject(Outcome.MISSING_ARTIST)
            if (reference.albumTitle.isNullOrBlank()) return@mapNotNull reject(Outcome.MISSING_ALBUM)
            val key = reference.preparedKey() ?: return@mapNotNull reject(Outcome.INVALID_METADATA)
            val matches = byKey[key].orEmpty()
            if (matches.isEmpty()) return@mapNotNull reject(Outcome.NO_PREPARED_TRIPLET)
            val byTrack = matches.filter { reference.trackNumber == null || reference.trackNumber == it.trackNumber }
            if (byTrack.isEmpty()) return@mapNotNull reject(Outcome.TRACK_POSITION_CONFLICT)
            val byDisc = byTrack.filter {
                reference.discNumber == null || it.discNumber == null || reference.discNumber == it.discNumber
            }
            if (byDisc.isEmpty()) return@mapNotNull reject(Outcome.DISC_POSITION_CONFLICT)
            id to byDisc
        }
        // No catalog identity is written; ambiguous matches are rejected across the whole batch.
        val usedBy = candidates.flatMap { (id, rows) -> rows.map { it to id } }
            .groupBy({ it.first }, { it.second })
        val evidence = candidates.mapNotNull { (id, rows) ->
            val row = rows.singleOrNull()
            val identity = identities[id]
            val outcome = when {
                row == null -> Outcome.AMBIGUOUS_SOURCE_PATHS
                usedBy[row].orEmpty().distinct().size != 1 -> Outcome.AMBIGUOUS_CATALOG_ROWS
                identity == null -> Outcome.IDENTITY_UNAVAILABLE
                identity.blocksPreparedRating -> Outcome.IDENTITY_CONFLICT
                id in explicitOrCleared || identity.recordingId?.let(explicitOrCleared::contains) == true ->
                    Outcome.EXPLICIT_RATING_OR_CLEAR
                else -> Outcome.ELIGIBLE
            }
            count(outcome)
            row?.takeIf { outcome == Outcome.ELIGIBLE }?.let { id to it }
        }.toMap()
        return Projection(evidence.mapValues { it.value.ratingValue }, outcomes, evidence)
    }
}
