package com.music.aria
import com.music.aria.data.catalog.metadata.AriaPagedCatalogPage
import com.music.aria.data.catalog.metadata.AriaPagedCursor
import com.music.aria.data.model.*
import com.music.aria.ui.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
class AriaPagedGenreUiTest{
    private fun row(id:String,title:String)=buildJsonObject{put("id",id);put("title",title);put("credit","Artist");put("duration_ms",12345);put("evidence","joint_snapshot_candidate")}
    @Test fun pagesPreserveProviderCardsAndDedup(){
        val route="genre:11111111-1111-1111-1111-111111111111:tracks"
        val first=AriaPagedCatalogPage(listOf(row("11111111-1111-1111-1111-111111111111","Indexed")),2,AriaPagedCursor("v",route,1))
        val module=appendAriaPagedModule(null,route,"tracks",first)!!
        val base=HomeShelf("Músicas do estilo",listOf(ShelfItem("Native","Artist",null,null,"apple_music_web:br:song:1")),catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS)
        val merged=ariaPagedGenreShelves(listOf(base),listOf(module)).single()
        assertEquals(listOf("Native","Indexed"),merged.items.map{it.title})
        assertEquals(ARIA_PAGED_MODULE_PREFIX+route,merged.moreBrowseId)
        val second=AriaPagedCatalogPage(listOf(row("22222222-2222-2222-2222-222222222222","Next")),2,null)
        assertEquals(2,appendAriaPagedModule(module,route,"tracks",second)!!.rows.size)
        assertNull(appendAriaPagedModule(module,route,"tracks",first.copy(next=null)))
    }
}
