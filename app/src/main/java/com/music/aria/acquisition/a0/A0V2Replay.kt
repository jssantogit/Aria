package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan

/**
 * Read-only differential replay. Labels must be independent judgments, never
 * derived from V1/V2 scores or the existence of a peer offer. Unknown labels
 * do not count as correct. A compatible offer left unselected is a coverage
 * opportunity, not proof that abstention was avoidable (availability and
 * competing evidence may still justify it). Raw source handles remain only in caller memory.
 */
internal object A0V2Replay {
    enum class Label { COMPATIBLE, INCOMPATIBLE, UNKNOWN }
    enum class Outcome { CORRECT, WRONG, UNJUDGED, COMPATIBLE_UNSELECTED, NO_COMPATIBLE_KNOWN }
    data class Result(
        val v1:Outcome,val v2:Outcome,val v1Selected:Boolean,val v2Selected:Boolean,
        val compatible:Int,val incompatible:Int,val unknown:Int,
        val v2Recovery:Int,val v2Reason:A0V2SelectionPolicy.Reason?,
        val invalid:Boolean=false,
        val v2RecoveryProbes:Int=0,
        val v2InspectedProbes:Int=0,
        val v2Corroborated:Int=0,
    )
    data class Metrics(val cases:Int,val invalid:Int,val correct:Int,val wrong:Int,
        val unjudged:Int,val compatibleUnselected:Int,val noCompatibleKnown:Int) {
        val judgedSelections:Int get()=correct+wrong
        val precision:Double? get()=if(judgedSelections==0)null else correct.toDouble()/judgedSelections
    }
    fun summarize(results:List<Result>,v2:Boolean):Metrics {
        val valid=results.filterNot { it.invalid }
        val outcomes=valid.map { if(v2)it.v2 else it.v1 }
        return Metrics(results.size,results.size-valid.size,
            outcomes.count { it==Outcome.CORRECT },outcomes.count { it==Outcome.WRONG },
            outcomes.count { it==Outcome.UNJUDGED },outcomes.count { it==Outcome.COMPATIBLE_UNSELECTED },
            outcomes.count { it==Outcome.NO_COMPATIBLE_KNOWN })
    }
    fun evaluate(target:SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        observed:List<A0ObservedCandidateHandoff.Choice>,labels:List<Label>,
        sampleTruncated:Boolean=false,
        siblings:List<SoulseekBatchPlan.Entry> = emptyList(),
        inventories:List<A0V2RecoveryRound.Inventory> = emptyList()):Result {
        val intent=A0V2EvidenceExtractor.intent(target,profile)
        val seen=HashMap<Pair<String,String>,A0CandidateClaimClusters.Claim>()
        val contradictory=observed.size<=512 && observed.any {
            val prior=seen.putIfAbsent(it.peerUsername to it.remotePath,it.claim)
            prior!=null && !A0CandidateClaimClusters.sameClaim(prior,it.claim)
        }
        if(intent==null || labels.size!=observed.size || observed.size>512 ||
            sampleTruncated || contradictory)
            return Result(Outcome.NO_COMPATIBLE_KNOWN,Outcome.NO_COMPATIBLE_KNOWN,
                false,false,0,0,0,0,null,invalid=true)
        val v1=A0AutoCandidateSelectionPolicy.preview(target,observed,profile)
        val first=v1.sequentialAlternatives.firstOrNull()
        val index=first?.let { source -> observed.indexOfFirst { it===source } }
            ?.takeIf { it>=0 }
        val round=A0V2RecoveryRound.evaluate(target,profile,observed,siblings,inventories)
        val v2=round.final
        val compatible=labels.count { it==Label.COMPATIBLE }
        fun outcome(index:Int?):Outcome=when(index?.let(labels::get)) {
            Label.COMPATIBLE -> Outcome.CORRECT
            Label.INCOMPATIBLE -> Outcome.WRONG
            Label.UNKNOWN -> Outcome.UNJUDGED
            null -> if(compatible>0)Outcome.COMPATIBLE_UNSELECTED else Outcome.NO_COMPATIBLE_KNOWN
        }
        return Result(outcome(index),outcome(v2.selectedIndex),index!=null,v2.selectedIndex!=null,
            compatible,labels.count { it==Label.INCOMPATIBLE },labels.count { it==Label.UNKNOWN },
            round.initial.recoverIndices.size,v2.reason,
            v2RecoveryProbes=round.planned,v2InspectedProbes=round.inspected,
            v2Corroborated=round.corroborated)
    }
}
