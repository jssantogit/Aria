package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class MusicPreferenceEvidenceTest {
    @Test
    fun explicitTrackDislikeCoexistsWithRelatedPositiveStarsWithoutOverwriting() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.canonicalEntityRatingDao()
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { 100L })
            ratings.setRecordingRating("candidate", 1.5)
            val identity = MusicIdentityEvidence("candidate", setOf("same", "other"),
                setOf("same"), setOf("same"))
            dao.upsert(CanonicalEntityRatingEntity("ARTIST", "same", 5.0, 100L))
            dao.upsert(CanonicalEntityRatingEntity("ALBUM", "same", 4.5, 200L))
            dao.upsert(CanonicalEntityRatingEntity("RELEASE_GROUP", "same", 2.0, 300L))
            dao.upsert(CanonicalEntityRatingEntity("ARTIST", "other", 3.2, 300L))
            dao.upsert(CanonicalEntityRatingEntity("ARTIST", "itunes:br:artist:same", 5.0, 300L))
            val reader = RoomMusicEntityPreferenceReader(db, chunkSize = 1)
            val rows = reader.read(identity.keys())
            assertEquals(3, rows.size)
            val signal = ratings.explicitRatingSignal("candidate")
            val evidence = identity.attachPreferences(signal, rows)
            assertEquals(1.5, requireNotNull(evidence.direct?.currentRating), 0.0)
            assertEquals(listOf(5.0, 4.5, 2.0), evidence.related.map { it.stars })
            dao.clear("ALBUM", "same")
            val refreshed = identity.attachPreferences(signal, reader.read(identity.keys()))
            assertEquals(listOf(5.0, 2.0), refreshed.related.map { it.stars })
            assertEquals(signal, ratings.explicitRatingSignal("candidate"))
            assertEquals(1, ratings.ratingHistory("candidate").size)
            assertNull(identity.attachPreferences(null, rows).direct)
            assertTrue(reader.read(emptySet()).isEmpty())
        } finally { db.close() }
    }

    @Test
    fun boundedRelationshipPriorProtectsAllDirectStarsAndPreservesSignedEvidence() {
        val identity = MusicIdentityEvidence("candidate", setOf("a"), setOf("r"), setOf("g"))
        val keys = identity.keys().associateWith { MusicEntityPreference(it, 5.0, 100L) }
        val overlap = MusicIdentityOverlap(setOf("a"), setOf("r"), setOf("g"))
        val prior = MusicRelationshipPrior()
        val positive = MusicNeighborhoodEvidence("candidate",
            listOf(MusicNeighborSeed("seed", 5.0, overlap)), emptyList())
        val unknown = prior.score(identity.attachPreferences(null, keys), positive)
        assertEquals(4.0, unknown.entityAdjustment, 0.0)
        assertEquals(4.0 / 3.0, unknown.neighborAdjustment, 1e-12)
        assertEquals(1, unknown.positiveSeedCount)
        assertTrue(unknown.adjustment in 0.0..6.0)
        for (stars in listOf(1.0, 2.5, 3.0, 4.5, 5.0)) {
            val direct = ExplicitRecordingRatingSignal("candidate", stars, 100L, 100L,
                RecordingRatingDirection.INITIAL_SET, true)
            val protected = prior.score(identity.attachPreferences(direct, keys), positive)
            assertTrue(protected.protectedByDirectRating)
            assertEquals(0.0, protected.adjustment, 0.0)
        }
        val negative = MusicNeighborhoodEvidence("candidate", emptyList(),
            listOf(MusicNeighborSeed("negative", 1.0, overlap)))
        assertTrue(prior.score(identity.attachPreferences(null, emptyMap()), negative).adjustment < 0)
        assertEquals(0.0, prior.score(identity.attachPreferences(null, emptyMap()),
            MusicNeighborhoodEvidence("candidate", emptyList(), emptyList())).adjustment, 0.0)
        val clear = ExplicitRecordingRatingSignal("candidate", null, null, 100L,
            RecordingRatingDirection.CLEARED, true)
        assertEquals(unknown.adjustment, prior.score(identity.attachPreferences(clear, keys), positive).adjustment, 0.0)
    }

    @Test
    fun highDegreeNeighborhoodAbstainsInsteadOfBiasingPriorTowardFirstIds() {
        val candidate = MusicIdentityEvidence("candidate", setOf("shared"), emptySet(), emptySet())
        val identities = List(20) { i ->
            MusicIdentityEvidence("seed-$i", setOf("shared"), emptySet(), emptySet())
        }.associateBy { it.recordingId }
        val ratings = identities.keys.associateWith { id ->
            ExplicitRecordingRatingSignal(id, 5.0, 100L, 100L, RecordingRatingDirection.INITIAL_SET, true)
        }
        val result = MusicIdentityNeighborhood(identities, ratings, maximumMatchedSeeds = 10).evidence(candidate)
        assertTrue(!result.complete)
        assertTrue(result.positiveSeeds.isEmpty() && result.negativeSeeds.isEmpty())
        val score = MusicRelationshipPrior().score(candidate.attachPreferences(null, emptyMap()), result)
        assertTrue(!score.neighborEvidenceComplete)
        assertEquals(0.0, score.neighborAdjustment, 0.0)
        assertTrue(MusicIdentityNeighborhood(identities, ratings, maximumMatchedSeeds = 20)
            .evidence(candidate).complete)
    }

    @Test
    fun sparseNeighborIndexCountsEachSeedOnceAndNeverUsesOwnOrNeutralRating() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { 100L })
            val candidate = MusicIdentityEvidence("candidate", setOf("a"), setOf("r"), setOf("g"))
            val positive = MusicIdentityEvidence("positive", setOf("a"), setOf("r"), setOf("g"))
            val negative = MusicIdentityEvidence("negative", setOf("a"), emptySet(), emptySet())
            val neutral = MusicIdentityEvidence("neutral", setOf("a"), emptySet(), emptySet())
            val cleared = MusicIdentityEvidence("cleared", setOf("a"), emptySet(), emptySet())
            val unrelated = MusicIdentityEvidence("unrelated", emptySet(), setOf("a"), emptySet())
            val identities = listOf(candidate, positive, negative, neutral, cleared, unrelated)
                .associateBy { it.recordingId }
            for ((id, stars) in mapOf("candidate" to 1.5, "positive" to 5.0, "negative" to 2.0,
                "neutral" to 3.0, "cleared" to 4.5, "unrelated" to 5.0))
                ratings.setRecordingRating(id, stars)
            ratings.clearRecordingRating("cleared")
            val signals = identities.keys.associateWith { ratings.explicitRatingSignal(it) }
            val index = MusicIdentityNeighborhood(identities, signals)
            val evidence = index.evidence(candidate)
            assertEquals(listOf("positive"), evidence.positiveSeeds.map { it.recordingId })
            assertEquals(listOf("negative"), evidence.negativeSeeds.map { it.recordingId })
            assertEquals(MusicIdentityOverlap(setOf("a"), setOf("r"), setOf("g")),
                evidence.positiveSeeds.single().overlap)
            val empty = index.evidence(MusicIdentityEvidence("cold", emptySet(), emptySet(), emptySet()))
            assertTrue(empty.positiveSeeds.isEmpty() && empty.negativeSeeds.isEmpty())
            assertEquals(1.5, requireNotNull(ratings.currentRating("candidate")).value, 0.0)
        } finally { db.close() }
    }
}
