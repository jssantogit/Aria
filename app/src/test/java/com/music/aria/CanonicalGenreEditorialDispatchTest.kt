package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.shouldDispatchCanonicalGenreSource
import com.music.aria.ui.projectCanonicalGenreState
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.*
import org.junit.Test

class CanonicalGenreEditorialDispatchTest {
    private val apple = BuiltInProviderKeys.ITUNES
    private val mb = BuiltInProviderKeys.MUSICBRAINZ
    private val discogs = BuiltInProviderKeys.DISCOGS
    private val emptyApple = UiState.Success(emptyList<ItunesEditorialRelease>())
    private val emptyMb: UiState<List<CanonicalCatalogSearchRow>> =
        UiState.Success(emptyList())

    private fun ready(
        target: com.music.aria.data.providers.ProviderKey,
        ordered: List<com.music.aria.data.providers.ProviderKey>,
        tag: String = "k-pop",
        mbTag: String? = tag,
        mbRows: UiState<List<CanonicalCatalogSearchRow>> = emptyMb,
        appleRows: Map<String, UiState<List<ItunesEditorialRelease>>> = emptyMap(),
        discogsRows: Map<String, UiState<List<HomeShelf>>> = emptyMap(),
    ) = shouldDispatchCanonicalGenreSource(
        tag, target, ordered, mbTag, mbRows, appleRows, discogsRows,
    )

    @Test fun missingAmsStyleUsesOnlyExplicitlyOrderedNativeFallback() {
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        for (tag in listOf("art pop","boom bap","ambient techno","drone")) {
            fun dispatch(order: List<com.music.aria.data.providers.ProviderKey>,
                source: UiState<List<HomeShelf>>) =
                shouldDispatchCanonicalGenreSource(tag,mb,order,tag,emptyMb,
                    emptyMap(),emptyMap(),mapOf(tag to source))
            val miss = UiState.Success(emptyList<HomeShelf>())
            assertTrue(dispatch(listOf(ams,mb),miss))
            assertFalse(dispatch(listOf(ams),miss))
            assertFalse(dispatch(listOf(ams,mb),UiState.Loading))
        }
    }

    @Test fun discogsAloneIsEligibleWithoutMbOrApple() {
        assertTrue(ready(discogs, listOf(discogs)))
        assertFalse(ready(mb, listOf(discogs)))
    }

    @Test fun threeWayFallbackWaitsForTheMiddleProvider() {
        val order = listOf(mb, discogs, apple)
        assertTrue(ready(discogs, order))
        assertFalse(ready(apple, order))
        assertTrue(ready(apple, order, discogsRows = mapOf(
            "k-pop" to UiState.Error("temporarily unavailable"),
        )))
        assertFalse(ready(apple, order, mbRows = UiState.Loading,
            discogsRows = mapOf("k-pop" to UiState.Error("missing"))))
        val reversed = listOf(apple, discogs, mb)
        assertFalse(ready(mb, reversed, appleRows = mapOf("k-pop" to emptyApple)))
        assertTrue(ready(mb, reversed, appleRows = mapOf("k-pop" to emptyApple),
            discogsRows = mapOf("k-pop" to UiState.Success(emptyList()))))
    }

    @Test fun staleMusicBrainzTagAndUntypedResultsAreNotReleaseSuccess() {
        val artistsOnly: UiState<List<CanonicalCatalogSearchRow>> =
            UiState.Success(listOf(CanonicalCatalogSearchRow(
                musicBrainzId = "11111111-1111-4111-8111-111111111111",
                kind = CanonicalSearchKind.ARTIST,
                title = "Verified artist, but no release",
                subtitle = "Artist",
            )))
        assertTrue(ready(discogs, listOf(mb, discogs),
            mbRows = artistsOnly))
        assertFalse(ready(discogs, listOf(mb, discogs),
            mbTag = "rock", mbRows = artistsOnly))
        val realAlbum: UiState<List<CanonicalCatalogSearchRow>> =
            UiState.Success(listOf(CanonicalCatalogSearchRow(
                musicBrainzId = "11111111-1111-4111-8111-111111111111",
                kind = CanonicalSearchKind.RELEASE_GROUP,
                title = "Verified release",
                subtitle = "Artist",
                releaseKind = "Album",
            )))
        assertFalse(ready(discogs, listOf(mb, discogs), mbRows = realAlbum))
    }


    @Test fun sparseSupportedGenreExpandsWithoutBroadeningGenreIdentity() = kotlinx.coroutines.runBlocking {
        fun album(id: Long, artistId: Long = 99L, genre: String = "K-Pop",
                  storefront: String = "br") = ItunesEditorialRelease(
            appleScopedId = "itunes:$storefront:album:$id",
            appleCollectionId = id, storefront = storefront,
            title = "Album $id", artistName = "Artist $artistId", artistId = artistId,
            releaseDate = "2026-01-01", genre = genre,
            format = ItunesEditorialReleaseFormat.UNCLASSIFIED,
            artworkUrl = null, trackCount = 1, tracks = emptyList(),
            musicBrainzReleaseGroupId = null, musicBrainzArtistId = null,
            musicBrainzRecordingIds = emptyMap(),
        )
        val probes = mutableListOf<Long>()
        val discovery = AppleExploreGenreDiscovery(nativeSource = object : AppleNativeGenreSearchSource {
            override suspend fun search(term: String, storefront: String) =
                AppleEditorialLoad.Success(listOf(album(1)), AppleEditorialReadState.COMPLETE)
            override suspend fun artistAlbums(artistId: Long, storefront: String): AppleEditorialLoad {
                probes += artistId
                return AppleEditorialLoad.Success(
                    listOf(album(2), album(3, genre = "Pop"), album(4, artistId = 88),
                        album(5, storefront = "us")),
                    AppleEditorialReadState.COMPLETE,
                )
            }
        })
        val result = discovery.discoverNative("k-pop", expandSparseCapacity = true)
            as AppleEditorialLoad.Success
        assertEquals(listOf(99L), probes)
        assertEquals(listOf(1L, 2L), result.releases.map { it.appleCollectionId })
        assertEquals(0, result.probeReport?.incompleteResponses)
        probes.clear()
        val home = discovery.discoverNative("k-pop", expandSparseCapacity = false)
            as AppleEditorialLoad.Success
        assertEquals(listOf(1L), home.releases.map { it.appleCollectionId })
        assertTrue(probes.isEmpty())
    }

    @Test fun unsupportedAppleTagCannotHoldTheRestOfTheChainLoading() {
        assertTrue(ready(discogs, listOf(apple, discogs),
            tag = "an-unsupported-genre", appleRows = emptyMap()))
    }

    @Test fun rejectedItunesProductsCannotKeepTheFallbackLoading() {
        val tag = "k-pop"
        val valid = ItunesEditorialRelease(
            appleScopedId = "itunes:br:album:123", appleCollectionId = 123, storefront = "br",
            title = "Album", artistName = "Artist", artistId = 99,
            releaseDate = "2026-01-01", genre = "K-Pop",
            format = ItunesEditorialReleaseFormat.ALBUM, artworkUrl = null,
            trackCount = 1, tracks = emptyList(), musicBrainzReleaseGroupId = null,
            musicBrainzArtistId = null, musicBrainzRecordingIds = emptyMap(),
        )
        val source = HomeShelf("Álbuns", listOf(ShelfItem("Discogs album", "Artist", null, null,
            "discogs:release:123")), catalogRole = CatalogShelfRole.GENRE_ALBUMS)
        val order = listOf(apple, discogs)
        for (rejected in listOf(listOf(valid.copy(genre = "Rock")), listOf(valid.copy(artistId = null)),
            listOf(valid.copy(appleScopedId = "itunes:br:album:999")),
            listOf(valid, valid.copy(title = "Conflicting identity")))) {
            val states = mapOf(tag to UiState.Success(rejected))
            assertTrue(ready(discogs, order, appleRows = states))
            val projected = projectCanonicalGenreState(
                tag, emptyList(), "Playlists", states, emptyMb, order, "Lançamentos",
                discogsByTag = mapOf(tag to UiState.Success(listOf(source))),
            ) as UiState.Success
            assertEquals(listOf(source), projected.data)
        }
        assertFalse(ready(discogs, order, appleRows = mapOf(tag to UiState.Success(listOf(valid)))))
        assertFalse(ready(discogs, order, appleRows = mapOf(tag to UiState.Loading)))
        assertFalse(ready(discogs, order, appleRows = emptyMap()))
    }

    @Test fun emptyNativeShelfIsSettledMissButPendingAndRealShelvesAreNot() {
        val tag = "k-pop"
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val source = HomeShelf("Álbuns", listOf(ShelfItem("Album", "Artist", null, null,
            "discogs:release:123")), catalogRole = CatalogShelfRole.GENRE_ALBUMS)
        val placeholder = source.copy(items = emptyList())
        for (primary in listOf(ams, discogs)) {
            val order = listOf(primary, mb)
            val release = CanonicalCatalogSearchRow("11111111-1111-4111-8111-111111111111",
                CanonicalSearchKind.RELEASE_GROUP, "MB album", "Artist",
                releaseDate = "2026-01-01", releaseKind = "Album")
            fun dispatch(state: UiState<List<HomeShelf>>) = shouldDispatchCanonicalGenreSource(
                tag, mb, order, tag, UiState.Success(listOf(release)), emptyMap(),
                if (primary == discogs) mapOf(tag to state) else emptyMap(),
                if (primary == ams) mapOf(tag to state) else emptyMap(),
            )
            assertTrue(dispatch(UiState.Success(listOf(placeholder))))
            assertFalse(dispatch(UiState.Loading))
            assertFalse(dispatch(UiState.Success(listOf(source))))
            val projected = projectCanonicalGenreState(
                tag, emptyList(), "Playlists", emptyMap(), UiState.Success(listOf(release)),
                order, "Lançamentos",
                discogsByTag = if (primary == discogs) mapOf(tag to UiState.Success(listOf(placeholder))) else emptyMap(),
                amsByTag = if (primary == ams) mapOf(tag to UiState.Success(listOf(placeholder))) else emptyMap(),
            ) as UiState.Success
            assertTrue(projected.data.flatMap { it.items }.isNotEmpty())
            assertTrue(projected.data.flatMap { it.items }.all {
                it.browseId == "catalog:RELEASE_GROUP:${release.musicBrainzId}"
            })
        }
    }

    @Test fun nativeDynamicGenreUsesSameHistoricalAndTypedCompositionAsStaticGenre() {
        val nativeTag = "mb-native:11111111-1111-4111-8111-111111111111"
        assertEquals(mb, com.music.aria.data.catalog.metadata.nativeGenreRouteProvider(nativeTag))
        val rows = listOf(
            CanonicalCatalogSearchRow("11111111-1111-4111-8111-111111111111",CanonicalSearchKind.RELEASE_GROUP,
                "Historical album","Artist",releaseDate="1998",releaseKind="Album"),
            CanonicalCatalogSearchRow("22222222-2222-4222-8222-222222222222",CanonicalSearchKind.RELEASE_GROUP,
                "Unknown date EP","Artist",releaseKind="EP"),
            CanonicalCatalogSearchRow("33333333-3333-4333-8333-333333333333",CanonicalSearchKind.RELEASE_GROUP,
                "Future album","Artist",releaseDate="2027-01-01",releaseKind="Album"),
            CanonicalCatalogSearchRow("44444444-4444-4444-8444-444444444444",CanonicalSearchKind.RELEASE_GROUP,
                "Uncredited",null,releaseDate="2020",releaseKind="Album"),
        )
        val result = com.music.aria.ui.projectedMusicBrainzGenreShelves(nativeTag,rows,"Recentes","2026-12-07")
        assertEquals(com.music.aria.ui.projectedMusicBrainzGenreShelves("rock",rows,"Recentes","2026-12-07"),result)
        assertTrue(result.none { it.catalogRole == CatalogShelfRole.GENRE_RELEASES })
        assertEquals(setOf("Historical album","Unknown date EP"),result.flatMap { it.items }.map { it.title }.toSet())
        assertTrue(result.any { it.catalogRole == CatalogShelfRole.GENRE_ALBUMS })
        assertTrue(result.any { it.catalogRole == CatalogShelfRole.GENRE_SINGLES_EPS })
        val fresh = rows.first().copy(releaseDate="2026-11-01")
        assertEquals("Recentes",com.music.aria.ui.projectedMusicBrainzGenreShelves(nativeTag,
            listOf(fresh),"Recentes","2026-12-07").single().title)
    }
}
