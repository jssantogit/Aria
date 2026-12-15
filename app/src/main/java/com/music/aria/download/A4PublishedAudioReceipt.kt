package com.music.aria.download

import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Receipt integrity is necessary for post-download enrichment but is NOT
 * proof of musical identity. Only a durable A3 AVAILABLE receipt, the exact
 * provider URI and freshly observed bytes may produce this token.
 */
internal class A4PublishedAudioReceipt private constructor(
    val jobId:String,
    val contentUri:String,
    val byteCount:Long,
    private val digest:String,
) {
    fun stillMatches(ledger:A3AcquisitionLedger):Boolean =
        ledger.matchesPublishedBytes(jobId,contentUri,byteCount,digest)

    override fun toString()="PublishedAudioReceipt(redacted)"

    companion object {
        suspend fun verify(
            ledger:A3AcquisitionLedger,
            entry:A3AcquisitionLedger.Entry,
            open:suspend (String)->InputStream?,
        ):A4PublishedAudioReceipt? {
            val uri=entry.contentUri ?:return null
            val size=entry.byteCount ?:return null
            if(entry.phase!=A3AcquisitionLedger.Phase.AVAILABLE ||
                entry.publishedByteDigest==null || !uri.startsWith("content://") ||
                size !in 1L..com.music.aria.acquisition.a0.A0ObservedTransferLimits.MAX_AUDIO_BYTES ||
                ledger.get(entry.id)!=entry)return null
            val sha=MessageDigest.getInstance("SHA-256")
            var total=0L
            val input=open(uri) ?:return null
            input.use { stream ->
                val buffer=ByteArray(32*1024)
                while(true) {
                    currentCoroutineContext().ensureActive()
                    // Read at most one byte beyond the receipt's declared size.
                    val remaining=(size-total+1L).coerceAtMost(buffer.size.toLong()).toInt()
                    val count=stream.read(buffer,0,remaining)
                    if(count<0)break
                    if(count==0)return null
                    total+=count
                    if(total>size)return null
                    sha.update(buffer,0,count)
                }
            }
            if(total!=size)return null
            val digest=sha.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            return A4PublishedAudioReceipt(entry.id,uri,size,digest)
                .takeIf { it.stillMatches(ledger) }
        }
    }
}
