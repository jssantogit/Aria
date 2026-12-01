package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class TemporalTasteEvidenceTest {
    @Test
    fun windowedNativeEventsExposeTasteChangeWithoutChangingDirectStarsOrLeakingFutureEvents() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val day = 86_400_000L
            val cutoff = SyntheticListeningScenario.START + 28 * day
            var now = cutoff - 29 * day
            val events = RoomListeningEventStore(db.listeningEventDao(), clock = ListeningClock { now })
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { now })
            suspend fun end(id: String, at: Long, cause: PlaybackEndCause, duration: Long) {
                now = at - duration.coerceAtLeast(1L)
                events.recordPlaybackStarted(PlaybackStart(recordingId = id,
                    selectionIntent = SelectionIntent.MANUAL, selectionOrigin = SelectionOrigin.LIBRARY))
                now = at
                events.recordPlaybackEnded(PlaybackEnd(recordingId = id,
                    listenedDurationMs = duration, recordingDurationMs = 180_000L, endCause = cause))
            }
            ratings.setRecordingRating("former", 5.0)
            end("former", cutoff - 28 * day - 3_600_000L, PlaybackEndCause.ENDED, 180_000L)
            end("former", cutoff - 28 * day, PlaybackEndCause.ENDED, 180_000L)
            end("new", cutoff - 27 * day, PlaybackEndCause.NEXT, 15_000L)
            end("former", cutoff - 8 * day, PlaybackEndCause.ENDED, 180_000L)
            end("new", cutoff - 7 * day - 1, PlaybackEndCause.NEXT, 15_000L)
            end("former", cutoff - 7 * day, PlaybackEndCause.NEXT, 15_000L)
            end("new", cutoff - 6 * day, PlaybackEndCause.ENDED, 180_000L)
            end("former", cutoff - 5 * day, PlaybackEndCause.NEXT, 100_000L)
            end("new", cutoff - 4 * day, PlaybackEndCause.ENDED, 180_000L)
            end("interrupted", cutoff - day, PlaybackEndCause.STOPPED, 35_000L)
            end("former", cutoff, PlaybackEndCause.ENDED, 180_000L)
            end("former", cutoff + day, PlaybackEndCause.ENDED, 180_000L)
            val ids = listOf("former", "new", "cold", "interrupted", "former")
            val result = RoomTemporalTasteEvidenceReader(db, chunkSize = 1).read(ids, cutoff)
            assertEquals(result, RoomTemporalTasteEvidenceReader(db).read(ids.reversed(), cutoff))
            assertEquals(TasteWindowEvidence(2, 0, 0), result.getValue("former").older)
            assertEquals(TasteWindowEvidence(0, 1, 1), result.getValue("former").recent)
            assertEquals(TasteWindowEvidence(0, 2, 0), result.getValue("new").older)
            assertEquals(TasteWindowEvidence(2, 0, 0), result.getValue("new").recent)
            assertTrue(requireNotNull(result.getValue("former").change) < 0.0)
            assertTrue(requireNotNull(result.getValue("new").change) > 0.0)
            assertNull(result.getValue("cold").change)
            assertNull(result.getValue("interrupted").recent.balance)
            assertEquals(5.0, requireNotNull(ratings.currentRating("former")).value, 0.0)
            assertEquals(1, ratings.ratingHistory("former").size)
        } finally { db.close() }
    }

    @Test
    fun sparseAndUnknownEvidenceCannotDeclareTasteDrift() {
        val empty = TasteWindowEvidence(0, 0, 0)
        assertNull(empty.balance)
        assertNull(TemporalTasteEvidence("a", TasteWindowEvidence(10, 0, 0), empty).change)
        assertNull(TemporalTasteEvidence("b", TasteWindowEvidence(1, 0, 0),
            TasteWindowEvidence(0, 10, 0)).change)
        assertEquals(0.0, requireNotNull(TemporalTasteEvidence("c", TasteWindowEvidence(2, 2, 0),
            TasteWindowEvidence(3, 3, 0)).change), 0.0)
    }
}
