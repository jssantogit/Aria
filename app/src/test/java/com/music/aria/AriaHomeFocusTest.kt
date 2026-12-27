package com.music.aria

import com.music.aria.data.catalog.metadata.AriaPagedCatalogPage
import com.music.aria.ui.*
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
