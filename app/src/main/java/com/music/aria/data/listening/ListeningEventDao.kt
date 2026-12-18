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

@Dao
internal interface ListeningEventDao {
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

    /** Exact ranker aggregate, unlike the reduced Smart Playlist projection. */
    @Query(
        """
        SELECT recordingId,
            SUM(CASE WHEN type = 'PLAYBACK_STARTED' THEN 1 ELSE 0 END) AS starts,
            SUM(CASE WHEN type = 'PLAYBACK_COMPLETED' THEN 1 ELSE 0 END) AS completions,
            SUM(CASE WHEN type = 'PLAYBACK_SKIPPED_EARLY' THEN 1 ELSE 0 END) AS earlySkips,
            SUM(CASE WHEN type = 'PLAYBACK_SKIPPED_LATE' THEN 1 ELSE 0 END) AS lateSkips,
            SUM(CASE WHEN type = 'PLAYBACK_INTERRUPTED' THEN 1 ELSE 0 END) AS interruptions,
            SUM(CASE WHEN listenedDurationMs IS NOT NULL THEN listenedDurationMs ELSE 0 END) AS totalListenedMs,
            MAX(occurredAtEpochMs) AS lastEventAtEpochMs
        FROM listening_event
        WHERE recordingId IN (:recordingIds)
        GROUP BY recordingId
        """,
    )
    suspend fun recommendationSummariesForIds(recordingIds: List<String>): List<RecordingBehaviorSummary>

    /** Exact ranker aggregate as of a decision cutoff, plus a flag for excluded future rows. */
    @Query(
        """
        SELECT recordingId,
            SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND type = 'PLAYBACK_STARTED' THEN 1 ELSE 0 END) AS starts,
            SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND type = 'PLAYBACK_COMPLETED' THEN 1 ELSE 0 END) AS completions,
            SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND type = 'PLAYBACK_SKIPPED_EARLY' THEN 1 ELSE 0 END) AS earlySkips,
            SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND type = 'PLAYBACK_SKIPPED_LATE' THEN 1 ELSE 0 END) AS lateSkips,
            SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND type = 'PLAYBACK_INTERRUPTED' THEN 1 ELSE 0 END) AS interruptions,
            SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND listenedDurationMs IS NOT NULL THEN listenedDurationMs ELSE 0 END) AS totalListenedMs,
            MAX(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs THEN occurredAtEpochMs ELSE NULL END) AS lastEventAtEpochMs,
            MAX(CASE WHEN occurredAtEpochMs > :cutoffEpochMs THEN 1 ELSE 0 END) AS futureEventsPresent
        FROM listening_event
        WHERE recordingId IN (:recordingIds)
        GROUP BY recordingId
        """,
    )
    suspend fun recommendationSummariesForIdsAtOrBefore(
        recordingIds: List<String>,
        cutoffEpochMs: Long,
    ): List<TemporalRecordingBehaviorSummaryRow>

    /** Two non-overlapping temporal windows; only observed terminal evidence before cutoff. */
    @Query("""
        SELECT recordingId,
            SUM(CASE WHEN occurredAtEpochMs >= :recentSince AND type = 'PLAYBACK_COMPLETED' THEN 1 ELSE 0 END) AS recentCompletions,
            SUM(CASE WHEN occurredAtEpochMs >= :recentSince AND type = 'PLAYBACK_SKIPPED_EARLY' THEN 1 ELSE 0 END) AS recentEarlySkips,
            SUM(CASE WHEN occurredAtEpochMs >= :recentSince AND type = 'PLAYBACK_SKIPPED_LATE' THEN 1 ELSE 0 END) AS recentLateSkips,
            SUM(CASE WHEN occurredAtEpochMs < :recentSince AND type = 'PLAYBACK_COMPLETED' THEN 1 ELSE 0 END) AS olderCompletions,
            SUM(CASE WHEN occurredAtEpochMs < :recentSince AND type = 'PLAYBACK_SKIPPED_EARLY' THEN 1 ELSE 0 END) AS olderEarlySkips,
            SUM(CASE WHEN occurredAtEpochMs < :recentSince AND type = 'PLAYBACK_SKIPPED_LATE' THEN 1 ELSE 0 END) AS olderLateSkips
        FROM listening_event
        WHERE recordingId IN (:recordingIds)
          AND occurredAtEpochMs >= :olderSince AND occurredAtEpochMs < :cutoff
          AND ((type = 'PLAYBACK_COMPLETED' AND listenedDurationMs > 0)
              OR type IN ('PLAYBACK_SKIPPED_EARLY', 'PLAYBACK_SKIPPED_LATE'))
        GROUP BY recordingId
    """)
    suspend fun temporalTasteEvidence(
        recordingIds: List<String>, olderSince: Long, recentSince: Long, cutoff: Long,
    ): List<TemporalTasteEvidenceRow>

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

    /** Applies the decision cutoff before LIMIT so future rows cannot crowd out valid history. */
    @Query(
        """
        SELECT * FROM listening_event
        WHERE recordingId = :recordingId
          AND occurredAtEpochMs <= :cutoffEpochMs
        ORDER BY occurredAtEpochMs DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun recentEventsForRecordingAtOrBefore(
        recordingId: String,
        cutoffEpochMs: Long,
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

    @Query(
        """
        SELECT
            :recordingId AS recordingId,
            COALESCE(SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND type = 'PLAYBACK_STARTED' THEN 1 ELSE 0 END), 0) AS starts,
            COALESCE(SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND type = 'PLAYBACK_COMPLETED' THEN 1 ELSE 0 END), 0) AS completions,
            COALESCE(SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND type = 'PLAYBACK_SKIPPED_EARLY' THEN 1 ELSE 0 END), 0) AS earlySkips,
            COALESCE(SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND type = 'PLAYBACK_SKIPPED_LATE' THEN 1 ELSE 0 END), 0) AS lateSkips,
            COALESCE(SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND type = 'PLAYBACK_INTERRUPTED' THEN 1 ELSE 0 END), 0) AS interruptions,
            COALESCE(SUM(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs AND listenedDurationMs IS NOT NULL THEN listenedDurationMs ELSE 0 END), 0) AS totalListenedMs,
            MAX(CASE WHEN occurredAtEpochMs <= :cutoffEpochMs THEN occurredAtEpochMs ELSE NULL END) AS lastEventAtEpochMs,
            COALESCE(MAX(CASE WHEN occurredAtEpochMs > :cutoffEpochMs THEN 1 ELSE 0 END), 0) AS futureEventsPresent
        FROM listening_event
        WHERE recordingId = :recordingId
        """,
    )
    suspend fun behaviorSummaryAtOrBefore(
        recordingId: String,
        cutoffEpochMs: Long,
    ): TemporalRecordingBehaviorSummaryRow
}
