package com.music.aria.ui

import com.music.aria.data.catalog.metadata.LastFmGenreTrackHint
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class LastFmNativeGenreDiscoveryProofsTest {
    private val mbid = "11111111-1111-4111-8111-111111111111"
    private val hint = LastFmGenreTrackHint(mbid, "Song", "Artist", 1)
    private val itunes = NativeGenreRecordingEvidence(
        BuiltInProviderKeys.ITUNES, "itunes:br:track:123", mbid,
        "Song", "Artist", "itunes:br:album:456",
    )
    private val discogs = DiscogsGenreRecordingProof(123, "1", mbid, "Song", "Artist")

    @Test fun appleDiscoveryRequiresExactProviderTrackAndAlbum() {
        val snapshot = LastFmGenreDiscoverySnapshot("jazz", "Jazz",
            BuiltInProviderKeys.ITUNES, listOf(itunes), listOf(hint))
        fun select(current: List<NativeGenreRecordingEvidence>) = selectAppleGenreDiscovery(
            "jazz", "Jazz", BuiltInProviderKeys.ITUNES, snapshot, current, true,
        )
        assertEquals(listOf(itunes), select(listOf(itunes)))
        assertTrue(select(listOf(itunes.copy(nativeAlbumId = "itunes:us:album:456"))).isEmpty())
        assertTrue(select(listOf(itunes, itunes.copy(title = "Other"))).isEmpty())
        assertTrue(select(listOf(itunes.copy(provider = BuiltInProviderKeys.APPLE_MUSIC_WEB))).isEmpty())
    }

    @Test fun discogsDiscoveryDoesNotManufactureOrReplaceEditionPosition() {
        val snapshot = LastFmGenreDiscoverySnapshot("jazz", "Jazz",
            BuiltInProviderKeys.DISCOGS, listOf(discogs), listOf(hint))
        fun select(current: List<DiscogsGenreRecordingProof>) = selectDiscogsGenreDiscovery(
            "jazz", "Jazz", snapshot, current, true,
        )
        assertEquals(listOf(discogs), select(listOf(discogs)))
        assertTrue(select(listOf(discogs.copy(releaseId = 456))).isEmpty())
        assertTrue(select(listOf(discogs, discogs.copy(title = "Other"))).isEmpty())
    }

    @Test fun amsDiscoveryRequiresFullyParsedAlbumRouteInSameStorefront() {
        val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val proof = NativeGenreRecordingEvidence(provider, "apple_music_web:br:song:123", mbid,
            "Song", "Artist", "apple_music_web:br:album:456")
        fun admitted(candidate: NativeGenreRecordingEvidence) =
            admittedAppleGenreDiscoveryProofs(provider, listOf(candidate))
        assertEquals(listOf(proof), admitted(proof))
        for (album in listOf(null, "apple_music_web:br:album:", "apple_music_web:br:album:abc",
            "apple_music_web:br:album:456:extra", "apple_music_web:us:album:456",
            "apple_music_web:br:artist:456"))
            assertTrue(admitted(proof.copy(nativeAlbumId = album)).isEmpty())
    }
}
