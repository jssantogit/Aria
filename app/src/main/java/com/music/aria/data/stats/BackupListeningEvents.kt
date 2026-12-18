package com.music.aria.data.stats

import androidx.room.withTransaction
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.ListeningEventEntity
import com.music.aria.data.listening.ListeningEventType
import com.music.aria.data.listening.ListeningSessionEntity
import com.music.aria.data.listening.PlaybackEndCause
import com.music.aria.data.listening.SelectionIntent
import com.music.aria.data.listening.SelectionOrigin
import kotlinx.serialization.Serializable

private const val MAX_EVENT_COUNT = 100_000
private const val SESSION_PREFIX = "backup-session:"
private val identity = Regex("[A-Za-z0-9_.:-]{1,256}")

/** Canonical event evidence only: no media/route/URL, account/asset key, or recommendation metadata. */
@Serializable
internal data class PortableListeningEvent(
    val id: String,
    val sessionId: String,
    val sessionStarted: Long,
    val sessionLastActivity: Long,
    val recordingId: String,
    val occurredAt: Long,
    val type: ListeningEventType,
    val listenedDurationMs: Long?,
    val recordingDurationMs: Long?,
    val endCause: PlaybackEndCause?,
    val selectionIntent: SelectionIntent?,
    val selectionOrigin: SelectionOrigin?,
) {
    fun valid(component: BackupComponent): Boolean {
        val disjoint = when (type) {
            ListeningEventType.PLAYBACK_SKIPPED_EARLY, ListeningEventType.PLAYBACK_SKIPPED_LATE -> BackupComponent.SKIPS
            ListeningEventType.PLAYBACK_STARTED, ListeningEventType.PLAYBACK_COMPLETED ->
                BackupComponent.REPEATS.takeIf { selectionIntent == SelectionIntent.REPLAY }
            ListeningEventType.PLAYBACK_INTERRUPTED -> null
        }
        return disjoint == component && identity.matches(id) && identity.matches(sessionId)
            && identity.matches(recordingId) && sessionStarted >= 0L && occurredAt >= sessionStarted
            && sessionLastActivity >= occurredAt && (listenedDurationMs == null || listenedDurationMs >= 0L)
            && (recordingDurationMs == null || recordingDurationMs >= 0L)
    }
}

internal fun List<PortableListeningEvent>.validateListeningEvents(component: BackupComponent) {
    require(size <= MAX_EVENT_COUNT && all { it.valid(component) } && map { it.id }.toSet().size == size) {
        "Invalid or ambiguous listening events"
    }
}

internal object BackupListeningEvents {
    suspend fun snapshot(db: ListeningEventDatabase, component: BackupComponent): List<PortableListeningEvent> {
        val rows = db.listeningEventDao().portableEvents(component == BackupComponent.SKIPS, MAX_EVENT_COUNT + 1)
        require(rows.size <= MAX_EVENT_COUNT) { "Too many listening events to back up" }
        return rows.mapNotNull { row ->
            val type = ListeningEventType.entries.firstOrNull { it.name == row.type } ?: return@mapNotNull null
            PortableListeningEvent(row.id, row.sessionId.removePrefix(SESSION_PREFIX), row.sessionStarted,
                row.sessionLastActivity, row.recordingId, row.occurredAt, type,
                row.listenedDurationMs, row.recordingDurationMs,
                PlaybackEndCause.entries.firstOrNull { it.name == row.endCause },
                SelectionIntent.entries.firstOrNull { it.name == row.selectionIntent },
                SelectionOrigin.entries.firstOrNull { it.name == row.selectionOrigin },
            ).takeIf { it.valid(component) }
        }
    }

    suspend fun restore(db: ListeningEventDatabase, component: BackupComponent, events: List<PortableListeningEvent>) {
        events.validateListeningEvents(component)
        db.withTransaction {
            val dao = db.listeningEventDao()
            // Never merge a foreign active session into the device's live player state.
            // A closed synthetic session preserves grouping across the two components.
            val existing = hashSetOf<String>()
            for (chunk in events.chunked(400)) {
                existing += dao.existingEventIds(chunk.map { it.id })
            }
            val new = events.filterNot { it.id in existing }
            for ((sourceSessionId, group) in new.groupBy { it.sessionId }) {
                val key = SESSION_PREFIX + sourceSessionId
                val start = group.minOf { it.sessionStarted }
                val end = group.maxOf { it.sessionLastActivity }
                dao.restoreClosedSession(ListeningSessionEntity(key, start, end, end))
                dao.extendRestoredClosedSession(key, start, end)
                for (event in group) {
                    dao.insertEvent(ListeningEventEntity(event.id, key, event.recordingId, null, null,
                        event.occurredAt, event.type.name, event.listenedDurationMs, event.recordingDurationMs,
                        event.endCause?.name, event.selectionIntent?.name, event.selectionOrigin?.name, null))
                }
            }
        }
    }
}
