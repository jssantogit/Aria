package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.data.model.*
import com.music.aria.ui.*
import com.music.aria.ui.screens.appleMusicWebAsSharedDetail
import com.music.aria.ui.components.catalogTrackMenuEntries
import com.music.aria.ui.components.TrackMenuEntry
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class AriaIndexEngineLiveTest{
    // Keys are compared in memory only. Each case has an independent recorder.
    private class Timeline:AriaSearchTrace(){
        private val events=mutableListOf<String>()
        private val seen=mutableSetOf<List<Any?>>()
        var origin=0L
        @Synchronized override fun record(stage:String,source:String,operation:String,key:Any?,
                                         start:Long,end:Long,outcome:String){
            val family=if(stage=="lookup") "search" else stage
            val repeat=key!=null && !seen.add(listOf(family,source,operation,key))
            events+=listOf(stage,source,operation,(start-origin)/1000,(end-origin)/1000,
                outcome,if(repeat)1 else 0).joinToString("\t")
        }
        @Synchronized fun lines(case:Int)=events.map{"$case\t$it\n"}.joinToString("")
    }

    @Test fun traceKeepsCancellationAndOmitsIdentifiers(){
        val t=Timeline()
        repeat(2){assertEquals(7,t.timedSearch("search","AMS","ARTIST","private-id"){7})}
        try{
            t.timedSearch<Unit>("detail","AMS","album","private-id"){throw CancellationException("stop")}
            fail("lost cancellation")
        }catch(_:CancellationException){}
        val rows=t.lines(0).trim().lines()
        assertEquals(3,rows.size)
        assertTrue(rows[1].endsWith("\t1"))
        assertTrue(rows.last().endsWith("cancelled\t0"))
        assertFalse(t.lines(0).contains("private-id"))
    }

    private fun JsonObject.field(k:String)=getValue(k).jsonPrimitive.content
    private fun <T> value(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T?=
        when(val o=(result as? ProviderCallResult.Success)?.value?.outcome){
            is AppleMusicWebOutcome.Complete->o.value
            is AppleMusicWebOutcome.Partial->o.value
            else->null
        }
    @Test fun integratedSearchAndDetails()=runBlocking{
        assumeTrue(System.getenv("ARIA_INDEX_JOURNEY")=="1")
        val folder=File(System.getenv("ARIA_JOURNEY_DIR")!!)
        val cases=Json.parseToJsonElement(File(folder,"index.json").readText()).jsonObject.getValue("cases").jsonArray
        val data=cases.associate{element->
            val c=element.jsonObject
            sourceNameKey(c.field("query")) to c.getValue("artists").jsonArray.map{
                val a=it.jsonObject
                AriaIndexArtist(a.field("mbid"),a.field("name"),a.getValue("refs").jsonObject.entries.associate{(k,v)->
                    AriaReferenceCatalog.valueOf(k.uppercase()) to v.jsonPrimitive.content
                })
            }
        }
        val input=Json.parseToJsonElement(File(folder,"pages.json").readText()).jsonObject
        val pages=input.getValue("pages").jsonObject
        val pathsByArtist=input.getValue("paths").jsonObject
        val access=object:AriaStaticPageAccess{
            override val binding=input.field("binding")
            override fun pageAt(route:String,page:Int):AriaPagedCatalogPage?{
                val p=pages[route]?.jsonArray?.getOrNull(page)?.jsonObject?:return null
                val next=if(p["next"] is JsonObject)AriaPagedCursor(binding,route,page+1)else null
                return AriaPagedCatalogPage(p.getValue("rows").jsonArray.map{it.jsonObject},p.field("total").toInt(),next)
            }
            override fun page(route:String,cursor:AriaPagedCursor?):AriaPagedCatalogPage?{
                if(cursor!=null&&(cursor.generation!=binding||cursor.route!=route))return null
                return pageAt(route,cursor?.page?:0)
            }
        }
        val signed=AriaStaticMetadataSession(input.field("generation"),access,access,access){true}
        val index=AriaIndexEngine()
        data.forEach{(name,artists)->index.install(name,artists,signed){true}}
        val cacheDir=File(folder,"private-proof-cache")
        var diskHits=0
        var indexPaths=0
        var indexPages=0
        val providers=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC)
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,
            ProviderCapability.ARTIST_ARTWORK,ProviderCapability.RELEASE_ARTWORK)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=providers.map{ProviderDescriptor(it,caps,ProviderReadiness.READY)},
            choices=caps.associateWith{providers.mapIndexed{i,k->ProviderChoice(k,true,i)}}))
        val apple=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport{gate})),gate)
        val mbKey=BuiltInProviderKeys.MUSICBRAINZ
        val identity=ProviderCapability.IDENTITY
        val mbGate=ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors=listOf(ProviderDescriptor(mbKey,setOf(identity),ProviderReadiness.READY)),
            choices=mapOf(identity to listOf(ProviderChoice(mbKey,true,0)))))
        val client=MusicBrainzClient(admission={mbGate})
        val report=File(folder,"journey.tsv")
        report.writeText("genre\tartist\tindex_ms\tmb_candidates\tbound\tfirst_ms\tsettled_ms\tnew_session_ms\tvisible\tart\tpage2\talbums\ttracks\tmenu\tartist_art\talbum_art\tlinked_candidates\tbest_id_overlap\tverified_sources\tcurrent_mb_check\tcurrent_mb_ms\tindex_groups\tindex_tracks\tindex_format\tdisk_ms\tdisk_visible\tpage2_ms\trefresh\tnavigation\tstage\n")
        var paths=0;var bound=0;var paged=0;var restored=0
        val timings=File(folder,"search-timing.tsv")
        timings.writeText("case\tstage\tsource\toperation\tstart_us\tend_us\toutcome\trepeat\n")
        for((caseNo,element) in cases.withIndex()){
            val timeline=Timeline()
            val c=element.jsonObject;val q=c.field("query")
            var selected:CatalogSearchItem?=null
            val ui=AriaContributionUiSession(CoroutineScope(coroutineContext+timeline),{gate},openVerifiedAms={row,current->
                if(current()){selected=row;true}else false
            })
            ui.attachIndex(index)
            val all=CatalogSearchKind.entries.toSet()
            val start=System.nanoTime()
            fun elapsed()=(System.nanoTime()-start)/1_000_000
            timeline.origin=start
            ui.start(q,all)
            val first=withTimeout(180000){ui.search.first{it.rows.isNotEmpty()||!it.loading}}
            val firstMs=if(first.rows.isEmpty())-1L else elapsed()
            withTimeout(180000){ui.search.first{!it.loading}}
            val settled=elapsed()
            timings.appendText(timeline.lines(caseNo))
            val rows=ui.visibleVerifiedRows().take(20)
            val group=ui.exactVerifiedArtist(q)
            val firstProofs=rows.map{checkNotNull(ui.visibleProof(it))}
            val ids=firstProofs.map{it.identity}
            val prefix=rows.map{it.identity.kind to ariaSearchFold(it.title)}
            assertEquals(ids.distinct().size,ids.size)
            val candidates=data.getValue(sourceNameKey(q))
            val linked=candidates.count{it.ids.size>=2}
            val overlap=candidates.maxOfOrNull{a->group?.keys.orEmpty().count{a.ids[it.catalog]==it.id}}?:0
            val sources=group?.keys.orEmpty().map{it.catalog.name}.sorted().joinToString("+")
            val now=System.currentTimeMillis()
            AriaArtistProofCache(cacheDir).save(q,index.read(q,gate),now)
            val diskStart=System.nanoTime()
            val disk=AriaArtistProofCache(cacheDir).read(q,gate){System.currentTimeMillis()}
            val replay=if(disk==null)emptyList() else verifiedReferenceSearchRows(q,disk.currentRows(),
                mergeSearchProofs(listOf(disk))).take(20)
            val diskMs=if(replay.isEmpty())-1L else (System.nanoTime()-diskStart)/1_000_000
            if(replay.isNotEmpty()){
                assertNotNull(group)
                assertTrue(replay.all{it.proof.identity==group?.identity||group?.identity in it.proof.artists})
                assertEquals(replay.size,replay.map{it.proof.identity}.distinct().size)
                diskHits++
            }
            val mb=ui.verifiedIndexArtistId(q)
            val firstGroup=ui.indexDiscography(q)
            var trackTotal=0
            var format="none"
            if(mb==null)assertNull(firstGroup) else {
                assertTrue(overlap>=2)
                val groups=checkNotNull(firstGroup)
                assertEquals(mb,groups.id)
                if(groups.total()>groups.rows().size){
                    val secondGroup=checkNotNull(groups.more())
                    val prior=groups.rows().map{it["identity"]}.toSet()
                    assertTrue(secondGroup.rows().isNotEmpty())
                    assertTrue(secondGroup.rows().none{it["identity"] in prior})
                    indexPages++
                }
                val path=pathsByArtist[mb]?.jsonObject
                if(path!=null){
                    val groupRow=groups.rows().single{it.getValue("identity").jsonObject.field("id")==path.field("group")}
                    format=groupRow.field("primary_type")
                    assertEquals(path.field("kind"),format)
                    assertTrue(format in setOf("Album","EP","Single"))
                    val editions=checkNotNull(groups.open(groupRow))
                    val release=editions.rows().single{it.getValue("identity").jsonObject.field("id")==path.field("release")}
                    val tracks=checkNotNull(editions.open(release))
                    trackTotal=tracks.total()
                    assertEquals(path.field("count").toInt(),trackTotal)
                    assertEquals(release.field("track_count").toInt(),trackTotal)
                    assertTrue(trackTotal>0)
                    assertEquals(minOf(trackTotal,AriaPagedCatalogReader.PAGE),tracks.rows().size)
                    assertEquals(tracks.rows().size,tracks.rows().map{it["identity"]}.distinct().size)
                    assertTrue(tracks.rows().all{it.getValue("identity").jsonObject.field("edition_id")==tracks.id})
                    indexPaths++
                }
            }
            if(mb!=null){assertTrue(data.getValue(sourceNameKey(q)).any{it.mbid==mb});bound++}
            val firstArtist=rows.singleOrNull{it.identity.kind==CatalogSearchKind.ARTIST&&ui.visibleProof(it)?.identity==group?.identity}
            val fresh=AriaContributionUiSession(this,{gate})
            fresh.attachIndex(index)
            val begin=System.nanoTime()
            fresh.start(q,setOf(CatalogSearchKind.ARTIST))
            val reused=fresh.visibleVerifiedRows().singleOrNull()
            val reusedMs=if(reused!=null)(System.nanoTime()-begin)/1_000_000 else -1L
            if(reused!=null){assertNotNull(group);assertEquals(group?.identity,fresh.visibleProof(reused)?.identity);restored++}
            fresh.clear()
            var second=-1
            var pageMs=-1L
            if(rows.size==20&&ui.search.value.hasMore){
                val pageStart=System.nanoTime()
                ui.more()
                withTimeout(180000){ui.search.first{!it.loading}}
                val expandedProofs=ui.visibleVerifiedRows().take(40).map{checkNotNull(ui.visibleProof(it))}
                val expanded=expandedProofs.map{it.identity}
                // Evidence can gain providers, but a matching title alone cannot
                // justify replacing a recording or edition on the first page.
                assertTrue("Lost first-page rows: $q",expanded.size>=ids.size)
                firstProofs.forEachIndexed { position, before ->
                    val after=expandedProofs[position]
                    assertTrue("Changed identity: $q at $position",
                        before.identity==after.identity || before.keys.any{it in after.keys})
                }
                assertEquals(prefix,ui.visibleVerifiedRows().take(ids.size).map{it.identity.kind to ariaSearchFold(it.title)})
                assertEquals(expanded.distinct().size,expanded.size)
                assertEquals(40,ui.search.value.visibleLimit)
                pageMs=(System.nanoTime()-pageStart)/1_000_000
                second=expanded.size-ids.size
                if(second>0)paged++
            }
            var albums=0;var tracks=0;var menu=false;var artistArt=false;var albumArt=false
            // Use the current card for the original verified artist. Pagination
            // can add artwork providers and change the selected representative.
            val artist=if(firstArtist==null || group==null)null else
                ui.visibleVerifiedRows().take(ui.search.value.visibleLimit).singleOrNull { row->
                    row.identity.kind==CatalogSearchKind.ARTIST && ui.visibleProof(row)?.let{proof->
                        proof.identity==group.identity || proof.keys.any{it in group.keys}
                    }==true
                }
            val refresh=when {
                firstArtist==null -> "no_first_artist"
                artist==null -> "lost_artist"
                firstArtist==artist -> "unchanged"
                sameVerifiedSelection(firstArtist,artist) -> "artwork_only"
                firstArtist.identity==artist.identity -> "metadata"
                else -> "representative"
            }
            var navigation="unavailable"
            if(artist!=null){
                val route=checkNotNull(ui.cardKey(artist))
                ui.open(route)
                val viaApple=artist.identity.provider==BuiltInProviderKeys.APPLE_MUSIC_WEB
                if(viaApple)assertTrue("Verified AMS artist route rejected for $q ($refresh)",
                    sameVerifiedSelection(artist,selected))
                navigation=if(viaApple)"ams" else "native"
                val keys=if(viaApple){
                    val a=value(apple.artist(artist.identity.nativeId,"br"))
                    val detail=a?.let{appleMusicWebAsSharedDetail(route,AppleMusicWebNativeDetail.Artist(it))}
                    artistArt=!detail?.page?.thumbnailUrl.isNullOrBlank()
                    detail?.page?.sections.orEmpty().flatMap{it.items}.mapNotNull{it.browseId}
                        .filter{it.startsWith("apple_music_web:br:album:")}.distinct()
                }else{
                    val snap=withTimeoutOrNull(60000){ui.detail.first{it!=null&&!it.loading}}?.snapshot
                    artistArt=!snap?.page?.thumbnailUrl.isNullOrBlank()
                    snap?.page?.sections.orEmpty().flatMap{it.items}.mapNotNull{it.browseId}
                        .filter{AriaNativeDetailRoute.parse(it)?.kind==BrowseType.ALBUM}.distinct()
                }
                albums=keys.size
                val album=keys.firstOrNull()
                if(album!=null){
                    val trackKeys=if(viaApple){
                        val record=value(apple.album(album.substringAfterLast(':'),"br"))
                        val detail=record?.let{appleMusicWebAsSharedDetail(album,AppleMusicWebNativeDetail.Album(it))}
                        albumArt=!detail?.page?.thumbnailUrl.isNullOrBlank()
                        detail?.metadataTracks.orEmpty().map{it.key}
                    }else{
                        val card=ui.detail.value!!.snapshot!!.page.sections.flatMap{it.items}.first{it.browseId==album}
                        ui.openRelated(card)
                        val snap=withTimeoutOrNull(60000){ui.detail.first{it?.key==album&&!it.loading}}?.snapshot
                        albumArt=!snap?.page?.thumbnailUrl.isNullOrBlank()
                        snap?.tracks.orEmpty().map{it.key}
                    }
                    tracks=trackKeys.size
                    if(tracks>0){
                        assertTrue(trackKeys.all{it.isNotBlank()})
                        var opened:String?=null
                        val action=catalogTrackMenuEntries(onOpen={opened=album},openAlbum=true).single() as TrackMenuEntry.Action
                        action.execute()
                        menu=opened==album&&action.id.toString()=="OPEN_ALBUM"
                        assertTrue(menu)
                        if(artistArt&&albumArt&&mb!=null)paths++
                    }
                }
            }
            val stage=when {
                artist==null -> refresh
                albums==0 -> "no_album_routes"
                tracks==0 -> "no_tracks"
                !artistArt || !albumArt -> "missing_art"
                !menu -> "menu"
                else -> "complete"
            }
            println("JOURNEY_ROUTE $q $refresh $navigation $stage")
            // Compare live relations for gaps separately from the frozen
            // projection. Never pool claims across different snapshots.
            val checkStart=System.nanoTime()
            val check=when{
                mb!=null->"already_bound"
                group==null->"no_verified_artist"
                candidates.isEmpty()->"no_candidates"
                else->try{
                    withTimeoutOrNull(30000L){
                        val live=candidates.map{a->client.indexArtistRelations(a.mbid,a.name)
                            ?:return@withTimeoutOrNull "unavailable"}
                        val proof=index.read(q,gate)?:return@withTimeoutOrNull "expired"
                        val probe=AriaIndexEngine(lookup={live})
                        probe.commit(q,gate,proof)
                        if(probe.confirmedMbid(q,gate)!=null)"confirmed" else "unresolved"
                    }?:"timeout"
                }catch(e:CancellationException){throw e}catch(_:Exception){"unavailable"}
            }
            val checkMs=(System.nanoTime()-checkStart)/1_000_000
            report.appendText(listOf(c.field("genre"),q,c.field("index_ms"),data.getValue(sourceNameKey(q)).size,
                mb!=null,firstMs,settled,reusedMs,rows.size,rows.count{!it.artworkUrl.isNullOrBlank()},
                second,albums,tracks,menu,artistArt,albumArt,linked,overlap,sources,check,checkMs,firstGroup?.total()?:0,trackTotal,format,diskMs,replay.size,pageMs,refresh,navigation,stage).joinToString("\t")+"\n")
            ui.clear()
        }
        cacheDir.deleteRecursively()
        assertTrue("No durable proof restored",diskHits>0)
        assertEquals("Every planned case must be reported",cases.size,report.readLines().size-1)
        assertEquals("Each confirmed Index artist must reach an edition and tracks",bound,indexPaths)
        assertTrue("No signed Index page advance",indexPages>0)
        assertTrue("No confirmed reciprocal identity",bound>0)
        assertTrue("No independently restored query",restored>0)
        assertTrue("No stable page advance",paged>0)
        assertTrue("No complete path with images and track menu",paths>0)
    }
}
