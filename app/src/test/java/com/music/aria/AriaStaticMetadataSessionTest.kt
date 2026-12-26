package com.music.aria

import com.music.aria.data.catalog.metadata.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AriaStaticMetadataSessionTest {
    private class Memory(private val routes:Map<String,List<JsonObject>>,override val binding:String="generation:root"):AriaStaticPageAccess {
        var calls=0
        override fun page(route:String,cursor:AriaPagedCursor?)=pageAt(route,cursor?.page?:0)
        override fun pageAt(route:String,page:Int):AriaPagedCatalogPage?{
            calls++
            val rows=routes[route].orEmpty()
            if(rows.isEmpty())return if(page==0)AriaPagedCatalogPage(emptyList(),0,null)else null
            val start=page*50
            if(start !in rows.indices)return null
            val end=minOf(start+50,rows.size)
            return AriaPagedCatalogPage(rows.subList(start,end),rows.size,if(end<rows.size)AriaPagedCursor(binding,route,page+1)else null)
        }
    }
    private fun row(key:String,i:Int)=buildJsonObject{put("key",key);put("id",i)}
    @Test fun findsFirstExactAndPaginatesWithoutTitleMerge(){
        val key="get up";val route=ariaLookupRoute("title",key)!!
        val rows=List(30){row("get ahead",it)}+List(125){row(key,it)}+List(20){row("get z",it)}
        val l=Memory(mapOf(route to rows))
        val empty=Memory(emptyMap())
        val s=AriaStaticMetadataSession("generation",empty,empty,l){true}
        val a=s.exact("title",key)!!
        val b=s.exact("title",key,a.next)!!
        val c=s.exact("title",key,b.next)!!
        assertEquals(listOf(50,50,25),listOf(a.rows.size,b.rows.size,c.rows.size))
        assertNull(c.next)
        assertNull(s.exact("title","get ahead",a.next))
        assertNull(s.exact("title",key,a.next!!.copy(generationRoot="old")))
        assertTrue(s.exact("title","get zz")!!.rows.isEmpty())
        assertTrue(ariaCompareUtf8("\uE000","\uD800\uDC00")<0)
    }
    @Test fun checksUuidPointerAndRevocation(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val ns="musicbrainz_artist"
        val identity=buildJsonObject{put("namespace",ns);put("id",id)}
        val item=buildJsonObject{put("identity",identity);put("title","NewJeans")}
        val pointer=buildJsonObject{put("key",id);put("identity",identity);put("catalog_route","catalog/artists");put("catalog_page",0);put("catalog_row",0)}
        val l=Memory(mapOf(ariaLookupRoute(ns,id)!! to listOf(pointer)))
        val c=Memory(mapOf("catalog/artists" to listOf(item)))
        var allowed=true
        val s=AriaStaticMetadataSession("generation",c,Memory(emptyMap()),l){allowed}
        assertEquals(item,s.byUuid(ns,id))
        assertNull(s.byUuid("musicbrainz_recording",id))
        assertNull(s.entity(ns,id,"edition_tracks"))
        allowed=false;assertNull(s.byUuid(ns,id));assertNull(s.catalog("artists"))
    }
}
