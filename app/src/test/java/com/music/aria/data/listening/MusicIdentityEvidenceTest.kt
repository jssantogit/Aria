package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
import com.music.aria.data.catalog.ArtistEntity
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CatalogReleaseGroupEntity
import com.music.aria.data.catalog.CatalogReleaseGroupEditionEntity
import com.music.aria.data.catalog.RecordingArtistCreditEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.ReleaseEntity
import com.music.aria.data.catalog.ReleaseTrackEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
class MusicIdentityEvidenceTest {
    @Test
    fun canonicalEdgesSurviveBatchingWithoutMatchingDisplayNames() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.catalogDao()
            for (id in listOf("a", "b", "c", "cold"))
                dao.upsertRecording(RecordingEntity(id, "Same title", "Same name", 180_000L))
            for (id in listOf("artist:1", "artist:2"))
                dao.upsertArtist(ArtistEntity(id, "Same name"))
            for (id in listOf("rel:1", "rel:2"))
                dao.upsertRelease(ReleaseEntity(id, "Same album", null, null))
            dao.upsertRecordingArtistCredits(listOf(
                RecordingArtistCreditEntity("a", 0, "artist:1"),
                RecordingArtistCreditEntity("a", 1, "artist:2"),
                RecordingArtistCreditEntity("b", 0, "artist:1"),
                RecordingArtistCreditEntity("c", 0, "artist:2"),
            ))
            dao.upsertReleaseTrack(ReleaseTrackEntity("rel:1", "a", 1))
            dao.upsertReleaseTrack(ReleaseTrackEntity("rel:1", "b", 2))
            dao.upsertReleaseTrack(ReleaseTrackEntity("rel:2", "a", 1))
            dao.upsertReleaseTrack(ReleaseTrackEntity("rel:2", "c", 2))
            val ids = listOf("a", "b", "unknown", "c", "cold", "a")
            val reader = RoomMusicIdentityEvidenceReader(db, chunkSize = 2)
            val snapshot = reader.read(ids)
            assertEquals(setOf("a", "b", "c", "cold"), snapshot.keys)
            assertEquals(snapshot, RoomMusicIdentityEvidenceReader(db).read(ids.reversed()))
            assertEquals(setOf("artist:1", "artist:2"), snapshot.getValue("a").artistIds)
            assertEquals(setOf("rel:1", "rel:2"), snapshot.getValue("a").releaseIds)
            assertEquals(emptySet<String>(), snapshot.getValue("cold").artistIds)
            assertEquals(emptySet<MusicIdentityKey>(), snapshot.getValue("cold").keys())
            assertEquals(MusicIdentityOverlap(setOf("artist:1"), setOf("rel:1"), emptySet()),
                snapshot.getValue("a").overlap(snapshot.getValue("b")))
            assertEquals(MusicIdentityOverlap(emptySet(), emptySet(), emptySet()),
                snapshot.getValue("b").overlap(snapshot.getValue("c")))
            dao.deleteRecordingArtistCredits("b")
            val refreshed = reader.read(ids)
            assertTrue(refreshed.getValue("b").artistIds.isEmpty())
            assertEquals(setOf("artist:1"), snapshot.getValue("b").artistIds)
        } finally { db.close() }
    }

    @Test
    fun differentEditionsShareOnlyVerifiedReleaseGroupEdges() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.catalogDao()
            for (id in listOf("a", "b", "unrelated"))
                dao.upsertRecording(RecordingEntity(id, "Same title", "Same artist", 180_000L))
            for (id in listOf("edition:1", "edition:2", "unrelated:edition"))
                dao.upsertRelease(ReleaseEntity(id, "Same album", null, null))
            dao.upsertReleaseTrack(ReleaseTrackEntity("edition:1", "a", 1))
            dao.upsertReleaseTrack(ReleaseTrackEntity("edition:2", "b", 1))
            dao.upsertReleaseTrack(ReleaseTrackEntity("unrelated:edition", "unrelated", 1))
            dao.upsertCatalogReleaseGroup(CatalogReleaseGroupEntity("group", "Album", null, "Album", null))
            dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity("group", "edition:1"))
            dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity("group", "edition:2"))
            val snapshot = RoomMusicIdentityEvidenceReader(db).read(listOf("a", "b", "unrelated"))
            assertEquals(setOf("group"), snapshot.getValue("a").releaseGroupIds)
            assertEquals(MusicIdentityOverlap(emptySet(), emptySet(), setOf("group")),
                snapshot.getValue("a").overlap(snapshot.getValue("b")))
            assertEquals(MusicIdentityOverlap(emptySet(), emptySet(), emptySet()),
                snapshot.getValue("a").overlap(snapshot.getValue("unrelated")))
        } finally { db.close() }
    }

    @Test
    fun equalLiteralIdentifiersInDifferentNamespacesNeverMatch() {
        val first = MusicIdentityEvidence("a", setOf("same"), emptySet(), emptySet())
        val second = MusicIdentityEvidence("b", emptySet(), setOf("same"), emptySet())
        val third = MusicIdentityEvidence("c", emptySet(), emptySet(), setOf("same"))
        assertEquals(3, (first.keys() + second.keys() + third.keys()).size)
        assertEquals(MusicIdentityOverlap(emptySet(), emptySet(), emptySet()), first.overlap(second))
        assertEquals(MusicIdentityOverlap(emptySet(), emptySet(), emptySet()), second.overlap(third))
    }
}
