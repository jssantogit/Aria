package com.music.aria.download

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import java.io.File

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
        isCancelled:()->Boolean={false}
    ):A2LocalAudioPublisher.Published {
        check(Looper.myLooper()!=Looper.getMainLooper()) {
            "A3 durable publication must run off the Android main thread"
        }
        val app=context.applicationContext
        val journal=get(app)
        val coordinator=A3AcquisitionPublicationCoordinator(journal) { rawUri ->
            runCatching {
                val uri=Uri.parse(rawUri)
                if(DocumentsContract.isDocumentUri(app,uri))
                    DocumentsContract.deleteDocument(app.contentResolver,uri)
                else app.contentResolver.delete(uri,null,null)>0
            }.getOrDefault(false)
        }
        return coordinator.publish(
            jobId,
            publishAlreadyStaged={
                A2AndroidAudioDestination.publishPrivateReceipt(
                    app,privateFile,safeName,byteCount,observedDigest,isCancelled,
                    onDestinationReserved={ uri -> journal.reserveDestination(jobId,uri) },
                    onDestinationIdentityChanged={ before,after ->
                        journal.recordDestinationUriAlias(jobId,before,after)
                    },
                    onDestinationAborted={ uri -> journal.clearDestinationReservation(jobId,uri) },
                )
            },
            commitGuard=commitGuard,
        )
    }

    /** Reset only the in-process cache so instrumentation can simulate a cold start. */
    internal fun resetForTests() {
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
}
