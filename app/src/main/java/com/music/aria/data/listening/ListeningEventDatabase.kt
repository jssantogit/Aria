package com.music.aria.data.listening

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ListeningSessionEntity::class,
        ListeningEventEntity::class,
        RecordingRatingCurrentEntity::class,
        RecordingRatingHistoryEntity::class,
        CanonicalEntityRatingEntity::class,
        PreparedCatalogRating::class,
        PreparedCatalogRelease::class,
        PreparedCatalogRatingReceipt::class,
        AmsRatedCatalogTrack::class,
    ],
    version = 7,
    exportSchema = false,
)
internal abstract class ListeningEventDatabase : RoomDatabase() {
    abstract fun listeningEventDao(): ListeningEventDao
    abstract fun recordingRatingDao(): RecordingRatingDao
    abstract fun canonicalEntityRatingDao(): CanonicalEntityRatingDao
    abstract fun preparedCatalogRatingDao(): PreparedCatalogRatingDao
    abstract fun preparedCatalogReleaseDao(): PreparedCatalogReleaseDao
    abstract fun amsRatedCatalogTrackDao(): AmsRatedCatalogTrackDao

    internal companion object {
        const val DATABASE_NAME = "listening-events.db"

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE listening_session ADD COLUMN lastActivityAtEpochMs INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    """
                    UPDATE listening_session
                    SET lastActivityAtEpochMs = COALESCE(
                        (SELECT MAX(occurredAtEpochMs)
                         FROM listening_event
                         WHERE listening_event.sessionId = listening_session.id),
                        startedAtEpochMs
                    )
                    """.trimIndent(),
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS recording_rating_current (
                        recordingId TEXT NOT NULL,
                        ratingValue REAL NOT NULL,
                        ratedAtEpochMs INTEGER NOT NULL,
                        PRIMARY KEY(recordingId)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS recording_rating_history (
                        sequence INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        recordingId TEXT NOT NULL,
                        previousRatingValue REAL,
                        newRatingValue REAL,
                        changedAtEpochMs INTEGER NOT NULL,
                        operation TEXT NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_recording_rating_history_recordingId ON recording_rating_history(recordingId)",
                )
            }
        }

        /** Artist and Release ratings retain their own exact catalog identity. */
        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS canonical_entity_rating (
                        entityType TEXT NOT NULL,
                        entityId TEXT NOT NULL,
                        ratingValue REAL NOT NULL,
                        ratedAtEpochMs INTEGER NOT NULL,
                        PRIMARY KEY(entityType, entityId)
                    )
                    """.trimIndent(),
                )
            }
        }

        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS prepared_catalog_rating (
                        matchKey TEXT NOT NULL,
                        pathKey TEXT NOT NULL,
                        trackNumber INTEGER NOT NULL,
                        discNumber INTEGER,
                        ratingValue REAL NOT NULL,
                        PRIMARY KEY(matchKey, pathKey)
                    )
                    """.trimIndent(),
                )
            }
        }

        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS prepared_catalog_release (
                        folderKey TEXT NOT NULL PRIMARY KEY,
                        lookupKey TEXT NOT NULL,
                        orderedPathKeys TEXT NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_prepared_catalog_release_lookupKey ON prepared_catalog_release(lookupKey)")
            }
        }

        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS prepared_catalog_rating_receipt (
                        matchKey TEXT NOT NULL,
                        pathKey TEXT NOT NULL,
                        PRIMARY KEY(matchKey, pathKey)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS ams_rated_catalog_track (
                        sourceId TEXT NOT NULL PRIMARY KEY,
                        ratingId TEXT NOT NULL,
                        storefront TEXT NOT NULL,
                        albumId TEXT NOT NULL,
                        title TEXT NOT NULL,
                        artist TEXT NOT NULL,
                        albumTitle TEXT NOT NULL,
                        albumArtist TEXT,
                        date TEXT,
                        durationMs INTEGER,
                        trackNumber INTEGER NOT NULL,
                        discNumber INTEGER NOT NULL,
                        isrc TEXT,
                        genres TEXT NOT NULL,
                        hasPreview INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_ams_rated_catalog_track_storefront ON ams_rated_catalog_track(storefront)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_ams_rated_catalog_track_ratingId ON ams_rated_catalog_track(ratingId)")
            }
        }

        @Volatile
        private var instance: ListeningEventDatabase? = null

        fun get(context: Context): ListeningEventDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ListeningEventDatabase::class.java,
                    DATABASE_NAME,
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                    .build()
                    .also { instance = it }
            }
    }
}
