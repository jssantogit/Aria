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
}
