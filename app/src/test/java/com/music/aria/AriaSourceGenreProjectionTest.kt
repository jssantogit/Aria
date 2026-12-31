package com.music.aria

import com.music.aria.data.model.*
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test

class AriaSourceGenreProjectionTest {
    private val mb=BuiltInProviderKeys.MUSICBRAINZ
    private val ams=BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val tag="progressive metal"
    private val mbid="12345678-1234-4234-8234-123456789abc"
    private val cover="https://is1-ssl.mzstatic.com/image/thumb/album/600x600bb.jpg"
    private val native=ShelfItem("Track","Artist",cover,null,"apple_music_web:br:song:123",
        recordingDurationMs=180000,recordingIsrc="USAAA1234567")
    private val mbCard=native.copy(browseId="catalog:RECORDING:$mbid",thumbnailUrl=null)
    private val seed=AriaSourceTrackSeed(tag,"123",mbid,"Track","Artist",180000,"USAAA1234567","br","isrc_and_metadata",1)
    private val source=ariaSourceGenreProjection(tag,"br",listOf(HomeShelf("Músicas do estilo",listOf(native),
        catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS)),emptyList(),listOf(seed))
    @Test fun independentReadDoesNotChangeEditorialOwnership() {
        val base=CatalogGenreDisplay(UiState.Success(listOf(HomeShelf("Álbuns",listOf(
            ShelfItem("Album","Artist",null,null,"catalog:RELEASE_GROUP:$mbid")),
            catalogRole=CatalogShelfRole.GENRE_ALBUMS))),mb)
        assertEquals(tag,ariaSourceSupplementTag(tag,true,listOf(mb,ams),base))
        assertNull(ariaSourceSupplementTag(tag,true,listOf(mb),base))
        assertNull(ariaSourceSupplementTag(tag,false,listOf(mb,ams),base))
        assertNull(ariaSourceSupplementTag(tag,true,listOf(ams,mb),base.copy(editorialProvider=ams)))
        val combined=withAriaSourceGenreProjection(base,source)
        assertEquals(mb,combined.editorialProvider)
        assertTrue((combined.state as UiState.Success).data.any{native in it.items})
        assertEquals(base.copy(editorialProvider=ams),withAriaSourceGenreProjection(base.copy(editorialProvider=ams),source))
    }
    @Test fun exactAliasDecoratesWithoutReplacingMbActionOrDuplicating() {
        val base=CatalogGenreDisplay(UiState.Success(listOf(HomeShelf("Músicas",listOf(mbCard),
            catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS))),mb)
        val result=(withAriaSourceGenreProjection(base,source).state as UiState.Success).data.single().items.single()
        assertEquals(mbCard.copy(thumbnailUrl=cover),result)
        val contradicted=mbCard.copy(title="Different")
        val wrong=base.copy(state=UiState.Success(listOf(HomeShelf("Músicas",listOf(contradicted),
            catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS))))
        assertEquals(wrong,withAriaSourceGenreProjection(wrong,source))
    }
    @Test fun editorialContradictionDoesNotEraseAllOneVoteCandidates() {
        val contradicted=seed.copy(route="acid house",mbid="4356bba2-853c-4ac0-b43f-c6e8f6bc9735")
        val legitimate=seed.copy(route="acid house",id="124")
        assertEquals(listOf(legitimate),ariaSourceTrackCandidates(listOf(contradicted,legitimate),"acid house","br"))
        assertEquals(listOf(contradicted.copy(route="post-punk")),ariaSourceTrackCandidates(
            listOf(contradicted.copy(route="post-punk")),"post-punk","br"))
    }
}
