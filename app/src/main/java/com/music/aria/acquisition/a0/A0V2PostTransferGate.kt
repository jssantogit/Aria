package com.music.aria.acquisition.a0

/**
 * Composes the actual-file technical and embedded-tag assessments, using
 * the SAME immutable quality/identity request. This remains a shadow
 * verdict: no publication, canonical ID assignment, or acoustic proof.
 * The caller must obtain both observations from the same private receipt.
 */
internal object A0V2PostTransferGate {
    enum class Status { PROVISIONALLY_COMPATIBLE, INCONCLUSIVE, REJECT }
    enum class ClaimStatus { NOT_BOUND, CONSISTENT, INCONCLUSIVE, REJECT }
    enum class ClaimReason { BYTE_COUNT, FORMAT, DURATION, SAMPLE_RATE, BIT_DEPTH,
        DURATION_UNOBSERVED, SAMPLE_RATE_UNOBSERVED, BIT_DEPTH_UNOBSERVED }
    data class ClaimAssessment(val status:ClaimStatus,val reasons:Set<ClaimReason> = emptySet())
    data class Result(val status:Status,
        val technical:A0AutoPostTransferTechnicalGate.Assessment,
        val identity:A0V2ReceivedIdentityGate.Assessment,
        val claim:ClaimAssessment=ClaimAssessment(ClaimStatus.NOT_BOUND)) {
        val authorizesPublication:Boolean get()=false
    }
    fun assess(intent:A0CanonicalAcquisitionIntent,extension:String,
        receiptByteCount:Long,actualByteCount:Long,
        decoded:A0AutoPostTransferTechnicalGate.Decoded?,
        tags:A0V2ReceivedIdentityGate.Tags?,
        position:A0V2ReceivedIdentityGate.PositionRequirement?=null,
        selectedClaim:A0CandidateClaimClusters.Claim?=null):Result {
        val technical=A0AutoPostTransferTechnicalGate.assess(
            intent.quality,extension,intent.expectedDurationSeconds,
            receiptByteCount,actualByteCount,decoded,enforceLegacyLosslessFloor=false)
        val identity=A0V2ReceivedIdentityGate.assess(intent,tags,position)
        val claim=assessClaim(selectedClaim,extension,receiptByteCount,actualByteCount,decoded)
        val status=when {
            technical.status==A0AutoPostTransferTechnicalGate.Status.REJECT ||
                identity.status==A0V2ReceivedIdentityGate.Status.REJECT ||
                claim.status==ClaimStatus.REJECT -> Status.REJECT
            technical.status!=A0AutoPostTransferTechnicalGate.Status.TECHNICALLY_PLAUSIBLE ||
                identity.status!=A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED ||
                claim.status==ClaimStatus.INCONCLUSIVE -> Status.INCONCLUSIVE
            else -> Status.PROVISIONALLY_COMPATIBLE
        }
        return Result(status,technical,identity,claim)
    }

    /**
     * Compare the local observations to the selected declaration as well
     * as the user profile. No inference of a master or acoustic identity.
     * Duration allows two seconds for rounded protocol values and container
     * overhead; bitrate is not compared because reported averages can vary.
     * PCM depth is meaningful only for lossless encodes.
     */
    private fun assessClaim(claim:A0CandidateClaimClusters.Claim?,extension:String,
        receiptBytes:Long,actualBytes:Long,decoded:A0AutoPostTransferTechnicalGate.Decoded?):ClaimAssessment {
        if(claim==null)return ClaimAssessment(ClaimStatus.NOT_BOUND)
        val conflicts=linkedSetOf<ClaimReason>()
        val missing=linkedSetOf<ClaimReason>()
        fun format(s:String)=s.trimStart('.').lowercase(java.util.Locale.ROOT)
        if(claim.sizeBytes!=receiptBytes || claim.sizeBytes!=actualBytes)
            conflicts.add(ClaimReason.BYTE_COUNT)
        if(format(claim.format)!=format(extension) ||
            (decoded!=null && format(decoded.extension)!=format(claim.format)))
            conflicts.add(ClaimReason.FORMAT)
        fun compare(expected:Int?,actual:Int?,conflict:ClaimReason,unknown:ClaimReason) {
            if(expected==null)return
            if(actual==null)missing.add(unknown)
            else if(expected!=actual)conflicts.add(conflict)
        }
        claim.durationSeconds?.let { seconds ->
            val actual=decoded?.durationMillis
            if(actual==null)missing.add(ClaimReason.DURATION_UNOBSERVED)
            else if(kotlin.math.abs(actual-seconds.toLong()*1000L)>2000L)
                conflicts.add(ClaimReason.DURATION)
        }
        compare(claim.sampleRateHz,decoded?.sampleRateHz,ClaimReason.SAMPLE_RATE,
            ClaimReason.SAMPLE_RATE_UNOBSERVED)
        if(format(claim.format) in setOf("flac","wav"))
            compare(claim.bitDepth,decoded?.bitDepth,ClaimReason.BIT_DEPTH,ClaimReason.BIT_DEPTH_UNOBSERVED)
        return ClaimAssessment(when {
            conflicts.isNotEmpty() -> ClaimStatus.REJECT
            missing.isNotEmpty() || decoded?.completed!=true -> ClaimStatus.INCONCLUSIVE
            else -> ClaimStatus.CONSISTENT
        },(conflicts+missing).toSet())
    }
}
