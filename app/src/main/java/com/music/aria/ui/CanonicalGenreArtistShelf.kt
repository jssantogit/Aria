package com.music.aria.ui

import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind

/**
 * A tag search is valid membership evidence, but contains no public ranking.
 * Do not relabel this shelf as 'Artistas em alta'.
 */
internal data class CanonicalGenreArtistSnapshot(
    val tag: String,
    val rows: List<CanonicalCatalogSearchRow>,
)

/** MusicBrainz pseudo-artists identify aggregate credits, not a musical act. */
internal fun canonicalGenreArtistIsDisplayable(row: CanonicalCatalogSearchRow): Boolean {
    val name = row.title.trim().lowercase(java.util.Locale.ROOT)
    return row.kind == CanonicalSearchKind.ARTIST && name.isNotBlank() &&
        name !in setOf("[unknown]", "various artists", "[no artist]", "unknown artist")
}

internal fun canonicalGenreArtistsShelf(
    snapshot: CanonicalGenreArtistSnapshot,
): HomeShelf? {
    val trace = CatalogDecisionTrace.begin(com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ,
        CatalogEditorialSurface.GENRE, "genre_artist_supplement", snapshot.tag)
    val eligible = snapshot.rows.filter(::canonicalGenreArtistIsDisplayable)
    val distinct = eligible.distinctBy { it.musicBrainzId }
    val cards = distinct.asSequence().take(18)
        .map { row ->
            ShelfItem(
                title = row.title,
                subtitle = "Artista",
                thumbnailUrl = row.artworkUri,
                videoId = null,
                browseId = canonicalNativeBrowseId(row),
            )
        }.toList()
    trace?.event("supplement", "artist_cards", snapshot.rows.size, cards.size,
        counts = mapOf("count_eligible" to eligible.size, "count_distinct" to distinct.size))
    return cards.takeIf { it.isNotEmpty() }?.let {
        HomeShelf("Artistas do gênero", it, catalogRole = CatalogShelfRole.GENRE_MEMBER_ARTISTS)
    }
}
