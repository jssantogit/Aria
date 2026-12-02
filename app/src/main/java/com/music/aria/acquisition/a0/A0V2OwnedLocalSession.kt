package com.music.aria.acquisition.a0

/**
 * Local-only shadow session. Owns a single sealed fixture lease from receipt
 * binding to simulated publication boundary, with no raw file or publisher
 * exposed through this API. No production transport or transfer authority.
 * The caller supplies an authorized local fixture owner and an accepted
 * shadow attempt; this class cannot establish provenance or recording ID.
 */
internal class A0V2OwnedLocalSession private constructor(
    private val owner:A0V2PrivateReceiptOwner,
    private val lease:A0V2PrivateReceiptOwner.Lease,
    private val flow:A0V2AttemptLifecycle,
    private val attempt:A0V2AttemptLifecycle.Attempt
):AutoCloseable {
    private val worker=A0V2BoundedLocalWorker()
    private var closed=false
    val state:A0V2AttemptLifecycle.State get()=flow.state
    val authorizesTransfer:Boolean get()=false
    val authorizesPublication:Boolean get()=false

    /** Explicit suspend checkpoints for a catalog-backed local session.
     * No database calls under the session or lifecycle monitor. */
    suspend fun inspectChecked():A0V2BoundedLocalWorker.Ticket? {
        if(!flow.refreshCatalogReference())return null
        return inspectPrepared()
    }

    suspend fun previewBoundaryChecked():A0V2BoundedLocalWorker.Ticket? {
        if(!flow.refreshCatalogReference())return null
        return previewBoundaryPrepared()
    }

    fun inspect():A0V2BoundedLocalWorker.Ticket? =
        if(flow.requiresCatalogCheckpoint)null else inspectPrepared()

    fun previewBoundary():A0V2BoundedLocalWorker.Ticket? =
        if(flow.requiresCatalogCheckpoint)null else previewBoundaryPrepared()

    @Synchronized private fun inspectPrepared():A0V2BoundedLocalWorker.Ticket? {
        if(closed || state!=A0V2AttemptLifecycle.State.RECEIVED)return null
        return worker.submitOwnedReceiptInspection(flow,attempt,lease)
    }

    @Synchronized private fun previewBoundaryPrepared():A0V2BoundedLocalWorker.Ticket? {
        if(closed || state!=A0V2AttemptLifecycle.State.VALIDATED)return null
        return worker.submitOwnedBoundaryPreview(flow,attempt,lease)
    }

    @Synchronized override fun close() {
        if(closed)return
        closed=true
        worker.close()
        flow.stopIfCurrent(attempt)
        lease.close()
    }

    /** BUSY means retain the fixture; retry only after native work drains. */
    @Synchronized fun discard():A0V2PrivateReceiptOwner.Cleanup {
        close()
        return owner.discard()
    }

    companion object {
        suspend fun openChecked(owner:A0V2PrivateReceiptOwner,flow:A0V2AttemptLifecycle,
            attempt:A0V2AttemptLifecycle.Attempt):A0V2OwnedLocalSession? {
            if(!flow.refreshCatalogReference())return null
            return openPrepared(owner,flow,attempt)
        }

        fun open(owner:A0V2PrivateReceiptOwner,flow:A0V2AttemptLifecycle,
            attempt:A0V2AttemptLifecycle.Attempt):A0V2OwnedLocalSession? =
            if(flow.requiresCatalogCheckpoint)null else openPrepared(owner,flow,attempt)

        private fun openPrepared(owner:A0V2PrivateReceiptOwner,flow:A0V2AttemptLifecycle,
            attempt:A0V2AttemptLifecycle.Attempt):A0V2OwnedLocalSession? {
            val lease=owner.acquire() ?:return null
            if(!flow.receivedLocal(attempt,lease.receipt,lease.directory)) {
                lease.close()
                return null
            }
            return A0V2OwnedLocalSession(owner,lease,flow,attempt)
        }
    }
}
