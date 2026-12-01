package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import org.junit.Assert.*
import org.junit.Test

class GenreIdentityDemandTest {
    @Test fun eitherConsumerAllowsAcquisitionButMandatoryGrantsRemainRequired() {
        for (provider in listOf(BuiltInProviderKeys.ITUNES, BuiltInProviderKeys.APPLE_MUSIC_WEB,
            BuiltInProviderKeys.DISCOGS, BuiltInProviderKeys.MUSICBRAINZ)) {
            val common = setOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to provider,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
            ) + if (provider == BuiltInProviderKeys.DISCOGS)
                setOf(ProviderCapability.CATALOG_SEARCH to provider) else emptySet()
            val chart = ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ
            val discovery = ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.LASTFM
            val alternatives = genreIdentityDemandCapabilities(provider)
            assertEquals(listOf(common + chart, common + discovery), alternatives.map { it.toSet() })
            for (lb in listOf(false, true)) for (lf in listOf(false, true)) {
                val granted = common + listOfNotNull(chart.takeIf { lb }, discovery.takeIf { lf })
                assertEquals(lb || lf, alternatives.any { granted.containsAll(it) })
                for (missing in common)
                    assertFalse(alternatives.any { (granted - missing).containsAll(it) })
            }
        }
    }

    @Test fun communityReadNeverRequiresOrAcceptsChartConsentInstead() {
        for (provider in listOf(BuiltInProviderKeys.ITUNES, BuiltInProviderKeys.APPLE_MUSIC_WEB,
            BuiltInProviderKeys.DISCOGS, BuiltInProviderKeys.MUSICBRAINZ)) {
            val required = lastFmGenreDiscoveryCapabilities(provider)
            assertEquals(genreIdentityDemandCapabilities(provider)[1].toSet(), required.toSet())
            assertFalse(required.contains(ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ))
        }
    }

    @Test fun realGateIndependentlyRevokesCommunityWithoutCancellingChartLease() {
        val provider = BuiltInProviderKeys.ITUNES
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val lb = BuiltInProviderKeys.LISTENBRAINZ
        val lf = BuiltInProviderKeys.LASTFM
        fun policy(chart: Boolean, community: Boolean, identity: Boolean = true) =
            com.music.aria.data.providers.ProviderCapabilityPolicy(
                listOf(
                    com.music.aria.data.providers.ProviderDescriptor(provider, setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY), readiness = com.music.aria.data.providers.ProviderReadiness.READY),
                    com.music.aria.data.providers.ProviderDescriptor(mb, setOf(ProviderCapability.IDENTITY), readiness = com.music.aria.data.providers.ProviderReadiness.READY),
                    com.music.aria.data.providers.ProviderDescriptor(lb, setOf(ProviderCapability.CHART_MOST_PLAYED), readiness = com.music.aria.data.providers.ProviderReadiness.READY),
                    com.music.aria.data.providers.ProviderDescriptor(lf, setOf(ProviderCapability.COMMUNITY_DISCOVERY), readiness = com.music.aria.data.providers.ProviderReadiness.READY),
                ),
                mapOf(
                    ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(com.music.aria.data.providers.ProviderChoice(provider, true, 0)),
                    ProviderCapability.IDENTITY to listOf(com.music.aria.data.providers.ProviderChoice(mb, identity, 0)),
                    ProviderCapability.CHART_MOST_PLAYED to listOf(com.music.aria.data.providers.ProviderChoice(lb, chart, 0)),
                    ProviderCapability.COMMUNITY_DISCOVERY to listOf(com.music.aria.data.providers.ProviderChoice(lf, community, 0)),
                ),
            )
        val gate = com.music.aria.data.providers.ProviderPolicyGate(policy(true, true))
        val alternatives = genreIdentityDemandCapabilities(provider)
        fun lease(index: Int) = com.music.aria.data.providers.ProviderReadLease.acquire(gate, alternatives[index])
        val chart = requireNotNull(lease(0))
        val discovery = requireNotNull(lease(1))
        gate.replace(policy(true, false))
        assertTrue(chart.isCurrent())
        assertFalse(discovery.isCurrent())
        assertNull(lease(1))
        gate.replace(policy(false, true))
        assertFalse(chart.isCurrent())
        assertNotNull(lease(1))
        assertFalse(discovery.isCurrent())
        gate.replace(policy(true, true, identity = false))
        assertNull(lease(0))
        assertNull(lease(1))
    }
}
