package com.music.aria.download

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class A3AcquisitionPublicationCoordinatorTest {
    private class MemoryStore:A3AcquisitionLedger.Store {
        var data:String?=null
        var refuse=false
        override fun read():String?=data
        override fun commit(raw:String):Boolean =
            if(refuse)false else { data=raw;true }
    }
    private val id="d8e39a2c-8bbd-458d-b62e-c1ae490dad3f"
    private val uri="content://media/external/audio/media/99"
    private fun staged(store:MemoryStore):A3AcquisitionLedger {
        val j=A3AcquisitionLedger(store)
        j.create(id)
        for(s in listOf(
            A3AcquisitionLedger.Phase.SEARCHING,
            A3AcquisitionLedger.Phase.AWAITING_SELECTION,
            A3AcquisitionLedger.Phase.SELECTED,
            A3AcquisitionLedger.Phase.TRANSFERRING,
            A3AcquisitionLedger.Phase.STAGED,
        )) j.advance(id,s)
        return j
    }

    private fun result()=A2LocalAudioPublisher.Published(uri,128,"a".repeat(64),"audio/x-wav")

    @Test fun exactRequestReceiptAndObservedBytesRemainSeparateAfterRestart() {
        val store=MemoryStore();val ledger=A3AcquisitionLedger(store)
        val target=A3AcquisitionLedger.CanonicalTarget(
            "11111111-1111-4111-8111-111111111111","22222222-2222-4222-8222-222222222222",
            "33333333-3333-4333-8333-333333333333","44444444-4444-4444-8444-444444444444")
        ledger.reserveAutomaticBatch(listOf(A3AcquisitionLedger.AutomaticSlot(id,
            target.recordingIdentity,"Artist - Song","Album",canonicalTarget=target)))
        assertNull(ledger.publishedCanonicalRequest(target))
        for(phase in listOf(A3AcquisitionLedger.Phase.SEARCHING,A3AcquisitionLedger.Phase.AWAITING_SELECTION,
            A3AcquisitionLedger.Phase.SELECTED,A3AcquisitionLedger.Phase.TRANSFERRING,A3AcquisitionLedger.Phase.STAGED))
            ledger.advance(id,phase)
        A3AcquisitionPublicationCoordinator(ledger) { false }.publish(id) { result() }
        val reopened=A3AcquisitionLedger(store)
        assertEquals(id,reopened.publishedCanonicalRequest(target)?.id)
        val recordingScope=A3AcquisitionLedger.CanonicalTarget(target.recordingMbid,
            target.releaseMbid,target.trackMbid,target.groupMbid,strictExactRelease=false)
        assertNull(reopened.publishedCanonicalRequest(recordingScope))
        val other=A3AcquisitionLedger.CanonicalTarget(target.recordingMbid,
            "55555555-5555-4555-8555-555555555555",target.trackMbid,target.groupMbid)
        assertNull(reopened.publishedCanonicalRequest(other))
        assertTrue(reopened.matchesPublishedBytes(id,uri,128,"a".repeat(64)))
        assertFalse(reopened.matchesPublishedBytes(id,uri,128,"b".repeat(64)))
        assertFalse(reopened.matchesPublishedBytes(id,uri,129,"a".repeat(64)))
        assertFalse(reopened.matchesPublishedBytes(id,uri+"1",128,"a".repeat(64)))
        for(value in listOf(target.recordingMbid,target.releaseMbid,target.trackMbid,target.groupMbid,"a".repeat(64)))
            assertFalse(store.data!!.contains(value))
    }

    @Test fun recordingRequestReceiptNeverRepresentsExactEdition() {
        val store=MemoryStore();val ledger=A3AcquisitionLedger(store)
        val target=A3AcquisitionLedger.CanonicalTarget(
            "11111111-1111-4111-8111-111111111111","22222222-2222-4222-8222-222222222222",
            "33333333-3333-4333-8333-333333333333","44444444-4444-4444-8444-444444444444",
            strictExactRelease=false)
        ledger.reserveAutomaticBatch(listOf(A3AcquisitionLedger.AutomaticSlot(id,
            target.recordingIdentity,"Artist - Song","Album",canonicalTarget=target)))
        for(phase in listOf(A3AcquisitionLedger.Phase.SEARCHING,A3AcquisitionLedger.Phase.AWAITING_SELECTION,
            A3AcquisitionLedger.Phase.SELECTED,A3AcquisitionLedger.Phase.TRANSFERRING,A3AcquisitionLedger.Phase.STAGED))
            ledger.advance(id,phase)
        A3AcquisitionPublicationCoordinator(ledger) { false }.publish(id) { result() }
        val reopened=A3AcquisitionLedger(store)
        assertEquals(id,reopened.publishedCanonicalRequest(target)?.id)
        val exact=A3AcquisitionLedger.CanonicalTarget(target.recordingMbid,target.releaseMbid,
            target.trackMbid,target.groupMbid)
        assertNull(reopened.publishedCanonicalRequest(exact))
    }

    @Test fun legacyAvailableReceiptWithoutDigestIsNotByteProof() {
        val store=MemoryStore();val ledger=staged(store)
        ledger.advance(id,A3AcquisitionLedger.Phase.PUBLISHING)
        ledger.available(id,uri,128)
        assertFalse(A3AcquisitionLedger(store).matchesPublishedBytes(id,uri,128,"a".repeat(64)))
    }

    @Test fun completedPublisherBecomesDurableLocalUriNotSeparateLibraryKind() {
        val store=MemoryStore();val journal=staged(store)
        val deleted=mutableListOf<String>()
        val coordinator=A3AcquisitionPublicationCoordinator(journal) {
            deleted+=it;true
        }
        assertEquals(result(),coordinator.publish(id) { result() })
        val reopened=A3AcquisitionLedger(store).get(id)!!
        assertEquals(A3AcquisitionLedger.Phase.AVAILABLE,reopened.phase)
        assertEquals(uri,reopened.contentUri)
        assertTrue(A3AcquisitionLedger(store).matchesPublishedBytes(id,uri,128,"a".repeat(64)))
        assertTrue(deleted.isEmpty())
    }

    @Test fun publicationErrorCannotClaimLocalAvailability() {
        val store=MemoryStore();val journal=staged(store)
        val coordinator=A3AcquisitionPublicationCoordinator(journal) { true }
        try { coordinator.publish(id) { throw IOException("provider unavailable") }
            fail("A2 failure expected")
        }catch(_:IOException){}
        val state=A3AcquisitionLedger(store).get(id)!!
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,state.phase)
        assertNull(state.contentUri)
        assertEquals(1,A3AcquisitionLedger(store).interruptActiveOnColdStart())
    }

    @Test fun failedJournalCommitAfterPublicationAttemptsToDeleteVisibleFile() {
        val store=MemoryStore();val journal=staged(store)
        val deleted=mutableListOf<String>()
        val coordinator=A3AcquisitionPublicationCoordinator(journal) {
            deleted+=it;true
        }
        try {
            coordinator.publish(id) {
                store.refuse=true
                result()
            }
            fail("Journal commit failure must fail")
        }catch(_:IOException){}
        assertEquals(listOf(uri),deleted)
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,journal.get(id)?.phase)
    }

    @Test fun rollbackFailureIsReportedRatherThanClaimingSuccess() {
        val store=MemoryStore();val journal=staged(store)
        val coordinator=A3AcquisitionPublicationCoordinator(journal) { false }
        try {
            coordinator.publish(id) { store.refuse=true;result() }
            fail("Incomplete rollback must be surfaced")
        }catch(e:IOException) {
            assertTrue(e.message.orEmpty().contains("rollback"))
        }
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,journal.get(id)?.phase)
    }

    @Test fun revokedCommitAndFailedRollbackPersistReconciliationUri() {
        val store=MemoryStore()
        val ledger=staged(store)
        val coordinator=A3AcquisitionPublicationCoordinator(ledger) { false }
        try {
            coordinator.publish(id,publishAlreadyStaged={result()},commitGuard={
                throw IOException("Account generation revoked before AVAILABLE")
            })
            fail("Reconciliation must be explicit")
        }catch(error:A3PublicationCommitFailure.ReconciliationRequired) {
            assertEquals(uri,error.publishedContentUri)
        }
        val recovered=A3AcquisitionLedger(store)
        assertEquals(A3AcquisitionLedger.Phase.RECONCILE,recovered.get(id)?.phase)
        assertEquals(uri,recovered.get(id)?.contentUri)
        assertEquals(0,recovered.interruptActiveOnColdStart())
    }

    @Test fun rollbackFailuresExposePrivateUriOnlyThroughTypedRecoveryContract() {
        val store=MemoryStore();val journal=staged(store)
        val port=A3AcquisitionPublicationCoordinator(journal) { false }
        try {
            port.publish(id) { store.refuse=true;result() }
            fail("Expected typed reconciliation")
        }catch(error:A3PublicationCommitFailure.ReconciliationRequired) {
            assertEquals(uri,error.publishedContentUri)
            assertFalse(error.message.orEmpty().contains(uri))
            assertFalse(error.toString().contains(uri))
            assertTrue(error.cause is IOException)
        }
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,
            journal.get(id)?.phase)
    }

    @Test fun completedRollbackHasTypedNotPublishedOutcome() {
        val store=MemoryStore();val journal=staged(store)
        val port=A3AcquisitionPublicationCoordinator(journal) { true }
        try {
            port.publish(id) { store.refuse=true;result() }
            fail("Expected confirmed rollback")
        }catch(_:A3PublicationCommitFailure.RolledBack) {}
        assertNull(journal.get(id)?.contentUri)
    }

    @Test fun accountRevocationAfterBytesWrittenDeletesPublishedUriBeforeAvailable() {
        val store=MemoryStore();val journal=staged(store)
        val deleted=mutableListOf<String>()
        val coordinator=A3AcquisitionPublicationCoordinator(journal) {
            deleted+=it;true
        }
        var authorized=true
        try {
            coordinator.publish(id, publishAlreadyStaged={
                authorized=false // Logout or account swap during the A2 copy.
                result()
            }, commitGuard={ commit ->
                if (!authorized) throw IOException("Soulseek account revoked")
                commit()
            })
            fail("Revoked account must not publish AVAILABLE")
        } catch(_:IOException) {}
        assertEquals(listOf(uri),deleted)
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,journal.get(id)?.phase)
        assertNull(journal.get(id)?.contentUri)
    }


    @Test fun revocationAfterProviderVisibilityRetainsPrecommittedUriForRestartReconciliation() {
        val store=MemoryStore()
        val journal=staged(store)
        val deleted=mutableListOf<String>()
        var publishAttempts=0
        val coordinator=A3AcquisitionPublicationCoordinator(journal) {
            deleted+=it
            false
        }
        try {
            coordinator.publish(id,publishAlreadyStaged={
                publishAttempts++
                // A2 persists this identity before making the provider row visible.
                journal.reserveDestination(id,uri)
                result()
            },commitGuard={
                throw IOException("account generation revoked after provider visibility")
            })
            fail("A revoked account cannot commit AVAILABLE")
        }catch(error:A3PublicationCommitFailure.ReconciliationRequired) {
            assertEquals(uri,error.publishedContentUri)
        }
        assertEquals(1,publishAttempts)
        assertEquals(listOf(uri),deleted)
        val restarted=A3AcquisitionLedger(store)
        assertEquals(A3AcquisitionLedger.Phase.RECONCILE,restarted.get(id)?.phase)
        assertEquals(uri,restarted.get(id)?.contentUri)
        assertNull(restarted.get(id)?.pendingContentUri)
        assertEquals(0,restarted.interruptActiveOnColdStart())
        try {
            restarted.retry(id)
            fail("RECONCILE must never retransfer after revocation")
        }catch(_:IllegalStateException){}
        assertEquals(1,publishAttempts)
        assertEquals(uri,A3AcquisitionLedger(store).get(id)?.contentUri)
    }


    @Test fun failedReconcileCommitFallsBackToColdStartRecoveryOfReservedUri() {
        val store=MemoryStore()
        val journal=staged(store)
        val coordinator=A3AcquisitionPublicationCoordinator(journal) { false }
        try {
            coordinator.publish(id,publishAlreadyStaged={
                journal.reserveDestination(id,uri)
                store.refuse=true
                result()
            },commitGuard={
                throw IOException("account generation revoked; journal unavailable")
            })
            fail("Uncertain rollback must require reconciliation")
        }catch(error:A3PublicationCommitFailure.ReconciliationRequired) {
            assertEquals(uri,error.publishedContentUri)
        }
        // reconcile() could not commit, but the earlier reservation remains
        // durable as PUBLISHING + pending URI. Cold start promotes that exact
        // identity to RECONCILE instead of losing it or retrying publication.
        store.refuse=false
        val restarted=A3AcquisitionLedger(store)
        assertEquals(1,restarted.interruptActiveOnColdStart())
        val recovered=A3AcquisitionLedger(store).get(id)!!
        assertEquals(A3AcquisitionLedger.Phase.RECONCILE,recovered.phase)
        assertEquals(uri,recovered.contentUri)
        assertNull(recovered.pendingContentUri)
        try {
            restarted.retry(id)
            fail("Cold-start recovery must never retransfer an uncertain destination")
        }catch(_:IllegalStateException){}
        assertEquals(uri,A3AcquisitionLedger(store).get(id)?.contentUri)
    }

    @Test fun revocationWithConfirmedRollbackClearsOnlyTheExactReservedUri() {
        val store=MemoryStore()
        val journal=staged(store)
        val deleted=mutableListOf<String>()
        val coordinator=A3AcquisitionPublicationCoordinator(journal) {
            deleted+=it
            true
        }
        try {
            coordinator.publish(id,publishAlreadyStaged={
                journal.reserveDestination(id,uri)
                result()
            },commitGuard={
                throw IOException("account generation revoked before AVAILABLE")
            })
            fail("Revoked account must not publish")
        }catch(_:A3PublicationCommitFailure.RolledBack){}
        assertEquals(listOf(uri),deleted)
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,journal.get(id)?.phase)
        assertNull(journal.get(id)?.pendingContentUri)
        assertNull(A3AcquisitionLedger(store).get(id)?.contentUri)
    }

    @Test fun commitGuardAllowsAuthorizedPublication() {
        val store=MemoryStore();val journal=staged(store)
        val coordinator=A3AcquisitionPublicationCoordinator(journal) { true }
        var checked=false
        coordinator.publish(id,publishAlreadyStaged={result()},commitGuard={commit ->
            checked=true
            commit()
        })
        assertTrue(checked)
        assertEquals(A3AcquisitionLedger.Phase.AVAILABLE,journal.get(id)?.phase)
    }

    @Test fun duplicatePublicationOnAvailableJobCannotTouchStorage() {
        val store=MemoryStore();val journal=staged(store)
        val coordinator=A3AcquisitionPublicationCoordinator(journal) { true }
        coordinator.publish(id) { result() }
        var calls=0
        try {
            coordinator.publish(id) { calls++;result() }
            fail("A published file cannot publish again")
        }catch(_:IllegalStateException){}
        assertEquals(0,calls)
    }

    @Test fun guardThatDoesNotCommitCannotClaimPublication() {
        val store=MemoryStore();val journal=staged(store)
        val deleted=mutableListOf<String>()
        val coordinator=A3AcquisitionPublicationCoordinator(journal) {
            deleted+=it;true
        }
        var deferred:(()->Unit)?=null
        try {
            coordinator.publish(id,commitGuard={deferred=it},
                publishAlreadyStaged={result()})
            fail("Guard without a durable commit must fail")
        }catch(_:A3PublicationCommitFailure.RolledBack){}
        assertEquals(listOf(uri),deleted)
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,journal.get(id)?.phase)
        try {
            checkNotNull(deferred).invoke()
            fail("Late commit cannot claim a deleted artifact")
        }catch(_:IllegalStateException){}
        assertNull(journal.get(id)?.contentUri)
    }

    @Test fun guardFailureAfterDurableCommitCannotDeleteOwnedFile() {
        val store=MemoryStore();val journal=staged(store)
        val deleted=mutableListOf<String>()
        val coordinator=A3AcquisitionPublicationCoordinator(journal) {
            deleted+=it;true
        }
        assertEquals(result(),coordinator.publish(id,commitGuard={commit ->
            commit()
            throw IOException("Guard failed after commit")
        },publishAlreadyStaged={result()}))
        assertEquals(A3AcquisitionLedger.Phase.AVAILABLE,
            A3AcquisitionLedger(store).get(id)?.phase)
        assertTrue(deleted.isEmpty())
    }

    @Test fun failedReadbackWithConfirmedDeleteRollsBackBeforeAvailable() {
        val store=MemoryStore();val journal=staged(store)
        val deleted=mutableListOf<String>()
        val coordinator=A3AcquisitionPublicationCoordinator(
            journal,
            verifyPublished={false},
        ) { deleted+=it;true }
        try {
            coordinator.publish(id,publishAlreadyStaged={
                journal.reserveDestination(id,uri)
                result()
            })
            fail("A failed readback cannot become AVAILABLE")
        }catch(_:A3PublicationCommitFailure.RolledBack){}
        assertEquals(listOf(uri),deleted)
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,journal.get(id)?.phase)
        assertNull(journal.get(id)?.pendingContentUri)
        assertNull(journal.get(id)?.contentUri)
    }

    @Test fun failedReadbackAndFailedDeleteRetainsReconciliationUri() {
        val store=MemoryStore();val journal=staged(store)
        val deleted=mutableListOf<String>()
        val coordinator=A3AcquisitionPublicationCoordinator(
            journal,
            verifyPublished={false},
        ) { deleted+=it;false }
        try {
            coordinator.publish(id,publishAlreadyStaged={
                journal.reserveDestination(id,uri)
                result()
            })
            fail("A failed readback with an undeletable file requires reconciliation")
        }catch(error:A3PublicationCommitFailure.ReconciliationRequired) {
            assertEquals(uri,error.publishedContentUri)
            assertTrue(error.cause is IOException)
        }
        assertEquals(listOf(uri),deleted)
        assertEquals(A3AcquisitionLedger.Phase.RECONCILE,journal.get(id)?.phase)
        assertEquals(uri,journal.get(id)?.contentUri)
        assertNull(journal.get(id)?.pendingContentUri)
    }

}
