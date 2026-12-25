package com.music.aria
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AriaSourceArtworkHintsTest {
    private val group="12345678-1234-4234-8234-123456789abc"
    private val release="12345678-1234-4234-8234-123456789abd"
    private val art="https://is1-ssl.mzstatic.com/image/thumb/album/600x600bb.jpg"
    private fun album(mbid:String=group,id:String="123")=
        """{"kind":"album","mbid":"$mbid","release_mbid":"$release","apple_id":"$id","title":"Record","credit":"Artist","upc":"012345678905","proof":"direct_official_release_link"}"""
    private fun parse(vararg rows:String)=parseAriaArtworkHints(
        """{"schema":1,"purpose":"typed_artwork_only_not_catalog_or_playback","snapshot":"20261216-002810","rows":[${rows.joinToString(",") }]}""")
    @Test fun exactIdentityForArtworkOnly(){
        val index=parse(album())
        val card=ShelfItem("Record","Artist",null,null,"catalog:RELEASE_GROUP:$group")
        val hint=ariaArtworkHintFor(card,index)!!
        assertEquals(hint,ariaArtworkHintFor(card.copy(browseId="catalog:RELEASE:$release"),index))
        assertNull(ariaArtworkHintFor(card.copy(browseId="catalog:RELEASE_GROUP:$release"),index))
        assertNull(ariaArtworkHintFor(card.copy(subtitle="Other"),index))
        assertNull(ariaArtworkHintFor(card.copy(title="Record Deluxe"),index))
        val row=AppleMusicWebItem("123",AppleMusicWebKind.ALBUM,"br","Record - Single",
            artistName="Artist",artworkUrl=art,upc="012345678905")
        assertEquals(art,ariaArtworkFromHint(hint,row))
        assertNull(ariaArtworkFromHint(hint,row.copy(storefront="us")))
        assertNull(ariaArtworkFromHint(hint,row.copy(id="456")))
        assertNull(ariaArtworkFromHint(hint,row.copy(artistName="Other")))
        assertNull(ariaArtworkFromHint(hint,row.copy(upc="012345678999")))
        assertTrue(parse(album(),album(mbid=release)).isEmpty())
    }
    @Test fun actualGeneratedAssetRequiredForNextSmoke(){
        val f=listOf(File("src/main/assets/aria-source-artwork-v1.json"),
            File("app/src/main/assets/aria-source-artwork-v1.json")).firstOrNull{it.isFile}
        if(f==null){assertNotEquals("1",System.getenv("ARIA_SOURCE_ARTWORK_REQUIRED"));return}
        val hints=parseAriaArtworkHints(f.readText())
        assertTrue(hints.isNotEmpty())
        assertTrue(hints.keys.any{it.startsWith("catalog:RELEASE_GROUP:")})
        assertTrue(hints.keys.any{it.startsWith("catalog:ARTIST:")})
        assertTrue(hints.keys.any{it.startsWith("catalog:RECORDING:")})
    }
}
