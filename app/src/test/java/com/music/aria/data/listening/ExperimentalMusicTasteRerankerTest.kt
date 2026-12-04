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
class ExperimentalMusicTasteRerankerTest {
    @Test
    fun onlyUnratedOrNeutralCandidatesReceiveBoundedSemanticAdjustment() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val cutoff = SyntheticListeningScenario.END
            val at = cutoff - 86_400_000L
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { at })
            ratings.setRecordingRating("favorite", 5.0)
            ratings.setRecordingRating("dislike", 1.0)
            ratings.setRecordingRating("neutral", 3.0)
            val ids = listOf("favorite", "dislike", "neutral", "similar", "unknown")
            val ranker = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()), ratings,
                nowEpochMs = { cutoff })
            val base = ranker.rank(ids.map(::RecommendationCandidate))
            val semantics = ids.associateWith { id ->
                val genre = when (id) {
                    "favorite", "neutral", "similar" -> "ambient"
                    "dislike" -> "pop"
                    else -> null
                }
                MusicSemanticEvidence(id,
                    if (genre == null) emptyMap() else mapOf(MusicSemanticField.GENRE to
                        MusicSemanticLabels(setOf(genre), MusicSemanticCoverage.COMPLETE)),
                    MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
            }
            val empty = TasteWindowEvidence(0, 0, 0)
            val temporal = ids.associateWith { TemporalTasteEvidence(it, empty, empty) }
            val direct = mapOf(
                "favorite" to MusicTasteDirectRating("favorite", 5.0, at),
                "dislike" to MusicTasteDirectRating("dislike", 1.0, at),
                "neutral" to MusicTasteDirectRating("neutral", 3.0, at),
            )
            val assembler = MusicTasteEvidenceAssembler()
            val snapshot = assembler.assemble(cutoff, semantics, temporal, direct)
            val before = ratings.ratedRecordings()
            val adjusted = ExperimentalMusicTasteReranker({ snapshot }).rerank(base)
            val byId = adjusted.associateBy { it.recordingId }
            val original = base.associateBy { it.recordingId }
            for (id in listOf("favorite", "dislike", "unknown")) {
                assertEquals(original.getValue(id), byId.getValue(id))
            }
            for (id in listOf("neutral", "similar")) {
                val previous = original.getValue(id)
                val next = byId.getValue(id)
                assertTrue(next.score > previous.score)
                assertEquals(next.score, next.components.total, 0.0)
                assertEquals(next.score - previous.score, next.components.tasteProfileAdjustment, 0.0)
                assertTrue(next.components.tasteProfileAdjustment in 0.0..24.0)
                assertEquals(previous.components, next.components.copy(
                    total = previous.score, tasteProfileAdjustment = 0.0))
                assertEquals(previous.features, next.features)
                assertEquals(previous.reasons, next.reasons)
                assertNotNull(next.tasteProfileScore)
            }
            assertEquals(ids.toSet(), byId.keys)
            assertEquals(before, ratings.ratedRecordings())
            // Whole request abstains on a stale direct rating or timestamp.
            val stale = snapshot.copy(directRatings = direct + ("favorite" to
                MusicTasteDirectRating("favorite", 4.5, at)))
            assertEquals(base, ExperimentalMusicTasteReranker({ stale }).rerank(base))
            val staleTime = snapshot.copy(directRatings = direct + ("favorite" to
                MusicTasteDirectRating("favorite", 5.0, at - 1)))
            assertEquals(base, ExperimentalMusicTasteReranker({ staleTime }).rerank(base))
            val absent = assembler.assemble(cutoff, semantics.mapValues { (_, row) ->
                row.copy(labels = emptyMap())
            }, temporal, direct)
            assertEquals(base, ExperimentalMusicTasteReranker({ absent }).rerank(base))
            // Oversized requests retain the full original order and never invoke a partial snapshot.
            val fallback = ExperimentalMusicTasteReranker(
                readSnapshot = { error("Oversized request must not read evidence") },
                maxCandidates = 4,
            )
            assertEquals(base, fallback.rerank(base))
            val independent = ExperimentalMusicTasteReranker({ snapshot },
                excludeOwnContribution = true).rerank(base)
            // The unrated neighbor is not a contributor; exclusion preserves its score.
            assertEquals(byId.getValue("similar"), independent.single { it.recordingId == "similar" })
            val plan = RoomMusicTasteSeedPlanReader(db).read(ids, cutoff)
            val reads = mutableListOf<List<String>>()
            var valid = true
            var revokeAfter = Int.MAX_VALUE
            fun scope() = object : MusicSemanticReadScope {
                override fun isCurrent() = valid
                override suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence> {
                    assertTrue(recordingIds.size <= 2)
                    reads += recordingIds
                    if (reads.size >= revokeAfter) valid = false
                    return recordingIds.associateWith { semantics.getValue(it) }
                }
            }
            val streaming = StreamingMusicTasteReranker({ plan }, { scope() }, chunkSize = 2)
            assertEquals(independent, streaming.rerank(base))
            assertEquals(ids.toSet(), reads.flatten().toSet())
            assertEquals(ids.size, reads.flatten().size)
            reads.clear()
            revokeAfter = 2
            assertEquals(base, streaming.rerank(base))
            assertEquals(2, reads.size)
            valid = true
            revokeAfter = Int.MAX_VALUE
            reads.clear()
            val stalePlan = plan.copy(directRatings = plan.directRatings + ("neutral" to
                MusicTasteDirectRating("neutral", null, at)))
            assertEquals(base, StreamingMusicTasteReranker({ stalePlan }, { scope() }).rerank(base))
            assertTrue(reads.isEmpty())
            assertEquals(base, StreamingMusicTasteReranker({ error("No authorized scope") }, { null }).rerank(base))
        } finally { db.close() }
    }

    @Test
    fun metadataCorruptionIsDeterministicAndDoesNotChangeCanonicalIdentity() {
        val scenario = SyntheticListeningScenario.generate(LabSplit.CALIBRATION, 101, LabProfile.DRIFT)
        val clean = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.CLEAN)
        assertEquals(scenario.catalog.associate { it.recordingId to labSemanticEvidence(it) }, clean)
        for (condition in LabMetadataCondition.values()) {
            val evidence = labCatalogMetadata(scenario.catalog, scenario.seed, condition)
            assertEquals(clean.keys, evidence.keys)
            assertEquals(evidence, labCatalogMetadata(scenario.catalog.reversed(), scenario.seed, condition))
            assertTrue(evidence.all { (id, row) -> row.recordingId == id })
            if (condition == LabMetadataCondition.ABSENT) {
                assertTrue(evidence.values.all { row -> row.labels.values.all {
                    it.coverage == MusicSemanticCoverage.UNKNOWN && it.values.isEmpty()
                } })
            }
            if (condition == LabMetadataCondition.SPARSE) {
                assertTrue(evidence.values.any { row -> row.labels.values.any { it.values.isEmpty() } })
                assertTrue(evidence.values.any { row -> row.labels.values.any { it.values.isNotEmpty() } })
            }
            if (condition == LabMetadataCondition.NOISY) {
                assertTrue(evidence.any { (id, row) -> row.labels.values.any { it.values.size > 1 } ||
                    row.labels.any { (field, labels) -> labels.values.isNotEmpty() &&
                        labels != clean.getValue(id).labels[field] } })
            }
        }
    }

    @Test
    fun streamingLargeLibraryReadsBoundedBatchesWithoutDroppingCandidates() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val cutoff = SyntheticListeningScenario.END
            val at = cutoff - 86_400_000L
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { at })
            ratings.setRecordingRating("seed", 5.0)
            val ranker = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()), ratings,
                nowEpochMs = { cutoff })
            val prototypes = ranker.rank(listOf("seed", "cold").map(::RecommendationCandidate)).associateBy { it.recordingId }
            val cold = prototypes.getValue("cold")
            // The expensive native personal rank is deliberately not benchmarked here.
            // Identical cold first-party evidence is expanded only for matching throughput.
            val base = listOf(prototypes.getValue("seed")) + List(49_999) { index ->
                val id = "candidate-" + index.toString().padStart(5, '0')
                cold.copy(recordingId = id, features = cold.features.copy(recordingId = id))
            }
            val ids = base.map { it.recordingId }
            val plan = RoomMusicTasteSeedPlanReader(db).read(ids, cutoff)
            assertEquals(MusicTasteSeedPlanStatus.COMPLETE, plan.status)
            assertEquals(setOf("seed"), plan.inputs.keys)
            var count = 0
            var largestBatch = 0
            val scope = object : MusicSemanticReadScope {
                override fun isCurrent() = true
                override suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence> {
                    largestBatch = maxOf(largestBatch, recordingIds.size)
                    count += recordingIds.size
                    return recordingIds.associateWith { id ->
                        MusicSemanticEvidence(id,
                            mapOf(MusicSemanticField.GENRE to MusicSemanticLabels(setOf("ambient"), MusicSemanticCoverage.COMPLETE)),
                            MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
                    }
                }
            }
            val started = System.nanoTime()
            val ranked = StreamingMusicTasteReranker({ plan }, { scope }, chunkSize = 400).rerank(base)
            val elapsed = System.nanoTime() - started
            assertEquals(50_000, ranked.size)
            assertEquals(ids.toSet(), ranked.map { it.recordingId }.toSet())
            assertEquals(50_000, count)
            assertTrue(largestBatch <= 400)
            assertEquals(prototypes.getValue("seed"), ranked.first())
            assertTrue(ranked.last().components.tasteProfileAdjustment > 0)
            println("RecommendationLab streamed candidates=50000 maxBatch=$largestBatch hostElapsedNs=$elapsed")
        } finally { db.close() }
    }

}
