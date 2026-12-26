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
    @Test fun contextualAndNativeTitleCandidatesAreNotDirectMembership(){
        val route="genre/example/related_releases"
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val source=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","musicbrainz_recording");put("id",id)})
            put("title","Context");put("credit","Artist");put("evidence","official_tagged_release_context")
        }
        val m=appendAriaPagedModule(null,route,"related_releases",AriaPagedCatalogPage(listOf(source),1,null))!!
        val shelf=ariaPagedGenreShelves(emptyList(),listOf(m)).single()
        assertEquals(CatalogShelfRole.GENRE_INDEX_RELEASE_CONTEXT,shelf.catalogRole)
        assertTrue(shelf.subtitle.contains("não necessariamente"))
        assertNull(ariaPagedCatalogRow("related_artists",source))
        val native=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","discogs_artist_title_key");put("artist_id","42");put("title_key","same title")})
            put("title","Same title");put("credit","Artist");put("representative_release",100L)
            put("evidence","native_title_key_context_not_recording_identity");put("possible_mb_recording",id)
        }
        val nm=appendAriaPagedModule(null,"genre/example/discogs_titles","discogs_titles",AriaPagedCatalogPage(listOf(native),1,null))!!
        assertTrue(nm.rows.isEmpty())
        val item=nm.nativeRows.single()
        assertEquals(100L,item.release!!.releaseId)
        assertTrue(item.card.browseId!!.startsWith(ARIA_NATIVE_GENRE_PREFIX))
        assertNull(item.card.videoId)
        assertEquals(CatalogShelfRole.GENRE_INDEX_DISCOGS_TITLES,ariaPagedGenreShelves(emptyList(),listOf(nm)).single().catalogRole)
        assertNull(ariaNativeGenreItem("discogs_titles",source))
    }
    @Test fun globalCatalogIsIndependentOfGenreTaxonomy(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val row=buildJsonObject{put("identity",buildJsonObject{put("namespace","musicbrainz_release");put("id",id)});put("title","Official edition");put("group_mbid",id)}
        val m=appendAriaPagedModule(null,"catalog/official_editions","official_editions",AriaPagedCatalogPage(listOf(row),1,null))!!
        assertEquals(com.music.aria.ui.screens.CanonicalSearchKind.RELEASE,m.rows.single().kind)
        assertEquals(id,m.rows.single().coverGroupMbid)
        assertEquals("Edições oficiais",ariaPagedGenreShelves(emptyList(),listOf(m)).single().title)
        assertFalse(ariaGlobalCatalogGenre.rootEligible)
        assertEquals(ARIA_GLOBAL_CATALOG_TILE,ariaGlobalCatalogCard.browseId)
        val native=buildJsonObject{put("identity",buildJsonObject{put("namespace","discogs_artist");put("id","99")});put("title","Native artist");put("evidence","native_source_entity")}
        val artist=ariaNativeGenreItem("discogs_artists",native)!!
        assertEquals(99L,artist.artist!!.artistId);assertNull(artist.release);assertNull(artist.card.videoId)
    }
}
