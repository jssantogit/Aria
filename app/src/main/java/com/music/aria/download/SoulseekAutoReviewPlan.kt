package com.music.aria.download

import com.music.aria.acquisition.a0.A0AutoBatchExecutor
import com.music.aria.acquisition.a0.A0ObservedCandidateHandoff
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import java.util.Locale

/**
 * An in-memory, read-only view of exactly one completed Soulseek auto attempt.
 *
 * A successful A3 publication is never eligible for another manual transfer.
 * A RECONCILE, CANCELLED or NOT_STARTED state blocks the entire recovery
 * action: the disk/account state must be checked before touching any peer.
 * Peer IDs, remote paths and claims live only in this process-local review plan;
 * credentials are never retained, and no peer data is persisted or logged.
 */
internal class SoulseekAutoReviewPlan private constructor(
    val rows:List<Row>,
    // The quality approved by the original automatic request, not whatever
    // Settings happen to contain after the completed discovery.
    val qualityProfile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot?,
) {
    internal data class Row(
        val entry:SoulseekBatchPlan.Entry,
        val status:A0AutoBatchExecutor.TrackStatus,
        /** Ephemeral peer claims: never Parcelable, never persisted/logged. */
        val candidates:List<A0ObservedCandidateHandoff.Choice> = emptyList(),
    ) {
        override fun toString()="SoulseekAutoReviewRow(redacted)"
    }

    val hasRetainedCandidates:Boolean get() = manualIndices.any {
        rows[it].candidates.isNotEmpty()
    }

    /** Original canonical slot index; disallow already published or uncertain. */
    fun candidatesForManual(originalIndex:Int):
        List<A0ObservedCandidateHandoff.Choice> =
        if(manualAllowed && originalIndex in manualIndices)
            rows[originalIndex].candidates.toList() else emptyList()

    val published:Int = rows.count { it.status==A0AutoBatchExecutor.TrackStatus.PUBLISHED }
    val needsManualReview:Int = rows.count {
        it.status==A0AutoBatchExecutor.TrackStatus.MANUAL_REVIEW
    }
    /** A P/F attempt began; A3 will refuse a second review transfer. */
    val attemptFailures:Int = rows.count {
        it.status==A0AutoBatchExecutor.TrackStatus.ATTEMPT_FAILED
    }
    val needsReconciliation:Int = rows.count {
        it.status==A0AutoBatchExecutor.TrackStatus.RECONCILE
    }
    val cancelled:Int = rows.count {
        it.status==A0AutoBatchExecutor.TrackStatus.CANCELLED
    }
    val notStarted:Int = rows.count {
        it.status==A0AutoBatchExecutor.TrackStatus.NOT_STARTED
    }

    val manualAllowed:Boolean = needsManualReview>0 &&
        needsReconciliation==0 && cancelled==0 && notStarted==0

    val manualIndices:List<Int> = if(manualAllowed)
        rows.indices.filter {
            rows[it].status==A0AutoBatchExecutor.TrackStatus.MANUAL_REVIEW
        } else emptyList()

    val manualEntries:List<SoulseekBatchPlan.Entry> =
        manualIndices.map { rows[it].entry }

    /** The Activity's non-exported Intent must describe this SAME ordered set
     * of remaining slots. Synthetic batch payload IDs are intentionally ignored.
     */
    fun matchesManualPayload(
        originalIndices:List<Int>,
        proposed:List<SoulseekBatchPlan.Entry>,
    ):Boolean {
        if(!manualAllowed || originalIndices!=manualIndices ||
            proposed.size!=manualEntries.size)return false
        return proposed.zip(manualEntries).all { (candidate,canonical) ->
            candidate.query==canonical.query &&
                candidate.album==canonical.album &&
                candidate.durationSeconds==canonical.durationSeconds
        }
    }

    /**
     * Called only after A3 confirms the manual publication. The caller must
     * carry the ORIGINAL slot index, not a moving index into manualEntries.
     * A duplicate acknowledgement or mismatched target is refused.
     */
    fun withManualPublication(
        originalIndex:Int,
        originalQuery:String,
    ):SoulseekAutoReviewPlan? {
        if(!manualAllowed || originalIndex !in manualIndices ||
            rows[originalIndex].entry.query!=originalQuery)return null
        val changed=rows.mapIndexed { index,row ->
            if(index==originalIndex)
                row.copy(status=A0AutoBatchExecutor.TrackStatus.PUBLISHED,
                    candidates=emptyList())
            else row
        }
        return SoulseekAutoReviewPlan(changed,qualityProfile)
    }

    /**
     * A search-only auto attempt may release its durable A3 reservation so
     * a fresh *explicit* user tap can try again. Invalidate an older report
     * before enqueueing that fresh job; otherwise its manual review action
     * could publish audio while the new job is running or after it succeeds.
     */
    fun overlapsAny(next:List<SoulseekBatchPlan.Entry>):Boolean {
        fun norm(s:String?):String=s.orEmpty().trim().lowercase(Locale.ROOT)
            .replace(Regex("\\s+")," ")
        return rows.any { old -> next.any { candidate ->
            old.entry.trackId==candidate.trackId ||
                (norm(old.entry.query)==norm(candidate.query) &&
                    norm(old.entry.album)==norm(candidate.album))
        } }
    }

    override fun toString():String = "SoulseekAutoReviewPlan(redacted)"

    companion object {
        fun from(
            entries:List<SoulseekBatchPlan.Entry>,
            results:List<A0AutoBatchExecutor.TrackStatus>,
            retainedCandidates:Map<Int,List<A0ObservedCandidateHandoff.Choice>> =
                emptyMap(),
            qualityProfile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot?=null,
        ):SoulseekAutoReviewPlan? {
            if(retainedCandidates.keys.any { it !in entries.indices } ||
                retainedCandidates.values.any { it.size>16 } ||
                results.size!=entries.size ||
                !SoulseekAutoQueueAdmission.allows(
                    entries,userRequested=true,optedIn=true,
                    devPilot=true,downloadsAllowed=true))return null
            return SoulseekAutoReviewPlan(
                entries.mapIndexed { index,entry ->
                    val status=results[index]
                    Row(entry.copy(),status,
                        if(status==A0AutoBatchExecutor.TrackStatus.MANUAL_REVIEW)
                            retainedCandidates[index]?.toList().orEmpty()
                        else emptyList())
                },qualityProfile
            )
        }
    }
}
