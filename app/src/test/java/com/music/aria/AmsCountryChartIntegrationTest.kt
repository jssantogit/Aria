package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class AmsCountryChartIntegrationTest {
    private val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val apple = BuiltInProviderKeys.ITUNES
    private val charts = ProviderCapability.CHART_MOST_PLAYED
    private val editorial = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private fun policy(vararg order: ProviderKey) = ProviderCapabilityPolicy(
        listOf(ProviderDescriptor(ams,setOf(charts,editorial),ProviderReadiness.READY),
            ProviderDescriptor(apple,setOf(charts),ProviderReadiness.READY)),
        mapOf(charts to order.mapIndexed { i,key -> ProviderChoice(key,true,i) }),
    )
    private val territory = knownAppleChartTerritory("br")!!
    private val song = AppleMusicWebItem("1",AppleMusicWebKind.SONG,"br","Song",
        artistName="Artist",storeUrl="https://music.apple.com/br/song/song/1")

    @Test fun sourceRankGapsAndNativeIdentityArePreserved() {
        val invalid = song.copy(id="2",storeUrl="https://music.apple.com/us/song/song/2")
        val third = song.copy(id="3",storeUrl="https://music.apple.com/br/song/song/3")
        val result = projectAmsCountryChart(territory,false,listOf(song,invalid,third),123L)
            as AmsCountryChartResult.Songs
        assertEquals(listOf(1,3),result.chart.songs.map { it.position })
        assertEquals(listOf(song.scopedId,third.scopedId),result.chart.songs.map { it.songBrowseId })
        assertEquals(3,result.chart.sourceRowCount)
        assertNull(projectAmsCountryChart(territory,false,listOf(song,song),123L))
        assertNull(projectAmsCountryChart(territory,false,listOf(song.copy(storefront="us")),123L))
        val album = song.copy(kind=AppleMusicWebKind.ALBUM,
            storeUrl="https://music.apple.com/br/album/album/1")
        val albums = projectAmsCountryChart(territory,true,listOf(album),123L) as AmsCountryChartResult.Albums
        assertEquals(album.scopedId,albums.chart.albums.single().albumBrowseId)
    }

    @Test fun songChartPreviewRequiresExactIdentityAndSourceEvidence() {
        val verified = song.copy(previewUrl="https://audio-ssl.itunes.apple.com/sample.m4a")
        val absent = song.copy(id="2",storeUrl="https://music.apple.com/br/song/song/2")
        val chart = (projectAmsCountryChart(territory,false,listOf(verified,absent),123L)
            as AmsCountryChartResult.Songs).chart
        val first = chart.songs.first()
        assertTrue(first.hasAudioPreview)
        assertTrue(requireNotNull(amsCountryChartPreview(first)).isAudioPreview)
        assertNull(amsCountryChartPreview(chart.songs.last()))
        assertNull(amsCountryChartPreview(first.copy(nativeBrowseId="itunes:br:track:1")))
        assertNull(amsCountryChartPreview(first.copy(country="us")))
        assertNull(amsCountryChartPreview(first.copy(songId=3)))
        assertNull(amsCountryChartPreview(first.copy(hasAudioPreview=false)))
    }

    @Test fun chartSongPlaybackReferenceKeepsExactProviderScopedIdentity() {
        val amsRow = AppleChartSong(
            position = 1, songId = 44, country = "br", title = "Magnetic",
            artistName = "ILLIT", artworkUrl = null,
            officialUrl = "https://music.apple.com/br/album/magnetic/1?i=44",
            nativeBrowseId = "apple_music_web:br:song:44", hasAudioPreview = false,
        )
        val amsReference = appleChartCatalogTrackReference(amsRow, ams)!!
        assertEquals("apple_music_web", amsReference.providerKey)
        assertEquals(amsRow.songBrowseId, amsReference.externalId)

        val itunesRow = amsRow.copy(nativeBrowseId = null)
        val itunesReference = appleChartCatalogTrackReference(itunesRow, apple)!!
        assertEquals("itunes", itunesReference.providerKey)
        assertEquals("itunes:br:track:44", itunesReference.externalId)

        assertNull(appleChartCatalogTrackReference(amsRow, apple))
        assertNull(appleChartCatalogTrackReference(itunesRow, ams))
        assertNull(appleChartCatalogTrackReference(
            amsRow.copy(nativeBrowseId = "apple_music_web:us:song:44"), ams,
        ))
        assertNull(appleChartCatalogTrackReference(
            itunesRow.copy(nativeBrowseId = "apple_music_web:br:song:44"), apple,
        ))
        assertNull(appleChartCatalogTrackReference(itunesRow.copy(country = "zz"), apple))
    }

    @Test fun chartPlaybackRetainsSourceMetadataForCorroboratedLocalResolution() {
        val source = song.copy(durationMillis = 180_000L, isrc = "USABC2600001",
            albumName = "Album", trackNumber = 2)
        val chart = (projectAmsCountryChart(territory, false, listOf(source), 123L)
            as AmsCountryChartResult.Songs).chart
        val row = chart.songs.single()
        val reference = requireNotNull(appleChartCatalogTrackReference(row, ams))
        assertEquals(180_000L, reference.durationMs)
        assertEquals("USABC2600001", reference.isrc)
        assertEquals("Album", reference.albumTitle)
        assertEquals(2, reference.trackNumber)
        val noEvidence = requireNotNull(appleChartCatalogTrackReference(
            row.copy(nativeBrowseId = null, durationMs = null, isrc = null,
                albumTitle = null, trackNumber = null), apple,
        ))
        assertNull(noEvidence.durationMs)
        assertNull(noEvidence.isrc)
        assertNull(noEvidence.albumTitle)
        assertNull(noEvidence.trackNumber)
    }

    @Test fun albumChartCollectionKeepsRankGapsAndExactCards() {
        val first = song.copy(kind=AppleMusicWebKind.ALBUM,storeUrl="https://music.apple.com/br/album/album/1")
        val invalid = first.copy(id="2",storeUrl="https://music.apple.com/us/album/album/2")
        val third = first.copy(id="3",title="Third",storeUrl="https://music.apple.com/br/album/album/3")
        val source = (projectAmsCountryChart(territory,true,listOf(first,invalid,third),123L) as AmsCountryChartResult.Albums).chart
        val collection = projectAmsAlbumChartCollection(source)!!
        assertEquals(listOf(first.scopedId,third.scopedId),collection.shelf.items.map { it.browseId })
        assertEquals(listOf(1,3),collection.shelf.items.map { collection.ranks[it.browseId] })
        assertEquals(listOf("Song","Third"),collection.shelf.items.map { it.title })
        assertEquals(listOf("Artist","Artist"),collection.shelf.items.map { it.subtitle })
        val home=projectAmsBrazilHomeAlbumChart(source,1)!!
        assertEquals("Álbuns mais ouvidos no Brasil",home.title)
        assertEquals(com.music.aria.data.model.CatalogShelfRole.HOME_BR_ALBUM_CHART,home.catalogRole)
        assertEquals(listOf(collection.shelf.items.first()),home.items)
        assertEquals(collection.shelf.items,projectAmsBrazilHomeAlbumChart(source)?.items)
        assertNull(projectAmsBrazilHomeAlbumChart(source.copy(albums=source.albums.reversed())))
        assertNull(projectAmsAlbumChartCollection(source.copy(albums=source.albums.reversed())))
        assertNull(projectAmsAlbumChartCollection(source.copy(albums=listOf(source.albums.first().copy(nativeBrowseId="itunes:br:album:1")))))
    }

    @Test fun providerPriorityAndRouteDoNotAliasItunes() {
        val gate = ProviderPolicyGate(policy(ams,apple))
        assertEquals(ams,preferredAppleChartProvider(gate))
        val shelf = canonicalCountryChartShelf(true,provider=ams)!!
        assertEquals(20,shelf.items.size)
        assertEquals(territory,parseCanonicalAppleChartRoute(shelf.items[0].browseId,ams,false))
        assertNull(parseCanonicalAppleChartRoute(shelf.items[0].browseId,apple,false))
        assertNull(parseCanonicalAppleChartRoute(shelf.items[1].browseId,ams,false))
        gate.replace(policy(apple,ams))
        assertEquals(apple,preferredAppleChartProvider(gate))
        gate.replace(policy())
        assertNull(preferredAppleChartProvider(gate))
    }

    @Test fun dailyDirectoryProjectsRealPlaylistInsteadOfSyntheticSongChart() {
        val ref = AppleMusicWebDailyChartRef("pl.123456","Top 100: Brazil",
            "https://is1-ssl.mzstatic.com/image/thumb/Music/a/{w}x{h}bb.jpg")
        val tiles = projectAmsDailyChartDirectory(listOf(ref))
        assertEquals(1,tiles.size)
        assertEquals("apple_music_web:br:playlist:pl.123456",tiles.single().card.browseId)
        assertNotNull(tiles.single().card.thumbnailUrl)
        val shelf = canonicalAmsChartShelf(tiles)
        assertEquals(1,shelf.items.size)
        assertEquals(tiles.single().card,shelf.items.first())
        assertTrue(shelf.items.all { AppleMusicWebNativeRoute.parse(it.browseId)?.kind == AppleMusicWebKind.PLAYLIST })
        assertTrue(projectAmsDailyChartDirectory(listOf(ref,ref.copy(id="pl.654321"))).isEmpty())
    }

    @Test fun dailyChartDirectoryDoesNotSurviveCapabilityRevocation(): Unit = runBlocking {
        val gate = ProviderPolicyGate(policy(ams))
        val tiles = projectAmsDailyChartDirectory(listOf(AppleMusicWebDailyChartRef("pl.123456","Top 100: Brazil")))
        val controller = AmsDailyChartDirectoryController(this,{gate},{ ProviderCallResult.Success(tiles) })
        controller.load(); yield()
        assertEquals(tiles,controller.tiles.value)
        assertEquals(tiles.single(),controller.tile(tiles.single().card.browseId))
        gate.replace(policy())
        assertNull(controller.tile(tiles.single().card.browseId))
        controller.purgeRevoked()
        assertTrue(controller.tiles.value.isEmpty())
    }

    @Test fun chartSessionFollowsUpstreamCursorAndRequiresOwnCapability(): Unit = runBlocking {
        val gate = ProviderPolicyGate(policy(ams))
        val requests = mutableListOf<String?>()
        val native = AppleMusicWebNativeCatalogSession({gate}) { g ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { capability,path,args ->
                assertEquals(charts,capability)
                assertEquals("/v1/catalog/br/charts",path)
                requests += args["offset"]
                val id = if (args["offset"] == "7") "3" else "1"
                val next = if (id == "1") ",\"next\":\"/v1/catalog/br/charts?types=songs&chart=most-played&offset=7\"" else ""
                """{"results":{"songs":[{"chart":"most-played","data":[{"id":"$id","type":"songs",
                  "attributes":{"name":"Song $id","artistName":"Artist","url":"https://music.apple.com/br/song/song/$id"}}]$next}]}}"""
            }),g)
        }
        val result = (native.countryChart("br",false) as ProviderCallResult.Success).value as AmsCountryChartResult.Songs
        assertEquals(listOf(null,"7"),requests)
        assertEquals(listOf(1,2),result.chart.songs.map { it.position })
        assertEquals(listOf(1L,3L),result.chart.songs.map { it.songId })
        gate.replace(policy())
        assertEquals(ProviderCallResult.Denied,native.countryChart("br",false))
        assertEquals(2,requests.size)
    }

    private fun albumChartBody(ids: List<Int>,next: String? = null): String {
        val data = ids.joinToString(",") { id ->
            """{"id":"$id","type":"albums","attributes":{"name":"Album $id","artistName":"Artist",
            "url":"https://music.apple.com/br/album/album/$id"}}"""
        }
        val cursor = next?.let { ",\"next\":\"$it\"" }.orEmpty()
        return """{"results":{"albums":[{"chart":"most-played","data":[$data]$cursor}]}}"""
    }

    @Test fun albumChartPrefersOneAtomicTop100Response(): Unit = runBlocking {
        val gate = ProviderPolicyGate(policy(ams))
        val calls = mutableListOf<Map<String,String>>()
        val native = AppleMusicWebNativeCatalogSession({gate}) { g ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,_,args ->
                calls += args
                albumChartBody((1..100).toList())
            }),g)
        }
        val result = (native.countryChart("br",true) as ProviderCallResult.Success).value as AmsCountryChartResult.Albums
        assertEquals(1,calls.size)
        assertEquals("100",calls.single()["limit"])
        assertEquals((1..100).toList(),result.chart.albums.map { it.position })
    }

    @Test fun rejectedLargePageUsesOnlySourceIssuedSmallerCursor(): Unit = runBlocking {
        val gate = ProviderPolicyGate(policy(ams))
        val calls = mutableListOf<Pair<String?,String?>>()
        val native = AppleMusicWebNativeCatalogSession({gate}) { g ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,_,args ->
                calls += args["limit"] to args["offset"]
                if (args["limit"] == "100") throw AppleMusicWebHttpException(400)
                if (args["offset"] == null) albumChartBody(listOf(1),
                    "/v1/catalog/br/charts?types=albums&chart=most-played&offset=25&limit=25")
                else albumChartBody(listOf(2))
            }),g)
        }
        val result = (native.countryChart("br",true) as ProviderCallResult.Success).value as AmsCountryChartResult.Albums
        assertEquals(listOf("100" to null,"25" to null,"25" to "25"),calls)
        assertEquals(listOf(1L,2L),result.chart.albums.map { it.albumId })
    }

    @Test fun overlappingPagesRestartFromOriginWithoutMergingSnapshots(): Unit = runBlocking {
        val gate = ProviderPolicyGate(policy(ams))
        val requests = mutableListOf<String?>()
        val cursor = "/v1/catalog/br/charts?types=albums&chart=most-played&offset=25&limit=25"
        val native = AppleMusicWebNativeCatalogSession({gate}) { g ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,_,args ->
                requests += args["offset"]
                when (requests.size) {
                    1 -> albumChartBody(listOf(1,2),cursor)
                    2 -> albumChartBody(listOf(2,3))
                    3 -> albumChartBody(listOf(5,6),cursor)
                    4 -> albumChartBody(listOf(7,8))
                    else -> error("Unexpected retry")
                }
            }),g)
        }
        val result = (native.countryChart("br",true) as ProviderCallResult.Success).value as AmsCountryChartResult.Albums
        assertEquals(listOf(null,"25",null,"25"),requests)
        assertEquals(listOf(5L,6L,7L,8L),result.chart.albums.map { it.albumId })
        assertEquals(listOf(1,2,3,4),result.chart.albums.map { it.position })
    }

    @Test fun persistentOverlapNeverPublishesRenumberedRanking(): Unit = runBlocking {
        val gate = ProviderPolicyGate(policy(ams))
        var calls = 0
        val native = AppleMusicWebNativeCatalogSession({gate}) { g ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebTransport { _,_,args ->
                calls++
                if (args["offset"] == null) albumChartBody(listOf(1,2),
                    "/v1/catalog/br/charts?types=albums&chart=most-played&offset=25&limit=25")
                else albumChartBody(listOf(2,3))
            }),g)
        }
        val result = native.countryChart("br",true)
        assertTrue(result is ProviderCallResult.Failed)
        assertEquals("Overlapping chart pages",(result as ProviderCallResult.Failed).cause.message)
        assertEquals(4,calls)
    }

    @Test fun controllerDoesNotPublishRevokedChartSnapshots(): Unit = runBlocking {
        val gate = ProviderPolicyGate(policy(ams))
        val result = projectAmsCountryChart(territory,false,listOf(song),123L)!!
        val controller = AmsCountryChartController(this,{gate},{ _,_ -> ProviderCallResult.Success(result) })
        val key = AmsCountryChartKey("br",false)
        controller.load("br",false); yield()
        assertTrue(controller.snapshots.value[key] is UiState.Success)
        assertTrue(controller.isCurrent(key))
        val row = (result as AmsCountryChartResult.Songs).chart.songs.single()
        assertTrue(controller.containsSong("br",row))
        assertFalse(controller.containsSong("us",row))
        assertFalse(controller.containsSong("br",row.copy(title="Changed")))
        gate.replace(policy())
        assertFalse(controller.isCurrent(key))
        assertFalse(controller.containsSong("br",row))
        controller.purgeRevoked()
        assertTrue(controller.snapshots.value.isEmpty())
    }
}
