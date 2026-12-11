package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import org.junit.Assert.*
import org.junit.Test

class ItunesGenreVerifiedRecordingMemoTest {
    private val mbid = "11111111-1111-4111-8111-111111111111"
    private val track = ItunesCatalogItem(
        type = ItunesCatalogItemType.TRACK, id = 9, storefront = "br",
        title = "Song", artistName = "Artist", artistId = 7, collectionId = 8,
        storeUrl = null, releaseDate = null, genre = null, durationMs = 100000,
        trackNumber = 1, discNumber = 1,
    )
    private val album = ItunesEditorialRelease(
        appleScopedId = "itunes:br:album:8", appleCollectionId = 8, storefront = "br",
        title = "Album", artistName = "Artist", artistId = 7, releaseDate = null,
        genre = "Soul Jazz", format = ItunesEditorialReleaseFormat.ALBUM,
        artworkUrl = null, trackCount = 1, tracks = listOf(track),
        musicBrainzReleaseGroupId = null, musicBrainzArtistId = null,
        musicBrainzRecordingIds = emptyMap(),
    )
    private val tag = "itunes-native:soul jazz"
    private fun proof(recording: String = mbid): AppleTriSourceEditorialEntry {
        val match = AppleMusicBrainzEditionMatch.Verified(album.appleScopedId, mbid, mbid,
            listOf(ItunesVerifiedRecordingLink(track.scopedId, recording)))
        return AppleTriSourceEditorialEntry(
            album.copy(musicBrainzRecordingIds = mapOf(track.scopedId to recording)), match,
            AppleEditorialFormatResolution(ItunesEditorialReleaseFormat.ALBUM,
                AppleEditorialFormatStatus.DECIDED, emptySet(), emptySet()), null,
        )
    }

    @Test fun originalLeaseAndCurrentMembershipRemainRequired() {
        var current = true
        var now = 1L
        val memo = ItunesGenreVerifiedRecordingMemo { now }
        memo.record(album, proof()) { current }
        val landing = album.copy(tracks = emptyList())
        assertEquals(listOf(mbid), memo.evidenceFor(tag, "br", listOf(landing)).map { it.recordingMbid })
        assertTrue(memo.evidenceFor(tag, "br", listOf(landing.copy(genre = "Pop"))).isEmpty())
        assertTrue(memo.evidenceFor(tag, "br", listOf(landing.copy(trackCount = 2))).isEmpty())
        current = false
        assertTrue(memo.evidenceFor(tag, "br", listOf(landing)).isEmpty())
        memo.purgeRevoked()
        current = true
        assertTrue(memo.evidenceFor(tag, "br", listOf(landing)).isEmpty())
        memo.record(album, proof()) { current }
        now += 6L * 60 * 60 * 1000
        assertTrue(memo.evidenceFor(tag, "br", listOf(landing)).isEmpty())
    }

    @Test fun newerTrackObservationsCannotBeOverriddenByCachedProof() {
        val memo = ItunesGenreVerifiedRecordingMemo { 1L }
        memo.record(album, proof()) { true }
        assertEquals(listOf(mbid), memo.evidenceFor(tag, "br", listOf(album)).map { it.recordingMbid })
        assertTrue(memo.evidenceFor(tag, "br", listOf(album.copy(
            tracks = listOf(track.copy(id = 999)),
        ))).isEmpty())
        assertTrue(memo.evidenceFor(tag, "br", listOf(album.copy(
            tracks = listOf(track.copy(trackNumber = 2)),
        ))).isEmpty())
        assertTrue(memo.evidenceFor(tag, "br", listOf(album.copy(
            musicBrainzRecordingIds = mapOf(track.scopedId to "22222222-2222-4222-8222-222222222222"),
        ))).isEmpty())
        assertEquals(listOf(mbid), memo.evidenceFor(tag, "br",
            listOf(album.copy(tracks = emptyList()))).map { it.recordingMbid })
    }

    @Test fun identityOnlyReadIsScopedToRequestedAlbumsAndOriginalLease() {
        var current = true
        var now = 1L
        val memo = ItunesGenreVerifiedRecordingMemo { now }
        memo.record(album, proof()) { current }
        val evidence = memo.verifiedTracksFor("br", setOf(album.appleScopedId)).single()
        assertEquals(mbid, evidence.recordingMbid)
        assertEquals(track.scopedId, evidence.nativeTrackId)
        assertEquals(album.appleScopedId, evidence.nativeAlbumId)
        assertTrue(memo.verifiedTracksFor("us", setOf(album.appleScopedId)).isEmpty())
        assertTrue(memo.verifiedTracksFor("br", setOf("itunes:br:album:99")).isEmpty())
        current = false
        assertTrue(memo.verifiedTracksFor("br", setOf(album.appleScopedId)).isEmpty())
        current = true
        now += 6L * 60 * 60 * 1000
        assertTrue(memo.verifiedTracksFor("br", setOf(album.appleScopedId)).isEmpty())
    }

    @Test fun conflictingReconciliationWithdrawsEarlierProof() {
        val memo = ItunesGenreVerifiedRecordingMemo { 1L }
        memo.record(album, proof()) { true }
        memo.record(album, proof("22222222-2222-4222-8222-222222222222")) { true }
        assertTrue(memo.evidenceFor(tag, "br", listOf(album)).isEmpty())
    }
}
