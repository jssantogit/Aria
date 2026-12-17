package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Signal
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Status
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Reason
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Disposition

class A0V2SelectionPolicyTest {
    private val supported=Signal.SUPPORTED
    private val complete=A0V2SelectionPolicy.IdentityEvidence(supported,supported,Signal.UNKNOWN,supported)
    private val profile=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
        preset=A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
        allowedCodecs=setOf(A0CanonicalAcquisitionIntent.Codec.MP3),minBitrateKbps=192,strict=true)
    private fun target(quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=profile)=
        A0CanonicalAcquisitionIntent.manual("Song",listOf("Artist"),"Album",
            expectedDurationSeconds=180,quality=quality)
    private fun candidate(identity:A0V2SelectionPolicy.IdentityEvidence=complete,
        filename:String="Artist - Song.mp3",bitrate:Int?=192,duration:Int?=180,
        size:Long=4_320_000L,speed:Int=128*1024,queue:Int=0,free:Boolean=true)=
        A0V2SelectionPolicy.Candidate(A0CandidateClaimClusters.Claim(filename,"mp3",size,
            bitrate,duration,null,null),identity,
            A0PeerAvailability.assess(free,false,queue,speed))
    @Test fun independentEvidenceAndProfileRatherThanLegacyMinimum() {
        val offer=candidate()
        val v2=A0V2SelectionPolicy.preview(target(),listOf(offer))
        assertEquals(Status.PROVISIONAL,v2.status)
        assertEquals(0,v2.selectedIndex)
        assertFalse(v2.authorizesTransfer)
        val high=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
            preset=A0CanonicalAcquisitionIntent.QualityPreset.HIGH_QUALITY)
        val v2High=A0V2SelectionPolicy.preview(target(high),listOf(offer))
        assertEquals(Status.ABSTAIN,v2High.status)
        assertEquals(Disposition.ELIGIBLE,v2High.assessments.single().identity)
        assertEquals(Disposition.REJECTED,v2High.assessments.single().quality)
    }
    @Test fun missingEvidenceIsRecoverableButConflictsNeverAre() {
        val unknown=candidate(complete.copy(artist=Signal.UNKNOWN))
        val wrong=candidate(complete.copy(artist=Signal.CONTRADICTED),speed=900*1024)
        val remix=candidate(complete.copy(version=Signal.CONTRADICTED))
        val badDuration=candidate(duration=210)
        val badSize=candidate(size=1)
        val result=A0V2SelectionPolicy.preview(target(),listOf(wrong,unknown,remix,badDuration,badSize))
        assertEquals(Status.RECOVER_EVIDENCE,result.status)
        assertEquals(listOf(1),result.recoverIndices)
        assertTrue(Reason.ARTIST in result.assessments[0].conflicts)
        assertTrue(Reason.VERSION in result.assessments[2].conflicts)
        assertTrue(Reason.DURATION in result.assessments[3].conflicts)
        assertTrue(Reason.ENCODING in result.assessments[4].conflicts)
        val corroborated=A0V2SelectionPolicy.preview(target(),listOf(wrong,candidate(),remix))
        assertEquals(1,corroborated.selectedIndex)
    }
    @Test fun equivalentDeclarationsOnlyThenAvailability() {
        val slow=candidate(speed=80*1024,queue=2)
        val fast=candidate(speed=256*1024)
        val result=A0V2SelectionPolicy.preview(target(),listOf(slow,fast))
        assertEquals(1,result.selectedIndex)
        assertEquals(Reason.AMBIGUOUS_CLAIMS,
            A0V2SelectionPolicy.preview(target(),listOf(fast,candidate(filename="Song.mp3"))).reason)
        assertEquals(Reason.NO_READY_SOURCE,
            A0V2SelectionPolicy.preview(target(),listOf(candidate(free=false))).reason)
    }
    @Test fun incompleteSamplesAndExactEditionRemainFailClosed() {
        assertEquals(Reason.INCOMPLETE_SAMPLE,A0V2SelectionPolicy.preview(target(),
            listOf(candidate()),sampleTruncated=true).reason)
        val strict=A0CanonicalAcquisitionIntent.confirmedCatalog(
            title="Song",artistCredits=listOf("Artist"),requestedAlbum="Album",
            ids=A0CanonicalAcquisitionIntent.CanonicalIds(
                "11111111-1111-4111-8111-111111111111","22222222-2222-4222-8222-222222222222"),
            strictExactRelease=true,expectedDurationSeconds=180,quality=profile)
        val decision=A0V2SelectionPolicy.preview(strict,listOf(candidate()))
        assertEquals(Status.ABSTAIN,decision.status)
        assertTrue(Reason.EXACT_EDITION_UNPROVEN in decision.assessments.single().unknown)
    }
    @Test fun recoveryIsBoundedAndNoUnnecessaryRecoveryWhenEligible() {
        val uncertain=candidate(complete.copy(releaseContext=Signal.UNKNOWN))
        val recovery=A0V2SelectionPolicy.preview(target(),List(20) { uncertain })
        assertEquals(3,recovery.recoverIndices.size)
        val selected=A0V2SelectionPolicy.preview(target(),List(20) { uncertain }+candidate())
        assertEquals(20,selected.selectedIndex)
        assertTrue(selected.recoverIndices.isEmpty())
    }
}
