package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import org.junit.Assert.assertEquals
import org.junit.Test

class LastFmGenreDiscoveryReadTest {
    @Test fun editorialDiscoveryRequiresIndependentIdentityAndCommunityCapabilities() {
        val expected = setOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
            ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
            ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.LASTFM,
        )
        assertEquals(expected, lastFmGenreDiscoveryCapabilities(BuiltInProviderKeys.ITUNES).toSet())
        assertEquals(
            expected - (ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES) +
                (ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB),
            lastFmGenreDiscoveryCapabilities(BuiltInProviderKeys.APPLE_MUSIC_WEB).toSet(),
        )
        assertEquals(
            setOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.LASTFM,
            ),
            lastFmGenreDiscoveryCapabilities(BuiltInProviderKeys.MUSICBRAINZ).toSet(),
        )
    }

    @Test fun discogsAddsItsOwnCatalogSearchPermissionWithoutReplacingOtherProofs() {
        assertEquals(
            setOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.DISCOGS,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.LASTFM,
                ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.DISCOGS,
            ),
            lastFmGenreDiscoveryCapabilities(BuiltInProviderKeys.DISCOGS).toSet(),
        )
    }
}
