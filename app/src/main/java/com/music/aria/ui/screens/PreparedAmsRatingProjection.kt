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

    internal data class Projection(val ratings: Map<String, Double>, val ambiguous: Int)

    fun project(
        references: List<CatalogLibraryTrackReference>,
        identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>,
        pending: List<PreparedCatalogRating>,
        explicitOrCleared: Set<String>,
    ): Projection {
        val byKey = pending.groupBy { it.matchKey }
        val candidates = unambiguousAmsRatingReferences(references).mapNotNull { reference ->
            val key = reference.preparedKey() ?: return@mapNotNull null
            val matches = byKey[key].orEmpty().filter { row ->
                (reference.trackNumber == null || reference.trackNumber == row.trackNumber) &&
                    (reference.discNumber == null || row.discNumber == null || reference.discNumber == row.discNumber)
            }
            reference.externalId to matches
        }
        // No catalogue ID or rating is written. If one prepared observation
        // could be used by multiple versions among these rows, display none.
        val usedBy = candidates.flatMap { (id, rows) -> rows.map { it to id } }
            .groupBy({ it.first }, { it.second })
        var ambiguous = 0
        val ratings = candidates.mapNotNull { (id, rows) ->
            val row = rows.singleOrNull()
            if (rows.size > 1 || (row != null && usedBy[row].orEmpty().distinct().size != 1)) {
                ambiguous++
                return@mapNotNull null
            }
            val identity = identities[id] ?: return@mapNotNull null
            if (identity.blocksPreparedRating || id in explicitOrCleared ||
                identity.recordingId?.let(explicitOrCleared::contains) == true
            ) return@mapNotNull null
            row?.let { id to it.ratingValue }
        }.toMap()
        return Projection(ratings, ambiguous)
    }
}
