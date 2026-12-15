package com.music.aria.download

import org.junit.Assert.*
import org.junit.Test

class A4IdentityRetryTest {
    @Test fun stateSurvivesRestartAndIsScopedToCurrentFingerprint() {
        val now=1000000L
        val first=A4IdentityRetry("v3:1:100").afterFailure(now)
        assertFalse(first.isDue(now))
        assertTrue(first.isDue(first.nextAttemptMs))
        assertEquals(first,A4IdentityRetry.decode(first.encode(),first.fingerprint))
        assertEquals(A4IdentityRetry("v3:2:100"),A4IdentityRetry.decode(first.encode(),"v3:2:100"))
        assertTrue(A4IdentityRetry.decode("bad",first.fingerprint).isDue(now))
    }
    @Test fun retryBackoffIsBoundedAndClockRollbackDoesNotFreezeWork() {
        var state=A4IdentityRetry("fp")
        repeat(30) { state=state.afterFailure(10_000_000L) }
        assertEquals(5,state.failures)
        assertEquals(19_600_000L,state.nextAttemptMs)
        assertFalse(state.isDue(10_000_000L))
        assertTrue(state.isDue(1L))
    }
}
