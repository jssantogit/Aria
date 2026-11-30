package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class NativeItunesGenrePopularityPresentationTest {
    private val mbid = "11111111-1111-4111-8111-111111111111"
    private val recording = NativeGenreRecordingEvidence(
        BuiltInProviderKeys.ITUNES, "itunes:br:track:9", mbid, "Song", "Artist",
        nativeAlbumId = "itunes:br:album:8",
    )
    private val ranked = NativeGenreRankedRecording(recording,
        ListenBrainzPopularityEvidence.Known(mbid, 80, 20))

    @Test fun cardRetainsTrackIdAndResolvesExactCollection() {
        val shelf = nativeItunesGenrePopularityShelf(listOf(ranked))!!
        val card = shelf.items.single()
        assertEquals(CatalogShelfRole.GENRE_POPULAR_SONGS, shelf.catalogRole)
        assertEquals(recording.nativeTrackId, card.browseId)
        assertNull(card.videoId)
        assertEquals("itunes:br:album:8", nativeItunesGenreAlbumRoute(recording))
        assertEquals(recording, nativeItunesGenrePopularityClick(card, listOf(ranked)))
        assertNull(nativeItunesGenrePopularityClick(card, emptyList()))
        assertNull(nativeItunesGenrePopularityClick(card.copy(title = "Other"), listOf(ranked)))
    }

    @Test fun snapshotRequiresCurrentGenreAuthorizationAndMembership() {
        val snapshot = NativeGenrePopularitySnapshot("jazz", listOf(recording), listOf(ranked.popularity))
        assertEquals(listOf(ranked), currentNativeItunesGenreRanking(
            "jazz", snapshot, listOf(recording), true))
        assertTrue(currentNativeItunesGenreRanking("pop", snapshot, listOf(recording), true).isEmpty())
        assertTrue(currentNativeItunesGenreRanking("jazz", snapshot, listOf(recording), false).isEmpty())
        assertTrue(currentNativeItunesGenreRanking("jazz", snapshot, emptyList(), true).isEmpty())
        assertTrue(currentNativeItunesGenreRanking("jazz", snapshot,
            listOf(recording.copy(nativeAlbumId = "itunes:br:album:10")), true).isEmpty())
    }

    @Test fun incompleteOrCrossStorefrontCollectionNeverCreatesCard() {
        for (id in listOf(null, "itunes:us:album:8", "itunes:br:track:8", mbid)) {
            val invalid = ranked.copy(recording = recording.copy(nativeAlbumId = id))
            assertNull(nativeItunesGenreAlbumRoute(invalid.recording))
            assertNull(nativeItunesGenrePopularityShelf(listOf(invalid)))
        }
    }
}
