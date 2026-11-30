package com.music.aria.ui

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem

/** Internal presentation route, NOT a Discogs track ID or playback asset.
 * Multiple tracks on the same album retain distinct UI keys. */
internal const val DISCOGS_GENRE_RECORDING_ROUTE_PREFIX = "discogs:genre-recording:"

internal fun discogsGenreRecordingCard(proof: DiscogsGenreRecordingProof): ShelfItem? {
    if (proof.releaseId !in 1..999_999_999_999L ||
        proof.position.toIntOrNull() !in 1..24 ||
        proof.position.toIntOrNull()?.toString() != proof.position ||
        proof.title.isBlank() || proof.artist.isBlank()) return null
    return ShelfItem(
        title = proof.title, subtitle = proof.artist, thumbnailUrl = null, videoId = null,
        browseId = "$DISCOGS_GENRE_RECORDING_ROUTE_PREFIX${proof.releaseId}:${proof.position}",
    )
}

internal fun discogsGenrePopularityShelf(ranked: List<DiscogsRankedRecording>): HomeShelf? =
    ranked.mapNotNull { discogsGenreRecordingCard(it.proof) }.distinctBy { it.browseId }
        .takeIf { it.isNotEmpty() }?.let {
            // Discogs attests the album's genre, not every individual track's.
            HomeShelf("Músicas populares dos álbuns", it, catalogRole = CatalogShelfRole.GENRE_POPULAR_SONGS)
        }

internal fun discogsGenreRecordingSelection(
    item: ShelfItem, ranked: List<DiscogsRankedRecording>,
): DiscogsGenreRecordingProof? =
    ranked.map { it.proof }.filter { discogsGenreRecordingCard(it) == item }.singleOrNull()
