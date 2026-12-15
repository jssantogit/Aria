package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test

class A0V2SourcePlanTest {
    private val intent=A0CanonicalAcquisitionIntent.manual("Song",listOf("Artist"),"Album",
        expectedDurationSeconds=180,quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
            preset=A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
            allowedCodecs=setOf(A0CanonicalAcquisitionIntent.Codec.MP3),minBitrateKbps=192,strict=true))
    private val identity=A0V2SelectionPolicy.IdentityEvidence(
        A0V2SelectionPolicy.Signal.SUPPORTED,A0V2SelectionPolicy.Signal.SUPPORTED,
        A0V2SelectionPolicy.Signal.UNKNOWN,A0V2SelectionPolicy.Signal.SUPPORTED)
    private fun offer(rate:Int=320,speed:Int=128_000,ready:Boolean=true,
        name:String="Artist - Song.mp3",id:A0V2SelectionPolicy.IdentityEvidence=identity)=
        A0V2SelectionPolicy.Candidate(A0CandidateClaimClusters.Claim(name,"mp3",
            180L*rate*125,rate,180,null,null),id,
            A0PeerAvailability.assess(ready,false,0,speed),true)
    @Test fun distinctReadyPeersAndReliabilityBeforeCost() {
        val evidence=A0PeerReliabilityEvidence()
        evidence.observe("reliable",A0PeerReliabilityEvidence.Outcome.REPLY_VALID)
        val list=listOf(offer(speed=1_000_000),offer(),offer(speed=500_000),
            offer(),offer(ready=false),offer(id=identity.copy(artist=A0V2SelectionPolicy.Signal.CONTRADICTED)))
        val keys=listOf("fast","reliable","fast","third","locked","wrong")
        val plan=A0V2SourcePlan.preview(intent,list,keys,evidence)
        assertEquals(listOf(1,0,3),plan.indices)
        assertTrue(plan.estimatedFirstMillis!!>0)
        assertFalse(plan.authorizesTransfer)
        assertEquals(listOf(0,3),A0V2SourcePlan.preview(intent,list,keys,evidence,
            failedPeers=setOf("reliable")).indices)
    }
    @Test fun alternateEncodeNeverBecomesFallbackAndAmbiguousClaimsStop() {
        assertEquals(listOf(0),A0V2SourcePlan.preview(intent,listOf(offer(),offer(192)),
            listOf("a","b")).indices)
        assertTrue(A0V2SourcePlan.preview(intent,listOf(offer(),offer(name="Other.mp3")),
            listOf("a","b")).indices.isEmpty())
        assertTrue(A0V2SourcePlan.preview(intent,listOf(offer()),listOf("a"),
            sampleTruncated=true).indices.isEmpty())
    }
}
