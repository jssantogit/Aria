package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey

/** A route that is itself rejected must not conceal a contradictory claim
 * for the same recording on an otherwise admissible alternate edition. */
private fun <T> conflictingGenreRecordingIds(
    proofs: List<T>,
    identity: (T) -> GenreDiscoveryIdentity,
): Set<String> = proofs.map(identity).groupBy { it.recordingMbid }
    .filterValues { it.distinct().size > 1 }.keys

/** A single native route cannot identify two recordings. Quarantine every
 * MBID claimed by that route, even if one also has a clean alternate edition.
 * Other recordings remain eligible; identical duplicate proofs are harmless. */
internal fun <T, R> ambiguousGenreRouteRecordingIds(
    proofs: List<T>,
    route: (T) -> R,
    recordingId: (T) -> String,
): Set<String> = proofs.groupBy(route).values.flatMap { claims ->
    claims.map(recordingId).distinct().takeIf { it.size > 1 }.orEmpty()
}.toSet()

/** Reuse native track/album and release/position proof contracts. Last.fm
 * does not supply a destination or expand editorial membership. */
internal fun admittedAppleGenreDiscoveryProofs(
    provider: ProviderKey,
    proofs: List<NativeGenreRecordingEvidence>,
): List<NativeGenreRecordingEvidence> {
    if (provider != BuiltInProviderKeys.ITUNES && provider != BuiltInProviderKeys.APPLE_MUSIC_WEB)
        return emptyList()
    val providerProofs = proofs.filter { it.provider == provider }
    val conflicting = conflictingGenreRecordingIds(providerProofs) {
        GenreDiscoveryIdentity(it.recordingMbid, it.title, it.artist)
    }
    val ambiguousRoutes = ambiguousGenreRouteRecordingIds(providerProofs,
        { it.nativeTrackId }, { it.recordingMbid })
    val matching = providerProofs.groupBy { it.nativeTrackId }.values.mapNotNull { it.distinct().singleOrNull() }
        .filter {
            if (provider == BuiltInProviderKeys.ITUNES) nativeItunesGenreAlbumRoute(it) != null
            else {
                val storefront = amsSongStorefront(it.nativeTrackId)
                val album = AppleMusicWebNativeRoute.parse(it.nativeAlbumId)
                storefront != null && album?.kind ==
                    com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ALBUM &&
                    album.storefront == storefront
            }
        }
    val ids = nativeGenrePopularityRows(matching, setOf(provider)).map { it.musicBrainzId }.toSet()
    return matching.filter { it.recordingMbid in ids && it.recordingMbid !in conflicting && it.recordingMbid !in ambiguousRoutes }
}

internal fun selectAppleGenreDiscovery(
    route: String,
    label: String,
    provider: ProviderKey,
    snapshot: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>?,
    current: List<NativeGenreRecordingEvidence>,
    authorized: Boolean,
): List<NativeGenreRecordingEvidence> {
    val admitted = snapshot?.copy(requested = admittedAppleGenreDiscoveryProofs(provider, snapshot.requested))
    return currentLastFmGenreDiscovery(route, label, provider, admitted,
        admittedAppleGenreDiscoveryProofs(provider, current), authorized) {
        GenreDiscoveryIdentity(it.recordingMbid, it.title, it.artist)
    }
}

internal fun admittedDiscogsGenreDiscoveryProofs(
    proofs: List<DiscogsGenreRecordingProof>,
): List<DiscogsGenreRecordingProof> {
    val conflicting = conflictingGenreRecordingIds(proofs) {
        GenreDiscoveryIdentity(it.recordingMbid, it.title, it.artist)
    }
    val ambiguousRoutes = ambiguousGenreRouteRecordingIds(proofs,
        { it.releaseId to it.position }, { it.recordingMbid })
    val matching = proofs.groupBy { it.releaseId to it.position }.values
        .mapNotNull { it.distinct().singleOrNull() }
    val ids = discogsGenrePopularityIds(matching).toSet()
    return matching.filter {
        it.recordingMbid in ids && it.recordingMbid !in conflicting &&
            it.recordingMbid !in ambiguousRoutes && discogsGenreRecordingCard(it) != null
    }
}

internal fun selectDiscogsGenreDiscovery(
    route: String,
    label: String,
    snapshot: LastFmGenreDiscoverySnapshot<DiscogsGenreRecordingProof>?,
    current: List<DiscogsGenreRecordingProof>,
    authorized: Boolean,
): List<DiscogsGenreRecordingProof> {
    val admitted = snapshot?.copy(requested = admittedDiscogsGenreDiscoveryProofs(snapshot.requested))
    return currentLastFmGenreDiscovery(route, label, BuiltInProviderKeys.DISCOGS, admitted,
        admittedDiscogsGenreDiscoveryProofs(current), authorized) {
        GenreDiscoveryIdentity(it.recordingMbid, it.title, it.artist)
    }
}
