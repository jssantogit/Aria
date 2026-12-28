package com.music.aria

import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test

class AriaOwnCollectionSearchTest{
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
}
