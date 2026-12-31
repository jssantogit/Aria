package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AriaSourceArtistIndexTest {
    private fun row(id:String="123",name:String="Artist",route:String="v-pop",store:String="br",tier:String="artist_context_review")=
        """{"route":"$route","id":"$id","name":"$name","qid":"Q123","storefront":"$store","tier":"$tier"}"""
    private fun raw(vararg rows:String)=
        """{"schema":1,"purpose":"bounded_editorial_hints_not_genre_admission","artists":[${rows.joinToString(",")}]}"""
    private fun item(id:String="123",name:String="Artist",store:String="br",kind:AppleMusicWebKind=AppleMusicWebKind.ARTIST)=
        AppleMusicWebItem(id,kind,store,name)
    @Test fun exactScopeAndConflicts() {
        val good=parseAriaSourceArtistSeeds(raw(row(),row(id="456",store="vn"),row(id="789",route="rock"),row(id="999",tier="release_scope_review")))
        assertEquals(listOf("123"),ariaSourceArtistCandidates(good,"v-pop","br").map{it.id})
        assertTrue(parseAriaSourceArtistSeeds(raw(row(),row(name="Different"))).isEmpty())
        assertTrue(parseAriaSourceArtistSeeds(raw(row(id="bad"))).isEmpty())
        assertTrue(parseAriaSourceArtistSeeds("{}").isEmpty())
    }
    @Test fun typedMbArtistHintRequiresDirectLinkProof(){
        val good="""{"route":"rock","id":"123","name":"Artist","mbid":"12345678-1234-4234-8234-123456789abc","proof":"direct_artist_link_and_metadata","storefront":"br","tier":"artist_context_review"}"""
        assertEquals(1,parseAriaSourceArtistSeeds(raw(good)).size)
        assertTrue(parseAriaSourceArtistSeeds(raw(good.replace("direct_artist_link_and_metadata","title_only"))).isEmpty())
    }
    @Test fun hydrateOnlyExactArtistIdentity() {
        val seeds=parseAriaSourceArtistSeeds(raw(row()))
        val shelf=ariaSourceArtistShelf(seeds,listOf(item(),item("456")), "br")
        assertEquals("Artistas relacionados",shelf?.title)
        assertEquals("apple_music_web:br:artist:123",shelf?.items?.single()?.browseId)
        assertNull(ariaSourceArtistShelf(seeds,listOf(item(name="Other")),"br"))
        assertNull(ariaSourceArtistShelf(seeds,listOf(item(store="vn")),"br"))
        assertNull(ariaSourceArtistShelf(seeds,listOf(item(kind=AppleMusicWebKind.SONG)),"br"))
    }
    @Test fun preserveExistingAndExclusions() {
        val s=ariaSourceArtistShelf(parseAriaSourceArtistSeeds(raw(row())),listOf(item()),"br")!!
        val old=HomeShelf("Original",listOf(ShelfItem("Existing","",null,null,"apple_music_web:br:artist:456")))
        val page=AmsEditorialPage(listOf(old))
        assertEquals(listOf(old,s),withAriaSourceArtists(page,s).shelves)
        assertEquals(page.copy(rejectedIds=setOf(s.items[0].browseId!!)),
            withAriaSourceArtists(page.copy(rejectedIds=setOf(s.items[0].browseId!!)),s))
        assertEquals(AmsEditorialPage(listOf(s)),withAriaSourceArtists(AmsEditorialPage(listOf(s)),s))
    }
    @Test fun bundledProjectionIsTypedAndBounded() {
        val file=listOf(File("src/main/assets/aria-source-artists-v1.json"),File("app/src/main/assets/aria-source-artists-v1.json")).first{it.isFile}
        val parsed=parseAriaSourceArtistSeeds(file.readText())
        assertEquals(21,parsed.count{it.route=="v-pop" && it.qid.isNotEmpty()})
        assertTrue(parsed.size>=21)
        assertEquals(12,ariaSourceArtistCandidates(parsed,"v-pop","br").size)
        assertEquals(0,ariaSourceArtistCandidates(parsed,"v-pop","us").size)
    }
}
