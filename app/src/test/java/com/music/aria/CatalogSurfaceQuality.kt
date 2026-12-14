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
    /** A linked edition is a candidate for CAA resolution, not a loaded image. */
    val recordingEditionArtworkRoutes: Int,
) {
    val meetsStyleTarget: Boolean get() =
        songs >= 12 && albums >= 12 && artists >= 8 && releases >= 4 && sections >= 5

    fun summary(): String =
        "songs=$songs|albums=$albums|artists=$artists|releases=$releases|playlists=$playlists" +
            "|sections=$sections|distinctRoutes=$distinctRoutes|repeatedPlacements=$repeatedPlacements" +
            "|unidentifiedPlacements=$unidentifiedPlacements|songCredits=$distinctSongCredits" +
            "|maxSongsPerDisplayCredit=$maxSongsPerDisplayCredit|artwork=$artworkRoutes" +
            "|recordingEditionArtwork=$recordingEditionArtworkRoutes"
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
        byRoute.values.count { observations -> observations.first().second == CatalogQualityKind.SONG &&
            observations.any { it.third.recordingArtworkReleaseMbid?.matches(
                Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) == true } },
    )
}

/** A provider-owned product route is not interchangeable with a recording
 * or another source's route. ALBUM denotes the native release container,
 * which may be an EP or Single; this is not a musical-format assertion. */
internal fun catalogProviderQualityKind(
    provider: com.music.aria.data.providers.ProviderKey,
    card: ShelfItem,
): CatalogQualityKind? {
    val id = card.browseId ?: return null
    return when (provider) {
        com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ -> {
            val match = Regex("^catalog:(RECORDING|RELEASE_GROUP|RELEASE|ARTIST):[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
                .matchEntire(id) ?: return null
            when (match.groupValues[1]) {
                "RECORDING" -> CatalogQualityKind.SONG
                "ARTIST" -> CatalogQualityKind.ARTIST
                else -> CatalogQualityKind.ALBUM
            }
        }
        com.music.aria.data.providers.BuiltInProviderKeys.ITUNES -> {
            val route = com.music.aria.ui.AppleCatalogBrowseRoute.parse(id)
                ?.takeIf { it.storefront == "br" } ?: return null
            when (route.kind) {
                com.music.aria.data.catalog.metadata.ItunesCatalogItemType.ALBUM -> CatalogQualityKind.ALBUM
                com.music.aria.data.catalog.metadata.ItunesCatalogItemType.ARTIST -> CatalogQualityKind.ARTIST
                com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK -> CatalogQualityKind.SONG
                else -> null
            }
        }
        com.music.aria.data.providers.BuiltInProviderKeys.DISCOGS -> when {
            id.matches(Regex("discogs:release:[1-9][0-9]{0,11}")) -> CatalogQualityKind.ALBUM
            id.matches(Regex("discogs:artist:[1-9][0-9]{0,11}")) -> CatalogQualityKind.ARTIST
            // A source-only release observation does not grant recording identity.
            else -> null
        }
        else -> null
    }
}
