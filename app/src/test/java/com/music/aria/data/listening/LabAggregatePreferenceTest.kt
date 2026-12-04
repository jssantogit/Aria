package com.music.aria.data.listening

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.music.aria.data.catalog.ArtistEntity
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.RecordingArtistCreditEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.ReleaseEntity
import com.music.aria.data.catalog.ReleaseTrackEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * Lab coverage for the existing native inferred preference preview.
 * An aggregate is not a second explicit rating or independent evidence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LabAggregatePreferenceTest {
    private lateinit var catalog: CanonicalCatalogDatabase
    private lateinit var listening: ListeningEventDatabase
    private lateinit var ratings: RoomRecordingRatingStore
    private lateinit var preview: CanonicalInferredPreferencePreview
    private var now = 1_000L

    @Before
    fun setup() {
        val context: Context = RuntimeEnvironment.getApplication()
        catalog = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java)
            .allowMainThreadQueries().build()
        listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java)
            .allowMainThreadQueries().build()
        ratings = RoomRecordingRatingStore(listening.recordingRatingDao(), nowEpochMs = { now })
        preview = CanonicalInferredPreferencePreview(RoomCanonicalPreferenceMembershipReader(catalog), ratings)
    }

    @After
    fun cleanup() {
        if (::listening.isInitialized) listening.close()
        if (::catalog.isInitialized) catalog.close()
    }

    @Test
    fun sparseFiveStarsDoNotImplyEntireAlbumOrArtistIsKnown() = runTest {
        fixture()
        ratings.setRecordingRating("rec:a", 5.0)
        val sparse = release("rel:one")
        assertEquals(5.0, requireNotNull(sparse.inferredRating), 0.0)
        assertEquals(1, sparse.ratedRecordingCount)
        assertEquals(4, sparse.totalRecordingCount)
        assertEquals(0.25, sparse.coverage, 0.0)
        assertEquals(CanonicalPreferenceConfidence.LOW, sparse.confidence)
        assertEquals(listOf("rec:a"), sparse.evidenceRecordingIds)
        val unrelated = artist("artist:other")
        assertNull(unrelated.inferredRating)
        assertEquals(CanonicalPreferenceConfidence.INSUFFICIENT, unrelated.confidence)
        assertNull(ratings.currentRating("rec:b"))
        assertNull(ratings.currentRating("rec:c"))
        assertNull(ratings.currentRating("rec:d"))
        assertNull(ratings.currentRating("rec:e"))
    }

    @Test
    fun conflictingRatingsChangesAndClearsUpdateInferenceWithoutCreatingExplicitRatings() = runTest {
        fixture()
        ratings.setRecordingRating("rec:a", 5.0)
        ratings.setRecordingRating("rec:b", 2.0)
        ratings.setRecordingRating("rec:c", 5.0)
        val initial = release("rel:one")
        assertEquals(4.0, requireNotNull(initial.inferredRating), 0.0)
        assertEquals(0.75, initial.coverage, 0.0)
        assertEquals(CanonicalPreferenceConfidence.HIGH, initial.confidence)
        val related = artist("artist:one")
        assertEquals(initial.evidenceRecordingIds, related.evidenceRecordingIds)
        assertEquals(3, (initial.evidenceRecordingIds + related.evidenceRecordingIds).distinct().size)
        assertEquals(3, ratings.ratedRecordings().size)
        now += 86_400_000L
        ratings.setRecordingRating("rec:a", 4.5)
        assertEquals(11.5 / 3.0, requireNotNull(release("rel:one").inferredRating), 1e-12)
        now += 86_400_000L
        ratings.clearRecordingRating("rec:c")
        val changed = release("rel:one")
        assertEquals(3.25, requireNotNull(changed.inferredRating), 0.0)
        assertEquals(0.5, changed.coverage, 0.0)
        assertEquals(CanonicalPreferenceConfidence.MEDIUM, changed.confidence)
        assertEquals(listOf("rec:a", "rec:b"), changed.evidenceRecordingIds)
        assertEquals(2, ratings.ratedRecordings().size)
        assertNull(ratings.currentRating("rec:c"))
        assertTrue(ratings.ratingHistory("rec:a").any { it.previousValue == 5.0 && it.newValue == 4.5 })
        assertEquals(RecordingRatingDirection.CLEARED, ratings.explicitRatingSignal("rec:c").lastChangeDirection)
    }

    @Test
    fun sharedRecordingCountsOncePerTargetAndUnknownIdentityFailsClosed() = runTest {
        fixture()
        ratings.setRecordingRating("rec:a", 4.5)
        ratings.setRecordingRating("rec:e", 1.0)
        val first = release("rel:one")
        val second = release("rel:two")
        assertEquals(listOf("rec:a"), first.evidenceRecordingIds)
        assertEquals(listOf("rec:a", "rec:e"), second.evidenceRecordingIds)
        assertEquals(2, (first.evidenceRecordingIds + second.evidenceRecordingIds).distinct().size)
        assertEquals(1.0, requireNotNull(artist("artist:other").inferredRating), 0.0)
        assertNull(preview.preview(CanonicalPreferenceTargetType.ARTIST, "artist:unknown"))
        assertNull(preview.preview(CanonicalPreferenceTargetType.RELEASE, "rel:unknown"))
        val before = ratings.ratedRecordings()
        release("rel:one")
        artist("artist:one")
        assertEquals(before, ratings.ratedRecordings())
    }

    @Test
    fun explicitEntityStarsAndInferredPreferencesRemainIndependentDuringReplay() = runTest {
        fixture()
        val entities = listening.canonicalEntityRatingDao()
        // The real schema uses ALBUM for a specific release, distinct from RELEASE_GROUP.
        entities.upsert(CanonicalEntityRatingEntity("ARTIST", "artist:one", 5.0, now))
        entities.upsert(CanonicalEntityRatingEntity("ALBUM", "rel:one", 4.5, now))
        ratings.setRecordingRating("rec:a", 1.5)
        ratings.setRecordingRating("rec:b", 2.0)
        val inferred = release("rel:one")
        assertEquals(1.75, requireNotNull(inferred.inferredRating), 0.0)
        assertEquals(0.5, inferred.coverage, 0.0)
        assertEquals(4.5, requireNotNull(entities.current("ALBUM", "rel:one")).ratingValue, 0.0)
        assertEquals(5.0, requireNotNull(entities.current("ARTIST", "artist:one")).ratingValue, 0.0)
        assertNull(entities.current("ARTIST", "artist:other"))
        assertNull(ratings.currentRating("rec:c"))

        now += 86_400_000L
        entities.upsert(CanonicalEntityRatingEntity("ALBUM", "rel:one", 3.5, now))
        assertEquals(now, requireNotNull(entities.current("ALBUM", "rel:one")).ratedAtEpochMs)
        assertEquals(inferred, release("rel:one"))
        assertEquals(1.5, requireNotNull(ratings.currentRating("rec:a")).value, 0.0)
        now += 86_400_000L
        assertEquals(1, entities.clear("ALBUM", "rel:one"))
        assertNull(entities.current("ALBUM", "rel:one"))
        assertEquals(inferred, release("rel:one"))
        assertEquals(5.0, requireNotNull(entities.current("ARTIST", "artist:one")).ratingValue, 0.0)
        assertEquals(2, ratings.ratedRecordings().size)
    }

    @Test
    fun typedEntityRatingsDoNotAliasReleaseGroupsOrProviderMarkets() = runTest {
        val entities = listening.canonicalEntityRatingDao()
        val id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val rows = listOf(
            CanonicalEntityRatingEntity("ARTIST", id, 5.0, now),
            CanonicalEntityRatingEntity("ALBUM", id, 4.5, now),
            CanonicalEntityRatingEntity("RELEASE_GROUP", id, 3.5, now),
            CanonicalEntityRatingEntity("ALBUM", "itunes:br:album:123", 4.0, now),
            CanonicalEntityRatingEntity("ALBUM", "itunes:us:album:123", 2.0, now),
            CanonicalEntityRatingEntity("ALBUM", "discogs:release:123", 1.5, now),
        )
        for (row in rows) entities.upsert(row)
        for (row in rows) assertEquals(row, entities.current(row.entityType, row.entityId))
        assertNull(ratings.currentRating(id))
        assertNull(entities.current("ALBUM", "123"))
        assertEquals(1, entities.clear("ALBUM", id))
        assertNull(entities.current("ALBUM", id))
        assertEquals(rows.first(), entities.current("ARTIST", id))
        assertEquals(rows[2], entities.current("RELEASE_GROUP", id))
    }

    private suspend fun release(id: String) =
        requireNotNull(preview.preview(CanonicalPreferenceTargetType.RELEASE, id))

    private suspend fun artist(id: String) =
        requireNotNull(preview.preview(CanonicalPreferenceTargetType.ARTIST, id))

    private suspend fun fixture() {
        val dao = catalog.catalogDao()
        for (id in listOf("a", "b", "c", "d", "e")) {
            dao.upsertRecording(RecordingEntity("rec:$id", id, "Same Display", 180_000L))
        }
        dao.upsertArtist(ArtistEntity("artist:one", "Same Display"))
        dao.upsertArtist(ArtistEntity("artist:other", "Same Display"))
        dao.upsertRelease(ReleaseEntity("rel:one", "First", null, null))
        dao.upsertRelease(ReleaseEntity("rel:two", "Second", null, null))
        for (id in listOf("a", "b", "c", "d")) {
            dao.upsertReleaseTrack(ReleaseTrackEntity("rel:one", "rec:$id", null))
        }
        for (id in listOf("a", "e")) {
            dao.upsertReleaseTrack(ReleaseTrackEntity("rel:two", "rec:$id", null))
        }
        dao.upsertRecordingArtistCredits(
            listOf("a", "b", "c", "d").map { RecordingArtistCreditEntity("rec:$it", 0, "artist:one") } +
                RecordingArtistCreditEntity("rec:e", 0, "artist:other"),
        )
    }
}
