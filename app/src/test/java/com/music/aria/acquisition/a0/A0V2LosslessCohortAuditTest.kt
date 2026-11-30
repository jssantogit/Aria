package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Signal

class A0V2LosslessCohortAuditTest {
    private val intent=A0CanonicalAcquisitionIntent.manual("Song",listOf("Artist"),"Album",
        expectedDurationSeconds=180,quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
            preset=A0CanonicalAcquisitionIntent.QualityPreset.LOSSLESS,strict=true))
    private fun offer(name:String,size:Long=20_000_000,depth:Int=16,
        folder:String="Shared/Artist/Album",duration:Int=180,speed:Int=128_000,
        format:String="flac")=A0V2LosslessCohortAudit.Offer(
        A0V2SelectionPolicy.Candidate(A0CandidateClaimClusters.Claim(name,format,size,null,
            duration,44_100,depth),A0V2SelectionPolicy.IdentityEvidence(
            Signal.SUPPORTED,Signal.SUPPORTED,Signal.UNKNOWN,Signal.SUPPORTED),
            A0PeerAvailability.assess(true,false,0,speed)),folder+"/"+name)
    @Test fun equivalentLabelsNotEquivalentBytes() {
        val offers=listOf(offer("2. Song.flac"),offer("02 - Song.flac",21_000_000,speed=256_000),
            offer("Artist_Album_02_Song.flac",22_000_000),offer("Song.flac",20_500_000))
        val result=A0V2LosslessCohortAudit.evaluate(intent,offers)
        assertEquals(A0V2LosslessCohortAudit.Reason.COMPATIBLE_DECLARATIONS,result.reason)
        assertEquals(1,result.selectedIndex)
        assertFalse(result.authorizesTransfer)
    }
    @Test fun unnumberedDoesNotBridgeDifferentPositions() {
        val result=A0V2LosslessCohortAudit.evaluate(intent,listOf(offer("01 - Song.flac"),
            offer("Song.flac"),offer("02 - Song.flac")))
        assertEquals(A0V2LosslessCohortAudit.Reason.POSITION_CONFLICT,result.reason)
        assertNull(result.selectedIndex)
    }
    @Test fun mismatchedIdentityOrTechnicalProfileStops() {
        for(other in listOf(offer("Other - Song.flac"),offer("Song (Remix).flac"),
            offer("Song.flac",folder="Shared/Artist Favorites/Album"),
            offer("0102 - Song.flac"))) {
            assertNull(A0V2LosslessCohortAudit.evaluate(intent,listOf(offer("02 - Song.flac"),other)).selectedIndex)
        }
        for(other in listOf(offer("Song.flac",depth=24),offer("Song.flac",duration=181),
            offer("Song.wav",size=31_752_000,format="wav"))) {
            assertEquals(A0V2LosslessCohortAudit.Reason.TECHNICAL_CONFLICT,
                A0V2LosslessCohortAudit.evaluate(intent,listOf(offer("02 - Song.flac"),other)).reason)
        }
    }
}
