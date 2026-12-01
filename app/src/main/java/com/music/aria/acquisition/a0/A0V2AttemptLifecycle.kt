package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan

/**
 * Shadow-only sequential attempt lifecycle. No sockets, receipt ownership,
 * publisher or credentials. Only an explicit failure BEFORE acceptance
 * may advance the precomputed exact-claim source order. A lost response
 * is not evidence of pre-acceptance failure.
 */
internal class A0V2AttemptLifecycle private constructor(indices:List<Int>,
    private val intent:A0CanonicalAcquisitionIntent?,
    candidates:List<A0V2SelectionPolicy.Candidate>,
    private val position:A0V2ReceivedIdentityGate.PositionRequirement?=null) {
    private val claims=candidates.map { it.claim }
    enum class State { READY, CONNECTING, ACCEPTED, RECEIVED, VALIDATED, PUBLISHING,
        EXHAUSTED, STOPPED, REJECTED, INCONCLUSIVE, PUBLISHED, RECONCILE }
    class Attempt internal constructor(val candidateIndex:Int) {
        override fun toString()="V2Attempt(redacted)"
    }
    private val order=indices.toList()
    private var next=0
    private var current:Attempt?=null
    var state:State=if(order.isEmpty())State.EXHAUSTED else State.READY
        private set
    val authorizesTransfer:Boolean get()=false
    val attemptsStarted:Int get()=next

    @Synchronized fun begin():Attempt? {
        if(state!=State.READY || next>=order.size)return null
        return Attempt(order[next++]).also { current=it; state=State.CONNECTING }
    }
    @Synchronized fun preAcceptanceFailure(attempt:Attempt):Boolean {
        if(current!==attempt || state!=State.CONNECTING)return false
        current=null
        state=if(next<order.size)State.READY else State.EXHAUSTED
        return true
    }
    @Synchronized fun accepted(attempt:Attempt):Boolean {
        if(current!==attempt || state!=State.CONNECTING)return false
        state=State.ACCEPTED
        return true
    }
    @Synchronized fun received(attempt:Attempt):Boolean {
        if(current!==attempt || state!=State.ACCEPTED)return false
        state=State.RECEIVED
        return true
    }
    // Do not accept a precomputed verdict from another track or receipt.
    @Synchronized fun validate(attempt:Attempt,receiptBytes:Long,actualBytes:Long,
        decoded:A0AutoPostTransferTechnicalGate.Decoded?,
        tags:A0V2ReceivedIdentityGate.Tags?):Boolean {
        if(current!==attempt || state!=State.RECEIVED)return false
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
    @Synchronized fun beginPublication(attempt:Attempt):Boolean {
        if(current!==attempt || state!=State.VALIDATED)return false
        state=State.PUBLISHING
        return true
    }
    @Synchronized fun publicationOutcome(attempt:Attempt,
        result:A0AutoAcquisitionExecutor.PublishResult):Boolean {
        if(current!==attempt || state!=State.PUBLISHING)return false
        state=when(result) {
            A0AutoAcquisitionExecutor.PublishResult.DURABLE -> State.PUBLISHED
            A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK -> State.STOPPED
            A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN -> State.RECONCILE
        }
        current=null
        return true
    }
    @Synchronized fun stop() {
        // Only an entered publication boundary can be uncertain.
        if(state==State.PUBLISHING)state=State.RECONCILE
        else if(state in setOf(State.READY,State.CONNECTING,State.ACCEPTED,State.RECEIVED,State.VALIDATED))
            state=State.STOPPED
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
