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
    @Test fun twentyVisibleItemsWhileTransportRetainsFifty(){
        val route="genre:11111111-1111-1111-1111-111111111111:tracks"
        val first=AriaPagedCatalogPage((1..50).map{row(java.util.UUID(0,it.toLong()).toString(),"Index $it")},55,AriaPagedCursor("v",route,1))
        val m=appendAriaPagedModule(null,route,"tracks",first)!!
        assertEquals(50,m.rows.size)
        assertEquals(20,ariaPagedGenreShelves(emptyList(),listOf(m)).single().items.size)
        val second=m.copy(visibleLimit=ariaAdvanceVisibleLimit(m.visibleLimit))
        assertEquals(40,ariaPagedGenreShelves(emptyList(),listOf(second)).single().items.size)
        val tail=AriaPagedCatalogPage((51..55).map{row(java.util.UUID(0,it.toLong()).toString(),"Index $it")},55,null)
        val end=appendAriaPagedModule(second,route,"tracks",tail)!!.copy(visibleLimit=ariaAdvanceVisibleLimit(second.visibleLimit))
        assertEquals(55,ariaPagedGenreShelves(emptyList(),listOf(end)).single().items.size)
        assertFalse(ariaPagedGenreHasMore(emptyList(),end))
        val native=HomeShelf("Músicas do estilo",(1..80).map{ShelfItem("Native $it","Artist",null,null,"apple_music_web:br:song:$it")},catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS)
        assertTrue(ariaPagedGenreHasMore(listOf(native),end))
        assertEquals(60,ariaPagedGenreShelves(listOf(native),listOf(end)).single().items.size)
    }
}
