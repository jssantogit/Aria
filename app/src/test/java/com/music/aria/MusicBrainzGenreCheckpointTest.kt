package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class MusicBrainzGenreCheckpointTest {
    private val row = NativeGenreObservation(
        NativeGenreKey(BuiltInProviderKeys.MUSICBRAINZ, null, "id", NativeGenreKind.GENRE),
        "Jazz", NativeGenreEvidence.NATIVE_TAXONOMY,
    )

    @Test fun resumesPastTwentyPagesUsingRawOffsets() {
        var state = MusicBrainzGenreCheckpoint()
        repeat(20) { index ->
            state = requireNotNull(state.accept(MusicBrainzCatalogPage(listOf(row), 2001, index * 100, 100)))
        }
        assertEquals(2000, state.nextOffset)
        assertFalse(state.complete)
        val finished = requireNotNull(state.accept(MusicBrainzCatalogPage(emptyList(), 2001, 2000, 1)))
        assertTrue(finished.complete)
        assertEquals(20, finished.rows.size)
    }

    @Test fun failedOrChangedPageDoesNotConsumeCursor() {
        val first = requireNotNull(MusicBrainzGenreCheckpoint().accept(
            MusicBrainzCatalogPage(listOf(row), 3, 0, 1)))
        assertNull(first.accept(MusicBrainzCatalogPage(emptyList(), 3, 1, 0)))
        assertNull(first.accept(MusicBrainzCatalogPage(listOf(row), 4, 1, 1)))
        assertNull(first.accept(MusicBrainzCatalogPage(listOf(row), 3, 0, 1)))
        assertEquals(1, first.nextOffset)
        assertEquals(listOf(row), first.rows)
    }

    @Test fun emptyDirectoryIsTerminalButEmptyFilteredPageIsNot() {
        assertTrue(requireNotNull(MusicBrainzGenreCheckpoint().accept(
            MusicBrainzCatalogPage(emptyList(), 0, 0, 0))).complete)
        val filtered = requireNotNull(MusicBrainzGenreCheckpoint().accept(
            MusicBrainzCatalogPage(emptyList(), 2, 0, 1)))
        assertEquals(1, filtered.nextOffset)
        assertFalse(filtered.complete)
    }

    @Test fun conflictingObservationsSurviveUntilSnapshotValidation() {
        val first = requireNotNull(MusicBrainzGenreCheckpoint().accept(
            MusicBrainzCatalogPage(listOf(row), 2, 0, 1)))
        val second = requireNotNull(first.accept(
            MusicBrainzCatalogPage(listOf(row.copy(title = "Rock")), 2, 1, 1)))
        assertEquals(2, second.rows.size)
        assertTrue(dynamicNativeGenres(second.rows, setOf(BuiltInProviderKeys.MUSICBRAINZ)).isEmpty())
    }
}
