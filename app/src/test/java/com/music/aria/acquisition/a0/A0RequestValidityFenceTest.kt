package com.music.aria.acquisition.a0

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class A0RequestValidityFenceTest {
    @Test fun observedRevocationCannotBeReversedByRestoringConsent() {
        val enabled=AtomicBoolean(true)
        val fence=A0RequestValidityFence { enabled.get() }
        assertTrue(fence.isCurrent())
        enabled.set(false)
        assertFalse(fence.isCurrent())
        enabled.set(true)
        assertFalse(fence.isCurrent())
    }

    @Test fun predicateExceptionIsFailClosedAndPermanent() {
        val fail=AtomicBoolean(true)
        val fence=A0RequestValidityFence {
            if(fail.get())error("synthetic authorization read failure")
            true
        }
        assertFalse(fence.isCurrent())
        fail.set(false)
        assertFalse(fence.isCurrent())
    }

    @Test fun concurrentObserverCannotRaceARevokedRequestBackToCurrent() {
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val pool=Executors.newSingleThreadExecutor()
        val fence=A0RequestValidityFence {
            if(Thread.currentThread().name.contains("revoker")) {
                entered.countDown()
                check(release.await(5,TimeUnit.SECONDS))
                false
            } else true
        }
        try {
            assertTrue(fence.isCurrent())
            val revoke=pool.submit<Boolean> {
                Thread.currentThread().name="revoker"
                fence.isCurrent()
            }
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            release.countDown()
            assertFalse(revoke.get(5,TimeUnit.SECONDS))
            assertFalse(fence.isCurrent())
        } finally {
            release.countDown()
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS))
        }
    }
}
