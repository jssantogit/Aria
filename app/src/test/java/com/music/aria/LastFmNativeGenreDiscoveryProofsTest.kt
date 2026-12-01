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

    @Test fun alternateAppleEditionDoesNotHideConflictingRecordingCredit() {
        val alternate = itunes.copy(nativeTrackId = "itunes:br:track:124",
            nativeAlbumId = "itunes:br:album:457")
        val conflict = itunes.copy(artist = "Other artist")
        val unrelated = itunes.copy(nativeTrackId = "itunes:br:track:125",
            recordingMbid = "22222222-2222-4222-8222-222222222222")
        val provider = BuiltInProviderKeys.ITUNES
        assertEquals(listOf(itunes, alternate, unrelated),
            admittedAppleGenreDiscoveryProofs(provider, listOf(itunes, alternate, unrelated)))
        assertEquals(listOf(unrelated),
            admittedAppleGenreDiscoveryProofs(provider, listOf(itunes, conflict, alternate, unrelated)))
    }

    @Test fun alternateDiscogsEditionDoesNotHideConflictingRecordingCredit() {
        val alternate = discogs.copy(releaseId = 124)
        val conflict = discogs.copy(title = "Other song")
        val unrelated = discogs.copy(position = "2",
            recordingMbid = "22222222-2222-4222-8222-222222222222")
        assertEquals(listOf(discogs, alternate, unrelated),
            admittedDiscogsGenreDiscoveryProofs(listOf(discogs, alternate, unrelated)))
        assertEquals(listOf(unrelated),
            admittedDiscogsGenreDiscoveryProofs(listOf(discogs, conflict, alternate, unrelated)))
    }

    @Test fun appleRouteClaimedByTwoMbidsQuarantinesBothEvenAcrossAlternateEditions() {
        val secondId = "22222222-2222-4222-8222-222222222222"
        val thirdId = "33333333-3333-4333-8333-333333333333"
        val conflict = itunes.copy(recordingMbid = secondId)
        val firstAlternate = itunes.copy(nativeTrackId = "itunes:br:track:124")
        val secondAlternate = conflict.copy(nativeTrackId = "itunes:br:track:125")
        val unrelated = itunes.copy(nativeTrackId = "itunes:br:track:126", recordingMbid = thirdId)
        val batch = listOf(itunes, conflict, firstAlternate, secondAlternate, unrelated)
        assertEquals(listOf(unrelated), admittedAppleGenreDiscoveryProofs(BuiltInProviderKeys.ITUNES, batch))
        assertEquals(listOf(unrelated), admittedAppleGenreDiscoveryProofs(BuiltInProviderKeys.ITUNES, batch.reversed()))
    }

    @Test fun discogsPositionClaimedByTwoMbidsCannotBeRescuedByAlternateEditions() {
        val secondId = "22222222-2222-4222-8222-222222222222"
        val thirdId = "33333333-3333-4333-8333-333333333333"
        val conflict = discogs.copy(recordingMbid = secondId)
        val firstAlternate = discogs.copy(releaseId = 124)
        val secondAlternate = conflict.copy(releaseId = 125)
        val unrelated = discogs.copy(position = "2", recordingMbid = thirdId)
        val batch = listOf(discogs, conflict, firstAlternate, secondAlternate, unrelated)
        assertEquals(listOf(unrelated), admittedDiscogsGenreDiscoveryProofs(batch))
        assertEquals(listOf(unrelated), admittedDiscogsGenreDiscoveryProofs(batch.reversed()))
    }
}
