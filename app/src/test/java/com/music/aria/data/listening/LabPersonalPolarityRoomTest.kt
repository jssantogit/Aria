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
class LabPersonalPolarityRoomTest {
    @Test fun boundedReservationKeepsNegativeEvidenceWithoutOverwritingRatedTracks() = runTest {
        val cutoff = SyntheticListeningScenario.END
        val ratingTime = cutoff - 20 * SyntheticListeningScenario.DAY
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val positives = (0 until 160).map { "liked-$it" }
            val negatives = listOf("disliked-1", "disliked-2")
            val ids = positives + negatives + listOf("unrated-positive", "unrated-negative", "unrated-unknown")
            val store = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { ratingTime })
            positives.forEach { store.setRecordingRating(it, 5.0) }
            negatives.forEach { store.setRecordingRating(it, 1.0) }
            val reference = LabPersonalAggregateReader(db)
            val reserved = LabPersonalAggregateReader(db, reservePerPolarity = 2)
            val a = reference.read(ids, cutoff)
            val b = reserved.read(ids, cutoff)
            assertTrue(a.complete && b.complete)
            assertEquals(a.directRatings, b.directRatings)
            assertEquals(162, a.olderAvailable)
            assertEquals(a.olderAvailable, b.olderAvailable)
            assertTrue(a.recent.isEmpty() && b.recent.isEmpty())
            assertEquals(128, a.older.size)
            assertEquals(128, b.older.size)
            assertTrue(a.older.all { it.target > 0.0 })
            assertEquals(negatives.toSet(), b.older.filter { it.target < 0.0 }.map { it.recordingId }.toSet())
            assertEquals(126, b.older.count { it.target > 0.0 })
            assertEquals(a, reference.read(ids.reversed(), cutoff))
            assertEquals(b, reserved.read(ids.reversed(), cutoff))

            val metadata = ids.associateWith { id ->
                val group = when {
                    id in positives || id == "unrated-positive" -> "liked"
                    id in negatives || id == "unrated-negative" -> "disliked"
                    else -> null
                }
                MusicSemanticEvidence(id, if (group == null) emptyMap() else mapOf(
                    MusicSemanticField.GENRE to MusicSemanticLabels(setOf("genre-$group"), MusicSemanticCoverage.COMPLETE),
                    MusicSemanticField.STYLE to MusicSemanticLabels(setOf("style-$group"), MusicSemanticCoverage.COMPLETE),
                ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
            }
            val base = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()), store,
                nowEpochMs = { cutoff }).rank(ids.map(::RecommendationCandidate))
            suspend fun ranked(reader: LabPersonalAggregateReader): Map<String, RankedRecordingCandidate> {
                val reads = mutableListOf<String>()
                val scope = object : MusicSemanticReadScope {
                    override fun isCurrent() = true
                    override suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence> {
                        reads.addAll(recordingIds)
                        return recordingIds.associateWith(metadata::getValue)
                    }
                }
                val result = LabPersonalAggregateReranker(reader::read, { cutoff }, { scope }).rerank(base)
                assertEquals(ids.size, result.size)
                assertEquals(ids.toSet(), result.map { it.recordingId }.toSet())
                assertEquals(ids.size, reads.size)
                assertEquals(ids.toSet(), reads.toSet())
                return result.associateBy { it.recordingId }
            }
            val native = base.associateBy { it.recordingId }
            val original = ranked(reference)
            val challenger = ranked(reserved)
            for (id in positives + negatives + "unrated-unknown") {
                assertEquals(native.getValue(id), original.getValue(id))
                assertEquals(native.getValue(id), challenger.getValue(id))
            }
            assertEquals(native.getValue("unrated-negative"), original.getValue("unrated-negative"))
            val policy = PersonalRankerPolicy()
            val negative = policy.explicitPreference(1.0) / -policy.minimumExplicitScore
            assertEquals(12.0 * 2.0 * negative / 3.0,
                challenger.getValue("unrated-negative").components.tasteProfileAdjustment, 1e-12)
            assertEquals(12.0 * 128.0 / 129.0,
                original.getValue("unrated-positive").components.tasteProfileAdjustment, 1e-12)
            assertEquals(12.0 * 126.0 / 127.0,
                challenger.getValue("unrated-positive").components.tasteProfileAdjustment, 1e-12)
        } finally {
            db.close()
        }
    }
}
