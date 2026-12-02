package com.music.aria.acquisition.a0

import com.music.aria.data.settings.DownloadQualityProfile
import com.music.aria.download.SoulseekBatchPlan
import java.io.File
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

/**
 * The future Android worker can supply real I/O, but NEVER a policy bypass.
 * The orchestrator must be safe even if a transport fails or races logout.
 */
class A0AutoAcquisitionExecutorTest {
    private val target=SoulseekBatchPlan.Entry(
        "magnetic","ILLIT - Magnetic","SUPER REAL ME",161)
    private val quality=A0SoulseekQualityProfiles.snapshot(DownloadQualityProfile.HIGH_QUALITY)
    private val bytes=6_440_000L
    private fun choices(peer:String,sizeBytes:Long=bytes):List<A0ObservedCandidateHandoff.Choice> {
        val handoff=A0ObservedCandidateHandoff(Socket(),"local",177,true,
            searchPhrase=target.query,requestedAlbum=target.album,
            expectedDurationSeconds=161,qualityProfile=quality,
            collectReleaseShadow=true)
        handoff.offerParsed(A0SoulseekSearchResponse(
            peer,177,listOf(A0SoulseekSearchFile(
                "Shared\\ILLIT\\SUPER REAL ME\\ILLIT - Magnetic.mp3",sizeBytes,
                "mp3",mapOf(0 to 320,1 to 161))),
            emptyList(),true,128000,0),peer)
        return handoff.releaseShadowChoices()
    }
    private val decoded=A0AutoPostTransferTechnicalGate.Decoded(
        codec=A0CanonicalAcquisitionIntent.Codec.MP3,
        extension="mp3",durationMillis=161_000L,
        bitrateKbps=320,sampleRateHz=44100,bitDepth=null,completed=true)
    private class FakePort:A0AutoAcquisitionExecutor.Port {
        var fetches=0
        val fetchedPeers=mutableListOf<String>()
        var publishes=0
        var cleanups=0
        var finishes=0
        var inspections=0
        var failCount=0
        var afterFetch:(()->Unit)?=null
        var duringFetch:((()->Boolean)->Unit)?=null
        var afterInspect:(()->Unit)?=null
        var decoded:A0AutoPostTransferTechnicalGate.Decoded?=null
        var canonicalState=A0AutoAcquisitionExecutor.CanonicalPreflight.READY
        var publicationSucceeds=true
        var publicationUncertain=false
        var publicationCanonicalRejected=false
        var throwCanonicalAtFetch=false
        override fun canonicalPreflight()=canonicalState
        val diagnosticStages=mutableListOf<Pair<
            A0AutoAcquisitionExecutor.DiagnosticStage,Enum<*>?>>()
        val outcomes=mutableListOf<Triple<
            A0AutoAcquisitionExecutor.Status,
            A0AutoAcquisitionExecutor.Reason?,Int>>()
        override fun diagnostic(
            stage:A0AutoAcquisitionExecutor.DiagnosticStage,
            reason:Enum<*>?,
        ) {
            diagnosticStages.add(stage to reason)
        }
        override fun diagnosticOutcome(
            status:A0AutoAcquisitionExecutor.Status,
            reason:A0AutoAcquisitionExecutor.Reason?,
            attempts:Int,
        ) { outcomes.add(Triple(status,reason,attempts)) }
        override fun fetch(
            candidate:A0ObservedCandidateHandoff.Choice,
            isCancelled:()->Boolean,
        ):A0AutoAcquisitionExecutor.FetchResult {
            fetches++
            fetchedPeers.add(candidate.peerUsername)
            if(throwCanonicalAtFetch)throw A0AutoAcquisitionExecutor.CanonicalPreflightRejected(
                A0AutoAcquisitionExecutor.CanonicalPreflight.STALE_TARGET)
            if(fetches<=failCount)return A0AutoAcquisitionExecutor.FetchResult.RetryableConnectionFailure
            afterFetch?.invoke()
            duringFetch?.invoke(isCancelled)
            val scratch=File.createTempFile("a0-auto-test-", ".observed")
            java.io.RandomAccessFile(scratch,"rw").use { it.setLength(6_440_000L) }
            return A0AutoAcquisitionExecutor.FetchResult.Received(
                A0VerifiedByteStager.Receipt(scratch,
                    6_440_000L,"a".repeat(64),"ID3_HEADER_ONLY"))
        }
        override fun inspect(
            receipt:A0VerifiedByteStager.Receipt,
            expectedExtension:String,
            isCancelled:()->Boolean,
        ):A0AutoPostTransferTechnicalGate.Decoded? {
            inspections++
            afterInspect?.invoke()
            return decoded
        }
        override fun publish(
            receipt:A0VerifiedByteStager.Receipt,
            safeName:String,
            isCancelled:()->Boolean,
        ):A0AutoAcquisitionExecutor.PublishResult {
            publishes++
            return when {
                publicationCanonicalRejected -> A0AutoAcquisitionExecutor.PublishResult.CANONICAL_REJECTED
                publicationUncertain -> A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN
                publicationSucceeds -> A0AutoAcquisitionExecutor.PublishResult.DURABLE
                else -> A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK
            }
        }
        override fun cleanup(receipt:A0VerifiedByteStager.Receipt) {
            cleanups++
            assertTrue("Each temporary receipt must be discarded",receipt.file.delete())
        }
        override fun finish() { finishes++ }
    }

    @Test fun terminalDiagnosticAccountsForExhaustedRetriesWithoutPeerData() {
        val port=FakePort().apply { failCount=3 }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,(1..3).flatMap { choices("sensitive-peer-$it") },quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,result.status)
        assertEquals(A0AutoAcquisitionExecutor.Reason.EXHAUSTED_PEERS,result.reason)
        assertEquals(3,result.attempts)
        assertEquals(listOf(Triple(result.status,result.reason,3)),port.outcomes)
        assertFalse(port.outcomes.toString().contains("sensitive-peer"))
    }

    @Test fun terminalDiagnosticReportsDurableResultExactlyOnce() {
        val port=FakePort().apply { decoded=this@A0AutoAcquisitionExecutorTest.decoded }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("secret-peer"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.PUBLISHED,result.status)
        assertEquals(listOf(Triple(result.status,result.reason,1)),port.outcomes)
    }

    @Test fun defaultOffOrMissingUserTapNeverRequestsPeerBytes() {
        val port=FakePort().apply {decoded=this@A0AutoAcquisitionExecutorTest.decoded}
        val engine=A0AutoAcquisitionExecutor(port)
        val candidates=choices("p1")
        val disabled=engine.run(target,candidates,quality,
            userRequested=true,optedIn=false,stillAuthorized={true})
        val untapped=engine.run(target,candidates,quality,
            userRequested=false,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,disabled.status)
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,untapped.status)
        assertEquals(0,port.fetches)
        assertEquals(0,port.publishes)
    }

    @Test fun goodSingleCandidateFlowsThroughDecodedGateThenPublicationAndCleanup() {
        val port=FakePort().apply {decoded=this@A0AutoAcquisitionExecutorTest.decoded}
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("p1"),quality,userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.PUBLISHED,result.status)
        assertEquals(1,result.attempts)
        assertEquals(1,port.inspections)
        assertEquals(1,port.publishes)
        assertEquals(1,port.cleanups)
        assertEquals(1,port.finishes)
        assertFalse(result.toString().contains("ILLIT"))
    }

    @Test fun transportConnectionFailuresRetryOnlyThreeEquivalentPeersInSeries() {
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
            failCount=2
        }
        val observed=(1..3).flatMap { choices("p$it") }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,observed,quality,userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.PUBLISHED,result.status)
        assertEquals(3,result.attempts)
        assertEquals(3,port.fetches)
        assertEquals(1,port.publishes)
        assertEquals(1,port.cleanups)
    }

    @Test fun corruptDecodedAudioStopsWithoutPublishingOrTryingOtherPeers() {
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded.copy(durationMillis=194_000L)
        }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("p1")+choices("p2"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,result.status)
        assertEquals(A0AutoAcquisitionExecutor.Reason.TECHNICAL_REJECTION,result.reason)
        assertEquals(1,port.fetches)
        assertEquals(0,port.publishes)
        assertEquals(1,port.cleanups)
        assertTrue(port.diagnosticStages.contains(
            A0AutoAcquisitionExecutor.DiagnosticStage.POST_TRANSFER_GATE to
                A0AutoPostTransferTechnicalGate.Reason.DURATION_MISMATCH))
        assertFalse(port.diagnosticStages.toString().contains("ILLIT"))
    }

    @Test fun accountRevocationAfterTransportPreventsPublicationButCleansScratch() {
        var allowed=true
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
            afterFetch={allowed=false}
        }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("p1"),quality,
            userRequested=true,optedIn=true,stillAuthorized={allowed})
        assertEquals(A0AutoAcquisitionExecutor.Status.CANCELLED,result.status)
        assertEquals(0,port.publishes)
        assertEquals(1,port.cleanups)
        assertEquals(1,port.finishes)
    }

    @Test fun exactScoreTieTransfersOnlyFirstSourceAndStillRequiresTechnicalGate() {
        for((candidates,firstPeer) in listOf(
            (choices("one")+choices("two",bytes+1024L)) to "one",
            (choices("two",bytes+1024L)+choices("one")) to "two"
        )) {
            val port=FakePort().apply {
                decoded=this@A0AutoAcquisitionExecutorTest.decoded
            }
            val result=A0AutoAcquisitionExecutor(port).run(
                target,candidates,quality,userRequested=true,optedIn=true,
                stillAuthorized={true})
            assertEquals(A0AutoAcquisitionExecutor.Status.PUBLISHED,result.status)
            assertEquals(listOf(firstPeer),port.fetchedPeers)
            assertEquals(1,port.inspections)
            assertEquals(1,port.publishes)
            assertEquals(1,port.cleanups)
        }
    }

    @Test fun preAcceptFailureMayUseNextExactScoreButNeverReusesTechnicalRejection() {
        val two=choices("first")+choices("second",bytes+1024L)
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
            failCount=1
        }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,two,quality,userRequested=true,optedIn=true,
            stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.PUBLISHED,result.status)
        assertEquals(listOf("first","second"),port.fetchedPeers)
        assertEquals(1,port.inspections)
        assertEquals(1,port.publishes)
        assertEquals(2,result.attempts)

        val invalid=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded.copy(
                durationMillis=194_000L)
        }
        val rejected=A0AutoAcquisitionExecutor(invalid).run(
            target,two,quality,userRequested=true,optedIn=true,
            stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,rejected.status)
        assertEquals(listOf("first"),invalid.fetchedPeers)
        assertEquals(0,invalid.publishes)
    }

    @Test fun retryablePreAcceptanceFailureReportsOnlyTheFailedPeerInMemory() {
        val port=FakePort().apply { failCount=1; decoded=this@A0AutoAcquisitionExecutorTest.decoded }
        val success=A0AutoAcquisitionExecutor(port).run(
            target,choices("weak")+choices("strong"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.PUBLISHED,success.status)
        assertEquals(setOf("weak"),success.preAcceptFailedPeers)
        assertEquals(listOf("weak","strong"),port.fetchedPeers)
        assertFalse(success.toString().contains("weak"))
        val single=FakePort().apply { failCount=10 }
        val failure=A0AutoAcquisitionExecutor(single).run(
            target,choices("weak"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,failure.status)
        assertEquals(setOf("weak"),failure.preAcceptFailedPeers)
    }

    @Test fun ambiguousVersionsAndDisabledSourceReturnToManualWithoutIOMutation() {
        val port=FakePort()
        val ambiguous=choices("p1")+choices("p2")
        // Even excellent peer claims cannot bypass the explicit opt-in.
        val result=A0AutoAcquisitionExecutor(port).run(
            target,ambiguous,quality,userRequested=true,optedIn=false,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,result.status)
        assertEquals(0,port.fetches)
    }

    @Test fun uncertainDurableCommitIsReconciledNotRetried() {
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
            publicationUncertain=true
        }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("p1")+choices("p2"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.RECONCILE,result.status)
        assertEquals(A0AutoAcquisitionExecutor.Reason.PUBLICATION_UNCERTAIN,result.reason)
        assertEquals(1,result.attempts)
        assertEquals(1,port.fetches)
        assertEquals(1,port.cleanups)
        assertEquals(1,port.publishes)
    }

    @Test fun legacySlotIsExplicitlyMarkedUnverifiedWithoutChangingV1Behavior() {
        val port=FakePort().apply {
            canonicalState=A0AutoAcquisitionExecutor.CanonicalPreflight.LEGACY_UNVERIFIED
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
        }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("p1"),quality,userRequested=true,optedIn=true,
            stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.PUBLISHED,result.status)
        assertEquals(1,port.fetches)
        assertEquals(1,port.publishes)
        assertTrue(port.diagnosticStages.any {
            it.first==A0AutoAcquisitionExecutor.DiagnosticStage.CANONICAL_PREFLIGHT &&
                it.second==A0AutoAcquisitionExecutor.CanonicalPreflight.LEGACY_UNVERIFIED
        })
    }

    @Test fun staleOrUnavailableCatalogBeforeTransferFailsClosedWithoutPeerBytes() {
        for(state in listOf(
            A0AutoAcquisitionExecutor.CanonicalPreflight.STALE_TARGET,
            A0AutoAcquisitionExecutor.CanonicalPreflight.LOCAL_ASSET_CLAIM,
            A0AutoAcquisitionExecutor.CanonicalPreflight.UNAVAILABLE,
        )) {
            val port=FakePort().apply {
                canonicalState=state
                decoded=this@A0AutoAcquisitionExecutorTest.decoded
            }
            val result=A0AutoAcquisitionExecutor(port).run(
                target,choices("p1"),quality,userRequested=true,optedIn=true,
                stillAuthorized={true})
            assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,result.status)
            assertEquals(when(state) {
                A0AutoAcquisitionExecutor.CanonicalPreflight.STALE_TARGET ->
                    A0AutoAcquisitionExecutor.Reason.CANONICAL_TARGET_STALE
                A0AutoAcquisitionExecutor.CanonicalPreflight.LOCAL_ASSET_CLAIM ->
                    A0AutoAcquisitionExecutor.Reason.LOCAL_ASSET_CLAIM
                else -> A0AutoAcquisitionExecutor.Reason.CANONICAL_LIBRARY_UNAVAILABLE
            },result.reason)
            assertEquals(0,result.attempts)
            assertEquals(0,port.fetches)
            assertEquals(0,port.inspections)
            assertEquals(0,port.publishes)
            assertEquals(0,port.cleanups)
            assertEquals(1,port.finishes)
        }
    }

    @Test fun requestRevocationObservedDuringFetchCannotBeReversedBeforeReceiptHandling() {
        var authorized=true
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
            duringFetch={isCancelled ->
                authorized=false
                assertTrue(isCancelled())
                authorized=true
                assertTrue(isCancelled())
            }
        }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("p1")+choices("p2"),quality,
            userRequested=true,optedIn=true,stillAuthorized={authorized})
        assertEquals(A0AutoAcquisitionExecutor.Status.CANCELLED,result.status)
        assertEquals(A0AutoAcquisitionExecutor.Reason.REVOKED_OR_CANCELLED,result.reason)
        assertEquals(1,port.fetches)
        assertEquals(0,port.inspections)
        assertEquals(0,port.publishes)
        assertEquals(1,port.cleanups)
        assertEquals(1,port.finishes)
    }

    @Test fun catalogRaceAtTransportEntryIsNotMisreportedAsNetworkFailure() {
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
            throwCanonicalAtFetch=true
        }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("p1")+choices("p2"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,result.status)
        assertEquals(A0AutoAcquisitionExecutor.Reason.CANONICAL_TARGET_STALE,result.reason)
        assertEquals(1,result.attempts)
        assertEquals(1,port.fetches)
        assertEquals(0,port.inspections)
        assertEquals(0,port.publishes)
        assertEquals(0,port.cleanups)
        assertEquals(1,port.finishes)
    }

    @Test fun catalogChangedAfterReceiptDiscardsBytesBeforeNativeInspection() {
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
            afterFetch={canonicalState=A0AutoAcquisitionExecutor.CanonicalPreflight.STALE_TARGET}
        }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("p1")+choices("p2"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,result.status)
        assertEquals(A0AutoAcquisitionExecutor.Reason.CANONICAL_TARGET_STALE,result.reason)
        assertEquals(1,result.attempts)
        assertEquals(1,port.fetches)
        assertEquals(0,port.inspections)
        assertEquals(0,port.publishes)
        assertEquals(1,port.cleanups)
        assertEquals(1,port.finishes)
    }

    @Test fun catalogChangedDuringInspectionBlocksPublicationAndCleansReceipt() {
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
            afterInspect={canonicalState=A0AutoAcquisitionExecutor.CanonicalPreflight.LOCAL_ASSET_CLAIM}
        }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("p1")+choices("p2"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,result.status)
        assertEquals(A0AutoAcquisitionExecutor.Reason.LOCAL_ASSET_CLAIM,result.reason)
        assertEquals(1,port.fetches)
        assertEquals(1,port.inspections)
        assertEquals(0,port.publishes)
        assertEquals(1,port.cleanups)
    }

    @Test fun canonicalRejectAtPublicationBoundaryMapsToManualNotSuccess() {
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
            publicationCanonicalRejected=true
        }
        val result=A0AutoAcquisitionExecutor(port).run(
            target,choices("p1")+choices("p2"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,result.status)
        assertEquals(A0AutoAcquisitionExecutor.Reason.CANONICAL_REVALIDATION_FAILED,result.reason)
        assertEquals(1,port.fetches)
        assertEquals(1,port.inspections)
        assertEquals(1,port.publishes)
        assertEquals(1,port.cleanups)
    }

    @Test fun cancelledBeforeStartNeverTouchesPeerAndInvalidPublicationNeverRetries() {
        val port=FakePort().apply {
            decoded=this@A0AutoAcquisitionExecutorTest.decoded
            publicationSucceeds=false
        }
        val executor=A0AutoAcquisitionExecutor(port)
        val cancelled=executor.run(target,choices("p1"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true},isCancelled={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.CANCELLED,cancelled.status)
        assertEquals(0,port.fetches)
        val failure=executor.run(target,choices("p1"),quality,
            userRequested=true,optedIn=true,stillAuthorized={true})
        assertEquals(A0AutoAcquisitionExecutor.Status.MANUAL_REVIEW,failure.status)
        assertEquals(A0AutoAcquisitionExecutor.Reason.PUBLICATION_FAILURE,failure.reason)
        assertEquals(1,port.fetches)
        assertEquals(1,port.cleanups)
    }
}
