package com.music.aria

import com.music.aria.ui.MusicBrainzIndexRetryWindow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicBrainzIndexCatalogRetryTest {
    @Test fun retryWindowExpiresAndRejectsClockRollback() {
        val window = MusicBrainzIndexRetryWindow(1000L) { true }
        assertTrue(window.blocks(1000L, 900_000L))
        assertTrue(window.blocks(900_999L, 900_000L))
        assertFalse(window.blocks(901_000L, 900_000L))
        assertFalse(window.blocks(999L, 900_000L))
    }

    @Test fun staleAuthorizationOrRouteDoesNotBlockNewAttempt() {
        var current = true
        val window = MusicBrainzIndexRetryWindow(1000L) { current }
        assertTrue(window.blocks(1001L, 900_000L))
        current = false
        assertFalse(window.blocks(1001L, 900_000L))
    }
}
