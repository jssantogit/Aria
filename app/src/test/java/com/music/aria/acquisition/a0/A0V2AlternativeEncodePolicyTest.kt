package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test

class A0V2AlternativeEncodePolicyTest {
    private val intent=A0CanonicalAcquisitionIntent.manual("Song",listOf("Artist"),"Album",
        expectedDurationSeconds=180,quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
            preset=A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
            allowedCodecs=setOf(A0CanonicalAcquisitionIntent.Codec.MP3),minBitrateKbps=192,strict=true))
    private val identity=A0V2SelectionPolicy.IdentityEvidence(
        A0V2SelectionPolicy.Signal.SUPPORTED,A0V2SelectionPolicy.Signal.SUPPORTED,
        A0V2SelectionPolicy.Signal.UNKNOWN,A0V2SelectionPolicy.Signal.SUPPORTED)
    private fun offer(rate:Int,filename:String="Artist - Song.mp3",duration:Int=180,
        explicit:Boolean=true,speed:Int=128_000,free:Boolean=true,extra:Long=0)=
        A0V2SelectionPolicy.Candidate(A0CandidateClaimClusters.Claim(
            filename,"mp3",duration.toLong()*rate*125+extra,rate,duration,null,null),
            identity,A0PeerAvailability.assess(free,false,0,speed),explicit)
    @Test fun chooseBestCompatibleRateBeforeSpeedAndRemainReadOnly() {
        val result=A0V2SelectionPolicy.preview(intent,listOf(offer(192,speed=1_000_000),offer(320)))
        assertEquals(A0V2SelectionPolicy.Status.PROVISIONAL,result.status)
        assertEquals(1,result.selectedIndex)
        assertTrue(result.alternativeEncode)
        assertFalse(result.authorizesTransfer)
        val unavailable=A0V2SelectionPolicy.preview(intent,listOf(offer(192),offer(320,free=false)))
        assertEquals(0,unavailable.selectedIndex)
    }
    @Test fun neverResolveAnAmbiguousIdentityByBitrate() {
        val top=offer(320)
        for(other in listOf(offer(192,explicit=false),offer(192,filename="02 - Artist - Song.mp3"),
            offer(192,duration=181),offer(320,extra=10))) {
            assertEquals(A0V2SelectionPolicy.Reason.AMBIGUOUS_CLAIMS,
                A0V2SelectionPolicy.preview(intent,listOf(top,other)).reason)
        }
        val sameRateConflict=A0V2SelectionPolicy.preview(intent,listOf(top,offer(192),offer(192,extra=100)))
        assertEquals(A0V2SelectionPolicy.Reason.AMBIGUOUS_CLAIMS,sameRateConflict.reason)
    }
}
