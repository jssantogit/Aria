package com.music.aria

import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.ui.discogsEditorialSnapshotReusable
import org.junit.Assert.*
import org.junit.Test

class DiscogsEditorialFreshnessTest {
    private val startedAt = 1_000_000L
    private val one = HomeShelf("Álbuns", listOf(
        ShelfItem("Source Album", "Artist", null, null, "discogs:release:50"),
    ))

    @Test fun nonEmptyVerifiedSnapshotKeepsItsTwoHourReuseLimit() {
        val source = UiState.Success(listOf(one))
        assertTrue(discogsEditorialSnapshotReusable(
            startedAt, startedAt + 2L * 60L * 60L * 1_000L - 1L, source,
        ))
        assertFalse(discogsEditorialSnapshotReusable(
            startedAt, startedAt + 2L * 60L * 60L * 1_000L, source,
        ))
        assertFalse(discogsEditorialSnapshotReusable(
            startedAt, startedAt - 1L, source,
        ))
    }

    @Test fun deniedTokenOrRateLimitCanBeRetriedSoonWithoutStaleTwoHourError() {
        val denied: UiState<List<HomeShelf>> = UiState.Error("token required")
        assertTrue(discogsEditorialSnapshotReusable(
            startedAt, startedAt + 29_999L, denied,
        ))
        assertFalse(discogsEditorialSnapshotReusable(
            startedAt, startedAt + 30_000L, denied,
        ))
        assertFalse(discogsEditorialSnapshotReusable(
            startedAt, startedAt + 30_000L, UiState.Success(emptyList()),
        ))
        assertFalse(discogsEditorialSnapshotReusable(
            startedAt, startedAt + 1L, UiState.Loading,
        ))
        assertFalse(discogsEditorialSnapshotReusable(0L, startedAt, denied))
        assertFalse(discogsEditorialSnapshotReusable(startedAt, startedAt, null))
    }

    @Test fun interruptedRefreshRetainsFreshAuthorizedLandingEvenWithNewPartialContent() {
        val old = UiState.Success(listOf(one))
        fun retain(denied: Boolean = false, interrupted: Boolean = true,
            now: Long = startedAt + 1000L, current: Boolean = true,
            previous: UiState<List<HomeShelf>>? = old) =
            com.music.aria.ui.discogsRetainInterruptedLanding(denied, interrupted,
                startedAt, now, previous, current)
        assertTrue(retain())
        assertFalse(retain(denied = true))
        assertFalse(retain(interrupted = false))
        assertFalse(retain(current = false))
        assertFalse(retain(now = startedAt + 2L * 60L * 60L * 1000L))
        assertFalse(retain(previous = UiState.Success(emptyList())))
        assertFalse(retain(previous = UiState.Error("old error")))
    }

    @Test fun partialAndRevokedLandingsNeverReuseTheCompleteSnapshotWindow() {
        val content = UiState.Success(listOf(one))
        assertTrue(discogsEditorialSnapshotReusable(
            startedAt, startedAt + 29_999L, content, completeLanding = false,
        ))
        assertFalse(discogsEditorialSnapshotReusable(
            startedAt, startedAt + 30_000L, content, completeLanding = false,
        ))
        assertFalse(discogsEditorialSnapshotReusable(
            startedAt, startedAt + 1L, content, originalLeaseCurrent = false,
        ))
    }

}
