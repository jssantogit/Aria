package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class AppleMusicWebEditorialUiSessionTest {
    private val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val mb = BuiltInProviderKeys.MUSICBRAINZ
    private val apple = BuiltInProviderKeys.ITUNES
    private val discogs = BuiltInProviderKeys.DISCOGS
    private val editorial = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private fun gate() = ProviderPolicyGate(ProviderCapabilityPolicy(
        listOf(ProviderDescriptor(ams,setOf(editorial),ProviderReadiness.READY)),
        mapOf(editorial to listOf(ProviderChoice(ams,true,0))),
    ))
    private val album = AppleMusicWebItem("10",AppleMusicWebKind.ALBUM,"br","Album",artistName="Artist")
    private val room = AppleMusicWebRoomRef("br",null,"123","Lançamentos recentes")
    private fun roomPage(ref: AppleMusicWebRoomRef, items: List<AppleMusicWebItem>) =
        AppleMusicWebRoomPage(ref,AppleMusicWebKind.ALBUM,items,items.size,0,0,null)
    private val shelf = HomeShelf("Lançamentos recentes",listOf(
        ShelfItem(title="Album",subtitle="Artist",thumbnailUrl=null,videoId=null,browseId=album.scopedId)
    ))

    @Test fun genreArtworkCacheIsIndependentOfLandingAndRevokedWithProvider() = runBlocking {
        val caps = setOf(editorial, ProviderCapability.CATALOG_SEARCH)
        var current: ProviderPolicyGate? = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(ams,caps,ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(ams,true,0)) },
        ))
        var calls = 0
        val cover = "https://is1-ssl.mzstatic.com/image/thumb/album/600x600bb.jpg"
        val session = AppleMusicWebEditorialUiSession(this, { current },
            { ProviderCallResult.Denied }, { _, _, _ -> ProviderCallResult.Denied },
            readGenreArtwork = { calls++; ProviderCallResult.Success(cover) })
        val genre = CanonicalExploreGenre("death metal","Death Metal","metal")
        session.loadGenreArtwork(listOf(genre))
        session.loadGenreArtwork(listOf(genre))
        assertEquals(1,calls)
        assertEquals(mapOf(genre.tag to cover),session.currentGenreArtwork())
        assertTrue(session.state.value.genres.isEmpty())
        current = null
        assertTrue(session.currentGenreArtwork().isEmpty())
        session.purgeRevoked()
        assertTrue(session.state.value.genreArtwork.isEmpty())
    }

    @Test fun explicitlyVideoOnlyPlaylistsDoNotLeakAcrossEditorialShelves() {
        val video = ShelfItem(title="BTS: vídeos essenciais",subtitle="",thumbnailUrl=null,
            videoId=null,browseId="apple_music_web:br:playlist:pl.123456")
        val audio = video.copy(title="BTS: essenciais",browseId="apple_music_web:br:playlist:pl.654321")
        val mixed = video.copy(title="Songs and videos",browseId="apple_music_web:br:playlist:pl.222222")
        val albumCard = video.copy(browseId=album.scopedId)
        assertTrue(amsExplicitVideoPlaylist(video))
        assertFalse(amsExplicitVideoPlaylist(audio))
        assertFalse(amsExplicitVideoPlaylist(mixed))
        assertFalse(amsExplicitVideoPlaylist(albumCard))
        val shelves = listOf(HomeShelf("Videos",listOf(video)),HomeShelf("Playlists",listOf(
            video.copy(title="BTS"),audio,mixed,albumCard)))
        assertEquals(listOf(audio,mixed,albumCard),amsEditorialAudioShelves(shelves).single().items)
    }

    @Test fun videoExclusionIsIndependentOfRoomOrderAndPreservesOtherCards() {
        val labeled = ShelfItem("Artist: vídeos essenciais", "", null, null,
            "apple_music_web:br:playlist:pl.123456")
        val anonymous = labeled.copy(title = "Artist")
        val excluded = labeled.copy(title = "Music", browseId = "apple_music_web:br:playlist:pl.222222")
        val untyped = labeled.copy(title = "Unknown", browseId = null)
        val input = listOf(HomeShelf("First", listOf(anonymous, excluded, untyped)),
            HomeShelf("Second", listOf(labeled)))
        assertEquals(listOf(HomeShelf("First", listOf(untyped))),
            amsEditorialAudioShelves(input, setOf(requireNotNull(excluded.browseId))))
    }

    @Test fun roomProjectionUsesOnlyExactGlobalAlbumMembership() {
        val kind = AppleMusicWebHomeShelf.RECENT_RELEASES
        val foreign = album.copy(id="11",storefront="us")
        val song = album.copy(id="12",kind=AppleMusicWebKind.SONG)
        val result = projectAppleMusicWebHomeRoom(room,roomPage(room,listOf(album,foreign,song)),"br",kind)!!
        assertEquals(listOf(album.scopedId),result.items.map { it.browseId })
        assertNull(result.items.single().videoId)
        assertNull(projectAppleMusicWebHomeRoom(room,roomPage(room,listOf(album)),"us",kind))
        val genre = room.copy(genreId="21")
        assertNull(projectAppleMusicWebHomeRoom(genre,roomPage(genre,listOf(album)),"br",kind))
        assertNull(projectAppleMusicWebHomeRoom(room,roomPage(genre,listOf(album)),"br",kind))
        assertNull(projectAppleMusicWebHomeRoom(room,roomPage(room,listOf(album)),"br",kind,setOf(album.scopedId)))
    }

    @Test fun trendingUsesOnlyExactEditorialRoomAndVerifiedSongLinks() {
        val kind = AppleMusicWebHomeShelf.TRENDING_SONGS
        val ref = room.copy(title="Músicas em alta")
        val song = AppleMusicWebItem("30",AppleMusicWebKind.SONG,"br","Song",
            artistName="Artist",storeUrl="https://music.apple.com/br/album/title/20?i=30")
        val other = song.copy(id="31",storeUrl="https://music.apple.com/br/song/title/31")
        val wrong = song.copy(id="32",storeUrl="https://music.apple.com/br/song/title/999")
        val page = AppleMusicWebRoomPage(ref,AppleMusicWebKind.SONG,
            listOf(song,wrong,album,song.copy(storefront="us")),4,0,0,null)
        val shelf = projectAppleMusicWebHomeRoom(ref,page,"br",kind)!!
        assertEquals("Músicas em alta",shelf.title)
        assertEquals(CatalogShelfRole.HOME_TRENDING_SONGS, shelf.catalogRole)
        assertEquals(listOf(song.scopedId),shelf.items.map { it.browseId })
        assertTrue(shelf.items.all { it.videoId == null })
        val foreign = ref.copy(curatorId="10")
        assertNull(projectAppleMusicWebHomeRoom(foreign,page.copy(room=foreign),"br",kind))
        val extra = projectAppleMusicWebHomeRoom(ref,page.copy(items=listOf(other)),"br",kind)!!.items
        val paging = AmsEditorialPaging(additional=extra,additionalByHeading=mapOf("Músicas em alta" to extra))
        val combined = amsHomeWithTrendingContinuation(listOf(shelf),paging).single()
        assertEquals(listOf(song.scopedId,other.scopedId),combined.items.map { it.browseId })
        val translated = shelf.copy(title = "Trending songs")
        val translatedCombined = amsHomeWithTrendingContinuation(listOf(translated), paging).single()
        assertEquals("Trending songs", translatedCombined.title)
        assertEquals(combined.items, translatedCombined.items)
        val wrongRole = shelf.copy(catalogRole = CatalogShelfRole.HOME_BEST_NEW_SONGS)
        val separated = amsHomeWithTrendingContinuation(listOf(wrongRole), paging)
        assertEquals(wrongRole, separated.first())
        assertEquals(CatalogShelfRole.HOME_TRENDING_SONGS, separated.last().catalogRole)
        assertNull(amsEditorialContinuationShelf(listOf(shelf),paging,false))
    }

    @Test fun newHomePlaylistRailsRetainTypedIdentityAndContinuation() {
        val kind = AppleMusicWebHomeShelf.UPDATED_PLAYLISTS
        val ref = room.copy(title="Playlists atualizadas")
        val playlist = AppleMusicWebItem("pl.123456",AppleMusicWebKind.PLAYLIST,"br","Playlist")
        val other = playlist.copy(id="pl.654321")
        val page = AppleMusicWebRoomPage(ref,kind.kind,listOf(playlist,album,playlist.copy(storefront="us")),3,0,0,null)
        val first = projectAppleMusicWebHomeRoom(ref,page,"br",kind)!!
        assertEquals(listOf(playlist.scopedId),first.items.map { it.browseId })
        val extra = projectAppleMusicWebHomeRoom(ref,page.copy(items=listOf(other)),"br",kind)!!.items
        val paging = AmsEditorialPaging(additional=extra,additionalByHeading=mapOf(first.title to extra))
        assertEquals(listOf(playlist.scopedId,other.scopedId),
            amsHomeWithTrendingContinuation(listOf(first),paging).single().items.map { it.browseId })
        assertNull(projectAppleMusicWebHomeRoom(ref.copy(curatorId="1"),page,"br",kind))
    }

    @Test fun extraGenreRailsRequireCuratorAndRetainTheirHeading() {
        val curator = AppleMusicWebCuratorRef("976439543","br","Apple Music Metal")
        val ref = room.copy(curatorId=curator.id,title="Álbuns essenciais")
        val page = roomPage(ref,listOf(album,album.copy(storefront="us")))
        val projected = projectAmsCuratorExtraRoom(curator,"metal",page)!!
        assertEquals("Álbuns essenciais",projected.title)
        assertEquals(CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS, projected.catalogRole)
        assertEquals(listOf(album.scopedId),projected.items.map { it.browseId })
        assertNull(projectAmsCuratorExtraRoom(curator,"pop",page))
        assertNull(projectAmsCuratorExtraRoom(curator,"metal",page.copy(room=ref.copy(curatorId="999"))))
        assertNull(projectAmsCuratorExtraRoom(curator,"metal",page.copy(room=ref.copy(title="Vídeos"))))
        val paging = AmsEditorialPaging(additional=projected.items,
            additionalByHeading=mapOf(projected.title to projected.items))
        assertEquals(listOf(projected),amsGenreWithPlaylistContinuation(emptyList(),paging))
        val translated = projected.copy(title = "Essential albums", items = emptyList())
        assertEquals(listOf(translated.copy(items = projected.items)), amsGenreWithPlaylistContinuation(listOf(translated), paging))
        val otherEvidence = projected.copy(catalogRole = CatalogShelfRole.GENRE_STYLE_ALBUMS)
        assertEquals(listOf(otherEvidence, projected), amsGenreWithPlaylistContinuation(listOf(otherEvidence), paging))
        assertNull(amsEditorialContinuationShelf(listOf(projected),paging,true))
        val shared = AppleMusicWebCuratorRef("976439585","br","Apple Music Soul e Funk")
        assertNull(projectAmsCuratorExtraRoom(shared,"soul",page.copy(room=ref.copy(curatorId=shared.id))))
    }

    @Test fun dispatchWaitsForEveryEarlierSourceIncludingAms() {
        val order = listOf(discogs,ams,apple,mb)
        val miss = UiState.Success(emptyList<HomeShelf>())
        val noApple = UiState.Success(emptyList<com.music.aria.data.catalog.metadata.ItunesEditorialRelease>())
        assertFalse(shouldStartAmsHomeEditorial(order,false,emptyList(),"Lançamentos",noApple,UiState.Loading))
        assertTrue(shouldStartAmsHomeEditorial(order,false,emptyList(),"Lançamentos",noApple,miss))
        assertFalse(shouldStartAppleHomeEditorial(order,false,emptyList(),"Lançamentos",miss,UiState.Loading))
        assertFalse(shouldStartMusicBrainzHomeEditorial(order,noApple,miss,UiState.Success(listOf(shelf))))
        assertTrue(shouldStartAppleHomeEditorial(order,false,emptyList(),"Lançamentos",miss,miss))
        val selected = projectCanonicalHomeEditorial(emptyList(),noApple,order,false,
            "Lançamentos","Descobrir","2026-11-26",discogsEditorial=miss,
            amsEditorial=UiState.Success(listOf(shelf)))
        assertEquals(ams,selected.provider)
        assertEquals(listOf(shelf),(selected.state as UiState.Success).data)
    }

    @Test fun continuationPreservesInitialRailsAndRetriesExactCursor(): Unit = runBlocking {
        val g = gate()
        val request = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,"cursor"),
            homeKind=AppleMusicWebHomeShelf.RECENT_RELEASES)
        val next = request.copy(position=request.position.copy(cursor="next"))
        val extra = shelf.items.single().copy(browseId="apple_music_web:br:album:11")
        var calls = 0
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            { ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(shelf),listOf(request)))) },
            { _,_,_ -> error("unexpected genre") },
            readNext = { cursor ->
                calls++
                when (calls) {
                    1 -> { assertEquals(request,cursor); ProviderCallResult.Failed(java.io.IOException("temporary")) }
                    2 -> {
                        assertEquals(request,cursor)
                        ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                            AmsEditorialPage(listOf(shelf.copy(items=shelf.items+extra)),listOf(next))))
                    }
                    else -> {
                        assertEquals(next,cursor)
                        ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(emptyList())))
                    }
                }
            })
        session.loadHome(); yield()
        assertTrue(session.state.value.paging[null]!!.hasMore)
        session.loadNext(null); yield()
        assertTrue(session.state.value.paging[null]!!.failed)
        assertEquals(listOf(request),session.state.value.paging[null]!!.pending)
        session.loadNext(null); yield()
        assertEquals(listOf(shelf),(session.state.value.home as UiState.Success).data)
        assertEquals(listOf(extra),session.state.value.paging[null]!!.additional)
        assertTrue(session.containsCard(null,extra))
        assertNull(amsEditorialContinuationShelf(listOf(shelf),session.state.value.paging[null],false))
        session.loadNext(null); yield()
        assertFalse(session.state.value.paging[null]!!.hasMore)
        session.loadNext(null); yield()
        assertEquals(3,calls)
    }

    @Test fun sparseRoomYieldsToProductiveRoomWithoutLosingCursor(): Unit = runBlocking {
        val g = gate()
        val firstRoom = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,"first"),
            homeKind=AppleMusicWebHomeShelf.RECENT_RELEASES)
        val nextSparse = firstRoom.copy(position=firstRoom.position.copy(cursor="sparse-next"))
        val secondRoom = firstRoom.copy(position=AppleMusicWebRoomContinuation(room.copy(id="999"),"second"))
        val nextHealthy = secondRoom.copy(position=secondRoom.position.copy(cursor="healthy-next"))
        val firstExtra = shelf.items.single().copy(browseId="apple_music_web:br:album:11")
        val secondExtra = shelf.items.single().copy(browseId="apple_music_web:br:album:12")
        val calls = mutableListOf<AmsEditorialRequest>()
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            { ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                AmsEditorialPage(listOf(shelf),listOf(firstRoom,secondRoom)))) },
            { _,_,_ -> error("unexpected genre") },
            readNext = { request ->
                calls += request
                val page = when(request) {
                    firstRoom -> AmsEditorialPage(emptyList(),listOf(nextSparse))
                    secondRoom -> AmsEditorialPage(listOf(shelf.copy(items=listOf(firstExtra))),listOf(nextHealthy))
                    nextHealthy -> AmsEditorialPage(listOf(shelf.copy(items=listOf(secondExtra))))
                    nextSparse -> AmsEditorialPage(emptyList())
                    else -> error("Unexpected cursor")
                }
                ProviderCallResult.Success(AppleMusicWebOutcome.Complete(page))
            })
        session.loadHome(); yield()
        session.loadNext(null); yield()
        assertEquals(mapOf(nextSparse to 1),session.state.value.paging[null]!!.zeroYieldStreaks)
        session.loadNext(null); yield()
        session.loadNext(null); yield()
        assertEquals(listOf(firstRoom,secondRoom,nextHealthy),calls)
        assertEquals(listOf(nextSparse),session.state.value.paging[null]!!.pending)
        assertEquals(listOf(firstExtra,secondExtra),session.state.value.paging[null]!!.additional)
        session.loadNext(null); yield()
        assertEquals(nextSparse,calls.last())
        assertFalse(session.state.value.paging[null]!!.hasMore)
    }

    @Test fun seasonalAndYearReviewRemainQualifiedPlaylistRooms(){
        val year=java.time.LocalDate.now().year
        val summer=room.copy(id="550",title="Sons do verão")
        val review=room.copy(id="551",title="As músicas mais ouvidas de $year")
        fun playlist(i:Int)=AppleMusicWebItem("pl.$i",AppleMusicWebKind.PLAYLIST,"br","Playlist $i")
        fun project(ref:AppleMusicWebRoomRef,kind:AppleMusicWebHomeShelf)=
            projectAppleMusicWebHomeRoom(ref,AppleMusicWebRoomPage(ref,kind.kind,(100001..100010).map(::playlist)+album,11,0,0,null),"br",kind)
        val seasonal=project(summer,AppleMusicWebHomeShelf.SEASON_SUMMER)!!
        val retrospective=project(review,AppleMusicWebHomeShelf.YEAR_REVIEW)!!
        assertEquals(10,seasonal.items.size)
        assertEquals(CatalogShelfRole.HOME_SEASONAL_PLAYLISTS,seasonal.catalogRole)
        assertEquals("Retrospectiva de $year",retrospective.title)
        assertEquals(CatalogShelfRole.HOME_YEAR_REVIEW,retrospective.catalogRole)
        assertNull(project(review.copy(title="As músicas mais ouvidas de 1900"),AppleMusicWebHomeShelf.YEAR_REVIEW))
        assertNull(project(review.copy(title="Top 100 do dia"),AppleMusicWebHomeShelf.YEAR_REVIEW))
        val extra=retrospective.items.first().copy(browseId="apple_music_web:br:playlist:pl.555555")
        val result=amsHomeWithTrendingContinuation(listOf(retrospective),AmsEditorialPaging(additionalByHeading=mapOf(retrospective.title to listOf(extra))))
        assertEquals(retrospective.items+extra,result.single().items)
        assertFalse(amsHomeContinuationCardAdmitted(retrospective.title,retrospective.catalogRole,album.let{ShelfItem(it.title,"",null,null,it.scopedId)}))
    }

    @Test fun bufferedHomeModuleReveals20WithoutAnyProviderCursor():Unit=runBlocking {
        val g=gate();val role=CatalogShelfRole.HOME_RELEASES
        val first=HomeShelf("Lançamentos recentes",(1..45).map{
            shelf.items.single().copy(browseId="apple_music_web:br:album:$it")
        },catalogRole=role)
        val session=AppleMusicWebEditorialUiSession(this,{g},
            {ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(first))))},
            {_,_,_->error("genre")},readNext={error("local buffer must not use source")})
        fun visible()=amsHomeWithTrendingContinuation(listOf(first),session.state.value.paging[null]).single().items
        session.loadHome();yield()
        assertEquals(first.items.take(20),visible())
        assertEquals(setOf(role),session.state.value.paging[null]!!.homeModuleRoles)
        session.loadHomeModuleNext(role)
        assertEquals(first.items.take(40),visible())
        session.loadHomeModuleNext(role)
        assertEquals(first.items,visible())
        assertFalse(session.state.value.paging[null]!!.hasMore)
        assertTrue(session.state.value.paging[null]!!.homeModuleRoles.isEmpty())
    }

    @Test fun oneHomeModuleGestureFillsSparseSourcePagesAndKeeps20ItemPrefix():Unit=runBlocking {
        val g=gate();val role=CatalogShelfRole.HOME_RELEASES
        val first=HomeShelf("Lançamentos recentes",(1..20).map{
            shelf.items.single().copy(browseId="apple_music_web:br:album:$it")
        },catalogRole=role)
        val nextCards=(21..40).map{shelf.items.single().copy(browseId="apple_music_web:br:album:$it")}
        val request=AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,"first"),homeKind=AppleMusicWebHomeShelf.RECENT_RELEASES)
        val next=request.copy(position=request.position.copy(cursor="second"))
        val calls=mutableListOf<AmsEditorialRequest>()
        val done=CompletableDeferred<Unit>()
        val session=AppleMusicWebEditorialUiSession(this,{g},
            {ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(first),listOf(request))))},
            {_,_,_->error("genre")},readNext={r->
                calls+=r
                val page=when(r){
                    request->AmsEditorialPage(listOf(first),listOf(next))
                    next->{done.complete(Unit);AmsEditorialPage(listOf(first.copy(items=nextCards)))}
                    else->error("unexpected cursor")
                }
                ProviderCallResult.Success(AppleMusicWebOutcome.Complete(page))
            })
        session.loadHome();yield()
        session.loadHomeModuleNext(role)
        kotlinx.coroutines.withTimeout(2000){done.await()}
        repeat(5){yield()}
        val paging=session.state.value.paging[null]!!
        assertEquals(listOf(request,next),calls)
        assertEquals(first.items+nextCards,amsHomeWithTrendingContinuation(listOf(first),paging).single().items)
        assertFalse(paging.hasMore)
        assertNull(amsEditorialContinuationShelf(listOf(first),paging,false))
    }

    @Test fun homeEssentialsRequiresOfficialCuratorAndOneExactAlbumRoom(){
        val curator=AppleMusicWebCuratorRef("976439543","br","Apple Music Metal")
        val ref=room.copy(curatorId=curator.id,title="Álbuns essenciais")
        val page=roomPage(ref,(10..16).map{album.copy(id=it.toString())})
        val verified=projectAmsHomeEssentialRoom(curator,"metal",page)!!
        assertEquals("Álbuns essenciais",verified.title)
        assertEquals(CatalogShelfRole.HOME_ESSENTIAL_ALBUMS,verified.catalogRole)
        assertEquals(7,verified.items.size)
        assertEquals(1,amsHomeOptionalProjection(emptyList(),verified).size)
        assertNull(projectAmsHomeEssentialRoom(curator,"rock",page))
        assertNull(projectAmsHomeEssentialRoom(curator,"metal",page.copy(room=ref.copy(title="Lançamentos"))))
        assertNull(projectAmsHomeEssentialRoom(curator.copy(id="12"),"metal",page))
    }

    @Test fun coldHomePublishesBeforeSlowRoomsAndRetainsQueuedPaging():Unit=runBlocking {
        val g=gate()
        val released=CompletableDeferred<Unit>()
        val shown=CompletableDeferred<Unit>()
        val request=AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,"cursor"),
            homeKind=AppleMusicWebHomeShelf.RECENT_RELEASES)
        val first=shelf.copy(catalogRole=CatalogShelfRole.HOME_RELEASES)
        val second=HomeShelf("Novidades da semana",listOf(shelf.items.single().copy(browseId="apple_music_web:br:album:44")),catalogRole=CatalogShelfRole.HOME_NEW_THIS_WEEK)
        val appended=first.copy(items=listOf(shelf.items.single().copy(browseId="apple_music_web:br:album:45")))
        var nextCalls=0
        val nextSeen=CompletableDeferred<Unit>()
        val session=AppleMusicWebEditorialUiSession(this,{g},{error("nonprogressive Home")},{_,_,_->error("genre")},
            readNext={nextCalls++;assertEquals(request,it);nextSeen.complete(Unit);ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(appended))))},
            readHomeProgressive={_,publish->
                publish(AmsEditorialPage(listOf(first),listOf(request)))
                shown.complete(Unit)
                released.await()
                ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(first,second),listOf(request))))
            })
        session.loadHome();shown.await()
        assertEquals(listOf(first),(session.state.value.home as UiState.Success).data)
        assertTrue(session.state.value.paging[null]!!.loading)
        session.loadHomeModuleNext(CatalogShelfRole.HOME_RELEASES)
        assertEquals(setOf(CatalogShelfRole.HOME_RELEASES),session.state.value.paging[null]!!.queuedRoles)
        released.complete(Unit)
        kotlinx.coroutines.withTimeout(2000){nextSeen.await()}
        repeat(5){yield()}
        assertEquals(1,nextCalls)
        assertEquals(listOf(first,second),(session.state.value.home as UiState.Success).data)
        assertEquals(appended.items,session.state.value.paging[null]!!.additional)
    }

    @Test fun homeRadioUsesVerifiedStationUrlsAndMergesBothRoomsWithoutEpisodeClaim(){
        val live=room.copy(id="321",title="Ouça rádio ao vivo agora")
        val catalog=room.copy(id="654",title="Novos episódios de rádio")
        fun station(i:Int)=AppleMusicWebItem("ra.$i",AppleMusicWebKind.STATION,"br","Rádio $i",
            storeUrl="https://music.apple.com/br/station/radio/ra.$i")
        fun project(ref:AppleMusicWebRoomRef,kind:AppleMusicWebHomeShelf,rows:List<AppleMusicWebItem>)=
            projectAppleMusicWebHomeRoom(ref,AppleMusicWebRoomPage(ref,kind.kind,rows,rows.size,0,0,null),"br",kind)!!
        val first=project(live,AppleMusicWebHomeShelf.RADIO_LIVE,(101..106).map(::station)+station(555).copy(storeUrl="https://example.com/not-station"))
        assertEquals(6,first.items.size)
        assertEquals("Estações de rádio",first.title)
        assertEquals(CatalogShelfRole.HOME_STATIONS,first.catalogRole)
        assertTrue(first.items.none{it.videoId!=null||it.hasAudioPreview})
        val second=project(catalog,AppleMusicWebHomeShelf.RADIO_CATALOG,(104..110).map(::station))
        val combined=amsHomeOptionalProjection(amsHomeOptionalProjection(emptyList(),first),second)
        assertEquals(1,combined.size)
        assertEquals(10,combined.single().items.size)
        assertEquals("Estações de rádio",combined.single().title)
        val later=station(111)
        val page=project(catalog,AppleMusicWebHomeShelf.RADIO_CATALOG,listOf(later))
        val display=amsHomeWithTrendingContinuation(combined,AmsEditorialPaging(additionalByHeading=mapOf(page.title to page.items)))
        assertEquals(11,display.single().items.size)
        assertFalse(amsHomeContinuationCardAdmitted(first.title,first.catalogRole,first.items.first().copy(appleStoreUrl=null)))
    }

    @Test fun optionalDjMixesNeedDistinctAudioAlbumEvidence(){
        val ref=room.copy(title="DJ mixes mais recentes")
        val kind=AppleMusicWebHomeShelf.DJ_MIXES
        val rows=(1..7).map{album.copy(id=it.toString(),title="Mix $it")}
        val candidate=projectAppleMusicWebHomeRoom(ref,roomPage(ref,rows),"br",kind)!!
        assertEquals(CatalogShelfRole.HOME_DJ_MIXES,candidate.catalogRole)
        assertEquals("DJ mixes",candidate.title)
        assertTrue(amsHomeOptionalProjection(emptyList(),candidate.copy(items=candidate.items.take(5))).isEmpty())
        val existing=shelf.copy(items=candidate.items.take(3))
        assertEquals(listOf(existing),amsHomeOptionalProjection(listOf(existing),candidate))
        assertEquals(1,amsHomeOptionalProjection(emptyList(),candidate).size)
    }

    @Test fun homePartialInitialRoomKeepsExactCursorAndNextPage()=runBlocking {
        val g=gate()
        val roomId="123"
        val paths=mutableListOf<Pair<String,Map<String,String>>>()
        val transport=AppleMusicWebTransport{_,path,args->
            paths+=path to args
            when {
                path.endsWith("/groupings")->"""{"data":[{"relationships":{"tabs":{"data":[{"relationships":{"children":{"data":[{"attributes":{"name":"Lançamentos recentes"},"relationships":{"room":{"data":[{"id":"123","type":"rooms"}]}}}]}}}]}}}]}"""
                path.endsWith("/rooms/$roomId/contents")&&args["offset"]==null->
                    """{"data":[{"id":"10","type":"albums","attributes":{"name":"Album","artistName":"Artist"}},{"id":"11","type":"albums"}],"next":"/v1/editorial/br/rooms/123/contents?offset=25"}"""
                path.endsWith("/rooms/$roomId/contents")->
                    """{"data":[{"id":"12","type":"albums","attributes":{"name":"Next Album","artistName":"Artist"}}]}"""
                path.endsWith("/albums")->"""{"data":[]}"""
                else->error("Unexpected path $path")
            }
        }
        val native=AppleMusicWebNativeCatalogSession({g}){owner->AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport),owner)}
        val result=native.home("br") as ProviderCallResult.Success
        val landing=(result.value as AppleMusicWebOutcome.Partial).value
        assertEquals(listOf("apple_music_web:br:album:10"),landing.shelves.single().items.map{it.browseId})
        val pending=landing.pending.single() as AmsEditorialRequest.Room
        assertEquals("/v1/editorial/br/rooms/123/contents?offset=25",pending.position.cursor)
        val next=native.nextEditorial(pending) as ProviderCallResult.Success
        val page=(next.value as AppleMusicWebOutcome.Complete).value
        assertEquals(listOf("apple_music_web:br:album:12"),page.shelves.single().items.map{it.browseId})
        assertTrue(page.pending.isEmpty())
        assertTrue(paths.any{(path,args)->path.endsWith("/rooms/123/contents")&&args["offset"]=="25"})
    }

    @Test fun homeContinuationRejectsWrongKindAndEarlierRoomDuplicates() {
        val first=shelf.copy(catalogRole=CatalogShelfRole.HOME_RELEASES)
        val duplicate=first.items.single()
        val fresh=duplicate.copy(browseId="apple_music_web:br:album:22")
        val wrong=duplicate.copy(browseId="apple_music_web:br:playlist:pl.123456")
        val next=amsHomeWithTrendingContinuation(listOf(first),AmsEditorialPaging(additionalByHeading=mapOf(
            "Novidades da semana" to listOf(duplicate,wrong,fresh),
            "Em breve" to listOf(fresh)
        )))
        assertEquals(2,next.size)
        assertEquals(listOf(fresh),next.last().items)
        assertFalse(amsHomeContinuationCardAdmitted("Novidades da semana",CatalogShelfRole.HOME_NEW_THIS_WEEK,wrong))
    }

    @Test fun targetedHomeContinuationConsumesOnlyTheRequestedRoom(): Unit = runBlocking {
        val g = gate()
        val release = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room, "release-cursor"),
            homeKind = AppleMusicWebHomeShelf.RECENT_RELEASES)
        val trending = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room.copy(title = "Músicas em alta"), "song-cursor"),
            homeKind = AppleMusicWebHomeShelf.TRENDING_SONGS, resourceKind = AppleMusicWebKind.SONG)
        val role = CatalogShelfRole.HOME_TRENDING_SONGS
        val song = AppleMusicWebItem("30", AppleMusicWebKind.SONG, "br", "Song",
            storeUrl = "https://music.apple.com/br/song/title/30")
        val songShelf = projectAppleMusicWebHomeRoom(trending.position.room,
            AppleMusicWebRoomPage(trending.position.room, AppleMusicWebKind.SONG, listOf(song), 1, 0, 0, null),
            "br", AppleMusicWebHomeShelf.TRENDING_SONGS)!!
        val calls = mutableListOf<AmsEditorialRequest>()
        val session = AppleMusicWebEditorialUiSession(this, { g },
            { ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(shelf), listOf(release, trending)))) },
            { _, _, _ -> error("unexpected genre") },
            readNext = { request ->
                calls += request
                if (calls.size == 1) ProviderCallResult.Failed(java.io.IOException("temporary"))
                else ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(songShelf))))
            })
        session.loadHome(); yield()
        assertEquals(setOf(CatalogShelfRole.HOME_RELEASES,role), session.state.value.paging[null]!!.homeModuleRoles)
        session.loadHomeModuleNext(CatalogShelfRole.HOME_ALBUMS); yield()
        assertTrue(calls.isEmpty())
        session.loadHomeModuleNext(role); yield()
        assertEquals(listOf(trending), calls)
        assertEquals(listOf(release, trending), session.state.value.paging[null]!!.pending)
        session.loadHomeModuleNext(role); yield()
        assertEquals(listOf(trending, trending), calls)
        assertEquals(listOf(release), session.state.value.paging[null]!!.pending)
        assertEquals(setOf(CatalogShelfRole.HOME_RELEASES), session.state.value.paging[null]!!.homeModuleRoles)
        assertEquals(songShelf.items, session.state.value.paging[null]!!.additional)
        session.loadHomeModuleNext(role); yield()
        assertEquals(2, calls.size)
    }

    @Test fun yearHitContinuationDoesNotRepeatPlaylistAlreadyVisibleInRelatedRole(): Unit = runBlocking {
        val g = gate()
        val curator = AppleMusicWebCuratorRef("976439543", "br", "Apple Music Metal")
        val playlistRoom = room.copy(curatorId = curator.id, title = "Playlists", id = "124")
        val yearRoom = room.copy(curatorId = curator.id, title = "Sucessos por ano", id = "125")
        val yearRequest = AmsEditorialRequest.Room(
            AppleMusicWebRoomContinuation(yearRoom, "year-cursor"),
            curator = curator, tag = "metal", resourceKind = AppleMusicWebKind.PLAYLIST,
        )
        val shared = ShelfItem("Playlist shared", "", null, null,
            "apple_music_web:br:playlist:pl.123456")
        val unique = ShelfItem("Playlist unique", "", null, null,
            "apple_music_web:br:playlist:pl.654321")
        val playlists = HomeShelf("Playlists", listOf(shared),
            catalogRole = CatalogShelfRole.GENRE_PLAYLISTS)
        val yearHits = HomeShelf("Sucessos por ano", listOf(shared, unique),
            catalogRole = CatalogShelfRole.GENRE_YEAR_HITS)
        val calls = mutableListOf<AmsEditorialRequest>()
        val session = AppleMusicWebEditorialUiSession(this, { g },
            { error("unexpected Home") },
            { _, _, _ -> ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                AmsEditorialPage(listOf(playlists), listOf(yearRequest), curator))) },
            readNext = { request ->
                calls += request
                ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                    AmsEditorialPage(listOf(yearHits), curator = curator),
                ))
            })
        session.loadGenre("metal"); yield()
        session.loadGenreModuleNext("metal", CatalogShelfRole.GENRE_YEAR_HITS); yield()
        assertEquals(listOf(yearRequest), calls)
        assertEquals(listOf(unique), session.state.value.paging["metal"]!!
            .additionalByHeading["Sucessos por ano"])
        assertTrue(session.containsCard("metal", unique))
    }

    @Test fun liveAlbumContinuationDoesNotRepeatReleaseAlreadyVisible(): Unit = runBlocking {
        val g = gate()
        val curator = AppleMusicWebCuratorRef("976439543", "br", "Apple Music Metal")
        val liveRoom = room.copy(curatorId = curator.id, title = "Música ao vivo", id = "126")
        val liveRequest = AmsEditorialRequest.Room(
            AppleMusicWebRoomContinuation(liveRoom, "live-cursor"),
            curator = curator, tag = "metal", resourceKind = AppleMusicWebKind.ALBUM,
        )
        val shared = ShelfItem("Album already released", "", null, null,
            "apple_music_web:br:album:10")
        val unique = ShelfItem("Live album", "", null, null,
            "apple_music_web:br:album:11")
        val releases = HomeShelf("Lançamentos", listOf(shared),
            catalogRole = CatalogShelfRole.GENRE_RELEASES)
        val live = HomeShelf("Música ao vivo", listOf(shared, unique),
            catalogRole = CatalogShelfRole.GENRE_LIVE_ALBUMS)
        val session = AppleMusicWebEditorialUiSession(this, { g },
            { error("unexpected Home") },
            { _, _, _ -> ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                AmsEditorialPage(listOf(releases), listOf(liveRequest), curator))) },
            readNext = {
                ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                    AmsEditorialPage(listOf(live), curator = curator),
                ))
            })
        session.loadGenre("metal"); yield()
        session.loadGenreModuleNext("metal", CatalogShelfRole.GENRE_LIVE_ALBUMS); yield()
        assertEquals(listOf(unique), session.state.value.paging["metal"]!!
            .additionalByHeading["Música ao vivo"])
        assertTrue(session.containsCard("metal", unique))
    }

    @Test fun partialRefreshWithdrawsPreviouslyVisibleConflictingCards(): Unit = runBlocking {
        val g = gate()
        val curator = AppleMusicWebCuratorRef("976439543","br","Apple Music Metal")
        val refresh = AmsEditorialRequest.RefreshGenre("heavy metal",curator)
        val next = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(
            room.copy(curatorId=curator.id,title="Lançamentos"),"cursor"),
            curator=curator,tag="heavy metal")
        val original = shelf.items.single()
        val extra = original.copy(browseId="apple_music_web:br:album:12")
        val safe = original.copy(browseId="apple_music_web:br:album:13")
        val rejected = setOf(requireNotNull(original.browseId),requireNotNull(extra.browseId))
        var calls = 0
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            { error("unexpected home") },
            { _,_,_ -> ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                AmsEditorialPage(listOf(shelf.copy(items=listOf(original,safe))),listOf(next,refresh),curator))) },
            readNext = { request ->
                calls++
                if (request == next) ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                    AmsEditorialPage(listOf(HomeShelf("Lançamentos",listOf(extra),catalogRole=CatalogShelfRole.GENRE_RELEASES)),curator=curator)))
                else ProviderCallResult.Success(AppleMusicWebOutcome.Partial(
                    AmsEditorialPage(emptyList(),curator=curator,rejectedIds=rejected),
                    AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED))
            })
        session.loadGenre("heavy metal"); yield()
        session.loadGenreModuleNext("heavy metal",CatalogShelfRole.GENRE_RELEASES); yield()
        assertTrue(session.containsCard("heavy metal",original))
        assertTrue(session.containsCard("heavy metal",extra))
        session.loadNext("heavy metal"); yield()
        val state = session.state.value
        assertEquals(listOf(safe),(state.genres["heavy metal"] as UiState.Success).data.flatMap { it.items })
        val paging = state.paging["heavy metal"]!!
        assertEquals(rejected,paging.rejectedIds)
        assertTrue(paging.additional.isEmpty())
        assertTrue(paging.additionalByHeading.isEmpty())
        assertEquals(listOf(refresh),paging.pending)
        assertTrue(paging.failed)
        assertFalse(session.containsCard("heavy metal",original))
        assertFalse(session.containsCard("heavy metal",extra))
        assertTrue(session.containsCard("heavy metal",safe))
        assertEquals(2,calls)
    }

    @Test fun rejectedStyleIdentityRemainsExcludedUntilNewGeneration(): Unit = runBlocking {
        val g = gate()
        val curator = AppleMusicWebCuratorRef("976439543","br","Apple Music Metal")
        val request = AmsEditorialRequest.Room(
            AppleMusicWebRoomContinuation(room.copy(curatorId=curator.id,title="Lançamentos"),"cursor"),
            curator=curator,tag="heavy metal")
        val rejected = shelf.items.single().copy(browseId="apple_music_web:br:album:11")
        val extra = shelf.items.single().copy(browseId="apple_music_web:br:album:12")
        val rejectedId = requireNotNull(rejected.browseId)
        var loads = 0
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            { error("unexpected home") },
            { _,_,_ ->
                loads++
                ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(
                    listOf(shelf),listOf(request),curator,
                    rejectedIds=if (loads == 1) setOf(rejectedId) else emptySet())))
            },
            readNext = {
                ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(
                    listOf(HomeShelf("Lançamentos",listOf(rejected,extra))),curator=curator)))
            })
        session.loadGenre("heavy metal"); yield()
        session.loadNext("heavy metal"); yield()
        assertEquals(setOf(rejectedId),session.state.value.paging["heavy metal"]!!.rejectedIds)
        assertEquals(listOf(extra),session.state.value.paging["heavy metal"]!!.additional)
        assertFalse(session.containsCard("heavy metal",rejected))
        session.loadGenre("heavy metal",force=true); yield()
        session.loadNext("heavy metal"); yield()
        assertEquals(listOf(rejected,extra),session.state.value.paging["heavy metal"]!!.additional)
        assertTrue(session.containsCard("heavy metal",rejected))
    }

    @Test fun partialRefreshCannotStarveIndependentContinuation(): Unit = runBlocking {
        val g = gate()
        val curator = AppleMusicWebCuratorRef("976439543","br","Apple Music Metal")
        val refresh = AmsEditorialRequest.RefreshGenre("heavy metal",curator)
        val releaseRoom = room.copy(curatorId=curator.id,title="Lançamentos")
        val other = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(releaseRoom,"cursor"),
            curator=curator,tag="heavy metal")
        val extra = shelf.items.single().copy(browseId="apple_music_web:br:album:11")
        val calls = mutableListOf<AmsEditorialRequest>()
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            { error("unexpected home") },
            { _,_,_ -> ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                AmsEditorialPage(listOf(shelf),listOf(refresh,other),curator))) },
            readNext = { request ->
                calls += request
                if (request == refresh) ProviderCallResult.Success(AppleMusicWebOutcome.Partial(
                    AmsEditorialPage(listOf(shelf),listOf(refresh),curator),
                    AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED))
                else ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                    AmsEditorialPage(listOf(HomeShelf("Lançamentos",listOf(extra))),curator=curator)))
            })
        session.loadGenre("heavy metal"); yield()
        session.loadNext("heavy metal"); yield()
        val failed = session.state.value.paging["heavy metal"]!!
        assertTrue(failed.failed)
        assertEquals(0,failed.pages)
        assertEquals(listOf(other,refresh),failed.pending)
        assertTrue(failed.additional.isEmpty())
        session.loadNext("heavy metal"); yield()
        val success = session.state.value.paging["heavy metal"]!!
        assertEquals(listOf(extra),success.additional)
        assertEquals(listOf(refresh),success.pending)
        assertEquals(1,success.pages)
        assertFalse(success.failed)
        assertEquals(listOf(refresh,other),calls)
    }

    @Test fun duplicateContinuationIdCannotPublishRejectedCardUnderAnotherHeading(): Unit = runBlocking {
        val g = gate()
        val request = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,"cursor"),
            homeKind=AppleMusicWebHomeShelf.RECENT_RELEASES)
        val extra = shelf.items.single().copy(browseId="apple_music_web:br:album:11")
        val rejected = extra.copy(title="Conflicting copy",videoId="invalid")
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            { ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(shelf),listOf(request)))) },
            { _,_,_ -> error("unexpected genre") },
            readNext = {
                ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(
                    HomeShelf("Lançamentos recentes",listOf(extra)),
                    HomeShelf("Em breve",listOf(rejected))))))
            })
        session.loadHome(); yield()
        session.loadNext(null); yield()
        val paging = session.state.value.paging[null]!!
        assertEquals(listOf(extra),paging.additional)
        assertEquals(mapOf("Lançamentos recentes" to listOf(extra)),paging.additionalByHeading)
        assertFalse(session.containsCard(null,rejected))
    }

    @Test fun runtimeAdmissionRefreshAndGateReplacement(): Unit = runBlocking {
        var g: ProviderPolicyGate? = null
        var calls = 0
        val wait = CompletableDeferred<Unit>()
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            { calls++; ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(shelf)))) },
            { _,_,_ -> wait.await(); ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(shelf)))) })
        session.loadHome()
        yield()
        assertEquals(0,calls)
        g = gate()
        session.loadHome()
        yield()
        assertEquals(1,calls)
        assertTrue(session.state.value.home is UiState.Success)
        assertTrue(session.containsCard(null,shelf.items.single()))
        assertFalse(session.containsCard("soul",shelf.items.single()))
        assertFalse(session.containsCard(null,shelf.items.single().copy(title="Changed")))

        session.loadHome()
        yield()
        assertEquals(1,calls)
        session.loadHome(force=true)
        yield()
        assertEquals(2,calls)
        session.loadGenre("soul")
        yield()
        assertEquals(UiState.Loading,session.state.value.genres["soul"])
        g = gate()
        assertFalse(session.containsCard(null,shelf.items.single()))
        session.purgeRevoked()
        wait.complete(Unit)
        yield()
        assertEquals(UiState.Loading,session.state.value.home)
        assertTrue(session.state.value.genres.isEmpty())
    }
    @Test fun genreModulesRetryIndependentlyAndRejectCompletedCursorCycles(): Unit = runBlocking {
        val g = gate()
        val curator = AppleMusicWebCuratorRef("976439543", "br", "Apple Music Metal")
        val extraRoom = room.copy(curatorId = curator.id, title = "Álbuns essenciais")
        val playlistRoom = room.copy(id = "124", curatorId = curator.id, title = "Playlists")
        val essentials = AmsEditorialRequest.Room(
            AppleMusicWebRoomContinuation(extraRoom, "albums-cursor"),
            curator = curator, tag = "metal",
        )
        val playlists = AmsEditorialRequest.Room(
            AppleMusicWebRoomContinuation(playlistRoom, "playlists-cursor"),
            curator = curator, tag = "metal", resourceKind = AppleMusicWebKind.PLAYLIST,
        )
        val albumRole = CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS
        val playlistRole = CatalogShelfRole.GENRE_PLAYLISTS
        val initialAlbum = shelf.copy(title = "Álbuns essenciais", catalogRole = albumRole)
        val extraAlbum = initialAlbum.items.single().copy(browseId = "apple_music_web:br:album:11")
        val playlist = ShelfItem(title = "Playlist", subtitle = "", thumbnailUrl = null, videoId = null,
            browseId = "apple_music_web:br:playlist:pl.123456")
        val playlistShelf = HomeShelf("Playlists", listOf(playlist), catalogRole = playlistRole)
        val calls = mutableListOf<AmsEditorialRequest>()
        val session = AppleMusicWebEditorialUiSession(this, { g }, { error("unexpected Home") },
            { _, _, _ -> ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                AmsEditorialPage(listOf(initialAlbum), listOf(essentials, playlists)))) },
            readNext = { request ->
                calls += request
                when {
                    request == essentials && calls.count { it == essentials } == 1 ->
                        ProviderCallResult.Failed(java.io.IOException("temporary"))
                    request == playlists -> ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                        AmsEditorialPage(listOf(playlistShelf), listOf(playlists))))
                    else -> ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                        AmsEditorialPage(listOf(initialAlbum.copy(items = listOf(extraAlbum))))))
                }
            })
        session.loadGenre("metal"); yield()
        assertEquals(setOf(albumRole, playlistRole), session.state.value.paging["metal"]!!.moduleRoles("metal"))
        session.loadGenreModuleNext("metal", albumRole); yield()
        assertTrue(session.state.value.paging["metal"]!!.moduleFailed("metal", albumRole))
        assertFalse(session.state.value.paging["metal"]!!.moduleFailed("metal", playlistRole))
        session.loadGenreModuleNext("metal", playlistRole); yield()
        val afterPlaylist = session.state.value.paging["metal"]!!
        assertTrue(afterPlaylist.moduleFailed("metal", albumRole))
        assertEquals(listOf(essentials), afterPlaylist.pending)
        assertTrue(session.containsCard("metal", playlist))
        session.loadGenreModuleNext("metal", albumRole); yield()
        val done = session.state.value.paging["metal"]!!
        assertFalse(done.hasMore)
        assertTrue(done.failedRequests.isEmpty())
        assertTrue(session.containsCard("metal", extraAlbum))
        assertEquals(listOf(essentials, playlists, essentials), calls)
        session.loadGenreModuleNext("metal", playlistRole); yield()
        assertEquals(3, calls.size)
    }


    @Test fun transientLandingRefreshRetainsFreshContentAndCursorWithoutExtendingAge(): Unit = runBlocking {
        val g = gate()
        val request = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,"cursor"),
            homeKind=AppleMusicWebHomeShelf.RECENT_RELEASES)
        var clock = 1000L
        var calls = 0
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            {
                calls++
                if (calls == 1) ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                    AmsEditorialPage(listOf(shelf),listOf(request))))
                else ProviderCallResult.Failed(java.io.IOException("temporary"))
            },{ _,_,_ -> error("unexpected genre") },now={ clock })
        session.loadHome(); yield()
        clock += 14L*60L*1000L
        session.loadHome(force=true); yield()
        assertEquals(listOf(shelf),(session.state.value.home as UiState.Success).data)
        assertEquals(listOf(request),session.state.value.paging[null]!!.pending)
        assertTrue(session.state.value.paging[null]!!.failed)
        assertTrue(session.containsCard(null,shelf.items.single()))
        clock += 60L*1000L
        session.loadHome(); yield()
        assertEquals(3,calls)
        assertTrue(session.state.value.home is UiState.Error)
        assertFalse(session.containsCard(null,shelf.items.single()))
        assertNull(session.state.value.paging[null])
    }

    @Test fun deniedRefreshNeverRetainsLandingOrCursor(): Unit = runBlocking {
        val g = gate()
        val request = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,"cursor"),
            homeKind=AppleMusicWebHomeShelf.RECENT_RELEASES)
        var calls = 0
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            {
                if (++calls == 1) ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                    AmsEditorialPage(listOf(shelf),listOf(request))))
                else ProviderCallResult.Denied
            },{ _,_,_ -> error("unexpected genre") })
        session.loadHome(); yield()
        session.loadHome(force=true); yield()
        assertEquals(UiState.Loading,session.state.value.home)
        assertNull(session.state.value.paging[null])
        assertFalse(session.containsCard(null,shelf.items.single()))
    }


    @Test fun nonemptyPartialLandingDoesNotReplaceIndependentModulesOrRenewOldProof(): Unit = runBlocking {
        val g = gate()
        val request = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,"cursor"),
            homeKind=AppleMusicWebHomeShelf.RECENT_RELEASES)
        val rejected = shelf.items.single()
        val valid = rejected.copy(browseId="apple_music_web:br:album:12")
        val other = HomeShelf("Other",listOf(rejected.copy(browseId="apple_music_web:br:album:13")),
            catalogRole=CatalogShelfRole.HOME_NEW_THIS_WEEK)
        val first = shelf.copy(items=listOf(rejected,valid))
        val partial = shelf.copy(items=listOf(rejected.copy(browseId="apple_music_web:br:album:14")))
        var clock = 1000L
        var calls = 0
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            {
                when (++calls) {
                    1 -> ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                        AmsEditorialPage(listOf(first,other),listOf(request))))
                    2 -> ProviderCallResult.Success(AppleMusicWebOutcome.Partial(
                        AmsEditorialPage(listOf(partial),rejectedIds=setOf(requireNotNull(rejected.browseId))),
                        AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED))
                    else -> ProviderCallResult.Failed(java.io.IOException("temporary"))
                }
            },{ _,_,_ -> error("unexpected genre") },now={ clock })
        session.loadHome(); yield()
        clock += 14L*60L*1000L
        session.loadHome(force=true); yield()
        val state = session.state.value
        assertEquals(listOf(first.copy(items=listOf(valid)),other),(state.home as UiState.Success).data)
        assertEquals(listOf(request),state.paging[null]!!.pending)
        assertTrue(state.paging[null]!!.failed)
        assertFalse(session.containsCard(null,rejected))
        assertTrue(session.containsCard(null,valid))
        assertFalse(session.containsCard(null,partial.items.single()))
        clock += 60L*1000L
        session.loadHome(); yield()
        assertEquals(3,calls)
        assertTrue(session.state.value.home is UiState.Error)
        assertNull(session.state.value.paging[null])
    }

    @Test fun coldPartialLandingKeepsVerifiedContentAndMarksIncompleteRead(): Unit = runBlocking {
        val g = gate()
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            { ProviderCallResult.Success(AppleMusicWebOutcome.Partial(
                AmsEditorialPage(listOf(shelf)), AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED)) },
            { _,_,_ -> error("unexpected genre") })
        session.loadHome(); yield()
        assertEquals(listOf(shelf),(session.state.value.home as UiState.Success).data)
        assertTrue(session.state.value.paging[null]!!.failed)
    }

    @Test fun ambiguousRoomContinuationCannotSilentlyAppendToFirstRoom() {
        val first = shelf.copy(catalogRole=CatalogShelfRole.HOME_RELEASES,moreBrowseId="room:a")
        val second = first.copy(moreBrowseId="room:b")
        val extra = shelf.items.single().copy(browseId="apple_music_web:br:album:11")
        val paging = AmsEditorialPaging(additional=listOf(extra),
            additionalByHeading=mapOf(first.title to listOf(extra)))
        assertEquals(listOf(first,second),amsHomeWithTrendingContinuation(listOf(first,second),paging))
        assertEquals(listOf(extra),amsEditorialContinuationShelf(listOf(first,second),paging,false)?.items)
        val genreA = first.copy(title="Lançamentos",catalogRole=CatalogShelfRole.GENRE_RELEASES)
        val genreB = second.copy(title="Lançamentos",catalogRole=CatalogShelfRole.GENRE_RELEASES)
        assertEquals(listOf(genreA,genreB),amsGenreWithPlaylistContinuation(listOf(genreA,genreB),
            paging.copy(additionalByHeading=mapOf("Lançamentos" to listOf(extra)))))
    }

    @Test fun returningToPartialHomeRetriesSilentlyAndRetainsCursorWithoutRenewingAge(): Unit = runBlocking {
        val g = gate()
        val request = AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,"cursor"),
            homeKind=AppleMusicWebHomeShelf.RECENT_RELEASES)
        var clock = 1000L
        var calls = 0
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            {
                if (++calls == 1) ProviderCallResult.Success(AppleMusicWebOutcome.Partial(
                    AmsEditorialPage(listOf(shelf),listOf(request)),AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED))
                else ProviderCallResult.Failed(java.io.IOException("temporary"))
            },{ _,_,_ -> error("unexpected genre") },now={ clock })
        session.loadHome(); yield()
        clock += 30_000L
        session.loadHome()
        assertEquals(listOf(shelf),(session.state.value.home as UiState.Success).data)
        yield()
        assertEquals(listOf(request),session.state.value.paging[null]!!.pending)
        assertTrue(session.state.value.paging[null]!!.failed)
        session.loadHome(); yield()
        assertEquals(2,calls)
        clock += 30_000L
        session.loadHome(); yield()
        assertEquals(3,calls)
        clock = 1000L + 15L*60L*1000L
        session.loadHome(); yield()
        assertEquals(4,calls)
        assertTrue(session.state.value.home is UiState.Error)
        assertNull(session.state.value.paging[null])
    }

    @Test fun coldPartialLandingRetriesSoonAndCannotMasqueradeAsCompleteSnapshot(): Unit = runBlocking {
        val g = gate()
        var clock = 1000L
        var calls = 0
        val replacement = shelf.copy(items=listOf(shelf.items.single().copy(
            browseId="apple_music_web:br:album:123")))
        val session = AppleMusicWebEditorialUiSession(this,{ g },
            {
                when (++calls) {
                    1 -> ProviderCallResult.Success(AppleMusicWebOutcome.Partial(
                        AmsEditorialPage(listOf(shelf)),AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED))
                    2 -> ProviderCallResult.Success(AppleMusicWebOutcome.Complete(
                        AmsEditorialPage(listOf(replacement))))
                    else -> error("Unexpected request")
                }
            },{ _,_,_ -> error("unexpected genre") },now={ clock })
        session.loadHome(); yield()
        assertEquals(listOf(shelf),(session.state.value.home as UiState.Success).data)
        clock += 29_999L
        session.loadHome(); yield()
        assertEquals(1,calls)
        clock += 1L
        session.loadHome(); yield()
        assertEquals(2,calls)
        assertEquals(listOf(replacement),(session.state.value.home as UiState.Success).data)
        assertFalse(session.state.value.paging[null]!!.failed)
        clock += 30_000L
        session.loadHome(); yield()
        assertEquals(2,calls)
    }

    @Test fun equivalentStyleAlbumRailsKeepOnePlacementWithoutCollapsingDistinctRoles() {
        fun album(id: String) = ShelfItem("Album $id","Artist",null,null,"apple_music_web:br:album:$id")
        val playlistReleases = HomeShelf("Lançamentos das playlists",
            listOf(album("101"),album("102")),catalogRole=CatalogShelfRole.GENRE_PLAYLIST_RELEASES)
        val artistReleases = HomeShelf("Lançamentos dos artistas",
            listOf(album("101"),album("103")),catalogRole=CatalogShelfRole.GENRE_ARTIST_RELEASES)
        val playlistAlbums = HomeShelf("Álbuns das playlists",
            listOf(album("101"),album("102"),album("103"),album("104")),
            catalogRole=CatalogShelfRole.GENRE_PLAYLIST_ALBUMS)
        val exactStyleAlbums = HomeShelf("Álbuns do estilo",listOf(album("101")),
            catalogRole=CatalogShelfRole.GENRE_STYLE_ALBUMS)
        val playlistSongs = HomeShelf("Músicas das playlists",
            listOf(ShelfItem("Song","Artist",null,null,"apple_music_web:br:song:201")),
            catalogRole=CatalogShelfRole.GENRE_PLAYLIST_SONGS)

        val normalized = amsNormalizeStyleRails(
            listOf(playlistAlbums,artistReleases,playlistReleases,exactStyleAlbums,playlistSongs),
            emptySet(),
        ).associateBy { it.title }

        assertEquals(listOf("apple_music_web:br:album:101","apple_music_web:br:album:102"),
            normalized.getValue("Lançamentos das playlists").items.mapNotNull { it.browseId })
        assertEquals(listOf("apple_music_web:br:album:103"),
            normalized.getValue("Lançamentos dos artistas").items.mapNotNull { it.browseId })
        assertEquals(listOf("apple_music_web:br:album:104"),
            normalized.getValue("Álbuns das playlists").items.mapNotNull { it.browseId })
        assertEquals(listOf("apple_music_web:br:album:101"),
            normalized.getValue("Álbuns do estilo").items.mapNotNull { it.browseId })
        assertEquals(listOf("apple_music_web:br:song:201"),
            normalized.getValue("Músicas das playlists").items.mapNotNull { it.browseId })
    }

    @Test fun albumDiscoveryContinuesWhenArtistDiversityIsStillBelowItsFloor() {
        assertTrue(amsStyleNeedsAlbumDiscovery(albumCount=15,artistCount=7))
        assertTrue(amsStyleNeedsAlbumDiscovery(albumCount=11,artistCount=8))
        assertFalse(amsStyleNeedsAlbumDiscovery(albumCount=15,artistCount=8))
    }

    @Test fun recentReleaseShelfUsesExplicitOneYearFallbackAndRejectsAmbiguousOrFutureDates() {
        val today = java.time.LocalDate.of(2026,12,14)
        fun album(id: String, daysAgo: Long) = AppleMusicWebItem(
            id,AppleMusicWebKind.ALBUM,"br","Album $id",artistName="Artist",
            storeUrl="https://music.apple.com/br/album/album-$id/$id",
            releaseDate=today.minusDays(daysAgo).toString(),
        )
        val recent = album("101",90)
        val older = album("102",300)
        val future = AppleMusicWebItem(
            "103",AppleMusicWebKind.ALBUM,"br","Future",artistName="Artist",
            storeUrl="https://music.apple.com/br/album/future/103",
            releaseDate=today.plusDays(1).toString(),
        )
        val conflicting = album("104",50)
        val conflictingDate = conflicting.copy(releaseDate=today.minusDays(60).toString())
        val rows = listOf(recent,older,future,conflicting,conflictingDate)
        val ids = rows.map { it.id }

        val sixMonths = amsStyleRecentReleaseShelf(
            ids,"br",rows,today=today,heading="Lançamentos",maxAgeDays=180,
        )
        val oneYear = amsStyleRecentReleaseShelf(
            ids,"br",rows,today=today,heading="Lançamentos",maxAgeDays=365,
        )

        assertEquals(setOf("apple_music_web:br:album:101"),
            sixMonths?.items.orEmpty().mapNotNull { it.browseId }.toSet())
        assertEquals(setOf("apple_music_web:br:album:101","apple_music_web:br:album:102"),
            oneYear?.items.orEmpty().mapNotNull { it.browseId }.toSet())
    }

    @Test fun droneProfessionalPlaylistSeedRequiresExactEditorialIdentityAndCredit() {
        val id = "pl.61c6956ec0f848dda593a2405a989ead"
        val identity = AppleMusicWebItem(
            id,AppleMusicWebKind.PLAYLIST,"br","Intense Focus Ambient Drone",
            artistName="Nettwerk Records",
            storeUrl="https://music.apple.com/br/playlist/intense-focus-ambient-drone/$id",
            playlistType="editorial",
        )
        val card = ShelfItem(identity.title,"Nettwerk Records",null,null,identity.scopedId)

        assertTrue(amsVerifiedProfessionalStylePlaylist(identity,"drone","br"))
        assertTrue(amsStyleCuratorPlaylistDetailMatches(identity,id,"br","drone",card))
        // The curated-room path may not carry the original room card into the
        // detail validator; the exact native professional seed remains valid.
        assertTrue(amsStyleCuratorPlaylistDetailMatches(identity,id,"br","drone",null))
        val wrongTitle = identity.copy(title="Ambient Drone")
        assertFalse(amsStyleCuratorPlaylistDetailMatches(
            wrongTitle,id,"br","drone",card.copy(title="Ambient Drone"),
        ))
        val wrongCredit = identity.copy(artistName="Another label")
        assertFalse(amsStyleCuratorPlaylistDetailMatches(
            wrongCredit,id,"br","drone",card.copy(subtitle="Another label"),
        ))
        val wrongId = identity.copy(id="pl.unknown",
            storeUrl="https://music.apple.com/br/playlist/intense-focus-ambient-drone/pl.unknown")
        assertFalse(amsStyleCuratorPlaylistDetailMatches(
            wrongId,"pl.unknown","br","drone",card.copy(browseId=wrongId.scopedId),
        ))
        val nonEditorial = identity.copy(playlistType="external")
        assertFalse(amsStyleCuratorPlaylistDetailMatches(
            nonEditorial,id,"br","drone",card,
        ))
    }

    @Test fun searchNominatedArtistRequiresExactArtistTrackOrAlbumEvidence() {
        val candidate = AppleMusicWebItem(
            "artist-201",AppleMusicWebKind.ARTIST,"br","Ambient Artist",
            genreNames=listOf("Electronic"),
        )
        val exactAlbum = AppleMusicWebItem(
            "album-201",AppleMusicWebKind.ALBUM,"br","Ambient Techno Album",
            genreNames=listOf("Ambient Techno"),
        )
        val exactSong = AppleMusicWebItem(
            "song-201",AppleMusicWebKind.SONG,"br","Ambient Techno Track",
            genreNames=listOf("Ambient Techno"),
        )

        assertTrue(amsArtistSearchCandidateHasExactStyleEvidence(
            candidate,null,emptyList(),listOf(exactAlbum),emptyList(),emptyList(),"ambient techno","br",
        ))
        assertTrue(amsArtistSearchCandidateHasExactStyleEvidence(
            candidate,null,listOf(exactSong),emptyList(),emptyList(),emptyList(),"ambient techno","br",
        ))
        assertTrue(amsArtistSearchCandidateHasExactStyleEvidence(
            candidate,exactAlbum,emptyList(),emptyList(),emptyList(),emptyList(),"ambient techno","br",
        ))
        assertFalse(amsArtistSearchCandidateHasExactStyleEvidence(
            candidate,null,emptyList(),emptyList(),emptyList(),emptyList(),"ambient techno","br",
        ))
        assertFalse(amsArtistSearchCandidateHasExactStyleEvidence(
            candidate,null,emptyList(),listOf(exactAlbum.copy(storefront="us")),emptyList(),emptyList(),
            "ambient techno","br",
        ))
        assertFalse(amsArtistSearchCandidateHasExactStyleEvidence(
            candidate,null,emptyList(),listOf(exactAlbum.copy(artistId="artist-202")),
            emptyList(),emptyList(),"ambient techno","br",
        ))
        assertFalse(amsArtistSearchCandidateHasExactStyleEvidence(
            candidate,null,listOf(exactSong.copy(artistId="artist-202")),
            emptyList(),emptyList(),emptyList(),"ambient techno","br",
        ))
    }

    @Test fun similarArtistShelfIsOnlyEvidenceWhenTheSameNativeArtistHasTheExactStyleTag() {
        val identity = AppleMusicWebItem(
            "201",AppleMusicWebKind.ARTIST,"br","Ambient Artist",
            genreNames=listOf("Electronic"),
        )
        val exactSimilar = identity.copy(genreNames=listOf("Ambient Techno"))

        assertTrue(amsArtistSimilarShelfHasExactStyleEvidence(
            identity,listOf(exactSimilar),"ambient techno","br",
        ))
        assertFalse(amsArtistSimilarShelfHasExactStyleEvidence(
            identity,listOf(exactSimilar.copy(id="202")),"ambient techno","br",
        ))
        assertFalse(amsArtistSimilarShelfHasExactStyleEvidence(
            identity,listOf(exactSimilar.copy(storefront="us")),"ambient techno","br",
        ))
        assertFalse(amsArtistSimilarShelfHasExactStyleEvidence(
            identity,listOf(exactSimilar.copy(genreNames=listOf("Electronic"))),"ambient techno","br",
        ))
    }

    @Test fun linkedExactAlbumsRemainEligibleForBoundedGuestArtistDiscovery() {
        val known = listOf("1","2","3","4","5","6")
        assertEquals(listOf("1","2","3","4"),
            amsStyleArtistAlbumDetailIds(emptyList(),known,known.toSet(),true))
        assertEquals(emptyList<String>(),
            amsStyleArtistAlbumDetailIds(emptyList(),known,known.toSet(),false))
        val unresolved = (10..35).map { it.toString() }
        val result = amsStyleArtistAlbumDetailIds(
            unresolved + unresolved,known + unresolved,known.toSet(),true,
        )
        assertEquals(unresolved.take(18) + known.take(4),result)
        assertEquals(result.size,result.distinct().size)
    }

    @Test fun exactGenreTracksInsideVerifiedAlbumsCanNominateAdditionalArtists() {
        val exactTrack = AppleMusicWebItem(
            "301",AppleMusicWebKind.SONG,"br","Ambient Techno Track",
            artistName="Guest Artist",artistId="999",albumId="201",
            storeUrl="https://music.apple.com/br/album/ambient-techno/201?i=301",
            genreNames=listOf("Ambient Techno"),
        )
        val broadTrack = exactTrack.copy(genreNames=listOf("Electronic"))
        val conflictingTrack = exactTrack.copy(artistId="1000")

        assertEquals(listOf("999"),
            amsStyleExactSongArtistIds(listOf(exactTrack),"br","ambient techno"))
        assertTrue(amsStyleExactSongArtistIds(listOf(broadTrack),"br","ambient techno").isEmpty())
        assertTrue(amsStyleExactSongArtistIds(
            listOf(exactTrack,conflictingTrack),"br","ambient techno",
        ).isEmpty())
        assertTrue(amsStyleExactSongArtistIds(
            listOf(exactTrack.copy(storefront="us",
                storeUrl="https://music.apple.com/us/album/ambient-techno/201?i=301")),
            "br","ambient techno",
        ).isEmpty())
    }

    @Test fun sourceSupplementDoesNotDispatchLandingAndRevocationOrRouteSwitchWithdrawsCards() = runBlocking {
        var current:ProviderPolicyGate?=gate()
        val pending=CompletableDeferred<Unit>()
        var nativeCalls=0
        var sourceCalls=0
        val card=ShelfItem("Track","Artist",null,null,"apple_music_web:br:song:123")
        val session=AppleMusicWebEditorialUiSession(this,{current},
            {ProviderCallResult.Denied},{_,_,_->nativeCalls++;ProviderCallResult.Denied},
            readSourceGenre={tag,_->
                sourceCalls++
                if(tag=="v-pop")pending.await()
                ProviderCallResult.Success(AriaSourceGenreProjection(tag,listOf(HomeShelf("Músicas do estilo",
                    listOf(card),catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS)),emptyMap()))
            })
        session.loadSourceGenre("progressive metal")
        yield()
        assertEquals(1,sourceCalls)
        assertEquals(0,nativeCalls)
        assertTrue(session.containsSourceCard("progressive metal",card))
        assertTrue(session.state.value.genres.isEmpty())
        session.loadSourceGenre("progressive metal")
        yield()
        assertEquals(1,sourceCalls)
        session.loadSourceGenre("v-pop")
        yield()
        assertFalse(session.containsSourceCard("progressive metal",card))
        session.loadSourceGenre(null)
        pending.complete(Unit)
        yield()
        assertNull(session.state.value.sourceGenre)
        session.loadSourceGenre("progressive metal")
        yield()
        assertTrue(session.containsSourceCard("progressive metal",card))
        current=null
        assertFalse(session.containsSourceCard("progressive metal",card))
        session.purgeRevoked()
        assertNull(session.state.value.sourceGenre)
    }

    @Test fun actualSessionAdmitsTypedStationAndSongContinuationsAndRejectsWrongKinds():Unit=runBlocking{
        val g=gate()
        val curator=AppleMusicWebCuratorRef("976439543","br","Apple Music Metal")
        val stationRoom=room.copy(curatorId=curator.id,title="Estações",id="126")
        val songRoom=room.copy(curatorId=curator.id,title="Faixas em destaque",id="127")
        val stationReq=AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(stationRoom,"station-next"),curator=curator,tag="metal",resourceKind=AppleMusicWebKind.STATION)
        val songReq=AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(songRoom,"song-next"),curator=curator,tag="metal",resourceKind=AppleMusicWebKind.SONG)
        val station=ShelfItem("Station","",null,null,"apple_music_web:br:station:ra.123",
            appleStoreUrl="https://music.apple.com/br/station/metal/ra.123")
        val bad=station.copy(browseId="apple_music_web:us:station:ra.123")
        val song=ShelfItem("Song","Artist",null,null,"apple_music_web:br:song:123",
            appleStoreUrl="https://music.apple.com/br/album/album/456?i=123")
        val playlist=ShelfItem("Wrong playlist","",null,null,"apple_music_web:br:playlist:pl.123456")
        val session=AppleMusicWebEditorialUiSession(this,{g},{error("unexpected home")},
            { _,_,_->ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOf(shelf),listOf(stationReq,songReq),curator))) },
            readNext={request->ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(
                if(request==stationReq)listOf(HomeShelf("Estações",listOf(station,bad),catalogRole=CatalogShelfRole.GENRE_STATIONS))
                else listOf(HomeShelf("Faixas em destaque",listOf(song,playlist),catalogRole=CatalogShelfRole.GENRE_FEATURED_SONGS)),
                curator=curator)))})
        session.loadGenre("metal");yield()
        session.loadGenreModuleNext("metal",CatalogShelfRole.GENRE_STATIONS);yield()
        session.loadGenreModuleNext("metal",CatalogShelfRole.GENRE_FEATURED_SONGS);yield()
        val paging=session.state.value.paging["metal"]!!
        assertEquals(listOf(station),paging.additionalByHeading["Estações"])
        assertEquals(listOf(song),paging.additionalByHeading["Faixas em destaque"])
        val displayed=amsGenreWithPlaylistContinuation(listOf(shelf),paging)
        assertEquals(listOf(station),displayed.single{it.catalogRole==CatalogShelfRole.GENRE_STATIONS}.items)
        assertEquals(listOf(song),displayed.single{it.catalogRole==CatalogShelfRole.GENRE_FEATURED_SONGS}.items)
        assertFalse(session.containsCard("metal",bad))
        assertFalse(session.containsCard("metal",playlist))
    }

}
