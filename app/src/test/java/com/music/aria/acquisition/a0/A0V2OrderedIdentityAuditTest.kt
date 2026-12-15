package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Signal

class A0V2OrderedIdentityAuditTest {
    private val target=A0CanonicalAcquisitionIntent.manual("Very Nice",listOf("New Artist"),"Album",
        expectedDurationSeconds=180)
    private fun assess(name:String,folder:String="Shared/Other/Album")=
        A0V2OrderedIdentityAudit.evaluate(target,name,folder+"/"+name)
    @Test fun explicitCompleteOrderedCreditAndTitle() {
        val correct=assess("01 - New Artist - Very Nice.mp3")
        assertEquals(Signal.SUPPORTED,correct.title)
        assertEquals(Signal.SUPPORTED,correct.artist)
        val reordered=assess("New Artist - Nice Very.mp3")
        assertEquals(Signal.UNKNOWN,reordered.title)
        assertEquals(Signal.SUPPORTED,reordered.artist)
        val wrong=assess("Artist New - Very Nice.mp3","Shared/New Artist/Album")
        assertEquals(Signal.CONTRADICTED,wrong.artist)
        assertEquals(Signal.UNKNOWN,assess("New Artist - Very Nice (Remix).mp3").title)
    }
    @Test fun nearbyExactDirectoryNeverBorrowedFromDistantOrDecoratedAncestors() {
        assertEquals(Signal.SUPPORTED,assess("Very Nice.mp3","Shared/New Artist/Album").artist)
        assertEquals(Signal.SUPPORTED,assess("Very Nice.mp3","Shared/New Artist Album").artist)
        for(folder in listOf("Shared/New Artist/Other/Album","Shared/New Artist Favorites/Album",
            "Shared/New/Artist/Album","Shared/Artist New/Album"))
            assertEquals(folder,Signal.UNKNOWN,assess("Very Nice.mp3",folder).artist)
    }
    @Test fun canonicalBilingualAndNumericTitlesPreserved() {
        val cjk=A0CanonicalAcquisitionIntent.manual("아주 NICE (VERY NICE)",listOf("SEVENTEEN"),"Album")
        val aliased=A0V2OrderedIdentityAudit.evaluate(cjk,"02 - VERY NICE.mp3",
            "Shared/SEVENTEEN/Album/02 - VERY NICE.mp3")
        assertEquals(Signal.SUPPORTED,aliased.title)
        assertEquals(Signal.SUPPORTED,aliased.artist)
        val numeric=A0CanonicalAcquisitionIntent.manual("01 Song",listOf("Artist"),"Album")
        assertEquals(Signal.SUPPORTED,A0V2OrderedIdentityAudit.evaluate(numeric,"01 Song.mp3",
            "Artist/Album/01 Song.mp3").title)
        assertEquals(Signal.UNKNOWN,A0V2OrderedIdentityAudit.evaluate(numeric,"Song.mp3",
            "Artist/Album/Song.mp3").title)
        assertEquals(A0V2OrderedIdentityAudit.Basis.INVALID,assess("Very\u202e Nice.mp3").basis)
    }
}
