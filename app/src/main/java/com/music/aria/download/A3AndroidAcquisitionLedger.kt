package com.music.aria.download

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import com.music.aria.data.catalog.UnifiedLocalCatalogIndex
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * A3 store for future Soulseek requests only. SharedPreferences.commit()
 * provides synchronous persistence. The store has its own preferences file
 * so no existing downloads or local songs settings can be overwritten.
 *
 * Open once per app process; recover stale in-flight states exactly once. No
 * transfer, resumption, UI notification, or library import is launched here.
 */
internal object A3AndroidAcquisitionLedger {
    @Volatile private var active:A3AcquisitionLedger?=null

    /**
     * Future user-requested download worker entry point. Caller must have
     * already completed bounded P/F into a private file, recorded STAGED in
     * this ledger and established the user's right to save that file.
     * This does not run from A0's experimental screen.
     */
    fun publishStaged(
        context:Context,
        jobId:String,
        privateFile:File,
        safeName:String,
        byteCount:Long,
        observedDigest:String,
        commitGuard:((()->Unit)->Unit)={ action -> action() },
        isCancelled:()->Boolean={false},
        directories:List<String> = emptyList(),
    ):A2LocalAudioPublisher.Published {
        check(Looper.myLooper()!=Looper.getMainLooper()) {
            "A3 durable publication must run off the Android main thread"
        }
        val app=context.applicationContext
        val journal=get(app)
        val coordinator=A3AcquisitionPublicationCoordinator(
            journal,
            verifyPublished={ published -> verifyPublishedBytes(app,published,isCancelled) },
        ) { rawUri ->
            runCatching {
                val uri=Uri.parse(rawUri)
                if(DocumentsContract.isDocumentUri(app,uri))
                    DocumentsContract.deleteDocument(app.contentResolver,uri)
                else app.contentResolver.delete(uri,null,null)>0
            }.getOrDefault(false)
        }
        val published = coordinator.publish(
            jobId,
            publishAlreadyStaged={
                A2AndroidAudioDestination.publishPrivateReceipt(
                    app,privateFile,safeName,byteCount,observedDigest,isCancelled,
                    onDestinationReserved={ uri -> journal.reserveDestination(jobId,uri) },
                    onDestinationIdentityChanged={ before,after ->
                        journal.recordDestinationUriAlias(jobId,before,after)
                    },
                    onDestinationAborted={ uri -> journal.clearDestinationReservation(jobId,uri) },
                    directories=directories,
                )
            },
            commitGuard=commitGuard,
        )
        // A3 is already durably AVAILABLE. Index invalidation is advisory and
        // must never change the publication outcome or permit a second transfer.
        runCatching { UnifiedLocalCatalogIndex.invalidate() }
        runCatching { A4AcquiredEnrichmentWorker.ensureScheduled(app) }
        return published
    }

    /** Publish a recoverable source copy without adding a second playable track to the library. */
    fun publishOriginalCompanion(
        context:Context,
        parentJobId:String,
        privateFile:File,
        safeName:String,
        byteCount:Long,
        observedDigest:String,
        commitGuard:((()->Unit)->Unit)={ action -> action() },
        isCancelled:()->Boolean={false},
        directories:List<String>,
    ):A2LocalAudioPublisher.Published {
        val id=UUID.randomUUID().toString()
        get(context.applicationContext).createAuxiliaryStaged(id,parentJobId)
        return publishStaged(context,id,privateFile,safeName,byteCount,observedDigest,
            commitGuard=commitGuard,isCancelled=isCancelled,directories=directories)
    }

    /**
     * Source companions are hidden only while their AVAILABLE MediaStore row
     * still opens as audio and matches the recorded byte count. Historical or
     * stale A3 URIs cannot suppress a current library item.
     */
    fun auxiliaryContentUris(context:Context):Set<String> {
        val app=context.applicationContext
        return A4AuxiliaryMediaStoreUris.from(get(app).all()) { rawUri, expectedBytes ->
            val uri=Uri.parse(rawUri)
            A4CurrentLocalAssetProof.isPlayableMediaStoreAsset(
                "local-mediastore",rawUri
            ) {
                isCurrentlyReadableAudio(app,uri,expectedBytes)
            }
        }
    }

    private fun isCurrentlyReadableAudio(
        context:Context,
        uri:Uri,
        expectedBytes:Long?,
    ):Boolean = runCatching {
        val descriptor=context.contentResolver.openFileDescriptor(uri,"r") ?: return@runCatching false
        descriptor.use { file ->
            val size=file.statSize
            if(size<=0L || (expectedBytes!=null && size!=expectedBytes)) return@use false
            val retriever=MediaMetadataRetriever()
            try {
                retriever.setDataSource(context,uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.let { it>0L }==true
            } finally {
                runCatching { retriever.release() }
            }
        }
    }.getOrDefault(false)

    /** Reset only the in-process cache so instrumentation can simulate a cold start. */
    fun resetForTests() {
        synchronized(this) { active=null }
    }

    fun get(context:Context):A3AcquisitionLedger {
        active?.let { return it }
        return synchronized(this) {
            active ?: run {
                val prefs=context.applicationContext.getSharedPreferences(
                    "bitchord_acquisition_jobs_v1",Context.MODE_PRIVATE
                )
                val ledger=A3AcquisitionLedger(
                    object:A3AcquisitionLedger.Store {
                        override fun read():String?=prefs.getString("jobs",null)
                        override fun commit(raw:String):Boolean =
                            prefs.edit().putString("jobs",raw).commit()
                    }
                )
                ledger.interruptActiveOnColdStart()
                ledger.also { active=it }
            }
        }
    }

    private fun verifyPublishedBytes(
        context:Context,
        published:A2LocalAudioPublisher.Published,
        isCancelled:()->Boolean,
    ):Boolean {
        if(published.byteCount<=0) return false
        val expectedHex=published.sha256Hex.lowercase(Locale.ROOT)
        if(expectedHex.length!=64 || expectedHex.any { it !in "0123456789abcdef" }) return false
        return try {
            val uri=Uri.parse(published.contentUri)
            if(uri.scheme!="content") return false
            val input=context.contentResolver.openInputStream(uri) ?: return false
            val digest=MessageDigest.getInstance("SHA-256")
            var total=0L
            var invalid=false
            input.use { stream ->
                val buffer=ByteArray(32*1024)
                while(!invalid) {
                    if(isCancelled() || Thread.currentThread().isInterrupted) {
                        invalid=true
                        break
                    }
                    val count=stream.read(buffer)
                    if(count<0) break
                    if(count==0) continue
                    total+=count.toLong()
                    if(total>published.byteCount) {
                        invalid=true
                        break
                    }
                    digest.update(buffer,0,count)
                }
            }
            if(invalid || total!=published.byteCount) return false
            val expected=ByteArray(32) { index ->
                expectedHex.substring(index*2,index*2+2).toInt(16).toByte()
            }
            MessageDigest.isEqual(expected,digest.digest())
        }catch(_:Exception) {
            false
        }
    }

}
