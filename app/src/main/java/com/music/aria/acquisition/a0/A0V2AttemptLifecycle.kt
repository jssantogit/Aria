package com.music.aria.acquisition.a0

/**
 * Shadow-only sequential attempt lifecycle. No sockets, receipt ownership,
 * publisher or credentials. Only an explicit failure BEFORE acceptance
 * may advance the precomputed exact-claim source order. A lost response
 * is not evidence of pre-acceptance failure.
 */
internal class A0V2AttemptLifecycle private constructor(indices:List<Int>) {
    enum class State { READY, CONNECTING, ACCEPTED, RECEIVED, VALIDATED,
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
    @Synchronized fun validated(attempt:Attempt,result:A0V2PostTransferGate.Result):Boolean {
        if(current!==attempt || state!=State.RECEIVED)return false
        state=when(result.status) {
            A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE -> State.VALIDATED
            A0V2PostTransferGate.Status.REJECT -> State.REJECTED
            A0V2PostTransferGate.Status.INCONCLUSIVE -> State.INCONCLUSIVE
        }
        return true
    }
    @Synchronized fun publicationOutcome(attempt:Attempt,
        result:A0AutoAcquisitionExecutor.PublishResult):Boolean {
        if(current!==attempt || state!=State.VALIDATED)return false
        state=when(result) {
            A0AutoAcquisitionExecutor.PublishResult.DURABLE -> State.PUBLISHED
            A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK -> State.STOPPED
            A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN -> State.RECONCILE
        }
        current=null
        return true
    }
    @Synchronized fun stop() {
        // After entering publication validation, an interrupted outcome
        // must be reconciled rather than treated as a failed download.
        if(state==State.VALIDATED)state=State.RECONCILE
        else if(state in setOf(State.READY,State.CONNECTING,State.ACCEPTED,State.RECEIVED))
            state=State.STOPPED
        current=null
    }
    companion object {
        fun preview(intent:A0CanonicalAcquisitionIntent,
            candidates:List<A0V2SelectionPolicy.Candidate>,peerKeys:List<String>,
            reliability:A0PeerReliabilityEvidence=A0PeerReliabilityEvidence(),
            failedPeers:Set<String> = emptySet(),sampleTruncated:Boolean=false):A0V2AttemptLifecycle {
            val plan=A0V2SourcePlan.preview(intent,candidates,peerKeys,reliability,failedPeers,sampleTruncated)
            return A0V2AttemptLifecycle(plan.indices)
        }
    }
}
