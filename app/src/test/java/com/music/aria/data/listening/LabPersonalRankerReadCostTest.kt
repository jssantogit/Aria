package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
import com.music.aria.data.catalog.CanonicalLibraryAvailabilityReader
import com.music.aria.data.catalog.CanonicalRecordingArtistGroupingReader
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Instrument read boundaries, not estimated SQL counts or device latency claims. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LabPersonalRankerReadCostTest {
    @Test
    fun roomBaselineReadsScaleWithUniqueCandidatesEvenWhenOutputIsSmall() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val now = SyntheticListeningScenario.START
            val events = RoomListeningEventStore(db.listeningEventDao(),
                clock = object : ListeningClock { override fun nowEpochMs() = now })
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { now })
            val ids = List(128) { "cost-${it.toString().padStart(4, '0')}" }
            for (id in ids.take(8)) ratings.setRecordingRating(id, 4.5)
            for (id in ids.takeLast(8)) {
                events.recordPlaybackStarted(PlaybackStart(recordingId = id, selectionIntent = SelectionIntent.MANUAL,
                    selectionOrigin = SelectionOrigin.LIBRARY))
                events.recordPlaybackEnded(PlaybackEnd(recordingId = id, listenedDurationMs = 180_000L,
                    recordingDurationMs = 180_000L, endCause = PlaybackEndCause.ENDED))
            }
            val behavior = CountingBehavior(events)
            val explicit = CountingRating(ratings)
            val ranker = PersonalRanker(behavior, explicit, nowEpochMs = { now })
            val candidates = (ids + ids.take(16)).map(::RecommendationCandidate)
            val started = System.nanoTime()
            val result = ranker.rank(candidates)
            val elapsedNs = System.nanoTime() - started
            assertEquals(ids.size, result.size)
            assertEquals(ids.toSet(), result.map { it.recordingId }.toSet())
            assertEquals(ids.size, explicit.signals)
            assertEquals(ids.size, behavior.summaries)
            assertEquals(ids.size, behavior.recent)
            assertTrue(result.take(10).all { it.score.isFinite() })
            val groupedStart = System.nanoTime()
            val grouped = ranker.rankWithEvidence(candidates, RoomRecommendationEvidenceReader(db, chunkSize = 64))
            val groupedElapsedNs = System.nanoTime() - groupedStart
            assertEquals(result, grouped)
            // Both arms use the same clock and complete score projection. Timings are
            // diagnostic host observations, not thresholds or claims of device speedup.
            println("RecommendationLab evidence-parity pointElapsedNs=$elapsedNs groupedElapsedNs=$groupedElapsedNs")
            assertEquals(8, ratings.ratedRecordings().size)
            println("RecommendationLab read-cost unique=${ids.size} ratingSignals=${explicit.signals} " +
                "summaries=${behavior.summaries} recentEventReads=${behavior.recent} hostElapsedNs=$elapsedNs")
            val source = LibraryRecommendationCandidateSource(
                CanonicalLibraryAvailabilityReader { ids + ids.take(16) },
            )
            val context = SessionContextReranker(
                object : ListeningSessionContextReader {
                    override suspend fun currentSession(atEpochMs: Long): ListeningSession? = null
                    override suspend fun eventsForSession(sessionId: String): List<ListeningEvent> = emptyList()
                },
                nowEpochMs = { now },
            )
            val diversity = ArtistAwareDiversityReranker(
                object : CanonicalRecordingArtistGroupingReader {
                    override suspend fun artistIdsByRecording(recordingIds: List<String>): Map<String, List<String>> =
                        recordingIds.associateWith { listOf("artist-${it.takeLast(2).toInt() % 4}") }
                },
            )
            val baseline = LibraryRecommendationPipeline(source, ranker, context, diversity)
            val batched = LibraryRecommendationPipeline(
                source, ranker, context, diversity,
                recommendationEvidenceReader = RoomRecommendationEvidenceReader(db, chunkSize = 64),
            )
            val full = baseline.rank()
            val limited = baseline.rank(limit = 10)
            val pointReadsBefore = listOf(explicit.signals, behavior.summaries, behavior.recent)
            assertEquals(ids.size, full.size)
            assertEquals(full.take(10), limited)
            assertEquals(full, batched.rank())
            assertEquals(limited, batched.rank(limit = 10))
            assertEquals(pointReadsBefore, listOf(explicit.signals, behavior.summaries, behavior.recent))
        } finally { db.close() }
    }

    private class CountingBehavior(private val delegate: ListeningBehaviorReader) : ListeningBehaviorReader by delegate {
        var summaries = 0
            private set
        var recent = 0
            private set
        override suspend fun behaviorSummary(recordingId: String): RecordingBehaviorSummary {
            summaries++
            return delegate.behaviorSummary(recordingId)
        }
        override suspend fun recentEventsForRecording(recordingId: String, limit: Int): List<ListeningEvent> {
            recent++
            return delegate.recentEventsForRecording(recordingId, limit)
        }
    }

    private class CountingRating(private val delegate: ExplicitRecordingRatingReader) : ExplicitRecordingRatingReader by delegate {
        var signals = 0
            private set
        override suspend fun explicitRatingSignal(recordingId: String): ExplicitRecordingRatingSignal {
            signals++
            return delegate.explicitRatingSignal(recordingId)
        }
    }
}
