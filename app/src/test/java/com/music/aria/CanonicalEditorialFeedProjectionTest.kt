package com.music.aria

import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.CatalogEditorialSelection
import com.music.aria.ui.projectCanonicalHomeDisplay
import com.music.aria.ui.projectCanonicalHomeEditorial
import com.music.aria.ui.projectCanonicalHomeState
import com.music.aria.ui.projectCanonicalGenreState
import com.music.aria.ui.projectCanonicalGenreDisplay
import com.music.aria.ui.CanonicalGenreArtistSnapshot
import com.music.aria.ui.AmsEditorialPaging
import com.music.aria.ui.CanonicalHomePageSnapshot
import com.music.aria.ui.CanonicalGenrePageSnapshot
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalEditorialFeedProjectionTest {
    private val apple = BuiltInProviderKeys.ITUNES
    private val mb = BuiltInProviderKeys.MUSICBRAINZ

    @Test
    fun homeIncludesOnlyVerifiedOptionalCommunityAndPersonalShelves() {
        val empty = CatalogEditorialSelection(
            state = UiState.Success(emptyList()),
            provider = null,
        )
        val community = HomeShelf("Comunidade", listOf(
            ShelfItem("Música A", "Artista", null, null, "catalog:RECORDING:a"),
        ))
        val personal = HomeShelf("Para você", listOf(
            ShelfItem("Música B", "Artista", null, null, "catalog:RECORDING:b"),
        ))
        val result = projectCanonicalHomeDisplay(
            canonicalHomeShelves = emptyList(),
            selection = empty,
            publicPlaylistShelf = null,
            communityShelf = community,
            personalRecommendationShelf = personal,
        )
        assertEquals(listOf("Comunidade", "Para você", "Explore gêneros"),
            result.map { it.title })
        // A sparse Home gets genuine genre-navigation destinations, never
        // fabricated community rankings, releases, audio or artwork.
        val sparse = projectCanonicalHomeDisplay(
            emptyList(), empty, null,
            communityShelf = HomeShelf("Vazio", emptyList()),
        )
        assertEquals(listOf("Explore gêneros"), sparse.map { it.title })
        assertTrue(sparse.flatMap { it.items }.all {
            it.browseId.orEmpty().startsWith("catalog:GENRE:") &&
                it.videoId == null && it.thumbnailUrl == null
        })
    }

    @Test fun homeNeverPromotesGenericPublicPlaylistSearchResultsAsEditorialCuration() {
        val selected = CatalogEditorialSelection(
            state = UiState.Success(listOf(
                HomeShelf("Lançamentos", listOf(
                    ShelfItem("Verified Release", "Verified artist",
                        null, null, "discogs:release:222"),
                )),
            )),
            provider = BuiltInProviderKeys.DISCOGS,
        )
        val uncurated = HomeShelf("Playlists para descobrir", listOf(
            ShelfItem("Some Essentials", "Unknown public author", null,
                null, "catalog:PUBLIC_PLAYLIST:11111111-1111-4111-8111-111111111111"),
        ))
        val chart = HomeShelf("Chart oficial", listOf(
            ShelfItem("Chart Artist", "Source-owned rank", null,
                null, "itunes:br:album:101"),
        ))
        val result = projectCanonicalHomeDisplay(
            canonicalHomeShelves = emptyList(),
            selection = selected,
            publicPlaylistShelf = uncurated,
            countryChartShelf = chart,
        )
        assertTrue(result.any { it.title == "Lançamentos" })
        assertTrue(result.any { it.title == "Chart oficial" })
        assertTrue(result.none { it.title == "Playlists para descobrir" })
        assertTrue(result.flatMap { it.items }.none {
            it.browseId.orEmpty().startsWith("catalog:PUBLIC_PLAYLIST:")
        })
    }

    @Test fun playlistQualityGateDoesNotRemoveBrowseableGenrePlaylists() {
        val playlist = ListenBrainzPublicPlaylist(
            "11111111-1111-4111-8111-111111111111",
            "Rock playlist", "Community creator", null,
        )
        val state = projectCanonicalGenreState(
            tag = "rock", genrePlaylists = listOf(playlist),
            playlistHeading = "Playlists", appleByTag = emptyMap(),
            musicBrainzRows = UiState.Success(emptyList()),
            ordered = listOf(mb), releasesHeading = "Lançamentos",
        )
        val shelves = (state as UiState.Success).data
        assertTrue(shelves.any { it.title == "Playlists" })
        assertTrue(shelves.flatMap { it.items }.any {
            it.browseId == "catalog:PUBLIC_PLAYLIST:11111111-1111-4111-8111-111111111111"
        })
    }

    @Test fun homeProviderPriorityDoesNotReidentifyAnyProviderNativeAlbum() {
        val mixed = listOf(HomeShelf("Releases", listOf(
            ShelfItem("MusicBrainz Release", "Artist", null, null,
                "catalog:RELEASE_GROUP:11111111-1111-4111-8111-111111111111"),
            ShelfItem("Apple Release", "Artist", null, null, "itunes:br:album:55"),
        )))
        val picked = projectCanonicalHomeEditorial(
            mixed, UiState.Success(emptyList()), listOf(mb, apple),
            canonicalWorldwideLoading = false,
            releasesHeading = "Releases", discoveryHeading = "Discovery",
            todayIsoDate = "2026-11-17",
        )
        assertEquals(mb, picked.provider)
        assertEquals("catalog:RELEASE_GROUP:11111111-1111-4111-8111-111111111111",
            (picked.state as UiState.Success).data.single().items.single().browseId)
    }

    @Test fun homeWithLoadingPrimaryStillShowsLocalAssetsAndNoForeignCatalogCards() {
        val personal = HomeShelf("Recent", listOf(
            ShelfItem("Owned", "Artist", null, null, "local:track:1"),
        ))
        val chosen = CatalogEditorialSelection(mb, UiState.Loading)
        val result = projectCanonicalHomeDisplay(listOf(personal), chosen, null)
        // Loading editorial content does not block verified local assets.
        // A category-navigation rail is neither foreign-provider content nor audio.
        assertEquals(listOf("Explore gêneros", "Recent"), result.map { it.title })
        assertEquals(listOf("local:track:1"),
            result.filter { it.title == "Recent" }
                .flatMap { it.items }.map { it.browseId })
        assertTrue(result.flatMap { it.items }.all {
            it.browseId.orEmpty().startsWith("catalog:GENRE:") ||
                it.browseId.orEmpty().startsWith("local:")
        })
        assertTrue(projectCanonicalHomeState(result, chosen) is UiState.Success)
        assertEquals(UiState.Loading, projectCanonicalHomeState(emptyList(), chosen))
    }

    @Test fun emptyOrUnauthorizedEditorialProvidersCannotPromoteAppleCache() {
        val state = projectCanonicalHomeEditorial(
            emptyList(), UiState.Loading, emptyList(),
            canonicalWorldwideLoading = false,
            releasesHeading = "Releases", discoveryHeading = "Discovery",
            todayIsoDate = "2026-11-17",
        )
        assertEquals(null, state.provider)
        assertTrue((state.state as UiState.Success).data.isEmpty())
    }

    @Test fun musicBrainzPrimaryMissKeepsAppleFallbackLoadingWhileItIsRequested() {
        val selection = projectCanonicalHomeEditorial(
            canonicalHomeShelves = emptyList(),
            appleHomeReleases = UiState.Loading,
            catalogEditorialOrder = listOf(mb, apple),
            canonicalWorldwideLoading = false,
            releasesHeading = "Releases",
            discoveryHeading = "Discovery",
            todayIsoDate = "2026-11-17",
        )
        assertEquals(apple, selection.provider)
        assertEquals(UiState.Loading, selection.state)
    }

    @Test fun pendingMusicBrainzPrimaryCannotBeBypassedByAppleFallback() {
        val selection = projectCanonicalHomeEditorial(
            canonicalHomeShelves = emptyList(),
            appleHomeReleases = UiState.Loading,
            catalogEditorialOrder = listOf(mb, apple),
            canonicalWorldwideLoading = true,
            releasesHeading = "Releases",
            discoveryHeading = "Discovery",
            todayIsoDate = "2026-11-17",
        )
        assertEquals(mb, selection.provider)
        assertEquals(UiState.Loading, selection.state)
    }

    @Test fun discogsBeforeAppleKeepsAppleLoadingOnlyAfterDiscogsMiss() {
        val discogs = BuiltInProviderKeys.DISCOGS
        val order = listOf(discogs, apple, mb)
        fun select(discogsState: UiState<List<HomeShelf>>) = projectCanonicalHomeEditorial(
            canonicalHomeShelves = emptyList(),
            appleHomeReleases = UiState.Loading,
            catalogEditorialOrder = order,
            canonicalWorldwideLoading = false,
            releasesHeading = "Lançamentos",
            discoveryHeading = "Descobrir",
            todayIsoDate = "2026-11-22",
            discogsEditorial = discogsState,
        )
        val primaryPending = select(UiState.Loading)
        assertEquals(discogs, primaryPending.provider)
        assertEquals(UiState.Loading, primaryPending.state)
        val primaryMissed = select(UiState.Error("source unavailable"))
        assertEquals(apple, primaryMissed.provider)
        assertEquals(UiState.Loading, primaryMissed.state)
        val completedEmpty = select(UiState.Success(emptyList()))
        assertEquals(apple, completedEmpty.provider)
        assertEquals(UiState.Loading, completedEmpty.state)
        val release = HomeShelf("Álbuns", listOf(
            ShelfItem("Verified Discogs album", "Artist", null, null,
                "discogs:release:42"),
        ))
        val primarySucceeded = select(UiState.Success(listOf(release)))
        assertEquals(discogs, primarySucceeded.provider)
        assertEquals(listOf(release), (primarySucceeded.state as UiState.Success).data)
    }

    @Test fun discogsMiddleHoldsApplePendingUntilItSettles() {
        val discogs = BuiltInProviderKeys.DISCOGS
        fun select(state: UiState<List<HomeShelf>>) = projectCanonicalHomeEditorial(
            canonicalHomeShelves = emptyList(),
            appleHomeReleases = UiState.Loading,
            catalogEditorialOrder = listOf(mb, discogs, apple),
            canonicalWorldwideLoading = false,
            releasesHeading = "Lançamentos",
            discoveryHeading = "Descobrir",
            todayIsoDate = "2026-11-22",
            discogsEditorial = state,
        )
        assertEquals(discogs, select(UiState.Loading).provider)
        val eligibleApple = select(UiState.Error("empty catalog"))
        assertEquals(apple, eligibleApple.provider)
        assertEquals(UiState.Loading, eligibleApple.state)
    }

    @Test fun musicBrainzHomePublishesFullEvidenceBackedShelves() {
        val rows = (1..20).map { index ->
            CanonicalCatalogSearchRow(
                musicBrainzId = "%08d-1111-4111-8111-111111111111".format(index),
                kind = CanonicalSearchKind.RELEASE_GROUP,
                title = "Verified $index", subtitle = "Artist $index",
                releaseDate = "2026-11-%02d".format((index % 18) + 1),
                releaseKind = if (index % 4 == 0) "Single" else "Album",
            )
        }
        val hero = HomeShelf("Lançamentos", rows.take(8).map { row ->
            ShelfItem(row.title, row.subtitle.orEmpty(), null, null,
                "catalog:RELEASE_GROUP:${row.musicBrainzId}")
        })
        val selection = projectCanonicalHomeEditorial(
            canonicalHomeShelves = listOf(hero),
            appleHomeReleases = UiState.Success(emptyList()),
            catalogEditorialOrder = listOf(mb),
            canonicalWorldwideLoading = false,
            releasesHeading = "Lançamentos",
            discoveryHeading = "Descobrir",
            todayIsoDate = "2026-11-22",
            musicBrainzRows = rows,
        )
        assertEquals(mb, selection.provider)
        val shelves = (selection.state as UiState.Success).data
        assertTrue(shelves.size >= 4)
        assertTrue(shelves.any { it.title == "Álbuns" })
        assertTrue(shelves.any { it.title == "Singles e EPs" })
        assertTrue(shelves.any { it.title == "Para descobrir" })
        val ids = shelves.flatMap { it.items }.mapNotNull { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(ids.all { it.startsWith("catalog:RELEASE_GROUP:") })
    }


    @Test fun canonicalHomeDispatchNeverPublishesMalformedDirectMusicBrainzDates() {
        val verified = (1..6).map { index ->
            CanonicalCatalogSearchRow(
                musicBrainzId = "60000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                kind = CanonicalSearchKind.RELEASE_GROUP,
                title = "Verified work ${index}", subtitle = "Verified artist",
                releaseDate = "2026-11-01", releaseKind = "Album",
            )
        }
        val malformed = verified.first().copy(
            musicBrainzId = "60000000-0000-4000-8000-000000000999",
            title = "Invalid calendar", releaseDate = "2025-99",
        )
        val hero = HomeShelf("Lançamentos", verified.take(2).map { row ->
            ShelfItem(row.title, row.subtitle.orEmpty(), null, null,
                "catalog:RELEASE_GROUP:${row.musicBrainzId}")
        })
        val selected = projectCanonicalHomeEditorial(
            canonicalHomeShelves = listOf(hero),
            appleHomeReleases = UiState.Success(emptyList()),
            catalogEditorialOrder = listOf(mb),
            canonicalWorldwideLoading = false,
            releasesHeading = "Lançamentos", discoveryHeading = "Descobrir",
            todayIsoDate = "2026-11-23",
            musicBrainzRows = verified + malformed,
        )
        assertEquals(mb, selected.provider)
        val shelves = (selected.state as UiState.Success).data
        assertTrue(shelves.isNotEmpty())
        assertTrue(shelves.flatMap { it.items }.none {
            it.title == "Invalid calendar" ||
                it.browseId == "catalog:RELEASE_GROUP:${malformed.musicBrainzId}"
        })
    }

    @Test fun editionOnlyMusicBrainzBatchMustNotEraseExistingNativeReleaseShelf() {
        // Full public composition accepts groups only. A page of exact
        // MusicBrainz editions cannot be miscounted as five public groups.
        val editions = (1..8).map { index ->
            CanonicalCatalogSearchRow(
                musicBrainzId = "%08d-1111-4111-8111-111111111111".format(index),
                kind = CanonicalSearchKind.RELEASE,
                title = "Edition $index", subtitle = "Verified artist",
                releaseDate = "2026-11-01", releaseKind = "Album",
            )
        }
        val original = HomeShelf("Lançamentos", editions.map { row ->
            ShelfItem(row.title, row.subtitle.orEmpty(), null, null,
                "catalog:RELEASE:${row.musicBrainzId}")
        })
        val selection = projectCanonicalHomeEditorial(
            canonicalHomeShelves = listOf(original),
            appleHomeReleases = UiState.Success(emptyList()),
            catalogEditorialOrder = listOf(mb),
            canonicalWorldwideLoading = false,
            releasesHeading = "Lançamentos",
            discoveryHeading = "Descobrir",
            todayIsoDate = "2026-11-22",
            musicBrainzRows = editions,
        )
        assertEquals(mb, selection.provider)
        val visible = (selection.state as UiState.Success).data
        assertEquals(listOf("Lançamentos"), visible.map { it.title })
        assertEquals(original.items.map { it.browseId },
            visible.single().items.map { it.browseId })
        assertTrue(visible.single().items.all { it.videoId == null })
    }

    @Test fun editionVolumeMustNotOverrideSparseGroupHomeComposition() {
        val groups = (1..2).map { index ->
            CanonicalCatalogSearchRow(
                musicBrainzId = "%08d-2222-4222-8222-222222222222".format(index),
                kind = CanonicalSearchKind.RELEASE_GROUP,
                title = "Group $index", subtitle = "Verified artist",
                releaseDate = "2026-11-02", releaseKind = "Album",
            )
        }
        val editions = (1..8).map { index ->
            CanonicalCatalogSearchRow(
                musicBrainzId = "%08d-3333-4333-8333-333333333333".format(index),
                kind = CanonicalSearchKind.RELEASE,
                title = "Edition $index", subtitle = "Verified artist",
                releaseDate = "2026-11-01", releaseKind = "Album",
            )
        }
        val hero = HomeShelf("Lançamentos", groups.map { row ->
            ShelfItem(row.title, row.subtitle.orEmpty(), null, null,
                "catalog:RELEASE_GROUP:${row.musicBrainzId}")
        })
        val result = projectCanonicalHomeEditorial(
            canonicalHomeShelves = listOf(hero),
            appleHomeReleases = UiState.Success(emptyList()),
            catalogEditorialOrder = listOf(mb),
            canonicalWorldwideLoading = false,
            releasesHeading = "Lançamentos",
            discoveryHeading = "Descobrir",
            todayIsoDate = "2026-11-22",
            musicBrainzRows = editions + groups,
        )
        assertEquals(mb, result.provider)
        val visible = (result.state as UiState.Success).data
        assertEquals(listOf("Lançamentos"), visible.map { it.title })
        assertEquals(hero.items.map { it.browseId },
            visible.single().items.map { it.browseId })
    }

    @Test fun musicBrainzGenreKeepsMultiShelfMusicBrainzEvidence() {
        val rows = (1..30).map { index ->
            CanonicalCatalogSearchRow(
                musicBrainzId = "%08d-2222-4222-8222-222222222222".format(index),
                kind = CanonicalSearchKind.RELEASE_GROUP,
                title = "K-pop verified $index", subtitle = "Artist $index",
                releaseDate = "2026-11-%02d".format((index % 19) + 1),
                releaseKind = if (index % 3 == 0) "Single" else "Album",
            )
        }
        val state = projectCanonicalGenreState(
            tag = "k-pop", genrePlaylists = emptyList(),
            playlistHeading = "Playlists", appleByTag = emptyMap(),
            musicBrainzRows = UiState.Success(rows), ordered = listOf(mb),
            releasesHeading = "Lançamentos", musicBrainzResultTag = "k-pop",
            todayIsoDate = "2026-11-22",
        )
        val shelves = (state as UiState.Success).data
        assertTrue(shelves.size >= 4)
        assertTrue(shelves.any { it.title == "Álbuns" })
        assertTrue(shelves.any { it.title == "Singles e EPs" })
        val ids = shelves.flatMap { it.items }.mapNotNull { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(ids.all { it.startsWith("catalog:RELEASE_GROUP:") })
    }

    @Test fun emptyAmsStyleCanUseAuthorizedMusicBrainzWithoutReidentification() {
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val rows = (1..8).map { index ->
            CanonicalCatalogSearchRow(
                musicBrainzId = "%08d-2222-4222-8222-222222222222".format(index),
                kind = CanonicalSearchKind.RELEASE_GROUP,
                title = "Verified release $index",subtitle = "Artist $index",
                releaseDate = "2026-11-01",releaseKind = "Album")
        }
        for (tag in listOf("art pop","boom bap","ambient techno","drone")) {
            fun project(order: List<com.music.aria.data.providers.ProviderKey>, resultTag: String = tag) =
                projectCanonicalGenreState(tag=tag,genrePlaylists=emptyList(),
                    playlistHeading="Playlists",appleByTag=emptyMap(),
                    musicBrainzRows=UiState.Success(rows),ordered=order,
                    releasesHeading="Lançamentos",musicBrainzResultTag=resultTag,
                    todayIsoDate="2026-11-27",
                    amsByTag=mapOf(tag to UiState.Success(emptyList())))
            val fallback = project(listOf(ams,mb)) as UiState.Success
            val cards = fallback.data.flatMap { it.items }
            assertTrue(cards.isNotEmpty())
            assertTrue(cards.all { it.browseId.orEmpty().startsWith("catalog:RELEASE_GROUP:") && it.videoId == null })
            val blocked = project(listOf(ams))
            assertTrue(blocked !is UiState.Success || blocked.data.isEmpty())
            assertEquals(UiState.Loading,project(listOf(ams,mb),"rock"))
        }
    }

    @Test fun switchingGenreNeverDisplaysPreviousMusicBrainzTagResults() {
        val previousRows = UiState.Success(listOf(CanonicalCatalogSearchRow(
            musicBrainzId = "11111111-1111-4111-8111-111111111111",
            kind = CanonicalSearchKind.RELEASE_GROUP,
            title = "Old rock release", subtitle = "Previous artist",
            releaseKind = "Album",
        )))
        val state = projectCanonicalGenreState(
            tag = "jazz",
            genrePlaylists = emptyList(),
            playlistHeading = "Playlists",
            appleByTag = emptyMap(),
            musicBrainzRows = previousRows,
            ordered = listOf(mb),
            releasesHeading = "Releases",
            musicBrainzResultTag = "rock",
        )
        assertEquals(UiState.Loading, state)
    }

    @Test fun missingGenreKeepsOldEmptyPageAndPendingWinnerKeepsLoading() {
        val nullTag = projectCanonicalGenreState(
            tag = null, genrePlaylists = emptyList(), playlistHeading = "Playlists",
            appleByTag = emptyMap(), musicBrainzRows = UiState.Loading,
            ordered = listOf(apple, mb), releasesHeading = "Releases",
        )
        assertTrue((nullTag as UiState.Success).data.isEmpty())
        val pending = projectCanonicalGenreState(
            tag = "k-pop", genrePlaylists = emptyList(), playlistHeading = "Playlists",
            appleByTag = emptyMap(), musicBrainzRows = UiState.Success(emptyList()),
            ordered = listOf(apple, mb), releasesHeading = "Releases",
        )
        assertEquals(UiState.Loading, pending)
    }

    @Test fun genrePagingOwnerComesFromSelectionNotTranslatedHeadingOrSupplement() {
        val discogs = BuiltInProviderKeys.DISCOGS
        val source = HomeShelf("Translated editorial room", listOf(
            ShelfItem("Album", "Artist", null, null, "discogs:release:111"),
        ), catalogRole = CatalogShelfRole.GENRE_ALBUMS)
        val artist = CanonicalCatalogSearchRow(
            musicBrainzId = "11111111-1111-4111-8111-111111111111",
            kind = CanonicalSearchKind.ARTIST, title = "MusicBrainz member", subtitle = null,
        )
        fun project(order: List<com.music.aria.data.providers.ProviderKey>, input: UiState<List<HomeShelf>>) =
            projectCanonicalGenreDisplay(
                tag = "rock", genrePlaylists = emptyList(), playlistHeading = "Playlists",
                appleByTag = emptyMap(), musicBrainzRows = UiState.Loading, ordered = order,
                releasesHeading = "Releases", discogsByTag = mapOf("rock" to input),
                genreArtists = CanonicalGenreArtistSnapshot("rock", listOf(artist)),
            )
        val selected = project(listOf(discogs, mb), UiState.Success(listOf(source)))
        assertEquals(discogs, selected.editorialProvider)
        assertTrue((selected.state as UiState.Success).data.any {
            it.catalogRole == CatalogShelfRole.GENRE_MEMBER_ARTISTS
        })
        val pending = project(listOf(discogs, mb), UiState.Loading)
        assertEquals(null, pending.editorialProvider)
        assertTrue(pending.state is UiState.Success) // only the independent artist rail
        val revoked = project(listOf(mb), UiState.Success(listOf(source)))
        assertEquals(null, revoked.editorialProvider)
        assertTrue((revoked.state as UiState.Success).data.none { it == source })
    }

    @Test fun pendingOrEmptyHomeSelectionCannotPublishRetainedPagination() {
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val oldCard = ShelfItem("Old", "Artist", null, null, "apple_music_web:br:album:999")
        val oldPaging = AmsEditorialPaging(additional=listOf(oldCard),
            additionalByHeading=mapOf("Lançamentos recentes" to listOf(oldCard)))
        for (state in listOf(UiState.Loading, UiState.Success(emptyList<HomeShelf>()), UiState.Error("Unavailable"))) {
            val selected = CatalogEditorialSelection(ams,state)
            assertEquals(null,selected.admittedProvider)
            val result = projectCanonicalHomeDisplay(emptyList(),selected,null,amsPaging=oldPaging)
            assertTrue(result.flatMap { it.items }.none { it == oldCard })
        }
        val landing = HomeShelf("Lançamentos recentes",listOf(oldCard.copy(browseId="apple_music_web:br:album:1")),
            catalogRole=CatalogShelfRole.HOME_RELEASES)
        val selected = CatalogEditorialSelection(ams,UiState.Success(listOf(landing)))
        assertEquals(ams,selected.admittedProvider)
        assertTrue(projectCanonicalHomeDisplay(emptyList(),selected,null,amsPaging=oldPaging)
            .flatMap { it.items }.contains(oldCard))
    }

    @Test fun pendingGenreCannotRecreateOldNativeModulesFromRetainedCursor() {
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val tag = "death metal"
        val stale = ShelfItem("Old", "Artist", null, null, "apple_music_web:br:album:999")
        val oldPaging = AmsEditorialPaging(additional=listOf(stale),
            additionalByHeading=mapOf("Lançamentos" to listOf(stale)))
        val result = projectCanonicalGenreDisplay(
            tag=tag,genrePlaylists=emptyList(),playlistHeading="Playlists",
            appleByTag=emptyMap(),musicBrainzRows=UiState.Loading,ordered=listOf(ams),
            releasesHeading="Lançamentos",amsByTag=mapOf(tag to UiState.Loading),
            amsPagingByTag=mapOf(tag to oldPaging),
        )
        assertEquals(null,result.editorialProvider)
        assertEquals(UiState.Loading,result.state)
    }

    @Test fun pendingMusicBrainzCannotExposeEarlierHomeOrGenreReleasePages() {
        val row = CanonicalCatalogSearchRow("11111111-1111-4111-8111-111111111111",
            CanonicalSearchKind.RELEASE_GROUP,"Old release","Artist",releaseKind="Album")
        val oldHome = CanonicalHomePageSnapshot(todayIsoDate="2026-12-07",rows=listOf(row))
        val oldGenre = CanonicalGenrePageSnapshot(tag="rock",rows=listOf(row))
        val home = projectCanonicalHomeDisplay(emptyList(),CatalogEditorialSelection(mb,UiState.Loading),
            null,musicBrainzPaging=oldHome)
        assertTrue(home.flatMap { it.items }.none { it.browseId?.contains(row.musicBrainzId) == true })
        val genre = projectCanonicalGenreDisplay(tag="rock",genrePlaylists=emptyList(),playlistHeading="Playlists",
            appleByTag=emptyMap(),musicBrainzRows=UiState.Loading,ordered=listOf(mb),
            releasesHeading="Lançamentos",musicBrainzPaging=oldGenre)
        assertEquals(UiState.Loading,genre.state)
        assertEquals(null,genre.editorialProvider)
    }

    @Test fun optionalCommunityAndLocalModulesCannotHideNavigationOnAnEditorialMiss() {
        fun rail(title: String, id: String) = HomeShelf(title,listOf(ShelfItem(title,"Artist",null,null,id)))
        val selected = CatalogEditorialSelection(null,UiState.Success(emptyList()))
        val result = projectCanonicalHomeDisplay(listOf(rail("Local","local:track:1")),selected,null,
            communityShelf=rail("Community","catalog:RECORDING:a"),
            personalRecommendationShelf=rail("Personal","catalog:RECORDING:b"),
            chartArtistsShelf=rail("Chart artists","catalog:ARTIST:c"))
        assertTrue(result.any { it.title == "Explore gêneros" })
        val invalid = CatalogEditorialSelection(null,UiState.Success(listOf(rail("Stale","itunes:br:album:1"))))
        assertTrue(projectCanonicalHomeDisplay(emptyList(),invalid,null).none { it.title == "Stale" })
    }

    @Test fun discogsNativeArtistModuleDoesNotCompeteWithIndependentMembershipRail() {
        val tag = "rock"
        val discogs = BuiltInProviderKeys.DISCOGS
        val album = HomeShelf("Albums",listOf(ShelfItem("Album","Artist",null,null,"discogs:release:50")),
            catalogRole=CatalogShelfRole.GENRE_ALBUMS)
        val artist = HomeShelf("Artists",listOf(ShelfItem("Source artist","Artista",null,null,"discogs:artist:51")),
            catalogRole=CatalogShelfRole.GENRE_MEMBER_ARTISTS)
        val supplement = CanonicalGenreArtistSnapshot(tag,listOf(CanonicalCatalogSearchRow(
            "11111111-1111-4111-8111-111111111111",CanonicalSearchKind.ARTIST,"Other artist",null)))
        fun project(source: List<HomeShelf>) = (projectCanonicalGenreDisplay(
            tag=tag,genrePlaylists=emptyList(),playlistHeading="Playlists",
            appleByTag=emptyMap(),musicBrainzRows=UiState.Loading,
            ordered=listOf(discogs,mb),releasesHeading="Releases",genreArtists=supplement,
            discogsByTag=mapOf(tag to UiState.Success(source)),
        ).state as UiState.Success).data.filter { it.catalogRole == CatalogShelfRole.GENRE_MEMBER_ARTISTS }
        assertEquals(listOf(artist),project(listOf(album,artist)))
        assertEquals("catalog:ARTIST:11111111-1111-4111-8111-111111111111",
            project(listOf(album)).single().items.single().browseId)
    }

    @Test fun nativeGenreCannotDisplayUnprovedMusicBrainzArtistSupplement() {
        val tag = "discogs-native:style:soul jazz"
        val discogs = BuiltInProviderKeys.DISCOGS
        val album = HomeShelf("Albums", listOf(
            ShelfItem("Native album", "Artist", null, null, "discogs:release:50"),
        ), catalogRole = CatalogShelfRole.GENRE_ALBUMS)
        val stale = CanonicalGenreArtistSnapshot(tag, listOf(CanonicalCatalogSearchRow(
            "11111111-1111-4111-8111-111111111111", CanonicalSearchKind.ARTIST, "Unproved artist", null,
        )))
        val result = projectCanonicalGenreDisplay(
            tag = tag, genrePlaylists = emptyList(), playlistHeading = "Playlists",
            appleByTag = emptyMap(), musicBrainzRows = UiState.Loading,
            ordered = listOf(discogs, mb), releasesHeading = "Releases", genreArtists = stale,
            discogsByTag = mapOf(tag to UiState.Success(listOf(album))),
        )
        assertEquals(discogs, result.editorialProvider)
        assertEquals(listOf(album), (result.state as UiState.Success).data)
    }


    @Test fun directAmsStyleArtistsDoNotCompeteWithIndependentMusicBrainzMembership() {
        val tag = "death metal"
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val albums = HomeShelf("Style albums", listOf(
            ShelfItem("Native album", "Artist", null, null, "apple_music_web:br:album:50"),
        ), catalogRole = CatalogShelfRole.GENRE_STYLE_ALBUMS)
        val direct = HomeShelf("Style artists", listOf(
            ShelfItem("Native artist", "Artist", null, null, "apple_music_web:br:artist:51"),
        ), catalogRole = CatalogShelfRole.GENRE_STYLE_ARTISTS)
        val playlistArtists = direct.copy(title = "Playlist credits",
            items = listOf(ShelfItem("Playlist artist", "Artist", null, null, "apple_music_web:br:artist:52")),
            catalogRole = CatalogShelfRole.GENRE_PLAYLIST_ARTISTS)
        val supplement = CanonicalGenreArtistSnapshot(tag, listOf(CanonicalCatalogSearchRow(
            "11111111-1111-4111-8111-111111111111", CanonicalSearchKind.ARTIST, "Independent artist", null,
        )))
        fun project(source: List<HomeShelf>) = (projectCanonicalGenreDisplay(
            tag = tag, genrePlaylists = emptyList(), playlistHeading = "Playlists",
            appleByTag = emptyMap(), musicBrainzRows = UiState.Loading,
            ordered = listOf(ams, mb), releasesHeading = "Releases", genreArtists = supplement,
            amsByTag = mapOf(tag to UiState.Success(source)),
        ).state as UiState.Success).data
        assertEquals(listOf(direct, playlistArtists, albums),
            project(listOf(albums, direct, playlistArtists)))
        val independent = project(listOf(albums, playlistArtists))
        assertTrue(playlistArtists in independent)
        assertEquals("catalog:ARTIST:11111111-1111-4111-8111-111111111111",
            independent.single { it.catalogRole == CatalogShelfRole.GENRE_MEMBER_ARTISTS }
                .items.single().browseId)
    }

    @Test fun independentlyAdmittedHomeStationComplementsMusicBrainzWithoutStealingPrimaryPaging() {
        val ams=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val station=ShelfItem("Station","",null,null,"apple_music_web:br:station:ra.123",
            appleStoreUrl="https://music.apple.com/br/station/station/ra.123")
        val shelf=HomeShelf("Estações",listOf(station),catalogRole=CatalogShelfRole.HOME_STATIONS)
        val release=HomeShelf("Lançamentos",listOf(ShelfItem("Album","Artist",null,null,"catalog:RELEASE_GROUP:a")),catalogRole=CatalogShelfRole.HOME_RELEASES)
        val foreign=HomeShelf("Wrong",listOf(station.copy(appleStoreUrl="https://example.org/")),catalogRole=CatalogShelfRole.HOME_DJ_MIXES)
        val overlap=release.copy(items=listOf(ShelfItem("Other","Artist",null,null,"apple_music_web:br:album:42",
            appleStoreUrl="https://music.apple.com/br/album/other/42")))
        val fresh=UiState.Success(listOf(shelf,foreign,overlap))
        fun select(order:List<com.music.aria.data.providers.ProviderKey>, loading:Boolean=false) =
            projectCanonicalHomeEditorial(listOf(release),UiState.Loading,order,loading,
                "Lançamentos","Descobrir","2026-12-27",amsEditorial=fresh)
        val choice=select(listOf(mb,ams))
        assertEquals(mb,choice.admittedProvider)
        assertEquals(ams,choice.homeRoleOwner(CatalogShelfRole.HOME_STATIONS))
        assertEquals(mb,choice.homeRoleOwner(CatalogShelfRole.HOME_RELEASES))
        assertEquals(listOf(shelf),choice.homeComplements.map{it.shelf})
        val shown=projectCanonicalHomeDisplay(emptyList(),choice,null)
        assertTrue(shown.any{it==shelf})
        assertTrue(shown.none{it==foreign||it==overlap})
        val revoked=select(listOf(mb))
        assertTrue(revoked.homeComplements.isEmpty())
        assertEquals(null,revoked.homeRoleOwner(CatalogShelfRole.HOME_STATIONS))
        val pending=projectCanonicalHomeEditorial(emptyList(),UiState.Loading,listOf(mb,ams),true,
            "Lançamentos","Descobrir","2026-12-27",amsEditorial=fresh)
        assertTrue(pending.state is UiState.Loading)
        assertEquals(null,pending.admittedProvider)
        assertEquals(ams,pending.homeRoleOwner(CatalogShelfRole.HOME_STATIONS))
        assertTrue(projectCanonicalHomeDisplay(emptyList(),pending,null).contains(shelf))
    }
    @Test fun homeRoleIsOwnedByAriaAndDifferentAuthorizedAdaptersCanContribute() {
        val ams=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val ytm=BuiltInProviderKeys.YOUTUBE_MUSIC
        val stationA=HomeShelf("First provider's stations",listOf(
            ShelfItem("Native A","",null,null,"source-a:station:1")),catalogRole=CatalogShelfRole.HOME_STATIONS)
        val stationB=HomeShelf("Second provider's stations",listOf(
            ShelfItem("Native B","",null,null,"source-b:station:1")),catalogRole=CatalogShelfRole.HOME_STATIONS)
        val essentials=HomeShelf("Second provider's albums",listOf(
            ShelfItem("Native album","",null,null,"source-b:album:1")),catalogRole=CatalogShelfRole.HOME_ESSENTIAL_ALBUMS)
        val primary=CatalogEditorialSelection(mb,UiState.Loading)
        val sources=listOf(
            com.music.aria.ui.HomeEditorialSource(ams,UiState.Success(listOf(stationA))) { _, item ->
                item.browseId.orEmpty().startsWith("source-a:") },
            com.music.aria.ui.HomeEditorialSource(ytm,UiState.Success(listOf(stationB,essentials))) { _, item ->
                item.browseId.orEmpty().startsWith("source-b:") },
        )
        val composed=com.music.aria.ui.withIndependentHomeContributions(primary,listOf(mb,ams,ytm),sources)
        assertEquals(listOf("Estações","Álbuns essenciais"),composed.homeComplements.map{it.shelf.title})
        assertEquals(ams,composed.homeRoleOwner(CatalogShelfRole.HOME_STATIONS))
        assertEquals(ytm,composed.homeRoleOwner(CatalogShelfRole.HOME_ESSENTIAL_ALBUMS))
        assertEquals(stationA.items.single(),composed.homeComplements.first().shelf.items.single())
        val revoked=com.music.aria.ui.withIndependentHomeContributions(primary,listOf(mb,ytm),sources)
        assertEquals(ytm,revoked.homeRoleOwner(CatalogShelfRole.HOME_STATIONS))
        assertEquals(stationB.items.single(),revoked.homeComplements.first().shelf.items.single())
    }

    @Test fun homeRevocationRejectsStalePersonalTapsAndPreservesPublicShelves() {
        val selection = CatalogEditorialSelection(state = UiState.Success(emptyList()), provider = null)
        val item = ShelfItem("Track", "Artist", null, null, "catalog:RECORDING:a")
        val personal = HomeShelf("Para você", listOf(item))
        val shared = HomeShelf("Comunidade", listOf(item))
        fun display(enabled: Boolean, token: String, fresh: Boolean) =
            projectCanonicalHomeDisplay(emptyList(), selection, null,
                communityShelf = shared,
                personalRecommendationShelf = personal.takeIf {
                    com.music.aria.ui.homePersonalAccessAllowed(enabled, token, fresh)
                })
        val initial = display(false, "", false)
        val active = display(true, "session", true)
        assertEquals(listOf("Comunidade", "Explore gêneros"), initial.map { it.title })
        assertTrue(personal in active)
        fun accepts(enabled: Boolean, token: String, fresh: Boolean, visible: List<HomeShelf>) =
            com.music.aria.ui.homePersonalTapAllowed(enabled, token, fresh, visible, personal.title, item)
        assertTrue(accepts(true, "session", true, active))
        for ((enabled, token, fresh) in listOf(
            Triple(false, "session", true), Triple(true, " ", true), Triple(true, "session", false),
        )) {
            assertEquals(initial.map { it.title }, display(enabled, token, fresh).map { it.title })
            assertTrue(!accepts(enabled, token, fresh, active))
        }
        assertTrue(!accepts(true, "session", true, initial))
    }
}
