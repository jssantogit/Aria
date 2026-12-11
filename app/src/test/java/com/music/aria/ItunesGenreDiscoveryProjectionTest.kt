package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class ItunesGenreDiscoveryProjectionTest {
    private fun edition(id: Long, genre: String) = ItunesEditorialRelease(
        appleScopedId = "itunes:br:album:$id", appleCollectionId = id, storefront = "br",
        title = "Music $id", artistName = "Band", artistId = 42,
        releaseDate = "2026-11-01", genre = genre, format = ItunesEditorialReleaseFormat.UNCLASSIFIED,
        artworkUrl = null, trackCount = 2, tracks = emptyList(), musicBrainzReleaseGroupId = null,
        musicBrainzArtistId = null, musicBrainzRecordingIds = emptyMap(),
    )

    @Test fun activeProbeEvidenceReachesExploreAndRouteResolver() {
        val order = listOf(BuiltInProviderKeys.ITUNES)
        val home = UiState.Success(listOf(edition(1, "Jazz")))
        val probe = listOf(edition(2, "Soul Jazz"))
        val category = observedItunesExploreGenres(order, home, emptyMap(), probe).single()
        assertEquals("Soul Jazz", category.title)
        assertEquals("soul jazz", itunesObservedGenreForTag(category.tag,
            itunesGenreSeedProducts(home, emptyMap()) + probe)?.key?.nativeId)
        assertTrue(observedItunesExploreGenres(emptyList(), home, emptyMap(), probe).isEmpty())
    }

    @Test fun conflictingSeedAndProbeRowsCannotCreateCategory() {
        val order = listOf(BuiltInProviderKeys.ITUNES)
        val home = UiState.Success(listOf(edition(1, "Soul Jazz")))
        val probe = listOf(edition(1, "Other"))
        assertTrue(observedItunesExploreGenres(order, home, emptyMap(), probe).isEmpty())
    }
}
