package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan

/**
 * Read-only comparison of V1's preferred offer and V2's provisional decision
 * over the exact same retained choices. No peer/path/file values escape this
 * adapter, and its result cannot authorize P/F or publication.
 */
internal object A0V2ShadowComparison {
    enum class Agreement {
        SAME_PREFERRED, SAME_V1_ALTERNATIVE, DIFFERENT,
        V1_ABSTAINED, V2_ABSTAINED, BOTH_ABSTAINED,
    }

    data class Report(
        val v1Status:A0AutoCandidateSelectionPolicy.Status,
        val v1Reason:A0AutoCandidateSelectionPolicy.Reason?,
        val status:A0V2SelectionPolicy.Status,
        val reason:A0V2SelectionPolicy.Reason?,
        val offerCount:Int,
        val candidateCount:Int,
        val eligibleCount:Int,
        val conflictCount:Int,
        val unknownCount:Int,
        val recoveryCount:Int,
        val v1PreferredIndex:Int?,
        val v1AlternativeCount:Int,
        val v2SelectedIndex:Int?,
        val agreement:Agreement,
        val alternativeEncode:Boolean,
        val sampleIncomplete:Boolean,
    ) {
        override fun toString()="V2ShadowReport(status=$status,reason=$reason,agreement=$agreement)"
    }

    private const val MAX_SHADOW_OFFERS=128

    fun compare(
        target:SoulseekBatchPlan.Entry,
        siblings:List<SoulseekBatchPlan.Entry>,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        offers:List<A0ObservedCandidateHandoff.Choice>,
        sampleTruncated:Boolean,
        v1:A0AutoCandidateSelectionPolicy.Decision,
    ):Report {
        val intent=runCatching { A0V2EvidenceExtractor.intent(target,profile) }.getOrNull()
        val incomplete=sampleTruncated || offers.size>MAX_SHADOW_OFFERS
        val requirePosition=runCatching {
            A0V2EvidenceExtractor.requiresExplicitPosition(target,siblings)
        }.getOrDefault(true)
        val requireDisc=runCatching {
            A0V2EvidenceExtractor.requiresExplicitDisc(target,siblings)
        }.getOrDefault(true)
        val mapped=if(intent==null || incomplete) emptyList() else offers.take(MAX_SHADOW_OFFERS).mapIndexedNotNull { index,choice ->
            runCatching {
                A0V2EvidenceExtractor.extract(target,intent,choice,
                    requireExplicitPosition=requirePosition,requireExplicitDisc=requireDisc)
            }.getOrNull()?.let { index to it }
        }
        // A dropped/unparseable offer makes the sample incomplete; V2 must
        // abstain rather than silently select from only the parseable subset.
        val effectiveIncomplete=incomplete || (intent!=null && mapped.size!=offers.size)
        val decision=if(intent==null) A0V2SelectionPolicy.Decision(
            A0V2SelectionPolicy.Status.ABSTAIN,A0V2SelectionPolicy.Reason.INVALID_TARGET)
        else A0V2SelectionPolicy.preview(intent,mapped.map { it.second },effectiveIncomplete)

        val v1Indices=if(v1.status==A0AutoCandidateSelectionPolicy.Status.PROVISIONAL)
            v1.sequentialAlternatives.mapNotNull { choice ->
                offers.indexOfFirst { it==choice }.takeIf { it>=0 }
            }.distinct()
        else emptyList()
        val v1Preferred=v1Indices.firstOrNull()
        val v2Selected=decision.selectedIndex?.let { mapped.getOrNull(it)?.first }
        val agreement=when {
            v1Preferred==null && v2Selected==null -> Agreement.BOTH_ABSTAINED
            v1Preferred==null -> Agreement.V1_ABSTAINED
            v2Selected==null -> Agreement.V2_ABSTAINED
            v1Preferred==v2Selected -> Agreement.SAME_PREFERRED
            v2Selected in v1Indices -> Agreement.SAME_V1_ALTERNATIVE
            else -> Agreement.DIFFERENT
        }
        val assessments=decision.assessments
        return Report(
            v1Status=v1.status,v1Reason=v1.reason,
            status=decision.status,reason=decision.reason,
            offerCount=offers.size.coerceIn(0,512),
            candidateCount=mapped.size.coerceIn(0,512),
            eligibleCount=assessments.count { it.eligible }.coerceIn(0,512),
            conflictCount=assessments.count { it.conflicts.isNotEmpty() }.coerceIn(0,512),
            unknownCount=assessments.count { it.unknown.isNotEmpty() }.coerceIn(0,512),
            recoveryCount=decision.recoverIndices.size.coerceIn(0,3),
            v1PreferredIndex=v1Preferred,
            v1AlternativeCount=v1Indices.size.coerceIn(0,512),
            v2SelectedIndex=v2Selected,
            agreement=agreement,
            alternativeEncode=decision.alternativeEncode,
            sampleIncomplete=effectiveIncomplete,
        )
    }
}
