package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test

class A0NativeWorkerClaimStateTest {
    @Test fun claimMustAdvanceThroughTheOneShotStates() {
        val claim=A0NativeWorkerClaimState()
        assertEquals(A0NativeWorkerClaimState.State.ARMED,claim.snapshot())
        assertTrue(claim.begin())
        assertEquals(A0NativeWorkerClaimState.State.CLAIMING,claim.snapshot())
        assertTrue(claim.finish(true))
        assertEquals(A0NativeWorkerClaimState.State.CLAIMED,claim.snapshot())
        assertTrue(claim.isClaimed())
        assertFalse(claim.begin())
    }

    @Test fun failedOrTimedOutRevalidationCannotBeRevived() {
        val claim=A0NativeWorkerClaimState()
        assertTrue(claim.begin())
        assertFalse(claim.finish(false))
        assertEquals(A0NativeWorkerClaimState.State.REVOKED,claim.snapshot())
        assertFalse(claim.begin())
        assertFalse(claim.finish(true))
        assertFalse(claim.isClaimed())
    }

    @Test fun revocationDuringClaimPreventsLateSuccess() {
        val claim=A0NativeWorkerClaimState()
        assertTrue(claim.begin())
        claim.revoke()
        assertFalse(claim.finish(true))
        assertEquals(A0NativeWorkerClaimState.State.REVOKED,claim.snapshot())
    }
}
