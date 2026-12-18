package com.music.aria.data.listening

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

internal data class RecordingRatingSnapshotRows(
    val current: RecordingRatingCurrentEntity?,
    val latestChange: RecordingRatingHistoryEntity?,
)

/** The display must distinguish an explicit clear from no first-party note. */
internal data class RecordingRatingPresentationRow(val recordingId: String, val ratingValue: Double?)

@Dao
internal interface RecordingRatingDao {
    @Query("SELECT * FROM recording_rating_current WHERE recordingId IN (:recordingIds)")
    suspend fun currentRatingsForIds(recordingIds: List<String>): List<RecordingRatingCurrentEntity>

    @Query("SELECT * FROM recording_rating_current WHERE recordingId = :recordingId")
    suspend fun current(recordingId: String): RecordingRatingCurrentEntity?

    @Query("SELECT * FROM recording_rating_current WHERE recordingId = :recordingId")
    fun observeCurrent(recordingId: String): Flow<RecordingRatingCurrentEntity?>

    @Query(
        """
        SELECT * FROM recording_rating_current
        ORDER BY ratedAtEpochMs DESC, recordingId ASC
        LIMIT :limit
        """,
    )
    suspend fun ratedRecordings(limit: Int): List<RecordingRatingCurrentEntity>

    /** Live list for the first-party My Ratings Library, not a playback event feed. */
    @Query("SELECT * FROM recording_rating_current ORDER BY ratedAtEpochMs DESC, recordingId ASC LIMIT :limit")
    fun observeRatedRecordings(limit: Int): Flow<List<RecordingRatingCurrentEntity>>

    /**
     * Explicit scores and explicit clears both outrank a prepared score.
     * Observe them in one query so a clear cannot briefly expose the fallback
     * between observing removal of the score and insertion of its tombstone.
     */
    @Query("""
        SELECT recordingId FROM recording_rating_current
        UNION
        SELECT h.recordingId FROM recording_rating_history AS h
        WHERE h.operation = 'CLEAR'
          AND NOT EXISTS (SELECT 1 FROM recording_rating_history AS newer
                          WHERE newer.recordingId = h.recordingId AND newer.sequence > h.sequence)
    """)
    fun observeExplicitRatingIds(): Flow<List<String>>

    @Query("""
        SELECT recordingId FROM recording_rating_current WHERE recordingId IN (:ids)
        UNION
        SELECT h.recordingId FROM recording_rating_history AS h
        WHERE h.recordingId IN (:ids) AND h.operation = 'CLEAR'
          AND NOT EXISTS (SELECT 1 FROM recording_rating_history AS newer
                          WHERE newer.recordingId = h.recordingId AND newer.sequence > h.sequence)
    """)
    suspend fun explicitRatingIdsFor(ids: List<String>): List<String>

    /** One atomic revision for native scores and latest clears; no per-row observers. */
    @Query("""
        SELECT recordingId, ratingValue FROM recording_rating_current
        UNION
        SELECT h.recordingId, CAST(NULL AS REAL) AS ratingValue FROM recording_rating_history AS h
        WHERE h.operation = 'CLEAR'
          AND NOT EXISTS (SELECT 1 FROM recording_rating_current AS existing_rating
                          WHERE existing_rating.recordingId = h.recordingId)
          AND NOT EXISTS (SELECT 1 FROM recording_rating_history AS newer
                          WHERE newer.recordingId = h.recordingId AND newer.sequence > h.sequence)
    """)
    fun observeRatingPresentation(): Flow<List<RecordingRatingPresentationRow>>

    @Query(
        """
        SELECT * FROM recording_rating_history
        WHERE recordingId = :recordingId
        ORDER BY sequence ASC
        """,
    )
    suspend fun history(recordingId: String): List<RecordingRatingHistoryEntity>

    @Query(
        """
        SELECT * FROM recording_rating_history
        WHERE recordingId = :recordingId
        ORDER BY sequence DESC
        LIMIT 1
        """,
    )
    suspend fun latestChange(recordingId: String): RecordingRatingHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCurrent(entity: RecordingRatingCurrentEntity)

    @Query("DELETE FROM recording_rating_current WHERE recordingId = :recordingId")
    suspend fun deleteCurrent(recordingId: String): Int

    @Query("DELETE FROM ams_rated_catalog_track WHERE ratingId = :recordingId")
    suspend fun deleteAmsRatedMetadata(recordingId: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertHistory(entity: RecordingRatingHistoryEntity): Long

    @Transaction
    suspend fun setRating(recordingId: String, value: Double, changedAtEpochMs: Long) {
        val previous = current(recordingId)
        insertHistory(
            RecordingRatingHistoryEntity(
                recordingId = recordingId,
                previousRatingValue = previous?.ratingValue,
                newRatingValue = value,
                changedAtEpochMs = changedAtEpochMs,
                operation = OPERATION_SET,
            ),
        )
        upsertCurrent(
            RecordingRatingCurrentEntity(
                recordingId = recordingId,
                ratingValue = value,
                ratedAtEpochMs = changedAtEpochMs,
            ),
        )
    }

    @Transaction
    suspend fun clearRating(recordingId: String, changedAtEpochMs: Long) {
        val previous = current(recordingId) ?: return
        insertHistory(
            RecordingRatingHistoryEntity(
                recordingId = recordingId,
                previousRatingValue = previous.ratingValue,
                newRatingValue = null,
                changedAtEpochMs = changedAtEpochMs,
                operation = OPERATION_CLEAR,
            ),
        )
        deleteCurrent(recordingId)
        deleteAmsRatedMetadata(recordingId)
    }

    @Transaction
    suspend fun snapshot(recordingId: String): RecordingRatingSnapshotRows =
        RecordingRatingSnapshotRows(
            current = current(recordingId),
            latestChange = latestChange(recordingId),
        )

    companion object {
        const val OPERATION_SET = "SET"
        const val OPERATION_CLEAR = "CLEAR"
    }
}
