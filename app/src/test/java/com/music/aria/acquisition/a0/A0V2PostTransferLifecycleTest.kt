package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test

class A0V2PostTransferLifecycleTest {
    private val quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
        preset=A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
        allowedCodecs=setOf(A0CanonicalAcquisitionIntent.Codec.FLAC),
        minSampleRateHz=32_000,minBitDepth=12,strict=true)
    private val intent=A0CanonicalAcquisitionIntent.manual("Song",listOf("Artist"),"Album",
        expectedDurationSeconds=180,quality=quality)
    private val tags=A0V2ReceivedIdentityGate.Tags("Song","Artist","Album")
    private val decoded=A0AutoPostTransferTechnicalGate.Decoded(
        A0CanonicalAcquisitionIntent.Codec.FLAC,"flac",180_000L,500,32_000,12,true)
    private val bytes=11_250_000L
    private fun assess(actual:Long=bytes,
        audio:A0AutoPostTransferTechnicalGate.Decoded?=decoded,
        metadata:A0V2ReceivedIdentityGate.Tags?=tags)=
        A0V2PostTransferGate.assess(intent,"flac",bytes,actual,audio,metadata)
    private fun machine():A0V2AttemptLifecycle {
        val identity=A0V2SelectionPolicy.IdentityEvidence(
            A0V2SelectionPolicy.Signal.SUPPORTED,A0V2SelectionPolicy.Signal.SUPPORTED,
            A0V2SelectionPolicy.Signal.UNKNOWN,A0V2SelectionPolicy.Signal.SUPPORTED)
        val offer=A0V2SelectionPolicy.Candidate(A0CandidateClaimClusters.Claim(
            "Artist - Song.flac","flac",bytes,500,180,32_000,12),identity,
            A0PeerAvailability.assess(true,false,0,128_000))
        return A0V2AttemptLifecycle.preview(intent,List(3) { offer },listOf("a","b","c"))
    }
    @Test fun v2UsesRequestedProfileWithoutChangingV1() {
        assertEquals(A0AutoPostTransferTechnicalGate.Status.REVIEW,
            A0AutoPostTransferTechnicalGate.assess(quality,"flac",180,bytes,bytes,decoded).status)
        val result=assess()
        assertEquals(A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE,result.status)
        assertFalse(result.authorizesPublication)
        assertEquals(A0V2PostTransferGate.Status.REJECT,assess(audio=decoded.copy(bitDepth=8)).status)
        assertEquals(A0V2PostTransferGate.Status.INCONCLUSIVE,assess(audio=decoded.copy(bitDepth=null)).status)
        assertEquals(A0V2PostTransferGate.Status.REJECT,assess(actual=bytes-1).status)
        assertEquals(A0V2PostTransferGate.Status.REJECT,assess(metadata=
            A0V2ReceivedIdentityGate.Tags("Other","Artist","Album")).status)
        assertEquals(A0V2PostTransferGate.Status.INCONCLUSIVE,assess(metadata=null).status)
    }
    @Test fun selectedEncodeMustMatchLocalObservationEvenWhenProfileAllowsBoth() {
        val selected=A0CandidateClaimClusters.Claim(
            "Artist - Song.flac","flac",bytes,500,180,32_000,12)
        fun bound(audio:A0AutoPostTransferTechnicalGate.Decoded?)=
            A0V2PostTransferGate.assess(intent,"flac",bytes,bytes,audio,tags,selectedClaim=selected)
        assertEquals(A0V2PostTransferGate.ClaimStatus.CONSISTENT,bound(decoded).claim.status)
        for((audio,reason) in listOf(
            decoded.copy(sampleRateHz=44_100) to A0V2PostTransferGate.ClaimReason.SAMPLE_RATE,
            decoded.copy(bitDepth=16) to A0V2PostTransferGate.ClaimReason.BIT_DEPTH,
            decoded.copy(durationMillis=183_000) to A0V2PostTransferGate.ClaimReason.DURATION)) {
            val result=bound(audio)
            assertEquals(A0AutoPostTransferTechnicalGate.Status.TECHNICALLY_PLAUSIBLE,result.technical.status)
            assertEquals(A0V2PostTransferGate.Status.REJECT,result.status)
            assertTrue(reason in result.claim.reasons)
        }
        assertEquals(A0V2PostTransferGate.Status.INCONCLUSIVE,
            bound(decoded.copy(sampleRateHz=null)).status)
        assertEquals(A0V2PostTransferGate.ClaimStatus.NOT_BOUND,assess().claim.status)
        val flow=machine()
        val attempt=checkNotNull(flow.begin())
        assertTrue(flow.accepted(attempt))
        assertTrue(flow.received(attempt))
        assertTrue(flow.validate(attempt,bytes,bytes,decoded.copy(bitDepth=16),tags))
        assertEquals(A0V2AttemptLifecycle.State.REJECTED,flow.state)
        assertFalse(flow.beginPublication(attempt))
        assertNull(flow.begin())
    }
    @Test fun onlyExplicitPreacceptanceFailureCanAdvance() {
        val flow=machine()
        val first=flow.begin()!!
        assertNull(flow.begin())
        assertTrue(flow.preAcceptanceFailure(first))
        val second=flow.begin()!!
        assertFalse(flow.preAcceptanceFailure(first))
        assertTrue(flow.accepted(second))
        assertFalse(flow.preAcceptanceFailure(second))
        assertTrue(flow.received(second))
        assertTrue(flow.validate(second,bytes,bytes,decoded,null))
        assertEquals(A0V2AttemptLifecycle.State.INCONCLUSIVE,flow.state)
        assertNull(flow.begin())
        assertEquals(2,flow.attemptsStarted)
        assertFalse(flow.authorizesTransfer)
    }
    @Test fun staleWorkerCannotStopAnotherAttempt() {
        val flow=machine()
        val first=checkNotNull(flow.begin())
        assertTrue(flow.preAcceptanceFailure(first))
        val second=checkNotNull(flow.begin())
        assertFalse(flow.stopIfCurrent(first))
        assertEquals(A0V2AttemptLifecycle.State.CONNECTING,flow.state)
        assertTrue(flow.stopIfCurrent(second))
        assertEquals(A0V2AttemptLifecycle.State.STOPPED,flow.state)
        assertNull(flow.begin())
    }

    @Test fun uncertainPublicationAndCancellationNeverRetry() {
        for(outcome in A0AutoAcquisitionExecutor.PublishResult.values()) {
            val flow=machine()
            val attempt=flow.begin()!!
            assertFalse(flow.publicationOutcome(attempt,outcome))
            assertTrue(flow.accepted(attempt))
            assertTrue(flow.received(attempt))
            assertTrue(flow.validate(attempt,bytes,bytes,decoded,tags))
            assertFalse(flow.publicationOutcome(attempt,outcome))
            assertTrue(flow.beginPublication(attempt))
            assertTrue(flow.publicationOutcome(attempt,outcome))
            assertNull(flow.begin())
            assertFalse(flow.preAcceptanceFailure(attempt))
            if(outcome==A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN)
                assertEquals(A0V2AttemptLifecycle.State.RECONCILE,flow.state)
        }
        val flow=machine()
        val attempt=flow.begin()!!
        flow.accepted(attempt)
        flow.received(attempt)
        flow.validate(attempt,bytes,bytes,decoded,tags)
        flow.stop()
        assertEquals(A0V2AttemptLifecycle.State.STOPPED,flow.state)
        assertNull(flow.begin())
    }
    @Test fun wrongReceiptSizeAndInterruptedPublicationFailClosed() {
        val mismatch=machine()
        val wrong=mismatch.begin()!!
        mismatch.accepted(wrong)
        mismatch.received(wrong)
        assertTrue(mismatch.validate(wrong,bytes-1,bytes-1,decoded,tags))
        assertEquals(A0V2AttemptLifecycle.State.REJECTED,mismatch.state)
        assertNull(mismatch.begin())
        val flow=machine()
        val attempt=flow.begin()!!
        flow.accepted(attempt)
        flow.received(attempt)
        flow.validate(attempt,bytes,bytes,decoded,tags)
        assertTrue(flow.beginPublication(attempt))
        flow.stop()
        assertEquals(A0V2AttemptLifecycle.State.RECONCILE,flow.state)
        assertNull(flow.begin())
    }
}
