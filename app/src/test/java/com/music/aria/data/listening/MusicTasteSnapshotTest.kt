package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLibraryAvailabilityRepository
import com.music.aria.data.catalog.CanonicalLibraryProviderConfigurationReader
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.MediaAssetTagsEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.RoomCanonicalLibraryAvailabilityStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MusicTasteSnapshotTest {
    @Test
    fun realRoomSnapshotPreservesHistoricalRatingsAndIndependentTemporalEvidence() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val catalog = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java)
                .allowMainThreadQueries().build()
            try {
                val source = "opensubsonic:home"
                val ids = listOf("old", "recent", "cleared", "unknown", "neutral")
                val dao = catalog.catalogDao()
                for (id in ids) {
                    dao.upsertRecording(RecordingEntity(id, id, "Artist", 180_000L))
                    dao.upsertMediaAsset(MediaAssetEntity("asset:$id", id, source, id,
                        "opensubsonic://home/$id", null, null, null, null))
                    if (id != "unknown") {
                        val tag = if (id == "old") "Pop" else "Ambient"
                        dao.upsertMediaAssetTags(MediaAssetTagsEntity("asset:$id",
                            "[\"$tag\"]", null))
                    }
                }
                val day = 86_400_000L
                val cutoff = SyntheticListeningScenario.START + 28 * day
                var now = cutoff - 20 * day
                val ratings = RoomRecordingRatingStore(listening.recordingRatingDao(), nowEpochMs = { now })
                val events = RoomListeningEventStore(listening.listeningEventDao(), clock = ListeningClock { now })
                ratings.setRecordingRating("old", 5.0)
                ratings.setRecordingRating("cleared", 5.0)
                now = cutoff - 2 * day
                ratings.setRecordingRating("recent", 4.5)
                ratings.setRecordingRating("cleared", 4.0)
                ratings.clearRecordingRating("cleared")
                ratings.setRecordingRating("neutral", 3.0)
                for (id in listOf("old", "recent")) {
                    repeat(2) {
                        now += 180_000L
                        events.recordPlaybackStarted(PlaybackStart(recordingId = id,
                            selectionIntent = SelectionIntent.MANUAL, selectionOrigin = SelectionOrigin.LIBRARY))
                        now += 180_000L
                        events.recordPlaybackEnded(PlaybackEnd(recordingId = id,
                            listenedDurationMs = 180_000L, recordingDurationMs = 180_000L,
                            endCause = if (id == "old") PlaybackEndCause.STOPPED else PlaybackEndCause.ENDED))
                    }
                }
                now = cutoff
                ratings.setRecordingRating("old", 1.0)
                now += day
                ratings.setRecordingRating("unknown", 5.0)
                val before = ratings.ratedRecordings()
                var scope = setOf(source)
                val reader = RoomMusicTasteSnapshotReader(listening, MusicSemanticEvidenceReader(
                    CanonicalLibraryAvailabilityRepository(RoomCanonicalLibraryAvailabilityStore(dao),
                        CanonicalLibraryProviderConfigurationReader { scope }),
                ))
                val snapshot = reader.read(ids + "old", cutoff)
                assertEquals(5.0, requireNotNull(snapshot.directRatings.getValue("old").stars), 0.0)
                assertEquals(4.5, requireNotNull(snapshot.directRatings.getValue("recent").stars), 0.0)
                assertNull(snapshot.directRatings.getValue("cleared").stars)
                assertEquals(3.0, requireNotNull(snapshot.directRatings.getValue("neutral").stars), 0.0)
                assertFalse(snapshot.directRatings.containsKey("unknown"))
                assertEquals(2, snapshot.profiles.profiles.size)
                val old = snapshot.profiles.profiles.single { it.horizon == MusicTasteHorizon.LONG_TERM }
                val recent = snapshot.profiles.profiles.single { it.horizon == MusicTasteHorizon.RECENT }
                assertTrue(old.centroid.containsKey("genre:pop"))
                assertTrue(recent.centroid.containsKey("genre:ambient"))
                assertEquals(1, old.explicitSeedCount)
                assertEquals(1, recent.explicitSeedCount)
                assertEquals(0, recent.behaviorSeedCount)
                assertEquals(snapshot, reader.read(ids.reversed(), cutoff))
                assertEquals(before, ratings.ratedRecordings())
                scope = emptySet()
                val revoked = reader.read(ids, cutoff)
                assertTrue(revoked.profiles.profiles.isEmpty())
                assertEquals(snapshot.directRatings, revoked.directRatings)
                assertEquals(before, ratings.ratedRecordings())
            } finally { listening.close() }
        } finally { catalog.close() }
    }

    @Test
    fun assemblerRejectsFutureOrMismatchedEvidence() {
        val cutoff = SyntheticListeningScenario.END
        val semantics = mapOf("a" to MusicSemanticEvidence(
            "a", emptyMap(), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN),
        ))
        val temporal = mapOf("a" to TemporalTasteEvidence("a",
            TasteWindowEvidence(0, 0, 0), TasteWindowEvidence(0, 0, 0)))
        val assembler = MusicTasteEvidenceAssembler()
        try {
            assembler.assemble(cutoff, semantics, temporal,
                mapOf("a" to MusicTasteDirectRating("a", 5.0, cutoff)))
            fail("Rating at cutoff must not be observed")
        } catch (_: IllegalArgumentException) { }
        try {
            assembler.assemble(cutoff, semantics, emptyMap(), emptyMap())
            fail("Missing temporal evidence must not silently disappear")
        } catch (_: IllegalArgumentException) { }
    }
}
