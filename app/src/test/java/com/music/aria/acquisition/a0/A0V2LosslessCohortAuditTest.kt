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
        format:String="flac",sampleRate:Int=44_100)=A0V2LosslessCohortAudit.Offer(
        A0V2SelectionPolicy.Candidate(A0CandidateClaimClusters.Claim(name,format,size,null,
            duration,sampleRate,depth),A0V2SelectionPolicy.IdentityEvidence(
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

    @Test fun profileVariantsAreSeparateFromNarrowBaseline() {
        val offers=listOf(offer("02 - Song.flac",20_000_000),
            offer("02. Song.flac",30_000_000,depth=24),
            offer("Artist_Album_02_Song.wav",31_752_044,format="wav",speed=256_000))
        assertNull(A0V2LosslessCohortAudit.evaluate(intent,offers).selectedIndex)
        val result=A0V2LosslessCohortAudit.evaluateProfileVariants(intent,offers)
        assertEquals(A0V2LosslessCohortAudit.Reason.COMPATIBLE_DECLARATIONS,result.reason)
        assertEquals(2,result.selectedIndex)
        assertFalse(result.authorizesTransfer)
    }
    @Test fun profileVariantsNeverBridgeDurationRatePositionOrIdentityConflict() {
        val first=offer("02 - Song.flac")
        for(other in listOf(offer("02 - Song.flac",depth=24,duration=183),
            offer("02 - Song.flac",depth=24,sampleRate=96_000),
            offer("03 - Song.flac",depth=24),
            offer("Other - Song.flac",depth=24),
            offer("Song.wav",size=200,format="wav"),
            offer("Song.flac",depth=8))) {
            assertNull(other.candidate.claim.filename,
                A0V2LosslessCohortAudit.evaluateProfileVariants(intent,listOf(first,other)).selectedIndex)
        }
    }
    @Test fun profileVariantsDoNotRelaxCustomDepthRequirement() {
        val custom=A0CanonicalAcquisitionIntent.manual("Song",listOf("Artist"),"Album",
            expectedDurationSeconds=180,quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
                preset=A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
                allowedCodecs=setOf(A0CanonicalAcquisitionIntent.Codec.FLAC),
                minBitDepth=24,strict=true))
        val offers=listOf(offer("02 - Song.flac",depth=16,speed=1_000_000),
            offer("02 - Song.flac",depth=24,size=30_000_000),
            offer("02. Song.flac",depth=24,size=31_000_000,speed=256_000))
        val result=A0V2LosslessCohortAudit.evaluateProfileVariants(custom,offers)
        assertEquals(2,result.selectedIndex)
    }

    @Test fun normalizedVariantsRecognizeNeutralAlbumDecorationsAndDiscOne() {
        val offers=listOf(offer("02 - Song.flac",folder="Shared/Artist/2024 Album [EP]"),
            offer("0102 Song.flac",depth=24,folder="Shared/Artist/Album (2024)"),
            offer("Artist_Album_02_Song.wav",31_752_044,format="wav",speed=256_000))
        assertNull(A0V2LosslessCohortAudit.evaluateProfileVariants(intent,offers).selectedIndex)
        val result=A0V2LosslessCohortAudit.evaluateNormalizedVariants(intent,offers)
        assertEquals(A0V2LosslessCohortAudit.Reason.COMPATIBLE_DECLARATIONS,result.reason)
        assertEquals(2,result.selectedIndex)
        assertFalse(result.authorizesTransfer)
    }
    @Test fun normalizedVariantsDoNotEraseEditionOrPositionConflicts() {
        val first=offer("02 - Song.flac")
        for(other in listOf(offer("0103 Song.flac",depth=24),
            offer("0202 Song.flac",depth=24),
            offer("02 Song.flac",depth=24,folder="Shared/Artist/Album (Deluxe)"),
            offer("02 Song.flac",depth=24,folder="Shared/Artist Favorites/Album (2024)"),
            offer("02 Song.flac",depth=24,folder="Shared/Artist/Other/Album (2024)"),
            offer("Other - Song.flac",depth=24,folder="Shared/Artist/Album (2024)"))) {
            assertNull(other.candidate.claim.filename,
                A0V2LosslessCohortAudit.evaluateNormalizedVariants(intent,listOf(first,other)).selectedIndex)
        }
    }

    @Test fun labelDiagnosticsSeparateNormalizedSuccessFromUnresolvedEvidence() {
        assertEquals(A0V2LosslessCohortAudit.LabelDiagnostic.BASELINE_COMPATIBLE,
            A0V2LosslessCohortAudit.diagnoseLabel(intent,offer("02 - Song.flac")))
        assertEquals(A0V2LosslessCohortAudit.LabelDiagnostic.NORMALIZED_COMPATIBLE,
            A0V2LosslessCohortAudit.diagnoseLabel(intent,
                offer("0102 Song.flac",folder="Shared/Artist/Album (2024)")))
        assertEquals(A0V2LosslessCohortAudit.LabelDiagnostic.ARTIST_CONFLICT,
            A0V2LosslessCohortAudit.diagnoseLabel(intent,offer("Other - Song.flac")))
        assertEquals(A0V2LosslessCohortAudit.LabelDiagnostic.ARTIST_UNPROVEN,
            A0V2LosslessCohortAudit.diagnoseLabel(intent,
                offer("Song.flac",folder="Shared/Artist Favorites/Album")))
    }

    @Test fun quarantineOneUnknownArtistWithoutSelectingIt() {
        val offers=listOf(offer("02 - Song.flac"),offer("0102 Song.flac",depth=24),
            offer("Artist_Album_02_Song.wav",31_752_044,format="wav",speed=256_000),
            offer("02 - Song.flac",folder="Shared/Unknown/Album (2024)",speed=1_000_000))
        val keys=listOf("peer-a","peer-b","peer-c","peer-d")
        assertNull(A0V2LosslessCohortAudit.evaluateNormalizedVariants(intent,offers).selectedIndex)
        val result=A0V2LosslessCohortAudit.evaluateQuarantinedVariants(intent,offers,keys)
        assertEquals(A0V2LosslessCohortAudit.Reason.COMPATIBLE_DECLARATIONS,result.reason)
        assertEquals(2,result.selectedIndex)
        assertFalse(result.authorizesTransfer)
        assertNull(A0V2LosslessCohortAudit.evaluateQuarantinedVariants(intent,offers,
            listOf("same","same","same","peer-d")).selectedIndex)
    }
    @Test fun quarantineCannotDiscardConflictOrTechnicalOutlier() {
        val first=listOf(offer("02 - Song.flac"),offer("0102 Song.flac",depth=24),
            offer("Artist_Album_02_Song.wav",31_752_044,format="wav"))
        val keys=listOf("a","b","c","d")
        for(other in listOf(offer("03 - Song.flac",folder="Shared/Unknown/Album"),
            offer("Other - Song.flac"),offer("02 - Song (Remix).flac"),
            offer("02 - Song.flac",folder="Shared/Unknown/Album",sampleRate=192_000),
            offer("Song.flac",folder="Shared/Unknown/Album"))) {
            assertNull(other.candidate.claim.filename,A0V2LosslessCohortAudit
                .evaluateQuarantinedVariants(intent,first+other,keys).selectedIndex)
        }
    }

    @Test fun standardRateCohortKeepsHighRateLabelInIdentityChecks() {
        val offers=listOf(offer("02 - Song.flac"),offer("0102 Song.flac",depth=24),
            offer("Artist_Album_02_Song.flac",size=22_000_000,speed=256_000),
            offer("02 Song.flac",depth=24,sampleRate=192_000,speed=1_000_000),
            offer("02 - Song.flac",folder="Shared/Unknown/Album (2024)"))
        val keys=listOf("a","b","c","d","e")
        assertNull(A0V2LosslessCohortAudit.evaluateQuarantinedVariants(intent,offers,keys).selectedIndex)
        val result=A0V2LosslessCohortAudit.evaluateStandardRateCohort(intent,offers,keys)
        assertEquals(A0V2LosslessCohortAudit.Reason.COMPATIBLE_DECLARATIONS,result.reason)
        assertEquals(2,result.selectedIndex)
        assertFalse(result.authorizesTransfer)
        assertNull(A0V2LosslessCohortAudit.evaluateStandardRateCohort(intent,offers,
            listOf("same","same","same","d","e")).selectedIndex)
    }
    @Test fun standardRateCohortDoesNotDiscardCompetingRateOrIdentityClaims() {
        val first=listOf(offer("02 - Song.flac"),offer("0102 Song.flac",depth=24),
            offer("Artist_Album_02_Song.flac",size=22_000_000))
        for(other in listOf(offer("03 - Song.flac",depth=24,sampleRate=192_000),
            offer("Other - Song.flac",depth=24,sampleRate=192_000),
            offer("02 - Song.flac",folder="Shared/Unknown/Album",depth=24,sampleRate=192_000),
            offer("Song.flac",depth=24,sampleRate=192_000),
            offer("02 - Song.flac",depth=24,sampleRate=48_000),
            offer("02 - Song.flac",depth=24,sampleRate=192_000,duration=181))) {
            assertNull(other.candidate.claim.filename,A0V2LosslessCohortAudit
                .evaluateStandardRateCohort(intent,first+other,listOf("a","b","c","d")).selectedIndex)
        }
        val high=offer("02 Song.flac",depth=24,sampleRate=192_000)
        assertNull(A0V2LosslessCohortAudit.evaluateStandardRateCohort(intent,
            first+listOf(high,high),listOf("a","b","c","d","e")).selectedIndex)
        val custom=A0CanonicalAcquisitionIntent.manual("Song",listOf("Artist"),"Album",
            expectedDurationSeconds=180,quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
                preset=A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
                allowedCodecs=setOf(A0CanonicalAcquisitionIntent.Codec.FLAC),strict=true))
        assertNull(A0V2LosslessCohortAudit.evaluateStandardRateCohort(custom,
            first+high,listOf("a","b","c","d")).selectedIndex)
    }
}
