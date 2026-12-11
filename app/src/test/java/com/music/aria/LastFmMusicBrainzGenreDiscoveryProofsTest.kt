package com.music.aria.ui

import com.music.aria.data.catalog.metadata.LastFmGenreTrackHint
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.*
import org.junit.Test

class LastFmMusicBrainzGenreDiscoveryProofsTest {
    private val mbid = "11111111-1111-4111-8111-111111111111"
    private val row = CanonicalCatalogSearchRow(mbid, CanonicalSearchKind.RECORDING, "Song", "Artist")
    private val snapshot = LastFmGenreDiscoverySnapshot("mb-native:genre", "Jazz",
        BuiltInProviderKeys.MUSICBRAINZ, listOf(row), listOf(LastFmGenreTrackHint(mbid, "Song", "Artist", 1)))

    @Test fun requiresNativeRecordingAndCurrentExactMembership() {
        fun select(current: List<CanonicalCatalogSearchRow>) = selectMusicBrainzGenreDiscovery(
            "mb-native:genre", "Jazz", snapshot, current, true,
        )
        assertEquals(listOf(row), select(listOf(row)))
        assertTrue(select(listOf(row.copy(kind = CanonicalSearchKind.RELEASE_GROUP))).isEmpty())
        assertTrue(select(listOf(row.copy(subtitle = "Other"))).isEmpty())
        assertTrue(select(listOf(row, row.copy(title = "Other"))).isEmpty())
    }

    @Test fun doesNotReuseTheSameLabelAcrossRoutes() {
        assertTrue(selectMusicBrainzGenreDiscovery("other", "Jazz", snapshot, listOf(row), true).isEmpty())
        assertTrue(selectMusicBrainzGenreDiscovery("mb-native:genre", "Jazz", snapshot, listOf(row), false).isEmpty())
    }

    @Test fun delayedInitialPublicationCannotReplaceTheCurrentOrNewerSession() {
        assertTrue(musicBrainzInitialDiscoveryCanReplace(4L, null))
        assertTrue(musicBrainzInitialDiscoveryCanReplace(4L, 3L))
        assertFalse(musicBrainzInitialDiscoveryCanReplace(4L, 4L))
        assertFalse(musicBrainzInitialDiscoveryCanReplace(4L, 5L))
        assertFalse(musicBrainzInitialDiscoveryCanReplace(-1L, null))
    }

    @Test fun editorialProofHasItsOwnExpiryAndRejectsClockRollback() {
        val at = 1000L
        val lifetime = 6L * 60 * 60 * 1000
        assertTrue(musicBrainzGenreProofFresh(at, at))
        assertTrue(musicBrainzGenreProofFresh(at, at + lifetime - 1))
        assertFalse(musicBrainzGenreProofFresh(at, at + lifetime))
        assertFalse(musicBrainzGenreProofFresh(at, at - 1))
        assertFalse(musicBrainzGenreProofFresh(-1, at))
    }

    @Test fun refreshThrottleOnlyAppliesWhileThePreviousAuthorizationLeaseIsCurrent() {
        val at = 1000L
        val window = 15L * 60 * 1000
        fun throttled(
            route: String = "jazz",
            label: String = "Jazz",
            previousRoute: String? = "jazz",
            previousLabel: String? = "Jazz",
            generation: Long = 4,
            previousGeneration: Long = 4,
            now: Long = at + 1,
            previousAttempt: Long = at,
            leaseCurrent: Boolean = true,
        ) = musicBrainzGenreRefreshThrottled(
            route, label, previousRoute, previousLabel, generation,
            previousGeneration, now, previousAttempt, leaseCurrent,
        )
        assertTrue(throttled(now = at + window - 1))
        assertFalse(throttled(now = at + window))
        assertFalse(throttled(leaseCurrent = false))
        assertFalse(throttled(generation = 5))
        assertFalse(throttled(route = "rock", label = "Rock"))
        assertFalse(throttled(label = "Jazz Fusion"))
        assertFalse(throttled(now = at - 1))
    }
}
