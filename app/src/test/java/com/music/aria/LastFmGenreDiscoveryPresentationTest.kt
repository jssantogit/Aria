package com.music.aria.ui

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import org.junit.Assert.*
import org.junit.Test

class LastFmGenreDiscoveryPresentationTest {
    private fun candidate(n: Int, route: String = "itunes:br:track:$n") =
        GenreDiscoveryCard("11111111-1111-4111-8111-${n.toString().padStart(12,'0')}",
            ShelfItem("Song $n", "Artist", null, null, route))

    @Test fun popularityDuplicatesAreExcludedByRecordingAndNativeRoute() {
        val a = candidate(1)
        val b = candidate(2)
        val c = candidate(3)
        val popular = HomeShelf("Popular", listOf(b.card), catalogRole = CatalogShelfRole.GENRE_POPULAR_SONGS)
        val result = genreCommunityShelf(
            listOf(a, candidate(4, b.card.browseId!!), b, c, c),
            listOf(popular), setOf(a.recordingMbid),
        )!!
        assertEquals(listOf(c.card), result.items)
        assertEquals(CatalogShelfRole.GENRE_COMMUNITY_SONGS, result.catalogRole)
    }

    @Test fun preservesRankLimitsAndNativeShelfDoesNotRepeatExactly() {
        val rows = (1..15).map { candidate(it) }
        val section = genreCommunityShelf(rows, emptyList(), emptySet(), true)!!
        assertEquals(rows.take(12).map { it.card }, section.items)
        assertEquals("Descobertas dos álbuns", section.title)
        val native = HomeShelf("Style", section.items, catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS)
        assertNull(genreCommunityShelf(rows, listOf(native), emptySet()))
        assertNull(genreCommunityShelf(emptyList(), emptyList(), emptySet()))
    }
}
