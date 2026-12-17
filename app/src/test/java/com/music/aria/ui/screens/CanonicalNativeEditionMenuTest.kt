package com.music.aria.ui.screens

import org.junit.Assert.*
import org.junit.Test

class CanonicalNativeEditionMenuTest {
    @Test fun onlyExactAlbumRoutesExposeTheNativeDownloadCapability() {
        for(key in listOf(
            "itunes:br:album:123",
            "apple_music_web:br:album:123",
            "discogs:release:123",
        )) {
            val spec=checkNotNull(canonicalCatalogEntityMenuSpec(key))
            assertEquals(key,canonicalNativeEditionMenuKey(spec))
        }
    }

    @Test fun exactMusicBrainzReleaseUsesOwnTypedRoute() {
        val mbid="541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
        val spec=checkNotNull(canonicalCatalogEntityMenuSpec("catalog:RELEASE:$mbid"))
        assertEquals("musicbrainz:release:$mbid",canonicalNativeEditionMenuKey(spec))
    }

    @Test fun artistsPlaylistsGroupsAndNonReleaseDiscogsRoutesCannotDownload() {
        for(key in listOf(
            "itunes:br:artist:123",
            "apple_music_web:br:artist:123",
            "apple_music_web:br:playlist:123",
            "catalog:RELEASE_GROUP:541adf5a-48d4-4f7b-a7bb-afd3cea5af27",
        )) {
            val spec=canonicalCatalogEntityMenuSpec(key)
            assertTrue(key,spec==null || canonicalNativeEditionMenuKey(spec)==null)
        }
        assertNull(canonicalCatalogEntityMenuSpec("discogs:master:123"))
        assertNull(canonicalCatalogEntityMenuSpec("itunes:br:album:0123"))
    }
}
