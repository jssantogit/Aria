package com.music.aria.data.listening

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** Explicit last-30-days starts, not an inferred world-wide popularity chart. */
internal data class RecentPopularRecordingRow(
    val recordingId: String,
    val starts: Long,
)

/** Explicit export projection omitting account, asset, and recommendation attributes. */
internal data class PortableListeningRow(
    val id: String,
    val sessionId: String,
    val sessionStarted: Long,
    val sessionLastActivity: Long,
    val recordingId: String,
    val occurredAt: Long,
    val type: String,
    val listenedDurationMs: Long?,
    val recordingDurationMs: Long?,
    val endCause: String?,
    val selectionIntent: String?,
    val selectionOrigin: String?,
)

@Dao
internal interface ListeningEventDao {
    @Query(
        """
        SELECT event.id, event.sessionId, session.startedAtEpochMs AS sessionStarted,
            MAX(session.lastActivityAtEpochMs, event.occurredAtEpochMs) AS sessionLastActivity,
            event.recordingId, event.occurredAtEpochMs AS occurredAt, event.type,
            event.listenedDurationMs, event.recordingDurationMs, event.endCause,
            event.selectionIntent, event.selectionOrigin
        FROM listening_event AS event JOIN listening_session AS session ON session.id = event.sessionId
        WHERE (:skips = 1 AND event.type IN ('PLAYBACK_SKIPPED_EARLY', 'PLAYBACK_SKIPPED_LATE'))
           OR (:skips = 0 AND event.selectionIntent = 'REPLAY' AND event.type IN ('PLAYBACK_STARTED', 'PLAYBACK_COMPLETED'))
        ORDER BY event.occurredAtEpochMs, event.id LIMIT :limit
        """,
    )
    suspend fun portableEvents(skips: Boolean, limit: Int): List<PortableListeningRow>

    @Query("SELECT id FROM listening_event WHERE id IN (:ids)")
    suspend fun existingEventIds(ids: List<String>): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreClosedSession(session: ListeningSessionEntity): Long

    @Query(
        """
        UPDATE listening_session SET startedAtEpochMs = MIN(startedAtEpochMs, :start),
            lastActivityAtEpochMs = MAX(lastActivityAtEpochMs, :end),
            endedAtEpochMs = MAX(endedAtEpochMs, :end)
        WHERE id = :id AND endedAtEpochMs IS NOT NULL
        """,
    )
    suspend fun extendRestoredClosedSession(id: String, start: Long, end: Long)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSession(session: ListeningSessionEntity)

    @Query(
        """
        UPDATE listening_session
        SET lastActivityAtEpochMs = :lastActivityAtEpochMs
        WHERE id = :sessionId AND endedAtEpochMs IS NULL
        """,
    )
    suspend fun touchSession(sessionId: String, lastActivityAtEpochMs: Long): Int

    @Query(
        """
        UPDATE listening_session
        SET lastActivityAtEpochMs = :endedAtEpochMs,
            endedAtEpochMs = :endedAtEpochMs
        WHERE id = :sessionId AND endedAtEpochMs IS NULL
        """,
    )
    suspend fun endSession(sessionId: String, endedAtEpochMs: Long): Int

    @Query(
        """
        SELECT recordingId, COUNT(*) AS starts
        FROM listening_event
        WHERE occurredAtEpochMs >= :sinceEpochMs AND type = 'PLAYBACK_STARTED'
        GROUP BY recordingId
        HAVING COUNT(*) >= 2
        ORDER BY starts DESC, recordingId
        LIMIT :limit
        """,
    )
    suspend fun recentPopularRecordings(
        sinceEpochMs: Long,
        limit: Int,
    ): List<RecentPopularRecordingRow>

    @Query(
        """
        SELECT
            recordingId AS recordingId,
            SUM(CASE WHEN type = 'PLAYBACK_COMPLETED' THEN 1 ELSE 0 END) AS completions,
            SUM(CASE WHEN type = 'PLAYBACK_SKIPPED_EARLY' THEN 1 ELSE 0 END) AS earlySkips,
            SUM(CASE WHEN type = 'PLAYBACK_SKIPPED_LATE' THEN 1 ELSE 0 END) AS lateSkips,
            MAX(CASE WHEN type IN ('PLAYBACK_SKIPPED_EARLY', 'PLAYBACK_SKIPPED_LATE')
                     THEN occurredAtEpochMs ELSE NULL END) AS lastSkippedAtEpochMs,
            MAX(CASE WHEN type = 'PLAYBACK_COMPLETED' AND listenedDurationMs > 0
                     THEN occurredAtEpochMs ELSE NULL END) AS lastAudibleAtEpochMs
        FROM listening_event
        WHERE recordingId IN (:recordingIds)
        GROUP BY recordingId
        """,
    )
    suspend fun smartPlaylistBehaviorForIds(
        recordingIds: List<String>,
    ): List<SmartPlaylistBehaviorEvidenceRow>

    @Query("SELECT * FROM listening_session WHERE id = :sessionId")
    suspend fun session(sessionId: String): ListeningSessionEntity?

    @Query(
        """
        SELECT * FROM listening_session
        WHERE endedAtEpochMs IS NULL
        ORDER BY startedAtEpochMs DESC
        LIMIT 1
        """,
    )
    suspend fun activeSession(): ListeningSessionEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEvent(event: ListeningEventEntity)

    @Query(
        """
        SELECT * FROM listening_event
        WHERE sessionId = :sessionId
        ORDER BY occurredAtEpochMs ASC, id ASC
        """,
    )
    suspend fun eventsForSession(sessionId: String): List<ListeningEventEntity>

    @Query(
        """
        SELECT * FROM listening_event
        WHERE recordingId = :recordingId
        ORDER BY occurredAtEpochMs DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun recentEventsForRecording(
        recordingId: String,
        limit: Int,
    ): List<ListeningEventEntity>

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN type = 'PLAYBACK_STARTED' THEN 1 ELSE 0 END), 0) AS starts,
            COALESCE(SUM(CASE WHEN type = 'PLAYBACK_COMPLETED' THEN 1 ELSE 0 END), 0) AS completions,
            COALESCE(SUM(CASE WHEN type = 'PLAYBACK_SKIPPED_EARLY' THEN 1 ELSE 0 END), 0) AS earlySkips,
            COALESCE(SUM(CASE WHEN type = 'PLAYBACK_SKIPPED_LATE' THEN 1 ELSE 0 END), 0) AS lateSkips,
            COALESCE(SUM(CASE WHEN type = 'PLAYBACK_INTERRUPTED' THEN 1 ELSE 0 END), 0) AS interruptions,
            COALESCE(SUM(CASE WHEN listenedDurationMs IS NOT NULL THEN listenedDurationMs ELSE 0 END), 0) AS totalListenedMs,
            MAX(occurredAtEpochMs) AS lastEventAtEpochMs
        FROM listening_event
        WHERE recordingId = :recordingId
        """,
    )
    suspend fun behaviorSummary(recordingId: String): RecordingBehaviorSummaryRow
}
