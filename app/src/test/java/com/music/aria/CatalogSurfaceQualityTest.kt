package com.music.aria

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import org.junit.Assert.*
import org.junit.Test

class CatalogSurfaceQualityTest {
    private fun card(kind: String, id: Int, credit: String = "Artist $id") =
        ShelfItem("Title $id", credit, null, null, "$kind:$id")
    private fun classify(card: ShelfItem): CatalogQualityKind? = when (card.browseId?.substringBefore(':')) {
        "song" -> CatalogQualityKind.SONG
        "album" -> CatalogQualityKind.ALBUM
        "artist" -> CatalogQualityKind.ARTIST
        "playlist" -> CatalogQualityKind.PLAYLIST
        else -> null
    }
    @Test fun repeatedCardsAndSectionsCannotSatisfyRichnessTarget() {
        val songs = HomeShelf("Songs", (1..6).map { card("song",it,"One artist") },
            catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS)
        val albums = HomeShelf("Albums",(1..12).map { card("album",it) },
            catalogRole = CatalogShelfRole.GENRE_STYLE_ALBUMS)
        val release = HomeShelf("Translated release rail",albums.items.take(4),
            catalogRole = CatalogShelfRole.GENRE_RELEASES)
        val artists = HomeShelf("Artists",(1..8).map { card("artist",it) },
            catalogRole = CatalogShelfRole.GENRE_STYLE_ARTISTS)
        val metrics = measureCatalogSurface(listOf(songs,songs.copy(title="Other"),
            albums,release,artists,HomeShelf("Navigation",listOf(card("genre",1)))),::classify)
        assertEquals(6,metrics.songs)
        assertEquals(12,metrics.albums)
        assertEquals(4,metrics.releases)
        assertEquals(8,metrics.artists)
        assertEquals(4,metrics.sections)
        assertEquals(10,metrics.repeatedPlacements)
        assertEquals(1,metrics.unidentifiedPlacements)
        assertEquals(1,metrics.distinctSongCredits)
        assertEquals(6,metrics.maxSongsPerDisplayCredit)
        assertFalse(metrics.meetsStyleTarget)
        val additional = songs.copy(items=(7..12).map { card("song",it) })
        assertTrue(measureCatalogSurface(listOf(songs,additional,albums,release,artists),::classify).meetsStyleTarget)
    }

    @Test fun albumCountDoesNotTurnUnclassifiedOrFutureModulesIntoReleases() {
        val card = card("album",1)
        val shelves = listOf(
            HomeShelf("Lançamentos",listOf(card)),
            HomeShelf("Coming soon",listOf(card),catalogRole=CatalogShelfRole.GENRE_COMING_SOON),
            HomeShelf("Invalid",listOf(card.copy(videoId="legacy"), card.copy(title=" "))),
        )
        val metrics = measureCatalogSurface(shelves,::classify)
        assertEquals(1,metrics.albums)
        assertEquals(0,metrics.releases)
        assertEquals(2,metrics.unidentifiedPlacements)
    }
}
