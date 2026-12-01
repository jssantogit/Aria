package com.music.aria.acquisition.a0

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class A0V2BoundedLocalWorkerTest {
    @Test fun deadlineCancelsWithoutReleasingActiveWork() {
        val worker=A0V2BoundedLocalWorker()
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val cancellationObserved=AtomicBoolean(false)
        try {
            val ticket=checkNotNull(worker.submit { cancelled ->
                entered.countDown()
                check(release.await(10,TimeUnit.SECONDS))
                cancellationObserved.set(cancelled())
            })
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            assertEquals(A0V2BoundedLocalWorker.Outcome.DRAINING,ticket.await(10))
            assertFalse(ticket.isDrained)
            assertFalse(worker.isIdle)
            assertNull(worker.submit { error("must never run") })
            release.countDown()
            assertEquals(A0V2BoundedLocalWorker.Outcome.CANCELLED,ticket.await(5_000))
            assertTrue(cancellationObserved.get())
            assertTrue(ticket.isDrained)
            assertTrue(worker.isIdle)
            val next=checkNotNull(worker.submit {})
            assertEquals(A0V2BoundedLocalWorker.Outcome.COMPLETED,next.await(5_000))
        } finally {
            release.countDown()
            worker.close()
        }
    }

    @Test fun closeRejectsNewWorkUntilAndAfterDrain() {
        val worker=A0V2BoundedLocalWorker()
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        try {
            val ticket=checkNotNull(worker.submit {
                entered.countDown()
                check(release.await(10,TimeUnit.SECONDS))
            })
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            worker.close()
            assertFalse(worker.isIdle)
            assertNull(worker.submit {})
            release.countDown()
            assertEquals(A0V2BoundedLocalWorker.Outcome.CANCELLED,ticket.await(5_000))
            assertTrue(worker.isIdle)
            assertNull(worker.submit {})
        } finally {
            release.countDown()
            worker.close()
        }
    }

    @Test fun failedWorkReturnsTypedFailureAndReleasesSlot() {
        val worker=A0V2BoundedLocalWorker()
        try {
            val ticket=checkNotNull(worker.submit { throw IllegalStateException("synthetic") })
            assertEquals(A0V2BoundedLocalWorker.Outcome.FAILED,ticket.await(5_000))
            assertTrue(ticket.isDrained)
            assertTrue(worker.isIdle)
            val next=checkNotNull(worker.submit {})
            assertEquals(A0V2BoundedLocalWorker.Outcome.COMPLETED,next.await(5_000))
        } finally {
            worker.close()
        }
    }

    @Test fun interruptedWaiterCannotReleaseWorkOrClearItsCancellation() {
        val worker=A0V2BoundedLocalWorker()
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val waiterInterrupted=AtomicBoolean(false)
        val observed=java.util.concurrent.atomic.AtomicReference<A0V2BoundedLocalWorker.Outcome>()
        try {
            val ticket=checkNotNull(worker.submit {
                entered.countDown()
                check(release.await(10,TimeUnit.SECONDS))
            })
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            val waiter=Thread {
                Thread.currentThread().interrupt()
                observed.set(ticket.await(5_000))
                waiterInterrupted.set(Thread.currentThread().isInterrupted)
            }
            waiter.start()
            waiter.join(5_000)
            assertFalse(waiter.isAlive)
            assertTrue(waiterInterrupted.get())
            assertEquals(A0V2BoundedLocalWorker.Outcome.DRAINING,observed.get())
            assertFalse(worker.isIdle)
            assertNull(worker.submit {})
            release.countDown()
            assertEquals(A0V2BoundedLocalWorker.Outcome.CANCELLED,ticket.await(5_000))
            assertTrue(worker.isIdle)
        } finally {
            release.countDown()
            worker.close()
        }
    }

    @Test fun cancellationHookIsInvokedOnceAndNeverAfterTerminalCompletion() {
        var calls=0
        val cancelled=A0V2BoundedLocalWorker.Ticket { calls++ }
        cancelled.requestCancellation()
        cancelled.requestCancellation()
        assertEquals(1,calls)
        cancelled.finish(false)
        assertEquals(A0V2BoundedLocalWorker.Outcome.CANCELLED,cancelled.await(1))
        cancelled.requestCancellation()
        assertEquals(1,calls)
        val completed=A0V2BoundedLocalWorker.Ticket { calls++ }
        completed.finish(false)
        completed.requestCancellation()
        assertEquals(A0V2BoundedLocalWorker.Outcome.COMPLETED,completed.await(1))
        assertEquals(1,calls)
    }

    @Test fun explicitCancellationCannotBecomeSuccessAfterWorkReturns() {
        val worker=A0V2BoundedLocalWorker()
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        try {
            val ticket=checkNotNull(worker.submit {
                entered.countDown()
                check(release.await(10,TimeUnit.SECONDS))
            })
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            ticket.requestCancellation()
            assertFalse(ticket.isDrained)
            release.countDown()
            assertEquals(A0V2BoundedLocalWorker.Outcome.CANCELLED,ticket.await(5_000))
            assertEquals(A0V2BoundedLocalWorker.Outcome.CANCELLED,ticket.await(5_000))
        } finally {
            release.countDown()
            worker.close()
        }
    }
}
