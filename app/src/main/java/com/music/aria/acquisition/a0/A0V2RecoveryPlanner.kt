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
        val groups=linkedMapOf<Pair<String,String>,MutableList<Int>>()
        val technical=mutableListOf<Int>()
        for(index in decision.recoverIndices) {
            val assessment=decision.assessments[index]
            if(assessment.conflicts.isNotEmpty() || assessment.unknown.isEmpty() ||
                A0V2SelectionPolicy.Reason.EXACT_EDITION_UNPROVEN in assessment.unknown)continue
            val choice=observed[index]
            // Never query for recovery of a locked/unavailable source.
            if(choice.peerAvailability.tier==A0PeerAvailability.Tier.UNAVAILABLE)continue
            val folder=choice.remotePath.replace('\\','/').substringBeforeLast('/',"")
            val context=assessment.unknown.any { it in setOf(
                A0V2SelectionPolicy.Reason.ARTIST,A0V2SelectionPolicy.Reason.RELEASE_CONTEXT,
                A0V2SelectionPolicy.Reason.TITLE,A0V2SelectionPolicy.Reason.VERSION) }
            if(context && folder.isNotBlank())
                groups.getOrPut(choice.peerUsername to folder) { mutableListOf() }.add(index)
            else if(!context && assessment.unknown.any { it in setOf(
                    A0V2SelectionPolicy.Reason.QUALITY,A0V2SelectionPolicy.Reason.DURATION) })
                technical.add(index)
        }
        val steps=groups.values.map { Step(it.toList(),Action.INSPECT_CONTEXT) }+
            technical.map { Step(listOf(it),Action.SEEK_TECHNICAL_CLAIMS) }
        return Plan(steps.take(3))
    }
}
