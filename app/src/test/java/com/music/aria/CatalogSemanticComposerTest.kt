package com.music.aria

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test

class CatalogSemanticComposerTest {
    private fun card(n: Int, credit: String = "Artist $n") =
        ShelfItem("Release $n", credit, null, null, "itunes:br:album:$n")
    private fun shelf(role: CatalogShelfRole, title: String, vararg ids: Int) =
        HomeShelf(title, ids.map { card(it) }, catalogRole = role)

    @Test fun onlyVisibleModulesMayWinProviderSelection() {
        val apple = BuiltInProviderKeys.ITUNES
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val foreign = shelf(CatalogShelfRole.HOME_RELEASES, "Home", 1)
        val empty = shelf(CatalogShelfRole.GENRE_DISCOVERY, "Empty")
        val valid = shelf(CatalogShelfRole.GENRE_RELEASES, "Genre", 2)
        val selection = selectCatalogEditorial(listOf(apple, mb), mapOf(
            apple to UiState.Success(listOf(foreign, empty)),
            mb to UiState.Success(listOf(valid)),
        ), CatalogEditorialSurface.GENRE)
        assertEquals(mb, selection.provider)
        assertEquals(listOf(valid), (selection.state as UiState.Success).data)
        val pending = selectCatalogEditorial(listOf(apple, mb), mapOf(
            apple to UiState.Loading, mb to UiState.Success(listOf(valid)),
        ), CatalogEditorialSurface.GENRE)
        assertEquals(apple, pending.provider)
        assertEquals(UiState.Loading, pending.state)
    }

    @Test fun sameSemanticRoleMergesOnlyExactDestinationAndDeduplicatesRoutes() {
        val role = CatalogShelfRole.HOME_ALBUMS
        val first = shelf(role, "Álbuns", 1, 2).copy(moreBrowseId = "native:a")
        val second = shelf(role, "Albums", 2, 3).copy(moreBrowseId = "native:a")
        val other = shelf(role, "Another native room", 4).copy(moreBrowseId = "native:b")
        val result = composeCatalogEditorialModules(BuiltInProviderKeys.ITUNES,
            CatalogEditorialSurface.HOME, listOf(first, second, other))
        assertEquals(listOf(first.copy(items = listOf(card(1), card(2), card(3))), other), result)
    }

    @Test fun anonymousDiscoveryAndMoreCannotCloneExistingTypedModules() {
        val releases = shelf(CatalogShelfRole.GENRE_RELEASES, "Releases", 1, 2)
        val albums = shelf(CatalogShelfRole.GENRE_ALBUMS, "Albums", 1, 2, 3)
        val duplicate = shelf(CatalogShelfRole.GENRE_DISCOVERY, "Discover", 2, 1)
        val explicit = duplicate.copy(moreBrowseId = "native:discover")
        val more = shelf(CatalogShelfRole.GENRE_MORE, "More", 3, 4, 4)
        val result = composeCatalogEditorialModules(BuiltInProviderKeys.ITUNES,
            CatalogEditorialSurface.GENRE, listOf(releases, albums, duplicate, more))
        assertEquals(listOf(releases, albums, more.copy(items = listOf(card(4)))), result)
        val withDestination = composeCatalogEditorialModules(BuiltInProviderKeys.ITUNES,
            CatalogEditorialSurface.GENRE, listOf(releases, albums, explicit))
        assertTrue(explicit in withDestination)
    }

    @Test fun sparseLeadAdaptsToAvailableEvidenceWithoutChangingNativeCardRank() {
        val sparse = shelf(CatalogShelfRole.HOME_RELEASES, "Releases", 1)
        val rich = shelf(CatalogShelfRole.HOME_DISCOVERY, "Discover", 5, 3, 4, 2)
        val input = listOf(sparse, rich)
        assertEquals(listOf(rich, sparse), composeCatalogEditorialModules(
            BuiltInProviderKeys.ITUNES, CatalogEditorialSurface.HOME, input))
        assertEquals(input, composeCatalogEditorialModules(
            BuiltInProviderKeys.APPLE_MUSIC_WEB, CatalogEditorialSurface.HOME, input))
        val concentrated = rich.copy(items = rich.items.map { it.copy(subtitle = "One credit") })
        assertEquals(listOf(sparse, concentrated), composeCatalogEditorialModules(
            BuiltInProviderKeys.ITUNES, CatalogEditorialSurface.HOME, listOf(sparse, concentrated)))
    }

    @Test fun homeDispatchDoesNotBlockOnWrongSurfaceModules() {
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val apple = BuiltInProviderKeys.ITUNES
        val discogs = BuiltInProviderKeys.DISCOGS
        val wrong = UiState.Success(listOf(shelf(CatalogShelfRole.GENRE_RELEASES,"Wrong",1)))
        val valid = UiState.Success(listOf(shelf(CatalogShelfRole.HOME_RELEASES,"Home",1)))
        val order = listOf(discogs,ams,apple)
        assertTrue(shouldStartAppleHomeEditorial(order,false,emptyList(),"Lançamentos",wrong,wrong))
        assertFalse(shouldStartAppleHomeEditorial(order,false,emptyList(),"Lançamentos",valid,wrong))
        assertFalse(shouldStartAppleHomeEditorial(order,false,emptyList(),"Lançamentos",wrong,UiState.Loading))
    }

    @Test fun genreDispatchDoesNotBlockOnWrongSurfaceModules() {
        val discogs = BuiltInProviderKeys.DISCOGS
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val tag = "rock"
        val wrong = UiState.Success(listOf(shelf(CatalogShelfRole.HOME_RELEASES,"Wrong",1)))
        val valid = UiState.Success(listOf(shelf(CatalogShelfRole.GENRE_RELEASES,"Genre",1)))
        val order = listOf(discogs,mb)
        assertTrue(shouldDispatchCanonicalGenreSource(tag,mb,order,null,UiState.Loading,
            emptyMap(),mapOf(tag to wrong)))
        assertFalse(shouldDispatchCanonicalGenreSource(tag,mb,order,null,UiState.Loading,
            emptyMap(),mapOf(tag to valid)))
        assertFalse(shouldDispatchCanonicalGenreSource(tag,mb,order,null,UiState.Loading,
            emptyMap(),emptyMap()))
    }


    @Test fun namedAnonymousRoomsOfSameRoleStayIndependent() {
        val role = CatalogShelfRole.GENRE_STYLE_ALBUMS
        val first = shelf(role, "Indie essentials", 1, 2)
        val second = shelf(role, "Recent discoveries", 3, 4)
        val extra = shelf(role, "Indie essentials", 2, 5)
        assertEquals(listOf(first.copy(items = listOf(card(1), card(2), card(5))), second),
            composeCatalogEditorialModules(BuiltInProviderKeys.APPLE_MUSIC_WEB,
                CatalogEditorialSurface.GENRE, listOf(first, second, extra)))
    }

    @Test fun discoveryDuplicatingUnionOfTypedModulesIsRedundantButNovelAndUnknownRoutesSurvive() {
        val albums = shelf(CatalogShelfRole.HOME_ALBUMS, "Albums", 1, 2)
        val singles = shelf(CatalogShelfRole.HOME_SINGLES_EPS, "Singles", 3, 4)
        val duplicate = shelf(CatalogShelfRole.HOME_DISCOVERY, "Discover", 1, 3)
        val novel = duplicate.copy(title = "Other", items = listOf(card(1), card(5)))
        val unidentified = duplicate.copy(title = "Unknown", items = listOf(card(1).copy(browseId = null)))
        val legacy = HomeShelf("Legacy", listOf(card(9)))
        val legacyOverlap = duplicate.copy(title = "Legacy overlap", items = listOf(card(9)))
        assertEquals(listOf(albums, singles, novel, unidentified, legacy, legacyOverlap),
            composeCatalogEditorialModules(BuiltInProviderKeys.ITUNES, CatalogEditorialSurface.HOME,
                listOf(albums, singles, duplicate, novel, unidentified, legacy, legacyOverlap)))
    }

    @Test fun sparseLeadMayUseRichComplementWithoutMovingChartsOrOtherRooms() {
        val sparse = shelf(CatalogShelfRole.HOME_RELEASES, "Releases", 1)
        val chart = shelf(CatalogShelfRole.HOME_TRENDING_SONGS, "Chart", 9, 10)
        val another = shelf(CatalogShelfRole.HOME_RELEASES, "Other releases", 2)
        val rich = shelf(CatalogShelfRole.HOME_DISCOVERY, "Discover", 3, 4, 5, 6)
        val input = listOf(sparse, chart, another, rich)
        assertEquals(listOf(rich, chart, another, sparse), composeCatalogEditorialModules(
            BuiltInProviderKeys.ITUNES, CatalogEditorialSurface.HOME, input))
        assertEquals(input, composeCatalogEditorialModules(
            BuiltInProviderKeys.APPLE_MUSIC_WEB, CatalogEditorialSurface.HOME, input))
    }

    @Test fun amsGenreDeduplicatesPlaylistsAcrossPlaylistsAndYearHitsOnly() {
        fun playlist(id: String) = ShelfItem(id, "Apple Music", null, null,
            "apple_music_web:br:playlist:$id")
        val first = HomeShelf("Playlists", listOf(playlist("pl.first"), playlist("pl.shared")),
            catalogRole = CatalogShelfRole.GENRE_PLAYLISTS)
        val yearHits = HomeShelf("Sucessos por ano",
            listOf(playlist("pl.shared"), playlist("pl.year"), playlist("pl.year").copy(browseId = null)),
            catalogRole = CatalogShelfRole.GENRE_YEAR_HITS)
        val result = composeCatalogEditorialModules(BuiltInProviderKeys.APPLE_MUSIC_WEB,
            CatalogEditorialSurface.GENRE, listOf(first, yearHits))
        assertEquals(listOf(first, yearHits.copy(items = listOf(
            playlist("pl.year"), playlist("pl.year").copy(browseId = null),
        ))), result)
    }

    @Test fun amsGenreDeduplicatesLiveAlbumsAlreadyShownAsReleases() {
        val releaseA = card(1).copy(browseId = "apple_music_web:br:album:1")
        val releaseB = card(2).copy(browseId = "apple_music_web:br:album:2")
        val liveB = releaseB.copy(title = "Live edition")
        val liveC = card(3).copy(browseId = "apple_music_web:br:album:3")
        val releases = HomeShelf("Lançamentos", listOf(releaseA, releaseB),
            catalogRole = CatalogShelfRole.GENRE_RELEASES)
        val live = HomeShelf("Música ao vivo", listOf(liveB, liveC),
            catalogRole = CatalogShelfRole.GENRE_LIVE_ALBUMS)
        val result = composeCatalogEditorialModules(BuiltInProviderKeys.APPLE_MUSIC_WEB,
            CatalogEditorialSurface.GENRE, listOf(releases, live))
        assertEquals(listOf(releases, live.copy(items = listOf(liveC))), result)
    }

    @Test fun amsGenreKeepsOverlapsBetweenUnrelatedEvidenceRoles() {
        val shared = card(7).copy(browseId = "apple_music_web:br:album:7")
        val essentials = HomeShelf("Álbuns essenciais", listOf(shared),
            catalogRole = CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS)
        val style = HomeShelf("Álbuns do estilo", listOf(shared.copy(title = "Same identity")),
            catalogRole = CatalogShelfRole.GENRE_STYLE_ALBUMS)
        assertEquals(listOf(essentials, style), composeCatalogEditorialModules(
            BuiltInProviderKeys.APPLE_MUSIC_WEB, CatalogEditorialSurface.GENRE,
            listOf(essentials, style),
        ))
    }

    @Test fun fragmentedRoomsPreserveFirstCardMetadataAndEncounterOrderAtScale() {
        val role = CatalogShelfRole.GENRE_STYLE_ALBUMS
        val first = shelf(role, "First heading", 0, 1).copy(moreBrowseId = "native:a")
        val distinct = shelf(role, "Other room", 1000).copy(moreBrowseId = "native:b")
        val fragments = (1..200).map { index ->
            first.copy(title = "Translation $index", items = listOf(
                card(index).copy(subtitle = "Later metadata"),
                card(index + 1),
            ))
        }
        val result = composeCatalogEditorialModules(
            BuiltInProviderKeys.APPLE_MUSIC_WEB, CatalogEditorialSurface.GENRE,
            listOf(first, distinct) + fragments,
        )
        assertEquals(2, result.size)
        assertEquals(first.copy(items = (0..201).map { card(it) }), result.first())
        assertEquals(distinct, result.last())
    }

    @Test fun fragmentIndexKeepsExactParamsSubtitlesAndUnidentifiedCards() {
        val role = CatalogShelfRole.GENRE_STYLE_ALBUMS
        val unknown = card(8).copy(browseId = null)
        val blank = card(9).copy(browseId = "")
        val first = shelf(role, "Room", 1).copy(items = listOf(card(1), unknown, blank))
        val same = first.copy(items = listOf(card(1), card(2), unknown, blank))
        val params = same.copy(moreParams = "cursor")
        val subtitle = same.copy(subtitle = "Distinct editorial evidence")
        val blankDestination = same.copy(moreBrowseId = "")
        val legacy = HomeShelf("Legacy", listOf(card(3), card(3)))
        val expected = listOf(
            first.copy(items = listOf(card(1), unknown, blank, card(2), unknown, blank)),
            params, subtitle, blankDestination,
            legacy.copy(items = listOf(card(3))), legacy.copy(items = listOf(card(3))),
        )
        assertEquals(expected, composeCatalogEditorialModules(
            BuiltInProviderKeys.APPLE_MUSIC_WEB, CatalogEditorialSurface.GENRE,
            listOf(first, params, same, subtitle, blankDestination, legacy, legacy),
        ))
    }

    @Test fun finalGenreHierarchyKeepsNavigationLastAndSourceCardOrder() {
        val release = shelf(CatalogShelfRole.GENRE_RELEASES, "Lançamentos", 2, 1)
        val essential = shelf(CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS, "Essenciais", 3)
        val playlist = shelf(CatalogShelfRole.GENRE_PLAYLISTS, "Playlists", 4)
        val popular = shelf(CatalogShelfRole.GENRE_POPULAR_SONGS, "Músicas", 5)
        val artists = shelf(CatalogShelfRole.GENRE_FEATURED_ARTISTS, "Artistas", 6)
        val albums = shelf(CatalogShelfRole.GENRE_ALBUMS, "Álbuns", 7)
        val discovery = shelf(CatalogShelfRole.GENRE_COMMUNITY_SONGS, "Descobertas", 8)
        val more = shelf(CatalogShelfRole.GENRE_CONTINUATION, "Mais", 9)
        val relations = shelf(CatalogShelfRole.GENRE_RELATIONS, "Subgêneros", 10)
        val secondPlaylist = playlist.copy(title = "Outra seleção")
        val input = listOf(relations, artists, discovery, playlist, more, release,
            albums, secondPlaylist, popular, essential)
        assertEquals(listOf(release, essential, playlist, secondPlaylist, popular,
            artists, albums, discovery, more, relations), orderGenreEditorialShelves(input))
    }

}
