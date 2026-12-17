package com.music.aria.download

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only a regular local MediaStore descriptor with exact high-resolution
 * inode/version observations may reuse a process-local successful hash.
 * SAF/virtual/pipe/older descriptors and uncertain metadata always hash anew.
 * The cache cannot authorize a file, bypass ledger verification, or survive
 * process death; it is not a security boundary against a privileged writer.
 */
internal object A4AndroidReceiptVerifier {
    internal data class Stamp(val device:Long,val inode:Long,val size:Long,
        val modifiedSec:Long,val modifiedNs:Long,val changedSec:Long,val changedNs:Long) {
        val eligible:Boolean get()=device>=0 && inode>0 && size>0 &&
            modifiedSec>0 && changedSec>0 && modifiedNs in 1L..999_999_999L &&
            changedNs in 1L..999_999_999L
    }
    private data class Cached(val entry:A3AcquisitionLedger.Entry,val stamp:Stamp,
        val token:A4PublishedAudioReceipt)
    private const val MAX_CACHE=256
    private val cached=LinkedHashMap<String,Cached>(MAX_CACHE,0.75f,true)
    @Synchronized private fun get(uri:String)=cached[uri]
    @Synchronized private fun remove(uri:String) { cached.remove(uri) }
    @Synchronized private fun put(uri:String,row:Cached) {
        cached[uri]=row
        while(cached.size>MAX_CACHE)cached.remove(cached.keys.first())
    }

    @RequiresApi(27)
    private fun stamp(pfd:ParcelFileDescriptor):Stamp? = runCatching {
        val s=Os.fstat(pfd.fileDescriptor)
        if(!OsConstants.S_ISREG(s.st_mode))return null
        Stamp(s.st_dev,s.st_ino,s.st_size,s.st_mtim.tv_sec,s.st_mtim.tv_nsec,
            s.st_ctim.tv_sec,s.st_ctim.tv_nsec).takeIf { it.eligible }
    }.getOrNull()

    suspend fun verify(context:Context,ledger:A3AcquisitionLedger,
        entry:A3AcquisitionLedger.Entry,indexedUri:String):A4PublishedAudioReceipt? {
        currentCoroutineContext().ensureActive()
        val raw=entry.contentUri ?:return null
        if(entry.phase!=A3AcquisitionLedger.Phase.AVAILABLE ||
            ledger.get(entry.id)!=entry || indexedUri !in A4AcquiredAssetUris.equivalent(context,raw)) {
            remove(indexedUri);return null
        }
        val resolver=context.contentResolver
        fun same(original:String,indexed:String)=indexed in A4AcquiredAssetUris.equivalent(context,original)
        suspend fun full()=A4PublishedAudioReceipt.verify(ledger,entry,indexedUri=indexedUri,
            samePhysicalSource=::same) { resolver.openInputStream(Uri.parse(it)) }

        // A third-party DocumentsProvider is allowed to return virtual data
        // with no authoritative inode/version relationship. Never cache it.
        if(Build.VERSION.SDK_INT<27 || Uri.parse(indexedUri).authority!="media")return full()
        val descriptor=try { resolver.openFileDescriptor(Uri.parse(indexedUri),"r") }
            catch(cancelled:CancellationException) { throw cancelled }
            catch(_:Exception) { null } ?:return null
        descriptor.use { pfd ->
            val before=stamp(pfd)
            if(before==null || before.size!=entry.byteCount) {
                remove(indexedUri)
                return full()
            }
            val old=get(indexedUri)
            if(old!=null && old.entry==entry && old.stamp==before &&
                old.token.stillMatches(ledger) && stamp(pfd)==before &&
                same(raw,indexedUri))return old.token
            remove(indexedUri)
            // Hash the descriptor whose inode/timestamps we actually inspected.
            // Use a duplicated descriptor so the verifier can close its stream
            // without invalidating the original used for the after-observation.
            val token=A4PublishedAudioReceipt.verify(ledger,entry,indexedUri=indexedUri,
                samePhysicalSource=::same) {
                ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(pfd.fileDescriptor))
            } ?:return null
            if(stamp(pfd)!=before || !same(raw,indexedUri) || !token.stillMatches(ledger))return null
            put(indexedUri,Cached(entry,before,token))
            return token
        }
    }
}
