package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.catalog.metadata.ItunesEditorialReleaseFormat
import org.junit.Assert.*
import org.junit.Test

class ItunesGenreIdentityProbePolicyTest {
    private val tag = "itunes-native:soul jazz"
    private fun album(id: Long) = ItunesEditorialRelease(
        appleScopedId = "itunes:br:album:$id", appleCollectionId = id,
        storefront = "br", title = "Album $id", artistName = "Artist", artistId = 7,
        releaseDate = null, genre = "Soul Jazz", format = ItunesEditorialReleaseFormat.ALBUM,
        artworkUrl = null, trackCount = 10, tracks = emptyList(),
        musicBrainzReleaseGroupId = null, musicBrainzArtistId = null,
        musicBrainzRecordingIds = emptyMap(),
    )

    @Test fun selectsOnlyTwoNewNativeAlbumsInSourceOrder() {
        val rows = (1L..5L).map(::album)
        assertEquals(listOf(3L, 4L), itunesGenreIdentityProbeCandidates(
            tag, "br", rows, setOf(rows[0].appleScopedId), setOf(rows[1].appleScopedId),
        ).map { it.appleCollectionId })
    }

    @Test fun rejectsConflictingOrUnboundedCandidates() {
        val a = album(1)
        val rows = listOf(a, a.copy(genre = "Pop"), album(2).copy(trackCount = 25),
            album(3).copy(trackCount = null), album(4).copy(storefront = "us"),
            album(5).copy(artistId = null), album(6))
        assertEquals(listOf(6L), itunesGenreIdentityProbeCandidates(
            tag, "br", rows, emptySet(), emptySet(),
        ).map { it.appleCollectionId })
    }
}
