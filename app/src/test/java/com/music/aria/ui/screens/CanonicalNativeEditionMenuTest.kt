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

    @Test fun artistsPlaylistsMusicBrainzAndNonReleaseDiscogsRoutesCannotDownload() {
        for(key in listOf(
            "itunes:br:artist:123",
            "apple_music_web:br:artist:123",
            "apple_music_web:br:playlist:123",
        )) {
            val spec=checkNotNull(canonicalCatalogEntityMenuSpec(key))
            assertNull(key,canonicalNativeEditionMenuKey(spec))
        }
        // MusicBrainz routes do not expose a native-source download menu at all.
        assertNull(canonicalCatalogEntityMenuSpec("catalog:RELEASE:541adf5a-48d4-4f7b-a7bb-afd3cea5af27"))
        assertNull(canonicalCatalogEntityMenuSpec("discogs:master:123"))
        assertNull(canonicalCatalogEntityMenuSpec("itunes:br:album:0123"))
    }
}
