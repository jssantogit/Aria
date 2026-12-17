package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test

class A0V2ClaimEquivalenceTest {
    private val target=A0CanonicalAcquisitionIntent.manual("Song",listOf("Artist"),"Album",
        expectedDurationSeconds=180)
    private fun claim(name:String,size:Long=7_200_000L)=
        A0CandidateClaimClusters.Claim(name,"mp3",size,320,180,null,null)
    @Test fun harmlessNumberingButNoTransitiveBridge() {
        val plain=claim("Artist - Song.mp3")
        val one=claim("01 - Artist - Song.mp3")
        val two=claim("02 - Artist - Song.mp3")
        assertTrue(A0V2ClaimEquivalence.allCompatible(target,listOf(plain,one)))
        assertTrue(A0V2ClaimEquivalence.allCompatible(target,listOf(two,plain)))
        for(ordered in listOf(listOf(plain,one,two),listOf(two,plain,one),listOf(one,two,plain)))
            assertFalse(A0V2ClaimEquivalence.allCompatible(target,ordered))
        assertFalse(A0V2ClaimEquivalence.compatible(target,plain,one.copy(sizeBytes=7_200_001L)))
        assertFalse(A0V2ClaimEquivalence.compatible(target,plain,one.copy(durationSeconds=181)))
        assertFalse(A0V2ClaimEquivalence.compatible(target,plain,one.copy(bitrateKbps=256)))
        assertFalse(A0V2ClaimEquivalence.compatible(target,plain,one.copy(format="flac")))
    }
    @Test fun canonicalNumbersMustNotBeRemoved() {
        val numbered=A0CanonicalAcquisitionIntent.manual("01 Song",listOf("Artist"),"Album",
            expectedDurationSeconds=180)
        assertFalse(A0V2ClaimEquivalence.compatible(numbered,claim("01 Song.mp3"),claim("Song.mp3")))
        assertFalse(A0V2ClaimEquivalence.compatible(target,claim("Artist - Song.mp3"),
            claim("Artist - Song (Live).mp3")))
    }

    @Test fun batchComparisonPreservesPairwiseSemanticsAcrossUnicodeAndNumbering() {
        val samples=listOf(claim("Artist - Song.mp3"),claim("01 - Artist - Song.mp3"),
            claim("02 - Artist - Song.mp3"),claim("０１ - Artist - Song.mp3"),
            claim("Artist - Ｓｏｎｇ.mp3"),claim("Artist - Song.mp3",7_200_001L),
            claim("Artist - Song.mp3").copy(durationSeconds=null))
        for(a in samples)for(b in samples)for(c in samples) {
            val expected=A0V2ClaimEquivalence.compatible(target,a,b) &&
                A0V2ClaimEquivalence.compatible(target,a,c) &&
                A0V2ClaimEquivalence.compatible(target,b,c)
            assertEquals(expected,A0V2ClaimEquivalence.allCompatible(target,listOf(a,b,c)))
        }
        assertTrue(A0V2ClaimEquivalence.allCompatible(target,List(512) { samples[0] }))
        assertFalse(A0V2ClaimEquivalence.allCompatible(target,List(513) { samples[0] }))
        assertTrue(A0V2ClaimEquivalence.compatible(target,samples[0],samples[4]))
        assertTrue(A0V2ClaimEquivalence.compatible(target,samples[6],samples[6]))
        assertFalse(A0V2ClaimEquivalence.compatible(target,samples[0],samples[6]))
    }
}
