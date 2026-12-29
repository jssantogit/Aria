package com.music.aria

import com.music.aria.ui.*
import com.music.aria.data.catalog.metadata.*
import org.junit.Assert.*
import org.junit.Test
import com.music.aria.data.model.SearchFilter
import com.music.aria.data.providers.CatalogSearchKind

class AriaOwnCollectionSearchTest{
    @Test fun artistRecipeIntentAndBridgeRequireTwoCurrentNativeIds(){
        assertEquals("NewJeans",ariaOwnArtistIntent("Panorama: NewJeans"))
        assertEquals("Ella Fitzgerald",ariaOwnArtistIntent("Ella Fitzgerald em 1959"))
        assertEquals("Caligula's Horse",ariaOwnArtistIntent("Descobertas de Caligula's Horse"))
        assertEquals("TWICE",ariaOwnArtistIntent("TWICE: anos 2010"))
        val a=ReferenceNativeKey(AriaSearchType.ARTIST,AriaReferenceCatalog.SPOTIFY,"spotify")
        val y=ReferenceNativeKey(AriaSearchType.ARTIST,AriaReferenceCatalog.YOUTUBE_MUSIC,"ytm")
        val proof=VerifiedReferenceGroup(AriaSearchType.ARTIST,setOf(a,y),titles=mapOf(a to "Artist",y to "Artist"))
        val id="00000000-0000-0000-0000-000000000001";val wrong="00000000-0000-0000-0000-000000000002"
        val links=listOf(ReferenceArtistLink(a.catalog,a.id),ReferenceArtistLink(y.catalog,y.id))
        assertEquals(id,verifiedReferenceArtistMbid(proof,"Artist",mapOf(id to "Artist"),mapOf(id to links)))
        assertNull(verifiedReferenceArtistMbid(proof,"Artist",mapOf(id to "Artist"),mapOf(id to links.take(1))))
        assertNull(verifiedReferenceArtistMbid(proof,"Artist",mapOf(id to "Artist",wrong to "Artist"),mapOf(id to links,wrong to links.take(1))))
        assertNull(verifiedReferenceArtistMbid(proof,"Artist",mapOf(id to "Artist",wrong to "Artist"),mapOf(id to links)))
    }
    @Test fun ownCollectionNamesAreMatchedAgainstExactGenreAndPeriod(){
        val genres=listOf(AriaOwnSearchGenre("jazz","Jazz"),AriaOwnSearchGenre("vocal jazz","Vocal Jazz"),
            AriaOwnSearchGenre("metal","Metal"))
        assertEquals(listOf("vocal jazz"),ariaOwnSearchGenres("Vocal Jazz em 1959",genres).map{it.tag})
        assertEquals(listOf("metal"),ariaOwnSearchGenres("Metal dos anos 80",genres).map{it.tag})
        assertTrue(ariaOwnCollectionTitleMatches("Metal dos anos 80","Metal: anos 1980"))
        assertTrue(ariaOwnCollectionTitleMatches("Música em 2009","Música em 2009"))
        assertFalse(ariaOwnCollectionTitleMatches("Jazz em 1959","Jazz em 1958"))
        assertFalse(ariaOwnCollectionTitleMatches("Metal","Vocal Jazz"))
        assertTrue(ariaOwnCollectionTitleMatches("Estação de Vocal Jazz","Estação de Vocal Jazz"))
    }

    @Test fun submittedFiltersShareOnePlanWhileTypingStartsNoProviderReads(){
        val text="  Panorama: NewJeans  "
        val expected=mapOf(
            SearchFilter.ALL to CatalogSearchKind.entries.toSet(),
            SearchFilter.ARTISTS to setOf(CatalogSearchKind.ARTIST),
            SearchFilter.ALBUMS to setOf(CatalogSearchKind.ALBUM),
            SearchFilter.SONGS to setOf(CatalogSearchKind.TRACK),
            SearchFilter.PLAYLISTS to setOf(CatalogSearchKind.ARTIST),
        )
        for((filter,kinds) in expected){
            assertNull(ariaCommittedSearchPlan(text,filter,false))
            assertNull(ariaCommittedSearchPlan(" ",filter,true))
            val plan=checkNotNull(ariaCommittedSearchPlan(text,filter,true))
            assertEquals(kinds,plan.kinds)
            assertEquals(if(filter==SearchFilter.PLAYLISTS)"NewJeans" else text.trim(),plan.query)
        }
    }
}
