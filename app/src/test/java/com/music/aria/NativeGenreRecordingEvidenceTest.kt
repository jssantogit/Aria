package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class NativeGenreRecordingEvidenceTest {
    private val a = "11111111-1111-4111-8111-111111111111"
    private val b = "22222222-2222-4222-8222-222222222222"
    private val track = ItunesCatalogItem(
        type = ItunesCatalogItemType.TRACK, id = 9, storefront = "br",
        title = "Track", artistName = "Artist", artistId = 7, collectionId = 8,
        storeUrl = null, releaseDate = null, genre = null, durationMs = 120000,
        trackNumber = 1, discNumber = 1,
    )
    private val album = ItunesEditorialRelease(
        appleScopedId = "itunes:br:album:8", appleCollectionId = 8, storefront = "br",
        title = "Album", artistName = "Artist", artistId = 7, releaseDate = null,
        genre = "Soul Jazz", format = ItunesEditorialReleaseFormat.ALBUM,
        artworkUrl = null, trackCount = 1, tracks = listOf(track),
        musicBrainzReleaseGroupId = b, musicBrainzArtistId = null, musicBrainzRecordingIds = emptyMap(),
    )
    private val tag = "itunes-native:soul jazz"

    @Test fun verifiedRecordingLinkDoesNotRequireEditorialMusicBrainz() {
        val links = listOf(ItunesVerifiedRecordingLink(track.scopedId, a))
        val evidence = itunesGenreRecordingEvidence(tag, "br", listOf(album), links)
        val rows = nativeGenrePopularityRows(evidence, setOf(BuiltInProviderKeys.ITUNES))
        assertEquals(listOf(a), rows.map { it.musicBrainzId })
        assertTrue(nativeGenrePopularityRows(evidence, emptySet()).isEmpty())
        assertTrue(itunesGenreRecordingEvidence(tag, "br", listOf(album)).isEmpty())
    }

    @Test fun conflictingLinksWrongEditionAndGenreAreNotAdmitted() {
        val link = ItunesVerifiedRecordingLink(track.scopedId, a)
        assertTrue(itunesGenreRecordingEvidence(tag, "br", listOf(album),
            listOf(link, link.copy(musicBrainzRecordingId = b))).isEmpty())
        assertTrue(itunesGenreRecordingEvidence(tag, "br", listOf(album.copy(
            tracks = listOf(track.copy(collectionId = 999)))), listOf(link)).isEmpty())
        assertTrue(itunesGenreRecordingEvidence(tag, "br",
            listOf(album, album.copy(genre = "Other")), listOf(link)).isEmpty())
        assertTrue(itunesGenreRecordingEvidence(tag, "us", listOf(album), listOf(link)).isEmpty())
    }

    @Test fun duplicateRecordingsCollapseAndConflictingNativeClaimsAreExcluded() {
        val evidence = itunesGenreRecordingEvidence(tag, "br",
            listOf(album.copy(musicBrainzRecordingIds = mapOf(track.scopedId to a))))
        val first = evidence.single()
        val admitted = setOf(BuiltInProviderKeys.ITUNES)
        assertEquals(1, nativeGenrePopularityRows(evidence + first.copy(nativeTrackId = "other"), admitted).size)
        assertTrue(nativeGenrePopularityRows(evidence + first.copy(recordingMbid = b), admitted).isEmpty())
    }
}
