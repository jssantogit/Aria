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
            val artistIds = ids.associateWith { "artist:$it" }
            val reference = LabPersonalAggregateReader(db, artistIds = { artistIds })
            val reserved = LabPersonalAggregateReader(db, reservePerPolarity = 2, artistIds = { artistIds })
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
                val result = LabPersonalAggregateReranker(reader::read, { cutoff }, { scope },
                    artistIds = { artistIds }).rerank(base)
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

    @Test fun cappedMixedTasteReplayMeasuresCounterexamplesWithoutSelectingWinner() = runTest {
        val slots = (0 until 384).toMutableList()
        java.util.Collections.shuffle(slots, java.util.Random(2026120204L))
        val tracks = slots.mapIndexed { index, slot ->
            val id = "polarity-${slot.toString().padStart(4, '0')}"
            LabTrack(id, "artist:$id", index % 4, "release:$id")
        }
        val shuffled = tracks.toMutableList()
        java.util.Collections.shuffle(shuffled, java.util.Random(2026120205L))
        val styles = shuffled.groupBy { it.style }
        val donors = styles.getValue(0).take(80) + styles.getValue(1).take(80) + styles.getValue(2).take(4)
        val targets = listOf(styles.getValue(0)[80], styles.getValue(1)[80],
            styles.getValue(2)[4], styles.getValue(2)[5], styles.getValue(3)[0], styles.getValue(3)[1])
        val ids = tracks.mapTo(linkedSetOf()) { it.recordingId }
        val credits = tracks.associate { it.recordingId to it.artistId }
        val metadata = labCatalogMetadata(tracks, 2026120206L, LabMetadataCondition.CLEAN)
        val day = SyntheticListeningScenario.DAY
        val start = SyntheticListeningScenario.END + 30 * day
        val seedHistory = donors.mapIndexed { index, track ->
            val at = start - 20 * day + index * 600_000L
            LabObservation(track.recordingId, at, at + 180_000L, false, LabOutcome.COMPLETED)
        }
        val choices = targets.mapIndexed { index, track ->
            val at = start + index * 6 * 3_600_000L
            LabObservation(track.recordingId, at, at + 180_000L, true, LabOutcome.COMPLETED)
        }
        val ratings = donors.zip(seedHistory).map { (track, event) ->
            LabRatingAction(track.recordingId, event.endedAt, if (track.style == 2) 1.0 else 5.0)
        }
        assertEquals(164, donors.size)
        assertEquals(6, targets.size)
        assertTrue(donors.map { it.recordingId }.toSet().intersect(targets.map { it.recordingId }.toSet()).isEmpty())
        val context = RuntimeEnvironment.getApplication()
        val before = LabRoomBaselineArm.open(context, credits,
            policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES, metadata = metadata)
        try {
            val after = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES, metadata = metadata,
                personalReservePerPolarity = 2)
            try {
                val a = linkedMapOf<Long, List<String>>()
                val b = linkedMapOf<Long, List<String>>()
                fun unseen(request: LabDecisionRequest, order: List<String>): List<String> {
                    assertEquals(ids, order.toSet())
                    assertEquals(ids.size, order.size)
                    val observed = request.observed.mapTo(hashSetOf()) { it.recordingId }
                    return order.filterNot { it in observed }.also { assertEquals(ids - observed, it.toSet()) }
                }
                // The evaluator receives only the strictly prior history. Projection
                // is identical in both arms and not fed back into playback or scores.
                val result = LabManualReplay.compare(
                    history = seedHistory + choices, ratings = ratings, eligible = ids,
                    start = start, endExclusive = start + 3 * day,
                    reference = { request -> unseen(request, before.rank(request)).also { a[request.cutoff] = it } },
                    challenger = { request -> unseen(request, after.rank(request)).also { b[request.cutoff] = it } },
                )
                assertEquals(6, result.reference.rankedChoices)
                assertEquals(6, result.challenger.rankedChoices)
                assertEquals(choices.map { it.startedAt }.toSet(), a.keys)
                assertEquals(a.keys, b.keys)
                for ((label, indices) in listOf("LIKED_STYLE" to listOf(0, 1),
                    "DISLIKED_STYLE" to listOf(2, 3), "UNSEEDED_STYLE" to listOf(4, 5))) {
                    val pairs = indices.map { i ->
                        val choice = choices[i]
                        val first = a.getValue(choice.startedAt)
                        val second = b.getValue(choice.startedAt)
                        assertEquals(220 - i, first.size)
                        assertEquals(first.toSet(), second.toSet())
                        val x = first.indexOf(choice.recordingId) + 1
                        val y = second.indexOf(choice.recordingId) + 1
                        assertTrue(x in 1..first.size && y in 1..second.size)
                        x to y
                    }
                    println(listOf("ARIA_PERSONAL_POLARITY_V1", 1, label, 384, 164, 2,
                        pairs.sumOf { it.first }, pairs.sumOf { it.second },
                        pairs.count { it.first <= 10 }, pairs.count { it.second <= 10 },
                        pairs.count { it.second < it.first }, pairs.count { it.second == it.first },
                        pairs.count { it.second > it.first }).joinToString(","))
                }
            } finally {
                after.close()
            }
        } finally {
            before.close()
        }
    }
}
