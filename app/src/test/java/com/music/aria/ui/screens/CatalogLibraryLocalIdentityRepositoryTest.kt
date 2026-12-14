package com.music.aria.ui.screens

import androidx.room.Room
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.ExternalIdentityEntity
import com.music.aria.data.catalog.LocalRecordingIdentityEvidenceEntity
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.MediaAssetTagsEntity
import com.music.aria.data.catalog.RecordingEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
class CatalogLibraryLocalIdentityRepositoryTest {
    private val reference = CatalogLibraryTrackReference(
        "apple_music_web", "apple_music_web:br:song:123", "Magnetic", "ILLIT", 160_000L, "USABC2412345",
    )

    private suspend fun seed(db: CanonicalCatalogDatabase, id: String, code: String? = null) {
        val dao = db.catalogDao()
        dao.upsertRecording(RecordingEntity(id, "Magnetic", "ILLIT", 160_000L))
        dao.upsertMediaAsset(MediaAssetEntity(id + "-asset", id, "local-mediastore",
            id, "content://media/audio/$id", null, null, 10L, null))
        dao.upsertMediaAssetTags(MediaAssetTagsEntity(id + "-asset", null, null,
            localSourceFingerprint = "fp", localParsedFingerprint = "fp"))
        if (code != null) dao.insertLocalRecordingIdentityEvidence(listOf(
            LocalRecordingIdentityEvidenceEntity(id + "-asset", "isrc", code, "fp"),
        ))
    }

    @Test fun strongCodePersistsScopedAliasAndChangedFileRevokesIt() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording", reference.isrc)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertNull(repo.trustedRecordingId(reference))
            assertEquals("recording", repo.resolveLocalRecordingId(reference))
            assertEquals("recording", CatalogLibraryLocalIdentityRepository(db).trustedRecordingId(
                reference.copy(title = "", artist = "", durationMs = null, isrc = null)))
            assertNull(repo.trustedRecordingId(reference.copy(title = "Magnetic (Live)")))
            // No fabricated global ExternalIdentity or canonical merge.
            assertNull(db.catalogDao().entityIdForExternalIdentity("apple_music_web", "recording", reference.externalId))
            db.catalogDao().upsertMediaAssetTags(MediaAssetTagsEntity("recording-asset", null, null,
                localSourceFingerprint = "changed"))
            assertNull(repo.trustedRecordingId(reference))
        } finally { db.close() }
    }

    @Test fun discogsReleaseTrackUsesOnlyAnExactProvisionalLocalMatch() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording")
            val discogs = CatalogLibraryTrackReference(
                "discogs", "discogs:track:12345:2", "Magnetic", "ILLIT", 160_000L,
            )
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertEquals("recording", repo.resolveLocalRecordingId(discogs))
            assertNull(repo.trustedRecordingId(discogs))
            assertNull(db.catalogDao().entityIdForExternalIdentity(
                "discogs", "recording", discogs.externalId,
            ))
            assertNull(repo.resolveLocalRecordingId(discogs.copy(durationMs = 180_000L)))
        } finally { db.close() }
    }

    @Test fun textFallbackDoesNotPersistAnAliasAndConflictingCodesReject() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording")
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertEquals("recording", repo.resolveLocalRecordingId(reference))
            assertNull(repo.trustedRecordingId(reference))
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("recording-asset", "isrc", "GBABC2412345", "fp"),
            ))
            assertNull(repo.resolveLocalRecordingId(reference))
            assertTrue(db.catalogDao().localRecordingIdentityEvidence("verified-provider:apple_music_web",
                reference.externalId).isEmpty())
        } finally { db.close() }
    }

    @Test fun sharedIsrcAndContraryCanonicalAliasFailClosed() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "a", reference.isrc)
            seed(db, "b", reference.isrc)
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertNull(repo.resolveLocalRecordingId(reference))
            db.catalogDao().deleteLocalRecordingIdentityEvidence("b-asset")
            db.catalogDao().upsertExternalIdentity(ExternalIdentityEntity(
                "apple_music_web", "recording", "apple_music_web:br:song:999", "a"))
            assertNull(repo.resolveLocalRecordingId(reference))
        } finally { db.close() }
    }

    @Test fun duplicateLocalCopiesWithOneIsrcResolveToTheirSharedRecording() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "recording", reference.isrc)
            db.catalogDao().upsertMediaAsset(MediaAssetEntity("recording-copy", "recording",
                "local-mediastore", "copy", "content://media/audio/copy", null, null, 11L, null))
            db.catalogDao().upsertMediaAssetTags(MediaAssetTagsEntity("recording-copy", null, null,
                localSourceFingerprint = "fp-copy", localParsedFingerprint = "fp-copy"))
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("recording-copy", "isrc", reference.isrc!!, "fp-copy"),
            ))
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertEquals("recording", repo.resolveLocalRecordingId(reference))
            assertEquals(2, db.catalogDao().localRecordingIdentityEvidence(
                "verified-provider:apple_music_web", reference.externalId).size)
        } finally { db.close() }
    }

    @Test fun embeddedMbidNeedsExactCurrentCatalogMetadataBeforeBecomingPlayableLink() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            seed(db, "r")
            val mbid = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
            val ref = reference.copy(providerKey = "musicbrainz", externalId = mbid, isrc = null)
            db.catalogDao().insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity("r-asset", "musicbrainz-recording", mbid, "fp"),
            ))
            val repo = CatalogLibraryLocalIdentityRepository(db)
            assertNull(repo.trustedRecordingId(ref))
            assertNull(repo.verifyEmbeddedMusicBrainz(ref.copy(title = "Magnetic (Live)")))
            assertEquals("r", repo.verifyEmbeddedMusicBrainz(ref))
            assertEquals("r", repo.trustedRecordingId(ref.copy(durationMs = null)))
            assertNull(repo.trustedRecordingId(ref.copy(title = "Magnetic (Live)")))
            // A source-owned playlist may omit duration. The embedded MBID,
            // exact title and artist still corroborate a unique local Recording.
            val noDuration = CatalogLibraryTrackReference("musicbrainz", mbid, "Magnetic", "ILLIT")
            assertEquals("r", CatalogLibraryLocalIdentityRepository(db).verifyEmbeddedMusicBrainz(noDuration))
            assertEquals("r", db.catalogDao().musicBrainzRecordingIds(listOf(mbid)).single().recordingId)
            assertEquals(listOf(mbid), db.catalogDao().musicBrainzRecordingMbidsWithPersonalAssets(
                listOf(mbid), listOf("local-mediastore")))
        } finally { db.close() }
    }
}
