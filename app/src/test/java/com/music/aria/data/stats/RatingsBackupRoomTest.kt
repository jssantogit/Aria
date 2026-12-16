package com.music.aria.data.stats

import android.app.Application
import androidx.room.Room
import com.music.aria.data.catalog.RatingBackupLocalRow
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.RoomRecordingRatingStore
import com.music.aria.ui.screens.MY_RATINGS_VISIBLE_LIMIT
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RatingsBackupRoomTest {
    @Test fun importWritesCanonicalRatingsAndHistoryAndIsIdempotent() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ListeningEventDatabase::class.java).build()
        try {
            val path = "Music/Artist/Album/01 Song.mp3"
            val index = RatingsBackupFormat.LocalIndex(listOf(RatingBackupLocalRow("r", "/sdcard/$path", "a", "Album")))
            val data = ParsedRatings(listOf(
                PortableRating("RECORDING", 4.5, paths = listOf(path)),
                PortableRating("ALBUM", 3.0, paths = listOf(path), albumTitle = "Album"),
                PortableRating("RECORDING", 5.0, paths = listOf("Music/missing.mp3")),
            ))
            assertEquals(RatingsBackup.Summary(2, 0, 0, 1), RatingsBackup.apply(db, data, index, 100L))
            assertEquals(4.5, db.recordingRatingDao().current("r")!!.ratingValue, 0.0)
            assertEquals(3.0, db.canonicalEntityRatingDao().current("ALBUM", "a")!!.ratingValue, 0.0)
            assertEquals(1, db.recordingRatingDao().history("r").size)
            assertEquals(RatingsBackup.Summary(0, 2, 0, 1), RatingsBackup.apply(db, data, index, 200L))
            assertEquals(1, db.recordingRatingDao().history("r").size)
            val exported = RatingsBackup.snapshot(db, index)
            assertEquals(listOf(4.5, 3.0), exported.map { it.value })
            assertEquals(exported, RatingsBackupFormat.decode(RatingsBackupFormat.encode(exported)).ratings)
            db.recordingRatingDao().clearRating("r", 300L)
            assertEquals(RatingsBackup.Summary(0, 1, 1, 1), RatingsBackup.apply(db, data, index, 400L))
            assertNull(db.recordingRatingDao().current("r"))
        } finally {
            db.close()
        }
    }

    @Test fun localIdentityRefreshRespectsPermissionAndSingleFlightNotProviderToggle() {
        assertEquals(true, shouldRefreshLocalRatingIndex(hasStoragePermission = true, indexComplete = false))
        assertEquals(false, shouldRefreshLocalRatingIndex(hasStoragePermission = false, indexComplete = false))
        assertEquals(false, shouldRefreshLocalRatingIndex(hasStoragePermission = true, indexComplete = true))
    }

    @Test fun unresolvedImportCanBeRetriedAfterLocalIndexBecomesAvailable() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ListeningEventDatabase::class.java).build()
        try {
            val path = "Music/Artist/Album/song.mp3"
            val ratings = ParsedRatings(listOf(PortableRating("RECORDING", 4.5, paths = listOf(path))))
            val noLocalProviderIndex = RatingsBackupFormat.LocalIndex(emptyList())
            assertEquals(RatingsBackup.Summary(0, 0, 0, 1),
                RatingsBackup.apply(db, ratings, noLocalProviderIndex, 100L))
            assertNull(db.recordingRatingDao().current("recording"))
            val populatedIndex = RatingsBackupFormat.LocalIndex(
                listOf(RatingBackupLocalRow("recording", path, null, null)),
            )
            assertEquals(RatingsBackup.Summary(1, 0, 0, 0),
                RatingsBackup.apply(db, ratings, populatedIndex, 200L))
            assertEquals(RatingsBackup.Summary(0, 1, 0, 0),
                RatingsBackup.apply(db, ratings, populatedIndex, 300L))
            assertEquals(1, db.recordingRatingDao().history("recording").size)
        } finally {
            db.close()
        }
    }

    @Test fun importedLibraryLargerThanLegacyVisibleLimitIsNotTruncated() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ListeningEventDatabase::class.java).build()
        try {
            val rows = (1..556).map { RatingBackupLocalRow("recording-$it", "Music/song-$it.mp3", null, null) }
            val index = RatingsBackupFormat.LocalIndex(rows)
            val ratings = rows.map { PortableRating("RECORDING", 4.5, paths = listOf(it.path)) }
            assertEquals(556, RatingsBackup.apply(db, ParsedRatings(ratings), index).imported)
            val visible = RoomRecordingRatingStore(db.recordingRatingDao())
                .observeRatedRecordings(MY_RATINGS_VISIBLE_LIMIT).first()
            assertEquals(556, visible.items.size)
            assertEquals(false, visible.hasMore)
        } finally {
            db.close()
        }
    }

    @Test fun conflictingSourcesAndExistingRatingArePreserved() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ListeningEventDatabase::class.java).build()
        try {
            val path = "Music/01.mp3"
            val index = RatingsBackupFormat.LocalIndex(listOf(RatingBackupLocalRow("r", path, null, null)))
            val data = PortableRating("RECORDING", 5.0, paths = listOf(path))
            assertEquals(RatingsBackup.Summary(0, 0, 2, 0), RatingsBackup.apply(db,
                ParsedRatings(listOf(data, data.copy(value = 2.0))), index))
            assertNull(db.recordingRatingDao().current("r"))
            db.recordingRatingDao().setRating("r", 3.0, 10L)
            assertEquals(RatingsBackup.Summary(0, 0, 1, 0), RatingsBackup.apply(db, ParsedRatings(listOf(data)), index))
            assertEquals(3.0, db.recordingRatingDao().current("r")!!.ratingValue, 0.0)
        } finally {
            db.close()
        }
    }
}
