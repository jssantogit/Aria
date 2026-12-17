package com.music.aria.acquisition.offline

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.aria.acquisition.a0.A0AndroidAudioTechnicalProbe
import com.music.aria.acquisition.a0.A0CandidateClaimClusters
import com.music.aria.acquisition.a0.A0PeerAvailability
import com.music.aria.acquisition.a0.A0V2AttemptLifecycle
import com.music.aria.acquisition.a0.A0V2BoundedLocalWorker
import com.music.aria.acquisition.a0.A0V2PrivateReceiptOwner
import com.music.aria.acquisition.a0.A0V2OwnedLocalSession
import com.music.aria.acquisition.a0.A0V2SelectionPolicy
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader
import com.music.aria.acquisition.a0.A0V2AndroidReceiptValidation
import com.music.aria.acquisition.a0.A0V2ReceiptIntegrity
import com.music.aria.acquisition.a0.A0V2AndroidReceivedTagProbe
import com.music.aria.acquisition.a0.A0V2PostTransferGate
import com.music.aria.acquisition.a0.A0V2ReceivedIdentityGate
import com.music.aria.acquisition.a0.A0VerifiedByteStager
import com.music.aria.acquisition.a0.A0AutoAcquisitionExecutor
import com.music.aria.download.A2LocalAudioPublisher
import com.music.aria.download.A3AcquisitionLedger
import com.music.aria.download.A3AcquisitionPublicationCoordinator
import com.music.aria.download.A3PublicationCommitFailure
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files

/**
 * Actual Android media readers over locally generated, rights-free tones.
 * No peer sessions, accounts, catalog network, or MediaStore publication.
 * These are metadata/technical controls, NOT an acoustic identity test.
 */
@RunWith(AndroidJUnit4::class)
class A0V2LocalReceiptInstrumentedTest {
    private val intent=A0CanonicalAcquisitionIntent.manual(
        "Fixture Song",listOf("Fixture Artist"),"Fixture Album",
        expectedDurationSeconds=20,
        quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
            preset=A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
            allowedCodecs=setOf(A0CanonicalAcquisitionIntent.Codec.MP3),
            minBitrateKbps=192,strict=true))

    private fun inspect(name:String,check:(A0VerifiedByteStager.Receipt,
        A0V2ReceivedIdentityGate.Tags?,A0V2PostTransferGate.Result)->Unit) {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val root=Files.createTempDirectory(instrument.targetContext.cacheDir.canonicalFile.toPath(),
            "v2-offline-").toRealPath().toFile()
        try {
            val bytes=instrument.context.assets.open("v2-receipts/"+name+".mp3").use {
                it.readBytes()
            }
            assertTrue(bytes.size in 44..2_000_000)
            val receipt=bytes.inputStream().use {
                A0VerifiedByteStager.stageObserved(it,root,bytes.size.toLong())
            }
            val decoded=A0AndroidAudioTechnicalProbe.inspect(receipt.file,"mp3")
            assertNotNull("Local technical probe failed for "+name,decoded)
            assertTrue(checkNotNull(decoded).completed)
            val tags=A0V2AndroidReceivedTagProbe.read(receipt)
            val result=A0V2PostTransferGate.assess(intent,"mp3",receipt.byteCount,
                receipt.file.length(),decoded,tags)
            assertFalse(result.authorizesPublication)
            val integrity=A0V2ReceiptIntegrity.inspect(receipt,root)
            assertEquals("Initial integrity: "+integrity.detail.name,
                A0V2ReceiptIntegrity.Status.MATCH,integrity.status)
            val bound=A0V2AndroidReceiptValidation.inspect(intent,"mp3",receipt,root)
            assertEquals("Bound integrity: before="+bound.before+" after="+bound.after,
                A0V2AndroidReceiptValidation.Status.OBSERVED,bound.status)
            assertEquals(A0V2ReceiptIntegrity.Status.MATCH,bound.before)
            assertEquals(A0V2ReceiptIntegrity.Status.MATCH,bound.after)
            assertEquals(result.status,bound.verdict?.status)
            assertFalse(bound.authorizesPublication)
            val expected=if(result.status==A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE)
                A0V2AndroidReceiptValidation.Recheck.MATCH
            else A0V2AndroidReceiptValidation.Recheck.NOT_COMPATIBLE
            assertEquals(expected,bound.recheckBeforePublication(receipt))
            assertEquals(A0V2AndroidReceiptValidation.Recheck.CANCELLED,
                bound.recheckBeforePublication(receipt){true})
            assertEquals(A0V2AndroidReceiptValidation.Recheck.CANCELLED,
                bound.recheckBeforePublication(receipt))
            check(receipt,tags,result)
        } finally {
            assertTrue("Private fixture cleanup failed",root.deleteRecursively())
        }
    }
    private fun localAttempt(receipt:A0VerifiedByteStager.Receipt,
        sampleRate:Int=44_100,byteCount:Long=receipt.byteCount,bind:Boolean=true):
        Pair<A0V2AttemptLifecycle,A0V2AttemptLifecycle.Attempt> {
        val offer=A0V2SelectionPolicy.Candidate(
            A0CandidateClaimClusters.Claim("Fixture Artist - Fixture Song.mp3","mp3",
                byteCount,320,20,sampleRate,null),
            A0V2SelectionPolicy.IdentityEvidence(A0V2SelectionPolicy.Signal.SUPPORTED,
                A0V2SelectionPolicy.Signal.SUPPORTED,A0V2SelectionPolicy.Signal.UNKNOWN,
                A0V2SelectionPolicy.Signal.SUPPORTED),
            A0PeerAvailability.assess(true,false,0,128_000))
        val flow=A0V2AttemptLifecycle.preview(intent,listOf(offer,offer),listOf("fixture-a","fixture-b"))
        val attempt=checkNotNull(flow.begin())
        assertTrue(flow.accepted(attempt))
        if(bind)assertTrue(flow.receivedLocal(attempt,receipt,checkNotNull(receipt.file.parentFile)))
        assertFalse(flow.authorizesTransfer)
        assertFalse(flow.authorizesPublication)
        return flow to attempt
    }

    @Test fun shadowLifecycleBindsReceiptAndCannotResurrectCancelledAttempt() {
        inspect("correct") { receipt,_,_ ->
            val root=checkNotNull(receipt.file.parentFile)
            val (flow,attempt)=localAttempt(receipt)
            assertFalse(flow.validateLocalReceipt(attempt,receipt.copy(),root))
            assertFalse(flow.validateLocalReceipt(attempt,receipt,checkNotNull(root.parentFile)))
            assertFalse(flow.validate(attempt,receipt.byteCount,receipt.byteCount,null,null))
            assertEquals(A0V2AttemptLifecycle.State.RECEIVED,flow.state)
            assertTrue(flow.validateLocalReceipt(attempt,receipt,root))
            assertEquals(A0V2AttemptLifecycle.State.VALIDATED,flow.state)
            assertFalse(flow.beginPublication(attempt))
            assertFalse(flow.previewLocalPublicationBoundary(attempt,receipt.copy()))
            assertEquals(A0V2AttemptLifecycle.State.VALIDATED,flow.state)
            assertTrue(flow.previewLocalPublicationBoundary(attempt,receipt))
            assertEquals(A0V2AttemptLifecycle.State.PUBLISHING,flow.state)
            assertFalse(flow.authorizesPublication)
            flow.stop()
            assertEquals(A0V2AttemptLifecycle.State.RECONCILE,flow.state)
            assertNull(flow.begin())

            val (wrongSize,wrongSizeAttempt)=localAttempt(receipt,byteCount=receipt.byteCount+1)
            assertTrue(wrongSize.validateLocalReceipt(wrongSizeAttempt,receipt,root) {
                error("A known byte-count conflict must not enter inspection")
            })
            assertEquals(A0V2AttemptLifecycle.State.REJECTED,wrongSize.state)
            assertFalse(wrongSize.previewLocalPublicationBoundary(wrongSizeAttempt,receipt))
            assertNull(wrongSize.begin())

            val (wrongRate,wrongRateAttempt)=localAttempt(receipt,sampleRate=48_000)
            assertTrue(wrongRate.validateLocalReceipt(wrongRateAttempt,receipt,root))
            assertEquals(A0V2AttemptLifecycle.State.REJECTED,wrongRate.state)
            assertFalse(wrongRate.previewLocalPublicationBoundary(wrongRateAttempt,receipt))
            assertNull(wrongRate.begin())

            val (cancelled,cancelledAttempt)=localAttempt(receipt)
            assertFalse(cancelled.validateLocalReceipt(cancelledAttempt,receipt,root) {
                cancelled.stop()
                false
            })
            assertEquals(A0V2AttemptLifecycle.State.STOPPED,cancelled.state)
            assertNull(cancelled.begin())

            val (recheck,recheckAttempt)=localAttempt(receipt)
            assertTrue(recheck.validateLocalReceipt(recheckAttempt,receipt,root))
            assertFalse(recheck.previewLocalPublicationBoundary(recheckAttempt,receipt) {
                recheck.stop()
                false
            })
            assertEquals(A0V2AttemptLifecycle.State.STOPPED,recheck.state)
            assertNull(recheck.begin())

            val (badCallback,badCallbackAttempt)=localAttempt(receipt)
            assertTrue(badCallback.validateLocalReceipt(badCallbackAttempt,receipt,root) {
                throw IllegalStateException("synthetic callback failure")
            })
            assertEquals(A0V2AttemptLifecycle.State.STOPPED,badCallback.state)
            assertNull(badCallback.begin())

            // Cancellation must be able to acquire the state monitor while
            // the actual inspection/recheck worker is inside its callback.
            for(rechecking in listOf(false,true)) {
                val (concurrent,concurrentAttempt)=localAttempt(receipt)
                if(rechecking)assertTrue(concurrent.validateLocalReceipt(concurrentAttempt,receipt,root))
                val entered=java.util.concurrent.CountDownLatch(1)
                val release=java.util.concurrent.CountDownLatch(1)
                val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
                try {
                    val cancellation={
                        entered.countDown()
                        check(release.await(10,java.util.concurrent.TimeUnit.SECONDS))
                        false
                    }
                    val work=pool.submit(java.util.concurrent.Callable {
                        if(rechecking)concurrent.previewLocalPublicationBoundary(
                            concurrentAttempt,receipt,cancellation)
                        else concurrent.validateLocalReceipt(concurrentAttempt,receipt,root,cancellation)
                    })
                    assertTrue(entered.await(10,java.util.concurrent.TimeUnit.SECONDS))
                    assertEquals(if(rechecking)A0V2AttemptLifecycle.State.RECHECKING
                        else A0V2AttemptLifecycle.State.INSPECTING,concurrent.state)
                    pool.submit { concurrent.stop() }.get(5,java.util.concurrent.TimeUnit.SECONDS)
                    assertEquals(A0V2AttemptLifecycle.State.STOPPED,concurrent.state)
                    release.countDown()
                    assertFalse(work.get(10,java.util.concurrent.TimeUnit.SECONDS))
                    assertEquals(A0V2AttemptLifecycle.State.STOPPED,concurrent.state)
                    assertNull(concurrent.begin())
                    assertFalse(concurrent.authorizesPublication)
                } finally {
                    release.countDown()
                    pool.shutdownNow()
                    assertTrue(pool.awaitTermination(15,java.util.concurrent.TimeUnit.SECONDS))
                }
            }

            // Actual Android readers with a fresh, owned local fixture.
            // No external network, production transport or publication.
            val owner=checkNotNull(A0V2PrivateReceiptOwner.create(
                checkNotNull(root.parentFile).canonicalFile))
            val worker=A0V2BoundedLocalWorker()
            var lease:A0V2PrivateReceiptOwner.Lease?=null
            try {
                assertTrue(receipt.file.inputStream().use { owner.stage(it,receipt.byteCount) })
                val owned=checkNotNull(owner.acquire())
                lease=owned
                assertTrue(owned.isOpen)
                assertNull(owner.acquire())
                assertEquals(A0V2PrivateReceiptOwner.Cleanup.BUSY,owner.discard())
                val (workerFlow,workerAttempt)=localAttempt(owned.receipt)
                val inspected=checkNotNull(worker.submitOwnedReceiptInspection(
                    workerFlow,workerAttempt,owned))
                assertEquals(A0V2BoundedLocalWorker.Outcome.COMPLETED,inspected.await(30_000))
                assertTrue(inspected.isDrained)
                assertTrue(worker.isIdle)
                assertEquals(A0V2AttemptLifecycle.State.VALIDATED,workerFlow.state)
                assertEquals(A0V2PrivateReceiptOwner.Cleanup.BUSY,owner.discard())
                val rechecked=checkNotNull(worker.submitOwnedBoundaryPreview(
                    workerFlow,workerAttempt,owned))
                assertEquals(A0V2BoundedLocalWorker.Outcome.COMPLETED,rechecked.await(30_000))
                assertEquals(A0V2AttemptLifecycle.State.PUBLISHING,workerFlow.state)
                assertFalse(workerFlow.authorizesPublication)
                workerFlow.stop()
                assertEquals(A0V2AttemptLifecycle.State.RECONCILE,workerFlow.state)
                owned.close()
                assertFalse(owned.isOpen)
                assertNull(owner.acquire())
                assertEquals(A0V2PrivateReceiptOwner.State.RETIRED,owner.status)
                assertNull(worker.submitOwnedBoundaryPreview(workerFlow,workerAttempt,owned))
                assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,owner.discard())
            } finally {
                worker.close()
                lease?.close()
                // BUSY preserves the independent fixture during native drain.
                owner.discard()
            }

            // The session owns the lease across both phases and closes it
            // without exposing the owned file through the session API.
            val sessionOwner=checkNotNull(A0V2PrivateReceiptOwner.create(
                checkNotNull(root.parentFile).canonicalFile))
            try {
                assertTrue(receipt.file.inputStream().use { sessionOwner.stage(it,receipt.byteCount) })
                val (sessionFlow,sessionAttempt)=localAttempt(receipt,bind=false)
                val session=checkNotNull(kotlinx.coroutines.runBlocking {
                    A0V2OwnedLocalSession.openChecked(sessionOwner,sessionFlow,sessionAttempt)
                })
                try {
                    assertNull(A0V2OwnedLocalSession.open(sessionOwner,sessionFlow,sessionAttempt))
                    assertNull(session.previewBoundary())
                    assertEquals(A0V2PrivateReceiptOwner.Cleanup.BUSY,sessionOwner.discard())
                    assertEquals(A0V2BoundedLocalWorker.Outcome.COMPLETED,
                        checkNotNull(kotlinx.coroutines.runBlocking {
                            session.inspectChecked()
                        }).await(30_000))
                    assertEquals(A0V2AttemptLifecycle.State.VALIDATED,session.state)
                    assertNull(session.inspect())
                    assertEquals(A0V2BoundedLocalWorker.Outcome.COMPLETED,
                        checkNotNull(kotlinx.coroutines.runBlocking {
                            session.previewBoundaryChecked()
                        }).await(30_000))
                    assertEquals(A0V2AttemptLifecycle.State.PUBLISHING,session.state)
                    assertFalse(session.authorizesTransfer)
                    assertFalse(session.authorizesPublication)
                    session.close()
                    assertEquals(A0V2PrivateReceiptOwner.State.RETIRED,sessionOwner.status)
                    assertNull(sessionOwner.acquire())
                    val (newFlow,newAttempt)=localAttempt(receipt,bind=false)
                    assertNull(A0V2OwnedLocalSession.open(sessionOwner,newFlow,newAttempt))
                    assertEquals(A0V2AttemptLifecycle.State.ACCEPTED,newFlow.state)
                    assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,session.discard())
                    assertEquals(A0V2AttemptLifecycle.State.RECONCILE,session.state)
                    assertNull(session.inspect())
                    assertNull(session.previewBoundary())
                } finally { session.discard() }
            } finally { sessionOwner.discard() }

            val (modified,modifiedAttempt)=localAttempt(receipt)
            assertTrue(modified.validateLocalReceipt(modifiedAttempt,receipt,root))
            java.io.RandomAccessFile(receipt.file,"rw").use {
                it.seek(receipt.byteCount-1)
                val last=it.readUnsignedByte()
                it.seek(receipt.byteCount-1)
                it.writeByte(last xor 1)
            }
            assertFalse(modified.previewLocalPublicationBoundary(modifiedAttempt,receipt))
            assertEquals(A0V2AttemptLifecycle.State.REJECTED,modified.state)
            assertFalse(modified.beginPublication(modifiedAttempt))
            assertNull(modified.begin())
        }
    }

    /**
     * Actual synthetic receipt, real A3 journal serialization, simulated
     * destination only. No MediaStore insertion, network, or production
     * publisher. This checks outcome mapping and restart fences, not audio
     * identity or an atomic transaction with a physical storage provider.
     */
    @Test fun localRehearsalMapsJournalOutcomesAndPreservesDuplicateFence() {
        class MemoryStore:A3AcquisitionLedger.Store {
            var raw:String?=null
            override fun read():String?=raw
            override fun commit(raw:String):Boolean { this.raw=raw;return true }
        }
        inspect("correct") { fixture,_,_ ->
            val cache=checkNotNull(fixture.file.parentFile?.parentFile).canonicalFile
            val outcomes=A0AutoAcquisitionExecutor.PublishResult.values()
            for(expected in outcomes) {
                val owner=checkNotNull(A0V2PrivateReceiptOwner.create(cache))
                try {
                    assertTrue(fixture.file.inputStream().use { owner.stage(it,fixture.byteCount) })
                    val (flow,attempt)=localAttempt(fixture,bind=false)
                    val session=checkNotNull(A0V2OwnedLocalSession.open(owner,flow,attempt))
                    try {
                        val store=MemoryStore()
                        val journal=A3AcquisitionLedger(store)
                        val id="11111111-1111-4111-8111-111111111111"
                        val uri="content://media/external/audio/media/999999"
                        val slot=A3AcquisitionLedger.AutomaticSlot(
                            id,"synthetic-fixture-recording","Fixture Artist - Fixture Song","Fixture Album")
                        journal.reserveAutomaticBatch(listOf(slot))
                        for(phase in listOf(A3AcquisitionLedger.Phase.SEARCHING,
                            A3AcquisitionLedger.Phase.AWAITING_SELECTION,
                            A3AcquisitionLedger.Phase.SELECTED,
                            A3AcquisitionLedger.Phase.TRANSFERRING,
                            A3AcquisitionLedger.Phase.STAGED))journal.advance(id,phase)
                        assertEquals(A0V2BoundedLocalWorker.Outcome.COMPLETED,
                            checkNotNull(session.inspect()).await(30_000))
                        assertEquals(A0V2AttemptLifecycle.State.VALIDATED,session.state)
                        assertFalse(flow.publicationOutcome(attempt,expected))
                        assertEquals(A0V2BoundedLocalWorker.Outcome.COMPLETED,
                            checkNotNull(session.previewBoundary()).await(30_000))
                        assertEquals(A0V2AttemptLifecycle.State.PUBLISHING,session.state)
                        assertFalse(session.authorizesPublication)
                        assertEquals(A0V2PrivateReceiptOwner.Cleanup.BUSY,owner.discard())
                        var simulatedVisible=false
                        var writes=0
                        var deletions=0
                        val coordinator=A3AcquisitionPublicationCoordinator(journal) { candidate ->
                            assertEquals(uri,candidate)
                            deletions++
                            if(expected==A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN)false
                            else { simulatedVisible=false;true }
                        }
                        val actual=try {
                            coordinator.publish(id,commitGuard={ commit ->
                                when(expected) {
                                    A0AutoAcquisitionExecutor.PublishResult.DURABLE -> commit()
                                    A0AutoAcquisitionExecutor.PublishResult.CANONICAL_REJECTED ->
                                        throw A0AutoAcquisitionExecutor.CanonicalPreflightRejected(
                                            A0AutoAcquisitionExecutor.CanonicalPreflight.STALE_TARGET)
                                    else -> throw java.io.IOException("synthetic revoked journal commit")
                                }
                            }) {
                                writes++
                                simulatedVisible=true
                                A2LocalAudioPublisher.Published(uri,fixture.byteCount,
                                    fixture.sha256Hex,"audio/mpeg")
                            }
                            A0AutoAcquisitionExecutor.PublishResult.DURABLE
                        } catch(error:A3PublicationCommitFailure.RolledBack) {
                            if(error.cause is A0AutoAcquisitionExecutor.CanonicalPreflightRejected)
                                A0AutoAcquisitionExecutor.PublishResult.CANONICAL_REJECTED
                            else A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK
                        } catch(_:A3PublicationCommitFailure.ReconciliationRequired) {
                            A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN
                        }
                        assertEquals(expected,actual)
                        assertEquals(1,writes)
                        assertTrue(flow.publicationOutcome(attempt,actual))
                        assertFalse(flow.publicationOutcome(attempt,actual))
                        assertNull(flow.begin())
                        val reopened=A3AcquisitionLedger(store)
                        when(expected) {
                            A0AutoAcquisitionExecutor.PublishResult.DURABLE -> {
                                assertEquals(A0V2AttemptLifecycle.State.PUBLISHED,flow.state)
                                assertTrue(simulatedVisible)
                                assertEquals(0,deletions)
                                assertEquals(0,reopened.interruptActiveOnColdStart())
                                assertEquals(A3AcquisitionLedger.Phase.AVAILABLE,reopened.get(id)?.phase)
                                assertTrue(reopened.matchesPublishedBytes(id,uri,
                                    fixture.byteCount,fixture.sha256Hex))
                                assertFalse(reopened.matchesPublishedBytes(id,uri,
                                    fixture.byteCount,"0".repeat(64)))
                            }
                            A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK,
                            A0AutoAcquisitionExecutor.PublishResult.CANONICAL_REJECTED -> {
                                assertEquals(A0V2AttemptLifecycle.State.STOPPED,flow.state)
                                assertFalse(simulatedVisible)
                                assertEquals(1,deletions)
                                assertEquals(1,reopened.interruptActiveOnColdStart())
                                assertEquals(A3AcquisitionLedger.Phase.INTERRUPTED,reopened.get(id)?.phase)
                                assertNull(reopened.get(id)?.contentUri)
                            }
                            A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN -> {
                                assertEquals(A0V2AttemptLifecycle.State.RECONCILE,flow.state)
                                assertTrue(simulatedVisible)
                                assertEquals(1,deletions)
                                assertEquals(0,reopened.interruptActiveOnColdStart())
                                assertEquals(A3AcquisitionLedger.Phase.RECONCILE,reopened.get(id)?.phase)
                                assertEquals(uri,reopened.get(id)?.contentUri)
                                assertFalse(reopened.matchesPublishedBytes(id,uri,
                                    fixture.byteCount,fixture.sha256Hex))
                            }
                        }
                        // This fixture records journal outcomes but its synthetic URI
                        // is not a proven local asset. A fresh explicit request is
                        // allowed; a real acquisition checks the current library first.
                        val retryId="22222222-2222-4222-8222-222222222222"
                        reopened.reserveAutomaticBatch(listOf(slot.copy(id=retryId)))
                        assertEquals(A3AcquisitionLedger.Phase.REQUESTED,reopened.get(retryId)?.phase)
                        assertFalse(store.raw.orEmpty().contains(fixture.sha256Hex))
                        assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,session.discard())
                    } finally { session.discard() }
                } finally { owner.discard() }
            }
        }
    }

    @Test fun compatibleEmbeddedMetadataAndAudioProperties() {
        inspect("correct") { receipt,tags,result ->
            assertEquals("Fixture Song",tags?.title)
            assertEquals("Fixture Artist",tags?.artist)
            assertEquals("Fixture Album",tags?.album)
            assertEquals(A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE,result.status)
            assertNull(A0V2AndroidReceivedTagProbe.read(receipt) { true })
            assertNull(A0V2AndroidReceivedTagProbe.read(receipt.copy(byteCount=receipt.byteCount+1)))
        }
    }
    @Test fun wrongArtistAndRemixCannotPassWithValidAudio() {
        inspect("wrong-artist") { _,tags,result ->
            assertEquals("Other Artist",tags?.artist)
            assertEquals(A0V2PostTransferGate.Status.REJECT,result.status)
            assertTrue(A0V2ReceivedIdentityGate.Reason.ARTIST_CONFLICT in result.identity.reasons)
        }
        inspect("remix") { _,tags,result ->
            assertEquals("Fixture Song (Remix)",tags?.title)
            assertEquals(A0V2PostTransferGate.Status.REJECT,result.status)
            assertTrue(A0V2ReceivedIdentityGate.Reason.TITLE_CONFLICT in result.identity.reasons)
        }
    }
    @Test fun missingTagsAndBelowProfileRemainDistinct() {
        inspect("untagged") { _,tags,result ->
            assertTrue(tags?.title.isNullOrBlank())
            assertTrue(tags?.artist.isNullOrBlank())
            assertEquals(A0V2PostTransferGate.Status.INCONCLUSIVE,result.status)
        }
        inspect("low-quality") { _,tags,result ->
            assertEquals("Fixture Song",tags?.title)
            assertEquals(A0V2PostTransferGate.Status.REJECT,result.status)
            assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,result.identity.status)
        }
    }

    @Test fun canonicalCollisionChecksEmbeddedTrackAndDisc() {
        val release="11111111-1111-4111-8111-111111111111"
        val group="22222222-2222-4222-8222-222222222222"
        fun slot(n:Int,title:String,medium:Int,position:Int):com.music.aria.download.SoulseekBatchPlan.Entry {
            val suffix=n.toString().padStart(12,'0')
            val canonical=A0CanonicalAcquisitionIntent.confirmedCatalog(title,
                A0CanonicalAcquisitionIntent.CanonicalIds(
                    "33333333-3333-4333-8333-"+suffix,release,group),
                listOf("Fixture Artist"),"Fixture Album",expectedDurationSeconds=20,
                quality=intent.quality)
            return checkNotNull(com.music.aria.download.SoulseekBatchPlan.fromPrepared(
                com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(
                    "44444444-4444-4444-8444-"+suffix,"Fixture Artist - "+title,canonical,
                    scope=com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader.Scope.RECORDING_IN_RELEASE_CONTEXT,
                    mediumNumber=medium,trackNumber=position)))
        }
        val target=slot(1,"Fixture Song",1,1)
        val reference=listOf(slot(2,"宣告 (Fixture Song)",2,1),
            slot(3,"Other Song",1,2),slot(4,"Third Song",1,3))
        assertTrue(com.music.aria.acquisition.a0.A0V2EvidenceExtractor.requiresExplicitPosition(target,reference))
        assertTrue(com.music.aria.acquisition.a0.A0V2EvidenceExtractor.requiresExplicitDisc(target,reference))
        val completeEdition=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider.ITUNES,
            "fixture-collision-edition",release,group,(listOf(target)+reference)
                .map { checkNotNull(it.prepared) }
                .sortedWith(compareBy({it.mediumNumber},{it.trackNumber}))
                .mapIndexed { index,slot ->
                    A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot("source-"+index,
                        checkNotNull(slot.intent.ids?.recordingMbid),
                        checkNotNull(slot.mediumNumber),checkNotNull(slot.trackNumber),slot.intent.title)
                })
        val expected=mapOf(
            "position-correct" to A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE,
            "position-wrong" to A0V2PostTransferGate.Status.REJECT,
            "disc-wrong" to A0V2PostTransferGate.Status.REJECT,
            "track-total-wrong" to A0V2PostTransferGate.Status.REJECT,
            "disc-total-wrong" to A0V2PostTransferGate.Status.REJECT,
            "position-no-total" to A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE,
            "correct" to A0V2PostTransferGate.Status.INCONCLUSIVE)
        for((name,status) in expected) {
            inspect(name) { receipt,_,_ ->
                val selectedClaim=com.music.aria.acquisition.a0.A0CandidateClaimClusters.Claim(
                    "Fixture Artist - Fixture Song.mp3","mp3",receipt.byteCount,320,20,44_100,null)
                val bound=checkNotNull(A0V2AndroidReceiptValidation.inspectCanonical(target,
                    intent.quality,reference,"mp3",selectedClaim,receipt,receipt.file.parentFile!!,
                    edition=completeEdition))
                assertEquals(name,A0V2AndroidReceiptValidation.Status.OBSERVED,bound.status)
                assertEquals(name,status,bound.verdict?.status)
                val reasons=checkNotNull(bound.verdict).identity.reasons
                when(name) {
                    "position-wrong" -> assertTrue(A0V2ReceivedIdentityGate.Reason.TRACK_POSITION_CONFLICT in reasons)
                    "disc-wrong" -> assertTrue(A0V2ReceivedIdentityGate.Reason.DISC_POSITION_CONFLICT in reasons)
                    "track-total-wrong" -> {
                        assertTrue(A0V2ReceivedIdentityGate.Reason.TRACK_TOTAL_CONFLICT in reasons)
                        val withoutCrosswalk=checkNotNull(A0V2AndroidReceiptValidation.inspectCanonical(
                            target,intent.quality,reference,"mp3",selectedClaim,receipt,receipt.file.parentFile!!))
                        assertEquals(A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE,
                            withoutCrosswalk.verdict?.status)
                        assertFalse(withoutCrosswalk.authorizesPublication)
                    }
                    "disc-total-wrong" -> assertTrue(A0V2ReceivedIdentityGate.Reason.DISC_TOTAL_CONFLICT in reasons)
                    "correct" -> {
                        assertTrue(A0V2ReceivedIdentityGate.Reason.TRACK_POSITION_MISSING in reasons)
                        assertTrue(A0V2ReceivedIdentityGate.Reason.DISC_POSITION_MISSING in reasons)
                    }
                }
                if(name=="position-correct") {
                    val wrongRate=checkNotNull(A0V2AndroidReceiptValidation.inspectCanonical(target,
                        intent.quality,reference,"mp3",selectedClaim.copy(sampleRateHz=48_000),
                        receipt,receipt.file.parentFile!!))
                    assertEquals(A0V2PostTransferGate.Status.REJECT,wrongRate.verdict?.status)
                    assertTrue(A0V2PostTransferGate.ClaimReason.SAMPLE_RATE in
                        checkNotNull(wrongRate.verdict).claim.reasons)
                    val wrongBytes=checkNotNull(A0V2AndroidReceiptValidation.inspectCanonical(target,
                        intent.quality,reference,"mp3",selectedClaim.copy(sizeBytes=receipt.byteCount+1),
                        receipt,receipt.file.parentFile!!))
                    assertEquals(A0V2PostTransferGate.Status.REJECT,wrongBytes.verdict?.status)
                    assertTrue(A0V2PostTransferGate.ClaimReason.BYTE_COUNT in
                        checkNotNull(wrongBytes.verdict).claim.reasons)
                }
                val gate=if(status==A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE)
                    A0V2AndroidReceiptValidation.Recheck.MATCH
                else A0V2AndroidReceiptValidation.Recheck.NOT_COMPATIBLE
                assertEquals(name,gate,bound.recheckBeforePublication(receipt))
                assertFalse(bound.authorizesPublication)
            }
        }

        val aliasTarget=slot(1,"NICE VERY NICE",1,1)
        val aliasReference=listOf(aliasTarget,slot(2,"Morning",1,2),
            slot(3,"Evening",1,3),slot(4,"Sunshine",1,4))
        val aliasEdition=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider.ITUNES,
            "fixture-collection",release,group,aliasReference.mapIndexed { i,entry ->
                A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot("alias-source-"+i,
                    checkNotNull(entry.prepared?.intent?.ids?.recordingMbid),1,i+1,
                    if(i==0)"VERY NICE" else checkNotNull(entry.prepared?.intent?.title))
            })
        val verifiedAlias=checkNotNull(com.music.aria.acquisition.a0.A0V2VerifiedTitleAlias.fromReconciled(
            aliasTarget,aliasEdition,"alias-source-0"))
        fun aliasClaim(receipt:A0VerifiedByteStager.Receipt)=
            com.music.aria.acquisition.a0.A0CandidateClaimClusters.Claim(
                "Fixture Artist - VERY NICE.mp3","mp3",receipt.byteCount,320,20,44_100,null)
        inspect("alias-correct") { receipt,_,_ ->
            val bound=checkNotNull(A0V2AndroidReceiptValidation.inspectCanonicalAlias(
                aliasTarget,intent.quality,aliasEdition,verifiedAlias,aliasClaim(receipt),
                receipt,receipt.file.parentFile!!))
            assertEquals(A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE,bound.verdict?.status)
            assertEquals(A0V2PostTransferGate.ClaimStatus.CONSISTENT,
                checkNotNull(bound.verdict).claim.status)
            assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,
                checkNotNull(bound.verdict).identity.status)
            assertFalse(bound.authorizesPublication)
        }
        inspect("alias-live") { receipt,_,_ ->
            val bound=checkNotNull(A0V2AndroidReceiptValidation.inspectCanonicalAlias(
                aliasTarget,intent.quality,aliasEdition,verifiedAlias,aliasClaim(receipt),
                receipt,receipt.file.parentFile!!))
            assertEquals(A0V2PostTransferGate.Status.REJECT,bound.verdict?.status)
            assertTrue(A0V2ReceivedIdentityGate.Reason.TITLE_CONFLICT in
                checkNotNull(bound.verdict).identity.reasons)
            assertFalse(bound.authorizesPublication)
        }
    }

    @Test fun frozenCatalogReferenceBindsAliasWithoutNetwork() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val profile=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
            preset=A0CanonicalAcquisitionIntent.QualityPreset.LOSSLESS,strict=true)
        kotlinx.coroutines.runBlocking {
            com.music.aria.acquisition.live.A0LiveRecoveryReference.open(context,profile).use { reference ->
                val slot=checkNotNull(reference.target.prepared)
                assertEquals("NICE VERY NICE",slot.intent.title)
                assertEquals(15,reference.edition.slots.size)
                assertTrue(reference.edition.slots.all { !it.sourceTitle.isNullOrBlank() })
                assertEquals(14,reference.reader.prepareRecoverySiblings(slot,reference.edition)?.size)
                val alias=checkNotNull(com.music.aria.acquisition.a0.A0V2VerifiedTitleAlias.fromReconciled(
                    reference.target,reference.edition,"1130828898"))
                assertEquals("VERY NICE",alias.titleFor(reference.target))
                assertEquals(2,alias.singleDiscPositionFor(reference.target))
                assertNull(com.music.aria.acquisition.a0.A0V2VerifiedTitleAlias.fromReconciled(
                    reference.target,reference.edition,"1130828897"))
                val requirement=checkNotNull(A0V2ReceivedIdentityGate.PositionRequirement.fromAlias(
                    reference.target,reference.edition,alias))
                fun assess(track:String?)=A0V2ReceivedIdentityGate.assess(slot.intent,
                    A0V2ReceivedIdentityGate.Tags("VERY NICE","SEVENTEEN",
                        slot.intent.requestedAlbum,track),requirement)
                assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,
                    assess("2/15").status)
                assertEquals(A0V2ReceivedIdentityGate.Status.INCONCLUSIVE,assess(null).status)
                assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,assess("1/15").status)
                val wrongTotal=assess("2/14")
                assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,wrongTotal.status)
                assertTrue(A0V2ReceivedIdentityGate.Reason.TRACK_TOTAL_CONFLICT in wrongTotal.reasons)
                assertFalse(assess("2/15").provesRecordingIdentity)
                assertFalse(assess("2/15").authorizesPublication)
            }
        }
    }

    @Test fun sameSizeModifiedReceiptCannotReachProvisionalVerdict() {
        inspect("correct") { receipt,_,_ ->
            val previous=A0V2AndroidReceiptValidation.inspect(intent,"mp3",receipt,receipt.file.parentFile!!)
            assertEquals(A0V2AndroidReceiptValidation.Recheck.MATCH,previous.recheckBeforePublication(receipt))
            assertEquals(A0V2AndroidReceiptValidation.Recheck.RECEIPT_MISMATCH,
                previous.recheckBeforePublication(receipt.copy()))
            // Reject alternate lexical paths before either native reader,
            // even when the path happens to resolve to the same bytes.
            val root=checkNotNull(receipt.file.parentFile)
            val nonCanonical=receipt.copy(file=java.io.File(java.io.File(root,"."),receipt.file.name))
            val rejected=A0V2AndroidReceiptValidation.inspect(intent,"mp3",nonCanonical,root)
            assertEquals(A0V2AndroidReceiptValidation.Status.INTEGRITY_FAILED,rejected.status)
            assertEquals(A0V2ReceiptIntegrity.Status.INVALID_SOURCE,rejected.before)
            assertNull(rejected.after)
            assertNull(rejected.verdict)
            assertFalse(rejected.authorizesPublication)
            // Use a real hash pass to calibrate the next callback boundary.
            // Cancellation is a one-shot pulse; it must not disappear during
            // Android technical/tag reading or a subsequent integrity pass.
            var hashPolls=0
            assertEquals(A0V2ReceiptIntegrity.Status.MATCH,
                A0V2ReceiptIntegrity.verify(receipt,root){hashPolls++;false})
            for(offset in 1..2) {
                var polls=0
                val cancelledInspection=A0V2AndroidReceiptValidation.inspect(
                    intent,"mp3",receipt,root){++polls==hashPolls+offset}
                assertEquals(A0V2AndroidReceiptValidation.Status.CANCELLED,
                    cancelledInspection.status)
                assertEquals(A0V2ReceiptIntegrity.Status.MATCH,cancelledInspection.before)
                assertNull(cancelledInspection.after)
                assertNull(cancelledInspection.verdict)
                assertFalse(cancelledInspection.authorizesPublication)
            }
            val cancellationRecheck=A0V2AndroidReceiptValidation.inspect(intent,"mp3",receipt,root)
            var polls=0
            assertEquals(A0V2AndroidReceiptValidation.Recheck.CANCELLED,
                cancellationRecheck.recheckBeforePublication(receipt){++polls==hashPolls+2})
            assertEquals(A0V2AndroidReceiptValidation.Recheck.CANCELLED,
                cancellationRecheck.recheckBeforePublication(receipt))
            val timestamp=Files.getLastModifiedTime(receipt.file.toPath())
            java.io.RandomAccessFile(receipt.file,"rw").use {
                it.seek(receipt.byteCount-1)
                val previous=it.readUnsignedByte()
                it.seek(receipt.byteCount-1)
                it.writeByte(previous xor 1)
            }
            Files.setLastModifiedTime(receipt.file.toPath(),timestamp)
            assertEquals(receipt.byteCount,receipt.file.length())
            assertEquals(A0V2AndroidReceiptValidation.Recheck.INTEGRITY_FAILED,
                previous.recheckBeforePublication(receipt))
            val changed=A0V2AndroidReceiptValidation.inspect(intent,"mp3",receipt,receipt.file.parentFile!!)
            assertEquals(A0V2AndroidReceiptValidation.Status.INTEGRITY_FAILED,changed.status)
            assertEquals(A0V2ReceiptIntegrity.Status.CHANGED,changed.before)
            assertNull(changed.verdict)
            assertFalse(changed.authorizesPublication)
            // Restoring bytes does not rehabilitate the previous observation.
            java.io.RandomAccessFile(receipt.file,"rw").use {
                it.seek(receipt.byteCount-1)
                val current=it.readUnsignedByte()
                it.seek(receipt.byteCount-1)
                it.writeByte(current xor 1)
            }
            Files.setLastModifiedTime(receipt.file.toPath(),timestamp)
            assertEquals(A0V2ReceiptIntegrity.Status.MATCH,
                A0V2ReceiptIntegrity.verify(receipt,root))
            assertEquals(A0V2AndroidReceiptValidation.Recheck.INTEGRITY_FAILED,
                previous.recheckBeforePublication(receipt))
            val fresh=A0V2AndroidReceiptValidation.inspect(intent,"mp3",receipt,root)
            assertEquals(A0V2AndroidReceiptValidation.Recheck.MATCH,
                fresh.recheckBeforePublication(receipt))
            assertFalse(fresh.authorizesPublication)
        }
    }
}
