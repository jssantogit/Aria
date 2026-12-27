package com.music.aria.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AriaSectionComposerTest {
    private fun native(family:String,vararg items:String) =
        AriaSectionContribution(family,AriaContributionChannel.LIVE,items.toList())
    private fun index(vararg items:String) =
        AriaSectionContribution("signed-index",AriaContributionChannel.INDEX,items.toList())

    @Test fun preferredSourceIsContextualAndOthersStillContribute() {
        val sources=listOf(native("one","native A","native B"),index("index A","index B"))
        assertEquals(listOf("index A","native A","index B","native B"),
            AriaSectionComposer.compose("artists",sources){it})
        assertEquals(listOf("native A","index A","native B","index B"),
            AriaSectionComposer.compose("tracks",sources){it})
        assertEquals(listOf("native A","native B"),
            AriaSectionComposer.compose("artists",listOf(index(),sources.first())){it})
    }

    @Test fun familyWithManyShelvesCannotCrowdOutOtherSource() {
        val sources=listOf(
            native("one","a1","a2"),native("one","b1","b2"),native("one","c1","c2"),
            index("i1","i2","i3","i4"),native("two","z1","z2"),
        )
        val result=AriaSectionComposer.compose("tracks",sources){it}
        assertEquals(listOf("a1","z1","i1","b1","z2","i2"),
            result.take(6))
        assertTrue(result.containsAll(listOf("i3","i4","a2","b2","c2")))
    }

    @Test fun identicalTitlesAreNotIdentityAndSameScopedIdDeduplicates() {
        data class Item(val id:String,val title:String,val action:String)
        val a=Item("source:a","Same title","exact-a")
        val b=Item("source:b","Same title","exact-b")
        val duplicate=a.copy(action="late copy")
        val rows=listOf(AriaSectionContribution("native",AriaContributionChannel.LIVE,listOf(a,duplicate)),
            AriaSectionContribution("index",AriaContributionChannel.INDEX,listOf(b)))
        assertEquals(listOf(a,b),AriaSectionComposer.compose("tracks",rows){it.id})
    }

    @Test fun sectionsAreIndependentAndUpcomingIsNotPromotedOverArtists() {
        assertEquals("launch",AriaSectionComposer.genreOrder.first())
        assertEquals("upcoming",AriaSectionComposer.genreOrder.last())
        assertEquals(15,AriaSectionComposer.genreOrder.distinct().size)
    }
}
