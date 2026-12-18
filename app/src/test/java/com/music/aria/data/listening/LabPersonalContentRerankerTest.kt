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
class LabPersonalContentRerankerTest {
    @Test fun nativeRatingsAndAvailabilityRevocationRemainAuthoritative() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val cutoff = SyntheticListeningScenario.END
            val at = cutoff - SyntheticListeningScenario.DAY
            val store = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { at })
            val actions = listOf(LabRatingAction("favorite-a", at, 5.0), LabRatingAction("favorite-b", at, 4.5),
                LabRatingAction("dislike", at, 1.0), LabRatingAction("neutral", at, 3.0))
            actions.forEach { store.setRecordingRating(it.recordingId, requireNotNull(it.value)) }
            val ids = listOf("favorite-a", "favorite-b", "dislike", "neutral", "new", "unknown")
            val base = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()), store,
                nowEpochMs = { cutoff }).rank(ids.map(::RecommendationCandidate))
            val metadata = ids.associateWith { id ->
                val group = if (id == "dislike") "other" else "shared"
                MusicSemanticEvidence(id, if (id == "unknown") emptyMap() else mapOf(
                    MusicSemanticField.GENRE to MusicSemanticLabels(setOf("g-$group"), MusicSemanticCoverage.COMPLETE),
                    MusicSemanticField.STYLE to MusicSemanticLabels(setOf("s-$group"), MusicSemanticCoverage.COMPLETE),
                ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
            }
            val before = store.ratedRecordings()
            val reads = mutableListOf<List<String>>()
            var current = true
            var revokeAfter = Int.MAX_VALUE
            fun scope() = object : MusicSemanticReadScope {
                override fun isCurrent() = current
                override suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence> {
                    check(recordingIds.size <= 2)
                    reads.add(recordingIds)
                    if (reads.size >= revokeAfter) current = false
                    return recordingIds.associateWith { metadata.getValue(it) }
                }
            }
            val adapter = LabPersonalContentReranker({ emptyList<LabObservation>() to actions },
                { cutoff }, { scope() }, chunkSize = 2)
            val adjusted = adapter.rerank(base).associateBy { it.recordingId }
            val original = base.associateBy { it.recordingId }
            assertEquals(original.keys, adjusted.keys)
            for (id in listOf("favorite-a", "favorite-b", "dislike", "unknown")) {
                assertEquals(original.getValue(id), adjusted.getValue(id))
            }
            for (id in listOf("neutral", "new")) {
                val a = original.getValue(id)
                val b = adjusted.getValue(id)
                assertTrue(b.components.tasteProfileAdjustment in 0.0..12.0)
                assertTrue(b.score > a.score)
                assertEquals(a.components, b.components.copy(total = a.score, tasteProfileAdjustment = 0.0))
                assertEquals(a.features, b.features)
                assertEquals(a.reasons, b.reasons)
            }
            assertEquals(ids.sorted(), reads.flatten())
            assertEquals(before, store.ratedRecordings())
            reads.clear()
            revokeAfter = 2
            assertEquals(base, adapter.rerank(base))
            assertEquals(2, reads.size)
            current = true
            reads.clear()
            val stale = actions.map { if (it.recordingId == "favorite-a") it.copy(value = 4.0) else it }
            assertEquals(base, LabPersonalContentReranker({ emptyList<LabObservation>() to stale },
                { cutoff }, { error("Stale rating should abstain before metadata read") }).rerank(base))
            assertEquals(base, LabPersonalContentReranker({ emptyList<LabObservation>() to actions },
                { cutoff }, { null }).rerank(base))
            assertTrue(reads.isEmpty())
            assertEquals(before, store.ratedRecordings())
        } finally { db.close() }
    }
}
