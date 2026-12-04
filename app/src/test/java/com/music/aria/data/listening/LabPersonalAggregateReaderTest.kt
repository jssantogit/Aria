package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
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
class LabPersonalAggregateReaderTest {
    private val cutoff = SyntheticListeningScenario.END
    private val day = SyntheticListeningScenario.DAY
    private fun semantic(id: String) = MusicSemanticEvidence(id, mapOf(
        MusicSemanticField.GENRE to MusicSemanticLabels(setOf("g"), MusicSemanticCoverage.COMPLETE),
        MusicSemanticField.STYLE to MusicSemanticLabels(setOf("s"), MusicSemanticCoverage.COMPLETE),
    ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))

    @Test fun aggregatesMatchRawHistoryIncludingOldEvidenceClearAndBoundary() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            var now = cutoff - 50 * day
            var sequence = 0
            val store = RoomListeningEventStore(db.listeningEventDao(),
                clock = object : ListeningClock { override fun nowEpochMs() = now },
                idGenerator = object : ListeningIdGenerator { override fun nextId() = "aggregate-${++sequence}" })
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { now })
            val events = mutableListOf<LabObservation>()
            val actions = mutableListOf<LabRatingAction>()
            suspend fun observe(id: String, ended: Long, outcome: LabOutcome) {
                val duration = when (outcome) {
                    LabOutcome.COMPLETED -> 180_000L
                    LabOutcome.EARLY_SKIP -> 15_000L
                    LabOutcome.LATE_SKIP -> 100_000L
                    LabOutcome.INTERRUPTED -> 35_000L
                }
                now = ended - duration
                store.recordPlaybackStarted(PlaybackStart(recordingId = id, selectionIntent = SelectionIntent.MANUAL, selectionOrigin = SelectionOrigin.LIBRARY))
                now = ended
                val cause = when (outcome) {
                    LabOutcome.COMPLETED -> PlaybackEndCause.ENDED
                    LabOutcome.EARLY_SKIP, LabOutcome.LATE_SKIP -> PlaybackEndCause.NEXT
                    LabOutcome.INTERRUPTED -> PlaybackEndCause.STOPPED
                }
                val terminal = store.recordPlaybackEnded(PlaybackEnd(recordingId = id, listenedDurationMs = duration, recordingDurationMs = 180_000L, endCause = cause))
                val expected = when (outcome) {
                    LabOutcome.COMPLETED -> ListeningEventType.PLAYBACK_COMPLETED
                    LabOutcome.EARLY_SKIP -> ListeningEventType.PLAYBACK_SKIPPED_EARLY
                    LabOutcome.LATE_SKIP -> ListeningEventType.PLAYBACK_SKIPPED_LATE
                    LabOutcome.INTERRUPTED -> ListeningEventType.PLAYBACK_INTERRUPTED
                }
                assertEquals(expected, terminal.type)
                events.add(LabObservation(id, ended - duration, ended, true, outcome))
            }
            suspend fun rate(id: String, at: Long, value: Double?) {
                now = at
                if (value == null) ratings.clearRecordingRating(id) else ratings.setRecordingRating(id, value)
                actions.add(LabRatingAction(id, at, value))
            }
            observe("old", cutoff - 40 * day, LabOutcome.COMPLETED)
            observe("old", cutoff - 39 * day, LabOutcome.COMPLETED)
            observe("skip", cutoff - 20 * day, LabOutcome.EARLY_SKIP)
            observe("skip", cutoff - 19 * day, LabOutcome.LATE_SKIP)
            rate("favorite", cutoff - 10 * day, 5.0)
            rate("cleared", cutoff - 9 * day, 5.0)
            observe("recent", cutoff - 7 * day, LabOutcome.COMPLETED)
            observe("recent", cutoff - 6 * day, LabOutcome.COMPLETED)
            observe("recent", cutoff - 5 * day, LabOutcome.INTERRUPTED)
            observe("cleared", cutoff - 4 * day, LabOutcome.EARLY_SKIP)
            observe("cleared", cutoff - 3 * day, LabOutcome.EARLY_SKIP)
            rate("cleared", cutoff - 2 * day, null)
            rate("neutral", cutoff - day, 3.0)
            rate("favorite", cutoff, 1.0) // future relative to replay cutoff
            observe("old", cutoff + day, LabOutcome.EARLY_SKIP)
            val ids = listOf("old", "skip", "favorite", "cleared", "recent", "neutral", "unseen")
            val metadata = ids.associateWith(::semantic)
            val reader = LabPersonalAggregateReader(db, chunkSize = 2)
            val plan = reader.read(ids, cutoff)
            assertTrue(plan.complete)
            assertEquals(3, plan.olderAvailable)
            assertEquals(2, plan.recentAvailable)
            assertEquals(5.0, plan.directRatings.getValue("favorite").stars!!, 0.0)
            assertNull(plan.directRatings.getValue("cleared").stars)
            assertEquals(3.0, plan.directRatings.getValue("neutral").stars!!, 0.0)
            assertEquals(setOf("old", "skip", "favorite"), plan.older.map { it.recordingId }.toSet())
            assertEquals(setOf("recent", "cleared"), plan.recent.map { it.recordingId }.toSet())
            val donorIds = (plan.older + plan.recent).map { it.recordingId }.toSet()
            val profile = LabPersonalContentProfile(plan.older, plan.recent, metadata.filterKeys { it in donorIds })
            val aggregate = metadata.mapNotNull { (id, row) -> profile.predict(row)?.let { id to it } }.toMap()
            val raw = LabPersonalContentLearner().predict(cutoff, events.filter { it.endedAt < cutoff },
                actions.filter { it.at < cutoff }, metadata)
            assertEquals(raw, aggregate)
            assertEquals(plan, reader.read(ids.reversed() + "old", cutoff))
        } finally { db.close() }
    }

    @Test fun streamingAdapterDoesNotDropLargeLibrariesAndRevokesWholeRequest() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val store = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { cutoff - day })
            store.setRecordingRating("c", 1.0)
            store.setRecordingRating("rated-positive", 5.0)
            val small = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()), store,
                nowEpochMs = { cutoff }).rank(listOf("a", "b", "c", "rated-positive", "empty").map(::RecommendationCandidate))
            val empty = small.single { it.recordingId == "empty" }
            val base = small + (0 until 2_100).map { i ->
                val id = "new-$i"
                empty.copy(recordingId = id, features = empty.features.copy(recordingId = id))
            }
            val reads = mutableListOf<List<String>>()
            var current = true
            var revokeAfter = Int.MAX_VALUE
            fun scope() = object : MusicSemanticReadScope {
                override fun isCurrent() = current
                override suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence> {
                    assertTrue(recordingIds.size <= 400)
                    reads.add(recordingIds)
                    if (reads.size >= revokeAfter) current = false
                    return recordingIds.associateWith(::semantic)
                }
            }
            val reader = LabPersonalAggregateReader(db)
            val adapter = LabPersonalAggregateReranker(reader::read, { cutoff }, { scope() })
            val output = adapter.rerank(base)
            assertEquals(base.size, output.size)
            assertEquals(base.map { it.recordingId }.toSet(), output.map { it.recordingId }.toSet())
            assertEquals(base.size, reads.flatten().size)
            val negativeTarget = PersonalRankerPolicy().explicitPreference(1.0) / -PersonalRankerPolicy().minimumExplicitScore
            val expectedDurableAdjustment = 12.0 * ((1.0 + negativeTarget) / 3.0)
            assertEquals(expectedDurableAdjustment, output.single { it.recordingId == "new-0" }.components.tasteProfileAdjustment, 1e-12)
            assertEquals(expectedDurableAdjustment, output.single { it.recordingId == "a" }.components.tasteProfileAdjustment, 1e-12)

            // Recent manual intent is read only from the same available-library scope.
            // It may adjust unrated candidates but must not override explicit stars.
            val contextHistory = listOf(
                LabObservation("a", cutoff - 36 * 60 * 60 * 1_000L - 180_000L,
                    cutoff - 36 * 60 * 60 * 1_000L, true, LabOutcome.COMPLETED),
                LabObservation("b", cutoff - 24 * 60 * 60 * 1_000L - 180_000L,
                    cutoff - 24 * 60 * 60 * 1_000L, true, LabOutcome.COMPLETED),
                LabObservation("c", cutoff - 12 * 60 * 60 * 1_000L - 180_000L,
                    cutoff - 12 * 60 * 60 * 1_000L, true, LabOutcome.COMPLETED),
            )
            var contextMetrics = LabPersonalContextDiagnostics(0, 0, false)
            val contextual = LabPersonalAggregateReranker(reader::read, { cutoff }, { scope() },
                contextHistory = { contextHistory }, onContextDiagnostics = { contextMetrics = it })
            reads.clear()
            current = true
            revokeAfter = Int.MAX_VALUE
            val contextOutput = contextual.rerank(base)
            assertEquals(base.size, contextOutput.size)
            val durableById = output.associateBy { it.recordingId }
            assertTrue(contextOutput.all { it.score + 1e-12 >= durableById.getValue(it.recordingId).score })
            assertEquals(2_101, contextMetrics.supportedCandidates)
            assertEquals(2_101, contextMetrics.scoreChangedCandidates)
            assertTrue(contextMetrics.rankingChanged) // Context separates recent manual donors from unobserved matches.
            assertEquals(base.size, reads.flatten().size)
            assertTrue(reads.all { it.size <= 400 })
            for (id in listOf("a", "b", "c", "rated-positive")) {
                assertEquals(output.first { it.recordingId == id }, contextOutput.first { it.recordingId == id })
            }
            val contextAWeight = 0.5 * (1.0 - 36.0 / 48.0)
            val contextBWeight = 0.5 * (1.0 - 24.0 / 48.0)
            val contextAffinity = (contextAWeight + contextBWeight) / (1.0 + contextAWeight + contextBWeight)
            val expectedContextAdjustment = 12.0 * (0.35 * (expectedDurableAdjustment / 12.0) + 0.65 * contextAffinity)
            assertEquals(expectedContextAdjustment,
                contextOutput.single { it.recordingId == "new-0" }.components.tasteProfileAdjustment, 1e-12)

            reads.clear()
            current = true
            revokeAfter = 2
            contextMetrics = LabPersonalContextDiagnostics(0, 0, false)
            assertEquals(base, contextual.rerank(base))
            assertEquals(2, reads.size)
            assertEquals(LabPersonalContextDiagnostics(0, 0, false), contextMetrics)

            reads.clear()
            current = true
            revokeAfter = 2
            assertEquals(base, adapter.rerank(base))
            assertEquals(2, reads.size)
            reads.clear()
            current = true
            val limited = LabPersonalAggregateReader(db, scanLimit = 100)
            assertEquals(base, LabPersonalAggregateReranker(limited::read, { cutoff }, { scope() }).rerank(base))
            assertTrue(reads.isEmpty())
        } finally { db.close() }
    }
}
