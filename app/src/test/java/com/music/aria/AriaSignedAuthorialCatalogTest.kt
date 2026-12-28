package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.*
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AriaSignedAuthorialCatalogTest{
    private val generation="a".repeat(64)
    private val revision="b".repeat(64)
    private val segment="ZXhhY3Q"
    private val scope="genre/$segment/tracks"
    private val id=ariaSignedCollectionId("aria_editorial_playlist","genre_panorama",scope)
    private val route="entity/aria_editorial_playlist/$id/members"
    private fun descriptor()=buildJsonObject{
        putJsonObject("identity"){put("namespace","aria_editorial_playlist");put("id",id)}
        put("recipe","genre_panorama");put("scope",scope);put("title","Panorama")
        put("editorial_revision","c".repeat(64));put("generation",generation)
        put("recipe_version","aria-authorial-bank-v1");put("ownership","aria");put("member_route",route);put("member_count",53)
    }
    private fun member(position:Int)=buildJsonObject{
        putJsonObject("identity"){put("namespace","musicbrainz_recording");put("id",UUID(0,position.toLong()+1).toString())}
        put("position",position);put("title","Track $position");put("credit","Artist")
        put("evidence","direct_recording_membership");put("origin","index")
    }
    private class Pages(override val binding:String,val routes:Map<String,List<JsonObject>>):AriaStaticPageAccess{
        override fun page(route:String,cursor:AriaPagedCursor?):AriaPagedCatalogPage?{
            if(cursor!=null&&(cursor.route!=route||cursor.generation!=binding))return null
            return pageAt(route,cursor?.page?:0)
        }
        override fun pageAt(route:String,page:Int):AriaPagedCatalogPage?{
            val all=routes[route]?:return null
            val start=page*50
            if(start>=all.size)return null
            val end=minOf(start+50,all.size)
            return AriaPagedCatalogPage(all.subList(start,end),all.size,
                if(end<all.size)AriaPagedCursor(binding,route,page+1)else null)
        }
    }
    private fun session(rows:List<JsonObject> = (0..52).map(::member),allowed:()->Boolean={true},
        descriptors:List<JsonObject> = listOf(descriptor()))=
        AriaSignedAuthorialCatalog(generation,revision,
            Pages("genre-root",mapOf("genre/$segment/aria_editorial_playlists" to descriptors)),
            Pages("catalog-root",mapOf("catalog/aria_editorial_playlists" to descriptors)),
            Pages("entity-root",mapOf(route to rows)),allowed)
    @Test fun descriptorAndMembersRemainScopeAndRootBound(){
        var allowed=true
        val s=session(allowed={allowed})
        val d=s.playlists(segment)!!.rows.single()
        val first=s.members(d)!!
        assertEquals(50,first.members.size)
        val end=s.members(d,first)!!
        assertEquals(53,end.members.size);assertNull(end.next)
        assertEquals((0..52).toList(),end.members.map{it["position"]!!.jsonPrimitive.int})
        assertNull(s.members(d,first))
        assertNull(s.members(d.copy(title="Injected")))
        allowed=false
        assertNull(s.playlists(segment));assertNull(s.members(d))
    }
    @Test fun signedUiHandleLoadsExactMembersOnDemandAndRevokesActions(){
        var allowed=true
        val source=session(allowed={allowed})
        val d=source.playlists(segment)!!.rows.single()
        val ui=AriaSignedPlaylistPresentation(source,d)
        val handle=ui.handle{allowed}!!
        assertEquals(ariaSignedPlaylistCard(d),handle.playlist.card)
        assertTrue(ui.rows.isEmpty());assertTrue(ui.hasMore())
        assertTrue(ui.load());assertEquals(50,ui.rows.size)
        assertTrue(handle.contains(ui.rows.first()))
        assertTrue(ui.load());assertEquals(53,ui.rows.size)
        assertFalse(ui.hasMore());assertFalse(ui.load())
        allowed=false
        assertFalse(handle.contains(ui.rows.first()));assertFalse(ui.load())
    }
    @Test fun rejectsForeignDescriptorAndWrongMemberOrdinal(){
        val wrong=buildJsonObject{descriptor().forEach{(k,v)->put(k,v)};put("scope","genre/foreign/tracks")}
        assertNull(session(descriptors=listOf(wrong)).playlists(segment))
        val rows=(0..52).map(::member).toMutableList()
        rows[50]=member(0)
        val s=session(rows)
        val d=s.playlists(segment)!!.rows.single()
        val first=s.members(d)!!
        assertNull(s.members(d,first))
    }
}
