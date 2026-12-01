package com.music.aria.acquisition.a0

/**
 * Composes the actual-file technical and embedded-tag assessments, using
 * the SAME immutable quality/identity request. This remains a shadow
 * verdict: no publication, canonical ID assignment, or acoustic proof.
 * The caller must obtain both observations from the same private receipt.
 */
internal object A0V2PostTransferGate {
    enum class Status { PROVISIONALLY_COMPATIBLE, INCONCLUSIVE, REJECT }
    data class Result(val status:Status,
        val technical:A0AutoPostTransferTechnicalGate.Assessment,
        val identity:A0V2ReceivedIdentityGate.Assessment) {
        val authorizesPublication:Boolean get()=false
    }
    fun assess(intent:A0CanonicalAcquisitionIntent,extension:String,
        receiptByteCount:Long,actualByteCount:Long,
        decoded:A0AutoPostTransferTechnicalGate.Decoded?,
        tags:A0V2ReceivedIdentityGate.Tags?,
        position:A0V2ReceivedIdentityGate.PositionRequirement?=null):Result {
        val technical=A0AutoPostTransferTechnicalGate.assess(
            intent.quality,extension,intent.expectedDurationSeconds,
            receiptByteCount,actualByteCount,decoded,enforceLegacyLosslessFloor=false)
        val identity=A0V2ReceivedIdentityGate.assess(intent,tags,position)
        val status=when {
            technical.status==A0AutoPostTransferTechnicalGate.Status.REJECT ||
                identity.status==A0V2ReceivedIdentityGate.Status.REJECT -> Status.REJECT
            technical.status!=A0AutoPostTransferTechnicalGate.Status.TECHNICALLY_PLAUSIBLE ||
                identity.status!=A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED ->
                Status.INCONCLUSIVE
            else -> Status.PROVISIONALLY_COMPATIBLE
        }
        return Result(status,technical,identity)
    }
}
