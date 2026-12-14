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

    @Test fun navigationAndFailuresCannotResetProbeBudget() {
        var now = 0L
        val budget = ItunesGenreIdentityProbeBudget { now }
        val rows = (1L..5L).map(::album)
        assertEquals(1L, budget.reserve(tag, "br", rows, emptySet())!!.appleCollectionId)
        assertEquals(2L, budget.reserve(tag, "br", rows, emptySet())!!.appleCollectionId)
        assertNull(budget.reserve(tag, "br", rows, emptySet()))
        now += 6L * 60 * 60 * 1000
        assertEquals(1L, budget.reserve(tag, "br", rows, emptySet())!!.appleCollectionId)
    }

    @Test fun globalBudgetLimitsDiscoveryAcrossDifferentGenres() {
        val budget = ItunesGenreIdentityProbeBudget { 0L }
        repeat(12) { index ->
            val genre = "Genre ${index + 1}"
            val nativeTag = "itunes-native:${genre.lowercase()}"
            val row = album(index.toLong() + 1).copy(genre = genre)
            assertNotNull(budget.reserve(nativeTag, "br", listOf(row), emptySet()))
        }
        assertNull(budget.reserve(tag, "br", listOf(album(99)), emptySet()))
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
