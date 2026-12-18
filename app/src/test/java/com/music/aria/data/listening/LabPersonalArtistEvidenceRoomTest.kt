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
class LabPersonalArtistEvidenceRoomTest {
    @Test fun multipleRatedTracksFromOneArtistCannotDominateRoomTasteEvidence() = runTest {
        val cutoff = SyntheticListeningScenario.END
        val ratingAt = cutoff - 20 * SyntheticListeningScenario.DAY
        val ids = listOf("artist-a-1", "artist-a-2", "artist-b-1", "artist-c-1", "candidate")
        val artistCredits = mapOf(
            "artist-a-1" to "artist-a",
            "artist-a-2" to "artist-a",
            "artist-b-1" to "artist-b",
            "artist-c-1" to "artist-c",
            "candidate" to "artist-candidate",
        )
        val semantic = ids.associateWith { id ->
            MusicSemanticEvidence(id, mapOf(
                MusicSemanticField.GENRE to MusicSemanticLabels(setOf("pop"), MusicSemanticCoverage.COMPLETE),
                MusicSemanticField.STYLE to MusicSemanticLabels(setOf("dance-pop"), MusicSemanticCoverage.COMPLETE),
            ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
        }
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val store = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { ratingAt })
            store.setRecordingRating("artist-a-1", 5.0)
            store.setRecordingRating("artist-a-2", 5.0)
            store.setRecordingRating("artist-b-1", 1.0)
            val reader = LabPersonalAggregateReader(db)
            val base = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()), store,
                nowEpochMs = { cutoff }).rank(ids.map(::RecommendationCandidate))
            fun scope(reads: MutableList<List<String>>) = object : MusicSemanticReadScope {
                override fun isCurrent() = true
                override suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence> {
                    reads.add(recordingIds.toList())
                    return recordingIds.associateWith(semantic::getValue)
                }
            }
            suspend fun rerank(artistMap: Map<String, String>?): Pair<Map<String, RankedRecordingCandidate>, List<List<String>>> {
                val reads = mutableListOf<List<String>>()
                val artistProvider: (() -> Map<String, String>)? =
                    artistMap?.let { suppliedArtists -> { suppliedArtists } }
                val adapter = LabPersonalAggregateReranker(
                    readPlan = reader::read,
                    now = { cutoff },
                    openScope = { scope(reads) },
                    artistIds = artistProvider,
                )
                return adapter.rerank(base).associateBy { it.recordingId } to reads
            }

            val oneArtist = artistCredits.mapValues { "artist-a" }
            val (sameArtist, sameArtistReads) = rerank(oneArtist)
            assertEquals(base.associateBy { it.recordingId }, sameArtist)
            assertEquals(setOf("artist-a-1", "artist-a-2", "artist-b-1"), sameArtistReads.flatten().toSet())

            val (independentArtists, independentReads) = rerank(artistCredits)
            val positive = labNativeStarTarget(5.0)
            val negative = labNativeStarTarget(1.0)
            assertEquals(12.0 * (positive + negative) / 3.0,
                independentArtists.getValue("candidate").components.tasteProfileAdjustment, 1e-12)
            assertEquals(base.single { it.recordingId == "artist-a-1" },
                independentArtists.getValue("artist-a-1"))
            assertEquals(base.single { it.recordingId == "artist-a-2" },
                independentArtists.getValue("artist-a-2"))
            assertEquals(base.single { it.recordingId == "artist-b-1" },
                independentArtists.getValue("artist-b-1"))
            assertEquals(ids.toSet(), independentReads.flatten().toSet())

            // If each recording were treated as an independent source, two
            // positive tracks by artist A would outweigh the one negative artist.
            val (ungrouped, _) = rerank(null)
            // Without canonical grouping, each recording is an independent
            // artist vote. Three matched artists share the profile shrinkage
            // denominator (1 + total capped artist mass).
            val ungroupedExpected = 12.0 * (2.0 * positive + negative) / 4.0
            assertEquals(ungroupedExpected,
                ungrouped.getValue("candidate").components.tasteProfileAdjustment, 1e-12)

            // A genuinely independent positive artist restores a modest,
            // corroborated preference without allowing artist A's duplicate
            // recordings to count twice.
            store.setRecordingRating("artist-c-1", 5.0)
            val expandedBase = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()), store,
                nowEpochMs = { cutoff }).rank(ids.map(::RecommendationCandidate))
            val expandedReads = mutableListOf<List<String>>()
            val expanded = LabPersonalAggregateReranker(
                readPlan = reader::read,
                now = { cutoff },
                openScope = { scope(expandedReads) },
                artistIds = { artistCredits },
            ).rerank(expandedBase).associateBy { it.recordingId }
            // With artist A, B and C independent, the same native
            // per-artist targets and shrinkage denominator apply.
            val expandedExpected = 12.0 * (2.0 * positive + negative) / 4.0
            assertEquals(expandedExpected,
                expanded.getValue("candidate").components.tasteProfileAdjustment, 1e-12)
            assertEquals(ids.toSet(), expandedReads.flatten().toSet())
        } finally {
            db.close()
        }
    }

    @Test fun missingCanonicalArtistExcludesDonorAndAbstainsWithoutCrashing() = runTest {
        val cutoff = SyntheticListeningScenario.END
        val ratingAt = cutoff - SyntheticListeningScenario.DAY
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val store = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { ratingAt })
            store.setRecordingRating("rated-a", 5.0)
            store.setRecordingRating("rated-b", 1.0)
            val ids = listOf("rated-a", "rated-b", "candidate")
            val base = PersonalRanker(RoomListeningEventStore(db.listeningEventDao()), store,
                nowEpochMs = { cutoff }).rank(ids.map(::RecommendationCandidate))
            val artistMap = mapOf("rated-a" to "artist-a")
            val reader = LabPersonalAggregateReader(db, artistIds = { artistMap })
            val reads = mutableListOf<String>()
            val adapter = LabPersonalAggregateReranker(
                readPlan = reader::read, now = { cutoff },
                openScope = {
                    object : MusicSemanticReadScope {
                        override fun isCurrent() = true
                        override suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence> {
                            reads.addAll(recordingIds)
                            return recordingIds.associateWith { id ->
                                MusicSemanticEvidence(id, mapOf(
                                    MusicSemanticField.GENRE to MusicSemanticLabels(setOf("g"), MusicSemanticCoverage.COMPLETE),
                                    MusicSemanticField.STYLE to MusicSemanticLabels(setOf("s"), MusicSemanticCoverage.COMPLETE),
                                ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
                            }
                        }
                    }
                },
                artistIds = { artistMap },
            )
            assertEquals(base, adapter.rerank(base))
            assertEquals(setOf("rated-a"), reads.toSet())
            assertFalse("candidate" in reads)
        } finally {
            db.close()
        }
    }

    @Test fun saturatedRoomWindowKeepsIndependentArtistsInsteadOf128TracksFromOneArtist() = runTest {
        val cutoff = SyntheticListeningScenario.END
        val ratingAt = cutoff - 20 * SyntheticListeningScenario.DAY
        val positive = (0 until 160).map { "a-positive-${it.toString().padStart(3, '0')}" }
        val negative = listOf("z-negative-b", "z-negative-c")
        val candidate = "zz-candidate"
        val ids = positive + negative + candidate
        val artistIds = positive.associateWith { "artist-a" } +
            mapOf("z-negative-b" to "artist-b", "z-negative-c" to "artist-c", candidate to "artist-new")
        val metadata = ids.associateWith { id ->
            MusicSemanticEvidence(id, mapOf(
                MusicSemanticField.GENRE to MusicSemanticLabels(setOf("shared-genre"), MusicSemanticCoverage.COMPLETE),
                MusicSemanticField.STYLE to MusicSemanticLabels(setOf("shared-style"), MusicSemanticCoverage.COMPLETE),
            ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
        }
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val store = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { ratingAt })
            positive.forEach { store.setRecordingRating(it, 5.0) }
            negative.forEach { store.setRecordingRating(it, 1.0) }
            val withoutArtistIdentity = LabPersonalAggregateReader(db).read(ids, cutoff)
            val withArtistIdentity = LabPersonalAggregateReader(db, artistIds = { artistIds }).read(ids, cutoff)
            assertEquals(162, withoutArtistIdentity.olderAvailable)
            assertEquals(withoutArtistIdentity.olderAvailable, withArtistIdentity.olderAvailable)
            assertEquals(128, withoutArtistIdentity.older.size)
            assertTrue(withoutArtistIdentity.older.all { it.target > 0.0 })
            assertEquals(4, withArtistIdentity.older.size)
            assertEquals(2, withArtistIdentity.older.count { it.recordingId in positive })
            assertEquals(negative.toSet(),
                withArtistIdentity.older.filter { it.target < 0.0 }.map { it.recordingId }.toSet())

            val rawIds = withoutArtistIdentity.older.mapTo(hashSetOf()) { it.recordingId }
            val balancedIds = withArtistIdentity.older.mapTo(hashSetOf()) { it.recordingId }
            val rawArtistCounts = rawIds.groupingBy { artistIds.getValue(it) }.eachCount()
            val balancedArtistCounts = balancedIds.groupingBy { artistIds.getValue(it) }.eachCount()
            assertEquals(mapOf("artist-a" to 128), rawArtistCounts)
            assertEquals(mapOf("artist-a" to 2, "artist-b" to 1, "artist-c" to 1), balancedArtistCounts)
            println(listOf("ARIA_PERSONAL_ARTIST_CONCENTRATION_V1", 1,
                withoutArtistIdentity.olderAvailable,
                rawIds.size,
                withoutArtistIdentity.older.count { it.target > 0.0 },
                withoutArtistIdentity.older.count { it.target < 0.0 },
                rawArtistCounts.values.maxOrNull() ?: 0,
                rawArtistCounts.size,
                balancedIds.size,
                withArtistIdentity.older.count { it.target > 0.0 },
                withArtistIdentity.older.count { it.target < 0.0 },
                balancedArtistCounts.values.maxOrNull() ?: 0,
                balancedArtistCounts.size,
                balancedArtistCounts.getValue("artist-a"),
                balancedArtistCounts.getValue("artist-b"),
                balancedArtistCounts.getValue("artist-c")
            ).joinToString(","))
            val raw = LabPersonalContentProfile(withoutArtistIdentity.older, emptyList(),
                metadata.filterKeys { it in rawIds }).predict(metadata.getValue(candidate))
            val balanced = LabPersonalContentProfile(withArtistIdentity.older, emptyList(),
                metadata.filterKeys { it in balancedIds },
                artistIds = balancedIds.associateWith { artistIds.getValue(it) })
                .predict(metadata.getValue(candidate))
            val rawPrediction = requireNotNull(raw)
            val balancedPrediction = requireNotNull(balanced)
            assertEquals(128, rawPrediction.olderSupport)
            assertTrue(rawPrediction.affinity > 0.99)
            val positiveTarget = labNativeStarTarget(5.0)
            val negativeTarget = labNativeStarTarget(1.0)
            assertEquals(3, balancedPrediction.olderSupport)
            assertEquals((positiveTarget + 2.0 * negativeTarget) / 4.0,
                balancedPrediction.affinity, 1e-12)
        } finally {
            db.close()
        }
    }

    @Test fun saturatedRoomSelectionPreservesBothPolaritiesFromTheSameArtist() = runTest {
        val cutoff = SyntheticListeningScenario.END
        val ratingAt = cutoff - 20 * SyntheticListeningScenario.DAY
        val positive = (0 until 160).map { "a-positive-${it.toString().padStart(3, '0')}" }
        val negative = (0 until 160).map { "z-negative-${it.toString().padStart(3, '0')}" }
        val candidate = "zz-candidate"
        val ids = positive + negative + listOf("b-positive", "c-positive", candidate)
        val artistIds = positive.associateWith { "artist-a" } +
            negative.associateWith { "artist-a" } +
            mapOf("b-positive" to "artist-b", "c-positive" to "artist-c", candidate to "artist-new")
        val metadata = ids.associateWith { id ->
            MusicSemanticEvidence(id, mapOf(
                MusicSemanticField.GENRE to MusicSemanticLabels(setOf("shared-genre"), MusicSemanticCoverage.COMPLETE),
                MusicSemanticField.STYLE to MusicSemanticLabels(setOf("shared-style"), MusicSemanticCoverage.COMPLETE),
            ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
        }
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val store = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { ratingAt })
            positive.forEach { store.setRecordingRating(it, 5.0) }
            negative.forEach { store.setRecordingRating(it, 1.0) }
            store.setRecordingRating("b-positive", 5.0)
            store.setRecordingRating("c-positive", 5.0)
            val plan = LabPersonalAggregateReader(db, artistIds = { artistIds }).read(ids, cutoff)
            assertEquals(322, plan.olderAvailable)
            assertEquals(6, plan.older.size)
            assertEquals(2, plan.older.count { it.recordingId in positive })
            assertEquals(2, plan.older.count { it.recordingId in negative })
            assertTrue(plan.older.any { it.recordingId == "b-positive" })
            assertTrue(plan.older.any { it.recordingId == "c-positive" })
            val donorIds = plan.older.mapTo(hashSetOf()) { it.recordingId }
            val prediction = requireNotNull(LabPersonalContentProfile(
                plan.older, emptyList(), metadata.filterKeys { it in donorIds },
                artistIds = donorIds.associateWith { artistIds.getValue(it) },
            ).predict(metadata.getValue(candidate)))
            val selectedByArtist = plan.older.groupBy { artistIds.getValue(it.recordingId) }
            assertEquals(3, selectedByArtist.size)
            assertEquals(2, selectedByArtist.getValue("artist-a").count { it.target > 0.0 })
            assertEquals(2, selectedByArtist.getValue("artist-a").count { it.target < 0.0 })
            assertEquals(1, selectedByArtist.getValue("artist-b").size)
            assertEquals(1, selectedByArtist.getValue("artist-c").size)
            assertEquals(2, prediction.olderSupport)
            // Artist A has both matched polarities, so it abstains as a directional vote.
            assertEquals(2.0 / 3.0, prediction.affinity, 1e-12)
            println(listOf("ARIA_PERSONAL_ARTIST_MIXED_POLARITY_V1", 1,
                plan.olderAvailable, plan.older.size,
                selectedByArtist.getValue("artist-a").count { it.target > 0.0 },
                selectedByArtist.getValue("artist-a").count { it.target < 0.0 },
                selectedByArtist.getValue("artist-b").count { it.target > 0.0 },
                selectedByArtist.getValue("artist-c").count { it.target > 0.0 },
                selectedByArtist.size,
                prediction.olderSupport,
                prediction.affinity
            ).joinToString(","))
        } finally {
            db.close()
        }
    }
}
