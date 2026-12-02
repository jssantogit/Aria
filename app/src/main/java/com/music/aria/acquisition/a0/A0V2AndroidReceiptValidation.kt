package com.music.aria.acquisition.a0

import android.os.Looper
import java.io.File

/**
 * Shadow-only composition of the real Android readers, bracketed by
 * observed-byte integrity checks. No independent recording fingerprint,
 * no write ownership lock, and no publication or transfer authority.
 */
internal object A0V2AndroidReceiptValidation {
    enum class Status { OBSERVED, INTEGRITY_FAILED, CANCELLED }
    enum class Recheck { MATCH, NOT_COMPATIBLE, RECEIPT_MISMATCH, INTEGRITY_FAILED, CANCELLED }
    class Result internal constructor(val status:Status,
        val before:A0V2ReceiptIntegrity.Status,
        val after:A0V2ReceiptIntegrity.Status?,
        val verdict:A0V2PostTransferGate.Result?,
        private val observedReceipt:A0VerifiedByteStager.Receipt?=null,
        private val privateDirectory:File?=null) {
        val authorizesPublication:Boolean get()=false
        // A failed integrity check or cancelled observation permanently
        // invalidates this diagnostic result. A fresh observation is required.
        // This latch does not replace exclusive ownership of the staged file.
        private var invalidated:Recheck?=null
        override fun toString()="ReceiptValidation(status=$status)"
        /**
         * A diagnostic fence, not a permit or a publisher. The owner must
         * maintain exclusive staging access through the actual publication.
         * Never substitute another receipt, even with equal bytes or tags.
         */
        @Synchronized fun recheckBeforePublication(receipt:A0VerifiedByteStager.Receipt,
            cancelled:()->Boolean={false}):Recheck {
            check(Looper.myLooper()!=Looper.getMainLooper())
            invalidated?.let { return it }
            if(cancelled() || Thread.currentThread().isInterrupted) {
                invalidated=Recheck.CANCELLED
                return Recheck.CANCELLED
            }
            if(status!=Status.OBSERVED || before!=A0V2ReceiptIntegrity.Status.MATCH ||
                after!=A0V2ReceiptIntegrity.Status.MATCH ||
                verdict?.status!=A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE)
                return Recheck.NOT_COMPATIBLE
            if(observedReceipt!==receipt)return Recheck.RECEIPT_MISMATCH
            val root=privateDirectory ?:return Recheck.INTEGRITY_FAILED
            val integrity=A0V2ReceiptIntegrity.verify(receipt,root,cancelled)
            val outcome=when {
                integrity==A0V2ReceiptIntegrity.Status.CANCELLED ||
                    cancelled() || Thread.currentThread().isInterrupted -> Recheck.CANCELLED
                integrity==A0V2ReceiptIntegrity.Status.MATCH -> Recheck.MATCH
                else -> Recheck.INTEGRITY_FAILED
            }
            if(outcome!=Recheck.MATCH)invalidated=outcome
            return outcome
        }
    }
    fun inspect(intent:A0CanonicalAcquisitionIntent,extension:String,
        receipt:A0VerifiedByteStager.Receipt,privateDirectory:File,
        cancelled:()->Boolean={false}):Result =
        inspectBound(intent,extension,receipt,privateDirectory,null,cancelled)

    /** Shadow receipt inspection retaining the immutable canonical request.
     * Caller supplies the same reference as the preceding selection. This
     * does not fetch providers or independently verify reference provenance.
     */
    fun inspectCanonical(target:com.music.aria.download.SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        siblings:List<com.music.aria.download.SoulseekBatchPlan.Entry>,
        extension:String,selectedClaim:A0CandidateClaimClusters.Claim,
        receipt:A0VerifiedByteStager.Receipt,privateDirectory:File,
        edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition?=null,
        cancelled:()->Boolean={false}):Result? {
        val prepared=target.prepared ?:return null
        if(A0V2EvidenceExtractor.intent(target,profile)!==prepared.intent)return null
        val position=A0V2ReceivedIdentityGate.PositionRequirement.fromReference(target,siblings,edition)
        return inspectBound(prepared.intent,extension,receipt,privateDirectory,
            position,cancelled,selectedClaim)
    }

    /** An explicitly reconciled alias cohort's selected declaration and
     * private receipt. No generic alias expansion or transfer authority. */
    fun inspectCanonicalAlias(target:com.music.aria.download.SoulseekBatchPlan.Entry,
        profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition,
        alias:A0V2VerifiedTitleAlias,selectedClaim:A0CandidateClaimClusters.Claim,
        receipt:A0VerifiedByteStager.Receipt,privateDirectory:File,
        cancelled:()->Boolean={false}):Result? {
        val prepared=target.prepared ?:return null
        if(A0V2EvidenceExtractor.intent(target,profile)!==prepared.intent)return null
        val position=A0V2ReceivedIdentityGate.PositionRequirement.fromAlias(target,edition,alias)
            ?:return null
        return inspectBound(prepared.intent,selectedClaim.format,receipt,privateDirectory,
            position,cancelled,selectedClaim)
    }

    /** Lifecycle-only local observation, retaining the exact selected claim. */
    internal fun inspectAttempt(intent:A0CanonicalAcquisitionIntent,
        selectedClaim:A0CandidateClaimClusters.Claim,
        position:A0V2ReceivedIdentityGate.PositionRequirement?,
        receipt:A0VerifiedByteStager.Receipt,privateDirectory:File,
        cancelled:()->Boolean):Result =
        inspectBound(intent,selectedClaim.format,receipt,privateDirectory,position,cancelled,selectedClaim)

    private fun inspectBound(intent:A0CanonicalAcquisitionIntent,extension:String,
        receipt:A0VerifiedByteStager.Receipt,privateDirectory:File,
        position:A0V2ReceivedIdentityGate.PositionRequirement?,
        cancelled:()->Boolean,
        selectedClaim:A0CandidateClaimClusters.Claim?=null):Result {
        check(Looper.myLooper()!=Looper.getMainLooper())
        fun stop(s:A0V2ReceiptIntegrity.Status,before:A0V2ReceiptIntegrity.Status,
            after:A0V2ReceiptIntegrity.Status?=null)=Result(
            if(s==A0V2ReceiptIntegrity.Status.CANCELLED)Status.CANCELLED
            else Status.INTEGRITY_FAILED,before,after,null)
        // Cancellation is sticky across the entire inspection, even if
        // a native reader catches an error or the caller's signal clears.
        var cancelledDuringInspection=false
        fun stopped():Boolean {
            if(!cancelledDuringInspection)
                cancelledDuringInspection=cancelled() || Thread.currentThread().isInterrupted
            return cancelledDuringInspection
        }
        val before=A0V2ReceiptIntegrity.verify(receipt,privateDirectory,::stopped)
        if(before!=A0V2ReceiptIntegrity.Status.MATCH)return stop(before,before)
        if(stopped())return stop(A0V2ReceiptIntegrity.Status.CANCELLED,before)
        val decoded=A0AndroidAudioTechnicalProbe.inspect(receipt.file,extension,isCancelled=::stopped)
        if(stopped())return stop(A0V2ReceiptIntegrity.Status.CANCELLED,before)
        val tags=A0V2AndroidReceivedTagProbe.read(receipt,::stopped)
        if(stopped())return stop(A0V2ReceiptIntegrity.Status.CANCELLED,before)
        val after=A0V2ReceiptIntegrity.verify(receipt,privateDirectory,::stopped)
        if(after!=A0V2ReceiptIntegrity.Status.MATCH)return stop(after,before,after)
        if(stopped())return stop(A0V2ReceiptIntegrity.Status.CANCELLED,before,after)
        val verdict=A0V2PostTransferGate.assess(intent,extension,receipt.byteCount,
            receipt.file.length(),decoded,tags,position,selectedClaim)
        if(stopped())return stop(A0V2ReceiptIntegrity.Status.CANCELLED,before,after)
        return Result(Status.OBSERVED,before,after,verdict,
            if(verdict.status==A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE)receipt else null,
            if(verdict.status==A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE)privateDirectory else null)
    }
}
