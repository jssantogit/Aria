package com.music.aria.ui

import com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialCandidate
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.discogsArtistDisplayName

/** Keep original shelves intact and admit each exact source-owned browse ID once. */
internal fun catalogContinuationCards(
    original: List<HomeShelf>,
    candidates: Sequence<ShelfItem>,
): List<ShelfItem> {
    val visible = original.asSequence().flatMap { it.items.asSequence() }
        .mapNotNull { it.browseId }.toMutableSet()
    return candidates.filter { it.browseId?.let(visible::add) == true }.toList()
}

internal fun canonicalContinuationCard(row: CanonicalCatalogSearchRow): ShelfItem = ShelfItem(
    title = row.title,
    subtitle = row.subtitle.orEmpty(),
    thumbnailUrl = row.artworkUri,
    videoId = null,
    browseId = canonicalNativeBrowseId(row),
)

internal fun discogsContinuationCard(row: DiscogsEditorialCandidate): ShelfItem = ShelfItem(
    title = row.title,
    subtitle = listOfNotNull(discogsArtistDisplayName(row.artist), row.year?.toString())
        .joinToString(" · "),
    thumbnailUrl = null,
    videoId = null,
    browseId = row.browseId,
)
