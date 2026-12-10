package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.HomeShelf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppleExploreGenreEditorialTest {
    private fun edition(id: Long, genre: String?) = ItunesEditorialRelease(
        appleScopedId = "itunes:br:album:$id",
        appleCollectionId = id, storefront = "br",
        title = "Music $id", artistName = "Band", artistId = 42,
        releaseDate = "2026-11-01", genre = genre,
        format = ItunesEditorialReleaseFormat.UNCLASSIFIED,
        artworkUrl = "https://is1-ssl.mzstatic.com/music.jpg",
        trackCount = 2, tracks = emptyList(),
        musicBrainzReleaseGroupId = null, musicBrainzArtistId = null,
        musicBrainzRecordingIds = emptyMap(),
    )


    @Test fun nativeAppleGenreSearchNeedsNoMusicBrainzSeedAndKeepsStorefrontIds() = runBlocking {
        val requested = mutableListOf<String>()
        val explorer = AppleExploreGenreDiscovery(
            nativeSource = AppleNativeGenreSearchSource { term, storefront ->
                requested += "$term:$storefront"
                AppleEditorialLoad.Success(listOf(
                    edition(10, "K-Pop").copy(
                        musicBrainzReleaseGroupId =
                            "529f87a1-1081-48a4-8ee1-3c08de229858"),
                    edition(11, "Pop"), edition(12, "K-Pop").copy(storefront = "us"),
                ), AppleEditorialReadState.COMPLETE)
            },
        )
        val found = explorer.discoverNative("k-pop", "br") as AppleEditorialLoad.Success
        assertEquals(listOf("K-Pop:br"), requested)
        assertEquals(listOf("itunes:br:album:10"),
            found.releases.map { it.appleScopedId })
        assertNull(found.releases.single().musicBrainzReleaseGroupId)
    }

    @Test fun emptyExactNativeGenreStillReportsCompletedProbe() = runBlocking {
        val source = AppleExploreGenreDiscovery(
            nativeSource = AppleNativeGenreSearchSource { _, _ ->
                AppleEditorialLoad.Success(listOf(edition(1, "Metal")), AppleEditorialReadState.COMPLETE)
            },
        )
        val result = source.discoverNative("death metal") as AppleEditorialLoad.Success
        assertTrue(result.releases.isEmpty())
        assertEquals(AppleEditorialReadState.NOT_IN_STOREFRONT, result.state)
        val report = requireNotNull(result.probeReport)
        assertEquals(1, report.probesMade)
        assertEquals(0, report.matchingProducts)
        assertEquals(1, report.withoutMatchingProducts)
        assertEquals(0, report.failedRequests)
    }

    @Test fun paritySubgenresRequireExactAppleStorefrontEvidence() = runBlocking {
        val cases = mapOf(
            "hard rock" to ("Hard Rock" to "Rock"),
            "house" to ("House" to "Electronic"),
            "techno" to ("Techno" to "Electronic"),
            "trance" to ("Trance" to "Dance"),
            "smooth jazz" to ("Smooth Jazz" to "Jazz"),
            "bluegrass" to ("Bluegrass" to "Country"),
        )
        for ((tag, names) in cases) {
            var requests = 0
            val source = AppleExploreGenreDiscovery(
                nativeSource = AppleNativeGenreSearchSource { term, storefront ->
                    assertEquals(tag, term)
                    assertEquals("br", storefront)
                    requests++
                    AppleEditorialLoad.Success(
                        listOf(edition(1, names.first), edition(2, names.second),
                            edition(3, null)),
                        AppleEditorialReadState.COMPLETE,
                    )
                },
            )
            val result = source.discoverNative(tag) as AppleEditorialLoad.Success
            assertEquals(listOf(1L), result.releases.map { it.appleCollectionId })
            assertEquals(1, requests)
            assertTrue(AppleExploreGenrePolicy.supports(tag))
            assertFalse(AppleExploreGenrePolicy.matches(tag, names.second))
        }
    }

    @Test fun auditedSparseStylesCanQueryButNeverAdmitBroadParentGenre() = runBlocking {
        val cases = mapOf(
            "indie pop" to ("Indie Pop" to "Pop"),
            "alternative rock" to ("Alternative Rock" to "Rock"),
            "trap" to ("Trap" to "Hip-Hop/Rap"),
            "neo soul" to ("Neo Soul" to "R&B/Soul"),
            "jazz fusion" to ("Jazz Fusion" to "Jazz"),
            "death metal" to ("Death Metal" to "Metal"),
            "black metal" to ("Black Metal" to "Metal"),
            "baroque" to ("Baroque" to "Classical"),
            "indie folk" to ("Indie Folk" to "Folk"),
            "dark ambient" to ("Dark Ambient" to "Ambient"),
            "post-punk" to ("Post-Punk" to "Punk"),
        )
        for ((tag, labels) in cases) {
            var calls = 0
            val discovery = AppleExploreGenreDiscovery(
                nativeSource = AppleNativeGenreSearchSource { term, market ->
                    assertEquals(tag, term)
                    assertEquals("br", market)
                    calls++
                    AppleEditorialLoad.Success(listOf(edition(1, labels.first), edition(2, labels.second)),
                        AppleEditorialReadState.COMPLETE)
                },
                today = { java.time.LocalDate.parse("2026-12-08") },
            )
            val result = discovery.discoverNative(tag) as AppleEditorialLoad.Success
            assertEquals(listOf(1L), result.releases.map { it.appleCollectionId })
            assertEquals(1, calls)
        }
    }

    @Test fun contradictoryGenreOrDateCannotBeHiddenBehindExactMatchFilter() = runBlocking {
        val first = edition(1, "House")
        val second = edition(2, "House")
        val source = AppleNativeGenreSearchSource { _, _ ->
            AppleEditorialLoad.Success(listOf(first, first.copy(genre = "Electronic"),
                second, second.copy(releaseDate = "2027-01-01"), edition(3, "House")),
                AppleEditorialReadState.COMPLETE)
        }
        val result = AppleExploreGenreDiscovery(nativeSource = source,
            today = { java.time.LocalDate.parse("2026-12-08") }).discoverNative("house") as AppleEditorialLoad.Success
        assertEquals(listOf(3L), result.releases.map { it.appleCollectionId })
    }

    @Test fun artistSupplementCannotResurrectDisputedProductOrHideGenreConflict() = runBlocking {
        val disputed = edition(1, "House")
        val accepted = edition(2, "House")
        val other = edition(3, "House")
        val source = object : AppleNativeGenreSearchSource {
            override suspend fun search(term: String, storefront: String) =
                AppleEditorialLoad.Success(listOf(disputed, disputed.copy(genre = "Electronic"), accepted),
                    AppleEditorialReadState.COMPLETE)
            override suspend fun artistAlbums(artistId: Long, storefront: String) =
                AppleEditorialLoad.Success(listOf(disputed, accepted.copy(genre = "Electronic"), other),
                    AppleEditorialReadState.COMPLETE)
        }
        val result = AppleExploreGenreDiscovery(nativeSource = source,
            today = { java.time.LocalDate.parse("2026-12-08") })
            .discoverNative("house", expandSparseCapacity = true) as AppleEditorialLoad.Success
        assertEquals(listOf(3L), result.releases.map { it.appleCollectionId })
        assertEquals(2, result.probeReport?.conflictingProducts)
    }

    @Test fun cappedRockPoolExpandsOnlyFromExactAppleArtistAndGenre() = runBlocking {
        val artists = mutableListOf<Long>()
        val progress = mutableListOf<Int>()
        val source = object : AppleNativeGenreSearchSource {
            override suspend fun search(term: String, storefront: String) =
                AppleEditorialLoad.Success((1L..20L).map { edition(it, "Rock") },
                    AppleEditorialReadState.POSSIBLY_TRUNCATED)

            override suspend fun artistAlbums(artistId: Long, storefront: String): AppleEditorialLoad {
                artists += artistId
                assertEquals("br", storefront)
                return AppleEditorialLoad.Success(
                    listOf(edition(1, "Rock"), edition(91, "Pop"),
                        edition(92, "Rock").copy(artistId = 99),
                        edition(93, "Rock").copy(storefront = "us")) +
                        (21L..35L).map { edition(it, "Rock") },
                    AppleEditorialReadState.COMPLETE,
                )
            }
        }
        val discovery = AppleExploreGenreDiscovery(nativeSource = source)
        val home = discovery.discoverNative("rock") as AppleEditorialLoad.Success
        assertEquals(20, home.releases.size)
        assertTrue(artists.isEmpty())
        val result = discovery.discoverNative("rock", expandSparseCapacity = true,
            onProgress = { progress += it.size }) as AppleEditorialLoad.Success
        assertEquals(listOf(42L), artists)
        assertEquals(listOf(20, 30), progress)
        assertEquals((1L..30L).toList(), result.releases.map { it.appleCollectionId })
        assertEquals(2, result.probeReport?.probesMade)
        assertEquals(AppleEditorialReadState.POSSIBLY_TRUNCATED, result.state)
    }

    @Test fun failedSupplementRetainsOriginalPoolAndStopsProbes() = runBlocking {
        val artists = mutableListOf<Long>()
        val source = object : AppleNativeGenreSearchSource {
            override suspend fun search(term: String, storefront: String) =
                AppleEditorialLoad.Success((1L..20L).map {
                    edition(it, "Rock").copy(artistId = 40L + it)
                }, AppleEditorialReadState.POSSIBLY_TRUNCATED)
            override suspend fun artistAlbums(artistId: Long, storefront: String): AppleEditorialLoad {
                artists += artistId
                return AppleEditorialLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
            }
        }
        val result = AppleExploreGenreDiscovery(nativeSource = source)
            .discoverNative("rock", expandSparseCapacity = true) as AppleEditorialLoad.Success
        assertEquals(20, result.releases.size)
        assertEquals(listOf(41L), artists)
        assertEquals(1, result.probeReport?.failedRequests)
        assertEquals(2, result.probeReport?.probesMade)
    }

    @Test fun observedNativeGenreOutsideStaticDictionaryCanBeQueriedExactly() = runBlocking {
        assertFalse(AppleExploreGenrePolicy.supports("soul jazz"))
        val observed = observedItunesGenres(listOf(edition(1, "Soul Jazz")), "br").single()
        val requests = mutableListOf<String>()
        val source = AppleExploreGenreDiscovery(nativeSource = AppleNativeGenreSearchSource { term, market ->
            requests += "$term:$market"
            AppleEditorialLoad.Success(listOf(edition(2, "Soul Jazz"), edition(3, "Jazz"),
                edition(4, "Soul Jazz").copy(storefront = "us")), AppleEditorialReadState.COMPLETE)
        })
        val result = source.discoverNativeObserved(observed) as AppleEditorialLoad.Success
        assertEquals(listOf("Soul Jazz:br"), requests)
        assertEquals(listOf(2L), result.releases.map { it.appleCollectionId })
        assertTrue(source.discoverNativeObserved(observed, "us") is AppleEditorialLoad.Failure)
        assertEquals(1, requests.size)
    }

    @Test fun artworkEnrichmentCannotEraseAnOtherwiseConsistentGenreObservation() {
        val original = edition(1,"Soul Jazz")
        val updated = original.copy(artworkUrl="https://is1-ssl.mzstatic.com/new.jpg")
        assertEquals("soul jazz",observedItunesGenres(listOf(original,updated),"br").single().key.nativeId)
        assertTrue(observedItunesGenres(listOf(original,updated.copy(genre="Jazz")),"br").isEmpty())
        assertTrue(observedItunesGenres(listOf(original,updated.copy(artistId=99)),"br").isEmpty())
    }

    @Test fun observedCategoriesReachExploreAndSearchWithoutCrossProviderFallback() {
        val order = listOf(com.music.aria.data.providers.BuiltInProviderKeys.ITUNES)
        val home = com.music.aria.data.model.UiState.Success(listOf(edition(1,"Soul Jazz"),edition(2,"Jazz")))
        val discovered = com.music.aria.ui.observedItunesExploreGenres(order,home,emptyMap())
        val genre = discovered.single()
        assertEquals("Soul Jazz",genre.title)
        val browseId = com.music.aria.ui.canonicalGenreBrowseId(genre)
        assertTrue(com.music.aria.ui.canonicalExploreGenreShelf("Gêneros",discovered=discovered)
            .items.any { it.browseId == browseId })
        assertEquals(genre,com.music.aria.ui.canonicalExploreGenreForBrowseId(browseId,discovered))
        assertNull(com.music.aria.ui.canonicalExploreGenreForBrowseId(browseId))
        assertTrue(com.music.aria.ui.canonicalExploreGenreSearchHits("Soul Jazz",discovered=discovered)
            .any { it.browseId == browseId })
        assertTrue(com.music.aria.ui.observedItunesExploreGenres(emptyList(),home,emptyMap()).isEmpty())
        assertTrue(AppleExploreGenrePolicy.matches(genre.tag,"Soul Jazz"))
        assertFalse(AppleExploreGenrePolicy.matches(genre.tag,"Jazz"))
    }

    @Test fun unsupportedNativeGenreDoesNotContactAnySource() = runBlocking {
        var called = false
        val explorer = AppleExploreGenreDiscovery(
            nativeSource = AppleNativeGenreSearchSource { _, _ ->
                called = true
                AppleEditorialLoad.Success(emptyList(), AppleEditorialReadState.NOT_IN_STOREFRONT)
            },
        )
        assertTrue(explorer.discoverNative("fabricated-tag") is AppleEditorialLoad.Failure)
        assertFalse(called)
    }

    @Test fun kpopMusicBrainzTagsAloneDoNotMakeAnApplePopAlbumIntoKpop() {
        val shelves = com.music.aria.ui.appleFirstGenreShelves(
            tag = "k-pop",
            appleAlbums = listOf(edition(101, "Pop"), edition(102, "K-Pop")),
            publicPlaylists = null,
            releaseHeading = "Lançamentos",
        )
        assertEquals(listOf("itunes:br:album:102"),
            shelves.flatMap { it.items }.map { it.browseId })
    }

    @Test fun genreDiscoveryDiversifiesAdmittedArtistsWithoutChangingTheLandingPool() {
        val candidates = (1L..24L).map { id ->
            edition(id, "K-Pop").copy(
                artistId = if (id <= 12L) 42L else id,
                artistName = if (id <= 12L) "Band" else "Artist $id",
                releaseDate = "2024-01-01",
                format = ItunesEditorialReleaseFormat.ALBUM,
            )
        }
        val shelves = com.music.aria.ui.appleFirstGenreShelves("k-pop", candidates, null,
            "Lançamentos", "2026-11-30")
        val discovery = shelves.single { it.title == "Para descobrir" }
        val ids = discovery.items.map { card -> candidates.single { it.appleScopedId == card.browseId }.artistId }
        assertTrue(ids.distinct().size > 1)
        val displayed = shelves.flatMap { it.items }.map { it.browseId }
        assertEquals(24, displayed.size)
        assertEquals(candidates.map { it.appleScopedId }.toSet(), displayed.toSet())
        assertEquals(displayed.size, displayed.distinct().size)
        assertTrue(shelves.none { it.title == "Lançamentos" })
    }

    @Test fun genrePresentationPreservesStorefrontAndNativeAppleAlbumRouting() {
        val shelves = com.music.aria.ui.appleFirstGenreShelves(
            tag = "hip-hop",
            appleAlbums = listOf(edition(5, "Hip-Hop/Rap"),
                edition(6, "Rock"), edition(7, null)),
            publicPlaylists = HomeShelf("Playlists", emptyList()),
            releaseHeading = "Lançamentos",
        )
        assertEquals(listOf("itunes:br:album:5"),
            shelves.flatMap { it.items }.map { it.browseId })
        assertTrue(shelves.flatMap { it.items }.all { it.videoId == null })
        assertTrue(shelves.none { it.title == "Playlists" })
    }


    @Test fun genreSeparatesEvidenceBackedFormatsAndRetainsPlaylistsAsIndependentSource() {
        val items = (1..18).map { id ->
            edition(id.toLong(), "K-Pop").copy(
                title = "K-pop $id", releaseDate = if (id <= 6) "2026-11-11"
                    else "2024-10-03",
                format = when (id % 4) {
                    0 -> ItunesEditorialReleaseFormat.ALBUM
                    1 -> ItunesEditorialReleaseFormat.EP
                    2 -> ItunesEditorialReleaseFormat.SINGLE
                    else -> ItunesEditorialReleaseFormat.UNCLASSIFIED
                },
            )
        }
        val public = HomeShelf("Playlists", listOf(
            com.music.aria.data.model.ShelfItem(
                "Verified playlist", "Creator", null, null,
                "listenbrainz:playlist:123",
            ),
        ))
        val shelves = com.music.aria.ui.appleFirstGenreShelves(
            tag = "k-pop", appleAlbums = items,
            publicPlaylists = public, releaseHeading = "Lançamentos",
            todayIsoDate = "2026-11-22",
        )
        val names = shelves.map { it.title }
        assertEquals(com.music.aria.data.model.CatalogShelfRole.GENRE_RELEASES,
            shelves.single { it.title == "Lançamentos" }.catalogRole)
        assertEquals(com.music.aria.data.model.CatalogShelfRole.GENRE_ALBUMS,
            shelves.single { it.title == "Álbuns" }.catalogRole)
        assertTrue("Lançamentos" in names)
        assertTrue("Para descobrir" in names)
        assertTrue("Álbuns" in names)
        assertTrue("Singles e EPs" in names)
        assertTrue("Outros lançamentos" in names)
        assertTrue("Playlists" in names)
        assertEquals(1, shelves.count { it.title == "Playlists" })
        val appleIds = shelves.flatMap { it.items }
            .mapNotNull { it.browseId?.takeIf { id -> id.startsWith("itunes:") } }
        assertEquals(appleIds.size, appleIds.distinct().size)
        assertTrue(shelves.flatMap { it.items }.all { it.videoId == null })
        for (shelf in shelves) {
            if (shelf.title == "Álbuns") assertTrue(shelf.items.all {
                items.first { release -> release.appleScopedId == it.browseId }.format ==
                    ItunesEditorialReleaseFormat.ALBUM
            })
            if (shelf.title == "Singles e EPs") assertTrue(shelf.items.all {
                items.first { release -> release.appleScopedId == it.browseId }.format in setOf(
                    ItunesEditorialReleaseFormat.SINGLE, ItunesEditorialReleaseFormat.EP,
                )
            })
        }
    }

    @Test fun boundedAppleGenreDiscoveryOnlyUsesAppleCategoryAndNeverCopiesMbids() =
        runBlocking {
            val calls = mutableListOf<String>()
            val collector = AppleExploreGenreDiscovery(
                catalog = AppleHomeEditorialDiscovery(
                    source = AppleHomeAlbumSearchSource { title, _ ->
                        calls += title
                        val id = if (title == "Music 5") 5 else 6
                        AppleEditorialLoad.Success(
                            listOf(edition(id.toLong(),
                                if (id == 5) "K-Pop" else "Pop").copy(
                                musicBrainzReleaseGroupId =
                                    "529f87a1-1081-48a4-8ee1-3c08de229858",
                            )),
                            AppleEditorialReadState.COMPLETE,
                        )
                    },
                ),
            )
            val result = collector.discover(
                tag = "k-pop",
                seeds = listOf(
                    AppleHomeEditorialSeed("Music 5", "Band"),
                    AppleHomeEditorialSeed("Music 6", "Band"),
                ),
                storefront = "br",
            ) as AppleEditorialLoad.Success
            assertEquals(listOf("Music 5", "Music 6"), calls)
            assertEquals(listOf("itunes:br:album:5"),
                result.releases.map { it.appleScopedId })
            assertNull(result.releases.single().musicBrainzReleaseGroupId)
        }

    @Test fun exploreCategoryCoversComeFromAppleGenreProductsNotMbSuggestions() {
        val result = com.music.aria.ui.appleExploreGenreCoverMap(
            appleAlbums = listOf(edition(1, "K-Pop"), edition(2, "Pop")),
            tags = listOf("k-pop", "pop", "metal"),
        )
        assertEquals("https://is1-ssl.mzstatic.com/music.jpg", result["k-pop"])
        assertEquals("https://is1-ssl.mzstatic.com/music.jpg", result["pop"])
        assertNull(result["metal"])
        assertEquals(2, result.size)
    }

    @Test fun genreKeepsUnderlyingAppleProbeCostEvenWhenOnlyOneGenreMatches() =
        runBlocking {
            var calls = 0
            val collector = AppleExploreGenreDiscovery(
                catalog = AppleHomeEditorialDiscovery(
                    source = AppleHomeAlbumSearchSource { title, _ ->
                        calls++
                        AppleEditorialLoad.Success(
                            listOf(edition(
                                if (title == "Music 1") 1 else 2,
                                if (title == "Music 1") "K-Pop" else "Pop",
                            )),
                            AppleEditorialReadState.COMPLETE,
                        )
                    },
                ),
            )
            val result = collector.discover(
                "k-pop", listOf(
                    AppleHomeEditorialSeed("Music 1", "Band"),
                    AppleHomeEditorialSeed("Music 2", "Band"),
                ), "br",
            ) as AppleEditorialLoad.Success
            assertEquals(2, calls)
            assertEquals(1, result.releases.size)
            assertEquals(2, result.probeReport?.probesMade)
            assertEquals(2, result.probeReport?.matchingProducts)
            assertEquals(0, result.probeReport?.failedRequests)
        }

    @Test fun unsupportedTagFailsClosedWithoutAnyAppleQuery() = runBlocking {
        var called = false
        val collector = AppleExploreGenreDiscovery(
            catalog = AppleHomeEditorialDiscovery(
                source = AppleHomeAlbumSearchSource { _, _ ->
                    called = true
                    AppleEditorialLoad.Success(emptyList(),
                        AppleEditorialReadState.NOT_IN_STOREFRONT)
                },
            ),
        )
        assertTrue(collector.discover(
            "unverified-tag", listOf(AppleHomeEditorialSeed("Music 5", "Band")), "br",
        ) is AppleEditorialLoad.Failure)
        assertFalse(called)
    }

    @Test fun genreAdmissionAndContinuationShareVerifiedIdentityDatesAndMarket() {
        val date = "2026-12-07"
        val eligible = (1L..30L).map { edition(it, "K-Pop") }
        val conflicting = edition(36, "K-Pop")
        val input = listOf(
            edition(31, "K-Pop").copy(releaseDate = "2026-12-08"),
            edition(32, "K-Pop").copy(releaseDate = "2026-11-31"),
            edition(33, "K-Pop").copy(title = " "),
            edition(34, "K-Pop").copy(artistName = ""),
            edition(35, "K-Pop").copy(storefront = "us", appleScopedId = "itunes:us:album:35"),
            conflicting, conflicting.copy(genre = "Rock"),
        ) + eligible
        val candidates = com.music.aria.ui.appleSourceGenreCandidates("k-pop", input, date)
        assertEquals(eligible, candidates)
        val initial = com.music.aria.ui.appleFirstGenreShelves("k-pop", input, null, "Releases", date)
        val extra = com.music.aria.ui.appleGenreContinuationShelf("k-pop", true, initial, input, 30, date)!!
        val visible = (initial + extra).flatMap { it.items }.map { it.browseId }
        assertEquals(30, visible.size)
        assertEquals(eligible.map { it.appleScopedId }.toSet(), visible.toSet())
    }

    @Test fun invalidAppleGenreResultsAreSettledMissesRatherThanBlockingFallback() {
        val onlyInvalid = listOf(edition(101, "K-Pop").copy(title = ""))
        assertTrue(com.music.aria.ui.appleGenreEditorialMiss("k-pop",
            com.music.aria.data.model.UiState.Success(onlyInvalid)))
    }

    @Test fun rejectedProductsCannotSupplyExploreCoverAndArtRefreshDoesNotEraseIdentity() {
        val date = "2026-12-07"
        val valid = edition(1,"Rock")
        val invalid = edition(2,"K-Pop").copy(releaseDate="2027-01-01")
        val conflicted = edition(3,"Jazz")
        val result = com.music.aria.ui.appleExploreGenreCoverMap(
            listOf(valid,valid.copy(artworkUrl="https://is1-ssl.mzstatic.com/another.jpg"),
                invalid,conflicted,conflicted.copy(title=" ")),
            listOf("rock","k-pop","jazz"),date,
        )
        assertEquals(setOf("rock"),result.keys)
        assertEquals(valid.artworkUrl,result["rock"])
        assertTrue(com.music.aria.ui.appleSourceGenreCandidates("jazz",
            listOf(conflicted,conflicted.copy(storefront="us")),date).isEmpty())
    }

    @Test fun denseHistoricalPoolStillProbesRecentExactArtistAndKeepsSourcePrefix() = runBlocking {
        val date = java.time.LocalDate.parse("2026-12-08")
        val anchors = mutableListOf<Long>()
        val initial = (1L..32L).map {
            edition(it, "House").copy(
                artistId = if (it <= 30) 42L else 77L,
                releaseDate = if (it <= 30) "2024-01-01" else "2026-10-01",
                format = ItunesEditorialReleaseFormat.ALBUM,
            )
        }
        val source = object : AppleNativeGenreSearchSource {
            override suspend fun search(term: String, storefront: String) =
                AppleEditorialLoad.Success(initial, AppleEditorialReadState.COMPLETE)
            override suspend fun artistAlbums(artistId: Long, storefront: String): AppleEditorialLoad {
                anchors += artistId
                return AppleEditorialLoad.Success(listOf(
                    edition(101, "House").copy(artistId = 77, releaseDate = "2026-11-01"),
                    edition(102, "House").copy(artistId = 77, releaseDate = "2026-12-01"),
                    edition(103, "Electronic").copy(artistId = 77),
                    edition(104, "House").copy(artistId = 42),
                    edition(105, "House").copy(artistId = 77, releaseDate = "2027-01-01"),
                ), AppleEditorialReadState.COMPLETE)
            }
        }
        val discovery = AppleExploreGenreDiscovery(nativeSource = source, today = { date })
        assertEquals(initial, (discovery.discoverNative("house") as AppleEditorialLoad.Success).releases)
        assertTrue(anchors.isEmpty())
        val result = discovery.discoverNative("house", expandSparseCapacity = true) as AppleEditorialLoad.Success
        assertEquals(listOf(77L), anchors)
        assertEquals(initial + listOf(
            edition(101, "House").copy(artistId = 77, releaseDate = "2026-11-01"),
            edition(102, "House").copy(artistId = 77, releaseDate = "2026-12-01"),
        ), result.releases)
        val shelves = com.music.aria.ui.appleFirstGenreShelves("house", result.releases, null,
            "Lançamentos", date.toString())
        val recent = shelves.single { it.title == "Lançamentos" }
        assertEquals(setOf(31L, 32L, 101L, 102L).map { "itunes:br:album:$it" }.toSet(),
            recent.items.mapNotNull { it.browseId }.toSet())
        val visible = shelves.flatMap { it.items }.map { it.browseId }
        assertEquals(visible.size, visible.distinct().size)
        assertTrue(visible.containsAll(initial.take(24).map { it.appleScopedId }))
        val continuation = com.music.aria.ui.appleGenreContinuationShelf("house", true, shelves,
            result.releases, 34, date.toString())!!
        assertTrue(continuation.items.none { it.browseId in visible })
    }

    @Test fun futureAndMalformedDatesCannotConsumeSparseGenreCapacity() = runBlocking {
        val date = java.time.LocalDate.parse("2026-12-08")
        val initial = listOf(edition(1, "House"), edition(2, "House").copy(releaseDate = null))
        val valid = (100L..111L).map { edition(it, "House").copy(releaseDate = "2026-12-07") }
        val future = (10L..39L).map { edition(it, "House").copy(releaseDate = "2027-01-01") }
        val malformed = edition(90, "House").copy(releaseDate = "2026-11-31")
        val source = object : AppleNativeGenreSearchSource {
            override suspend fun search(term: String, storefront: String) =
                AppleEditorialLoad.Success(initial + future + malformed, AppleEditorialReadState.COMPLETE)
            override suspend fun artistAlbums(artistId: Long, storefront: String) =
                AppleEditorialLoad.Success(future + malformed + valid, AppleEditorialReadState.COMPLETE)
        }
        val result = AppleExploreGenreDiscovery(nativeSource = source, today = { date })
            .discoverNative("house", expandSparseCapacity = true) as AppleEditorialLoad.Success
        assertEquals(initial + valid, result.releases)
        assertEquals(14, result.probeReport?.matchingProducts)
    }

    @Test fun conflictingSupplementReleaseDateRemovesDisputedIdentity() = runBlocking {
        val initial = edition(1, "House")
        val source = object : AppleNativeGenreSearchSource {
            override suspend fun search(term: String, storefront: String) =
                AppleEditorialLoad.Success(listOf(initial), AppleEditorialReadState.COMPLETE)
            override suspend fun artistAlbums(artistId: Long, storefront: String) =
                AppleEditorialLoad.Success(listOf(initial.copy(releaseDate = "2025-01-01")),
                    AppleEditorialReadState.COMPLETE)
        }
        val result = AppleExploreGenreDiscovery(nativeSource = source,
            today = { java.time.LocalDate.parse("2026-12-08") })
            .discoverNative("house", expandSparseCapacity = true) as AppleEditorialLoad.Success
        assertTrue(result.releases.isEmpty())
        assertEquals(1, result.probeReport?.conflictingProducts)
    }

    @Test fun fourRecentProductsDoNotDisappearIntoOtherEditorialRoles() {
        val recent = (1L..4L).map { edition(it, "House").copy(releaseDate = "2026-11-01") }
        val historical = (5L..24L).map { edition(it, "House").copy(
            releaseDate = "2024-01-01", format = ItunesEditorialReleaseFormat.ALBUM) }
        val shelves = com.music.aria.ui.appleFirstGenreShelves("house", recent + historical, null,
            "Lançamentos", "2026-12-08")
        assertEquals(recent.map { it.appleScopedId },
            shelves.single { it.title == "Lançamentos" }.items.map { it.browseId })
        val visible = shelves.flatMap { it.items }.map { it.browseId }
        assertEquals(24, visible.size)
        assertEquals(24, visible.distinct().size)
    }

}
