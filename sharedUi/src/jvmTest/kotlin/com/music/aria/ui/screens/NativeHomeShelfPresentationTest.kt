package com.music.aria.ui.screens

import androidx.compose.ui.unit.dp
import com.music.aria.ui.components.HERO_CARD_RATIO
import com.music.aria.ui.components.NativeMediaCardMetrics
import com.music.aria.ui.components.heroCardWidth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NativeHomeShelfPresentationTest {
    @Test fun chartCardsUseProviderAndTerritoryIdentityNotHeadings() {
        assertEquals(CatalogChartTile("br", false), catalogChartTile("catalog:CHART:itunes:br"))
        assertEquals(CatalogChartTile("jp", true), catalogChartTile("catalog:ALBUM_CHART:apple_music_web:jp"))
        assertNull(catalogChartTile("catalog:CHART:unknown:br"))
        assertNull(catalogChartTile("catalog:CHART:itunes:xx"))
        assertNull(catalogChartTile("catalog:CHART:itunes:br/extra"))
    }

    @Test fun expansionResolvesLiveModuleWithoutCopyingOrReorderingCards() {
        val role = com.music.aria.data.model.CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS
        val cards = (1..6).map {
            com.music.aria.data.model.ShelfItem("Album $it", "Artist", null, null, "itunes:br:album:$it")
        }
        val shelf = com.music.aria.data.model.HomeShelf("Essentials", cards, catalogRole = role)
        val key = requireNotNull(catalogShelfExpansionKey(listOf(shelf), shelf))
        val updated = shelf.copy(items = cards.reversed())
        assertEquals(updated, resolveCatalogShelfExpansion(listOf(updated), key))
        assertNull(resolveCatalogShelfExpansion(emptyList(), key))
        assertNull(resolveCatalogShelfExpansion(listOf(shelf, updated), key))
        assertNull(catalogShelfExpansionKey(listOf(shelf, updated), shelf))
        assertNull(catalogShelfExpansionKey(listOf(shelf.copy(items = cards.take(4))), shelf.copy(items = cards.take(4))))
    }

    @Test fun smallShelfOnlyExpandsWhenItsContinuationIsAvailable() {
        val role = com.music.aria.data.model.CatalogShelfRole.GENRE_RELEASES
        val cards = (1..3).map {
            com.music.aria.data.model.ShelfItem("Album $it", "Artist", null, null, "apple_music_web:br:album:$it")
        }
        val shelf = com.music.aria.data.model.HomeShelf("Releases", cards, catalogRole = role)
        assertNull(catalogShelfExpansionKey(listOf(shelf), shelf))
        val key = requireNotNull(catalogShelfExpansionKey(listOf(shelf), shelf, canContinue = true))
        assertEquals(shelf, resolveCatalogShelfExpansion(listOf(shelf), key))
        val updated = shelf.copy(items = cards + cards.first().copy(browseId = "apple_music_web:br:album:4"))
        assertEquals(updated, resolveCatalogShelfExpansion(listOf(updated), key))
        assertNull(catalogShelfExpansionKey(listOf(shelf, updated), shelf, canContinue = true))
        val empty = shelf.copy(items = emptyList())
        assertNull(catalogShelfExpansionKey(listOf(empty), empty, canContinue = true))
    }

    @Test fun expansionFollowsNativeDestinationAcrossHeadingUpdatesButNeverAmbiguousEvidence() {
        val role = com.music.aria.data.model.CatalogShelfRole.GENRE_STYLE_ALBUMS
        val cards = (1..6).map {
            com.music.aria.data.model.ShelfItem("Album $it", "Artist", null, null, "apple_music_web:br:album:$it")
        }
        val shelf = com.music.aria.data.model.HomeShelf("Albums", cards, catalogRole = role)
            .copy(moreBrowseId = "native:room", moreParams = "exact", subtitle = "Evidence")
        val key = requireNotNull(catalogShelfExpansionKey(listOf(shelf), shelf))
        val translated = shelf.copy(title = "Álbuns")
        assertEquals(translated, resolveCatalogShelfExpansion(listOf(translated), key))
        assertNull(resolveCatalogShelfExpansion(listOf(shelf, translated), key))
        assertNull(catalogShelfExpansionKey(listOf(shelf, translated), shelf))
        assertNull(resolveCatalogShelfExpansion(listOf(translated.copy(subtitle = "Other")), key))
        assertNull(resolveCatalogShelfExpansion(listOf(translated.copy(moreParams = "other")), key))
        assertNull(resolveCatalogShelfExpansion(listOf(translated.copy(moreBrowseId = "native:other")), key))
        val anonymous = shelf.copy(moreBrowseId = null)
        val anonymousKey = requireNotNull(catalogShelfExpansionKey(listOf(anonymous), anonymous))
        assertNull(resolveCatalogShelfExpansion(listOf(anonymous.copy(title = "Álbuns")), anonymousKey))
    }

    @Test fun longCountryAndContinuationShelvesCanExpand() {
        val cards = (1..8).map {
            com.music.aria.data.model.ShelfItem("Item $it", "", null, null, "itunes:br:album:$it")
        }
        for (role in listOf(com.music.aria.data.model.CatalogShelfRole.HOME_COUNTRY_CHARTS,
            com.music.aria.data.model.CatalogShelfRole.HOME_CONTINUATION,
            com.music.aria.data.model.CatalogShelfRole.HOME_OTHER_RELEASES)) {
            val shelf = com.music.aria.data.model.HomeShelf("Shelf", cards, catalogRole = role)
            assertEquals(shelf, resolveCatalogShelfExpansion(listOf(shelf),
                requireNotNull(catalogShelfExpansionKey(listOf(shelf), shelf))))
        }
    }

    @Test fun typedEditorialRolesChooseDifferentLayouts() {
        assertEquals(CatalogShelfLayout.STANDARD, catalogShelfLayout(null, 12))
        assertEquals(CatalogShelfLayout.TRACK_COLUMNS, catalogShelfLayout(com.music.aria.data.model.CatalogShelfRole.GENRE_POPULAR_SONGS, 12))
        assertEquals(CatalogShelfLayout.ESSENTIAL_LIST, catalogShelfLayout(com.music.aria.data.model.CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS, 5))
        assertEquals(CatalogShelfLayout.STANDARD, catalogShelfLayout(com.music.aria.data.model.CatalogShelfRole.GENRE_ALBUMS, 5))
        assertEquals(CatalogShelfLayout.PLAYLIST_COLUMNS, catalogShelfLayout(com.music.aria.data.model.CatalogShelfRole.HOME_UPDATED_PLAYLISTS, 6))
        assertEquals(CatalogShelfLayout.STANDARD, catalogShelfLayout(com.music.aria.data.model.CatalogShelfRole.HOME_UPDATED_PLAYLISTS, 2))
    }

    @Test fun weeklyReleasesAndLongFormatRailsUseDistinctSharedLayouts() {
        val weekly = com.music.aria.data.model.CatalogShelfRole.HOME_NEW_THIS_WEEK
        assertEquals(CatalogShelfLayout.FEATURED_RELEASES, catalogShelfLayout(weekly, 6))
        assertEquals(CatalogShelfLayout.STANDARD, catalogShelfLayout(weekly, 2))
        org.junit.Assert.assertFalse(catalogExpansionUsesList(weekly, 6))
        for (role in listOf(
            com.music.aria.data.model.CatalogShelfRole.HOME_SINGLES_EPS,
            com.music.aria.data.model.CatalogShelfRole.GENRE_SINGLES_EPS,
            com.music.aria.data.model.CatalogShelfRole.GENRE_LIVE_ALBUMS,
        )) {
            assertEquals(CatalogShelfLayout.ESSENTIAL_LIST, catalogShelfLayout(role, 6))
            assertEquals(CatalogShelfLayout.STANDARD, catalogShelfLayout(role, 2))
            org.junit.Assert.assertTrue(catalogExpansionUsesList(role, 6))
        }
    }

    @Test fun compactTrackRowsKeepSmallNativeArtworkWithoutRelaxingLargeCardPolicy() {
        val small = "https://is1-ssl.mzstatic.com/image/100x100bb.jpg"
        assertEquals(small, editorialTrackArtworkModel("itunes:br:track:1", small))
        assertNull(nativeShelfArtworkModel("itunes:br:track:1", small))
        assertEquals(small, editorialTrackArtworkModel("apple_music_web:br:song:1", small))
        assertNull(editorialTrackArtworkModel("apple_music_web:br:song:1", "https://example.com/image.jpg"))
    }

    @Test fun expandedEssentialAlbumsAndTracksRetainListPresentation() {
        org.junit.Assert.assertTrue(catalogExpansionUsesList(com.music.aria.data.model.CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS, 8))
        org.junit.Assert.assertTrue(catalogExpansionUsesList(com.music.aria.data.model.CatalogShelfRole.HOME_TRENDING_SONGS, 8))
        org.junit.Assert.assertFalse(catalogExpansionUsesList(com.music.aria.data.model.CatalogShelfRole.GENRE_ALBUMS, 8))
        org.junit.Assert.assertFalse(catalogExpansionUsesList(com.music.aria.data.model.CatalogShelfRole.HOME_UPDATED_PLAYLISTS, 8))
    }

    @Test fun shelfPagingRequiresActualScrollAndVisibleItemsNearTheEnd() {
        org.junit.Assert.assertFalse(catalogShelfNearEnd(0, -1, true))
        org.junit.Assert.assertFalse(catalogShelfNearEnd(2, -1, true))
        org.junit.Assert.assertFalse(catalogShelfNearEnd(10, 9, false))
        org.junit.Assert.assertFalse(catalogShelfNearEnd(10, 6, true))
        org.junit.Assert.assertTrue(catalogShelfNearEnd(10, 7, true))
        org.junit.Assert.assertTrue(catalogShelfNearEnd(2, 0, true))
    }

    @Test fun discoveryUsesWideReleasePanelsAndPlaylistSectionsUseTwoRows() {
        val home = com.music.aria.data.model.CatalogShelfRole.HOME_DISCOVERY
        val genre = com.music.aria.data.model.CatalogShelfRole.GENRE_DISCOVERY
        assertEquals(CatalogShelfLayout.VERTICAL_EDITORIAL, catalogShelfLayout(home, 6))
        assertEquals(CatalogShelfLayout.FEATURED_RELEASES, catalogShelfLayout(genre, 6))
        assertEquals(CatalogShelfLayout.STANDARD, catalogShelfLayout(genre, 0))
        assertEquals(295.2f, catalogFeaturedReleaseWidth(360.dp).value, 0.01f)
        assertEquals(360.dp, catalogFeaturedReleaseWidth(700.dp))
        for (role in listOf(com.music.aria.data.model.CatalogShelfRole.GENRE_PLAYLISTS,
            com.music.aria.data.model.CatalogShelfRole.GENRE_PUBLIC_PLAYLISTS,
            com.music.aria.data.model.CatalogShelfRole.GENRE_ARTIST_PLAYLISTS)) {
            assertEquals(CatalogShelfLayout.PLAYLIST_COLUMNS, catalogShelfLayout(role, 4))
            assertEquals(CatalogShelfLayout.STANDARD, catalogShelfLayout(role, 3))
        }
        org.junit.Assert.assertFalse(catalogExpansionUsesList(genre, 6))
    }

    @Test fun publicChartRolesAreDistinctAndExpandAsTrackLists() {
        val roles = listOf(
            com.music.aria.data.model.CatalogShelfRole.HOME_PUBLIC_WEEKLY_SONGS,
            com.music.aria.data.model.CatalogShelfRole.HOME_PUBLIC_CUMULATIVE_SONGS,
            com.music.aria.data.model.CatalogShelfRole.HOME_PUBLIC_SAMPLE_SONGS,
        )
        assertEquals(3, roles.map { it.moduleId }.distinct().size)
        for (role in roles) {
            assertEquals(CatalogShelfLayout.TRACK_COLUMNS, catalogShelfLayout(role, 12))
            org.junit.Assert.assertTrue(catalogExpansionUsesList(role, 12))
        }
    }

    @Test fun recordingArtworkRouteDoesNotReplaceTheOriginalCardIdentity() {
        val recording = "11111111-1111-4111-8111-111111111111"
        val edition = "22222222-2222-4222-8222-222222222222"
        val card = com.music.aria.data.model.ShelfItem("Song", "Artist", null, null,
            "catalog:RECORDING:$recording", recordingArtworkReleaseMbid = edition)
        assertEquals("catalog:RECORDING_ARTWORK:$recording:$edition", catalogShelfArtworkLookupRoute(card))
        assertEquals("catalog:RECORDING:$recording", card.browseId)
        assertEquals(card.browseId, catalogShelfArtworkLookupRoute(card.copy(recordingArtworkReleaseMbid = "invalid")))
        assertEquals("itunes:br:track:1", catalogShelfArtworkLookupRoute(card.copy(browseId = "itunes:br:track:1")))
    }

    @Test fun amsArtistsUsePortraitsNotAlbumGeometry() {
        org.junit.Assert.assertTrue(homeShelfUsesArtistPortrait("apple_music_web:br:artist:123"))
        org.junit.Assert.assertFalse(homeShelfUsesArtistPortrait("apple_music_web:br:album:123"))
        org.junit.Assert.assertFalse(homeShelfUsesArtistPortrait("apple_music_web:br:artist:0"))
        org.junit.Assert.assertFalse(homeShelfUsesArtistPortrait("apple_music_web:br:artist:123/extra"))
    }

    @Test fun recentCoversAreSquareWithCaptionsOutsideEvenWhenFirstOrAfterEditorial() {
        assertEquals(HomeShelfPresentation.RECENT_COVERS, homeShelfPresentation("Recents", 0, true))
        assertEquals(HomeShelfPresentation.RECENT_COVERS, homeShelfPresentation("Recents", 2, true))
        assertEquals(HomeShelfPresentation.RECENT_COVERS, homeShelfPresentation(" recents ", 1, false))
        assertEquals(1f, NativeMediaCardMetrics.recentCoverRatio, 0.00001f)
        assertEquals(NativeMediaCardMetrics.shelfWidth, NativeMediaCardMetrics.recentCoverWidth)
    }

    @Test fun leadingChartsCannotConsumeTheActualReleaseHero() {
        fun shelf(role: com.music.aria.data.model.CatalogShelfRole, id: String) =
            com.music.aria.data.model.HomeShelf("Section", listOf(
                com.music.aria.data.model.ShelfItem("Card", "", null, null, id)), catalogRole = role)
        val chart = shelf(com.music.aria.data.model.CatalogShelfRole.HOME_COUNTRY_CHARTS, "catalog:CHART:itunes:br")
        val artist = shelf(com.music.aria.data.model.CatalogShelfRole.HOME_MEMBER_ARTISTS, "apple_music_web:br:artist:2")
        val release = shelf(com.music.aria.data.model.CatalogShelfRole.HOME_RELEASES, "apple_music_web:br:album:3")
        assertEquals(2, catalogEditorialHeroIndex(listOf(chart, artist, release), true))
        assertNull(catalogEditorialHeroIndex(listOf(chart, artist), true))
        assertNull(catalogEditorialHeroIndex(listOf(chart, release), false))
        assertNull(catalogEditorialHeroIndex(listOf(chart.copy(title = "Recents"), release), true))
    }

    @Test fun onlyTheFirstNonRecentShelfCanBeEditorialHero() {
        assertEquals(HomeShelfPresentation.EDITORIAL_HERO, homeShelfPresentation("Lançamentos", 0, true))
        assertEquals(HomeShelfPresentation.SQUARE_SHELF, homeShelfPresentation("Lançamentos", 0, false))
        assertEquals(HomeShelfPresentation.SQUARE_SHELF, homeShelfPresentation("Escolha a dedo", 1, true))
    }

    @Test fun pendingAndEmptySectionsNeverOccupyEditorialLayout() {
        val item = com.music.aria.data.model.ShelfItem("Album", "Artist", null, null, "itunes:br:album:1")
        val first = com.music.aria.data.model.HomeShelf("Lançamentos", listOf(item))
        val pending = com.music.aria.data.model.HomeShelf("Playlists", emptyList())
        val last = com.music.aria.data.model.HomeShelf("Mais do catálogo", listOf(item))
        assertEquals(listOf(first, last), homeReadyEditorialShelves(listOf(first, pending, last)))
        assertEquals(listOf(first, pending.copy(items = listOf(item)), last),
            homeReadyEditorialShelves(listOf(first, pending.copy(items = listOf(item)), last)))
        assertEquals(emptyList<com.music.aria.data.model.HomeShelf>(), homeReadyEditorialShelves(listOf(pending)))
    }

    @Test fun editorialHeroIsTallAndLeavesTheNextCardVisible() {
        assertEquals(0.75f, HERO_CARD_RATIO, 0.00001f)
        assertEquals(223.2f, heroCardWidth(360.dp).value, 0.01f)
        assertEquals(320.dp, heroCardWidth(700.dp))
    }

    @Test fun discogsRecordingAttributionLinksTheExactEditionNotAnInventedTrackPage() {
        for (position in listOf("1", "24", "2-3", "8-24", "A1", "P24")) {
            assertEquals("https://www.discogs.com/release/123",
                discogsAttributionUrlFor("discogs:genre-recording:123:$position"))
        }
        assertEquals("https://www.discogs.com/artist/456", discogsAttributionUrlFor("discogs:artist:456"))
        assertEquals("https://www.discogs.com/release/123", discogsAttributionUrlFor("discogs:release:123"))
    }

    @Test fun discogsAttributionRejectsMalformedAndUnverifiedRoutes() {
        for (route in listOf(null, "", "discogs:master:123", "discogs:genre-recording:0:1",
            "discogs:genre-recording:0123:1", "discogs:genre-recording:123:25",
            "discogs:genre-recording:123:9-1", "discogs:genre-recording:123:Q1",
            "discogs:genre-recording:123:1.1", "discogs:genre-recording:123:1/other",
            "discogs:genre-recording:123:1?x=y", "discogs:release:123:1",
            "itunes:br:track:123", "https://www.discogs.com/release/123")) {
            assertNull(route, discogsAttributionUrlFor(route))
        }
    }
}
