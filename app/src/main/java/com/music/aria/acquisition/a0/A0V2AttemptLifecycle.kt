package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import java.io.File
import kotlinx.coroutines.ensureActive

/**
 * Shadow-only sequential attempt lifecycle. No sockets, write ownership,
 * publisher or credentials. Local observations use private synthetic receipts.
 * Only an explicit failure BEFORE acceptance
 * may advance the precomputed exact-claim source order. A lost response
 * is not evidence of pre-acceptance failure.
 */
internal class A0V2AttemptLifecycle private constructor(indices:List<Int>,
    private val intent:A0CanonicalAcquisitionIntent?,
    candidates:List<A0V2SelectionPolicy.Candidate>,
    private val position:A0V2ReceivedIdentityGate.PositionRequirement?=null,
    private val requestCurrent:()->Boolean={true},
    private val catalogCurrent:(suspend ()->Boolean)?=null) {
    private val claims=candidates.map { it.claim }
    enum class State { READY, CONNECTING, ACCEPTED, RECEIVED, INSPECTING, VALIDATED, RECHECKING, PUBLISHING,
        EXHAUSTED, STOPPED, REJECTED, INCONCLUSIVE, PUBLISHED, RECONCILE }
    class Attempt internal constructor(val candidateIndex:Int) {
        override fun toString()="V2Attempt(redacted)"
    }
    private val order=indices.toList()
    private var next=0
    private var current:Attempt?=null
    private class PendingReceipt(val receipt:A0VerifiedByteStager.Receipt,val directory:File)
    private var pendingReceipt:PendingReceipt?=null
    private class LocalObservation(val receipt:A0VerifiedByteStager.Receipt,
        val result:A0V2AndroidReceiptValidation.Result)
    private var localObservation:LocalObservation?=null
    @Volatile var state:State=if(order.isEmpty())State.EXHAUSTED else State.READY
        private set
    val authorizesTransfer:Boolean get()=false
    val attemptsStarted:Int get()=synchronized(this) { next }
    val authorizesPublication:Boolean get()=false
    internal val requiresCatalogCheckpoint:Boolean get()=catalogCurrent!=null

    // Only an in-memory, nonblocking request generation/cancellation
    // predicate is allowed here. Catalog I/O stays outside this monitor.
    // Once observed revoked, the request cannot be revived by a later true.
    private fun currentRequest():Boolean = try { requestCurrent() } catch(_:Exception) { false }

    private fun fenceRequest():Boolean {
        if(currentRequest())return true
        stop()
        return false
    }

    /**
     * Explicit catalog checkpoint for a local shadow caller. The database
     * read must not hold the lifecycle monitor; a stop or competing state
     * transition during suspension invalidates the checkpoint. This is not
     * a transaction spanning the native reader or a publication permit.
     */
    suspend fun refreshCatalogReference():Boolean {
        val checkpoint=synchronized(this) {
            if(state !in setOf(State.READY,State.CONNECTING,State.ACCEPTED,
                    State.RECEIVED,State.VALIDATED) || !fenceRequest())return false
            Triple(state,current,next)
        }
        val check=catalogCurrent ?:return synchronized(this) {
            checkpoint==Triple(state,current,next) && fenceRequest()
        }
        val fresh=try {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val matches=check()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            matches
        } catch(cancelled:kotlinx.coroutines.CancellationException) {
            stop()
            throw cancelled
        } catch(_:Exception) { false }
        return synchronized(this) {
            // Any observed stale reference permanently revokes this plan,
            // even if another operation advanced while the read was active.
            if(!fresh) { stop();return@synchronized false }
            if(checkpoint!=Triple(state,current,next))return@synchronized false
            fenceRequest()
        }
    }

    suspend fun beginChecked():Attempt? {
        if(!refreshCatalogReference())return null
        return beginPrepared()
    }

    /** Unchecked entry point is reserved for pure synthetic replay. */
    fun begin():Attempt? = if(requiresCatalogCheckpoint)null else beginPrepared()

    @Synchronized private fun beginPrepared():Attempt? {
        if(state!=State.READY || next>=order.size || !fenceRequest())return null
        return Attempt(order[next++]).also { current=it; state=State.CONNECTING }
    }
    @Synchronized fun preAcceptanceFailure(attempt:Attempt):Boolean {
        if(current!==attempt || state!=State.CONNECTING || !fenceRequest())return false
        current=null
        state=if(next<order.size)State.READY else State.EXHAUSTED
        return true
    }
    @Synchronized fun accepted(attempt:Attempt):Boolean {
        if(current!==attempt || state!=State.CONNECTING || !fenceRequest())return false
        state=State.ACCEPTED
        return true
    }
    @Synchronized fun received(attempt:Attempt):Boolean {
        if(current!==attempt || state!=State.ACCEPTED || !fenceRequest())return false
        state=State.RECEIVED
        return true
    }
    /** Bind the exact local fixture when it enters the received state. */
    @Synchronized fun receivedLocal(attempt:Attempt,receipt:A0VerifiedByteStager.Receipt,
        privateDirectory:File):Boolean {
        if(current!==attempt || state!=State.ACCEPTED || !fenceRequest())return false
        pendingReceipt=PendingReceipt(receipt,privateDirectory)
        state=State.RECEIVED
        return true
    }

    private fun cancellationRequested(cancelled:()->Boolean):Boolean =
        Thread.currentThread().isInterrupted || try { cancelled() } catch(_:Exception) { true }

    // Simulation-only seam for deterministic tests. No file is authenticated.
    // Do not accept a precomputed verdict from another track or receipt.
    @Synchronized fun validate(attempt:Attempt,receiptBytes:Long,actualBytes:Long,
        decoded:A0AutoPostTransferTechnicalGate.Decoded?,
        tags:A0V2ReceivedIdentityGate.Tags?):Boolean {
        if(current!==attempt || state!=State.RECEIVED || pendingReceipt!=null || !fenceRequest())return false
        val requested=intent ?:return false
        val claim=claims.getOrNull(attempt.candidateIndex) ?:return false
        if(receiptBytes!=claim.sizeBytes) {
            state=State.REJECTED
            return true
        }
        val result=A0V2PostTransferGate.assess(requested,claim.format,
            receiptBytes,actualBytes,decoded,tags,position,selectedClaim=claim)
        state=when(result.status) {
            A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE -> State.VALIDATED
            A0V2PostTransferGate.Status.REJECT -> State.REJECTED
            A0V2PostTransferGate.Status.INCONCLUSIVE -> State.INCONCLUSIVE
        }
        return true
    }
    /**
     * Local-only shadow validation, with the exact attempt's immutable claim
     * and request. Native inspection happens outside the state monitor so
     * cancellation can win; a late result must never resurrect an attempt.
     */
    fun validateLocalReceipt(attempt:Attempt,receipt:A0VerifiedByteStager.Receipt,
        privateDirectory:File,cancelled:()->Boolean={false}):Boolean {
        val (requested,claim)=synchronized(this) {
            if(current!==attempt || state!=State.RECEIVED || !fenceRequest())return false
            val pending=pendingReceipt ?:return false
            if(pending.receipt!==receipt || pending.directory!=privateDirectory)return false
            val requested=intent ?:return false
            val claim=claims.getOrNull(attempt.candidateIndex) ?:return false
            // A declared byte-count conflict is conclusive without media
            // decoding. Do not spend native work on an impossible match.
            if(receipt.byteCount!=claim.sizeBytes) {
                pendingReceipt=null
                state=State.REJECTED
                return true
            }
            state=State.INSPECTING
            requested to claim
        }
        fun stopped()=synchronized(this) { current!==attempt || state!=State.INSPECTING || !fenceRequest() } ||
            cancellationRequested(cancelled)
        val result=try {
            A0V2AndroidReceiptValidation.inspectAttempt(requested,claim,position,
                receipt,privateDirectory,::stopped)
        } catch(_:Exception) {
            null
        }
        val revoked=stopped()
        return synchronized(this) {
            if(current!==attempt || state!=State.INSPECTING || !fenceRequest())return@synchronized false
            pendingReceipt=null
            state=when {
                revoked || result?.status==A0V2AndroidReceiptValidation.Status.CANCELLED -> State.STOPPED
                result?.status==A0V2AndroidReceiptValidation.Status.INTEGRITY_FAILED -> State.REJECTED
                result?.verdict?.status==A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE -> State.VALIDATED
                result?.verdict?.status==A0V2PostTransferGate.Status.REJECT -> State.REJECTED
                else -> State.INCONCLUSIVE
            }
            if(state==State.VALIDATED && result!=null)localObservation=LocalObservation(receipt,result)
            true
        }
    }

    // Simulation-only path. Real local observations require a fresh hash pass.
    suspend fun beginPublicationChecked(attempt:Attempt):Boolean {
        if(!refreshCatalogReference())return false
        return beginPublicationPrepared(attempt)
    }

    fun beginPublication(attempt:Attempt):Boolean =
        !requiresCatalogCheckpoint && beginPublicationPrepared(attempt)

    @Synchronized private fun beginPublicationPrepared(attempt:Attempt):Boolean {
        if(current!==attempt || state!=State.VALIDATED || localObservation!=null || !fenceRequest())return false
        state=State.PUBLISHING
        return true
    }

    /** Models the publication boundary; does not publish or return a permit. */
    fun previewLocalPublicationBoundary(attempt:Attempt,receipt:A0VerifiedByteStager.Receipt,
        cancelled:()->Boolean={false}):Boolean {
        val observation=synchronized(this) {
            if(current!==attempt || state!=State.VALIDATED || !fenceRequest())return false
            val observation=localObservation ?:return false
            if(observation.receipt!==receipt)return false
            state=State.RECHECKING
            observation
        }
        fun stopped()=synchronized(this) { current!==attempt || state!=State.RECHECKING || !fenceRequest() } ||
            cancellationRequested(cancelled)
        val result=try {
            observation.result.recheckBeforePublication(receipt,::stopped)
        } catch(_:Exception) {
            A0V2AndroidReceiptValidation.Recheck.INTEGRITY_FAILED
        }
        val revoked=stopped()
        return synchronized(this) {
            if(current!==attempt || state!=State.RECHECKING || !fenceRequest())return@synchronized false
            localObservation=null
            state=when {
                revoked || result==A0V2AndroidReceiptValidation.Recheck.CANCELLED -> State.STOPPED
                result==A0V2AndroidReceiptValidation.Recheck.MATCH -> State.PUBLISHING
                else -> State.REJECTED
            }
            state==State.PUBLISHING
        }
    }
    @Synchronized fun publicationOutcome(attempt:Attempt,
        result:A0AutoAcquisitionExecutor.PublishResult):Boolean {
        if(current!==attempt || state!=State.PUBLISHING)return false
        state=when(result) {
            A0AutoAcquisitionExecutor.PublishResult.DURABLE -> State.PUBLISHED
            A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK,
            A0AutoAcquisitionExecutor.PublishResult.CANONICAL_REJECTED -> State.STOPPED
            A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN -> State.RECONCILE
        }
        current=null
        return true
    }
    // A timed-out worker may only stop its own attempt, never a later one.
    @Synchronized internal fun stopIfCurrent(attempt:Attempt):Boolean {
        if(current!==attempt)return false
        stop()
        return true
    }

    @Synchronized fun stop() {
        // Only an entered publication boundary can be uncertain.
        if(state==State.PUBLISHING)state=State.RECONCILE
        else if(state in setOf(State.READY,State.CONNECTING,State.ACCEPTED,State.RECEIVED,
                State.INSPECTING,State.VALIDATED,State.RECHECKING))
            state=State.STOPPED
        localObservation=null
        pendingReceipt=null
        current=null
    }
    companion object {
        fun preview(intent:A0CanonicalAcquisitionIntent,
            candidates:List<A0V2SelectionPolicy.Candidate>,peerKeys:List<String>,
            reliability:A0PeerReliabilityEvidence=A0PeerReliabilityEvidence(),
            failedPeers:Set<String> = emptySet(),sampleTruncated:Boolean=false):A0V2AttemptLifecycle {
            val plan=A0V2SourcePlan.preview(intent,candidates,peerKeys,reliability,failedPeers,sampleTruncated)
            return A0V2AttemptLifecycle(plan.indices,intent,candidates)
        }
        /**
         * Catalog-backed shadow entry point. Re-read the independently
         * reconciled edition before retaining a plan and its receipt fence.
         * requestCurrent must be a fast thread-safe in-memory predicate.
         * No peer requests, transfer, or publication authority.
         */
        suspend fun previewCatalog(target:SoulseekBatchPlan.Entry,
            profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
            observed:List<A0ObservedCandidateHandoff.Choice>,
            reader:A0MusicBrainzAcquisitionCatalogReader,
            edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition,
            inventories:List<A0V2RecoveryRound.Inventory> = emptyList(),
            requestCurrent:()->Boolean={true},
            sampleTruncated:Boolean=false):A0V2AttemptLifecycle {
            fun empty()=A0V2AttemptLifecycle(emptyList(),null,emptyList())
            fun valid()=try { requestCurrent() } catch(_:Exception) { false }
            if(!valid() || sampleTruncated || observed.size>512)return empty()
            val prepared=target.prepared ?:return empty()
            val intent=A0V2EvidenceExtractor.intent(target,profile) ?:return empty()
            val snapshot=observed.toList()
            val reference=reader.prepareRecoverySiblings(prepared,edition) ?:return empty()
            if(reader.preflight(listOf(prepared))!=A0MusicBrainzAcquisitionCatalogReader.Preflight.READY)
                return empty()
            if(!valid())return empty()
            val round=A0V2RecoveryRound.evaluate(target,profile,snapshot,reference,inventories)
            val plan=A0V2SourcePlan.order(round.evaluatedCandidates,snapshot.map { it.peerUsername },
                A0PeerReliabilityEvidence(),emptySet(),round.final)
            val position=A0V2ReceivedIdentityGate.PositionRequirement.fromReference(target,reference,edition)
            val fresh=reader.prepareRecoverySiblings(prepared,edition) ?:return empty()
            if(reader.preflight(listOf(prepared))!=A0MusicBrainzAcquisitionCatalogReader.Preflight.READY ||
                !valid() || !A0V2RecoveryRound.sameReference(reference,fresh))return empty()
            return A0V2AttemptLifecycle(plan.indices,intent,round.evaluatedCandidates,position,
                requestCurrent,catalogCurrent={
                    val current=reader.prepareRecoverySiblings(prepared,edition)
                    current!=null && A0V2RecoveryRound.sameReference(reference,current) &&
                        reader.preflight(listOf(prepared))==A0MusicBrainzAcquisitionCatalogReader.Preflight.READY
                })
        }

        fun previewObserved(target:SoulseekBatchPlan.Entry,
            profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
            observed:List<A0ObservedCandidateHandoff.Choice>,
            siblings:List<SoulseekBatchPlan.Entry> = emptyList(),
            inventories:List<A0V2RecoveryRound.Inventory> = emptyList(),
            reliability:A0PeerReliabilityEvidence=A0PeerReliabilityEvidence(),
            failedPeers:Set<String> = emptySet(),sampleTruncated:Boolean=false):A0V2AttemptLifecycle {
            val intent=A0V2EvidenceExtractor.intent(target,profile)
            val round=A0V2RecoveryRound.evaluate(target,profile,observed,siblings,inventories,sampleTruncated)
            val plan=A0V2SourcePlan.order(round.evaluatedCandidates,observed.map { it.peerUsername },
                reliability,failedPeers,round.final)
            val position=A0V2ReceivedIdentityGate.PositionRequirement.fromReference(target,siblings)
            return A0V2AttemptLifecycle(plan.indices,intent,round.evaluatedCandidates,position)
        }
    }
}
