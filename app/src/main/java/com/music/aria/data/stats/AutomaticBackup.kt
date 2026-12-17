package com.music.aria.data.stats

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Device-local scheduling and SAF destination are deliberately outside AppSettings backups. */
internal object AutomaticBackup {
    private const val FILE = "automatic_backup_v1"
    private const val WORK = "aria-automatic-backup"
    private const val GENERATION = "generation"
    private const val DIRECTORY = "directory"
    private const val HOURS = "hours"
    private const val CHOSEN_HOURS = "chosen_hours"
    private const val SUCCESS = "last_success"
    private const val FAILURE = "last_failed"
    private const val GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val configLock = Mutex()
    val frequencies get() = AutomaticBackupSchedule.frequencies

    data class State(
        val directory: Uri?,
        val hours: Int,
        val frequency: Int,
        val generation: String,
        val lastSuccess: Long,
        val failed: Boolean,
        val grantValid: Boolean,
    ) {
        val enabled: Boolean get() = AutomaticBackupSchedule.activeHours(hours > 0, grantValid, frequency) > 0
    }

    fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun state(context: Context): State {
        val prefs = preferences(context)
        val directory = prefs.getString(DIRECTORY, null)?.let(Uri::parse)
        val hours = prefs.getInt(HOURS, 0).takeIf { it in frequencies } ?: 0
        val frequency = AutomaticBackupSchedule.frequency(hours, prefs.getInt(CHOSEN_HOURS, 0))
        val grantValid = hasTreeGrant(context, directory)
        return State(directory, hours, frequency, prefs.getString(GENERATION, "").orEmpty(),
            prefs.getLong(SUCCESS, 0L), prefs.getBoolean(FAILURE, false), grantValid)
    }

    suspend fun selectDirectory(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        configLock.withLock {
            try {
                require(uri.scheme == "content" && android.provider.DocumentsContract.isTreeUri(uri))
                context.contentResolver.takePersistableUriPermission(uri, GRANTS)
                val previous = state(context)
                require(hasTreeGrant(context, uri))
                configure(context, uri, previous.hours > 0, previous.frequency)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
    }

    suspend fun setEnabled(context: Context, enabled: Boolean): Boolean = update(context) {
        if (enabled) require(it.grantValid)
        configure(context, it.directory, enabled, it.frequency)
    }

    suspend fun setFrequency(context: Context, hours: Int): Boolean = update(context) {
        require(hours in frequencies && it.enabled)
        configure(context, it.directory, enabled = true, preferredHours = hours)
    }

    private suspend fun update(context: Context, change: (State) -> Unit): Boolean = withContext(Dispatchers.IO) {
        configLock.withLock {
            try {
                change(state(context))
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun hasTreeGrant(context: Context, directory: Uri?): Boolean =
        directory != null && directory.scheme == "content" && android.provider.DocumentsContract.isTreeUri(directory) &&
            context.contentResolver.persistedUriPermissions.any {
                it.uri == directory && it.isReadPermission && it.isWritePermission
            }

    private fun configure(context: Context, directory: Uri?, enabled: Boolean, preferredHours: Int) {
        val hours = AutomaticBackupSchedule.activeHours(enabled, hasTreeGrant(context, directory), preferredHours)
        require(!enabled || hours > 0)
        val prefs = preferences(context)
        val old = state(context)
        val generation = UUID.randomUUID().toString()
        // Revoke authorization for any in-flight old worker before changing its schedule.
        check(prefs.edit().putString(DIRECTORY, directory?.toString()).putInt(HOURS, hours)
            .putInt(CHOSEN_HOURS, preferredHours).putString(GENERATION, generation).putBoolean(FAILURE, false).commit())
        try {
            val wm = WorkManager.getInstance(context.applicationContext)
            val operation = if (hours == 0) wm.cancelUniqueWork(WORK)
            else wm.enqueueUniquePeriodicWork(
                WORK, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<AutomaticBackupWorker>(hours.toLong(), TimeUnit.HOURS)
                    .setInitialDelay(hours.toLong(), TimeUnit.HOURS)
                    .setInputData(Data.Builder().putString(GENERATION, generation).build()).build(),
            )
            operation.result.get()
        } catch (failure: Exception) {
            // The failed schedule is not advertised as enabled. Old work is unauthorized.
            prefs.edit().putString(DIRECTORY, old.directory?.toString()).putInt(HOURS, 0)
                .putInt(CHOSEN_HOURS, old.frequency).putString(GENERATION, UUID.randomUUID().toString()).putBoolean(FAILURE, true).commit()
            throw failure
        }
    }

    internal fun authorized(context: Context, generation: String): State? =
        state(context).takeIf { it.generation == generation && it.enabled }

    internal suspend fun finish(context: Context, generation: String, success: Boolean) {
        configLock.withLock {
            val current = state(context)
            if (current.generation != generation) return@withLock
            preferences(context).edit().apply {
                putBoolean(FAILURE, !success)
                if (success) putLong(SUCCESS, System.currentTimeMillis())
            }.commit()
        }
    }

    internal fun generation(params: Data): String = params.getString(GENERATION).orEmpty()
}

class AutomaticBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val generation = AutomaticBackup.generation(inputData)
        val configured = AutomaticBackup.authorized(applicationContext, generation)
        if (configured == null) {
            AutomaticBackup.finish(applicationContext, generation, false)
            return Result.success()
        }
        val directory = requireNotNull(configured.directory)
        val result = BackupCenter.createAutomatic(applicationContext, directory) {
            AutomaticBackup.authorized(applicationContext, generation) != null
        }
        AutomaticBackup.finish(applicationContext, generation, result.isSuccess)
        return if (result.isSuccess) Result.success() else Result.failure()
    }
}
