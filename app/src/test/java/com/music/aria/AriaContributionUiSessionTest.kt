package com.music.aria

import com.music.aria.data.providers.*
import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.AriaSearchType
import com.music.aria.ui.NeighborVote
import com.music.aria.ui.neighborVotes
import com.music.aria.ui.rankNeighbors
import com.music.aria.ui.sameVerifiedSelection
import com.music.aria.ui.AriaReferenceCatalog
import com.music.aria.ui.AriaContributionUiSession
import com.music.aria.ui.AriaNativeDetailSource
import com.music.aria.ui.AriaNativeDetailRoute
import com.music.aria.ui.AriaNativeDetailSnapshot
import com.music.aria.ui.AriaNativeDetailCursor
import com.music.aria.ui.AriaNativeDetailChunk
import com.music.aria.data.model.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Test

class AriaContributionUiSessionTest {
    @Test fun neighborRankingCountsDistinctCatalogsAndPreservesSourceOrderEvidence(){
        val a=AriaReferenceCatalog.AMS
        val y=AriaReferenceCatalog.YOUTUBE_MUSIC
        val s=AriaReferenceCatalog.SPOTIFY
        fun group(label:String,vararg sources:AriaReferenceCatalog):VerifiedReferenceGroup {
            val keys=sources.map{ReferenceNativeKey(AriaSearchType.ARTIST,it,label+it.name)}.toSet()
            return VerifiedReferenceGroup(AriaSearchType.ARTIST,keys,titles=keys.associateWith{label})
        }
        fun votes(g:VerifiedReferenceGroup,pos:Int)=g.keys.map{
            NeighborVote(it,ShelfItem(g.titles.getValue(it),"Artista",null,null,it.id),pos)
        }
        val root=group("Root",a,y,s)
        val early=group("Early",a,y)
        val late=group("Late",s,y)
        val all=group("All",s,a,y)
        val proofs=listOf(early,late,all,root)
        val rows=votes(late,4)+votes(all,8)+votes(early,1)+votes(root,1)
        val hits=rankNeighbors(root,rows+rows,proofs)
        assertEquals(listOf(all,early,late),hits.map{it.proof})
        assertEquals(listOf(3,2,2),hits.map{it.votes.size})
        assertEquals("Late",hits.last().card(a).title)
        assertTrue(rankNeighbors(root,listOf(rows.first(),rows.first()),proofs).isEmpty())
        assertTrue(rankNeighbors(root,rows,emptyList()).isEmpty())
        val conflict=early.copy(keys=early.keys+ReferenceNativeKey(AriaSearchType.ARTIST,a,"duplicate"))
        assertTrue(rankNeighbors(root,rows,listOf(conflict)).isEmpty())
    }

    @Test fun relatedArtistNamesAreInsufficientAndRoutesStayScoped(){
        val a=AriaReferenceCatalog.AMS
        val s=AriaReferenceCatalog.SPOTIFY
        val y=AriaReferenceCatalog.YOUTUBE_MUSIC
        val root=VerifiedReferenceGroup(AriaSearchType.ARTIST,
            setOf(a,s,y).map{ReferenceNativeKey(AriaSearchType.ARTIST,it,"123")}.toSet())
        fun card(route:String)=ShelfItem("Artist","Artista",null,null,route)
        val spotify=card("spotify:artist:"+"z".repeat(22))
        val yt=card("youtube_music:br:artist:UCartist")
        val rows=neighborVotes(root,mapOf(
            a to listOf(card("apple_music_web:br:artist:123"),spotify),
            s to listOf(spotify,spotify),
            y to listOf(yt,card("youtube_music:us:artist:UCartist"))))
        assertEquals(2,rows.size)
        val one=proofArtist(s,"z".repeat(22),false)
        val two=proofArtist(y,"UCartist",true)
        fun verified(other:DirectReferenceArtist)=buildVerifiedReferenceGraph(
            matchDirectReferenceArtists(listOf(one,other))).groups
        assertTrue(rankNeighbors(root,rows,verified(two.copy(editions=emptyList()))).isEmpty())
        assertEquals(1,rankNeighbors(root,rows,verified(two)).size)
    }

    @Test fun artistSelectionSurvivesArtworkOnlyRefreshButRejectsChangedOrMissingMetadata(){
        val provider=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val id=CatalogNativeIdentity(provider,CatalogSearchKind.ARTIST,"123","br")
        val row=CatalogSearchItem(id,"Artist")
        val url="https://is1-ssl.mzstatic.com/image/artist"
        val enriched=row.copy(artworkUrl=url,artworkSources=listOf(SearchArtworkSource(provider,url)))
        assertTrue(sameVerifiedSelection(row,enriched))
        assertTrue(sameVerifiedSelection(enriched,row))
        assertFalse(sameVerifiedSelection(row,null))
        assertFalse(sameVerifiedSelection(row,enriched.copy(title="Artist Tribute")))
        assertFalse(sameVerifiedSelection(row,enriched.copy(identity=id.copy(nativeId="456"))))
        assertFalse(sameVerifiedSelection(row,enriched.copy(identity=id.copy(storefront="us"))))
        val track=row.copy(identity=id.copy(kind=CatalogSearchKind.TRACK))
        assertFalse(sameVerifiedSelection(track,track.copy(artworkUrl=url)))
    }
    @Test fun appleStreamingArtistRequiresExactUnambiguousForwardLink() {
        val id="02020202-0202-4202-a202-020202020202"
        val stream="63cc5d1f-f096-4c94-a43f-ecb32ea94161"
        val specific="64785d6c-2eeb-4f86-9418-b6c2d6c53c13"
        fun row(path:String,type:String=stream) =
            """{"type-id":"$type","target-type":"url","direction":"forward","ended":false,"attributes":[],"url":{"resource":"https://music.apple.com/$path"}}"""
        fun ids(rows:String,subject:String=id)=referenceArtistLinks(id,
            """{"id":"$subject","relations":[$rows]}""").filter { it.catalog==AriaReferenceCatalog.AMS }.map { it.nativeId }
        val good=row("br/artist/beyonc%C3%A9/123?uo=4")
        assertEquals(listOf("123"),ids(good))
        assertEquals(listOf("123"),ids(good+","+row("artist/id123",specific)))
        assertTrue(ids(good+","+row("artist/456",specific)).isEmpty())
        assertTrue(ids(good,id.reversed()).isEmpty())
        for(bad in listOf(good.replace("forward","backward"),good.replace("false","true"),
            good.replace("[]","[\"video\"]"),good.replace("apple.com","apple.com.evil"),
            good.replace(stream,"769085a1-c2f7-4c24-a532-2375a77693bd"),row("artist/123?i=1"),
            row("artist/a%2fb/123"),row("us/album/123"),row("artist/0123"))) {
            assertTrue(bad,ids(bad).isEmpty())
        }
    }
    private val y=BuiltInProviderKeys.YOUTUBE_MUSIC
    private val s=BuiltInProviderKeys.SPOTIFY
    private fun policy(enabled:Set<ProviderKey>)=ProviderCapabilityPolicy(
        listOf(y,s).map{ProviderDescriptor(it,setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY)},
        listOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY).associateWith{
            listOf(y,s).mapIndexed{i,k->ProviderChoice(k,k in enabled,i)}})
    private fun adapter(provider:ProviderKey,count:MutableMap<ProviderKey,Int>)=object:CatalogSearchAdapter{
        override val key=provider
        override val kinds=setOf(CatalogSearchKind.TRACK)
        override suspend fun search(request:CatalogSearchRequest):ProviderCallResult<CatalogSearchPage>{
            count[provider]=(count[provider]?:0)+1
            val market=if(provider==y)"br" else null
            val id=if(provider==y)"song${request.page}" else (if(request.page==1)"a" else "b").repeat(22)
            val item=CatalogSearchItem(CatalogNativeIdentity(provider,request.kind,id,market),if(request.page==1)"Same title" else "Song two","Artist",
                artistNativeId=if(provider==y)"UCartist" else "z".repeat(22))
            return ProviderCallResult.Success(CatalogSearchPage(provider,ProviderCapability.CATALOG_SEARCH,market,
                request.kind,listOf(item),request.page,request.page==1,false,
                if(request.page==1)CatalogSearchContinuation(provider,request.kind,request.query,request.storefront,2,20,"cursor") else null))
        }
    }
    private fun proofArtist(catalog:AriaReferenceCatalog,id:String,youtube:Boolean)=DirectReferenceArtist(catalog,id,"Artist",
        listOf("First","Second").mapIndexed{index,title->
            val firstId=if(youtube)"song${index+1}" else (if(index==0)"a" else "b").repeat(22)
            DirectReferenceEdition(catalog,"$id-edition-$index",id,title,2025,true,setOf(id),listOf(
                DirectReferenceTrack(firstId,if(index==0)"Same title" else "Song two",180000,1,setOf(id)),
                DirectReferenceTrack("$id-extra-$index","Another $index",190000,2,setOf(id))))
        })
    private val evidenceFactory:(ProviderPolicyGate)->AriaReferenceSearchEvidence={
        AriaReferenceSearchEvidence{_,_->
            val pairs=matchDirectReferenceArtists(listOf(
                proofArtist(AriaReferenceCatalog.YOUTUBE_MUSIC,"UCartist",true),
                proofArtist(AriaReferenceCatalog.SPOTIFY,"z".repeat(22),false)))
            AriaReferenceSearchProof{pairs}
        }
    }
    @Test fun artistCacheRebuildsProofAfterRestartAndRejectsStaleOrRevokedInputs()=runTest{
        val dir=java.nio.file.Files.createTempDirectory("aria-proof").toFile()
        try{
            var time=System.currentTimeMillis()
            val gate=ProviderPolicyGate(policy(setOf(y,s)))
            val facts=evidenceFactory(gate).verify("Artist",emptyList())
            val proof=object:AriaReferenceSearchProof{
                override fun currentPairs()=facts.currentPairs()
                override fun currentRows()=listOf(CatalogSearchItem(
                    CatalogNativeIdentity(s,CatalogSearchKind.ARTIST,"z".repeat(22),null),
                    "Artist",null,artworkUrl="https://example.org/image?token=private"))
            }
            AriaArtistProofCache(dir).save("Artist",proof,time)
            assertFalse(dir.listFiles()!!.single().readText().contains("private"))
            val reopened=AriaArtistProofCache(dir)
            val p=checkNotNull(reopened.read("Artist",gate){time})
            assertEquals(1,p.currentPairs().size)
            assertEquals("Artist",p.currentRows().single().title)
            assertNull(p.currentRows().single().artworkUrl)
            assertNull(reopened.read("Other",gate){time})
            gate.replace(policy(setOf(y)))
            assertTrue(p.currentPairs().isEmpty())
            assertNull(reopened.read("Artist",gate){time})
            gate.replace(policy(setOf(y,s)))
            time+=300001L
            assertNull(reopened.read("Artist",gate){time})
            reopened.save("Artist",proof,time)
            dir.listFiles()!!.single().writeText("{")
            assertNull(reopened.read("Artist",gate){time})
            reopened.save("Artist",null,time+1)
            assertNull(reopened.read("Artist",gate){time+1})
        }finally{dir.deleteRecursively()}
        Unit
    }
    @Test fun aStalledProviderCannotKeepSearchLoading()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val stalled=object:CatalogSearchAdapter{
            override val key=y
            override val kinds=setOf(CatalogSearchKind.TRACK)
            override suspend fun search(request:CatalogSearchRequest):ProviderCallResult<CatalogSearchPage>{
                delay(120000)
                error("late")
            }
        }
        val count=mutableMapOf<ProviderKey,Int>()
        val ui=AriaContributionUiSession(this,{gate},{listOf(stalled,adapter(s,count))},evidenceFactory=evidenceFactory)
        ui.start("Artist",setOf(CatalogSearchKind.TRACK))
        advanceUntilIdle()
        assertEquals(1,count[s])
        assertFalse(ui.search.value.loading)
        assertTrue(testScheduler.currentTime<120000)
        ui.clear()
    }
    @Test fun indexPagesFollowParentIdentitiesAndExpireTogether()=kotlinx.coroutines.runBlocking{
        var valid=true
        val artist="01010101-0101-4101-a101-010101010101"
        val group=artist.replaceFirst("01","02")
        val release=artist.replaceFirst("01","03")
        fun row(ns:String,id:String)=kotlinx.serialization.json.Json.parseToJsonElement(
            """{"identity":{"namespace":"$ns","id":"$id"}}""") as kotlinx.serialization.json.JsonObject
        val a=row("musicbrainz_release_group",group)
        val b=row("musicbrainz_release",release)
        val access=object:AriaStaticPageAccess{
            override val binding="root"
            override fun pageAt(route:String,page:Int):AriaPagedCatalogPage?=null
            override fun page(route:String,cursor:AriaPagedCursor?):AriaPagedCatalogPage?=when(route){
                "entity/musicbrainz_artist/$artist/artist_release_groups"->AriaPagedCatalogPage(listOf(a),1,null)
                "entity/musicbrainz_release_group/$group/group_editions"->AriaPagedCatalogPage(listOf(b),1,null)
                "entity/musicbrainz_release/$release/edition_tracks"->AriaPagedCatalogPage(
                    listOf(row("musicbrainz_edition_track_occurrence",if(cursor==null)"1" else "2")),2,
                    if(cursor==null)AriaPagedCursor(binding,route,1)else null)
                else->null
            }
        }
        val s=AriaStaticMetadataSession("g",access,access,access){valid}
        val first=checkNotNull(AriaIndexDiscography(s,artist){valid}.first())
        assertNull(first.open(row("musicbrainz_release_group",release)))
        val albums=checkNotNull(first.open(a))
        val tracks=checkNotNull(albums.open(b))
        assertEquals(2,tracks.total())
        val next=checkNotNull(tracks.more())
        assertNotEquals(next.rows(),tracks.rows())
        assertNull(next.more())
        valid=false
        assertTrue(next.rows().isEmpty())
        assertNull(tracks.more())
        assertNull(first.open(a))
    }
    @Test fun indexKeysKeepMarksAndSymbolsButNormalizePunctuation(){
        assertEquals("caligula s horse",indexArtistKey("Caligula’s Horse"))
        assertEquals(indexArtistKey("Caligula’s Horse"),indexArtistKey("Caligula's Horse"))
        assertEquals("ac dc",indexArtistKey("ＡＣ/DC"))
        assertEquals("beyoncé",indexArtistKey("Beyonce\u0301"))
        assertNotEquals(indexArtistKey("Beyoncé"),indexArtistKey("Beyonce"))
        assertNotEquals(indexArtistKey("A+B"),indexArtistKey("A B"))
        assertTrue(indexArtistKey("---").isEmpty())
    }
    @Test fun onlyReciprocalConfirmedLinksMayBindAnIndexArtist()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val id="01010101-0101-4101-a101-010101010101"
        val spotify=AriaReferenceCatalog.SPOTIFY
        val youtube=AriaReferenceCatalog.YOUTUBE_MUSIC
        val a=AriaIndexArtist(id,"Artist",mapOf(spotify to "z".repeat(22),youtube to "UCartist"))
        var now=0L
        var active=true
        val index=AriaIndexEngine({listOf(a)},{active},{now})
        val seed=AriaDirectReferenceReader.Seed(spotify,"z".repeat(22),"Artist")
        assertEquals(youtube,index.seeds("Artist",listOf(seed)).single().catalog)
        assertTrue(index.seeds("Artist",listOf(seed,seed.copy(nativeId="other"))).isEmpty())
        val homonyms=listOf(seed,seed.copy(nativeId="other"))
        assertTrue(index.previewIds("Artist",homonyms).isEmpty())
        val observed=homonyms+seed.copy(catalog=youtube,nativeId="UCartist")
        assertEquals(a.ids,index.previewIds("Artist",observed))
        assertTrue(index.previewIds("Unrelated",observed).isEmpty())
        assertNull(index.read("Artist",gate))
        val proof=evidenceFactory(gate).verify("Artist",emptyList())
        index.commit("Artist",gate,proof)
        assertEquals(id,index.confirmedMbid("Artist",gate))
        val p=checkNotNull(index.read("Artist",gate))
        active=false;assertTrue(p.currentPairs().isEmpty())
        active=true;now=300001;assertNull(index.read("Artist",gate))
        val other=a.copy(mbid="02020202-0202-4202-a202-020202020202",ids=emptyMap())
        val resolved=AriaIndexEngine({listOf(other,a)})
        resolved.commit("Artist",gate,proof)
        assertEquals(id,resolved.confirmedMbid("Artist",gate))
        assertEquals(youtube,resolved.seeds("Artist",listOf(seed)).single().catalog)
        val shared=AriaIndexEngine({listOf(a,other.copy(ids=mapOf(spotify to seed.nativeId)))})
        shared.commit("Artist",gate,proof)
        assertNull(shared.confirmedMbid("Artist",gate))
        assertTrue(shared.previewIds("Artist",observed).isEmpty())
        assertTrue(shared.seeds("Artist",listOf(seed)).isEmpty())
        val conflict=AriaIndexEngine({listOf(a,other.copy(ids=a.ids))})
        conflict.commit("Artist",gate,proof)
        assertNull(conflict.confirmedMbid("Artist",gate))
        val ambiguous=AriaIndexEngine({listOf(a,a.copy(mbid=id.reversed()))})
        ambiguous.commit("Artist",gate,proof)
        assertNull(ambiguous.confirmedMbid("Artist",gate))
        index.commit("Artist",gate,proof)
        gate.replace(policy(setOf(y)))
        assertNull(index.read("Artist",gate))
    }
    @Test fun shortDeferredPageUsesOneWindowWithoutAdvancingLimitTwice()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val calls=mutableMapOf<ProviderKey,Int>()
        val windows=mutableListOf<Boolean>()
        val base=evidenceFactory(gate)
        val source=object:AriaReferenceSearchEvidence by base {
            override suspend fun verifyWindow(query:String,rows:List<CatalogSearchItem>,
                pagePreferred:Set<Pair<AriaReferenceCatalog,String>>,firstMixedPage:Boolean,
                onPartial:(AriaReferenceSearchProof)->Unit):AriaReferenceSearchProof{
                windows+=firstMixedPage
                val proof=base.verify(query,rows)
                return object:AriaReferenceSearchProof by proof {
                    override fun deferredEditions()=firstMixedPage
                }
            }
        }
        val ui=AriaContributionUiSession(this,{gate},{listOf(adapter(y,calls),adapter(s,calls))},
            evidenceFactory={source})
        ui.start("Artist",CatalogSearchKind.entries.toSet());advanceUntilIdle()
        val initial=calls.toMap()
        val prefix=ui.visibleVerifiedRows().map{it.identity}
        assertTrue(prefix.isNotEmpty())
        ui.more();advanceUntilIdle()
        assertEquals(listOf(true,false),windows.take(2))
        assertEquals(initial.mapValues{it.value+1},calls)
        assertEquals(40,ui.search.value.visibleLimit)
        assertEquals(prefix,ui.visibleVerifiedRows().take(prefix.size).map{it.identity})
        ui.clear()
    }
    @Test fun committedResultsCollapseVerifiedIdentitiesAndRevocationRemovesUnconfirmed()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val calls=mutableMapOf<ProviderKey,Int>()
        val ui=AriaContributionUiSession(this,{gate},{listOf(adapter(y,calls),adapter(s,calls))},
            evidenceFactory=evidenceFactory)
        assertTrue(calls.isEmpty())
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertEquals(1,ui.search.value.rows.size)
        val row=ui.search.value.rows.single()
        val key=ui.cardKey(row)!!
        ui.open(key)
        val detail=ui.detail.value!!.snapshot!!
        assertEquals(BrowseType.OTHER,detail.page.type)
        assertEquals(emptyList<Song>(),(detail.page.songs as UiState.Success).data)
        assertFalse(detail.tracks.single().hasAudioPreview)
        ui.backDetail()
        ui.more();advanceUntilIdle()
        assertEquals(2,ui.search.value.rows.size)
        assertEquals("Same title",ui.search.value.rows.first().title)
        ui.open(key);assertNotNull(ui.detail.value)
        gate.replace(policy(setOf(s)))
        // Revocation of one of two corroborating sources invalidates the
        // public row even if the representative source remains enabled.
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertTrue(ui.search.value.rows.isEmpty())
        assertNull(ui.detail.value)
        ui.open(key);assertNull(ui.detail.value)
    }
    @Test fun userDrivenPagesKeepAllEarlierVerifiedRowsAndHonorTypeFilter()=checkPageWindows(false)
    @Test fun shortMixedPageReadsEachWorkTypeAtMostOnce()=checkPageWindows(true)
    @Test fun sparseCorrectionTargetsActualEditionIdsOnlyOnce()=checkPageWindows(true,true)
    @Test fun repeatedLetterColdMissRecoversOnlyAfterFreshProof()=checkPageWindows(true,true,true)
    @Test fun repeatedLetterPersistentMissStopsWithoutPublishingGuesses()=checkPageWindows(true,true,true,true)
    private fun checkPageWindows(mixed:Boolean,typo:Boolean=false,cold:Boolean=false,unavailable:Boolean=false)=runTest{
        val lookups=mutableListOf<String>()
        val targeted=mutableSetOf<Pair<AriaReferenceCatalog,String>>()
        val requested=mutableListOf<Pair<CatalogSearchKind,Int>>()
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        fun artistId(provider:ProviderKey)=if(provider==y)"UCartist"else "z".repeat(22)
        fun trackId(provider:ProviderKey,page:Int)=if(provider==y)"song$page"else ("t"+page).padEnd(22,'x')
        fun albumId(provider:ProviderKey,page:Int)=if(provider==y)"MPREb_album$page"else ("a"+page).padEnd(22,'x')
        fun providerAdapter(provider:ProviderKey)=object:CatalogSearchAdapter{
            override val key=provider
            override val kinds=CatalogSearchKind.entries.toSet()
            override suspend fun search(request:CatalogSearchRequest):ProviderCallResult<CatalogSearchPage>{
                val market=if(provider==y)"br"else null
                lookups+=request.query
                val page=request.page
                val item=when(request.kind){
                    CatalogSearchKind.ARTIST->CatalogSearchItem(CatalogNativeIdentity(provider,request.kind,artistId(provider),market),"Artist")
                    CatalogSearchKind.ALBUM->CatalogSearchItem(CatalogNativeIdentity(provider,request.kind,albumId(provider,page),market),"Edition $page","Artist",artistNativeId=artistId(provider))
                    CatalogSearchKind.TRACK->CatalogSearchItem(CatalogNativeIdentity(provider,request.kind,trackId(provider,page),market),"Track $page","Artist",
                        artistNativeId=artistId(provider),albumNativeId=albumId(provider,page))
                }
                requested+=request.kind to page
                if(cold && request.query=="Artistt" && request.kind!=CatalogSearchKind.ARTIST)
                    return ProviderCallResult.Success(CatalogSearchPage(provider,ProviderCapability.CATALOG_SEARCH,market,
                        request.kind,emptyList(),page,false,false,null))
                val more=(request.kind==CatalogSearchKind.TRACK || mixed&&request.kind==CatalogSearchKind.ALBUM)&&page<7
                return ProviderCallResult.Success(CatalogSearchPage(provider,ProviderCapability.CATALOG_SEARCH,market,request.kind,listOf(item),
                    page,more,false,if(more)CatalogSearchContinuation(provider,request.kind,request.query,request.storefront,page+1,20,"next$page")else null))
            }
        }
        fun observed(provider:ProviderKey,page:Int):DirectReferenceArtist{
            val c=if(provider==y)AriaReferenceCatalog.YOUTUBE_MUSIC else AriaReferenceCatalog.SPOTIFY
            val id=artistId(provider)
            val baseline=listOf("Foundation A","Foundation B").mapIndexed{idx,title->
                DirectReferenceEdition(c,id+"base"+idx,id,title,2024,true,setOf(id),(1..2).map{pos->
                    DirectReferenceTrack(id+"base"+idx+pos,"Base $idx $pos",160000+pos.toLong(),pos,setOf(id))
                })
            }
            val current=DirectReferenceEdition(c,albumId(provider,page),id,"Edition $page",2025,true,setOf(id),listOf(
                DirectReferenceTrack(trackId(provider,page),"Track $page",180000,1,setOf(id))))
            return DirectReferenceArtist(c,id,"Artist",baseline+current)
        }
        var proofCalls=0
        val ui=AriaContributionUiSession(this,{gate},{listOf(providerAdapter(y),providerAdapter(s))},
            evidenceFactory={object:AriaReferenceSearchEvidence{
                override suspend fun verify(query:String,rows:List<CatalogSearchItem>)=verify(query,rows,emptySet())
                override suspend fun verify(query:String,rows:List<CatalogSearchItem>,pagePreferred:Set<Pair<AriaReferenceCatalog,String>>):AriaReferenceSearchProof{
                    if(cold && (unavailable || rows.none{it.identity.kind!=CatalogSearchKind.ARTIST}))
                        return AriaReferenceSearchProof{emptyList()}
                    targeted.addAll(pagePreferred)
                    proofCalls++
                    val pages=pagePreferred.mapNotNull{(_,id)->(1..7).singleOrNull{page->id==albumId(y,page)||id==albumId(s,page)}}
                    val page=pages.firstOrNull()?:1
                    val pairs=matchDirectReferenceArtists(listOf(observed(y,page),observed(s,page)))
                    return AriaReferenceSearchProof{pairs}
                }
            }})
        if(cold){
            ui.start("Artistt",CatalogSearchKind.entries.toSet())
            advanceUntilIdle()
            assertEquals("Artistt",ui.search.value.query)
            assertTrue(ui.correctionRetried)
            assertEquals(6,lookups.count{it=="Artistt"})
            assertEquals(6,lookups.count{it=="Artist"})
            assertFalse(ui.search.value.loading)
            val result=ui.visibleVerifiedRows()
            if(unavailable)assertTrue(result.isEmpty()) else {
                assertTrue(result.any{it.identity.kind==CatalogSearchKind.ARTIST})
                assertTrue(result.any{it.identity.kind==CatalogSearchKind.TRACK})
                assertTrue(result.all{ui.visibleProof(it)!=null})
            }
            ui.clear()
            assertFalse(ui.correctionRetried)
            return@runTest
        }
        if(typo){
            ui.start("Artisz",CatalogSearchKind.entries.toSet());advanceUntilIdle()
            assertEquals("Artist",ui.artistSpelling)
            assertEquals(2,requested.count{it.first==CatalogSearchKind.ARTIST})
            for(kind in listOf(CatalogSearchKind.TRACK,CatalogSearchKind.ALBUM)){
                assertEquals(4,requested.count{it==(kind to 1)})
            }
            assertEquals(setOf(AriaReferenceCatalog.SPOTIFY to albumId(s,1),
                AriaReferenceCatalog.YOUTUBE_MUSIC to albumId(y,1)),targeted)
            assertFalse(ui.search.value.loading)
            ui.clear()
            return@runTest
        }
        if(mixed){
            ui.start("Artist",CatalogSearchKind.entries.toSet());advanceUntilIdle()
            requested.clear()
            ui.more();advanceUntilIdle()
            assertEquals(4,requested.size)
            for(kind in listOf(CatalogSearchKind.ALBUM,CatalogSearchKind.TRACK)){
                assertEquals(2,requested.count{it==(kind to 2)})
            }
            assertEquals(40,ui.search.value.visibleLimit)
            assertFalse(ui.search.value.loading)
            ui.clear()
            return@runTest
        }
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertEquals(listOf("Track 1"),ui.visibleVerifiedRows().map{it.title})
        repeat(6){step->
            val prefix=ui.visibleVerifiedRows().map{it.title}
            ui.more();advanceUntilIdle()
            assertEquals(step+2,ui.visibleVerifiedRows().size)
            assertEquals(prefix,ui.visibleVerifiedRows().take(prefix.size).map{it.title})
        }
        assertEquals(7,ui.visibleVerifiedRows().size)
        assertEquals(7,proofCalls)
        ui.start("Artist",setOf(CatalogSearchKind.ARTIST));advanceUntilIdle()
        assertEquals(listOf(CatalogSearchKind.ARTIST),ui.visibleVerifiedRows().map{it.identity.kind})
        ui.start("Artist",setOf(CatalogSearchKind.ALBUM));advanceUntilIdle()
        assertEquals(listOf(CatalogSearchKind.ALBUM),ui.visibleVerifiedRows().map{it.identity.kind}.distinct())
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertEquals(7,ui.visibleVerifiedRows().size)
        gate.replace(policy(setOf(s)))
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        ui.clear()
    }
    @Test fun memoizedProjectionRevalidatesCurrentProofEvenWithoutPolicyChange()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val calls=mutableMapOf<ProviderKey,Int>()
        val pairs=matchDirectReferenceArtists(listOf(
            proofArtist(AriaReferenceCatalog.YOUTUBE_MUSIC,"UCartist",true),
            proofArtist(AriaReferenceCatalog.SPOTIFY,"z".repeat(22),false)))
        var admitted=true
        val ui=AriaContributionUiSession(this,{gate},{listOf(adapter(y,calls),adapter(s,calls))},
            evidenceFactory={AriaReferenceSearchEvidence{_,_->AriaReferenceSearchProof{if(admitted)pairs else emptyList()}}})
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertEquals(1,ui.visibleVerifiedRows().size)
        assertEquals(1,ui.visibleVerifiedRows().size)
        admitted=false
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        admitted=true
        assertEquals(1,ui.visibleVerifiedRows().size)
        ui.clear()
    }
    @Test fun partialBatchAlreadyVerifiedAndWithdrawnIfFinalProofDisagrees()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val count=mutableMapOf<ProviderKey,Int>()
        val pairs=matchDirectReferenceArtists(listOf(
            proofArtist(AriaReferenceCatalog.YOUTUBE_MUSIC,"UCartist",true),
            proofArtist(AriaReferenceCatalog.SPOTIFY,"z".repeat(22),false)))
        val ui=AriaContributionUiSession(this,{gate},{listOf(adapter(y,count),adapter(s,count))},
            evidenceFactory={object:AriaReferenceSearchEvidence{
                override suspend fun verify(query:String,rows:List<CatalogSearchItem>)=AriaReferenceSearchProof{emptyList()}
                override suspend fun verify(query:String,rows:List<CatalogSearchItem>,pagePreferred:Set<Pair<AriaReferenceCatalog,String>>,
                    onPartial:(AriaReferenceSearchProof)->Unit):AriaReferenceSearchProof{
                    onPartial(AriaReferenceSearchProof{pairs})
                    delay(100)
                    return AriaReferenceSearchProof{emptyList()}
                }
            }})
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));runCurrent()
        assertTrue(ui.search.value.loading)
        assertEquals(1,ui.visibleVerifiedRows().size)
        assertNotNull(ui.visibleProof(ui.visibleVerifiedRows().single()))
        advanceUntilIdle()
        assertFalse(ui.search.value.loading)
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        ui.clear()
    }
    @Test fun artistReadBudgetAlignsOppositeShelvesAndPreservesDistinctTitles(){
        val a=AriaReferenceCatalog.AMS
        val b=AriaReferenceCatalog.SPOTIFY
        fun ref(id:String,title:String,year:Int)=AriaDirectReferenceReader.EditionRef(id,title,year)
        fun anchor(c:AriaReferenceCatalog,refs:List<AriaDirectReferenceReader.EditionRef>)=
            AriaDirectReferenceReader.Anchor(AriaDirectReferenceReader.Seed(c,"artist","Artist"),"Artist",refs,{true})
        val common=(1..10).map{ref("id$it","Album $it",2000+it)}
        val x=anchor(a,listOf(ref("old","Album 1",1970),ref("solo","Solo",2020))+common)
        val y=anchor(b,common.reversed())
        assertTrue(uniqueArtistSeeds(listOf(x.seed,y.seed,x.seed)))
        assertFalse(uniqueArtistSeeds(listOf(x.seed,y.seed,x.seed.copy(nativeId="other"))))
        val reads=alignedArtistReads(listOf(x,y),setOf("album 10"),emptySet())
        val first=reads.getValue(x.seed)
        assertEquals(8,first.size)
        assertEquals("id10",first.first().id)
        assertEquals("id1",first[1].id)
        assertEquals(first.map{it.title},reads.getValue(y.seed).map{it.title})
        assertEquals(8,first.map{it.title}.distinct().size)
        assertTrue(alignedArtistReads(listOf(x,x),emptySet(),emptySet()).getValue(x.seed).isEmpty())
    }
    @Test fun exactArtistLanesCanVerifyBeforeWorkLanesButFinalProofCanRevoke()=checkEarlyArtist(false)
    @Test fun failedFinalReadWithdrawsEarlyArtist()=checkEarlyArtist(true)
    @Test fun indexedHomonymsOnlyNarrowTheProvisionalPass()=checkEarlyArtist(false,true)
    @Test fun typoConsensusCanStartProofBeforeWorkRowsAndStillBeRevoked()=checkEarlyArtist(false,typo=true)
    private fun checkEarlyArtist(fail:Boolean,homonyms:Boolean=false,typo:Boolean=false)=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        fun providerAdapter(provider:ProviderKey)=object:CatalogSearchAdapter{
            override val key=provider
            override val kinds=CatalogSearchKind.entries.toSet()
            override suspend fun search(request:CatalogSearchRequest):ProviderCallResult<CatalogSearchPage>{
                val market=if(provider==y)"br" else null
                val id=if(provider==y)"UCartist"else "z".repeat(22)
                val rows=if(request.kind==CatalogSearchKind.ARTIST)listOf(
                    CatalogSearchItem(CatalogNativeIdentity(provider,request.kind,id,market),"Artist",null))
                else {delay(100);emptyList()}
                val extra=if(homonyms&&provider==s&&request.kind==CatalogSearchKind.ARTIST)
                    listOf(CatalogSearchItem(CatalogNativeIdentity(provider,request.kind,"x".repeat(22),market),"Artist",null)) else emptyList()
                return ProviderCallResult.Success(CatalogSearchPage(provider,ProviderCapability.CATALOG_SEARCH,market,
                    request.kind,rows+extra,request.page,false,false,null))
            }
        }
        val pairs=matchDirectReferenceArtists(listOf(
            proofArtist(AriaReferenceCatalog.YOUTUBE_MUSIC,"UCartist",true),
            proofArtist(AriaReferenceCatalog.SPOTIFY,"z".repeat(22),false)))
        var calls=0
        val sizes=mutableListOf<Int>()
        val ui=AriaContributionUiSession(this,{gate},{listOf(providerAdapter(y),providerAdapter(s))},
            evidenceFactory={AriaReferenceSearchEvidence{_,input->
                sizes+=input.size
                calls++
                if(calls==1)AriaReferenceSearchProof{pairs}else if(fail)error("unavailable")else AriaReferenceSearchProof{emptyList()}
            }})
        if(homonyms)ui.attachIndex(AriaIndexEngine(lookup={listOf(AriaIndexArtist(
            "02020202-0202-4202-a202-020202020202","Artist",mapOf(
                AriaReferenceCatalog.SPOTIFY to "z".repeat(22),AriaReferenceCatalog.YOUTUBE_MUSIC to "UCartist")))}))
        ui.start(if(typo)"Artisz" else "Artist",CatalogSearchKind.entries.toSet());runCurrent()
        if(typo){
            assertEquals("Artisz",ui.search.value.query)
            assertEquals("Artist",ui.artistSpelling)
        }
        assertEquals(1,calls)
        assertTrue(ui.search.value.loading)
        assertEquals(1,ui.visibleVerifiedRows().size)
        assertNotNull(ui.visibleProof(ui.visibleVerifiedRows().single()))
        advanceUntilIdle()
        assertEquals(2,calls)
        if(homonyms)assertEquals(listOf(2,3),sizes)
        assertFalse(ui.search.value.loading)
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        ui.clear()
    }
    @Test fun exactQueryMemoShowsOnlyCurrentProofAndRefreshCanWithdrawIt()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val count=mutableMapOf<ProviderKey,Int>()
        val pairs=matchDirectReferenceArtists(listOf(
            proofArtist(AriaReferenceCatalog.YOUTUBE_MUSIC,"UCartist",true),
            proofArtist(AriaReferenceCatalog.SPOTIFY,"z".repeat(22),false)))
        var strong=true
        var now=1000L
        val ui=AriaContributionUiSession(this,{gate},{listOf(adapter(y,count),adapter(s,count))},
            evidenceFactory={AriaReferenceSearchEvidence{_,_->AriaReferenceSearchProof{if(strong)pairs else emptyList()}}},
            clock={now})
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertEquals(1,ui.visibleVerifiedRows().size)
        ui.start("Other query",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        ui.start("Artist",setOf(CatalogSearchKind.TRACK))
        // No current native query has completed; only memoized proof rows.
        assertEquals(1,ui.visibleVerifiedRows().size)
        assertNotNull(ui.visibleProof(ui.visibleVerifiedRows().single()))
        advanceUntilIdle()
        ui.start("Other query",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        strong=false
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        // Rebuild a valid cache, then verify clock expiry and source revocation.
        strong=true
        ui.start("Other query",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        ui.start("Other query",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        now+=300_001L
        ui.start("Artist",setOf(CatalogSearchKind.TRACK))
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        advanceUntilIdle()
        gate.replace(policy(setOf(s)));gate.replace(policy(setOf(y,s)))
        ui.start("Other query",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        ui.start("Artist",setOf(CatalogSearchKind.TRACK))
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        ui.clear()
    }
    @Test fun identicalRawRowsWithoutProofNeverAppear()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val calls=mutableMapOf<ProviderKey,Int>()
        val ui=AriaContributionUiSession(this,{gate},{listOf(adapter(y,calls),adapter(s,calls))},
            evidenceFactory={AriaReferenceSearchEvidence{_,_->AriaReferenceSearchProof{emptyList()}}})
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertEquals(2,calls.values.sum())
        assertTrue(ui.search.value.rows.isEmpty())
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        ui.open("spotify:track:"+"a".repeat(22));assertNull(ui.detail.value)
    }
    @Test fun editorialDetailUsesCurrentExactCardAndSurvivesInactiveSearchOnlyOnItsOrigin()=runTest{
        fun policy(allowed:Boolean)=ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(y,setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY)),
            mapOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(ProviderChoice(y,allowed,0))))
        val gate=ProviderPolicyGate(policy(true))
        val card=ShelfItem("Album","Artist",null,null,"youtube_music:br:album:MPREb_proof")
        var calls=0
        val source=object:AriaNativeDetailSource{
            override val provider=y
            override suspend fun first(route:AriaNativeDetailRoute):ProviderCallResult<AriaNativeDetailSnapshot>{
                calls++
                return ProviderCallResult.Success(AriaNativeDetailSnapshot(route,
                    DetailPage(browseId=route.key,title="Album",subtitle="Artist",thumbnailUrl=null,
                        songs=UiState.Success(emptyList()),type=BrowseType.ALBUM),emptyList()))
            }
            override suspend fun next(cursor:AriaNativeDetailCursor):ProviderCallResult<AriaNativeDetailChunk> =
                ProviderCallResult.Denied
        }
        val ui=AriaContributionUiSession(this,{gate},{emptyList()},{listOf(source)})
        ui.openEditorial(card,"home"){false};advanceUntilIdle()
        assertNull(ui.detail.value);assertEquals(0,calls)
        assertFalse(ui.openLinked(card,BrowseType.ARTIST))
        assertTrue(ui.openLinked(card,BrowseType.ALBUM))
        advanceUntilIdle()
        assertEquals("linked",ui.detail.value?.origin)
        assertEquals(card.browseId,ui.detail.value?.snapshot?.page?.browseId)
        assertEquals("",ui.search.value.query)
        assertEquals(1,calls)
        ui.closeAllDetails()
        calls=0
        ui.openEditorial(card,"home"){it==card};advanceUntilIdle()
        assertEquals("home",ui.detail.value?.origin)
        assertEquals(card.browseId,ui.detail.value?.snapshot?.route?.key)
        ui.leaveSearch("home");assertNotNull(ui.detail.value)
        ui.leaveSearch("genre:rock");assertNull(ui.detail.value)
        ui.openEditorial(card,"genre:rock"){it==card};advanceUntilIdle()
        assertEquals("genre:rock",ui.detail.value?.origin)
        gate.replace(policy(false));ui.leaveSearch("genre:rock")
        assertNull(ui.detail.value)
        assertEquals(2,calls)
    }


    @Test fun failedWindowRetriesOnlyMissingSourceWithoutDoublingVisibleLimit()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val calls=mutableMapOf<ProviderKey,Int>()
        val delegate=adapter(y,calls)
        val requests=mutableListOf<CatalogSearchRequest>()
        val intermittent=object:CatalogSearchAdapter by delegate{
            override suspend fun search(request:CatalogSearchRequest):ProviderCallResult<CatalogSearchPage>{
                requests+=request
                if(requests.size==2)throw java.io.IOException("offline")
                return delegate.search(request)
            }
        }
        val ui=AriaContributionUiSession(this,{gate},{listOf(intermittent,adapter(s,calls))},
            evidenceFactory=evidenceFactory)
        ui.start("Artist",setOf(CatalogSearchKind.TRACK))
        advanceUntilIdle()
        val first=ui.search.value.rows.single().identity
        ui.more()
        advanceUntilIdle()
        assertEquals(40,ui.search.value.visibleLimit)
        assertTrue(ui.search.value.hasMore)
        assertEquals(first,ui.search.value.rows.first().identity)
        ui.more()
        advanceUntilIdle()
        assertEquals(listOf(1,2,2),requests.map{it.page})
        assertEquals(requests[1],requests[2])
        assertEquals(2,calls[s])
        assertEquals(40,ui.search.value.visibleLimit)
        assertEquals(2,ui.search.value.rows.size)
        ui.clear()
    }

    @Test fun switchingFilterKeepsTypingSeparateAndRevocationRemovesPriorProof()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val calls=mutableMapOf<ProviderKey,Int>()
        val ui=AriaContributionUiSession(this,{gate},{listOf(adapter(y,calls),adapter(s,calls))},
            evidenceFactory=evidenceFactory)
        fun submit(filter:SearchFilter){
            val plan=checkNotNull(com.music.aria.ui.ariaCommittedSearchPlan("Artist",filter,true))
            ui.start(plan.query,plan.kinds)
            assertEquals(plan.kinds,ui.search.value.requestedKinds)
        }
        submit(SearchFilter.SONGS)
        advanceUntilIdle()
        val track=ui.search.value.rows.single().identity
        submit(SearchFilter.ALBUMS)
        advanceUntilIdle()
        assertTrue(ui.search.value.rows.isEmpty())
        submit(SearchFilter.SONGS)
        advanceUntilIdle()
        assertEquals(track,ui.search.value.rows.single().identity)
        gate.replace(policy(setOf(s)))
        submit(SearchFilter.SONGS)
        advanceUntilIdle()
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        ui.leaveSearch(null)
        assertTrue(ui.search.value.requestedKinds.isEmpty())
        ui.clear()
    }
}
