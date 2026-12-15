package com.music.aria.acquisition.a0

/**
 * Read-only recovery plan. Does not perform a query, connect to a peer,
 * or give transfer authority. Repeated observations of the same folder
 * consume one contextual probe, and only the current request can use it.
 */
internal object A0V2RecoveryPlanner {
    enum class Action { INSPECT_CONTEXT, SEEK_TECHNICAL_CLAIMS }
    data class Step(val candidateIndices:List<Int>,val action:Action)
    data class Plan(val steps:List<Step>) {
        val authorizesNetwork:Boolean get()=false
    }
    fun plan(decision:A0V2SelectionPolicy.Decision,
        observed:List<A0ObservedCandidateHandoff.Choice>):Plan {
        if(decision.status!=A0V2SelectionPolicy.Status.RECOVER_EVIDENCE ||
            observed.size>512 || decision.assessments.size!=observed.size ||
            decision.recoverIndices.size>3 ||
            decision.recoverIndices.distinct().size!=decision.recoverIndices.size ||
            decision.recoverIndices.any { it !in observed.indices })return Plan(emptyList())
        // The decision's three indices are a shortlist, not three
        // independent network probes. Group the entire ranked snapshot
        // before applying the probe budget, retaining at most three
        // candidates per probe (nine per round). No additional I/O.
        val prioritized=A0V2SelectionPolicy.recoveryPriority(
            decision.assessments,observed.map { it.peerAvailability })
        if(prioritized.take(3)!=decision.recoverIndices)return Plan(emptyList())
        val groups=linkedMapOf<Pair<String,String>,MutableList<Int>>()
        val technical=linkedMapOf<Pair<String,String>,Int>()
        for(index in prioritized) {
            val assessment=decision.assessments[index]
            if(assessment.conflicts.isNotEmpty() || assessment.unknown.isEmpty() ||
                A0V2SelectionPolicy.Reason.EXACT_EDITION_UNPROVEN in assessment.unknown)continue
            val choice=observed[index]
            // Never query for recovery of a locked/unavailable source.
            if(choice.peerAvailability.tier==A0PeerAvailability.Tier.UNAVAILABLE)continue
            val folder=choice.remotePath.replace('\\','/').substringBeforeLast('/',"")
            // Corroboration can resolve ONLY release context, and requires
            // every other gate to be independently satisfied. Do not spend
            // the limited folder budget on identity/version/quality gaps.
            val context=assessment.unknown==setOf(A0V2SelectionPolicy.Reason.RELEASE_CONTEXT)
            val technicalOnly=assessment.unknown.all { it in setOf(
                A0V2SelectionPolicy.Reason.QUALITY,A0V2SelectionPolicy.Reason.DURATION) }
            if(context && folder.isNotBlank()) {
                val key=choice.peerUsername to folder
                val indices=groups[key] ?:if(groups.size<3)
                    mutableListOf<Int>().also { groups[key]=it } else null
                if(indices!=null && indices.size<3)indices.add(index)
            } else if(technicalOnly) {
                // A technical-only step is a future observation request,
                // not an implemented network probe or a positive verdict.
                val key=choice.peerUsername to choice.remotePath.replace('\\','/')
                if(technical.size<3)technical.putIfAbsent(key,index)
            }
        }
        val steps=groups.values.map { Step(it.toList(),Action.INSPECT_CONTEXT) }+
            technical.values.map { Step(listOf(it),Action.SEEK_TECHNICAL_CLAIMS) }
        return Plan(steps.take(3))
    }
}
