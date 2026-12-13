package com.music.aria.data.scrobbling

import android.content.Context
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import com.music.aria.data.DebugLog as Log
import com.music.aria.data.settings.AppSettings
import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.diagnostics.Diagnostics
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A durable write must finish before scheduling network work. WorkManager owns
 * delivery across process death and offline periods. The worker never stores
 * credentials, reads them from the current account settings at execution time.
 */
/** A persisted WorkManager request is valid only for the in-memory consent generation
 * that scheduled it. A process restart rehydrates pending work through recover().
 */
internal fun listenBrainzOutboxRevisionIsCurrent(workRevision: Long, currentRevision: Long): Boolean =
    workRevision >= 0L && workRevision == currentRevision

internal object ListenBrainzOutbox {
    private const val WORK_NAME = "listenbrainz-qualified-listens"
    private const val STORE_FILE = "listenbrainz-pending-v1.json"
    internal const val KEY_OUTBOX_REVISION = "outbox_revision"

    // File fsync/rename and WorkManager database operations must never run on
    // the playback callback thread. The process-scoped IO queue outlives the
    // MediaSessionService so a final listen can finish persisting on teardown.
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistenceMutex = Mutex()
    private val persistenceRevision = AtomicLong(0L)
    private val resetOperations = AtomicInteger(0)
    val currentRevision: Long get() = persistenceRevision.get()

    fun capture(
        token: String,
        occurrenceId: String,
        song: com.music.aria.data.model.Song,
        startMs: Long,
        endMs: Long,
        listenedMs: Long,
        durationMs: Long?,
        primaryArtistOnly: Boolean,
    ) = PendingListenBrainzListen(
        occurrenceId = occurrenceId,
        accountKey = accountKey(token),
        startMs = startMs,
        endMs = endMs,
        listenedMs = listenedMs,
        durationMs = durationMs?.takeIf { it > 0L }
            ?: listenBrainzDurationMsFromLabel(song.durationText),
        artist = if (primaryArtistOnly) song.artist.primaryArtist() else song.artist,
        title = song.title,
        album = song.albumName.orEmpty(),
    )

    fun store(context: Context): ListenBrainzOutboxStore =
        ListenBrainzOutboxStore(File(context.applicationContext.noBackupFilesDir, STORE_FILE))

    fun accountKey(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    /** Synchronous core retained for recovery/tests; playback uses enqueueAsync. */
    fun enqueue(context: Context, entry: PendingListenBrainzListen): Boolean =
        enqueueInternal(context,entry,null,persistenceRevision.get())

    private fun enqueueInternal(
        context: Context, entry: PendingListenBrainzListen, queueWaitMs: Long?,
        expectedRevision: Long,
    ): Boolean {
        val started = SystemClock.elapsedRealtimeNanos()
        val persistStarted = SystemClock.elapsedRealtimeNanos()
        val outcome = store(context).enqueueOutcome(entry)
        val persistMs = ((SystemClock.elapsedRealtimeNanos() - persistStarted) / 1_000_000L)
            .coerceAtLeast(0L)
        var scheduleMs = 0L
        val shouldSchedule = outcome == ListenBrainzOutboxStoreEnqueueResult.ENQUEUED ||
            outcome == ListenBrainzOutboxStoreEnqueueResult.ALREADY_PENDING
        var scheduleFailure: Exception? = null
        if (shouldSchedule) {
            val scheduleStarted = SystemClock.elapsedRealtimeNanos()
            try {
                schedule(context,expectedRevision)
            } catch (failure: Exception) {
                scheduleFailure = failure
            }
            scheduleMs = ((SystemClock.elapsedRealtimeNanos() - scheduleStarted) / 1_000_000L)
                .coerceAtLeast(0L)
        }
        val accepted = scheduleFailure == null && outcome in setOf(
            ListenBrainzOutboxStoreEnqueueResult.ENQUEUED,
            ListenBrainzOutboxStoreEnqueueResult.ALREADY_PENDING,
            ListenBrainzOutboxStoreEnqueueResult.ALREADY_ACKNOWLEDGED,
        )
        val attributes = linkedMapOf(
            "outcome" to (scheduleFailure?.let { "schedule_failed" }
                ?: outcome.name.lowercase(Locale.ROOT)),
            "count_persist_ms" to persistMs.toString(),
            "count_schedule_ms" to scheduleMs.toString(),
            "count_schedule_attempted" to shouldSchedule.toString(),
        )
        queueWaitMs?.let { attributes["count_queue_wait_ms"] = it.toString() }
        Diagnostics.event(
            category = DiagnosticCategory.PLAYER,
            name = "listenbrainz_outbox_enqueue",
            metadata = attributes,
            durationNanos = (SystemClock.elapsedRealtimeNanos() - started).coerceAtLeast(0L),
            error = scheduleFailure,
        )
        scheduleFailure?.let { throw it }
        return accepted
    }

    /**
     * Playback callbacks call this non-blocking entry point. Revocation revision
     * prevents a queued old-account write from racing a later forget operation.
     */
    fun enqueueAsync(
        context: Context, entry: PendingListenBrainzListen,
        expectedRevision: Long = persistenceRevision.get(),
        onComplete: (Boolean) -> Unit,
    ): Job {
        val revision = expectedRevision
        val resetAtSubmit = resetOperations.get() > 0
        val accountMatchesAtSubmit = AppSettings.listenBrainzToken.value.isNotBlank() &&
            accountKey(AppSettings.listenBrainzToken.value) == entry.accountKey
        val submittedAt = SystemClock.elapsedRealtimeNanos()
        return persistenceScope.launch {
            val queueWaitMs = ((SystemClock.elapsedRealtimeNanos() - submittedAt) / 1_000_000L)
                .coerceAtLeast(0L)
            var accepted = false
            try {
                persistenceMutex.withLock {
                    if (resetAtSubmit || !accountMatchesAtSubmit ||
                        !AppSettings.scrobblingAvailable || !AppSettings.listenBrainzEnabled.value ||
                        revision != persistenceRevision.get() || resetOperations.get() > 0 ||
                        AppSettings.listenBrainzToken.value.isBlank() ||
                        accountKey(AppSettings.listenBrainzToken.value) != entry.accountKey) {
                        Diagnostics.event(
                            category = DiagnosticCategory.PLAYER,
                            name = "listenbrainz_outbox_enqueue",
                            metadata = mapOf(
                                "outcome" to "revoked_before_persist",
                                "count_queue_wait_ms" to queueWaitMs.toString(),
                            ),
                        )
                    } else {
                        accepted = enqueueInternal(context,entry,queueWaitMs,revision)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Diagnostics.event(
                    category = DiagnosticCategory.PLAYER,
                    name = "listenbrainz_outbox_enqueue",
                    metadata = mapOf(
                        "outcome" to "persistence_failed",
                        "count_queue_wait_ms" to queueWaitMs.toString(),
                    ),
                    error = failure,
                )
            }
            onComplete(accepted)
        }
    }

    /** Reconcile persisted listens after an app/process restart. */
    fun recover(context: Context) = recover(context,persistenceRevision.get())

    private fun recover(context: Context, expectedRevision: Long) {
        if (!AppSettings.scrobblingAvailable || !AppSettings.listenBrainzEnabled.value) {
            store(context).clear()
            return
        }
        val token = AppSettings.listenBrainzToken.value
        if (token.isBlank()) {
            store(context).clear()
            return
        }
        val outbox = store(context)
        // A credential replaced outside the app's setter (e.g. a backup
        // restore) must never inherit another account's listening history.
        outbox.keepOnlyAccount(accountKey(token))
        if (expectedRevision == persistenceRevision.get() &&
            outbox.pending(accountKey(token)).isNotEmpty()) schedule(context,expectedRevision)
    }

    /** Reconcile persisted listens without blocking a settings callback. */
    fun recoverAsync(context: Context): Job {
        val revision = persistenceRevision.get()
        val resetAtSubmit = resetOperations.get() > 0
        return persistenceScope.launch {
            val started = SystemClock.elapsedRealtimeNanos()
            try {
                persistenceMutex.withLock {
                    if (!resetAtSubmit && resetOperations.get() == 0 &&
                        revision == persistenceRevision.get()) recover(context,revision)
                }
                Diagnostics.event(
                    category = DiagnosticCategory.PLAYER,
                    name = "listenbrainz_outbox_recover",
                    metadata = mapOf(
                        "outcome" to if (resetAtSubmit || resetOperations.get() > 0 ||
                            revision != persistenceRevision.get()) "superseded_by_revoke" else "complete",
                    ),
                    durationNanos = (SystemClock.elapsedRealtimeNanos() - started).coerceAtLeast(0L),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Diagnostics.event(
                    category = DiagnosticCategory.PLAYER,
                    name = "listenbrainz_outbox_recover",
                    metadata = mapOf("outcome" to "failed"),
                    durationNanos = (SystemClock.elapsedRealtimeNanos() - started).coerceAtLeast(0L),
                    error = failure,
                )
            }
        }
    }

    /** Disabling or changing accounts revokes consent to replay past listens. */
    fun forget(context: Context) {
        store(context).clear()
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
    }

    /** Revocation is ordered after in-flight writes and blocks new writes until clear completes. */
    fun forgetAsync(context: Context): Job {
        persistenceRevision.incrementAndGet()
        resetOperations.incrementAndGet()
        return persistenceScope.launch {
            val started = SystemClock.elapsedRealtimeNanos()
            try {
                persistenceMutex.withLock { forget(context) }
                Diagnostics.event(
                    category = DiagnosticCategory.PLAYER,
                    name = "listenbrainz_outbox_forget",
                    metadata = mapOf("outcome" to "complete"),
                    durationNanos = (SystemClock.elapsedRealtimeNanos() - started).coerceAtLeast(0L),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Diagnostics.event(
                    category = DiagnosticCategory.PLAYER,
                    name = "listenbrainz_outbox_forget",
                    metadata = mapOf("outcome" to "failed"),
                    durationNanos = (SystemClock.elapsedRealtimeNanos() - started).coerceAtLeast(0L),
                    error = failure,
                )
            } finally {
                resetOperations.decrementAndGet()
            }
        }
    }

    private fun schedule(context: Context, revision: Long) {
        if (revision != persistenceRevision.get()) return
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<ListenBrainzOutboxWorker>()
            .setInputData(androidx.work.workDataOf(KEY_OUTBOX_REVISION to revision))
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // APPEND_OR_REPLACE avoids the race where KEEP ignores a listen added
        // just as a currently running worker is finishing its drain loop.
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request,
        )
    }
}

/**
 * At-least-once transport with exactly-once *local* occurrence admission.
 * The remote API has no confirmed idempotency key: a connection failure after
 * remote acceptance can produce a duplicate on retry. Never claim exactly-once
 * server delivery.
 */
internal class ListenBrainzOutboxWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val started = SystemClock.elapsedRealtimeNanos()
        val revision = inputData.getLong(ListenBrainzOutbox.KEY_OUTBOX_REVISION, -1L)
        var outcome = "unknown"
        var processed = 0
        var rejected = 0
        var loggedError: Throwable? = null
        try {
            if (!listenBrainzOutboxRevisionIsCurrent(revision,ListenBrainzOutbox.currentRevision)) {
                outcome = "superseded_by_revoke"
                return Result.success()
            }
            if (!AppSettings.scrobblingAvailable || !AppSettings.listenBrainzEnabled.value) {
                outcome = "disabled_or_revoked"
                return Result.success()
            }
            val token = AppSettings.listenBrainzToken.value
            if (token.isBlank()) {
                outcome = "missing_token"
                return Result.success()
            }

            val accountKey = ListenBrainzOutbox.accountKey(token)
            val store = ListenBrainzOutbox.store(applicationContext)
            store.keepOnlyAccount(accountKey)
            repeat(32) {
                if (revision != ListenBrainzOutbox.currentRevision ||
                    !AppSettings.listenBrainzEnabled.value ||
                    AppSettings.listenBrainzToken.value != token
                ) {
                    outcome = "revoked_during_drain"
                    return Result.success()
                }

                val next = store.pending(accountKey).firstOrNull() ?: run {
                    outcome = "drained"
                    return Result.success()
                }
                val submission = ListenBrainzManager.submitPending(token, next)
                if (revision != ListenBrainzOutbox.currentRevision) {
                    outcome = "revoked_during_submit"
                    return Result.success()
                }
                when (submission) {
                    ListenBrainzSubmissionResult.ACCEPTED -> {
                        store.remove(next.occurrenceId, accountKey)
                        processed++
                    }
                    ListenBrainzSubmissionResult.RETRYABLE -> {
                        outcome = "retryable_transport"
                        return Result.retry()
                    }
                    // User revoked this provider while the worker was active.
                    // Keep local occurrences, but do not retry without consent.
                    ListenBrainzSubmissionResult.REVOKED -> {
                        outcome = "revoked_during_submit"
                        return Result.success()
                    }
                    // Keep data when credentials are temporarily invalid; resume
                    // after explicit reconfiguration rather than hammering 401.
                    ListenBrainzSubmissionResult.AUTH_ERROR -> {
                        outcome = "auth_error"
                        return Result.failure()
                    }
                    // Malformed metadata will never become valid by retrying.
                    ListenBrainzSubmissionResult.REJECTED -> {
                        rejected++
                        Log.w("ListenBrainzOutbox", "Discarding a rejected listen occurrence")
                        store.remove(next.occurrenceId, accountKey)
                    }
                }
            }
            val hasRemaining = store.pending(accountKey).isNotEmpty()
            outcome = if (hasRemaining) "batch_limit" else "drained"
            return if (hasRemaining) Result.retry() else Result.success()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            outcome = "cancelled"
            throw cancelled
        } catch (error: Exception) {
            outcome = "worker_error"
            loggedError = error
            Log.w("ListenBrainzOutbox", "Outbox drain failed; retaining pending listens")
            return Result.retry()
        } finally {
            Diagnostics.event(
                category = DiagnosticCategory.PLAYER,
                name = "listenbrainz_outbox_worker",
                metadata = mapOf(
                    "outcome" to outcome,
                    "count_processed" to processed.toString(),
                    "count_rejected" to rejected.toString(),
                ),
                durationNanos = (SystemClock.elapsedRealtimeNanos() - started).coerceAtLeast(0L),
                error = loggedError,
            )
        }
    }
}
