package com.music.aria.playback

import com.music.aria.data.model.Song
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyQueueSongSnapshotTest {
    private val json = Json { encodeDefaults = true; explicitNulls = false; ignoreUnknownKeys = true }
    private val song = Song(
        videoId = "legacy", title = "Track", artist = "Artist",
        thumbnailUrl = null, catalogRecordingSourceId = "source-recording", isAudioPreview = true,
    )

    @Test fun v1OmitsExtendedMetadataAndReadsHistoricalDefaults() {
        val raw = json.encodeToString(LegacyQueueSongSnapshot.from(song, includeExtendedMetadata = false))
        assertFalse(raw.contains("catalogRecordingSourceId"))
        assertFalse(raw.contains("isAudioPreview"))
        val restored = requireNotNull(json.decodeFromString<LegacyQueueSongSnapshot>(raw).toSong(false))
        assertNull(restored.catalogRecordingSourceId)
        assertFalse(restored.isAudioPreview)
        assertEquals(song.videoId, restored.videoId)
    }

    @Test fun v2CompatibilityRowPreservesExtendedMetadata() {
        val raw = json.encodeToString(LegacyQueueSongSnapshot.from(song))
        val snapshot = json.decodeFromString<LegacyQueueSongSnapshot>(raw)
        assertTrue(raw.contains("isAudioPreview"))
        assertEquals("source-recording", snapshot.toSong()?.catalogRecordingSourceId)
        assertTrue(requireNotNull(snapshot.toSong()).isAudioPreview)
        assertNull(snapshot.toSong(false)?.catalogRecordingSourceId)
        assertFalse(requireNotNull(snapshot.toSong(false)).isAudioPreview)
    }
}
