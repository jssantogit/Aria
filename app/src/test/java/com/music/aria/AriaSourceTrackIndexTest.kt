package com.music.aria
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AriaSourceTrackIndexTest {
    private val mbid="12345678-1234-4234-8234-123456789abc"
    private fun row(id:String="123",gid:String=mbid,route:String="rock",store:String="br",tier:String="joint_mb_genre_verified_br_metadata")=
        """{"route":"$route","id":"$id","mbid":"$gid","title":"Track","credit":"Artist","duration_ms":180000,"isrc":"USAAA1234567","storefront":"$store","proof":"isrc_and_metadata","tier":"$tier","votes":3}"""
    private fun parse(vararg rows:String)=parseAriaSourceTrackSeeds("""{"schema":1,"purpose":"verified_br_source_recording_metadata_not_playback","recordings":[${rows.joinToString(",")}]}""")
    private fun item()=AppleMusicWebItem("123",AppleMusicWebKind.SONG,"br","Track",artistName="Artist",
        durationMillis=180000,isrc="USAAA1234567",storeUrl="https://music.apple.com/br/album/example/456?i=123")
    @Test fun generatedProjectionParsesWhenRequired(){
        val file=listOf(File("src/main/assets/aria-source-tracks-v1.json"),File("app/src/main/assets/aria-source-tracks-v1.json")).firstOrNull{it.isFile}
        if(file==null){
            assertNotEquals("1",System.getenv("ARIA_SOURCE_FINAL_PROJECTION"))
            return
        }
        val parsed=parseAriaSourceTrackSeeds(file.readText())
        if(System.getenv("ARIA_SOURCE_FINAL_PROJECTION")=="1")assertTrue("Verified source track projection empty",parsed.isNotEmpty())
        assertTrue(parsed.size<=8192)
        assertTrue(parsed.all{it.storefront=="br" && it.votes>0})
    }
    @Test fun onlyJointScopedMetadata(){
        val seeds=parse(row(),row(id="456",store="us"),row(id="789",tier="artist_context_review"))
        assertEquals(1,seeds.size)
        assertTrue(ariaSourceTrackCandidates(seeds,"pop","br").isEmpty())
        assertTrue(ariaSourceTrackCandidates(seeds,"rock","br",excluded=setOf("123")).isEmpty())
        assertTrue(ariaSourceTrackCandidates(seeds,"rock","br",excludedIsrc=setOf("USAAA1234567")).isEmpty())
        assertTrue(parse(row(),row(gid="12345678-1234-4234-8234-123456789abd",route="pop")).isEmpty())
    }
    @Test fun hydrateExactIdentityOnly(){
        val seeds=parse(row())
        val item=item()
        val shelf=ariaSourceTrackShelf(seeds,listOf(item),"br")!!
        assertEquals("apple_music_web:br:song:123",shelf.items.single().browseId)
        assertNull(ariaSourceTrackShelf(seeds,listOf(item.copy(isrc="USAAA1234568")),"br"))
        assertNull(ariaSourceTrackShelf(seeds,listOf(item.copy(durationMillis=184000)),"br"))
        assertNull(ariaSourceTrackShelf(seeds,listOf(item.copy(artistName="Other")),"br"))
        assertNull(ariaSourceTrackShelf(seeds,listOf(item.copy(storefront="us")),"br"))
        assertNull(ariaSourceTrackShelf(seeds,listOf(item.copy(kind=AppleMusicWebKind.ALBUM)),"br"))
    }
    @Test fun preserveExistingAndDedupIsrc(){
        val shelf=ariaSourceTrackShelf(parse(row()),listOf(item()),"br")!!
        val page=AmsEditorialPage(listOf(HomeShelf("Existing",listOf(ShelfItem("Track","Artist",null,null,"apple_music_web:br:song:456",recordingIsrc="USAAA1234567")))))
        assertEquals(page,withAriaSourceTracks(page,shelf))
        val empty=AmsEditorialPage(emptyList())
        assertEquals(listOf(shelf),withAriaSourceTracks(empty,shelf).shelves)
        assertEquals(empty.copy(rejectedIds=setOf("apple_music_web:br:song:123")),withAriaSourceTracks(empty.copy(rejectedIds=setOf("apple_music_web:br:song:123")),shelf))
    }
}
