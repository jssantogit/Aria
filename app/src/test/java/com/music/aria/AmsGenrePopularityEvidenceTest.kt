package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class AmsGenrePopularityEvidenceTest {
    private val mbid = "11111111-1111-4111-8111-111111111111"
    private val proof = NativeGenreRecordingEvidence(
        BuiltInProviderKeys.ITUNES, "itunes:br:track:9", mbid, "Song", "Artist",
        "itunes:br:album:8",
    )
    private val card = ShelfItem(
        title = "Song", subtitle = "Artist", thumbnailUrl = null, videoId = null,
        browseId = "apple_music_web:br:song:9",
        appleStoreUrl = "https://music.apple.com/br/album/album/8?i=9",
        hasAudioPreview = true,
    )
    private fun shelf(vararg cards: ShelfItem) = HomeShelf(
        "Músicas do estilo", cards.toList(), catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS,
    )

    @Test fun exactProductIdentityRetainsAmsCardAndPreviewFlag() {
        val shelves = listOf(shelf(card))
        val evidence = amsGenreRecordingEvidence("br", shelves, listOf(proof)).single()
        assertEquals(BuiltInProviderKeys.APPLE_MUSIC_WEB, evidence.provider)
        assertEquals(card.browseId, evidence.nativeTrackId)
        assertEquals("apple_music_web:br:album:8", evidence.nativeAlbumId)
        assertEquals(mbid, evidence.recordingMbid)
        val ranked = rankNativeGenreRecordings(listOf(evidence), listOf(evidence),
            BuiltInProviderKeys.APPLE_MUSIC_WEB,
            listOf(ListenBrainzPopularityEvidence.Known(mbid, 40, 20)))
        assertEquals(listOf(card), amsGenrePopularityShelf(shelves, ranked)?.items)
    }

    @Test fun differentAlbumSongMarketOrCreditsCannotReuseIdentity() {
        for (bad in listOf(
            card.copy(appleStoreUrl = "https://music.apple.com/br/album/album/88?i=9"),
            card.copy(appleStoreUrl = "https://music.apple.com/br/album/album/8?i=10"),
            card.copy(appleStoreUrl = "https://music.apple.com/us/album/album/8?i=9"),
            card.copy(subtitle = "Other"), card.copy(title = "Other"),
        )) assertTrue(amsGenreRecordingEvidence("br", listOf(shelf(bad)), listOf(proof)).isEmpty())
        assertTrue(amsGenreRecordingEvidence("br", listOf(shelf(card)), emptyList()).isEmpty())
    }

    @Test fun playlistAndContradictoryCardsDoNotCertifyGenreMembership() {
        val playlist = shelf(card).copy(catalogRole = CatalogShelfRole.GENRE_PLAYLIST_SONGS)
        assertTrue(amsGenreRecordingEvidence("br", listOf(playlist), listOf(proof)).isEmpty())
        assertTrue(amsGenreRecordingEvidence("br", listOf(shelf(card, card.copy(title = "Other"))),
            listOf(proof)).isEmpty())
        assertTrue(amsGenreRecordingEvidence("br", listOf(shelf(card)),
            listOf(proof, proof.copy(recordingMbid = "22222222-2222-4222-8222-222222222222"))).isEmpty())
    }
}
