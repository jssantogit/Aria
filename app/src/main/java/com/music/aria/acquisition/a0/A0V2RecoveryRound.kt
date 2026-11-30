package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Signal

/**
 * One bounded, read-only recovery round on the SAME candidate snapshot.
 * A supplied inventory represents an observation already obtained by an
 * authorized caller, not a request to browse the network. Never adds a
 * new target candidate from an inventory or treats it as audio proof.
 */
internal object A0V2RecoveryRound {
    class Inventory(
        val anchorIndex:Int,
        choices:List<A0ObservedCandidateHandoff.Choice>,
        val truncated:Boolean=false,
    ) {
        val choices=choices.toList()
        override fun toString()="V2Inventory(redacted)"
    }
    data class Report(
        val initial:A0V2SelectionPolicy.Decision,
        val final:A0V2SelectionPolicy.Decision,
        val planned:Int,
        val inspected:Int,
        val corroborated:Int,
        val contradictory:Int,
        internal val evaluatedCandidates:List<A0V2SelectionPolicy.Candidate> = emptyList(),
    ) {
        val authorizesTransfer:Boolean get()=false
    }
    private fun folder(choice:A0ObservedCandidateHandoff.Choice)=
        choice.peerUsername to choice.remotePath.replace('\\','/').substringBeforeLast('/',"")

    fun evaluate(target:SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        observed:List<A0ObservedCandidateHandoff.Choice>,
        siblings:List<SoulseekBatchPlan.Entry> = emptyList(),
        inventories:List<Inventory> = emptyList(),
        sampleTruncated:Boolean=false):Report {
        val intent=A0V2EvidenceExtractor.intent(target,profile)
        val seen=HashMap<Pair<String,String>,A0CandidateClaimClusters.Claim>()
        val contradictory=observed.size<=512 && observed.any {
            val key=it.peerUsername to it.remotePath.replace('\\','/')
            val previous=seen.putIfAbsent(key,it.claim)
            previous!=null && !A0CandidateClaimClusters.sameClaim(previous,it.claim)
        }
        if(intent==null || observed.size>512 || sampleTruncated || contradictory) {
            val reason=if(intent==null)A0V2SelectionPolicy.Reason.INVALID_TARGET
                else A0V2SelectionPolicy.Reason.INCOMPLETE_SAMPLE
            val stop=A0V2SelectionPolicy.Decision(A0V2SelectionPolicy.Status.ABSTAIN,reason)
            return Report(stop,stop,0,0,0,if(contradictory)1 else 0)
        }
        val original=observed.map { A0V2EvidenceExtractor.extract(target,intent,it) }
        val initial=A0V2SelectionPolicy.preview(intent,original)
        val steps=A0V2RecoveryPlanner.plan(initial,observed).steps
        if(steps.isEmpty() || inventories.isEmpty() || inventories.size>3)
            return Report(initial,initial,steps.size,0,0,0,original.toList())
        if(inventories.any { it.anchorIndex !in observed.indices || it.choices.size>128 } ||
            inventories.map { folder(observed[it.anchorIndex]) }.distinct().size!=inventories.size)
            return Report(initial,initial,steps.size,0,0,0,original.toList())
        val updated=original.toMutableList()
        var inspected=0
        var corroborated=0
        var conflicts=0
        for(step in steps) {
            if(step.action!=A0V2RecoveryPlanner.Action.INSPECT_CONTEXT)continue
            val anchor=step.candidateIndices.first()
            val inventory=inventories.singleOrNull {
                it.anchorIndex in step.candidateIndices &&
                    folder(observed[it.anchorIndex])==folder(observed[anchor])
            } ?:continue
            if(inventory.truncated)continue
            inspected++
            for(index in step.candidateIndices) {
                val result=A0V2ContextCorroboration.evaluate(target,observed[index],siblings,
                    inventory.choices,profile)
                when(result.status) {
                    A0V2ContextCorroboration.Status.CORROBORATED -> {
                        val c=original[index]
                        updated[index]=A0V2SelectionPolicy.Candidate(c.claim,
                            c.identity.copy(releaseContext=Signal.SUPPORTED),c.availability)
                        corroborated++
                    }
                    A0V2ContextCorroboration.Status.CONTRADICTORY -> conflicts++
                    else -> Unit
                }
            }
        }
        // A conflicting inventory must not permit selection from a partial
        // or internally inconsistent snapshot. No second recovery round.
        val final=if(conflicts>0)
            A0V2SelectionPolicy.Decision(A0V2SelectionPolicy.Status.ABSTAIN,
                A0V2SelectionPolicy.Reason.INCOMPLETE_SAMPLE)
            else A0V2SelectionPolicy.preview(intent,updated)
        return Report(initial,final,steps.size,inspected,corroborated,conflicts,updated.toList())
    }
}
