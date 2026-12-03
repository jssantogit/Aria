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
private fun normalizedGenreDiscoveryCredit(value: String): String =
    java.text.Normalizer.normalize(value.trim(), java.text.Normalizer.Form.NFKC)
        .replace(Regex("\\s+"), " ").lowercase(java.util.Locale.ROOT)

private fun normalizedGenreDiscoveryIdentity(card: ShelfItem): Pair<String, String> =
    normalizedGenreDiscoveryCredit(card.title) to normalizedGenreDiscoveryCredit(card.subtitle)

internal fun uniqueGenreDiscoveryCards(candidates: List<GenreDiscoveryCard>): List<GenreDiscoveryCard> {
    val routed = candidates.filter { !it.card.browseId.isNullOrBlank() }
    // Inspect the whole batch before dropping ambiguous routes: a conflicting
    // credit on a rejected route must not be hidden by a clean alternate route.
    val conflictingMbids = routed.groupBy { it.recordingMbid }.filterValues { proofs ->
        proofs.map { normalizedGenreDiscoveryIdentity(it.card) }.distinct().size > 1
    }.keys
    val ambiguousRoutes = ambiguousGenreRouteRecordingIds(routed,
        { it.card.browseId }, { it.recordingMbid })
    val uniqueRoutes = routed.groupBy { it.card.browseId }.values
        .mapNotNull { it.distinct().singleOrNull() }
    return uniqueRoutes.filterNot { it.recordingMbid in conflictingMbids || it.recordingMbid in ambiguousRoutes }
        .distinctBy { it.recordingMbid }
}

/** Prefer different displayed credits in a first pass. Credit text is used
 * ONLY for presentation diversity, never to assert artist identity.
 * A sparse genre can still fill its quota from the remaining ranked songs. */
internal fun diverseGenreDiscoveryCards(
    ranked: List<GenreDiscoveryCard>,
    limit: Int,
): List<GenreDiscoveryCard> {
    require(limit in 1..12)
    val leader = ranked.firstOrNull() ?: return emptyList()
    val seen = mutableSetOf<String>()
    fun credit(candidate: GenreDiscoveryCard) = normalizedGenreDiscoveryCredit(candidate.card.subtitle)
    credit(leader).takeIf { it.isNotBlank() }?.let(seen::add)
    val varied = mutableListOf(leader)
    for (candidate in ranked.drop(1)) {
        if (varied.size >= limit) break
        val key = credit(candidate)
        if (key.isNotBlank() && seen.add(key)) varied += candidate
    }
    val selected = varied.toSet()
    return varied + ranked.drop(1).filterNot { it in selected }.take(limit - varied.size)
}

/** Only explicit song modules participate in recording deduplication.
 * Album, artist and playlist containers do not imply track membership. */
private fun genreVisibleSongRole(role: CatalogShelfRole?): Boolean = when (role) {
    CatalogShelfRole.GENRE_POPULAR_SONGS,
    CatalogShelfRole.GENRE_STYLE_SONGS,
    CatalogShelfRole.GENRE_PLAYLIST_SONGS,
    CatalogShelfRole.GENRE_STYLE_ALBUM_SONGS,
    CatalogShelfRole.GENRE_COMMUNITY_SONGS -> true
    else -> false
}

internal fun genreVisibleSongRoutes(shelves: List<HomeShelf>): Set<String> =
    shelves.filter { genreVisibleSongRole(it.catalogRole) }
        .flatMap { it.items }.mapNotNull { it.browseId }.toSet()

/** Already displayed recordings are not repeated in a new community rail.
 * Known recording identity also covers alternate native routes. Filter before applying the visible cap,
 * otherwise a novel lower-ranked candidate could be lost behind duplicates. */
internal fun genreCommunityShelf(
    candidates: List<GenreDiscoveryCard>,
    existing: List<HomeShelf>,
    visibleRecordingMbids: Set<String>,
    fromAlbumMembership: Boolean = false,
): HomeShelf? {
    val existingRoutes = genreVisibleSongRoutes(existing)
    val eligible = uniqueGenreDiscoveryCards(candidates).filter {
        it.recordingMbid !in visibleRecordingMbids && it.card.browseId !in existingRoutes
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

/** Resolve identities only for the song routes actually visible in this feed.
 * Never infer recording identity from title or credit text. */
internal fun visibleGenreRecordingMbids(
    existing: List<HomeShelf>,
    native: List<NativeGenreRecordingEvidence>,
    discogs: List<DiscogsGenreRecordingProof>,
): Set<String> {
    val routes = genreVisibleSongRoutes(existing)
    val nativeIds = native.filter { it.nativeTrackId in routes }.map { it.recordingMbid }
    val discogsIds = discogs.mapNotNull { proof ->
        val route = discogsGenreRecordingCard(proof)?.browseId ?: return@mapNotNull null
        proof.recordingMbid.takeIf { route in routes }
    }
    val canonical = routes.filter { it.startsWith("catalog:RECORDING:") }
        .map { it.removePrefix("catalog:RECORDING:") }
    // A canonical MBID already displayed is a duplicate even if its display
    // credits disagree. Do not let contradictory presentation create a second copy.
    return (nativeIds + discogsIds + canonical).toSet()
}

/** Project only from the chosen provider, using already displayed recording identities. */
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
    val known = visibleGenreRecordingMbids(existing, itunesEvidence + amsEvidence, discogsEvidence)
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
    return genreCommunityShelf(candidates, existing, known,
        provider == BuiltInProviderKeys.ITUNES || provider == BuiltInProviderKeys.DISCOGS)
}

internal const val GENRE_ALBUM_DISCOVERY_HEADING = "Músicas para descobrir"
internal const val GENRE_COMMUNITY_DISCOVERY_HEADING = "Músicas para descobrir"
internal fun isGenreCommunityRole(role: CatalogShelfRole?): Boolean =
    role == CatalogShelfRole.GENRE_COMMUNITY_SONGS

internal fun isVisibleGenreCommunityCard(shelves: List<HomeShelf>, item: ShelfItem): Boolean {
    val route = item.browseId?.takeIf { it.isNotBlank() } ?: return false
    val shelf = shelves.filter { isGenreCommunityRole(it.catalogRole) }.singleOrNull()
        ?: return false
    return shelf.items.filter { it.browseId == route }.singleOrNull() == item
}

/** Visible card text/route alone cannot authorize an action after the
 * recording or native destination has been reconciled to a different proof. */
internal fun communityHeldProofMatches(captured: Any?, live: Any?): Boolean =
    captured != null && live != null && captured == live

/** A card reappearing in a different genre is not the original held target. */
internal fun genreCommunityCardActionAllowed(
    originRoute: String?,
    activeRoute: String?,
    shelves: List<HomeShelf>,
    item: ShelfItem,
): Boolean = !originRoute.isNullOrBlank() && originRoute == activeRoute &&
    isVisibleGenreCommunityCard(shelves, item)


/** When every community candidate is already in the native style rail,
 * enrich its ordering instead of manufacturing a second, redundant section.
 * The bounded boost never adds a card or changes its native playback rights. */
internal fun orderGenreStyleSongsWithCommunity(
    shelves: List<HomeShelf>,
    candidates: List<GenreDiscoveryCard>,
    popularRoutes: Set<String>,
    popularRecordingMbids: Set<String> = emptySet(),
): List<HomeShelf> {
    val style = shelves.filter { it.catalogRole == CatalogShelfRole.GENRE_STYLE_SONGS }
        .singleOrNull() ?: return shelves
    // A promoted card should contribute discovery value, not repeat a song
    // already visible in another explicit song rail. Album/playlist containers
    // still do not establish recording membership.
    val otherSongRoutes = genreVisibleSongRoutes(shelves.filterNot { it === style }) + popularRoutes
    val eligible = uniqueGenreDiscoveryCards(candidates).filter { candidate ->
        val card = candidate.card
        candidate.recordingMbid !in popularRecordingMbids &&
            card.browseId !in otherSongRoutes &&
            style.items.count { it.browseId == card.browseId } == 1 && card in style.items
    }
    val admitted = diverseGenreDiscoveryCards(eligible, 4).map { it.card }
    if (admitted.size < 2) return shelves
    val promoted = admitted.toSet()
    val reordered = admitted + style.items.filterNot { it in promoted }
    if (reordered == style.items) return shelves
    return shelves.map { if (it === style) it.copy(items = reordered) else it }
}
