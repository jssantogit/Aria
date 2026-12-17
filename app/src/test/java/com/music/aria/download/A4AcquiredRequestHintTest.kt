package com.music.aria.download

import org.junit.Assert.*
import org.junit.Test

class A4AcquiredRequestHintTest {
    private val target=A4AcquiredRequestHint(
        "11111111-1111-4111-8111-111111111111",
        "22222222-2222-4222-8222-222222222222",
        "33333333-3333-4333-8333-333333333333",
        "44444444-4444-4444-8444-444444444444",true,
        "APPLE_MUSIC","apple_music_web:us:album:123","apple_music_web:us:song:456","us")
    @Test fun sourceHintCannotCrossProviderOrStorefrontNamespace() {
        assertEquals("123",target.nativeAlbumId("APPLE_MUSIC"))
        assertEquals("456",target.nativeTrackId("APPLE_MUSIC"))
        assertNull(target.nativeAlbumId("ITUNES"))
        assertNull(target.copy(storefront="br").nativeTrackId("APPLE_MUSIC"))
        assertNull(target.copy(sourceSlotKey="itunes:us:track:456").nativeTrackId("APPLE_MUSIC"))
    }
    @Test fun hintNeedsExactPublishedA3RequestAfterRestart() {
        var raw:String?=null
        val store=object:A3AcquisitionLedger.Store {
            override fun read()=raw
            override fun commit(value:String):Boolean { raw=value;return true }
        }
        val ledger=A3AcquisitionLedger(store)
        val job="90ce3cb8-0369-4e07-8904-f1064efb0933"
        ledger.reserveAutomaticBatch(listOf(A3AcquisitionLedger.AutomaticSlot(
            job,target.target().recordingIdentity,"Artist - Song","Album",canonicalTarget=target.target())))
        assertFalse(target.matches(ledger,ledger.get(job)!!))
        for(phase in listOf(A3AcquisitionLedger.Phase.SEARCHING,A3AcquisitionLedger.Phase.AWAITING_SELECTION,
            A3AcquisitionLedger.Phase.SELECTED,A3AcquisitionLedger.Phase.TRANSFERRING,
            A3AcquisitionLedger.Phase.STAGED,A3AcquisitionLedger.Phase.PUBLISHING))ledger.advance(job,phase)
        val receipt=ledger.available(job,"content://media/external/audio/media/42",1024,"a".repeat(64))
        val reopened=A3AcquisitionLedger(store)
        assertTrue(target.matches(reopened,receipt))
        assertTrue(reopened.matchesPublishedRecording(job,target.recordingMbid))
        assertFalse(reopened.matchesPublishedRecording(job,target.trackMbid))
        assertFalse(target.copy(trackMbid=target.groupMbid).matches(reopened,receipt))
        assertFalse(target.copy(strictExactRelease=false).matches(reopened,receipt))
    }
}
