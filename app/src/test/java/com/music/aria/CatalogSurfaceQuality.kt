package com.music.aria

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem

/** Diagnostic over the rendered landing, not raw HTTP search counts or a
 * ranking/identity rule. Each adapter supplies its verified native classifier.
 * An album appearing in a release module counts once in albums and once in
 * releases; repetition across modules never increases distinct coverage. */
internal enum class CatalogQualityKind { SONG, ALBUM, ARTIST, PLAYLIST }

internal data class CatalogSurfaceQuality(
    val songs: Int,
    val albums: Int,
    val artists: Int,
    val releases: Int,
    val playlists: Int,
    val sections: Int,
    val distinctRoutes: Int,
    val repeatedPlacements: Int,
    val unidentifiedPlacements: Int,
    val distinctSongCredits: Int,
    val maxSongsPerDisplayCredit: Int,
    val artworkRoutes: Int,
) {
    val meetsStyleTarget: Boolean get() =
        songs >= 12 && albums >= 12 && artists >= 8 && releases >= 4 && sections >= 5

    fun summary(): String =
        "songs=$songs|albums=$albums|artists=$artists|releases=$releases|playlists=$playlists" +
            "|sections=$sections|distinctRoutes=$distinctRoutes|repeatedPlacements=$repeatedPlacements" +
            "|unidentifiedPlacements=$unidentifiedPlacements|songCredits=$distinctSongCredits" +
            "|maxSongsPerDisplayCredit=$maxSongsPerDisplayCredit|artwork=$artworkRoutes"
}

private val releaseRoles = setOf(
    CatalogShelfRole.HOME_RELEASES, CatalogShelfRole.HOME_NEW_THIS_WEEK,
    CatalogShelfRole.GENRE_RELEASES, CatalogShelfRole.GENRE_PLAYLIST_RELEASES,
    CatalogShelfRole.GENRE_ARTIST_RELEASES,
)

internal fun measureCatalogSurface(
    shelves: List<HomeShelf>,
    kind: (ShelfItem) -> CatalogQualityKind?,
): CatalogSurfaceQuality {
    val classified = shelves.map { shelf ->
        shelf to shelf.items.mapNotNull { card ->
            val route = card.browseId?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val type = kind(card) ?: return@mapNotNull null
            if (card.title.isBlank() || card.videoId != null) return@mapNotNull null
            Triple(route, type, card)
        }
    }
    val all = classified.flatMap { it.second }
    // A route cannot be two entity kinds. Exclude contradictions rather than
    // counting a single route twice to satisfy the coverage gate.
    val byRoute = all.groupBy { it.first }.filterValues { rows ->
        rows.map { it.second }.distinct().size == 1
    }
    val accepted = all.filter { it.first in byRoute }
    fun count(type: CatalogQualityKind) = byRoute.values.count { it.first().second == type }
    val releases = classified.filter { (shelf, _) -> shelf.catalogRole in releaseRoles }
        .flatMap { it.second }.filter { it.second == CatalogQualityKind.ALBUM && it.first in byRoute }
        .map { it.first }.distinct().size
    val credits = byRoute.values.filter { it.first().second == CatalogQualityKind.SONG }
        .mapNotNull { observations ->
            observations.map { it.third.subtitle.trim().lowercase(java.util.Locale.ROOT)
                .replace(Regex("\\s+"), " ") }.distinct().singleOrNull()?.takeIf(String::isNotBlank)
        }.groupingBy { it }.eachCount()
    // An anonymous navigation/skeleton section is not music coverage.
    // Exact repeated route sets do not inflate the section target.
    val sections = classified.map { (_, cards) ->
        cards.map { it.first }.filter { it in byRoute }.toSet()
    }.filter { it.isNotEmpty() }.distinct().size
    return CatalogSurfaceQuality(
        count(CatalogQualityKind.SONG), count(CatalogQualityKind.ALBUM),
        count(CatalogQualityKind.ARTIST), releases, count(CatalogQualityKind.PLAYLIST),
        sections, byRoute.size, accepted.size - byRoute.size,
        shelves.sumOf { it.items.size } - accepted.size,
        credits.size, credits.values.maxOrNull() ?: 0,
        byRoute.values.count { observations -> observations.any { !it.third.thumbnailUrl.isNullOrBlank() } },
    )
}
