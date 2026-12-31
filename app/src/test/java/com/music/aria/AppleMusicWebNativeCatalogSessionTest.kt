package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppleMusicWebNativeCatalogSessionTest {
    private val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val editorial = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private val search = ProviderCapability.CATALOG_SEARCH
    private fun gate(vararg caps: ProviderCapability) = ProviderPolicyGate(
        ProviderCapabilityPolicy(listOf(ProviderDescriptor(provider,setOf(editorial,search),ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(provider,true,0)) }),
    )

    @Test fun genreArtistReadDoesNotRequestOrRecoverUnconsumedDetailViews(): Unit = runBlocking {
        val calls=mutableListOf<String>()
        val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { _,path,params ->
            calls += path
            when(path) {
                "/v1/catalog/br/artists/11" -> {
                    val full=params["views"].orEmpty().split(",").contains("similar-artists")
                    val optional=if(full) ""","similar-artists":{"data":[{"id":"22","type":"artists"}]}""" else ""
                    """{"data":[{"id":"11","type":"artists","attributes":{"name":"Artist"},"views":{"full-albums":{"data":[{"id":"33","type":"albums","attributes":{"name":"Album"}}]}$optional}}]}"""
                }
                "/v1/catalog/br/artists/11/view/full-albums" -> """{"data":[{"id":"33","type":"albums","attributes":{"name":"Album"}}]}"""
                "/v1/catalog/br/artists/11/view/similar-artists" -> """{"data":[]}"""
                else -> error("Unexpected path $path")
            }
        })
        val gateway=AppleMusicWebEditorialGateway(catalog,gate(editorial))
        val scoped=gateway.artist("11","br",editorialOnly=true) as ProviderCallResult.Success
        val scopedArtist=(scoped.value.outcome as AppleMusicWebOutcome.Complete).value
        assertEquals(listOf("33"),scopedArtist.albums.map { it.id })
        assertTrue(scopedArtist.unresolvedShelves.isEmpty())
        assertEquals(listOf("/v1/catalog/br/artists/11"),calls)
        val full=gateway.artist("11","br") as ProviderCallResult.Success
        val fullArtist=(full.value.outcome as AppleMusicWebOutcome.Partial).value
        assertEquals(1,fullArtist.unresolvedShelves[AppleMusicWebArtistShelf.SIMILAR_ARTISTS])
        assertTrue(calls.last().endsWith("/view/similar-artists"))
    }

    @Test fun genreArtistAbsenceRequiresTwoExactRoot404sInSameStorefront(): Unit = runBlocking {
        val calls=mutableListOf<Map<String,String>>()
        val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { capability,path,params ->
            assertEquals(editorial,capability)
            assertEquals("/v1/catalog/br/artists/11",path)
            calls += params
            throw AppleMusicWebHttpException(404)
        })
        val gateway=AppleMusicWebEditorialGateway(catalog,gate(editorial))
        val result=gateway.artist("11","br",editorialOnly=true) as ProviderCallResult.Success
        assertTrue(result.value.outcome is AppleMusicWebOutcome.Unavailable)
        assertEquals(2,calls.size)
        assertTrue(calls.first().containsKey("views"))
        assertTrue(calls.last().isEmpty())
        val full=gateway.artist("11","br")
        assertTrue(full is ProviderCallResult.Failed)
        assertEquals(3,calls.size)
    }

    @Test fun expanded404WithAvailableRootIsNotConfirmedArtistAbsence(): Unit = runBlocking {
        val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { _,path,params ->
            assertEquals("/v1/catalog/br/artists/11",path)
            if(params.containsKey("views")) throw AppleMusicWebHttpException(404)
            """{"data":[{"id":"11","type":"artists","attributes":{"name":"Artist"}}]}"""
        })
        val result=AppleMusicWebEditorialGateway(catalog,gate(editorial))
            .artist("11","br",editorialOnly=true) as ProviderCallResult.Failed
        assertEquals(404,(result.cause as AppleMusicWebHttpException).status)
    }

    @Test fun genreArtistConfirmationDoesNotMaskAuthorizationOrTransportFailures(): Unit = runBlocking {
        for(status in listOf(401,403,429,500)) {
            val calls=mutableListOf<Map<String,String>>()
            val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { _,_,params ->
                calls += params
                throw AppleMusicWebHttpException(if(params.containsKey("views")) 404 else status)
            })
            val result=AppleMusicWebEditorialGateway(catalog,gate(editorial))
                .artist("11","br",editorialOnly=true) as ProviderCallResult.Failed
            assertEquals(status,(result.cause as AppleMusicWebHttpException).status)
            assertEquals(2,calls.size)
        }
    }

    @Test fun genreArtistMalformedExpandedViewUsesOnlyFreshValidatedReplacement(): Unit = runBlocking {
        val calls=mutableListOf<String>()
        val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { _,path,_ ->
            calls += path
            when(path) {
                "/v1/catalog/br/artists/11" -> """{"data":[{"id":"11","type":"artists","attributes":{"name":"Artist"},"views":{"full-albums":{"data":[{"id":"33","type":"albums","attributes":{"name":"Old"}},{"id":"33","type":"albums","attributes":{"name":"Conflict"}}]}}}]}"""
                "/v1/catalog/br/artists/11/view/full-albums" -> """{"data":[{"id":"44","type":"albums","attributes":{"name":"Replacement"}}]}"""
                else -> error("Unexpected path $path")
            }
        })
        val gateway=AppleMusicWebEditorialGateway(catalog,gate(editorial))
        val scoped=gateway.artist("11","br",editorialOnly=true) as ProviderCallResult.Success
        val artist=(scoped.value.outcome as AppleMusicWebOutcome.Complete).value
        assertEquals(listOf("44"),artist.albums.map { it.id })
        assertEquals(listOf("/v1/catalog/br/artists/11","/v1/catalog/br/artists/11/view/full-albums"),calls)
        assertTrue(gateway.artist("11","br") is ProviderCallResult.Failed)
    }

    @Test fun genreArtistMalformedReplacementRemainsPartialAndDoesNotPublishRejectedRows(): Unit = runBlocking {
        val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { _,path,_ ->
            when(path) {
                "/v1/catalog/br/artists/11" -> """{"data":[{"id":"11","type":"artists","attributes":{"name":"Artist"},"views":{"full-albums":{"data":[{"id":"33","type":"songs","attributes":{"name":"Wrong"}}]}}}]}"""
                "/v1/catalog/br/artists/11/view/full-albums" -> """{"data":[{"id":"33","type":"songs","attributes":{"name":"Wrong again"}}]}"""
                else -> error("Unexpected path $path")
            }
        })
        val result=AppleMusicWebEditorialGateway(catalog,gate(editorial))
            .artist("11","br",editorialOnly=true) as ProviderCallResult.Success
        val partial=result.value.outcome as AppleMusicWebOutcome.Partial
        assertTrue(partial.value.albums.isEmpty())
        assertEquals(1,partial.value.unresolvedShelves[AppleMusicWebArtistShelf.STUDIO_ALBUMS])
    }

    @Test fun genreArtistReadStillReportsMissingConsumedView(): Unit = runBlocking {
        val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { _,path,_ ->
            when(path) {
                "/v1/catalog/br/artists/11" -> """{"data":[{"id":"11","type":"artists","attributes":{"name":"Artist"},"views":{"full-albums":{"data":[{"id":"33","type":"albums"}]}}}]}"""
                "/v1/catalog/br/artists/11/view/full-albums" -> """{"data":[]}"""
                else -> error("Unexpected path $path")
            }
        })
        val gateway=AppleMusicWebEditorialGateway(catalog,gate(editorial))
        val result=gateway.artist("11","br",editorialOnly=true) as ProviderCallResult.Success
        val partial=result.value.outcome as AppleMusicWebOutcome.Partial
        assertEquals(AppleMusicWebCompleteness.UNRESOLVED_EDITORIAL_REFERENCES,partial.reason)
        assertEquals(1,partial.value.unresolvedShelves[AppleMusicWebArtistShelf.STUDIO_ALBUMS])
    }

    @Test fun homeAlbumHydrationNominatesOnlyAdmittedAlbumsWithDiverseCredits() {
        fun card(id: Int, credit: String, market: String = "br") =
            com.music.aria.data.model.ShelfItem("Album", credit, null, null, "apple_music_web:$market:album:$id")
        val shelf = HomeShelf("Releases", (1..30).map { card(it, "Same") } +
            card(31, "Another") + card(32, "Foreign", "us"),
            catalogRole = com.music.aria.data.model.CatalogShelfRole.HOME_RELEASES)
        val other = shelf.copy(items = listOf(card(99, "Hidden")),
            catalogRole = com.music.aria.data.model.CatalogShelfRole.HOME_COMING_SOON)
        val nominations = amsHomeArtistAlbumNominations(listOf(shelf, other), "br")
        assertEquals(25, nominations.size)
        assertEquals(listOf("1", "31"), nominations.take(2))
        assertFalse(nominations.any { it in setOf("32", "99") })
    }

    @Test fun linkedHomeArtistsUseOneExactBatchAndRejectUnrequestedResources(): Unit = runBlocking {
        val g = gate(editorial)
        var calls = 0
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { capability, path, params ->
            assertEquals(editorial, capability)
            assertEquals("/v1/catalog/br/artists", path)
            assertEquals("11,22", params["ids"])
            calls++
            """{"data":[{"id":"11","type":"artists","attributes":{"name":"First"}}]}"""
        })
        val gateway = AppleMusicWebEditorialGateway(catalog, g)
        val read = gateway.linkedArtistMetadata(listOf("11", "22"), "br") as ProviderCallResult.Success
        val rows = (read.value.outcome as AppleMusicWebOutcome.Complete).value
        assertEquals(listOf("11"), rows.map { it.id })
        assertEquals(1, calls)
        val foreign = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _, _, _ ->
            """{"data":[{"id":"33","type":"artists","attributes":{"name":"Foreign"}}]}"""
        }), g)
        assertTrue(foreign.linkedArtistMetadata(listOf("11", "22"), "br") is ProviderCallResult.Failed)
    }

    @Test fun homeArtistsRequireAdmittedExactLinksAndIndependentNativeMetadata() {
        val a = AppleMusicWebItem("1", AppleMusicWebKind.ALBUM, "br", "Album", artistId = "11")
        val b = AppleMusicWebItem("2", AppleMusicWebKind.SONG, "br", "Song", artistId = "22")
        val hidden = a.copy(id = "3", artistId = "33")
        val shelves = listOf(
            HomeShelf("Albums", listOf(com.music.aria.data.model.ShelfItem("Album", "", null, null, a.scopedId)),
                catalogRole = com.music.aria.data.model.CatalogShelfRole.HOME_RELEASES),
            HomeShelf("Songs", listOf(com.music.aria.data.model.ShelfItem("Song", "", null, null, b.scopedId)),
                catalogRole = com.music.aria.data.model.CatalogShelfRole.HOME_TRENDING_SONGS),
        )
        val ids = amsHomeLinkedArtistIds(shelves, listOf(a, b, hidden), "br")
        assertEquals(listOf("11", "22"), ids)
        assertEquals(listOf("22"), amsHomeLinkedArtistIds(shelves, listOf(a, a.copy(artistId = "33"), b), "br"))
        val artist = AppleMusicWebItem("11", AppleMusicWebKind.ARTIST, "br", "Verified")
        val result = amsHomeLinkedArtistShelf(ids, listOf(artist,
            artist.copy(id = "22", storefront = "us"), artist.copy(id = "33")), "br")!!
        assertEquals(listOf("apple_music_web:br:artist:11"), result.items.map { it.browseId })
        assertTrue(result.items.all { it.videoId == null })
    }

    @Test fun songArtistRouteSurvivesPartialAlbumRelationshipsAndUsesExactCredit(): Unit = runBlocking {
        val g = gate(editorial)
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { capability, path, _ ->
            assertEquals(editorial, capability)
            assertEquals("/v1/catalog/br/songs/123", path)
            """{"data":[{"id":"123","type":"songs","attributes":{"name":"Song","artistName":"Artist"},
                "relationships":{"artists":{"data":[{"id":"456","type":"artists"}]},
                "albums":{"data":[{"id":"789","type":"albums"}],"next":"https://example.invalid/next"}}}]}"""
        })
        val session = AppleMusicWebNativeCatalogSession({ g }) { policy ->
            AppleMusicWebEditorialGateway(catalog, policy)
        }
        assertEquals("apple_music_web:br:artist:456",
            session.songArtistRoute("apple_music_web:br:song:123", "Artist"))
        assertNull(session.songArtistRoute("apple_music_web:br:song:123", "Different"))
    }

    @Test fun nativeRouteNeverReinterpretsItunesOrMusicBrainz() {
        val id = "apple_music_web:br:album:123"
        assertEquals(id,AppleMusicWebNativeRoute.parse(id)?.browseId)
        for (bad in listOf("itunes:br:album:123","catalog:RELEASE:123",
            "apple_music_web:br:song:123","apple_music_web:BR:album:123",
            "apple_music_web:br:album:0","apple_music_web:br:album:123:extra")) {
            assertNull(AppleMusicWebNativeRoute.parse(bad))
        }
    }

    @Test fun blockedRuntimeDoesNotConstructReaderOrBorrowOtherCapability(): Unit = runBlocking {
        var factories = 0
        var current: ProviderPolicyGate? = null
        val session = AppleMusicWebNativeCatalogSession({ current }) {
            factories++
            error("No reader may be constructed")
        }
        assertEquals(ProviderCallResult.Denied,session.genre("soul","br"))
        current = gate(search)
        assertEquals(ProviderCallResult.Denied,session.genre("soul","br"))
        assertEquals(ProviderCallResult.Denied,session.detail("apple_music_web:br:artist:123"))
        current = gate(editorial)
        assertEquals(ProviderCallResult.Denied,session.search(CatalogSearchRequest(CatalogSearchKind.ARTIST,"A")))
        assertEquals(0,factories)
    }

    @Test fun rootGenreIndependentRoomsSurviveWithoutAnyNativeReleaseRoom(): Unit = runBlocking {
        val g = gate(editorial)
        val calls=mutableListOf<String>()
        val session = AppleMusicWebNativeCatalogSession({ g }) { policy ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,path,_ ->
                calls += path
                when {
                    path.endsWith("/988658197") -> """{"data":[{"id":"988658197","type":"apple-curators","attributes":{"name":"Apple Music K-pop"},
                      "relationships":{"grouping":{"data":[{"relationships":{"tabs":{"data":[{"relationships":{"children":{"data":[
                      {"attributes":{"name":"Playlists"},"relationships":{"room":{"data":[{"id":"456","type":"rooms"}]}}},
                      {"attributes":{"name":"Álbuns essenciais"},"relationships":{"room":{"data":[{"id":"457","type":"rooms"}]}}}
                      ]}}}]}}}]}}}]}"""
                    path.endsWith("/456/contents") -> """{"data":[{"id":"pl.1234567","type":"playlists","attributes":{"name":"K-pop: essenciais","curatorName":"Apple Music: K-pop","playlistType":"editorial","artwork":{"url":"https://is1-ssl.mzstatic.com/image/thumb/Music123/v4/abc/{w}x{h}bb.jpg","width":600,"height":600}}}]}"""
                    path.endsWith("/457/contents") -> """{"data":[{"id":"123","type":"albums","attributes":{"name":"Reference album","artistName":"Artist"}}]}"""
                    else -> error("Unexpected path $path")
                }
            }),policy)
        }
        val outcome=(session.genre("k-pop","br") as ProviderCallResult.Success).value as AppleMusicWebOutcome.Complete
        val shelves=outcome.value.shelves
        assertTrue(shelves.any{it.title=="Playlists"&&it.items.any{card->card.browseId=="apple_music_web:br:playlist:pl.1234567"}})
        assertTrue(shelves.any{it.title=="Álbuns essenciais"&&it.items.any{card->card.browseId=="apple_music_web:br:album:123"}})
        assertFalse(shelves.any{it.title=="Lançamentos"})
        assertTrue(calls.any{it.endsWith("/456/contents")})
        assertTrue(calls.any{it.endsWith("/457/contents")})
    }
    @Test fun stationsHaveTypedRoomAndVerifiedExternalPageButNoTrackRoute() {
        val curator=AppleMusicWebCuratorRef("976439585","br","Apple Music Soul e funk")
        val room=AppleMusicWebRoomRef("br",null,"456","Estações",curator.id)
        val id="ra.123456"
        val url="https://music.apple.com/br/station/soul/$id"
        val item=AppleMusicWebItem(id,AppleMusicWebKind.STATION,"br","Estação",storeUrl=url)
        assertEquals(AppleMusicWebKind.STATION,amsCuratorExtraShelf(room)?.kind)
        assertEquals(url,com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(url,item.scopedId))
        assertNull(com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(url.replace("/br/","/us/"),item.scopedId))
        assertNull(com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(url.replace(id,"ra.999"),item.scopedId))
        assertNull(com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(url.replace("music.apple.com","other.example"),item.scopedId))
        assertNull(AppleMusicWebNativeRoute.parse(item.scopedId))
        assertFalse(item.playable)
        assertEquals(CatalogShelfRole.GENRE_STATIONS,amsGenreModuleRole("Estações"))
    }
    @Test fun rootRecentFallbackRequiresExactLabelCompleteDateAndStorefront() {
        val today=java.time.LocalDate.of(2026,12,27)
        fun row(id:String,label:String,date:String,market:String="br")=AppleMusicWebItem(id,AppleMusicWebKind.ALBUM,market,
            "Album "+id,artistName="Artist",genreNames=listOf(label),releaseDate=date)
        val shelf=amsRootRecentAlbumShelf(listOf(
            row("1","K-Pop","2026-12-24"),row("2","Pop","2026-12-26"),row("3","K-Pop","2026-12"),
            row("4","K-Pop","2026-12-28"),row("5","K-Pop","2026-12-25","us"),row("6","K-Pop","2026-12-26")),
            "br","k-pop",today)!!
        assertEquals(listOf("apple_music_web:br:album:6","apple_music_web:br:album:1"),shelf.items.map{it.browseId})
    }

    @Test fun genreUsesCanonicalShelfAndNativeAlbumRouteWithoutPlayback(): Unit = runBlocking {
        val g = gate(editorial)
        var calls = 0
        val session = AppleMusicWebNativeCatalogSession({ g }) { policy ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,path,_ ->
                calls++
                if (path.endsWith("/976439585")) """{"data":[{"id":"976439585","type":"apple-curators","attributes":{"name":"Apple Music Soul e funk"},
                  "relationships":{"grouping":{"data":[{"relationships":{"tabs":{"data":[{"relationships":{"children":{"data":[
                  {"attributes":{"name":"Lançamentos recentes"},"relationships":{"room":{"data":[{"id":"456","type":"rooms"}]}}}
                  ]}}}]}}}]}}}]}"""
                else """{"data":[
                    {"id":"123","type":"albums","attributes":{"name":"Accepted","artistName":"Artist","genreNames":["R&B/Soul"],"releaseDate":"${java.time.LocalDate.now().minusDays(1)}"}},
                    {"id":"124","type":"albums","attributes":{"name":"Rejected","genreNames":["Funk"]}}
                    ]}"""
            }),policy)
        }
        val outcome = (session.genre("soul","br") as ProviderCallResult.Success).value as AppleMusicWebOutcome.Complete
        val shelves = outcome.value.shelves
        val item = shelves.single().items.single()
        assertEquals("apple_music_web:br:album:123",item.browseId)
        assertEquals("Artist",item.subtitle)
        assertNull(item.videoId)
        assertEquals(2,calls)
        val state = projectCanonicalGenreState(
            tag="soul",genrePlaylists=emptyList(),playlistHeading="Playlists",
            appleByTag=emptyMap(),musicBrainzRows=UiState.Loading,
            ordered=listOf(provider),releasesHeading="Lançamentos",
            amsByTag=mapOf("soul" to UiState.Success(shelves)),
        )
        assertEquals(shelves,(state as UiState.Success).data)
        val other = BuiltInProviderKeys.DISCOGS
        assertFalse(shouldDispatchCanonicalGenreSource("soul",other,listOf(provider,other),
            null,UiState.Loading,emptyMap(),emptyMap(),mapOf("soul" to UiState.Success(shelves))))
        assertTrue(shouldDispatchCanonicalGenreSource("soul",other,listOf(provider,other),
            null,UiState.Loading,emptyMap(),emptyMap(),mapOf("soul" to UiState.Error("unavailable"))))
        assertTrue(shouldDispatchCanonicalGenreSource("unknown",other,listOf(provider,other),
            null,UiState.Loading,emptyMap(),emptyMap()))
        val disabled = projectCanonicalGenreState(
            tag="soul",genrePlaylists=emptyList(),playlistHeading="Playlists",
            appleByTag=emptyMap(),musicBrainzRows=UiState.Loading,
            ordered=emptyList(),releasesHeading="Lançamentos",
            amsByTag=mapOf("soul" to UiState.Success(shelves)),
        )
        assertFalse(disabled is UiState.Success && disabled.data.isNotEmpty())
    }

    @Test fun exactEditorialCursorRejectsForeignScopeAndCyclesAndFiltersSharedCurator(): Unit = runBlocking {
        val g = gate(editorial)
        val curator = AppleMusicWebCuratorRef("976439585","br","Apple Music Soul e funk")
        val room = AppleMusicWebRoomRef("br",null,"456","Lançamentos recentes",curator.id)
        val cursor = "/v1/editorial/br/rooms/456/contents?offset=25"
        val next = "/v1/editorial/br/rooms/456/contents?offset=50"
        var calls = 0
        val session = AppleMusicWebNativeCatalogSession({ g }) { policy ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,path,args ->
                calls++
                assertEquals("/v1/editorial/br/rooms/456/contents",path)
                assertEquals("25",args["offset"])
                """{"data":[
                    {"id":"123","type":"albums","attributes":{"name":"Accepted","genreNames":["R&B/Soul"],"releaseDate":"${java.time.LocalDate.now().minusDays(1)}"}},
                    {"id":"124","type":"albums","attributes":{"name":"Rejected","genreNames":["Funk"]}}
                    ],"next":"$next"}"""
            }),policy)
        }
        val request = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,cursor),
            curator=curator,tag="soul")
        assertTrue(session.nextEditorial(request.copy(tag="metal")) is ProviderCallResult.Failed)
        assertTrue(session.nextEditorial(request.copy(position=request.position.copy(
            room=room.copy(curatorId="999")))) is ProviderCallResult.Failed)
        assertEquals(0,calls)
        val outcome = (session.nextEditorial(request) as ProviderCallResult.Success).value as AppleMusicWebOutcome.Complete
        assertEquals(listOf("apple_music_web:br:album:123"),outcome.value.shelves.single().items.map { it.browseId })
        val continuation = outcome.value.pending.single() as AmsEditorialRequest.Room
        assertEquals(next,continuation.position.cursor)
        assertEquals(setOf(cursor),continuation.position.visited)
        assertTrue(session.nextEditorial(request.copy(position=request.position.copy(
            visited=setOf(next)))) is ProviderCallResult.Failed)
        assertEquals(2,calls)
    }

    @Test fun genreCoverUsesOnlyAdmittedTypedAmsCardsAndProviderOrder() {
        val art = "https://is1-ssl.mzstatic.com/image/thumb/album/600x600bb.jpg"
        val good = com.music.aria.data.model.ShelfItem("Release","Artist",art,null,"apple_music_web:br:album:123")
        fun state(item: com.music.aria.data.model.ShelfItem) =
            com.music.aria.data.model.UiState.Success(listOf(com.music.aria.data.model.HomeShelf("Lançamentos",listOf(item))))
        val covers = com.music.aria.ui.amsExploreGenreCoverMap(mapOf(
            "soul" to state(good),
            "metal" to state(good.copy(browseId="apple_music_web:us:album:123")),
            "reggae" to state(good.copy(browseId="itunes:br:album:123")),
            "blues" to state(good.copy(thumbnailUrl="https://evil.example/cover.jpg")),
            "unknown" to state(good),
        ))
        assertEquals(mapOf("soul" to art),covers)
        val ams = com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB
        val itunes = com.music.aria.data.providers.BuiltInProviderKeys.ITUNES
        val alternate = mapOf("soul" to "other-cover","metal" to "verified-metal")
        assertEquals(art,com.music.aria.ui.orderedAppleExploreGenreCovers(
            listOf(ams,itunes),alternate,covers)["soul"])
        assertEquals("other-cover",com.music.aria.ui.orderedAppleExploreGenreCovers(
            listOf(itunes,ams),alternate,covers)["soul"])
        assertTrue(com.music.aria.ui.orderedAppleExploreGenreCovers(
            emptyList(),alternate,covers).isEmpty())
    }

    @Test fun categoryArtworkPrioritizesArtistOverAlbumAndTrack() {
        val artistArt = "https://is1-ssl.mzstatic.com/image/thumb/portrait/600x600bb.jpg"
        val albumArt = "https://is1-ssl.mzstatic.com/image/thumb/album/600x600bb.jpg"
        val album = com.music.aria.data.model.ShelfItem("Album","Artist",albumArt,null,"apple_music_web:br:album:123")
        val artist = album.copy(title="Artist", thumbnailUrl=artistArt, browseId="apple_music_web:br:artist:456")
        val shelves = com.music.aria.data.model.UiState.Success(listOf(
            com.music.aria.data.model.HomeShelf("Albums",listOf(album,artist))))
        assertEquals(artistArt,com.music.aria.ui.amsExploreGenreCoverMap(mapOf("metal" to shelves))["metal"])
        assertEquals(artistArt,com.music.aria.ui.amsExploreGenreCoverMap(mapOf("metal" to shelves), artistsOnly=true)["metal"])
    }

    @Test fun recordingMbidEvidenceAcceptsEquivalentIsrcAcrossEditions() {
        val mbid = "b2df2a25-7994-4b77-a5f4-bbeb4cb89788"
        val json = """{"id":"$mbid","title":"Orion","length":508000,"isrcs":["USEE18600033"],
            "artist-credit":[{"name":"Metallica"}],"releases":[{"title":"Master of Puppets","status":"Official"}]}"""
        val evidence = requireNotNull(com.music.aria.ui.parseAmsMbArtworkEvidence(json,mbid))
        val row = AppleMusicWebItem("123",AppleMusicWebKind.SONG,"br","Orion",
            artistName="Metallica",isrc="USEE18600033",durationMillis=508100,albumName="Master of Puppets")
        val compilation = row.copy(id="456",albumName="Compilation")
        val wrong = row.copy(id="789",isrc="USEE18600034")
        val found = com.music.aria.ui.amsIdentityArtworkRows(evidence,listOf(compilation,wrong,row),AppleMusicWebKind.SONG)
        assertEquals(listOf("123","456"),found.map { it.id })
        assertTrue(com.music.aria.ui.amsIdentityArtworkRows(evidence,listOf(wrong),AppleMusicWebKind.SONG).isEmpty())
        assertNull(com.music.aria.ui.parseAmsMbArtworkEvidence(json,"wrong"))
    }

    @Test fun supplementRequiresExactCreditAndUnambiguousArt() {
        val card = com.music.aria.data.model.ShelfItem("Release","Artist",null,null,"catalog:RELEASE_GROUP:abc")
        val art = "https://is1-ssl.mzstatic.com/image/thumb/album/600x600bb.jpg"
        val item = AppleMusicWebItem("123",AppleMusicWebKind.ALBUM,"br","Release",artistName="Artist",artworkUrl=art)
        fun cover(vararg rows: AppleMusicWebItem) = com.music.aria.ui.amsSupplementalArtwork(card,rows.toList(),AppleMusicWebKind.ALBUM)
        assertNotNull(cover(item))
        assertNull(cover(item.copy(artistName="Other")))
        assertNull(cover(item.copy(storefront="us")))
        assertNull(cover(item,item.copy(id="456",artworkUrl=art.replace("album","other"))))
        assertNull(com.music.aria.ui.amsSupplementalArtworkKind(card.copy(thumbnailUrl=art)))
    }

    @Test fun genreArtworkSearchRequiresExactSourceStyleAndMarket() {
        val category = com.music.aria.ui.CanonicalExploreGenre("death metal", "Death Metal", "metal")
        val url = "https://is1-ssl.mzstatic.com/image/thumb/album/600x600bb.jpg"
        val item = AppleMusicWebItem("123",AppleMusicWebKind.ALBUM,"br","Album",
            artworkUrl=url,genreNames=listOf("Death Metal"))
        fun cover(vararg rows: AppleMusicWebItem) =
            com.music.aria.ui.amsGenreSearchArtwork(category,rows.toList(),"br",AppleMusicWebKind.ALBUM)
        assertNotNull(cover(item))
        assertNull(cover(item.copy(genreNames=listOf("Metal"))))
        assertNull(cover(item.copy(storefront="us")))
        assertNull(cover(item.copy(artworkUrl="https://evil.example/cover.jpg")))
        assertNull(cover(item,item.copy(genreNames=listOf("Metal"))))
        val uncovered = com.music.aria.ui.CanonicalExploreGenre("brega calypso","Brega Calypso","brega")
        assertNotNull(com.music.aria.ui.amsGenreSearchArtwork(uncovered,
            listOf(item.copy(genreNames=listOf("Brega Calypso"))),"br",AppleMusicWebKind.ALBUM))
    }

    @Test fun artworkFastPathAcceptsAppleSingleSuffixAndPreservesCredit() {
        val card = com.music.aria.data.model.ShelfItem("Supernatural", "NewJeans",
            "https://coverartarchive.org/release/example/front", null, "catalog:RELEASE_GROUP:abc")
        val art = "https://is1-ssl.mzstatic.com/image/thumb/album/600x600bb.jpg"
        val row = AppleMusicWebItem("123", AppleMusicWebKind.ALBUM, "br", "Supernatural - Single",
            artistName = "NewJeans", artworkUrl = art)
        assertEquals(art, com.music.aria.ui.amsSupplementalArtwork(card, listOf(row), AppleMusicWebKind.ALBUM))
        assertNull(com.music.aria.ui.amsSupplementalArtwork(card, listOf(row.copy(artistName="Other")), AppleMusicWebKind.ALBUM))
    }

    @Test fun artworkFastPathUsesRecordingIsrcAcrossMultipleEditions() {
        val card = com.music.aria.data.model.ShelfItem("Orion", "Metallica", null, null,
            "catalog:RECORDING:abc", recordingIsrc = "USEE18600033", recordingDurationMs = 508000)
        val art = "https://is1-ssl.mzstatic.com/image/thumb/album/600x600bb.jpg"
        val row = AppleMusicWebItem("123", AppleMusicWebKind.SONG, "br", "Orion", artistName="Metallica",
            isrc="USEE18600033", durationMillis=508100, artworkUrl=art, releaseDate="1986-03-03")
        val later = row.copy(id="456", artworkUrl=art.replace("album","compilation"), releaseDate="2020-01-01")
        assertEquals(art, com.music.aria.ui.amsSupplementalArtwork(card,listOf(later,row),AppleMusicWebKind.SONG))
        assertNull(com.music.aria.ui.amsSupplementalArtwork(card,listOf(row.copy(isrc="USEE18600034")),AppleMusicWebKind.SONG))
        assertNull(com.music.aria.ui.amsSupplementalArtwork(card,listOf(row.copy(durationMillis=300000)),AppleMusicWebKind.SONG))
    }

    @Test fun indexArtistNameMustBelongToExactArtistMbid() {
        val id = "b2df2a25-7994-4b77-a5f4-bbeb4cb89788"
        val json = """{"id":"$id","name":"Dream Theater"}"""
        assertEquals("Dream Theater", com.music.aria.ui.parseAmsIndexArtistName(json,id))
        assertNull(com.music.aria.ui.parseAmsIndexArtistName(json,"wrong"))
        assertTrue(com.music.aria.ui.amsGenrePortraitNominations("thrash metal").contains("Metallica"))
    }
    @Test fun auditedRoomLabelsAndFutureDatesAreTyped(){
        val curator=AppleMusicWebCuratorRef("988658197","br","Apple Music K-pop")
        fun room(title:String)=AppleMusicWebRoomRef("br",null,"456",title,curator.id)
        assertEquals(AppleMusicWebKind.SONG,amsCuratorExtraShelf(room("Faixas em destaque"))?.kind)
        assertEquals(AppleMusicWebKind.SONG,amsCuratorExtraShelf(room("Melhores músicas novas"))?.kind)
        assertEquals(AppleMusicWebKind.PLAYLIST,amsCuratorExtraShelf(room("Set Lists "))?.kind)
        assertEquals(AppleMusicWebKind.ALBUM,amsCuratorExtraShelf(room("Os 100 melhores álbuns: destaques"))?.kind)
        assertNull(amsCuratorExtraShelf(room("Vídeos")))
    }
    @Test fun typedStationContinuationIsNotLost(){
        val card=com.music.aria.data.model.ShelfItem("Estação","",null,null,"apple_music_web:br:station:ra.123",
            appleStoreUrl="https://music.apple.com/br/station/rock/ra.123")
        val rejected=card.copy(browseId="apple_music_web:us:station:ra.123")
        val paging=AmsEditorialPaging(additionalByHeading=mapOf("Estações" to listOf(card,rejected)))
        val shelf=amsGenreWithPlaylistContinuation(emptyList(),paging).single()
        assertEquals(CatalogShelfRole.GENRE_STATIONS,shelf.catalogRole)
        assertEquals(listOf(card),shelf.items)
    }

    @Test fun datedNativeLaunchesExcludeOldFutureAndPartialDates(){
        val today=java.time.LocalDate.of(2026,12,27)
        assertEquals(today,amsRecentCompleteDate("2026-12-27",today))
        assertEquals(today.minusDays(180),amsRecentCompleteDate(today.minusDays(180).toString(),today))
        assertNull(amsRecentCompleteDate(today.minusDays(181).toString(),today))
        assertNull(amsRecentCompleteDate("2026-12-28",today))
        assertNull(amsRecentCompleteDate("2026-12",today))
    }
    @Test fun nativeSearchContinuationKeepsExactLabelKindAndCursor():Unit=runBlocking{
        val g=gate(editorial,search)
        val calls=mutableListOf<String>()
        val session=AppleMusicWebNativeCatalogSession({g}){owner->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport{_,path,args->
                calls+=path
                when(path){
                    "/v1/catalog/br/genres"->"""{"data":[{"id":"123","type":"genres","attributes":{"name":"Native Test"}}]}"""
                    "/v1/catalog/br/search"->{
                        assertEquals("Native Test",args["term"]);assertEquals("albums",args["types"])
                        assertEquals("25",args["offset"])
                        """{"results":{"albums":{"data":[{"id":"456","type":"albums","attributes":{"name":"Verified album","artistName":"Artist","genreNames":["Native Test"]}},{"id":"457","type":"albums","attributes":{"name":"Other","genreNames":["Unrelated"]}}],"next":"/v1/catalog/br/search?term=Native%20Test&types=albums&offset=50"}}}"""
                    }
                    else->error("unexpected path "+path)
                }
            }),owner)
        }
        val cursor="/v1/catalog/br/search?term=Native%20Test&types=albums&offset=25"
        val request=AmsEditorialRequest.SearchGenre("ams-native:123","123","Native Test","br",AppleMusicWebKind.ALBUM,cursor)
        assertTrue(session.nextEditorial(request.copy(tag="ams-native:999")) is ProviderCallResult.Failed)
        assertTrue(session.nextEditorial(request.copy(visited=setOf(cursor))) is ProviderCallResult.Failed)
        val out=(session.nextEditorial(request) as ProviderCallResult.Success).value as AppleMusicWebOutcome.Complete
        assertEquals(listOf("Verified album"),out.value.shelves.single().items.map{it.title})
        val next=out.value.pending.single() as AmsEditorialRequest.SearchGenre
        assertTrue(cursor in next.visited);assertTrue(next.cursor.endsWith("offset=50"))
        assertEquals(listOf("/v1/catalog/br/genres","/v1/catalog/br/search"),calls)
    }

    @Test fun spatialRoomUsesSingleCursorForTypedAlbumsAndPlaylists():Unit=runBlocking{
        val g=gate(editorial)
        val curator=AppleMusicWebCuratorRef("976439545","br","Apple Music Rock")
        val room=AppleMusicWebRoomRef("br",null,"456","Rock in Spatial Audio",curator.id)
        val cursor="/v1/editorial/br/rooms/456/contents?offset=20"
        var calls=0
        val session=AppleMusicWebNativeCatalogSession({g}){owner->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport{_,path,args->
                calls++
                assertEquals("/v1/editorial/br/rooms/456/contents",path)
                assertEquals("20",args["offset"])
                """{"data":[
                {"id":"123","type":"albums","attributes":{"name":"Album","artistName":"Artist"}},
                {"id":"pl.123456","type":"playlists","attributes":{"name":"Playlist","artwork":{"url":"https://is1-ssl.mzstatic.com/image/thumb/Music116/v4/example/{w}x{h}bb.jpg","width":600,"height":600}}},
                {"id":"456","type":"music-videos","attributes":{"name":"Not audio"}}],
                "next":"/v1/editorial/br/rooms/456/contents?offset=40"}"""
            }),owner)
        }
        // Use the actual Rock curator identity known by the source directory.
        val exactCurator=curator.copy(id=appleMusicWebPublicCuratorReference("br","rock")?:curator.id)
        val exactRoom=room.copy(curatorId=exactCurator.id)
        val request=AmsEditorialRequest.MixedRoom(AppleMusicWebRoomContinuation(exactRoom,cursor),exactCurator,"rock")
        assertTrue(session.nextEditorial(request.copy(position=request.position.copy(visited=setOf(cursor)))) is ProviderCallResult.Failed)
        val result=session.nextEditorial(request)
        assertTrue(result is ProviderCallResult.Success)
        val page=((result as ProviderCallResult.Success).value as AppleMusicWebOutcome.Complete).value
        assertEquals(1,calls)
        assertEquals(listOf("Album","Playlist"),page.shelves.single().items.map{it.title})
        assertEquals(CatalogShelfRole.GENRE_SPATIAL_COLLECTIONS,page.shelves.single().catalogRole)
        assertTrue((page.pending.single() as AmsEditorialRequest.MixedRoom).position.cursor!!.endsWith("offset=40"))
        assertFalse(page.shelves.single().items.any{it.videoId!=null})
    }

    @Test fun artworkUpcRetainsOnlyIndependentlyVerifiedPositiveLinks():Unit=runBlocking{
        val g=gate(editorial)
        val first="00036000291452";val second="00012345678905"
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport{_,path,_->
            assertEquals("/v1/catalog/br/albums",path)
            """{"data":[
                {"id":"123","type":"albums","attributes":{"name":"Verified","artistName":"Artist","upc":"036000291452"}},
                {"id":"456","type":"albums","attributes":{"name":"Conflicting","artistName":"Artist","upc":"036000291452"}}],
                "meta":{"filters":{"upc":{"$first":[{"id":"123","type":"albums","href":"/v1/catalog/br/albums/123"}],
                "$second":[{"id":"456","type":"albums","href":"/v1/catalog/br/albums/456"}]}}}}"""
        }),g)
        val strict=gateway.filteredIdentityMetadata(AppleMusicWebKind.ALBUM,"upc",listOf(first,second),"br")
        assertTrue(strict is ProviderCallResult.Failed)
        val positive=gateway.filteredIdentityMetadata(AppleMusicWebKind.ALBUM,"upc",listOf(first,second),"br",positiveArtworkOnly=true)
        val batch=((positive as ProviderCallResult.Success).value.outcome as AppleMusicWebOutcome.Complete).value
        assertEquals(listOf("123"),batch.rows.map{it.item.id})
        assertEquals(listOf("123"),batch.requestedLinks[first])
        assertEquals(emptyList<String>(),batch.requestedLinks[second])
        assertTrue(batch.truncated)
    }
    @Test fun editorialTextNeverRendersHtmlOrScripts(){
        assertEquals("Plain & readable\nNext",appleMusicWebPlainEditorialText("<p>Plain &amp; <b>readable</b></p><p>Next</p>"))
        assertNull(appleMusicWebPlainEditorialText("<script>unsafe</script>"))
        assertNull(appleMusicWebPlainEditorialText(" "))
        assertEquals("Name",appleMusicWebPlainEditorialText("Name"))
    }

    @Test fun similarArtistsContinueAcrossOverlapsWithoutForeignOrSelfLinks() {
        val root = AppleMusicWebItem("10",AppleMusicWebKind.ARTIST,"br","Artist")
        val first = (11..35).map { root.copy(id=it.toString(),title="Artist $it") }
        val next = root.copy(id="36",title=first.first().title)
        val merged = mergeAmsSimilarArtists(root,first,listOf(
            first.last().copy(title="Changed"),root,root.copy(id="37",storefront="us"),
            root.copy(id="38",kind=AppleMusicWebKind.ALBUM),next,
        ))
        assertEquals(first + next,merged)
        assertEquals(merged,mergeAmsSimilarArtists(root,merged,listOf(next)))
    }
}
