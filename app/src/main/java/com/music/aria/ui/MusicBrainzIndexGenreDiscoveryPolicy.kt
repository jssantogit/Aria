package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease

/**
 * The signed MusicBrainz community index is not Last.fm community discovery.
 * It requires its own explicit capability plus MusicBrainz catalog search for
 * bounded live Recording/Release revalidation. No Last.fm or ListenBrainz
 * capability/rank is inherited. Registry readiness is intentionally
 * NOT_IMPLEMENTED until Android key provisioning and runtime wiring are proven.
 */
internal fun musicBrainzIndexGenreDiscoveryCapabilities() = listOf(
    ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.MUSICBRAINZ,
    ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.MUSICBRAINZ,
)

internal fun acquireMusicBrainzIndexGenreDiscoveryLease(
    gate: ProviderPolicyGate?,
): ProviderReadLease? = ProviderReadLease.acquire(
    gate, musicBrainzIndexGenreDiscoveryCapabilities(),
)
