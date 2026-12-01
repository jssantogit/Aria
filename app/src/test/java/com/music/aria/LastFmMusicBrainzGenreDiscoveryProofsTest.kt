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
}
