package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class DynamicCatalogProviderPolicyTest {
    private val apple = BuiltInProviderKeys.ITUNES
    private val mb = BuiltInProviderKeys.MUSICBRAINZ
    private val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val discogs = BuiltInProviderKeys.DISCOGS

    @Test fun complementaryDiscographyDoesNotOwnDynamicDiscovery() {
        val authorized = listOf(apple, discogs, ams, mb)
        assertEquals(listOf(ams, mb), dynamicCatalogEditorialOrder(authorized))
        assertEquals(listOf(apple, discogs, ams, mb), authorized)
        assertEquals(listOf(mb, ams), dynamicCatalogEditorialOrder(listOf(mb, apple, ams)))
    }

    @Test fun retiredSourceDoesNotDelayHomeOrGenreDispatch() {
        val ordered = dynamicCatalogEditorialOrder(listOf(apple, discogs, mb, ams))
        assertFalse(shouldStartAppleHomeEditorial(ordered, false, emptyList(), "Releases"))
        assertTrue(shouldStartMusicBrainzHomeEditorial(ordered, com.music.aria.data.model.UiState.Loading))
        for (tag in listOf("house", "death metal", "neo soul")) {
            assertFalse(shouldDispatchCanonicalGenreSource(tag, apple, ordered, null,
                com.music.aria.data.model.UiState.Loading, emptyMap(), emptyMap()))
            assertTrue(shouldDispatchCanonicalGenreSource(tag, mb, ordered, null,
                com.music.aria.data.model.UiState.Loading, emptyMap(), emptyMap()))
        }
    }

    @Test fun oldAppleLandingCannotBecomeDynamicOwnerAfterRetirement() {
        val old = com.music.aria.data.catalog.metadata.ItunesEditorialRelease(
            appleScopedId = "itunes:br:album:123", appleCollectionId = 123, storefront = "br",
            title = "Album", artistName = "Artist", artistId = 99, releaseDate = "2020-01-01",
            genre = "House", format = com.music.aria.data.catalog.metadata.ItunesEditorialReleaseFormat.ALBUM,
            artworkUrl = null, trackCount = 1, tracks = emptyList(),
            musicBrainzReleaseGroupId = null, musicBrainzArtistId = null, musicBrainzRecordingIds = emptyMap(),
        )
        val oldState = com.music.aria.data.model.UiState.Success(listOf(old))
        val order = dynamicCatalogEditorialOrder(listOf(apple, mb))
        val home = projectCanonicalHomeEditorial(emptyList(), oldState, order,
            false, "Releases", "Discovery", "2026-12-10")
        assertNull(home.admittedProvider)
        val genre = projectCanonicalGenreDisplay("house", emptyList(), "Playlists",
            mapOf("house" to oldState), com.music.aria.data.model.UiState.Success(emptyList()),
            order, "Releases", todayIsoDate = "2026-12-10")
        assertNull(genre.editorialProvider)
    }

    @Test fun filteringNeverGrantsNewProviderConsent() {
        assertTrue(dynamicCatalogEditorialOrder(listOf(apple, discogs)).isEmpty())
        assertTrue(dynamicCatalogEditorialOrder(emptyList()).isEmpty())
        assertEquals(listOf(mb), dynamicCatalogEditorialOrder(listOf(apple, mb, mb)))
        assertEquals(listOf(ams), dynamicCatalogEditorialOrder(listOf(ams, apple)))
    }
}
