package com.music.aria.data.catalog

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        RecordingEntity::class,
        ReleaseEntity::class,
        ArtistEntity::class,
        ReleaseTrackEntity::class,
        RecordingArtistCreditEntity::class,
        ReleaseArtistCreditEntity::class,
        MediaAssetEntity::class,
        MediaAssetTagsEntity::class,
        ExternalIdentityEntity::class,
        RemoteRatingEvidenceEntity::class,
        RemoteRatingCoverageEntity::class,
        MusicBrainzArtistEnrichmentEntity::class,
        MusicBrainzRecordingEnrichmentEntity::class,
        MusicBrainzRecordingArtistCreditEntity::class,
        MusicBrainzReleaseEnrichmentEntity::class,
        MusicBrainzReleaseArtistCreditEntity::class,
        CatalogReleaseGroupEntity::class,
        CatalogReleaseGroupEditionEntity::class,
        CatalogMusicBrainzArtistGroupEntity::class,
        CatalogMusicBrainzTrackEntity::class,
        MusicBrainzCoverArtCacheEntity::class,
        CatalogReleaseTrackSourceEntity::class,
        AppleMusicWebLandingCacheEntity::class,
        LocalRecordingIdentityEvidenceEntity::class,
        AmsSmartPlaylistAlbumEntity::class,
        AmsSmartPlaylistGenreEntity::class,
    ],
    version = 20,
    exportSchema = false,
)
internal abstract class CanonicalCatalogDatabase : RoomDatabase() {
    abstract fun catalogDao(): CanonicalCatalogDao
    abstract fun amsSmartPlaylistCatalogDao(): AmsSmartPlaylistCatalogDao

    companion object {
        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_artist` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_recording_artist_credit` (
                        `recordingId` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `artistId` TEXT NOT NULL,
                        PRIMARY KEY(`recordingId`, `position`),
                        FOREIGN KEY(`recordingId`) REFERENCES `catalog_recording`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`artistId`) REFERENCES `catalog_artist`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_catalog_recording_artist_credit_artistId` ON `catalog_recording_artist_credit` (`artistId`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_release_artist_credit` (
                        `releaseId` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `artistId` TEXT NOT NULL,
                        PRIMARY KEY(`releaseId`, `position`),
                        FOREIGN KEY(`releaseId`) REFERENCES `catalog_release`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`artistId`) REFERENCES `catalog_artist`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_catalog_release_artist_credit_artistId` ON `catalog_release_artist_credit` (`artistId`)",
                )
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `musicbrainz_artist_enrichment` (
                        `artistId` TEXT NOT NULL,
                        `mbid` TEXT NOT NULL,
                        `name` TEXT,
                        `sortName` TEXT,
                        `disambiguation` TEXT,
                        `country` TEXT,
                        `area` TEXT,
                        `fetchedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`artistId`),
                        FOREIGN KEY(`artistId`) REFERENCES `catalog_artist`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_musicbrainz_artist_enrichment_mbid` ON `musicbrainz_artist_enrichment` (`mbid`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `musicbrainz_recording_enrichment` (
                        `recordingId` TEXT NOT NULL,
                        `mbid` TEXT NOT NULL,
                        `title` TEXT,
                        `durationMs` INTEGER,
                        `artistDisplay` TEXT,
                        `fetchedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`recordingId`),
                        FOREIGN KEY(`recordingId`) REFERENCES `catalog_recording`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_musicbrainz_recording_enrichment_mbid` ON `musicbrainz_recording_enrichment` (`mbid`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `musicbrainz_recording_artist_credit` (
                        `recordingId` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `musicBrainzArtistId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `joinPhrase` TEXT,
                        PRIMARY KEY(`recordingId`, `position`),
                        FOREIGN KEY(`recordingId`) REFERENCES `catalog_recording`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_musicbrainz_recording_artist_credit_musicBrainzArtistId` ON `musicbrainz_recording_artist_credit` (`musicBrainzArtistId`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `musicbrainz_release_enrichment` (
                        `releaseId` TEXT NOT NULL,
                        `mbid` TEXT NOT NULL,
                        `title` TEXT,
                        `artistDisplay` TEXT,
                        `releaseDate` TEXT,
                        `country` TEXT,
                        `status` TEXT,
                        `fetchedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`releaseId`),
                        FOREIGN KEY(`releaseId`) REFERENCES `catalog_release`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_musicbrainz_release_enrichment_mbid` ON `musicbrainz_release_enrichment` (`mbid`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `musicbrainz_release_artist_credit` (
                        `releaseId` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `musicBrainzArtistId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `joinPhrase` TEXT,
                        PRIMARY KEY(`releaseId`, `position`),
                        FOREIGN KEY(`releaseId`) REFERENCES `catalog_release`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_musicbrainz_release_artist_credit_musicBrainzArtistId` ON `musicbrainz_release_artist_credit` (`musicBrainzArtistId`)",
                )
            }
        }

        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_remote_rating_evidence` (
                        `providerKey` TEXT NOT NULL,
                        `scopeId` TEXT NOT NULL,
                        `mediaAssetId` TEXT NOT NULL,
                        `recordingId` TEXT NOT NULL,
                        `numericKind` TEXT NOT NULL,
                        `numericValue` INTEGER,
                        `starredKind` TEXT NOT NULL,
                        `generation` INTEGER NOT NULL,
                        PRIMARY KEY(`providerKey`, `scopeId`, `mediaAssetId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_catalog_remote_rating_evidence_recordingId` " +
                        "ON `catalog_remote_rating_evidence` (`recordingId`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_remote_rating_coverage` (
                        `providerKey` TEXT NOT NULL,
                        `scopeId` TEXT NOT NULL,
                        `generation` INTEGER NOT NULL,
                        `enumerated` INTEGER NOT NULL,
                        `matched` INTEGER NOT NULL,
                        `unmatched` INTEGER NOT NULL,
                        `absentNumeric` INTEGER NOT NULL,
                        `clearedNumeric` INTEGER NOT NULL,
                        `valuedNumeric` INTEGER NOT NULL,
                        `invalidNumeric` INTEGER NOT NULL,
                        `starred` INTEGER NOT NULL,
                        `invalidStarred` INTEGER NOT NULL,
                        PRIMARY KEY(`providerKey`)
                    )
                    """.trimIndent(),
                )
            }
        }


        /**
         * Additive only. Releases/Recordings/MediaAssets and their identity
         * aliases remain byte-for-byte intact on existing installations.
         */
        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_release_group` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `artistDisplay` TEXT,
                        `primaryType` TEXT,
                        `firstReleaseDate` TEXT,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_release_group_edition` (
                        `releaseGroupId` TEXT NOT NULL,
                        `releaseId` TEXT NOT NULL,
                        PRIMARY KEY(`releaseGroupId`, `releaseId`),
                        FOREIGN KEY(`releaseGroupId`) REFERENCES `catalog_release_group`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`releaseId`) REFERENCES `catalog_release`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_catalog_release_group_edition_releaseId` ON `catalog_release_group_edition` (`releaseId`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_musicbrainz_track` (
                        `trackMbid` TEXT NOT NULL,
                        `releaseId` TEXT NOT NULL,
                        `recordingId` TEXT NOT NULL,
                        `mediumNumber` INTEGER NOT NULL,
                        `trackNumber` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `durationMs` INTEGER,
                        PRIMARY KEY(`trackMbid`),
                        FOREIGN KEY(`releaseId`) REFERENCES `catalog_release`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`recordingId`) REFERENCES `catalog_recording`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_catalog_musicbrainz_track_releaseId` ON `catalog_musicbrainz_track` (`releaseId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_catalog_musicbrainz_track_recordingId` ON `catalog_musicbrainz_track` (`recordingId`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_cover_art_cache` (
                        `entityType` TEXT NOT NULL,
                        `mbid` TEXT NOT NULL,
                        `artworkUri` TEXT,
                        `fetchedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`entityType`, `mbid`)
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_release_track_source` (
                        `releaseId` TEXT NOT NULL,
                        `recordingId` TEXT NOT NULL,
                        `provider` TEXT NOT NULL,
                        PRIMARY KEY(`releaseId`, `recordingId`, `provider`),
                        FOREIGN KEY(`releaseId`, `recordingId`) REFERENCES `catalog_release_track`(`releaseId`, `recordingId`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_catalog_release_track_source_provider` ON `catalog_release_track_source` (`provider`)",
                )
                // Existing v4 edges do not record provenance. Conservatively
                // associate all claimed release providers; never erase an
                // edge without unambiguous source ownership after upgrade.
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO catalog_release_track_source(releaseId, recordingId, provider)
                    SELECT rt.releaseId, rt.recordingId, identity.provider
                    FROM catalog_release_track rt
                    JOIN catalog_external_identity identity
                      ON identity.entityId = rt.releaseId AND identity.entityType = 'release'
                    """.trimIndent(),
                )

            }
        }

        /** Edition and Recording credits are distinct facts; old rows stay unknown. */
        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `catalog_musicbrainz_track` ADD COLUMN `artistDisplay` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `catalog_musicbrainz_track` ADD COLUMN `recordingArtistDisplay` TEXT",
                )
            }
        }

        /** Additive MusicBrainz artist discography evidence; no legacy rows are changed. */
        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_musicbrainz_artist_group` (
                        `artistId` TEXT NOT NULL,
                        `releaseGroupId` TEXT NOT NULL,
                        PRIMARY KEY(`artistId`, `releaseGroupId`),
                        FOREIGN KEY(`artistId`) REFERENCES `catalog_artist`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`releaseGroupId`) REFERENCES `catalog_release_group`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_catalog_musicbrainz_artist_group_releaseGroupId` " +
                        "ON `catalog_musicbrainz_artist_group` (`releaseGroupId`)",
                )
            }
        }

        /** Additive official secondary-type evidence; preserving all prior group IDs. */
        internal val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `catalog_release_group` ADD COLUMN `secondaryTypes` TEXT")
            }
        }

        /** Verified thumb and hero links belong to the same CAA Front. */
        internal val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `catalog_cover_art_cache` ADD COLUMN `thumbnailUri` TEXT")
            }
        }

        /**
         * Existing artist→group links were collected under older unknown
         * publication policies. Keep the links, but do not present them as
         * verified discography until a fresh website-default browse.
         */
        internal val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `catalog_musicbrainz_artist_group` " +
                        "ADD COLUMN `publicationEvidence` TEXT"
                )
            }
        }

        /** Unknown historical recording cache stays unknown, not official. */
        internal val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `musicbrainz_recording_enrichment` " +
                    "ADD COLUMN `hasOfficialAudioRelease` INTEGER")
                db.execSQL("ALTER TABLE `musicbrainz_recording_enrichment` " +
                    "ADD COLUMN `isVideo` INTEGER")
            }
        }

        /** Optional OpenSubsonic tags never modify established Recording identities. */
        internal val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `catalog_media_asset_tags` (
                        `mediaAssetId` TEXT NOT NULL,
                        `genresJson` TEXT,
                        `moodsJson` TEXT,
                        PRIMARY KEY(`mediaAssetId`),
                        FOREIGN KEY(`mediaAssetId`) REFERENCES `catalog_media_asset`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
            }
        }

        /** New numeric metadata is additive and remains owned by one MediaAsset. */
        internal val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `catalog_media_asset_tags` ADD COLUMN `bpmsJson` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `catalog_media_asset_tags` ADD COLUMN `stylesJson` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `catalog_media_asset_tags` ADD COLUMN `localSourceFingerprint` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `catalog_media_asset_tags` ADD COLUMN `localParsedFingerprint` TEXT",
                )
            }
        }

        internal val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `catalog_media_asset_tags` ADD COLUMN `composersJson` TEXT")
            }
        }

        /** Integrates indexed MediaStore technical fields from UI branch without rewriting old tags. */
        internal val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `catalog_media_asset` ADD COLUMN `localGenre` TEXT")
                db.execSQL("ALTER TABLE `catalog_media_asset` ADD COLUMN `localBitrateBps` INTEGER")
            }
        }

        /** Additive fields: old local/remote assets stay readable until their next scan. */
        internal val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `catalog_media_asset` ADD COLUMN `audioContentType` TEXT")
                db.execSQL("ALTER TABLE `catalog_media_asset` ADD COLUMN `audioSuffix` TEXT")
                db.execSQL("ALTER TABLE `catalog_media_asset` ADD COLUMN `audioBitrateBps` INTEGER")
                db.execSQL("ALTER TABLE `catalog_media_asset` ADD COLUMN `audioBitDepth` INTEGER")
                db.execSQL("ALTER TABLE `catalog_media_asset` ADD COLUMN `audioSamplingRateHz` INTEGER")
            }
        }

        /** Editorial enrichment only: no canonical identities or tracks change. */
        internal val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `musicbrainz_release_enrichment` ADD COLUMN `isVideoOnlyMedia` INTEGER",
                )
                db.execSQL(
                    "ALTER TABLE `musicbrainz_release_enrichment` ADD COLUMN `isVideoOnlyContent` INTEGER",
                )
            }
        }

        /** Source-owned editorial cache, without rewriting canonical identities. */
        internal val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `catalog_ams_landing_cache` (
                        `storefront` TEXT NOT NULL,
                        `tag` TEXT NOT NULL,
                        `schemaVersion` INTEGER NOT NULL,
                        `fetchedAtMs` INTEGER NOT NULL,
                        `expiresAtMs` INTEGER NOT NULL,
                        `payload` TEXT NOT NULL,
                        PRIMARY KEY(`storefront`, `tag`)
                    )
                """.trimIndent())
            }
        }

        /** Old local files need a new bounded header probe, not fabricated IDs. */
        internal val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `catalog_local_recording_identity_evidence` (
                        `mediaAssetId` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `externalId` TEXT NOT NULL,
                        `sourceFingerprint` TEXT NOT NULL,
                        PRIMARY KEY(`mediaAssetId`, `kind`, `externalId`),
                        FOREIGN KEY(`mediaAssetId`) REFERENCES `catalog_media_asset`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_catalog_local_recording_identity_evidence_kind_externalId " +
                    "ON catalog_local_recording_identity_evidence (kind, externalId)")
                db.execSQL("UPDATE catalog_media_asset_tags SET localParsedFingerprint = NULL " +
                    "WHERE localSourceFingerprint IS NOT NULL")
            }
        }

        /** Bounded public AMS album facts; old canonical and local data is untouched. */
        internal val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS catalog_ams_smart_album (
                        storefront TEXT NOT NULL,
                        albumId TEXT NOT NULL,
                        seenAtMs INTEGER NOT NULL,
                        trackCount INTEGER NOT NULL,
                        payloadBytes INTEGER NOT NULL,
                        payload TEXT NOT NULL,
                        memberIds TEXT NOT NULL,
                        PRIMARY KEY(storefront, albumId)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_catalog_ams_smart_album_storefront_seenAtMs_albumId " +
                    "ON catalog_ams_smart_album (storefront, seenAtMs, albumId)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS catalog_ams_smart_genre (
                        storefront TEXT NOT NULL,
                        genreKey TEXT NOT NULL,
                        albumId TEXT NOT NULL,
                        PRIMARY KEY(storefront, genreKey, albumId),
                        FOREIGN KEY(storefront, albumId) REFERENCES catalog_ams_smart_album(storefront, albumId)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_catalog_ams_smart_genre_storefront_albumId " +
                    "ON catalog_ams_smart_genre (storefront, albumId)")
            }
        }

        @Volatile
        private var instance: CanonicalCatalogDatabase? = null

        fun get(context: Context): CanonicalCatalogDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    CanonicalCatalogDatabase::class.java,
                    "canonical-catalog.db",
                )
                    .addMigrations(
                        MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4,
                        MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20,
                    )
                    .build()
                    .also { instance = it }
            }
    }
}
