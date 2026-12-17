package com.music.aria.acquisition.a0

/**
 * Counterfactual transport ordering only. Re-evaluates the same observations,
 * never uses an externally supplied winner or lets reliability affect identity.
 * Alternatives must have the exact same claim as the first candidate, not
 * just similar filenames or an alternative encode. No transfer authority.
 */
internal object A0V2SourcePlan {
    data class Report(val indices:List<Int>,val estimatedFirstMillis:Long?,
        val candidateCount:Int) {
        val authorizesTransfer:Boolean get()=false
    }
    fun preview(intent:A0CanonicalAcquisitionIntent,
        candidates:List<A0V2SelectionPolicy.Candidate>,
        peerKeys:List<String>,
        reliability:A0PeerReliabilityEvidence=A0PeerReliabilityEvidence(),
        failedPeers:Set<String> = emptySet(),
        sampleTruncated:Boolean=false):Report {
        return order(candidates,peerKeys,reliability,failedPeers,
            A0V2SelectionPolicy.preview(intent,candidates,sampleTruncated))
    }
    // Used only by the lifecycle's own recovered observation evaluation.
    internal fun order(candidates:List<A0V2SelectionPolicy.Candidate>,peerKeys:List<String>,
        reliability:A0PeerReliabilityEvidence,failedPeers:Set<String>,
        decision:A0V2SelectionPolicy.Decision):Report {
        fun empty()=Report(emptyList(),null,0)
        if(candidates.size!=peerKeys.size || candidates.size>512 ||
            peerKeys.any { it.isBlank() || it.length>256 })return empty()
        if(decision.status!=A0V2SelectionPolicy.Status.PROVISIONAL ||
            decision.assessments.size!=candidates.size)return empty()
        val winner=decision.selectedIndex?.takeIf { it in candidates.indices } ?:return empty()
        val first=candidates[winner]
        val eligible=decision.assessments.indices.filter {
            decision.assessments[it].eligible &&
                candidates[it].availability.tier==A0PeerAvailability.Tier.READY &&
                peerKeys[it] !in failedPeers &&
                A0CandidateClaimClusters.sameClaim(first.claim,candidates[it].claim)
        }
        // Snapshot reliability once per peer; mutable observations cannot
        // change comparator ordering mid-sort. Prefer demonstrated reliability,
        // then short queues and estimated cost; no extra network operations.
        val scores=eligible.map { peerKeys[it] }.distinct()
            .associateWith { reliability.score(it) }
        val order=eligible.sortedWith(compareByDescending<Int> { scores.getValue(peerKeys[it]) }
            .thenBy { candidates[it].availability.queueLength ?: Int.MAX_VALUE }
            .thenBy { A0V2AlternativeEncodePolicy.estimatedMillis(candidates[it]) }
            .thenBy { it })
            .distinctBy { peerKeys[it] }.take(3)
        return Report(order,order.firstOrNull()?.let {
            A0V2AlternativeEncodePolicy.estimatedMillis(candidates[it])
                .takeUnless { cost -> cost==Long.MAX_VALUE }
        },eligible.size)
    }
}
