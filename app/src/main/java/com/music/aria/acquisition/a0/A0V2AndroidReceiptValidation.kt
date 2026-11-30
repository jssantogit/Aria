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
    data class Result(val status:Status,
        val before:A0V2ReceiptIntegrity.Status,
        val after:A0V2ReceiptIntegrity.Status?,
        val verdict:A0V2PostTransferGate.Result?) {
        val authorizesPublication:Boolean get()=false
    }
    fun inspect(intent:A0CanonicalAcquisitionIntent,extension:String,
        receipt:A0VerifiedByteStager.Receipt,privateDirectory:File,
        cancelled:()->Boolean={false}):Result {
        check(Looper.myLooper()!=Looper.getMainLooper())
        fun stop(s:A0V2ReceiptIntegrity.Status,before:A0V2ReceiptIntegrity.Status,
            after:A0V2ReceiptIntegrity.Status?=null)=Result(
            if(s==A0V2ReceiptIntegrity.Status.CANCELLED)Status.CANCELLED
            else Status.INTEGRITY_FAILED,before,after,null)
        val before=A0V2ReceiptIntegrity.verify(receipt,privateDirectory,cancelled)
        if(before!=A0V2ReceiptIntegrity.Status.MATCH)return stop(before,before)
        val decoded=A0AndroidAudioTechnicalProbe.inspect(receipt.file,extension,isCancelled=cancelled)
        val tags=A0V2AndroidReceivedTagProbe.read(receipt,cancelled)
        val after=A0V2ReceiptIntegrity.verify(receipt,privateDirectory,cancelled)
        if(after!=A0V2ReceiptIntegrity.Status.MATCH)return stop(after,before,after)
        if(cancelled() || Thread.currentThread().isInterrupted)
            return stop(A0V2ReceiptIntegrity.Status.CANCELLED,before,after)
        val verdict=A0V2PostTransferGate.assess(intent,extension,receipt.byteCount,
            receipt.file.length(),decoded,tags)
        return Result(Status.OBSERVED,before,after,verdict)
    }
}
