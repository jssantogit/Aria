package com.music.aria.data.scrobbling

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * A playback occurrence, not a track identity. No access token or user identifier
 * is persisted. All metadata is kept in an app-private, no-backup directory.
 */
@Serializable
internal data class PendingListenBrainzListen(
    val occurrenceId: String,
    val accountKey: String,
    val startMs: Long,
    val endMs: Long,
    val listenedMs: Long,
    val durationMs: Long,
    val artist: String,
    val title: String,
    val album: String,
) {
    fun isQualified(): Boolean =
        occurrenceId.isNotBlank() && accountKey.isNotBlank() &&
            startMs / 1_000 >= 1_033_430_400L && endMs > startMs &&
            title.isNotBlank() && artist.isNotBlank() &&
            title.length <= 1_024 && artist.length <= 1_024 && album.length <= 1_024 &&
            listenBrainzQualifiesAsListen(listenedMs, durationMs)
}

/**
 * Crash-safe outbox. A successful atomic replace means the record survives a
 * normal process death; a failed write never pretends that a listen was saved.
 *
 * Every operation uses one process-wide lock even when a worker reopens the
 * file while the media service is writing it. No destructive recovery on JSON
 * decode errors: preserve the original file for explicit diagnosis.
 */
internal enum class ListenBrainzOutboxStoreEnqueueResult {
    ENQUEUED, ALREADY_PENDING, ALREADY_ACKNOWLEDGED, FULL, INVALID,
}

internal class ListenBrainzOutboxStore(private val file: File) {
    @Serializable
    private data class AcknowledgedOccurrence(
        val occurrenceId: String,
        val accountKey: String,
    )

    // Backward-compatible v1 extension: older outbox files simply have no
    // acknowledgements. Retaining bounded receipts prevents a late duplicate
    // callback from replaying an already accepted occurrence after restart.
    @Serializable
    private data class Envelope(
        val version: Int = 1,
        val listens: List<PendingListenBrainzListen> = emptyList(),
        val acknowledged: List<AcknowledgedOccurrence> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Rich result avoids re-reading and re-decoding the outbox for duplicates. */
    fun enqueueOutcome(entry: PendingListenBrainzListen): ListenBrainzOutboxStoreEnqueueResult =
        synchronized(fileLock) {
            if (!entry.isQualified()) return@synchronized ListenBrainzOutboxStoreEnqueueResult.INVALID
            val current = load()
            if (current.listens.any { it.occurrenceId == entry.occurrenceId &&
                    it.accountKey == entry.accountKey })
                return@synchronized ListenBrainzOutboxStoreEnqueueResult.ALREADY_PENDING
            if (current.acknowledged.any { it.occurrenceId == entry.occurrenceId &&
                    it.accountKey == entry.accountKey })
                return@synchronized ListenBrainzOutboxStoreEnqueueResult.ALREADY_ACKNOWLEDGED
            if (current.listens.size >= MAX_PENDING)
                return@synchronized ListenBrainzOutboxStoreEnqueueResult.FULL
            write(current.copy(listens = current.listens + entry))
            ListenBrainzOutboxStoreEnqueueResult.ENQUEUED
        }

    /** Compatibility boolean: true only when a new occurrence was written. */
    fun enqueue(entry: PendingListenBrainzListen): Boolean =
        enqueueOutcome(entry) == ListenBrainzOutboxStoreEnqueueResult.ENQUEUED

    fun pending(accountKey: String): List<PendingListenBrainzListen> = synchronized(fileLock) {
        load().listens.filter { it.accountKey == accountKey }
    }

    /** A persisted receipt means a late callback is already handled, not lost. */
    fun isAcknowledged(occurrenceId: String, accountKey: String): Boolean =
        synchronized(fileLock) {
            load().acknowledged.any {
                it.occurrenceId == occurrenceId && it.accountKey == accountKey
            }
        }

    fun remove(occurrenceId: String, accountKey: String): Boolean = synchronized(fileLock) {
        val current = load()
        val remaining = current.listens.filterNot {
            it.occurrenceId == occurrenceId && it.accountKey == accountKey
        }
        if (remaining.size == current.listens.size) return@synchronized false
        val receipt = AcknowledgedOccurrence(occurrenceId, accountKey)
        write(current.copy(
            listens = remaining,
            acknowledged = (current.acknowledged.filterNot { it == receipt } + receipt)
                .takeLast(MAX_ACKNOWLEDGED),
        ))
        true
    }

    /** Privacy: do not silently replay an old account's listens using a new token. */
    fun keepOnlyAccount(accountKey: String) = synchronized(fileLock) {
        val current = load()
        val kept = current.listens.filter { it.accountKey == accountKey }
        val receipts = current.acknowledged.filter { it.accountKey == accountKey }
        if (current.listens.size != kept.size ||
            current.acknowledged.size != receipts.size
        ) write(current.copy(listens = kept, acknowledged = receipts))
    }

    fun clear() = synchronized(fileLock) {
        write(Envelope())
    }

    private fun load(): Envelope {
        if (!file.exists()) return Envelope()
        val state = json.decodeFromString<Envelope>(file.readText(Charsets.UTF_8))
        require(state.version == 1) { "Unsupported ListenBrainz outbox version" }
        return state
    }

    private fun write(state: Envelope) {
        val folder = file.parentFile ?: error("ListenBrainz outbox requires a private directory")
        check(folder.isDirectory || folder.mkdirs()) { "Failed to create ListenBrainz outbox directory" }
        val temp = File(folder, file.name + ".new")
        val content = json.encodeToString(state).toByteArray(Charsets.UTF_8)
        // MAX_PENDING and the per-field limits cap this file to a modest size.
        FileOutputStream(temp).use { out ->
            out.write(content)
            out.fd.sync()
        }
        // Internal app storage supports atomic rename. If it does not, fail
        // closed rather than risking a truncated original during replacement.
        Files.move(
            temp.toPath(),
            file.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    private companion object {
        const val MAX_PENDING = 512
        const val MAX_ACKNOWLEDGED = 1_024
        val fileLock = Any()
    }
}
