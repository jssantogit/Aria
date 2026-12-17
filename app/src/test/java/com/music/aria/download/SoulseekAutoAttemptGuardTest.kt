package com.music.aria.download

import org.junit.Assert.*
import org.junit.Test

/** No UI dismissal or transient review eviction may authorize a second auto P/F. */
class SoulseekAutoAttemptGuardTest {
    private fun entry(id:String,query:String="ILLIT - Magnetic") =
        SoulseekBatchPlan.Entry(id,query,"SUPER REAL ME",180)

    @Test fun diagnosticRefusalDistinguishesDedupCapacityAndInput() {
        val gate=SoulseekAutoAttemptGuard(maxSlots=2)
        assertEquals(SoulseekAutoAttemptGuard.Refusal.INVALID_BATCH,
            gate.refusal(emptyList()))
        assertEquals(SoulseekAutoAttemptGuard.Refusal.DUPLICATE_IN_REQUEST,
            gate.refusal(listOf(entry("a"),entry("a"))))
        assertNull(gate.refusal(listOf(entry("a","Artist - A"))))
        assertTrue(gate.reserve(listOf(entry("a","Artist - A"))))
        assertEquals(SoulseekAutoAttemptGuard.Refusal.SOURCE_ID_PREVIOUSLY_ATTEMPTED,
            gate.refusal(listOf(entry("a","Artist - Another"))))
        assertEquals(SoulseekAutoAttemptGuard.Refusal.RELEASE_HINT_PREVIOUSLY_ATTEMPTED,
            gate.refusal(listOf(entry("new","Artist - A"))))
        assertEquals(SoulseekAutoAttemptGuard.Refusal.CAPACITY_REACHED,
            gate.refusal(listOf(entry("b","Artist - B"),entry("c","Artist - C"))))
        assertEquals(1,gate.slotCount)
    }

    @Test fun sameCanonicalSlotCannotBeQueuedAgainAfterCompletionOrClear() {
        val gate=SoulseekAutoAttemptGuard()
        assertTrue(gate.reserve(listOf(entry("recording-1"))))
        assertFalse(gate.reserve(listOf(entry("recording-1"))))
        assertFalse(gate.reserve(listOf(entry("recording-1","ILLIT - Magnetic (alt)"))))
        assertEquals(1,gate.slotCount)
    }

    @Test fun differentIdsWithSameArtistTitleAndAlbumAreNotRepeated() {
        val gate=SoulseekAutoAttemptGuard()
        assertTrue(gate.reserve(listOf(entry("catalog-id-1"))))
        assertFalse(gate.reserve(listOf(entry("manual-id-abc"))))
        assertTrue(gate.reserve(listOf(entry("catalog-id-2","ILLIT - Lucky Girl Syndrome"))))
    }

    @Test fun overlappingAlbumsAreAtomicallyRefusedWithoutPoisoningNewSlots() {
        val gate=SoulseekAutoAttemptGuard()
        val first=listOf(entry("a","Artist - A"),entry("b","Artist - B"))
        assertTrue(gate.reserve(first))
        assertFalse(gate.reserve(listOf(entry("c","Artist - C"),entry("b","Artist - B"))))
        assertTrue(gate.reserve(listOf(entry("c","Artist - C"))))
        assertEquals(3,gate.slotCount)
    }

    @Test fun overlappingSlotCanBeCoalescedOnlyAfterPublishedCallback() {
        val gate=SoulseekAutoAttemptGuard()
        val first=listOf(entry("a","Artist - A"),entry("b","Artist - B"))
        assertTrue(gate.reserve(first))

        val overlap=listOf(entry("c","Other - C"),entry("b","Other - B"))
        assertEquals(SoulseekAutoAttemptGuard.Refusal.SOURCE_ID_PREVIOUSLY_ATTEMPTED,
            gate.refusal(overlap))
        gate.markPublished(listOf(first[1]))
        val published=gate.publishedRecordingIds(overlap)
        assertEquals(setOf("b"),gate.coalescibleTrackIds(overlap,published))
        assertTrue(gate.reserve(overlap,published))

        // The shared slot remains protected, and the new slot is reserved.
        assertFalse(gate.reserve(listOf(entry("b","Fresh - B"))))
        assertFalse(gate.reserve(listOf(entry("c","Fresh - C"))))
    }

    @Test fun failedOverlappingSlotIsNeverCoalesced() {
        val gate=SoulseekAutoAttemptGuard()
        val first=entry("b","Artist - B")
        assertTrue(gate.reserve(listOf(first)))
        val overlap=entry("b","Other - B")
        assertEquals(SoulseekAutoAttemptGuard.Refusal.SOURCE_ID_PREVIOUSLY_ATTEMPTED,
            gate.refusal(listOf(overlap),gate.publishedRecordingIds(listOf(overlap))))
    }

    @Test fun overlapWithAnEarlierQueuedBatchCanBeAdmittedForReceiptCheck() {
        val gate=SoulseekAutoAttemptGuard()
        val earlier=listOf(entry("a","Artist - A"),entry("b","Artist - B"))
        assertTrue(gate.reserve(earlier))

        val next=listOf(entry("c","Other - C"),entry("b","Other - B"))
        val earlierBatchIdentities=gate.recordingIds(earlier)
        assertTrue(gate.reserve(next,earlierBatchIdentities))
        assertEquals(setOf("b"),gate.coalescibleTrackIds(next,earlierBatchIdentities))

        // The overlap is only a candidate. If it was not published, the worker
        // resolves it as RECONCILE instead of repeating peer discovery.
        assertFalse(gate.reserve(listOf(entry("b","Fresh - B"))))
    }

    @Test fun serviceStartFailureCanReleaseOnlyTheReservationItCreated() {
        val gate=SoulseekAutoAttemptGuard()
        val a=listOf(entry("a","Artist - A"))
        val b=listOf(entry("b","Artist - B"))
        assertTrue(gate.reserve(a))
        assertTrue(gate.reserve(b))
        gate.rollback(b)
        assertFalse(gate.reserve(a))
        assertTrue(gate.reserve(b))
    }

    @Test fun onlyA3ConfirmedFailedSlotRollbackMakesThatIdentityRetryable() {
        val gate=SoulseekAutoAttemptGuard()
        val failed=entry("failed","Artist - Failed")
        val saved=entry("saved","Artist - Saved")
        assertTrue(gate.reserve(listOf(failed,saved)))
        gate.markPublished(listOf(saved))

        // The engine calls rollback only after A3 durably removed the matching
        // FAILED row with no destination URI or digest.
        gate.rollback(listOf(failed))
        assertTrue(gate.reserve(listOf(failed)))
        assertFalse(gate.reserve(listOf(saved)))
    }

    @Test fun guardFailsClosedAtCapacityWithoutEvictingOlderAttempts() {
        val gate=SoulseekAutoAttemptGuard(maxSlots=2)
        assertTrue(gate.reserve(listOf(entry("a","Artist - A"),entry("b","Artist - B"))))
        assertFalse(gate.reserve(listOf(entry("c","Artist - C"))))
        assertFalse(gate.reserve(listOf(entry("a","Artist - A"))))
        gate.rollback(listOf(entry("b","Artist - B")))
        assertTrue(gate.reserve(listOf(entry("c","Artist - C"))))
        assertFalse(gate.reserve(listOf(entry("a","Artist - A"))))
    }

    @Test fun incompleteAndDuplicateBatchCannotCreateAttemptRecord() {
        val gate=SoulseekAutoAttemptGuard()
        assertFalse(gate.reserve(emptyList()))
        assertFalse(gate.reserve(listOf(entry("a"),entry("a"))))
        assertEquals(0,gate.slotCount)
    }
}
