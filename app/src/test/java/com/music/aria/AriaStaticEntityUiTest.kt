package com.music.aria
import com.music.aria.ui.screens.*
import com.music.aria.data.catalog.metadata.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
class AriaStaticEntityUiTest{
    @Test fun exactArtistAndTwentyVisible(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val s=ariaEntitySubject("catalog:ARTIST:$id")!!
        val rows=(1..50).map{i->buildJsonObject{put("identity",buildJsonObject{put("namespace","musicbrainz_recording");put("id",java.util.UUID(0,i.toLong()).toString())});put("title","Track $i");put("credit","Artist")}}
        val m=ariaEntityAppend(null,"artist_recordings",s,AriaPagedCatalogPage(rows,50,null))!!
        assertEquals(20,m.visible.size);assertTrue(m.hasMore)
        assertEquals(id,m.visible.first().row!!.artistScopeMbid)
        assertFalse(m.visible.first().row!!.hasCatalogedAsset)
        assertEquals(40,m.copy(limit=40).visible.size);assertFalse(m.copy(limit=60).hasMore)
    }
    @Test fun repeatsPreserveEditionOccurrenceAndUnlinkedRow(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val s=ariaEntitySubject("catalog:RELEASE:$id")!!
        fun track(track:String,linked:Boolean)=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","musicbrainz_edition_track_occurrence");put("edition_id",id);put("track_id",track);put("source_snapshot","fixture")})
            put("title","Same song");put("credit","Artist")
            if(linked)put("base_recording_mbid",id)
        }
        val p=AriaPagedCatalogPage(listOf(track("1",true),track("2",true),track("3",false)),3,null)
        val m=ariaEntityAppend(null,"edition_tracks",s,p)!!
        assertEquals(3,m.items.size);assertEquals(id,m.items[1].row!!.musicBrainzId);assertNull(m.items[2].row)
        assertNull(ariaEntityItem(s.copy(id="00000000-0000-0000-0000-000000000001"),"edition_tracks",track("1",true)))
    }
}
