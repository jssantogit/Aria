package com.music.aria.data.stats

import com.music.aria.data.catalog.RatingBackupLocalRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RatingLocalPathMetadataTest {
    private val folder = "Music/Library/Rock/Lócal Band/Album 2"
    private val row = RatingBackupLocalRow(
        "local", "/sdcard/$folder/01 24 Hours (Live).flac", null, null,
        trackTitle = "01 24 Hours (Live)", trackArtist = "Unknown Artist", durationMs = 180_000L,
    )

    private fun resolve(rows: List<RatingBackupLocalRow>, title: String = "24 Hours (Live)",
        artist: String = "Lo\u0301cal Band", album: String? = "Album 2", duration: Long? = 179_500L,
        number: Int? = 1,
    ) = RatingLocalPathMetadata(rows).resolve(title, artist, album, duration, number)

    @Test fun requiresCompleteTrackHierarchyAndPreservesNumericTitlesAccentsAndVersions() {
        assertEquals("local", resolve(listOf(row)).recordingId)
        assertNull(resolve(listOf(row), title = "Hours (Live)").recordingId)
        assertNull(resolve(listOf(row), title = "24 Hours").recordingId)
        assertNull(resolve(listOf(row), artist = "Local Band").recordingId)
        assertNull(resolve(listOf(row), album = "Album 2 (Deluxe)").recordingId)
        assertNull(resolve(listOf(row), album = null).recordingId)
        assertNull(resolve(listOf(row.copy(path = "Music/01 24 Hours (Live).flac"))).recordingId)
        assertNull(resolve(listOf(row.copy(path = "$folder/24 Hours (Live).txt"))).recordingId)
    }

    @Test fun takesOnlyOneCanonicalRecordingAndDoesNotOverridePositiveTags() {
        val copy = row.copy(path = "$folder/01 24 Hours (Live).mp3")
        assertEquals("local", resolve(listOf(row, copy)).recordingId)
        assertEquals("path_ambiguous", resolve(listOf(row, copy.copy(recordingId = "another"))).reason)
        assertEquals("path_metadata_conflict", resolve(listOf(row.copy(trackTitle = "Different"))).reason)
        assertNull(resolve(listOf(row.copy(trackArtist = "Different Band"))).recordingId)
        assertNull(resolve(listOf(row.copy(releaseTitle = "Another Album"))).recordingId)
        assertNull(resolve(listOf(row.copy(trackNumber = 3))).recordingId)
        assertNull(resolve(listOf(row), duration = 184_000L).recordingId)
        assertNull(resolve(listOf(row), number = 2).recordingId)
    }
}
