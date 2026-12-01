package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RecommendationEvidenceParityTest {
    @Test
    fun boundedSnapshotsMatchPointReadsAndFullRankAcrossChunksAndRatingTransitions() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            var now = SyntheticListeningScenario.START
            var seq = 0
            val events = RoomListeningEventStore(db.listeningEventDao(),
                clock = object : ListeningClock { override fun nowEpochMs() = now },
                idGenerator = object : ListeningIdGenerator { override fun nextId() = "parity-${(++seq).toString().padStart(6, '0')}" })
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { now })
            val ids = listOf("favorite", "former", "cleared", "neutral", "cold", "played", "other")
            ratings.setRecordingRating("favorite", 5.0)
            ratings.setRecordingRating("former", 5.0)
            ratings.setRecordingRating("cleared", 4.0)
            ratings.setRecordingRating("neutral", 3.0)
            now += 1_000
            ratings.setRecordingRating("former", 4.5)
            ratings.clearRecordingRating("cleared")
            repeat(30) { index ->
                // Equal timestamps deliberately exercise the exact descending ID tiebreaker.
                events.recordPlaybackStarted(PlaybackStart(recordingId = "played",
                    selectionIntent = if (index % 2 == 0) SelectionIntent.MANUAL else SelectionIntent.REPLAY,
                    selectionOrigin = SelectionOrigin.LIBRARY))
                events.recordPlaybackEnded(PlaybackEnd(recordingId = "played",
                    listenedDurationMs = if (index % 3 == 0) 15_000L else 180_000L,
                    recordingDurationMs = 180_000L,
                    endCause = if (index % 3 == 0) PlaybackEndCause.NEXT else PlaybackEndCause.ENDED))
            }
            now += 1_000
            val reader = RoomRecommendationEvidenceReader(db, chunkSize = 2)
            val snapshot = reader.read(ids + "played", 50)
            assertEquals(ids.toSet(), snapshot.keys)
            for (id in ids) {
                val actual = snapshot.getValue(id)
                assertEquals(ratings.explicitRatingSignal(id), actual.rating)
                assertEquals(events.behaviorSummary(id), actual.summary)
                assertEquals(events.recentEventsForRecording(id, 50), actual.recentEvents)
            }
            assertEquals(50, snapshot.getValue("played").recentEvents.size)
            assertEquals(30L, snapshot.getValue("played").summary.starts)
            assertNull(snapshot.getValue("cleared").rating.currentRating)
            assertEquals(RecordingRatingDirection.CLEARED, snapshot.getValue("cleared").rating.lastChangeDirection)
            assertTrue(snapshot.getValue("cleared").rating.hasExplicitFeedback)
            assertTrue(!snapshot.getValue("cold").rating.hasExplicitFeedback)
            assertEquals(RecordingRatingDirection.DECREASED, snapshot.getValue("former").rating.lastChangeDirection)
            val ranker = PersonalRanker(events, ratings, nowEpochMs = { now })
            val candidates = (ids.reversed() + ids).map(::RecommendationCandidate)
            assertEquals(ranker.rank(candidates), ranker.rankWithEvidence(candidates, reader))
            val before = ratings.ratingHistory("former")
            now += 1_000
            ratings.setRecordingRating("former", 5.0)
            val afterWrite = reader.read(ids, 50)
            assertEquals(4.5, requireNotNull(snapshot.getValue("former").rating.currentRating), 0.0)
            assertEquals(5.0, requireNotNull(afterWrite.getValue("former").rating.currentRating), 0.0)
            assertEquals(before.size + 1, ratings.ratingHistory("former").size)
            assertEquals(ranker.rank(candidates), ranker.rankWithEvidence(candidates, reader))
        } finally { db.close() }
    }

    @Test
    fun evidenceReaderAndRankerRejectMalformedRequestsAndIncompleteResults() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val reader = RoomRecommendationEvidenceReader(db)
            val ranker = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()),
                RoomRecordingRatingStore(db.recordingRatingDao()))
            assertTrue(reader.read(emptyList(), 50).isEmpty())
            assertTrue(ranker.rankWithEvidence(emptyList(), reader).isEmpty())
            try {
                reader.read(listOf(""), 50)
                fail("Blank ID accepted")
            } catch (_: IllegalArgumentException) { }
            try {
                ranker.rankWithEvidence(listOf(RecommendationCandidate("a")),
                    RecommendationEvidenceReader { _, _ -> emptyMap() })
                fail("Incomplete snapshot accepted")
            } catch (_: IllegalArgumentException) { }
            val good = reader.read(listOf("a", "b"), 50)
            try {
                ranker.rankWithEvidence(listOf(RecommendationCandidate("a")),
                    RecommendationEvidenceReader { _, _ -> mapOf("a" to good.getValue("b")) })
                fail("Foreign evidence accepted")
            } catch (_: IllegalArgumentException) { }
        } finally { db.close() }
    }
}
