package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class PersonalRankerTemporalBoundaryTest {
    @Test
    fun futureDatedRatingAndPlaybackEvidenceDoNotReceiveFreshRecencyBoostOrCooldown() = runTest {
        val database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            val now = 1_700_000_000_000L
            val future = now + DAY_MS
            var writeTime = now - DAY_MS
            var sequence = 0
            val events = RoomListeningEventStore(
                dao = database.listeningEventDao(),
                clock = ListeningClock { writeTime },
                idGenerator = ListeningIdGenerator { "future-${++sequence}" },
            )
            val ratings = RoomRecordingRatingStore(
                database.recordingRatingDao(),
                nowEpochMs = { writeTime },
            )

            events.recordPlaybackStarted(
                PlaybackStart(
                    recordingId = "future-listen",
                    selectionIntent = SelectionIntent.MANUAL,
                    selectionOrigin = SelectionOrigin.LIBRARY,
                ),
            )
            events.recordPlaybackEnded(
                PlaybackEnd(
                    recordingId = "future-listen",
                    listenedDurationMs = 180_000L,
                    recordingDurationMs = 180_000L,
                    endCause = PlaybackEndCause.ENDED,
                ),
            )
            writeTime = future
            ratings.setRecordingRating("future-rating", 5.0)
            repeat(55) {
                events.recordPlaybackStarted(
                    PlaybackStart(
                        recordingId = "future-listen",
                        selectionIntent = SelectionIntent.MANUAL,
                        selectionOrigin = SelectionOrigin.LIBRARY,
                    ),
                )
            }
            events.recordPlaybackEnded(
                PlaybackEnd(
                    recordingId = "future-listen",
                    listenedDurationMs = 180_000L,
                    recordingDurationMs = 180_000L,
                    endCause = PlaybackEndCause.ENDED,
                ),
            )
            events.recordPlaybackStarted(
                PlaybackStart(
                    recordingId = "future-only",
                    selectionIntent = SelectionIntent.MANUAL,
                    selectionOrigin = SelectionOrigin.LIBRARY,
                ),
            )

            val ranker = PersonalRanker(events, ratings, nowEpochMs = { now })
            val candidates = listOf("future-rating", "future-listen", "future-only").map(::RecommendationCandidate)
            val ranked = ranker.rank(candidates).associateBy { it.recordingId }
            val grouped = ranker.rankWithEvidence(
                candidates,
                RoomRecommendationEvidenceReader(database),
            ).associateBy { it.recordingId }

            val rated = requireNotNull(ranked["future-rating"])
            assertEquals(60.0, rated.components.explicitPreference, 0.0)
            assertEquals(0.0, rated.components.recentRatingChange, 0.0)
            assertFalse(RecommendationReason.RECENT_RATING_SET in rated.reasons)

            val listened = requireNotNull(ranked["future-listen"])
            assertEquals(1L, listened.features.behaviorSummary.starts)
            assertEquals(1L, listened.features.behaviorSummary.completions)
            assertEquals(now - DAY_MS, listened.features.behaviorSummary.lastEventAtEpochMs)
            assertEquals(1, listened.features.manualSelections)
            assertFalse(listened.features.behaviorSummaryReliable)
            assertEquals(4.0, listened.components.completionEvidence, 0.0)
            assertEquals(2.0, listened.components.manualSelectionEvidence, 0.0)
            assertEquals(0.0, listened.components.recentListeningCooldown, 0.0)
            assertTrue(RecommendationReason.COMPLETION_HEAVY in listened.reasons)
            assertTrue(RecommendationReason.MANUAL_SELECTION_SIGNAL in listened.reasons)
            assertFalse(RecommendationReason.RECENT_LISTEN_COOLDOWN in listened.reasons)

            val groupedListened = requireNotNull(grouped["future-listen"])
            assertEquals(1L, groupedListened.features.behaviorSummary.completions)
            assertEquals(now - DAY_MS, groupedListened.features.behaviorSummary.lastEventAtEpochMs)
            assertEquals(1, groupedListened.features.manualSelections)
            assertFalse(groupedListened.features.behaviorSummaryReliable)
            assertEquals(4.0, groupedListened.components.completionEvidence, 0.0)
            assertEquals(0.0, groupedListened.components.recentListeningCooldown, 0.0)

            val futureOnly = requireNotNull(ranked["future-only"])
            assertEquals(0L, futureOnly.features.behaviorSummary.starts)
            assertEquals(0L, futureOnly.features.behaviorSummary.completions)
            assertEquals(null, futureOnly.features.behaviorSummary.lastEventAtEpochMs)
            assertFalse(futureOnly.features.behaviorSummaryReliable)
            val groupedFutureOnly = requireNotNull(grouped["future-only"])
            assertEquals(0L, groupedFutureOnly.features.behaviorSummary.starts)
            assertEquals(0L, groupedFutureOnly.features.behaviorSummary.completions)
            assertFalse(groupedFutureOnly.features.behaviorSummaryReliable)
        } finally {
            database.close()
        }
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
