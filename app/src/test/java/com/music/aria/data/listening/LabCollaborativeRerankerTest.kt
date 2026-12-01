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
class LabCollaborativeRerankerTest {
    @Test
    fun collaborativeAdjustmentPreservesDirectStarsAndNativeEvidenceAndRejectsStaleRatings() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val cutoff = SyntheticListeningScenario.END
            val ratedAt = cutoff - 1_000L
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { ratedAt })
            ratings.setRecordingRating("favorite", 5.0)
            ratings.setRecordingRating("disliked", 1.0)
            ratings.setRecordingRating("neutral", 3.0)
            val ids = listOf("favorite", "disliked", "neutral", "similar", "opposite", "cold")
            val ranker = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()), ratings,
                nowEpochMs = { cutoff })
            val base = ranker.rank(ids.map(::RecommendationCandidate))
            val key = LabSharedCatalogKey(1)
            val factors = mapOf(
                "favorite" to listOf(1.0, 0.0), "disliked" to listOf(-1.0, 0.0),
                "neutral" to listOf(1.0, 0.0), "similar" to listOf(1.0, 0.0),
                "opposite" to listOf(-1.0, 0.0),
            )
            val model = LabLatentFactorModel(key, SyntheticListeningScenario.DRIFT_AT,
                LabLatentFactorPolicy(dimensions = 2), factors, factors.mapValues { 2 }, 10, null, null)
            var history = LabCollaborativeHistory("listener", emptyList(), listOf(
                LabRatingAction("favorite", ratedAt, 5.0), LabRatingAction("disliked", ratedAt, 1.0),
                LabRatingAction("neutral", ratedAt, 3.0)))
            val before = ratings.ratedRecordings()
            val original = base.associateBy { it.recordingId }
            for (temporal in listOf(false, true)) {
                val reranker = LabCollaborativeReranker(model, temporal, { history }, { cutoff })
                val adjusted = reranker.rerank(base).associateBy { it.recordingId }
                assertEquals(original.keys, adjusted.keys)
                for (id in listOf("favorite", "disliked", "cold")) {
                    assertEquals(original.getValue(id), adjusted.getValue(id))
                }
                assertTrue(adjusted.getValue("similar").components.collaborativeFactorAdjustment > 0)
                assertTrue(adjusted.getValue("opposite").components.collaborativeFactorAdjustment < 0)
                for ((id, row) in adjusted) {
                    val previous = original.getValue(id)
                    assertEquals(row.score - previous.score, row.components.collaborativeFactorAdjustment, 1e-12)
                    assertTrue(row.components.collaborativeFactorAdjustment in -12.0..12.0)
                    assertEquals(previous.components, row.components.copy(total = previous.score,
                        collaborativeFactorAdjustment = 0.0))
                    assertEquals(previous.features, row.features)
                    assertEquals(previous.reasons, row.reasons)
                }
                assertEquals(before, ratings.ratedRecordings())
            }
            val trainedOnly = LabCollaborativeReranker(model, true, { history }, { cutoff }).rerank(base)
            val coldMetadata = listOf("favorite", "similar", "cold").associateWith { id ->
                MusicSemanticEvidence(id, MusicSemanticField.values().associateWith { field ->
                    MusicSemanticLabels(setOf(field.name.lowercase()), MusicSemanticCoverage.COMPLETE)
                }, MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
            }
            var current = true
            var revokeDuringRead = false
            var reads = 0
            val coldReranker = LabCollaborativeReranker(model, true, { history }, { cutoff },
                openColdScope = {
                    object : MusicSemanticReadScope {
                        override fun isCurrent() = current
                        override suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence> {
                            assertEquals(ids.toSet(), recordingIds.toSet())
                            reads++
                            if (revokeDuringRead) current = false
                            return coldMetadata
                        }
                    }
                })
            val extended = coldReranker.rerank(base)
            assertTrue(extended.single { it.recordingId == "cold" }.components.collaborativeFactorAdjustment in 0.0..6.0)
            assertTrue(extended.single { it.recordingId == "cold" }.components.collaborativeFactorAdjustment > 0.0)
            assertEquals(trainedOnly.filterNot { it.recordingId == "cold" }.associateBy { it.recordingId },
                extended.filterNot { it.recordingId == "cold" }.associateBy { it.recordingId })
            revokeDuringRead = true
            assertEquals(trainedOnly, coldReranker.rerank(base))
            assertEquals(2, reads)
            assertEquals(trainedOnly, coldReranker.rerank(base))
            assertEquals(2, reads)
            assertEquals(before, ratings.ratedRecordings())
            history = history.copy(ratings = history.ratings + LabRatingAction("favorite", ratedAt, null))
            assertEquals(base, LabCollaborativeReranker(model, false, { history }, { cutoff }).rerank(base))
            assertEquals(factors, model.itemFactors)
        } finally { db.close() }
    }
}
