package com.music.aria.ui

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.screens.CanonicalCatalogSearchRow

/** Preserve the native route and card. Last.fm is an ordering signal only. */
internal data class GenreDiscoveryCard(val recordingMbid: String, val card: ShelfItem)

internal fun itunesGenreDiscoveryCard(proof: NativeGenreRecordingEvidence): ShelfItem? {
    nativeItunesGenreAlbumRoute(proof) ?: return null
    return ShelfItem(proof.title, proof.artist, null, null, proof.nativeTrackId)
}

internal fun amsGenreDiscoveryCards(
    shelves: List<HomeShelf>,
    proofs: List<NativeGenreRecordingEvidence>,
): List<GenreDiscoveryCard> {
    val cards = shelves.filter { it.catalogRole == CatalogShelfRole.GENRE_STYLE_SONGS }
        .flatMap { it.items }.groupBy { it.browseId }
    return proofs.filter { it.provider == BuiltInProviderKeys.APPLE_MUSIC_WEB }.mapNotNull { proof ->
        val card = cards[proof.nativeTrackId]?.distinct()?.singleOrNull()
            ?.takeIf { it.title == proof.title && it.subtitle == proof.artist } ?: return@mapNotNull null
        GenreDiscoveryCard(proof.recordingMbid, card)
    }
}

internal fun musicBrainzGenreDiscoveryCard(row: CanonicalCatalogSearchRow): ShelfItem? {
    if (admittedMusicBrainzGenreDiscoveryProofs(listOf(row)).isEmpty()) return null
    return ShelfItem(row.title, row.subtitle.orEmpty(), row.artworkUri, null,
        "catalog:RECORDING:${row.musicBrainzId}")
}

/** Popularity wins exact recording duplicates; unrelated editions must not
 * be merged based on title or artist. Preserve rank among remaining candidates.
 * Do not repeat an identical native style rail. */
internal fun genreCommunityShelf(
    candidates: List<GenreDiscoveryCard>,
    existing: List<HomeShelf>,
    popularRecordingMbids: Set<String>,
    fromAlbumMembership: Boolean = false,
): HomeShelf? {
    val popularRoutes = existing.filter { it.catalogRole == CatalogShelfRole.GENRE_POPULAR_SONGS }
        .flatMap { it.items }.mapNotNull { it.browseId }.toSet()
    val cards = candidates.filter {
        it.recordingMbid !in popularRecordingMbids &&
            !it.card.browseId.isNullOrBlank() && it.card.browseId !in popularRoutes
    }.distinctBy { it.recordingMbid }.distinctBy { it.card.browseId }
        .take(12).map { it.card }
    if (cards.isEmpty()) return null
    val discoveryRoutes = cards.mapNotNull { it.browseId }.toSet()
    if (existing.any {
        it.catalogRole == CatalogShelfRole.GENRE_STYLE_SONGS &&
            it.items.mapNotNull { card -> card.browseId }.toSet().containsAll(discoveryRoutes)
    }) return null
    return HomeShelf(
        if (fromAlbumMembership) GENRE_ALBUM_DISCOVERY_HEADING else GENRE_COMMUNITY_DISCOVERY_HEADING,
        cards, catalogRole = CatalogShelfRole.GENRE_COMMUNITY_SONGS,
    )
}

/** Exact click match against a newly selected proof batch; never match title
 * alone or treat the community rank as a playback/album grant. */
internal fun itunesGenreDiscoverySelection(
    item: ShelfItem, proofs: List<NativeGenreRecordingEvidence>,
): NativeGenreRecordingEvidence? = proofs.filter { itunesGenreDiscoveryCard(it) == item }.singleOrNull()

internal fun discogsGenreDiscoverySelection(
    item: ShelfItem, proofs: List<DiscogsGenreRecordingProof>,
): DiscogsGenreRecordingProof? = proofs.filter { discogsGenreRecordingCard(it) == item }.singleOrNull()

internal fun musicBrainzGenreDiscoverySelection(
    item: ShelfItem, rows: List<CanonicalCatalogSearchRow>,
): CanonicalCatalogSearchRow? = rows.filter { musicBrainzGenreDiscoveryCard(it) == item }.singleOrNull()

/** Project only from the chosen provider; deduplicate against the recordings
 * actually visible in the popularity rail, not every measured candidate. */
internal fun projectGenreCommunityShelf(
    route: String,
    label: String?,
    provider: com.music.aria.data.providers.ProviderKey?,
    releases: List<HomeShelf>,
    existing: List<HomeShelf>,
    itunes: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>?,
    itunesEvidence: List<NativeGenreRecordingEvidence>,
    ams: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>?,
    amsEvidence: List<NativeGenreRecordingEvidence>,
    discogs: LastFmGenreDiscoverySnapshot<DiscogsGenreRecordingProof>?,
    discogsEvidence: List<DiscogsGenreRecordingProof>,
    mb: List<CanonicalCatalogSearchRow>,
): HomeShelf? {
    val popularIds = existing.filter { it.catalogRole == CatalogShelfRole.GENRE_POPULAR_SONGS }
        .flatMap { it.items }.mapNotNull { it.browseId }.toSet()
    val known = (itunesEvidence + amsEvidence).filter { it.nativeTrackId in popularIds }
        .map { it.recordingMbid } +
        discogsEvidence.filter { discogsGenreRecordingCard(it)?.browseId in popularIds }
            .map { it.recordingMbid } +
        popularIds.filter { it.startsWith("catalog:RECORDING:") }
            .map { it.removePrefix("catalog:RECORDING:") }
    val candidates = when (provider) {
        BuiltInProviderKeys.ITUNES -> selectAppleGenreDiscovery(route, label ?: return null,
            provider, itunes, itunesEvidence, true).mapNotNull { proof ->
            itunesGenreDiscoveryCard(proof)?.let { GenreDiscoveryCard(proof.recordingMbid, it) }
        }
        BuiltInProviderKeys.APPLE_MUSIC_WEB -> amsGenreDiscoveryCards(releases,
            selectAppleGenreDiscovery(route, label ?: return null, provider, ams, amsEvidence, true))
        BuiltInProviderKeys.DISCOGS -> selectDiscogsGenreDiscovery(route, label ?: return null,
            discogs, discogsEvidence, true).mapNotNull { proof ->
            discogsGenreRecordingCard(proof)?.let { GenreDiscoveryCard(proof.recordingMbid, it) }
        }
        BuiltInProviderKeys.MUSICBRAINZ -> admittedMusicBrainzGenreDiscoveryProofs(mb).mapNotNull { row ->
            musicBrainzGenreDiscoveryCard(row)?.let { GenreDiscoveryCard(row.musicBrainzId, it) }
        }
        else -> return null
    }
    return genreCommunityShelf(candidates, existing, known.toSet(),
        provider == BuiltInProviderKeys.ITUNES || provider == BuiltInProviderKeys.DISCOGS)
}

internal const val GENRE_ALBUM_DISCOVERY_HEADING = "Para descobrir"
internal const val GENRE_COMMUNITY_DISCOVERY_HEADING = "Para descobrir"
internal fun isGenreCommunityHeading(heading: String): Boolean =
    heading == GENRE_ALBUM_DISCOVERY_HEADING || heading == GENRE_COMMUNITY_DISCOVERY_HEADING

internal fun isVisibleGenreCommunityCard(shelves: List<HomeShelf>, item: ShelfItem): Boolean =
    shelves.any { it.catalogRole == CatalogShelfRole.GENRE_COMMUNITY_SONGS && item in it.items }


/** When every community candidate is already in the native style rail,
 * enrich its ordering instead of manufacturing a second, redundant section.
 * The bounded boost never adds a card or changes its native playback rights. */
internal fun orderGenreStyleSongsWithCommunity(
    shelves: List<HomeShelf>,
    candidates: List<GenreDiscoveryCard>,
    popularRoutes: Set<String>,
): List<HomeShelf> {
    val style = shelves.filter { it.catalogRole == CatalogShelfRole.GENRE_STYLE_SONGS }
        .singleOrNull() ?: return shelves
    val admitted = candidates.distinctBy { it.recordingMbid }.map { it.card }
        .filter { card -> !card.browseId.isNullOrBlank() && card.browseId !in popularRoutes &&
            style.items.count { it.browseId == card.browseId } == 1 &&
            card in style.items }
        .distinctBy { it.browseId }.take(4)
    if (admitted.size < 2) return shelves
    val promoted = admitted.toSet()
    val reordered = admitted + style.items.filterNot { it in promoted }
    if (reordered == style.items) return shelves
    return shelves.map { if (it === style) it.copy(items = reordered) else it }
}
