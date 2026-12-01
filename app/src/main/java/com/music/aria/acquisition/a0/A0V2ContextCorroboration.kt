package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Signal
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Reason
import kotlin.math.abs

/**
 * Shadow-only corroboration of release context for a single recording.
 * The caller supplies independently verified canonical sibling slots, never
 * search results or guessed album titles. A folder inventory is still an
 * untrusted declaration, not proof of actual audio or an exact edition.
 *
 * No I/O, no ability to transfer. A positive result can supplement ONLY
 * missing release context. It cannot supply missing artist/title, resolve
 * a version conflict, relax quality or change an exact-edition request.
 */
internal object A0V2ContextCorroboration {
    enum class Status { CORROBORATED, INSUFFICIENT, INVALID, CONTRADICTORY }
    data class Result(val status:Status,val matchedSiblings:Int=0,
        val expectedSiblings:Int=0) {
        val authorizesTransfer:Boolean get()=false
    }
    private fun folder(choice:A0ObservedCandidateHandoff.Choice)=
        choice.remotePath.replace('\\','/').substringBeforeLast('/',"")
    private fun path(choice:A0ObservedCandidateHandoff.Choice)=
        choice.remotePath.replace('\\','/')
    fun evaluate(target:SoulseekBatchPlan.Entry,
        source:A0ObservedCandidateHandoff.Choice,
        siblings:List<SoulseekBatchPlan.Entry>,
        inventory:List<A0ObservedCandidateHandoff.Choice>,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        truncated:Boolean=false,verifiedAlias:A0V2VerifiedTitleAlias?=null):Result {
        val intent=A0V2EvidenceExtractor.intent(target,profile)
            ?:return Result(Status.INVALID)
        val ids=intent.ids ?:return Result(Status.INVALID)
        val release=ids.releaseMbid ?:return Result(Status.INVALID)
        val group=ids.releaseGroupMbid ?:return Result(Status.INVALID)
        if(intent.strictExactRelease || siblings.size !in 3..63 ||
            inventory.size !in 1..128 || truncated || folder(source).isBlank())
            return Result(Status.INVALID)
        val initial=A0V2EvidenceExtractor.extract(target,intent,source,verifiedAlias,
            A0V2EvidenceExtractor.requiresExplicitPosition(target,siblings),
            A0V2EvidenceExtractor.requiresExplicitDisc(target,siblings))
        val assessed=A0V2SelectionPolicy.assess(intent,initial)
        if(assessed.conflicts.isNotEmpty())return Result(Status.CONTRADICTORY)
        if(assessed.unknown!=setOf(Reason.RELEASE_CONTEXT) ||
            initial.identity.title!=Signal.SUPPORTED ||
            initial.identity.artist!=Signal.SUPPORTED)
            return Result(Status.INSUFFICIENT)
        // All slots must belong to the same verified release/group; a
        // repeated recording or ambiguous title cannot inflate coverage.
        val entries=listOf(target)+siblings
        val contexts=entries.map { entry ->
            A0V2EvidenceExtractor.intent(entry,profile) ?:return Result(Status.INVALID)
        }
        if(contexts.any { it.ids?.releaseMbid!=release || it.ids?.releaseGroupMbid!=group ||
                it.requestedAlbum!=intent.requestedAlbum || it.expectedDurationSeconds==null } ||
            contexts.map { it.ids?.recordingMbid }.distinct().size!=entries.size ||
            entries.map { it.trackId }.distinct().size!=entries.size ||
            contexts.map { A0CandidateRank.tokens(it.title) }.distinct().size!=entries.size)
            return Result(Status.INVALID)
        // Exact same peer and full folder; reject contradictory repeated
        // declarations, and require the original target offer in inventory.
        val local=inventory.filter { it.peerUsername==source.peerUsername && folder(it)==folder(source) }
        val byPath=local.groupBy(::path)
        if(byPath.values.any { group -> group.any {
                !A0CandidateClaimClusters.sameClaim(group.first().claim,it.claim) } })
            return Result(Status.CONTRADICTORY)
        val original=byPath[path(source)]?.firstOrNull() ?:return Result(Status.INSUFFICIENT)
        if(!A0CandidateClaimClusters.sameClaim(original.claim,source.claim))
            return Result(Status.CONTRADICTORY)
        val unique=byPath.values.map { it.first() }.filter { path(it)!=path(source) }
        val matches=siblings.mapIndexed { index,slot ->
            val expected=contexts[index+1]
            val otherSlots=entries.filter { it.trackId!=slot.trackId }
            val requirePosition=A0V2EvidenceExtractor.requiresExplicitPosition(slot,otherSlots)
            val requireDisc=A0V2EvidenceExtractor.requiresExplicitDisc(slot,otherSlots)
            unique.filter { candidate ->
                val c=A0V2EvidenceExtractor.extract(slot,expected,candidate,
                    requireExplicitPosition=requirePosition,requireExplicitDisc=requireDisc)
                // This sibling is not being acquired; its bitrate/peer
                // readiness cannot prove or disprove musical identity.
                val duration=c.claim.durationSeconds
                c.identity.title==Signal.SUPPORTED &&
                    c.identity.artist==Signal.SUPPORTED &&
                    c.identity.version!=Signal.CONTRADICTED &&
                    // Missing context is permitted, contradictory slot evidence is not.
                    c.identity.releaseContext!=Signal.CONTRADICTED &&
                    (expected.requestedVersion.isEmpty() || c.identity.version==Signal.SUPPORTED) &&
                    duration!=null && duration in 15..7200 &&
                    abs(duration.toLong()-checkNotNull(expected.expectedDurationSeconds))<=8L
            }.map(::path)
        }
        // Count only unique one-to-one matches; neither an ambiguous slot
        // nor a single file matching two slots can act as corroboration.
        val occurrences=matches.flatten().groupingBy { it }.eachCount()
        val covered=matches.count { it.size==1 && occurrences[it.single()]==1 }
        val positive=covered>=3 && covered*4>=siblings.size*3
        return Result(if(positive)Status.CORROBORATED else Status.INSUFFICIENT,
            covered,siblings.size)
    }
}
