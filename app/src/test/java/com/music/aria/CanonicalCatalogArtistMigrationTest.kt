package com.music.aria

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.migration.Migration
import com.music.aria.data.catalog.ArtistEntity
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.RecordingArtistCreditEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.ReleaseArtistCreditEntity
import com.music.aria.data.catalog.ReleaseEntity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CanonicalCatalogArtistMigrationTest {

    @Test
    fun migrationFromV1PreservesExistingCatalogAndDoesNotInferArtistsFromDisplayStrings() {
        val context = RuntimeEnvironment.getApplication()
        val name = "canonical-artist-migration-${System.nanoTime()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        createVersionOneDatabase(file)

        // This stands in for rows already cached by v5, immediately before
        // the additive v5 -> v6 credit columns are installed.
        val preserveLegacyTrackCreditColumns = object : Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "INSERT INTO catalog_musicbrainz_track(trackMbid, releaseId, recordingId, mediumNumber, trackNumber, title, durationMs) " +
                        "VALUES('14f273b6-813b-4239-b0f8-c4b839b902c6', 'release-1', 'recording-1', 1, 1, 'Existing MB Track', 123000)",
                )
                CanonicalCatalogDatabase.MIGRATION_5_6.migrate(db)
            }
        }

        val database = Room.databaseBuilder(context, CanonicalCatalogDatabase::class.java, name)
            .addMigrations(
                CanonicalCatalogDatabase.MIGRATION_1_2,
                CanonicalCatalogDatabase.MIGRATION_2_3,
                CanonicalCatalogDatabase.MIGRATION_3_4,
                CanonicalCatalogDatabase.MIGRATION_4_5,
                preserveLegacyTrackCreditColumns,
                CanonicalCatalogDatabase.MIGRATION_6_7,
                CanonicalCatalogDatabase.MIGRATION_7_8,
                CanonicalCatalogDatabase.MIGRATION_8_9,
                CanonicalCatalogDatabase.MIGRATION_9_10,
                CanonicalCatalogDatabase.MIGRATION_10_11,
                CanonicalCatalogDatabase.MIGRATION_11_12,
                CanonicalCatalogDatabase.MIGRATION_12_13,
                CanonicalCatalogDatabase.MIGRATION_13_14,
                CanonicalCatalogDatabase.MIGRATION_14_15,
                CanonicalCatalogDatabase.MIGRATION_15_16,
                CanonicalCatalogDatabase.MIGRATION_16_17,
                CanonicalCatalogDatabase.MIGRATION_17_18,
                CanonicalCatalogDatabase.MIGRATION_18_19,
                CanonicalCatalogDatabase.MIGRATION_19_20,
            )
            .allowMainThreadQueries()
            .build()
        val sql = database.openHelper.writableDatabase
        sql.query("SELECT COUNT(*) FROM catalog_local_recording_identity_evidence").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Migrated identity evidence must start empty", 0, cursor.getInt(0))
        }
        sql.query("SELECT COUNT(*) FROM catalog_ams_landing_cache").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("New AMS cache must start empty", 0, cursor.getInt(0))
        }

        sql.query(
            "SELECT title, artistDisplay, durationMs FROM catalog_recording WHERE id = 'recording-1'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Existing Track", cursor.getString(0))
            assertEquals("Artist A & Artist B", cursor.getString(1))
            assertEquals(123_000L, cursor.getLong(2))
        }
        sql.query(
            "SELECT title, artistDisplay FROM catalog_release WHERE id = 'release-1'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Existing Album", cursor.getString(0))
            assertEquals("Artist A & Artist B", cursor.getString(1))
        }
        sql.query("SELECT COUNT(*) FROM catalog_media_asset").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        // All migrations through v15 preserve older assets without synthesizing genre/bitrate.
        sql.query("SELECT localGenre, localBitrateBps FROM catalog_media_asset WHERE id = 'asset-1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertTrue(cursor.isNull(0))
            assertTrue(cursor.isNull(1))
        }
        sql.query("PRAGMA user_version").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(20, cursor.getInt(0))
        }
        sql.query("SELECT COUNT(*) FROM catalog_artist").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        sql.query("SELECT COUNT(*) FROM catalog_recording_artist_credit").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        sql.query("SELECT COUNT(*) FROM catalog_release_artist_credit").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        sql.query(
            "SELECT title, artistDisplay, recordingArtistDisplay FROM catalog_musicbrainz_track " +
                "WHERE trackMbid = '14f273b6-813b-4239-b0f8-c4b839b902c6'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Existing MB Track", cursor.getString(0))
            assertTrue(cursor.isNull(1))
            assertTrue(cursor.isNull(2))
        }

        database.close()
        context.deleteDatabase(name)
    }

    @Test
    fun readApiReturnsOrderedCreditsAndRecordingsByCanonicalArtist() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val database = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = database.catalogDao()

        dao.upsertRecording(RecordingEntity("recording-1", "Song One", "A & B", 100_000L))
        dao.upsertRecording(RecordingEntity("recording-2", "Song Two", "A", 200_000L))
        dao.upsertRelease(ReleaseEntity("release-1", "Album", "B & A", null))
        dao.upsertArtist(ArtistEntity("artist-a", "Artist A"))
        dao.upsertArtist(ArtistEntity("artist-b", "Artist B"))
        dao.replaceRecordingArtistCredits(
            "recording-1",
            listOf(
                RecordingArtistCreditEntity("recording-1", 0, "artist-b"),
                RecordingArtistCreditEntity("recording-1", 1, "artist-a"),
            ),
        )
        dao.replaceRecordingArtistCredits(
            "recording-2",
            listOf(RecordingArtistCreditEntity("recording-2", 0, "artist-a")),
        )
        dao.replaceReleaseArtistCredits(
            "release-1",
            listOf(
                ReleaseArtistCreditEntity("release-1", 0, "artist-b"),
                ReleaseArtistCreditEntity("release-1", 1, "artist-a"),
            ),
        )

        assertEquals(
            listOf("artist-b", "artist-a"),
            dao.recordingArtistCredits("recording-1").map { it.artistId },
        )
        assertEquals(
            listOf("artist-b", "artist-a"),
            dao.releaseArtistCredits("release-1").map { it.artistId },
        )
        assertEquals(
            listOf("recording-1", "recording-2"),
            dao.recordingsByArtist("artist-a").map { it.id },
        )

        database.close()
    }

    private fun createVersionOneDatabase(file: File) {
        val database = SQLiteDatabase.openOrCreateDatabase(file, null)
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS `catalog_recording` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `artistDisplay` TEXT NOT NULL, `durationMs` INTEGER, PRIMARY KEY(`id`))",
        )
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS `catalog_release` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `artistDisplay` TEXT, `artworkUri` TEXT, PRIMARY KEY(`id`))",
        )
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS `catalog_release_track` (`releaseId` TEXT NOT NULL, `recordingId` TEXT NOT NULL, `trackNumber` INTEGER, PRIMARY KEY(`releaseId`, `recordingId`), FOREIGN KEY(`releaseId`) REFERENCES `catalog_release`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(`recordingId`) REFERENCES `catalog_recording`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_catalog_release_track_recordingId` ON `catalog_release_track` (`recordingId`)",
        )
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS `catalog_media_asset` (`id` TEXT NOT NULL, `recordingId` TEXT NOT NULL, `provider` TEXT NOT NULL, `sourceKey` TEXT NOT NULL, `uri` TEXT NOT NULL, `path` TEXT, `dateAddedSeconds` INTEGER, `dateModifiedSeconds` INTEGER, `artworkUri` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`recordingId`) REFERENCES `catalog_recording`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_catalog_media_asset_recordingId` ON `catalog_media_asset` (`recordingId`)",
        )
        database.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_catalog_media_asset_provider_sourceKey` ON `catalog_media_asset` (`provider`, `sourceKey`)",
        )
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS `catalog_external_identity` (`provider` TEXT NOT NULL, `entityType` TEXT NOT NULL, `externalId` TEXT NOT NULL, `entityId` TEXT NOT NULL, PRIMARY KEY(`provider`, `entityType`, `externalId`))",
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_catalog_external_identity_entityId` ON `catalog_external_identity` (`entityId`)",
        )
        database.execSQL(
            "INSERT INTO catalog_recording(id,title,artistDisplay,durationMs) VALUES('recording-1','Existing Track','Artist A & Artist B',123000)",
        )
        database.execSQL(
            "INSERT INTO catalog_release(id,title,artistDisplay,artworkUri) VALUES('release-1','Existing Album','Artist A & Artist B',NULL)",
        )
        database.execSQL(
            "INSERT INTO catalog_release_track(releaseId,recordingId,trackNumber) VALUES('release-1','recording-1',1)",
        )
        database.execSQL(
            "INSERT INTO catalog_media_asset(id,recordingId,provider,sourceKey,uri,path,dateAddedSeconds,dateModifiedSeconds,artworkUri) VALUES('asset-1','recording-1','local-mediastore','1','content://media/1',NULL,NULL,NULL,NULL)",
        )
        database.version = 1
        database.close()
        assertTrue(file.exists())
        assertFalse(file.length() == 0L)
    }
}
