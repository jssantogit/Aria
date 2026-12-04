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
    private fun fixedEvidenceReader(
        result: Map<String, RecommendationEvidence>,
    ): RecommendationEvidenceReader = object : RecommendationEvidenceReader {
        override suspend fun read(
            recordingIds: List<String>,
            recentEventLimit: Int,
        ): Map<String, RecommendationEvidence> = result

        override suspend fun readAtOrBefore(
            recordingIds: List<String>,
            recentEventLimit: Int,
            cutoffEpochMs: Long,
        ): Map<String, RecommendationEvidence> = result
    }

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
    fun wholeRequestScopeIsExplicitBoundedAndMatchesQuiescentChunkedReader() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { 10_000L })
            val events = RoomListeningEventStore(db.listeningEventDao())
            val ranker = PersonalRanker(events, ratings, nowEpochMs = { 20_000L })
            ratings.setRecordingRating("a", 4.5)
            ratings.setRecordingRating("b", 5.0)
            val candidates = listOf("a", "b", "c", "d", "e").map(::RecommendationCandidate)
            val scoped = RoomRecommendationEvidenceReader(db, chunkSize = 2,
                consistency = RecommendationSnapshotConsistency.WHOLE_REQUEST,
                maxConsistentCandidates = 5)
            assertEquals(ranker.rank(candidates), ranker.rankWithEvidence(candidates, scoped))
            assertEquals(RoomRecommendationEvidenceReader(db, chunkSize = 2).read(
                candidates.map { it.recordingId }, 50), scoped.read(candidates.map { it.recordingId }, 50))
            try {
                ranker.rankWithEvidence(candidates + RecommendationCandidate("f"), scoped)
                fail("Oversized whole-request transaction accepted")
            } catch (_: IllegalArgumentException) { }
            // Bound counts unique canonical IDs, not duplicate input rows.
            assertEquals(ranker.rank(candidates), ranker.rankWithEvidence(candidates + candidates, scoped))
        } finally { db.close() }
    }

    @Test
    fun rankerHoldsOneReaderScopeAcrossMultipleScoringChunks() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val real = RoomRecommendationEvidenceReader(db)
            var inScope = false
            var calls = 0
            var scopes = 0
            val tracking = object : RecommendationEvidenceReader {
                override suspend fun <T> withReadScope(recordingCount: Int, block: suspend () -> T): T {
                    assertEquals(501, recordingCount)
                    assertTrue(!inScope)
                    scopes++
                    inScope = true
                    return try { block() } finally { inScope = false }
                }

                override suspend fun read(recordingIds: List<String>, recentEventLimit: Int): Map<String, RecommendationEvidence> =
                    real.read(recordingIds, recentEventLimit)

                override suspend fun readAtOrBefore(
                    recordingIds: List<String>,
                    recentEventLimit: Int,
                    cutoffEpochMs: Long,
                ): Map<String, RecommendationEvidence> {
                    assertTrue(inScope)
                    assertTrue(recordingIds.size <= 500)
                    calls++
                    return real.readAtOrBefore(recordingIds, recentEventLimit, cutoffEpochMs)
                }
            }
            val ranker = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()),
                RoomRecordingRatingStore(db.recordingRatingDao()), nowEpochMs = { 20_000L })
            val candidates = List(501) { RecommendationCandidate("scope-$it") }
            assertEquals(501, ranker.rankWithEvidence(candidates, tracking).size)
            assertEquals(1, scopes)
            assertEquals(2, calls)
            assertTrue(!inScope)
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
                    fixedEvidenceReader(emptyMap()))
                fail("Incomplete snapshot accepted")
            } catch (_: IllegalArgumentException) { }
            val good = reader.read(listOf("a", "b"), 50)
            try {
                ranker.rankWithEvidence(listOf(RecommendationCandidate("a")),
                    fixedEvidenceReader(mapOf("a" to good.getValue("b"))))
                fail("Foreign evidence accepted")
            } catch (_: IllegalArgumentException) { }
        } finally { db.close() }
    }
}
