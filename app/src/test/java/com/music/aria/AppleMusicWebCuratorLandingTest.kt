package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.ui.CatalogDecisionTrace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppleMusicWebCuratorLandingTest {
    private val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val search = ProviderCapability.CATALOG_SEARCH
    private val editorial = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private fun policy(vararg caps: ProviderCapability) = ProviderCapabilityPolicy(
        listOf(ProviderDescriptor(key,setOf(search,editorial),ProviderReadiness.READY)),
        caps.associateWith { listOf(ProviderChoice(key,true,0)) },
    )
    private val detail = """{"data":[{"id":"976439585","type":"apple-curators","attributes":{"name":"Apple Music Soul e funk"},
      "relationships":{"grouping":{"data":[{"relationships":{"tabs":{"data":[{"relationships":{"children":{"data":[
      {"attributes":{"name":"Lançamentos recentes"},"relationships":{"room":{"data":[{"id":"456","type":"rooms"}]}}},
      {"attributes":{"name":"Playlists"},"relationships":{"room":{"data":[{"id":"789","type":"rooms"}]}}}
      ]}}}]}}}]}}}]}"""
    private val first = """{"data":[
        {"id":"1","type":"albums","attributes":{"name":"Combined","genreNames":["R&B/Soul"]}},
        {"id":"2","type":"albums","attributes":{"name":"Funk","genreNames":["Funk"]}}
        ],"next":"/v1/editorial/br/rooms/456/contents?offset=25"}"""
    private val second = """{"data":[
        {"id":"1","type":"albums","attributes":{"name":"Combined","genreNames":["Soul"]}},
        {"id":"3","type":"albums","attributes":{"name":"Another","genreNames":["R&B/Soul"]}}
        ]}"""

    @Test fun boundedLandingUsesEditorialProofAndDeduplicatesAcrossPages() = runBlocking {
        val requests = mutableListOf<String>()
        val gate = ProviderPolicyGate(policy(editorial))
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { cap,path,args ->
            assertEquals(editorial,cap)
            requests += path
            when (path) {
                "/v1/catalog/br/apple-curators/976439585" -> detail
                "/v1/editorial/br/rooms/456/contents" -> if (args["offset"] == "25") second else first
                else -> error("Unexpected path")
            }
        })
        val gateway = AppleMusicWebEditorialGateway(catalog,gate)
        val result = (gateway.curatedGenreLanding("soul","br") as ProviderCallResult.Success).value.outcome as AppleMusicWebOutcome.Complete
        val landing = result.value
        assertEquals("public_reference",landing.provenance)
        assertEquals("denied",landing.searchReason)
        assertEquals(listOf("1","3"),landing.albums.map { it.item.id })
        assertEquals(1,landing.exactLabels)
        assertEquals(1,landing.combinedLabels)
        assertEquals(3,landing.distinctCandidates)
        assertEquals(1,landing.rejectedDistinct)
        assertEquals(4,landing.sourceRows)
        assertEquals(2,landing.roomReads)
        assertFalse(landing.bounded)
        assertEquals(3,requests.size)
        assertTrue(landing.albums.all { it.room.curatorId == "976439585" })
    }

    @Test fun sharedCuratorDefersTwoSparsePagesWithoutDiscardingNextCursor() = runBlocking {
        val gate = ProviderPolicyGate(policy(editorial))
        val offsets = mutableListOf<String?>()
        val traceRows = mutableListOf<Map<String,String>>()
        val priorSink = CatalogDecisionTrace.sink
        CatalogDecisionTrace.sink = object : CatalogDecisionTrace.Sink {
            override fun enabled() = true
            override fun detailEnabled() = true
            override fun record(fields: Map<String,String>) { traceRows += fields }
        }
        try {
            val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,path,args ->
                when (path) {
                    "/v1/catalog/br/apple-curators/976439585" -> detail
                    "/v1/editorial/br/rooms/456/contents" -> {
                        val offset = args["offset"]
                        offsets += offset
                        when (offset) {
                            null -> """{"data":[{"id":"11","type":"albums","attributes":{"name":"Funk","genreNames":["Funk"]}}],"next":"/v1/editorial/br/rooms/456/contents?offset=25"}"""
                            "25" -> """{"data":[{"id":"12","type":"albums","attributes":{"name":"Funk again","genreNames":["Funk"]}}],"next":"/v1/editorial/br/rooms/456/contents?offset=50"}"""
                            "50" -> second
                            else -> error("Unexpected offset")
                        }
                    }
                    else -> error("Unexpected path")
                }
            }),gate)
            val flow = requireNotNull(CatalogDecisionTrace.begin(key,null,"curated_landing","soul"))
            val landing = CatalogDecisionTrace.within(flow) {
                ((gateway.curatedGenreLanding("soul","br") as ProviderCallResult.Success)
                    .value.outcome as AppleMusicWebOutcome.Complete).value
            }
            assertEquals(2,landing.roomReads)
            assertTrue(landing.albums.isEmpty())
            assertTrue(landing.bounded)
            val continuation = landing.continuations.single()
            assertEquals("/v1/editorial/br/rooms/456/contents?offset=50",continuation.cursor)
            assertEquals(setOf("/v1/editorial/br/rooms/456/contents?offset=25"),continuation.visited)

            val pageEvents = traceRows.filter {
                it["stage"] == "ams_curator_page" &&
                    it["reason"] in setOf("no_new_verified_albums","verified_albums")
            }
            assertEquals(2,pageEvents.size)
            assertEquals(listOf("1","2"),pageEvents.map { it["count_consecutive_empty"] })
            assertEquals(listOf("0","0"),pageEvents.map { it["count_new_albums"] })
            assertEquals(listOf("1","1"),pageEvents.map { it["count_source_rows"] })
            assertEquals(listOf("0","0"),pageEvents.map { it["count_excluded_rows"] })
            assertEquals(listOf("1","1"),pageEvents.map { it["count_parsed_rows"] })
            assertEquals(listOf("true","true"),pageEvents.map { it["count_has_next"] })
            assertNotNull(pageEvents.first()["roomRef"])
            assertEquals(pageEvents.first()["roomRef"],pageEvents.last()["roomRef"])
            assertNull(pageEvents.first()["cursorRef"])
            assertNotNull(pageEvents.first()["nextCursorRef"])
            assertEquals(pageEvents.first()["nextCursorRef"],pageEvents.last()["cursorRef"])
            assertNotNull(pageEvents.last()["nextCursorRef"])
            val parserEvents = traceRows.filter {
                it["stage"] == "room_parser" && it["reason"] == "decoded"
            }
            assertEquals(2,parserEvents.size)
            assertEquals(pageEvents.first()["roomRef"],parserEvents.first()["roomRef"])
            assertEquals(pageEvents.first()["nextCursorRef"],parserEvents.first()["nextCursorRef"])
            assertEquals(pageEvents.first()["nextCursorRef"],parserEvents.last()["cursorRef"])
            assertFalse(traceRows.any { fields -> fields.values.any { it == "456" } })
            assertFalse(traceRows.any { fields -> fields.values.any { it.contains("/v1/editorial") } })

            val deferred = traceRows.single {
                it["stage"] == "ams_curator_page" && it["reason"] == "sparse_room_deferred"
            }
            assertEquals("2",deferred["count_consecutive_empty"])
            assertEquals("true",deferred["count_cursor_preserved"])
            val summary = traceRows.single {
                it["stage"] == "ams_curator" && it["reason"] == "projected"
            }
            assertEquals("2",summary["attempts"])
            assertEquals("2",summary["inputCount"])
            assertEquals("2",summary["count_pages_parsed"])
            assertEquals("2",summary["count_parsed_rows"])
            assertEquals("0",summary["outputCount"])
            assertEquals("0",summary["count_new_albums"])
            assertEquals("1",summary["count_rooms_without_yield"])
            assertEquals("1",summary["count_rooms_deferred"])
            assertEquals("1",summary["count_continuations"])
            val rejectionSummary = traceRows.single {
                it["stage"] == "ams_curator_rejections" && it["reason"] == "aggregated"
            }
            assertEquals("2",rejectionSummary["count_no_exact_genre"])
            assertEquals("0",rejectionSummary["count_wrong_kind"])

            val page = ((gateway.roomContents(continuation.room,AppleMusicWebKind.ALBUM,cursor=continuation.cursor)
                as ProviderCallResult.Success).value.outcome as AppleMusicWebOutcome.Complete).value
            assertEquals(listOf("1","3"),page.items.map { it.id })
            assertEquals(listOf(null,"25","50"),offsets)
        } finally {
            CatalogDecisionTrace.sink = priorSink
        }
    }

    @Test fun searchOnlyCannotReadEditorialAndRevocationSuppressesInFlightLanding() = runBlocking {
        var calls = 0
        val gate = ProviderPolicyGate(policy(search))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { _,path,_ ->
            calls++
            when (path) {
                "/v1/catalog/br/apple-curators/976439585" -> detail
                "/v1/editorial/br/rooms/456/contents" -> {
                    entered.complete(Unit)
                    release.await()
                    second
                }
                else -> error("Unexpected path")
            }
        })
        val gateway = AppleMusicWebEditorialGateway(catalog,gate)
        assertEquals(ProviderCallResult.Denied,gateway.curatedGenreLanding("soul","br"))
        assertEquals(0,calls)
        gate.replace(policy(editorial))
        val reading = async { gateway.curatedGenreLanding("soul","br") }
        entered.await()
        gate.replace(policy(search))
        release.complete(Unit)
        assertEquals(ProviderCallResult.Stale,reading.await())
    }

    @Test fun unresolvedRoomIsPartialAndNeverPretendsToBeComplete() = runBlocking {
        val gate = ProviderPolicyGate(policy(editorial))
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,path,_ ->
            if (path.endsWith("/976439585")) detail else """{"data":[{"id":"1","type":"albums"}]}"""
        }),gate)
        val result = (gateway.curatedGenreLanding("soul","br") as ProviderCallResult.Success).value.outcome
        assertTrue(result is AppleMusicWebOutcome.Partial)
        assertEquals(1,(result as AppleMusicWebOutcome.Partial).value.roomFailures)
        assertTrue(result.value.albums.isEmpty())
    }

    @Test fun curatorArtistRoomAcceptsOnlyArtistResourcesAndNativeCursor() = runBlocking {
        val gate = ProviderPolicyGate(policy(editorial))
        val room = AppleMusicWebRoomRef("br","976439585","456","Artistas que amamos")
        val requests = mutableListOf<Map<String,String>>()
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { cap,path,args ->
            assertEquals(editorial,cap)
            assertEquals("/v1/editorial/br/rooms/456/contents",path)
            requests += args
            if (args["offset"] == "12") """{"data":[{"id":"3","type":"artists","attributes":{"name":"Second artist"}}]}"""
            else """{"data":[{"id":"1","type":"artists","attributes":{"name":"Artist"}},{"id":"2","type":"albums","attributes":{"name":"Album"}}],"next":"/v1/editorial/br/rooms/456/contents?offset=12"}"""
        })
        val gateway = AppleMusicWebEditorialGateway(catalog,gate)
        val first = (gateway.roomContents(room,AppleMusicWebKind.ARTIST,12) as ProviderCallResult.Success)
            .value.outcome as AppleMusicWebOutcome.Complete
        assertEquals(listOf("1"),first.value.items.map { it.id })
        assertEquals(AppleMusicWebKind.ARTIST,first.value.items.single().kind)
        val second = (gateway.roomContents(room,AppleMusicWebKind.ARTIST,12,first.value.nextCursor) as ProviderCallResult.Success)
            .value.outcome as AppleMusicWebOutcome.Complete
        assertEquals(listOf("3"),second.value.items.map { it.id })
        assertEquals(2,requests.size)
    }


    @Test fun albumMetadataRequestsAndValidatesNativeArtistLinkage() = runBlocking {
        val gate=ProviderPolicyGate(policy(editorial))
        val catalog=AppleMusicWebCatalog(AppleMusicWebTransport { cap,path,args ->
            assertEquals(editorial,cap)
            assertEquals("/v1/catalog/br/albums",path)
            assertEquals("artists",args["include"])
            assertEquals("1,2,3,4",args["ids"])
            """{"data":[
            {"id":"1","type":"albums","attributes":{"name":"First"},"relationships":{"artists":{"data":[{"id":"10","type":"artists"}]}}},
            {"id":"2","type":"albums","attributes":{"name":"Second","artistId":"11"},"relationships":{"artists":{"data":[{"id":"12","type":"artists"}]}}},
            {"id":"3","type":"albums","attributes":{"name":"Third"},"relationships":{"artists":{"data":[{"id":"13","type":"artists"},{"id":"14","type":"artists"}]}}},
            {"id":"4","type":"albums","attributes":{"name":"Fourth","artistId":"15"}}
            ]}"""
        })
        val result=(AppleMusicWebEditorialGateway(catalog,gate).linkedAlbumMetadata(listOf("1","2","3","4"),"br")
            as ProviderCallResult.Success).value.outcome as AppleMusicWebOutcome.Complete
        assertEquals(listOf("10",null,null,"15"),result.value.map { it.artistId })
    }

}
