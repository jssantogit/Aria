package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime

/** Identity work is only useful while at least one independent consumer is
 * authorized. Never grant editorial/identity access from a community signal. */
internal fun genreIdentityDemandLease(provider: ProviderKey): ProviderReadLease? {
    val gate = ProviderRuntime.gateOrNull() ?: return null
    val alternatives = genreIdentityDemandCapabilities(provider)
    return alternatives.firstNotNullOfOrNull { ProviderReadLease.acquire(gate, it) }
}

/** Ordered alternatives share the exact same mandatory grants. */
internal fun genreIdentityDemandCapabilities(provider: ProviderKey): List<List<Pair<ProviderCapability, ProviderKey>>> {
    val required = listOf(
        ProviderCapability.EDITORIAL_DISCOGRAPHY to provider,
        ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
    ) + if (provider == BuiltInProviderKeys.DISCOGS)
        listOf(ProviderCapability.CATALOG_SEARCH to provider) else emptyList()
    return listOf(
        required + (ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ),
        required + (ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.LASTFM),
    )
}
