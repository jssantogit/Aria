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

/** A repeated native route with conflicting identity is not a useful
 * candidate. Preserve the source's rank and reject contradictions before
 * removing duplicate recordings. */
internal fun uniqueGenreDiscoveryCards(candidates: List<GenreDiscoveryCard>): List<GenreDiscoveryCard> =
    candidates.filter { !it.card.browseId.isNullOrBlank() }
        .groupBy { it.card.browseId }.values.mapNotNull { it.distinct().singleOrNull() }
        .distinctBy { it.recordingMbid }

/** Prefer different displayed credits in a first pass. Credit text is used
 * ONLY for presentation diversity, never to assert artist identity.
 * A sparse genre can still fill its quota from the remaining ranked songs. */
internal fun diverseGenreDiscoveryCards(
    ranked: List<GenreDiscoveryCard>,
    limit: Int,
): List<GenreDiscoveryCard> {
    require(limit in 1..12)
    val seen = mutableSetOf<String>()
    val varied = ranked.filter {
        val credit = java.text.Normalizer.normalize(it.card.subtitle.trim(),
            java.text.Normalizer.Form.NFKC).replace(Regex("\\s+"), " ")
            .lowercase(java.util.Locale.ROOT)
        credit.isNotBlank() && seen.add(credit)
    }.take(limit)
    val selected = varied.toSet()
    return varied + ranked.filterNot { it in selected }.take(limit - varied.size)
}

/** Popularity wins exact recording duplicates; already displayed native
 * style cards are not repeated. Filter before applying the visible cap,
 * otherwise a novel lower-ranked candidate could be lost behind duplicates. */
internal fun genreCommunityShelf(
    candidates: List<GenreDiscoveryCard>,
    existing: List<HomeShelf>,
    popularRecordingMbids: Set<String>,
    fromAlbumMembership: Boolean = false,
): HomeShelf? {
    val existingRoutes = existing.filter {
        it.catalogRole == CatalogShelfRole.GENRE_POPULAR_SONGS ||
            it.catalogRole == CatalogShelfRole.GENRE_STYLE_SONGS
    }.flatMap { it.items }.mapNotNull { it.browseId }.toSet()
    val eligible = uniqueGenreDiscoveryCards(candidates).filter {
        it.recordingMbid !in popularRecordingMbids && it.card.browseId !in existingRoutes
    }
    val cards = diverseGenreDiscoveryCards(eligible, 12).map { it.card }
    if (cards.isEmpty()) return null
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
    val eligible = uniqueGenreDiscoveryCards(candidates).filter { candidate ->
        val card = candidate.card
        card.browseId !in popularRoutes &&
            style.items.count { it.browseId == card.browseId } == 1 && card in style.items
    }
    val admitted = diverseGenreDiscoveryCards(eligible, 4).map { it.card }
    if (admitted.size < 2) return shelves
    val promoted = admitted.toSet()
    val reordered = admitted + style.items.filterNot { it in promoted }
    if (reordered == style.items) return shelves
    return shelves.map { if (it === style) it.copy(items = reordered) else it }
}
