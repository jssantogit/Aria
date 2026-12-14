package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.screens.AppleEditorialSearchKind
import com.music.aria.ui.screens.AppleEditorialSearchRow

/** A source-owned release's artist ID is evidence of a credited artist, not
 * popularity, similarity, a MusicBrainz crosswalk or an artist portrait.
 * Only IDs from the admitted landing can seed this module. */
internal fun appleEditorialMemberArtists(
    admittedLanding: List<HomeShelf>,
    verifiedProducts: List<ItunesEditorialRelease>,
    surface: CatalogEditorialSurface,
): HomeShelf? {
    val visible = admittedLanding.flatMap { it.items }.mapNotNull { it.browseId }.toSet()
    val artists = verifiedProducts.groupBy { product ->
        "itunes:${product.storefront}:artist:${product.artistId}"
    }.mapNotNull { (id, products) ->
        val route = AppleCatalogBrowseRoute.parse(id) ?: return@mapNotNull null
        if (route.kind != ItunesCatalogItemType.ARTIST || route.storefront != "br" ||
            products.none { it.appleScopedId in visible }) return@mapNotNull null
        val names = products.map { it.artistName.trim() }.distinct()
        val name = names.singleOrNull()?.takeIf { name ->
            name.isNotBlank() && editorialCreditKey(name) !in setOf(
                "various artists", "vários artistas", "unknown artist", "[unknown]", "[no artist]",
            )
        } ?: return@mapNotNull null
        ShelfItem(name, "Artista", null, null, id)
    }.take(12)
    return artists.takeIf { it.isNotEmpty() }?.let {
        if (surface == CatalogEditorialSurface.HOME)
            HomeShelf("Artistas para descobrir", it, catalogRole = CatalogShelfRole.HOME_MEMBER_ARTISTS)
        else HomeShelf("Artistas do gênero", it, catalogRole = CatalogShelfRole.GENRE_MEMBER_ARTISTS)
    }
}

/** Stale cards and other source routes must never navigate via this adapter. */
internal fun appleEditorialMemberArtistRow(
    item: ShelfItem, admitted: List<HomeShelf>,
): AppleEditorialSearchRow? {
    val route = AppleCatalogBrowseRoute.parse(item.browseId) ?: return null
    if (route.kind != ItunesCatalogItemType.ARTIST || route.storefront != "br" ||
        item.title.isBlank() || item.videoId != null || item.thumbnailUrl != null) return null
    val current = admitted.filter { it.catalogRole in setOf(
        CatalogShelfRole.HOME_MEMBER_ARTISTS, CatalogShelfRole.GENRE_MEMBER_ARTISTS,
    ) }.flatMap { it.items }.filter { it.browseId == item.browseId }.distinct().singleOrNull()
    if (current != item) return null
    return AppleEditorialSearchRow(
        browseId = requireNotNull(item.browseId), title = item.title,
        artistName = item.title, artworkUri = null, releaseDate = null,
        kind = AppleEditorialSearchKind.ARTIST,
    )
}
