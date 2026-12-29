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
    @Test fun replayVerifiedRoutes() {
        val path=System.getenv("ARIA_GENRE_SAMPLE")
        assumeTrue(!path.isNullOrBlank())
        val input=Json.parseToJsonElement(File(checkNotNull(path)).readText()).jsonObject
        val generation=input.getValue("generation").jsonPrimitive.content
        val pins=input.getValue("pins").jsonObject
        val pages=input.getValue("pages").jsonObject
        val report=File(path+".tsv")
        report.writeText("genre\ttracks_buffered\tplaylists_signed\tlocal_candidates\tmembers_opened\tstation_candidates\n")
        fun source(family:String)=object:AriaStaticPageAccess{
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
            val local=ariaGenreAuthorialPlaylists(label,modules)
            assertTrue(local.all{it.scope==base+"tracks"})
            val own=mutableListOf<HomeShelf>()
            val cards=playlists.rows.map(::ariaSignedPlaylistCard)
            if(cards.isNotEmpty())own+=HomeShelf("Playlists",cards,catalogRole=CatalogShelfRole.GENRE_PLAYLISTS)
            val station=stations.rows.singleOrNull()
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
            var candidates=0
            if(station!=null){
                assertTrue(ariaSignedStationCard(station) in shown)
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
            assertNull(catalog.playlists(segment))
            assertNull(catalog.stations(segment))
            report.appendText(listOf(label,modules.firstOrNull{it.kind=="tracks"}?.rows?.size?:0,
                playlists.total,local.size,count,candidates).joinToString("\t")+"\n")
        }
        assertTrue("No genre page advance",advanced>0)
        assertTrue("No signed playlist opened",opened>0)
        assertTrue("No signed station candidates",queued>0)
    }
}
