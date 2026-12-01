package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey

/** Reuse native track/album and release/position proof contracts. Last.fm
 * does not supply a destination or expand editorial membership. */
internal fun admittedAppleGenreDiscoveryProofs(
    provider: ProviderKey,
    proofs: List<NativeGenreRecordingEvidence>,
): List<NativeGenreRecordingEvidence> {
    if (provider != BuiltInProviderKeys.ITUNES && provider != BuiltInProviderKeys.APPLE_MUSIC_WEB)
        return emptyList()
    val matching = proofs.filter { it.provider == provider }
        .groupBy { it.nativeTrackId }.values.mapNotNull { it.distinct().singleOrNull() }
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
    return matching.filter { it.recordingMbid in ids }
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
    val matching = proofs.groupBy { it.releaseId to it.position }.values
        .mapNotNull { it.distinct().singleOrNull() }
    val ids = discogsGenrePopularityIds(matching).toSet()
    return matching.filter { it.recordingMbid in ids && discogsGenreRecordingCard(it) != null }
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
