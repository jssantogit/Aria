package com.music.aria

import com.music.aria.data.catalog.metadata.AriaPagedCatalogPage
import com.music.aria.ui.*
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.CatalogShelfRole
import java.time.LocalDate
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AriaHomeFocusTest{
    private val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
    private val other="49204a7a-ed85-407a-828f-6fd46f1d8127"
    private fun recording(id:String=this.id,evidence:String="direct_recording_membership",votes:Int=3)=buildJsonObject{
        put("identity",buildJsonObject{put("namespace","musicbrainz_recording");put("id",id)})
        put("title","Track");put("credit","Artist");put("evidence",evidence);put("direct_votes",votes)
    }
    @Test fun focusRotatesWeeklyAndNeverPromotesProvisionalContext(){
        assertEquals(ariaHomeFocusStyle(LocalDate.of(2026,12,28)),ariaHomeFocusStyle(LocalDate.of(2027,1,3)))
        assertNotEquals(ariaHomeFocusStyle(LocalDate.of(2026,12,28)),ariaHomeFocusStyle(LocalDate.of(2027,1,4)))
        assertTrue(ariaHomeFocusTrackAdmitted(recording()))
        assertFalse(ariaHomeFocusTrackAdmitted(recording(evidence="provisional_artist_context")))
        assertFalse(ariaHomeFocusTrackAdmitted(recording(votes=0)))
        val route="genre/metal/tracks"
        val m=appendAriaHomeFocusModule(null,route,"tracks",
            AriaPagedCatalogPage(listOf(recording(),recording(other,"solo_artist_discography_context")),2,null))!!
        assertEquals(setOf(id),m.allowed)
        assertEquals(2,m.typed.total)
        assertEquals(2,m.typed.rows.size)
    }
    @Test fun homeExcludesOnlyAppleStationsBeforeSignedStationsAreMerged() {
        val apple = ShelfItem("Radio", "", null, null, "apple_music_web:br:station:ra.1")
        val own = ShelfItem("Aria", "", null, null, ARIA_STATION_PREFIX + "x")
        val radio = HomeShelf("Radio", listOf(apple), catalogRole = CatalogShelfRole.HOME_STATIONS)
        val genre = radio.copy(catalogRole = CatalogShelfRole.GENRE_STATIONS)
        val clean = homeWithoutAppleRadio(listOf(radio, genre))
        assertEquals(listOf(genre), clean)
        assertEquals(listOf(own), mergeAriaHomeStations(clean, listOf(own), emptyList()).last().items)
        assertEquals(listOf(own), homeWithoutAppleRadio(listOf(radio.copy(items = listOf(apple, own)))).single().items)
    }

    @Test fun stationsMaintainNativeActionsAndPreviouslyDisplayedPrefixAcrossIndependentPages(){
        val role=CatalogShelfRole.HOME_STATIONS
        fun native(id:String)=ShelfItem("Native $id","",null,null,"apple_music_web:br:station:$id")
        fun own(id:String)=ShelfItem("Aria $id","",null,null,ARIA_STATION_PREFIX+id)
        val a=native("a");val b=native("b");val c=native("c");val x=own("x");val y=own("y");val z=own("z")
        val base=listOf(HomeShelf("Estações",listOf(a,b),moreBrowseId="original",catalogRole=role))
        val first=mergeAriaHomeStations(base,listOf(x,y),emptyList()).single()
        assertEquals(listOf(a,x,b,y),first.items)
        assertEquals("original",first.moreBrowseId)
        val moved=mergeAriaHomeStations(listOf(base.single().copy(items=listOf(a,b,c))),listOf(x,y,z),first.items.map(::ariaHomeStationKey)).single()
        assertEquals(first.items,moved.items.take(first.items.size))
        assertEquals(setOf(a,b,c,x,y,z),moved.items.toSet())
        assertEquals(base,mergeAriaHomeStations(base,emptyList(),first.items.map(::ariaHomeStationKey)))
        assertEquals(listOf(x),mergeAriaHomeStations(emptyList(),listOf(x),emptyList()).single().items)
    }
    @Test fun liveRequiresRealSecondaryTypeNotTitle(){
        fun album(types:List<String>,proof:String)=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","musicbrainz_release_group");put("id",id)})
            put("title","Live");put("credit","Artist");put("editorial_form","live");put("format_evidence",proof)
            put("secondary_types",JsonArray(types.map(::JsonPrimitive)))
        }
        assertTrue(ariaHomeLiveAlbumAdmitted(album(listOf("live"),"exact_release_group_uuid")))
        assertFalse(ariaHomeLiveAlbumAdmitted(album(emptyList(),"exact_release_group_uuid")))
        assertFalse(ariaHomeLiveAlbumAdmitted(album(listOf("live"),"guessed")))
    }
}
