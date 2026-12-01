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

    /**
     * Catalog-backed entry point for future recovery integration. Legacy
     * evaluate() remains the pure synthetic replay seam. The caller supplies
     * an independently verified complete edition crosswalk; never accept a
     * hand-picked sibling list here. No provider/peer I/O in this method.
     */
    suspend fun evaluateCatalog(target:SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        observed:List<A0ObservedCandidateHandoff.Choice>,
        reader:A0MusicBrainzAcquisitionCatalogReader,
        edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition,
        inventories:List<Inventory> = emptyList(),
        sampleTruncated:Boolean=false):Report {
        fun invalid():Report {
            val stop=A0V2SelectionPolicy.Decision(A0V2SelectionPolicy.Status.ABSTAIN,
                A0V2SelectionPolicy.Reason.INVALID_TARGET)
            return Report(stop,stop,0,0,0,0)
        }
        val prepared=target.prepared ?:return invalid()
        if(!target.canonicalMetadataMatches() || !target.matchesQuality(profile))return invalid()
        val reference=reader.prepareRecoverySiblings(prepared,edition) ?:return invalid()
        val result=evaluate(target,profile,observed,reference,inventories,sampleTruncated)
        val fresh=reader.prepareRecoverySiblings(prepared,edition) ?:return invalid()
        if(!sameReference(reference,fresh))return invalid()
        return result
    }

    /**
     * Canonical cohort experiment, with an optional independently bound alias.
     * Only an independently supplied
     * full crosswalk validated against the local graph may bind a position.
     * Re-evaluate the original observed choices; no caller-supplied scores,
     * folder probes, transport or production decision.
     */
    suspend fun evaluateCanonicalCohortCatalog(target:SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        observed:List<A0ObservedCandidateHandoff.Choice>,
        reader:A0MusicBrainzAcquisitionCatalogReader,
        edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition,
        requestCurrent:()->Boolean,
        sampleTruncated:Boolean=false,
        verifiedAlias:A0V2VerifiedTitleAlias?=null):A0V2LosslessCohortAudit.Result {
        fun stop()=A0V2LosslessCohortAudit.Result(null,A0V2LosslessCohortAudit.Reason.NOT_APPLICABLE)
        val prepared=target.prepared ?:return stop()
        val position=prepared.trackNumber?.takeIf { it>0 } ?:return stop()
        if(!requestCurrent() || sampleTruncated || observed.size !in 2..512 ||
            prepared.mediumNumber!=1 || !target.canonicalMetadataMatches() ||
            !target.matchesQuality(profile) || edition.slots.size !in 4..64 ||
            edition.slots.map { it.trackNumber }!=(1..edition.slots.size).toList() ||
            edition.slots.any { it.mediumNumber!=1 } ||
            edition.slots.getOrNull(position-1)?.recordingMbid!=prepared.intent.ids?.recordingMbid)
            return stop()
        if(verifiedAlias!=null && (!verifiedAlias.matchesEdition(edition) ||
            verifiedAlias.singleDiscPositionFor(target)!=position))return stop()
        val snapshot=observed.toList()
        val reference=reader.prepareRecoverySiblings(prepared,edition) ?:return stop()
        if(!requestCurrent())return stop()
        val report=evaluate(target,profile,snapshot,siblings=reference,verifiedAlias=verifiedAlias)
        if(report.final.reason!=A0V2SelectionPolicy.Reason.AMBIGUOUS_CLAIMS ||
            report.evaluatedCandidates.size!=snapshot.size || !requestCurrent())return stop()
        val inputs=snapshot.mapIndexed { i,choice ->
            A0V2LosslessCohortAudit.Offer(report.evaluatedCandidates[i],choice.remotePath)
        }
        val peers=snapshot.map { it.peerUsername }
        val result=if(verifiedAlias==null)
            A0V2LosslessCohortAudit.evaluateCanonicalPosition(prepared.intent,inputs,peers,position)
        else A0V2LosslessCohortAudit.evaluateCanonicalContext(target,verifiedAlias,inputs,peers)
        val fresh=reader.prepareRecoverySiblings(prepared,edition) ?:return stop()
        if(!requestCurrent() || !sameReference(reference,fresh))return stop()
        return result
    }

    internal fun sameReference(reference:List<SoulseekBatchPlan.Entry>,
        fresh:List<SoulseekBatchPlan.Entry>):Boolean {
        fun same(a:SoulseekBatchPlan.Entry,b:SoulseekBatchPlan.Entry):Boolean {
            val x=a.prepared ?:return false
            val y=b.prepared ?:return false
            return a.trackId==b.trackId && a.query==b.query && a.album==b.album &&
                a.durationSeconds==b.durationSeconds &&
                x.intent.ids?.recordingMbid==y.intent.ids?.recordingMbid &&
                x.intent.ids?.releaseMbid==y.intent.ids?.releaseMbid &&
                x.intent.ids?.releaseGroupMbid==y.intent.ids?.releaseGroupMbid &&
                x.intent.title==y.intent.title && x.intent.artistCredits==y.intent.artistCredits &&
                x.intent.requestedVersion==y.intent.requestedVersion &&
                x.compatibilityRecordingIds==y.compatibilityRecordingIds &&
                x.mediumNumber==y.mediumNumber && x.trackNumber==y.trackNumber
        }
        return reference.size==fresh.size && reference.zip(fresh).all { (a,b)->same(a,b) }
    }

    /** Explicit, experimental, read-only entry point. No automatic activation.
     * A verified reference must exist before opening a peer connection.
     * The caller owns the current request and the transport lifetime.
     */
    suspend fun recoverCatalog(target:SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        observed:List<A0ObservedCandidateHandoff.Choice>,
        reader:A0MusicBrainzAcquisitionCatalogReader,
        edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition,
        transport:A0FreshPeerFolderTransport,
        requestCurrent:()->Boolean,
        sampleTruncated:Boolean=false,
        verifiedAlias:A0V2VerifiedTitleAlias?=null):Report {
        return recoverCatalogAudited(target,profile,observed,reader,edition,
            requestCurrent,sampleTruncated,verifiedAlias) { index,source,slots,current ->
            transport.inspectInventory(index,source,slots) { !current() }
        }
    }

    /** Same database and cancellation fences as the transport wrapper.
     * An injectable read-only observation permits a deterministic stale
     * reference test, without a real peer or an authenticated account.
     */
    internal suspend fun recoverCatalogAudited(target:SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        observed:List<A0ObservedCandidateHandoff.Choice>,
        reader:A0MusicBrainzAcquisitionCatalogReader,
        edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition,
        requestCurrent:()->Boolean,
        sampleTruncated:Boolean=false,
        verifiedAlias:A0V2VerifiedTitleAlias?=null,
        probe:(Int,A0ObservedCandidateHandoff.Choice,List<SoulseekBatchPlan.Entry>,()->Boolean)->A0V2FolderInventoryAudit.Result?,
    ):Report {
        val snapshot=observed.toList()
        val baseline=evaluate(target,profile,snapshot,sampleTruncated=sampleTruncated,
            verifiedAlias=verifiedAlias)
        if(!requestCurrent() || (verifiedAlias!=null &&
            (!verifiedAlias.matchesEdition(edition) || verifiedAlias.queryFor(target)==null)))
            return blocked(baseline)
        val prepared=target.prepared ?:return blocked(baseline)
        if(!target.canonicalMetadataMatches() || !target.matchesQuality(profile))
            return blocked(baseline)
        val reference=reader.prepareRecoverySiblings(prepared,edition) ?:return blocked(baseline)
        val result=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val scope=coroutineContext
            fun current()=scope[kotlinx.coroutines.Job]?.isActive!=false && requestCurrent()
            recoverAudited(target,profile,snapshot,reference,::current,sampleTruncated,verifiedAlias) { index,source,slots ->
                probe(index,source,slots,::current)
            }
        }
        if(!requestCurrent())return blocked(result)
        val fresh=reader.prepareRecoverySiblings(prepared,edition) ?:return blocked(result)
        if(!requestCurrent() || !sameReference(reference,fresh))return blocked(result)
        return result
    }

    private fun blocked(report:Report,inspected:Int=report.inspected,
        contradictions:Int=report.contradictory):Report =
        report.copy(final=A0V2SelectionPolicy.Decision(A0V2SelectionPolicy.Status.ABSTAIN,
            A0V2SelectionPolicy.Reason.INCOMPLETE_SAMPLE),inspected=inspected,
            corroborated=0,contradictory=contradictions,evaluatedCandidates=emptyList())

    /** Deterministic orchestration seam for offline tests. The callback is
     * invoked once per planned contextual folder, never for technical steps.
     * No partial recovery may become a positive selection.
     */
    internal fun recoverAudited(target:SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        observed:List<A0ObservedCandidateHandoff.Choice>,
        siblings:List<SoulseekBatchPlan.Entry>,
        requestCurrent:()->Boolean,
        sampleTruncated:Boolean=false,
        verifiedAlias:A0V2VerifiedTitleAlias?=null,
        probe:(Int,A0ObservedCandidateHandoff.Choice,List<SoulseekBatchPlan.Entry>)->A0V2FolderInventoryAudit.Result?,
    ):Report {
        val snapshot=observed.toList()
        val slots=listOf(target)+siblings
        val baseline=evaluate(target,profile,snapshot,siblings=siblings,
            sampleTruncated=sampleTruncated,verifiedAlias=verifiedAlias)
        if(!requestCurrent())return blocked(baseline)
        if(baseline.initial.status!=A0V2SelectionPolicy.Status.RECOVER_EVIDENCE)return baseline
        val intent=A0V2EvidenceExtractor.intent(target,profile) ?:return blocked(baseline)
        val contexts=slots.map { A0V2EvidenceExtractor.intent(it,profile) ?:return blocked(baseline) }
        if(intent.strictExactRelease || intent.ids?.releaseMbid==null ||
            intent.ids?.releaseGroupMbid==null || slots.size !in 4..64 ||
            slots.map { it.trackId }.distinct().size!=slots.size ||
            contexts.map { it.ids?.recordingMbid }.distinct().size!=slots.size ||
            contexts.map { A0CandidateRank.tokens(it.title) }.distinct().size!=slots.size ||
            contexts.any { it.strictExactRelease || it.ids?.recordingMbid==null ||
                it.ids?.releaseMbid!=intent.ids?.releaseMbid ||
                it.ids?.releaseGroupMbid!=intent.ids?.releaseGroupMbid ||
                it.requestedAlbum!=intent.requestedAlbum || it.expectedDurationSeconds==null })
            return blocked(baseline)
        val steps=A0V2RecoveryPlanner.plan(baseline.initial,snapshot).steps
            .filter { it.action==A0V2RecoveryPlanner.Action.INSPECT_CONTEXT }
        val inventories=mutableListOf<Inventory>()
        for(step in steps) {
            if(!requestCurrent())return blocked(baseline,inventories.size)
            val index=step.candidateIndices.first()
            val source=snapshot[index]
            val audit=probe(index,source,slots)
            if(!requestCurrent())return blocked(baseline,inventories.size)
            val inventory=audit?.inventory
            if(audit?.status!=A0V2FolderInventoryAudit.Status.COMPLETE_RELEVANT_SAMPLE ||
                inventory==null || inventory.anchorIndex!=index || inventory.truncated)
                return blocked(baseline,inventories.size,
                    if(audit?.status==A0V2FolderInventoryAudit.Status.CONTRADICTORY)1 else 0)
            // All previously observed claims for the same folder must be
            // present, even if the shortlist used only one as its anchor.
            val path:(A0ObservedCandidateHandoff.Choice)->String={ it.remotePath.replace('\\','/') }
            val retained=inventory.choices.associateBy(path)
            val local=snapshot.filter { folder(it)==folder(source) }
            if(local.any { original ->
                val fresh=retained[path(original)]
                fresh==null || fresh.peerUsername!=original.peerUsername ||
                    !A0CandidateClaimClusters.sameClaim(original.claim,fresh.claim)
            })return blocked(baseline,inventories.size)
            inventories.add(inventory)
        }
        if(!requestCurrent())return blocked(baseline,inventories.size)
        return evaluate(target,profile,snapshot,siblings,inventories,sampleTruncated,verifiedAlias)
    }

    fun evaluate(target:SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        observed:List<A0ObservedCandidateHandoff.Choice>,
        siblings:List<SoulseekBatchPlan.Entry> = emptyList(),
        inventories:List<Inventory> = emptyList(),
        sampleTruncated:Boolean=false,
        verifiedAlias:A0V2VerifiedTitleAlias?=null):Report {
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
        val requirePosition=A0V2EvidenceExtractor.requiresExplicitPosition(target,siblings)
        val requireDisc=A0V2EvidenceExtractor.requiresExplicitDisc(target,siblings)
        val original=observed.map {
            A0V2EvidenceExtractor.extract(target,intent,it,verifiedAlias,requirePosition,requireDisc)
        }
        val initial=A0V2SelectionPolicy.preview(intent,original)
        val steps=A0V2RecoveryPlanner.plan(initial,observed).steps
        val baseline=Report(initial,initial,steps.size,0,0,0,original.toList())
        if(inventories.isEmpty())return baseline
        val contextual=steps.filter { it.action==A0V2RecoveryPlanner.Action.INSPECT_CONTEXT }
        // Offline replays and live recovery must enforce the same budget.
        // An omitted folder is not an unsuccessful-but-complete observation.
        if(inventories.size!=contextual.size || inventories.size>3 ||
            inventories.any { it.anchorIndex !in observed.indices || it.choices.size>128 ||
                it.truncated } ||
            inventories.map { folder(observed[it.anchorIndex]) }.distinct().size!=inventories.size ||
            contextual.any { step -> inventories.none { it.anchorIndex==step.candidateIndices.first() } })
            return blocked(baseline)
        val updated=original.toMutableList()
        var inspected=0
        var corroborated=0
        var conflicts=0
        for(step in steps) {
            if(step.action!=A0V2RecoveryPlanner.Action.INSPECT_CONTEXT)continue
            val anchor=step.candidateIndices.first()
            val inventory=inventories.singleOrNull { it.anchorIndex==anchor }
                ?:return blocked(baseline,inspected)
            val sourceFolder=folder(observed[anchor])
            if(inventory.choices.any { folder(it)!=sourceFolder })
                return blocked(baseline,inspected)
            val claims=inventory.choices.groupBy { it.remotePath.replace('\\','/') }
            if(claims.values.any { samePath -> samePath.any {
                    !A0CandidateClaimClusters.sameClaim(samePath.first().claim,it.claim) } })
                return blocked(baseline,inspected,1)
            if(observed.filter { folder(it)==sourceFolder }.any { original ->
                val retained=claims[original.remotePath.replace('\\','/')]?.firstOrNull()
                retained==null || !A0CandidateClaimClusters.sameClaim(original.claim,retained.claim)
            })return blocked(baseline,inspected)
            inspected++
            for(index in step.candidateIndices) {
                val result=A0V2ContextCorroboration.evaluate(target,observed[index],siblings,
                    inventory.choices,profile,verifiedAlias=verifiedAlias)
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
        if(conflicts>0)return blocked(baseline,inspected,conflicts)
        val final=A0V2SelectionPolicy.preview(intent,updated)
        return Report(initial,final,steps.size,inspected,corroborated,0,updated.toList())
    }
}
