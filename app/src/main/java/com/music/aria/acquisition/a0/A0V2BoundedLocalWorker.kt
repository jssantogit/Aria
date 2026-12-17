package com.music.aria.acquisition.a0

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local shadow experiment: one worker, no backlog. A timeout/cancellation
 * requests cooperative stop, but does NOT imply a native call has exited.
 * Keep the private receipt and its exclusive owner alive while DRAINING.
 * No transfer, filesystem ownership, publication or production wiring.
 */
internal class A0V2BoundedLocalWorker : AutoCloseable {
    enum class Outcome { COMPLETED, CANCELLED, FAILED, DRAINING }

    class Ticket internal constructor(private val stopAttempt:()->Unit={}) {
        private val cancelled=AtomicBoolean(false)
        private val done=CountDownLatch(1)
        @Volatile private var terminal:Outcome?=null

        val isDrained:Boolean get()=done.count==0L
        fun cancellationRequested():Boolean=cancelled.get() || Thread.currentThread().isInterrupted

        @Synchronized fun requestCancellation() {
            if(terminal==null && cancelled.compareAndSet(false,true)) {
                // Only the internal lifecycle hook is used here. It changes
                // state synchronously and never performs native/file I/O.
                stopAttempt()
            }
        }

        /** Bounded caller wait only. A draining ticket still owns its work. */
        fun await(timeoutMillis:Long):Outcome {
            require(timeoutMillis in 1..30_000)
            val finished=try {
                done.await(timeoutMillis,TimeUnit.MILLISECONDS)
            } catch(_:InterruptedException) {
                requestCancellation()
                Thread.currentThread().interrupt()
                return Outcome.DRAINING
            }
            if(finished)return checkNotNull(terminal)
            requestCancellation()
            return if(isDrained)checkNotNull(terminal) else Outcome.DRAINING
        }

        @Synchronized internal fun finish(failed:Boolean) {
            check(terminal==null)
            terminal=when {
                cancelled.get() -> Outcome.CANCELLED
                failed -> Outcome.FAILED
                else -> Outcome.COMPLETED
            }
            done.countDown()
        }
    }

    private var active:Ticket?=null
    private var closed=false

    /** A second submission is refused, including while a timed-out job drains. */
    fun submit(work:(()->Boolean)->Unit):Ticket? = submitInternal({},work=work)

    /** COMPLETED means the worker returned, NOT that the verdict is positive. */
    fun submitReceiptInspection(flow:A0V2AttemptLifecycle,attempt:A0V2AttemptLifecycle.Attempt,
        receipt:A0VerifiedByteStager.Receipt,privateDirectory:File):Ticket? =
        submitInternal({ flow.stopIfCurrent(attempt) }) { cancelled ->
            flow.validateLocalReceipt(attempt,receipt,privateDirectory,cancelled)
        }

    /** Local simulated boundary only. No production publication authority. */
    fun submitBoundaryPreview(flow:A0V2AttemptLifecycle,attempt:A0V2AttemptLifecycle.Attempt,
        receipt:A0VerifiedByteStager.Receipt):Ticket? =
        submitInternal({ flow.stopIfCurrent(attempt) }) { cancelled ->
            flow.previewLocalPublicationBoundary(attempt,receipt,cancelled)
        }

    /** Keep the owner pinned across the entire worker lifetime, even when
     * the caller closes its lease or the wait expires. */
    fun submitOwnedReceiptInspection(flow:A0V2AttemptLifecycle,attempt:A0V2AttemptLifecycle.Attempt,
        lease:A0V2PrivateReceiptOwner.Lease):Ticket? =
        submitOwned(lease,{ flow.stopIfCurrent(attempt) }) { cancelled ->
            flow.validateLocalReceipt(attempt,lease.receipt,lease.directory,cancelled)
        }

    fun submitOwnedBoundaryPreview(flow:A0V2AttemptLifecycle,attempt:A0V2AttemptLifecycle.Attempt,
        lease:A0V2PrivateReceiptOwner.Lease):Ticket? =
        submitOwned(lease,{ flow.stopIfCurrent(attempt) }) { cancelled ->
            flow.previewLocalPublicationBoundary(attempt,lease.receipt,cancelled)
        }

    internal fun submitOwned(lease:A0V2PrivateReceiptOwner.Lease,
        stopAttempt:()->Unit={},work:(()->Boolean)->Unit):Ticket? {
        val pin=lease.pin() ?:return null
        return try {
            submitInternal(stopAttempt,pin=pin,work=work).also { if(it==null)pin.close() }
        } catch(error:Exception) {
            pin.close()
            throw error
        }
    }

    @Synchronized private fun submitInternal(stopAttempt:()->Unit,pin:AutoCloseable?=null,
        work:(()->Boolean)->Unit):Ticket? {
        if(closed || active!=null)return null
        val ticket=Ticket(stopAttempt)
        val thread=Thread({
            var failed=true
            try {
                if(!ticket.cancellationRequested())work(ticket::cancellationRequested)
                failed=false
            } catch(_:Exception) {
                // Return a typed failure only; do not export raw paths,
                // native exception messages or callback details.
            } finally {
                synchronized(this) {
                    // Work has returned or thrown. The slot is not released
                    // by timeout, interruption of the caller, or close().
                    try { pin?.close() } finally {
                        ticket.finish(failed)
                        active=null
                    }
                }
            }
        },"aria-v2-local-shadow").apply { isDaemon=true }
        active=ticket
        try {
            thread.start()
        } catch(_:RuntimeException) {
            try { pin?.close() } finally {
                ticket.finish(true)
                active=null
            }
        }
        return ticket
    }

    val isIdle:Boolean get()=synchronized(this) { active==null }

    @Synchronized override fun close() {
        closed=true
        active?.requestCancellation()
    }
}
