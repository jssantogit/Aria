package com.music.aria.ui.screens

import com.music.aria.ui.components.RatingDisplay
import org.junit.Assert.assertEquals
import org.junit.Test

class AmsLocalRatingDiagnosticsTest {
    @Test fun duplicateExternalIdWithConflictingMetadataIsNotResolved() {
        val a = CatalogLibraryTrackReference("apple_music_web", "a", "Track", "Artist", albumTitle = "Album")
        val b = a.copy(externalId = "b")
        assertEquals(listOf(a, b), unambiguousAmsRatingReferences(listOf(a, b, a)))
        assertEquals(listOf(b), unambiguousAmsRatingReferences(listOf(a, b, a.copy(albumTitle = "Other"))))
    }

    @Test fun countsLocalMatchRatingLookupAndVisibleStarsSeparately() {
        val counts = amsRatingPresentationCounts(
            references = 4,
            recordingIds = mapOf("a" to "recording-1", "b" to "recording-2", "c" to "recording-3"),
            byRecordingId = mapOf(
                "recording-1" to RatingDisplay(localValue = 4.0),
                "recording-2" to RatingDisplay(),
            ),
        )
        assertEquals(AmsRatingPresentationCounts(4, 3, 1, 1, 2, 1), counts)
    }

    @Test fun duplicateCanonicalIdentityCountsVisibleRowsWithoutLoggingIds() {
        val counts = amsRatingPresentationCounts(
            references = 2,
            recordingIds = mapOf("a" to "recording-1", "b" to "recording-1"),
            byRecordingId = mapOf("recording-1" to RatingDisplay(remoteValue = 3)),
        )
        assertEquals(AmsRatingPresentationCounts(2, 2, 2, 2, 0, 0), counts)
    }
}
