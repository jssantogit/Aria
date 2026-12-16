package com.music.aria.acquisition.a0

import com.music.aria.data.settings.DownloadQuality
import com.music.aria.data.settings.DownloadQualityProfile
import com.music.aria.data.settings.DownloadCustomOptions
import org.junit.Assert.*
import org.junit.Test

class A0UnifiedDownloadQualityTest {
    @Test fun migratedDownloadsKeepOneCanonicalPreference() {
        assertEquals(DownloadQualityProfile.LOSSLESS,
            DownloadQualityProfile.fromLegacy(DownloadQuality.LOSSLESS))
        assertEquals(DownloadQualityProfile.HIGH_QUALITY,
            DownloadQualityProfile.fromLegacy(DownloadQuality.HIGH))
    }

    @Test fun highQualityRejectsFlacAndAcceptsOnlyAdvertised320KbpsMp3() {
        val profile=A0SoulseekQualityProfiles.snapshot(DownloadQualityProfile.HIGH_QUALITY)
        val supported=setOf(A0CanonicalAcquisitionIntent.Codec.MP3,
            A0CanonicalAcquisitionIntent.Codec.FLAC,A0CanonicalAcquisitionIntent.Codec.PCM_WAV)
        fun assess(codec:A0CanonicalAcquisitionIntent.Codec,ext:String,kbps:Int?) =
            A0DownloadQualityPolicy.evaluate(profile,
                A0DownloadQualityPolicy.Offer(codec,ext,kbps),supported).status
        assertEquals(A0DownloadQualityPolicy.Status.INCOMPATIBLE,
            assess(A0CanonicalAcquisitionIntent.Codec.FLAC,"flac",null))
        assertEquals(A0DownloadQualityPolicy.Status.INCOMPATIBLE,
            assess(A0CanonicalAcquisitionIntent.Codec.MP3,"mp3",256))
        assertEquals(A0DownloadQualityPolicy.Status.COMPATIBLE_CLAIM_UNVERIFIED,
            assess(A0CanonicalAcquisitionIntent.Codec.MP3,"mp3",320))
        val high=A0DownloadQualityPolicy.evaluate(profile,
            A0DownloadQualityPolicy.Offer(A0CanonicalAcquisitionIntent.Codec.AAC_ADTS,"aac",256),
            supported + A0CanonicalAcquisitionIntent.Codec.AAC_ADTS)
        assertEquals(A0DownloadQualityPolicy.Status.COMPATIBLE_CLAIM_UNVERIFIED,high.status)
    }

    @Test fun customCodecAndBitrateAreRealTypedConstraints() {
        val profile=A0SoulseekQualityProfiles.snapshot(DownloadQualityProfile.CUSTOM,
            DownloadCustomOptions(format="mp3",bitrateKbps=320,
                sampleRateHz=null,bitDepth=null))
        assertEquals(A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,profile.preset)
        assertEquals(setOf(A0CanonicalAcquisitionIntent.Codec.MP3),profile.allowedCodecs)
        assertEquals(320,profile.minBitrateKbps)
    }

    @Test fun losslessProfileDoesNotClassifyAacAsLossless() {
        val profile=A0SoulseekQualityProfiles.snapshot(DownloadQualityProfile.LOSSLESS)
        val result=A0DownloadQualityPolicy.evaluate(profile,
            A0DownloadQualityPolicy.Offer(null,"m4a",256),
            setOf(A0CanonicalAcquisitionIntent.Codec.MP3,
                A0CanonicalAcquisitionIntent.Codec.FLAC,
                A0CanonicalAcquisitionIntent.Codec.PCM_WAV))
        assertNotEquals(A0DownloadQualityPolicy.Status.COMPATIBLE_CLAIM_UNVERIFIED,result.status)
    }
    @Test fun customFrequencyLabelRetains44100HzWithoutRoundingTo44KHz() {
        val options=DownloadCustomOptions(
            format="flac",bitrateKbps=null,sampleRateHz=44_100,bitDepth=24)
        assertEquals("FLAC · 44,1 kHz · 24 bits",options.description)
        assertFalse(options.description.contains("44 kHz"))
    }

    @Test fun stalePcmDepthMustNotInvalidateCustomAacBitrate() {
        val options=DownloadCustomOptions(
            format="aac",bitrateKbps=256,sampleRateHz=96_000,bitDepth=24)
        val snapshot=A0SoulseekQualityProfiles.snapshot(DownloadQualityProfile.CUSTOM,options)
        assertNull(snapshot.minBitDepth)
        assertNull(snapshot.minSampleRateHz)
        val result=A0DownloadQualityPolicy.evaluate(snapshot,
            A0DownloadQualityPolicy.Offer(
                A0CanonicalAcquisitionIntent.Codec.AAC_ADTS,"aac",256),
            setOf(A0CanonicalAcquisitionIntent.Codec.AAC_ADTS))
        assertEquals(A0DownloadQualityPolicy.Status.COMPATIBLE_CLAIM_UNVERIFIED,
            result.status)
    }

    @Test fun customPickerUsesOnlySupportedFormatsAndResetsIncompatibleConstraints() {
        for (format in DownloadCustomOptions.supportedFormats) {
            val options = DownloadCustomOptions.forFormat(format)
            assertTrue(options.isCurrentlySupportedForSoulseek)
            val profile = A0SoulseekQualityProfiles.snapshot(DownloadQualityProfile.CUSTOM, options)
            assertEquals(1, profile.allowedCodecs.size)
            assertEquals(A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM, profile.preset)
            if (format in setOf("flac", "wav")) {
                assertNull(options.bitrateKbps)
                assertTrue(DownloadCustomOptions.bitratesFor(format).isEmpty())
            } else {
                assertTrue(options.bitrateKbps?.let { it in DownloadCustomOptions.bitratesFor(format) } == true)
                assertNull(options.sampleRateHz)
                assertNull(options.bitDepth)
            }
        }
        assertFalse("m4a" in DownloadCustomOptions.supportedFormats)
    }

    @Test fun qualityRejectionIsDistinctFromNoIdentityOrAnAmbiguousEdition() {
        fun decision(reason: A0AutoCandidateSelectionPolicy.Reason, eligible: Int, qualityRejected: Int) =
            A0AutoCandidateSelectionPolicy.Decision(
                A0AutoCandidateSelectionPolicy.Status.MANUAL_REVIEW, reason,
                emptyList(), 10, eligible,
                A0AutoCandidateSelectionPolicy.Funnel(qualityRejected = qualityRejected),
            )
        assertTrue(decision(A0AutoCandidateSelectionPolicy.Reason.NO_STRONG_CANDIDATE, 0, 3)
            .blockedByRequestedQuality)
        assertFalse(decision(A0AutoCandidateSelectionPolicy.Reason.NO_STRONG_CANDIDATE, 0, 0)
            .blockedByRequestedQuality)
        assertFalse(decision(A0AutoCandidateSelectionPolicy.Reason.AMBIGUOUS_EDITION, 2, 3)
            .blockedByRequestedQuality)
    }
}
