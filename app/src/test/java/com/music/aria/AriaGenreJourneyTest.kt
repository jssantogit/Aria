package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.*
import com.music.aria.ui.*
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class AriaGenreJourneyTest {
    private fun pageSource(input:JsonObject,family:String)=object:AriaStaticPageAccess{
            private val generation=input.getValue("generation").jsonPrimitive.content
            private val pins=input.getValue("pins").jsonObject
            private val pages=input.getValue("pages").jsonObject
            override val binding=generation+":"+pins.getValue(family).jsonPrimitive.content
            override fun pageAt(route:String,page:Int):AriaPagedCatalogPage?{
                val raw=pages[route]?.jsonArray?.getOrNull(page)?.jsonObject?:return null
                val next=if(raw["next"] is JsonObject)AriaPagedCursor(binding,route,page+1)else null
                return AriaPagedCatalogPage(raw.getValue("rows").jsonArray.map{it.jsonObject},
                    raw.getValue("total").jsonPrimitive.int,next)
            }
            override fun page(route:String,cursor:AriaPagedCursor?):AriaPagedCatalogPage?{
                if(cursor!=null&&(cursor.generation!=binding||cursor.route!=route))return null
                return pageAt(route,cursor?.page?:0)
            }
        }

    @Test fun replayUnpublishedBankSeparately(){
        val path=System.getenv("ARIA_GENRE_SAMPLE")
        assumeTrue(!path.isNullOrBlank())
        val input=Json.parseToJsonElement(File(path+".bank").readText()).jsonObject
        assertEquals("unsigned_bank_replay_only",input.getValue("scope").jsonPrimitive.content)
        val report=File(path+".bank.tsv")
        report.writeText("unpublished_genre\tplaylists\trotated\tyears\tdecades\tstation_descriptors\n")
        val recipes=mutableSetOf<String>()
        var paged=false
        for((label,value) in input.getValue("cases").jsonObject){
            val segment=value.jsonPrimitive.content
            var allowed=true
            val catalog=AriaSignedAuthorialCatalog(input.getValue("generation").jsonPrimitive.content,
                input.getValue("revision").jsonPrimitive.content,pageSource(input,"genre"),
                pageSource(input,"catalog"),pageSource(input,"entities")){allowed}
            val station=checkNotNull(catalog.stations(segment)){label}.rows.single()
            assertNull(station.localLabel)
            val playlists=mutableListOf<AriaSignedPlaylistDescriptor>()
            var page=checkNotNull(catalog.playlists(segment)){label}
            val total=page.total
            while(true){
                assertEquals(total,page.total)
                assertTrue(page.rows.isNotEmpty())
                playlists.addAll(page.rows)
                assertTrue(playlists.size<=total)
                val next=page.next?:break
                paged=true
                page=checkNotNull(catalog.playlists(segment,next))
            }
            assertEquals(total,playlists.map{it.id}.distinct().size)
            var count=0
            val queues=playlists.map{d->
                recipes.add(d.recipe)
                val handle=checkNotNull(AriaSignedPlaylistPresentation(catalog,d).handle{allowed})
                val selection=checkNotNull(handle.playback(null,false)){d.scope+" "+d.recipe}
                val queue=checkNotNull(AriaPlaylistStation.open(handle){allowed}){d.scope}
                val ids=mutableSetOf<String>()
                do {
                    val window=checkNotNull(queue.next())
                    assertTrue(window.candidates.size in 1..20)
                    window.candidates.forEach{check(queue.contains(it) && ids.add(it.recordingId))}
                }while(window.hasMore)
                assertEquals(d.memberCount,ids.size)
                assertEquals(selection.rows.map{it.musicBrainzId}.toSet(),ids)
                count+=ids.size
                queue
            }
            allowed=false
            queues.forEach{assertFalse(it.current())}
            assertNull(catalog.playlists(segment))
            assertNull(catalog.stationQueue(station))
            report.appendText(listOf(label,total,count,playlists.count{it.recipe=="genre_year"},
                playlists.count{it.recipe=="genre_decade"},1).joinToString("\t")+"\n")
        }
        assertTrue(paged)
        assertTrue(recipes.containsAll(listOf("genre_panorama","genre_discovery","genre_year","genre_decade")))
    }

    @Test fun replayCountryEvidenceByRecordingId(){
        val path=System.getenv("ARIA_GENRE_SAMPLE")
        assumeTrue(!path.isNullOrBlank())
        val input=Json.parseToJsonElement(File(checkNotNull(path)).readText()).jsonObject
        val study=Json.parseToJsonElement(File(path+".countries").readText()).jsonObject
        assertEquals("unsigned_artist_country_study",study.getValue("scope").jsonPrimitive.content)
        assertEquals(input["generation"],study["generation"])
        assertEquals(input.getValue("pins").jsonObject["genre"],study["genre_pin"])
        val proofSet=Json.parseToJsonElement(File(path+".popularity.json").readText()).jsonObject
        assertEquals("aria_recording_popularity_v1",proofSet.getValue("scope").jsonPrimitive.content)
        assertEquals(input["generation"],proofSet["generation"])
        assertEquals(study["genre_pin"],proofSet["genre_pin"])
        val metrics=proofSet.getValue("rows").jsonArray.associate{entry->
            val row=entry.jsonObject
            row.getValue("recording_mbid").jsonPrimitive.content to
                AriaPopularity(listenBrainz=row.getValue("listenbrainz_listens").jsonPrimitive.long)
        }
        val proofs=study.getValue("proofs").jsonObject
        val report=File(path+".countries.tsv")
        report.writeText("country_study\teligible_rows\tplaylists\trotated\tcountries\tmeasured\n")
        val source=pageSource(input,"genre")
        var total=0
        for((label,value) in input.getValue("cases").jsonObject){
            val route="genre/"+value.jsonPrimitive.content+"/tracks"
            var tracks:AriaPagedGenreModule?=null
            for(index in 0..1){
                val page=source.pageAt(route,index)?:break
                val rows=page.rows.map{row->
                    val rid=row.getValue("identity").jsonObject.getValue("id").jsonPrimitive.content
                    val proof=proofs[rid]?.jsonObject
                    JsonObject(row.minus("artist_countries").minus("country_proven")+buildJsonObject{
                        if(proof!=null){
                            put("country_proven",true)
                            putJsonArray("artist_countries"){add(proof.getValue("country"))}
                        }
                    })
                }
                tracks=checkNotNull(appendAriaPagedModule(tracks,route,"tracks",
                    AriaPagedCatalogPage(rows,page.total,page.next)))
            }
            val module=checkNotNull(tracks).copy(popularity=metrics)
            var measured=0
            fun checkRank(group:AriaAuthorialPlaylist){
                val counts=group.members.mapNotNull{metrics[it.musicBrainzId]?.listenBrainz}
                if(counts.distinct().size>=2){
                    assertEquals(counts.sortedDescending(),counts)
                    assertEquals(counts,group.members.take(counts.size).map{metrics[it.musicBrainzId]?.listenBrainz})
                }
            }
            val panorama=ariaGenreAuthorialPlaylists(label,listOf(module)).single{it.recipe==AriaAuthorialRecipe.PANORAMA}
            checkRank(panorama)
            assertTrue(panorama.members.count{it.musicBrainzId in metrics}>=6)
            val groups=module.contextPlaylists(label).filter{it.recipe==AriaAuthorialRecipe.COUNTRY}
            val eligible=module.facets.count{(_,set)->set.any{it.recipe==AriaAuthorialRecipe.COUNTRY}}
            var count=0
            val codes=groups.map{group->
                checkRank(group)
                measured+=group.members.count{it.musicBrainzId in metrics}
                val code=group.scope.substringAfterLast(':')
                assertTrue(code in java.util.Locale.getISOCountries())
                val artists=group.members.map{row->
                    val proof=proofs.getValue(row.musicBrainzId).jsonObject
                    assertEquals(code,proof.getValue("country").jsonPrimitive.content)
                    java.util.UUID.fromString(proof.getValue("artist").jsonPrimitive.content)
                }
                assertTrue(artists.distinct().size>=2)
                var allowed=true
                val handle=AriaAuthorialPlaylistHandle(group){allowed}
                val queue=checkNotNull(AriaPlaylistStation.open(handle){allowed})
                val ids=mutableSetOf<String>()
                do {
                    val window=checkNotNull(queue.next())
                    window.candidates.forEach{check(ids.add(it.recordingId))}
                }while(window.hasMore)
                assertEquals(group.members.map{it.musicBrainzId}.toSet(),ids)
                count+=ids.size
                allowed=false
                assertFalse(queue.current())
                code
            }
            total+=groups.size
            report.appendText(listOf(label,eligible,groups.size,count,codes.joinToString(","),measured).joinToString("\t")+"\n")
        }
        assertTrue("No real artist-country playlists verified",total>0)
    }

    @Test fun replayVerifiedRoutes() {
        val path=System.getenv("ARIA_GENRE_SAMPLE")
        assumeTrue(!path.isNullOrBlank())
        val input=Json.parseToJsonElement(File(checkNotNull(path)).readText()).jsonObject
        val generation=input.getValue("generation").jsonPrimitive.content
        val pins=input.getValue("pins").jsonObject
        val report=File(path+".tsv")
        report.writeText("genre\ttracks_buffered\tplaylists_signed\tlocal_candidates\tmembers_opened\tstation_candidates\tstation_origin\tlocal_opened\tcontext_rows\tcontext_playlists\toverlap_rows\tnew_crossovers\tcrossover_rotated\tessentials_members\n")
        fun source(family:String)=pageSource(input,family)
        val incomplete=mutableListOf<String>()
        val overlap=AriaGenreOverlap()
        var opened=0
        var queued=0
        var advanced=0
        for((label,value) in input.getValue("cases").jsonObject){
            val segment=value.jsonPrimitive.content
            val base="genre/$segment/"
            assertEquals(segment,ariaGenreTrackSegment(base+"tracks"))
            val genre=source("genre")
            var allowed=true
            val catalog=AriaSignedAuthorialCatalog(generation,pins.getValue("catalog").jsonPrimitive.content,
                genre,source("catalog"),source("entities")){allowed}
            val modules=listOf("tracks","related_releases","related_artists").mapNotNull{kind->
                val route=base+kind
                val page=checkNotNull(genre.page(route,null))
                if(page.total==0)return@mapNotNull null
                val first=checkNotNull(appendAriaPagedModule(null,route,kind,page)){label+" "+kind}
                if(kind!="tracks"||page.next==null)return@mapNotNull first
                val second=checkNotNull(appendAriaPagedModule(first,route,kind,checkNotNull(genre.page(route,page.next))))
                assertEquals(first.rows,second.rows.take(first.rows.size))
                advanced++
                second
            }
            val playlists=checkNotNull(catalog.playlists(segment)){label+" playlists"}
            val stations=checkNotNull(catalog.stations(segment)){label+" stations"}
            val tracks=modules.singleOrNull{it.kind=="tracks"}
            val contexts=tracks?.contextPlaylists(label).orEmpty()
            val enriched=tracks?.let{overlap.include(generation,label,it)}
            val extra=enriched?.contextPlaylists(label).orEmpty().filter{p->
                p.recipe==AriaAuthorialRecipe.CROSSOVER && contexts.none{it.id==p.id}
            }
            val shared=enriched?.facets.orEmpty().count{(id,values)->
                values.any{it.recipe==AriaAuthorialRecipe.CROSSOVER && it !in tracks?.facets?.get(id).orEmpty()}
            }
            var crossRotated=0
            val rotations=extra.map{group->
                assertTrue(group.members.all{row->enriched?.facets?.get(row.musicBrainzId).orEmpty()
                    .any{it.recipe==group.recipe && group.title=="$label × "+it.value}})
                val handle=AriaAuthorialPlaylistHandle(group){catalog.isCurrent()}
                val queue=checkNotNull(AriaPlaylistStation.open(handle){allowed})
                val ids=mutableSetOf<String>()
                do {
                    val batch=checkNotNull(queue.next())
                    assertTrue(batch.candidates.size in 1..20)
                    batch.candidates.forEach{check(queue.contains(it) && ids.add(it.recordingId))}
                }while(batch.hasMore)
                assertEquals(group.members.map{it.musicBrainzId}.toSet(),ids)
                crossRotated+=ids.size
                queue
            }
            for(group in contexts){
                val handle=AriaAuthorialPlaylistHandle(group){catalog.isCurrent()}
                val selected=checkNotNull(handle.playback(null,false))
                assertTrue(selected.rows.all{row->tracks?.facets?.get(row.musicBrainzId).orEmpty().any{
                    group.scope==base+"tracks:"+it.recipe.id+":"+it.value
                }})
                assertNotNull(AriaPlaylistStation.open(handle){allowed}?.next())
            }
            val local=ariaGenreAuthorialPlaylists(label,modules)
            assertTrue(local.all{it.scope==base+"tracks"})
            val own=mutableListOf<HomeShelf>()
            val cards=if(playlists.total==0)local.map{it.card}else playlists.rows.map(::ariaSignedPlaylistCard)
            if(cards.isNotEmpty())own+=HomeShelf("Playlists",cards,catalogRole=CatalogShelfRole.GENRE_PLAYLISTS)
            val station=catalog.genreStation(segment,label)
            if(stations.total>0)assertEquals(stations.rows.single(),station)
            assertTrue(stations.total in 0..1)
            if(station!=null)own+=HomeShelf("Estações",listOf(ariaSignedStationCard(station)),catalogRole=CatalogShelfRole.GENRE_STATIONS)
            val landing=ariaGenreLanding(CatalogGenreDisplay(UiState.Loading,null),modules,own,emptyMap(),emptyMap())
            val shown=(landing.state as? UiState.Success)?.data.orEmpty().flatMap{it.items}
            var count=0
            val descriptor=playlists.rows.firstOrNull()
            if(descriptor!=null){
                assertTrue(cards.first() in shown)
                val presentation=AriaSignedPlaylistPresentation(catalog,descriptor)
                val handle=checkNotNull(presentation.handle{allowed})
                while(presentation.hasMore()){
                    val before=presentation.rows.size
                    assertTrue(presentation.load())
                    check(presentation.rows.size>before && presentation.rows.size<=descriptor.memberCount)
                }
                count=presentation.rows.size
                assertEquals(descriptor.memberCount,count)
                assertTrue(handle.contains(presentation.rows.first()))
                opened++
            }
            val localIds=mutableSetOf<String>()
            val handles=if(playlists.total==0)local.map{playlist->
                check(playlist.card in shown)
                val handle=AriaAuthorialPlaylistHandle(playlist){catalog.isCurrent()}
                val selection=checkNotNull(handle.playback(null,false))
                assertEquals(playlist.members,selection.rows)
                assertTrue(handle.contains(playlist.members.first()))
                for(row in selection.rows)check(localIds.add(row.musicBrainzId)){label+" duplicate playlist membership"}
                val last=selection.rows.last()
                val fromLast=checkNotNull(handle.playback(last,false))
                assertEquals(selection.rows,fromLast.rows)
                assertEquals(selection.rows.lastIndex,fromLast.selectedIndex)
                assertNull(handle.playback(last,true))
                val seed=selection.rows.first()
                val seeded=AriaPlaylistStation.open(handle,seed){allowed}
                if(playlist.recipe==AriaAuthorialRecipe.PANORAMA){
                    val queue=checkNotNull(seeded)
                    val seen=mutableSetOf<String>()
                    while(true){
                        val window=checkNotNull(queue.next())
                        assertTrue(window.candidates.size in 1..20)
                        for(item in window.candidates)check(seen.add(item.recordingId))
                        if(!window.hasMore)break
                    }
                    assertEquals(selection.rows.drop(1).map{it.musicBrainzId}.toSet(),seen)
                }else assertNull(seeded)
                val rotation=checkNotNull(AriaPlaylistStation.open(handle){allowed})
                val rotated=mutableSetOf<String>()
                while(true){
                    val window=checkNotNull(rotation.next())
                    assertTrue(window.candidates.size in 1..20)
                    for(candidate in window.candidates){
                        assertTrue(rotation.contains(candidate))
                        check(rotated.add(candidate.recordingId))
                    }
                    if(!window.hasMore)break
                }
                assertNull(rotation.next())
                assertEquals(selection.rows.map{it.musicBrainzId}.toSet(),rotated)
                count+=selection.rows.size
                opened++
                handle
            }else emptyList()
            var candidates=0
            if(station!=null){
                assertTrue(ariaSignedStationCard(station) in shown)
                assertEquals(station,catalog.genreStation(segment,label))
                val queue=checkNotNull(catalog.stationQueue(station))
                val ids=mutableSetOf<String>()
                for(window in 1..2){
                    val next=queue.next()?:break
                    assertTrue(next.candidates.size<=20)
                    for(row in next.candidates)check(ids.add(row.recordingId.toString()))
                }
                candidates=ids.size
                if(candidates>0)queued++
                allowed=false
                assertNull(queue.next())
            }
            allowed=false
            rotations.forEach{assertFalse(it.current());assertNull(it.next())}
            handles.forEach{handle->
                assertNull(handle.playback(null,false))
                val last=handle.playlist.members.last()
                assertFalse(handle.contains(last))
                assertNull(handle.playback(last,false))
            }
            assertNull(catalog.genreStation(segment,label))
            assertNull(catalog.playlists(segment))
            assertNull(catalog.stations(segment))
            report.appendText(listOf(label,modules.firstOrNull{it.kind=="tracks"}?.rows?.size?:0,
                playlists.total,local.size,count,candidates,
                if(station==null)"none" else if(station.localLabel==null)"index" else "local",handles.size,tracks?.facets?.size?:0,contexts.size,shared,extra.size,crossRotated,
                local.singleOrNull{it.recipe==AriaAuthorialRecipe.ESSENTIALS}?.members?.size?:0).joinToString("\t")+"\n")
            if(count==0 || candidates==0)incomplete.add(label)
        }
        assertTrue("Incomplete genres: $incomplete",incomplete.isEmpty())
        assertTrue("No genre page advance",advanced>0)
        assertTrue("No verified playlist opened",opened>0)
        assertTrue("No verified station candidates",queued>0)
    }
}
