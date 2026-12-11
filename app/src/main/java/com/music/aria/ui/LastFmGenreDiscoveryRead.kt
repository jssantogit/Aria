package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AuthorizedLastFmPublicGenreReader
import com.music.aria.data.catalog.metadata.LastFmGenreTrackRead
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime

/** Optional read independent of ListenBrainz. The caller supplies a verified
 * native genre label, never a provider-specific route as the remote tag.
 * Current membership and all leases must survive the asynchronous read. */
internal suspend fun <T> readLastFmGenreDiscovery(
    reader: AuthorizedLastFmPublicGenreReader,
    route: String,
    label: String,
    provider: ProviderKey,
    gate: () -> ProviderPolicyGate? = { ProviderRuntime.gateOrNull() },
    currentProofs: () -> List<T>,
): LastFmGenreDiscoverySnapshot<T>? {
    if (route.isBlank() || label.isBlank() || provider !in setOf(
            BuiltInProviderKeys.ITUNES, BuiltInProviderKeys.APPLE_MUSIC_WEB,
            BuiltInProviderKeys.DISCOGS, BuiltInProviderKeys.MUSICBRAINZ,
        )) return null
    val capabilities = lastFmGenreDiscoveryCapabilities(provider)
    val owner = gate() ?: return null
    val lease = ProviderReadLease.acquire(owner, capabilities) ?: return null
    fun currentLease() = gate() === owner && lease.isCurrent()
    val requested = currentProofs().distinct()
    if (requested.isEmpty() || !currentLease()) return null
    val result = reader.readTopTracks(label) as? LastFmGenreTrackRead.Success ?: return null
    if (!currentLease()) return null
    val live = currentProofs().toSet()
    if (requested.none { it in live } || !currentLease() ||
        !reader.isCurrentTrackRead(label, result)) return null
    // Retain the entire original batch to allow the selector to detect conflicts.
    return LastFmGenreDiscoverySnapshot(route, label, provider, requested, result.hints) {
        currentLease() && reader.isCurrentTrackRead(label, result)
    }
}

internal fun lastFmGenreDiscoveryCapabilities(provider: ProviderKey): List<Pair<ProviderCapability, ProviderKey>> {
    return listOf(
        ProviderCapability.EDITORIAL_DISCOGRAPHY to provider,
        ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
        ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.LASTFM,
    ) + if (provider == BuiltInProviderKeys.DISCOGS)
        listOf(ProviderCapability.CATALOG_SEARCH to provider) else emptyList()
}
