package com.music.aria

import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.catalog.metadata.ItunesEditorialReleaseFormat
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.*
import com.music.aria.ui.screens.AppleEditorialSearchKind
import org.junit.Assert.*
import org.junit.Test

class AppleEditorialArtistMembershipTest {
    private fun album(id: Long, artist: Long, name: String) = ItunesEditorialRelease(
        appleScopedId="itunes:br:album:$id",appleCollectionId=id,storefront="br",
        title="Album $id",artistName=name,artistId=artist,releaseDate="2026-11-01",genre="Rock",
        format=ItunesEditorialReleaseFormat.ALBUM,artworkUrl=null,trackCount=8,tracks=emptyList(),
        musicBrainzReleaseGroupId=null,musicBrainzArtistId=null,musicBrainzRecordingIds=emptyMap(),
    )
    private fun visible(vararg ids: Long) = listOf(HomeShelf("Albums",ids.map {
        ShelfItem("Album $it","Artist",null,null,"itunes:br:album:$it")
    },catalogRole=CatalogShelfRole.GENRE_ALBUMS))

    @Test fun creditedArtistsAreExactNativeRoutesWithoutInventedArtworkOrNameJoins() {
        val rows=listOf(album(1,41,"Same name"),album(2,42,"Same name"),
            album(3,43,"Various Artists"),album(4,44,"Hidden"),
            album(5,45,"Conflicting"),album(6,45,"Different"))
        val shelf=appleEditorialMemberArtists(visible(1,2,3,5),rows,CatalogEditorialSurface.GENRE)!!
        assertEquals(CatalogShelfRole.GENRE_MEMBER_ARTISTS,shelf.catalogRole)
        assertEquals(listOf("itunes:br:artist:41","itunes:br:artist:42"),shelf.items.map { it.browseId })
        assertTrue(shelf.items.all { it.thumbnailUrl == null && it.videoId == null })
        val first=shelf.items.first()
        val row=appleEditorialMemberArtistRow(first,listOf(shelf))!!
        assertEquals(AppleEditorialSearchKind.ARTIST,row.kind)
        assertEquals(first.browseId,row.browseId)
        assertNull(appleEditorialMemberArtistRow(first,emptyList()))
        assertNull(appleEditorialMemberArtistRow(first.copy(title="Changed"),listOf(shelf)))
        assertNull(appleEditorialMemberArtistRow(first,listOf(shelf.copy(catalogRole=null))))
    }

    @Test fun onlyAdmittedItunesCanPublishCreditedArtistModuleInFinalProjection() {
        val rows=(1L..12L).map { album(it,100L+it,"Artist $it") }
        val apple=BuiltInProviderKeys.ITUNES
        val selected=projectCanonicalHomeEditorial(emptyList(),UiState.Success(rows),listOf(apple),
            false,"Releases","Discover","2026-12-07")
        val home=projectCanonicalHomeDisplay(emptyList(),selected,null,appleHomePool=rows,
            todayIsoDate="2026-12-07")
        assertTrue(home.single { it.catalogRole==CatalogShelfRole.HOME_MEMBER_ARTISTS }.items.size >= 8)
        val loading=projectCanonicalHomeDisplay(emptyList(),CatalogEditorialSelection(apple,UiState.Loading),
            null,appleHomePool=rows,todayIsoDate="2026-12-07")
        assertTrue(loading.none { it.catalogRole==CatalogShelfRole.HOME_MEMBER_ARTISTS })
        val genre=projectCanonicalGenreDisplay(tag="rock",genrePlaylists=emptyList(),
            playlistHeading="Playlists",appleByTag=mapOf("rock" to UiState.Success(rows)),
            musicBrainzRows=UiState.Loading,ordered=listOf(apple),releasesHeading="Releases",
            todayIsoDate="2026-12-07")
        assertEquals(apple,genre.editorialProvider)
        assertEquals(12,(genre.state as UiState.Success).data.single {
            it.catalogRole==CatalogShelfRole.GENRE_MEMBER_ARTISTS
        }.items.size)
    }
}
