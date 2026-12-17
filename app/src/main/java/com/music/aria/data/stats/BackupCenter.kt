package com.music.aria.data.stats

import android.content.Context
import android.net.Uri
import com.music.aria.BuildConfig
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.settings.SearchHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import com.music.aria.diagnostics.Diagnostics
import com.music.aria.diagnostics.DiagnosticCategory

/** Components are explicit: absent is never interpreted as an empty restore. */
internal enum class BackupComponent(val bit: Int) {
    SETTINGS(1), REPLAY(2), RATINGS(4);

    companion object {
        val all = entries.toSet()
        val allMask = entries.fold(0) { mask, item -> mask or item.bit }
        fun selection(mask: Int) = entries.filterTo(linkedSetOf()) { mask and it.bit != 0 }
    }
}

@Serializable
internal data class ModularBackupFile(
    val app: String = "aria",
    val kind: String = "backup",
    val version: Int = 2,
    val versionName: String = "",
    val exportedAt: String = "",
    val settings: Map<String, Backup.PrefValue>? = null,
    val listening: List<StoredBucket>? = null,
    val ratings: List<PortableRating>? = null,
)

internal data class PreparedBackup(
    val source: BackupSource,
    val settings: Map<String, Backup.PrefValue>? = null,
    val listening: List<StoredBucket>? = null,
    val ratings: ParsedRatings? = null,
) {
    val available: Set<BackupComponent> get() = buildSet {
        if (settings != null) add(BackupComponent.SETTINGS)
        if (listening != null) add(BackupComponent.REPLAY)
        if (ratings != null) add(BackupComponent.RATINGS)
    }

    fun count(component: BackupComponent): Int = when (component) {
        BackupComponent.SETTINGS -> settings?.size ?: 0
        BackupComponent.REPLAY -> listening?.size ?: 0
        BackupComponent.RATINGS -> ratings?.let { it.ratings.size + it.unsupported } ?: 0
    }
}

internal enum class BackupSource { ARIA, SYMFONIUM }

internal object BackupCenterFormat {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; prettyPrint = true }

    fun encode(file: ModularBackupFile): String {
        // Required identity fields must always be present; nullable components are omitted.
        val fields = json.encodeToJsonElement(ModularBackupFile.serializer(), file) as JsonObject
        val root = JsonObject(fields + mapOf(
            "app" to JsonPrimitive(file.app), "kind" to JsonPrimitive(file.kind),
            "version" to JsonPrimitive(file.version),
        ))
        return json.encodeToString(JsonObject.serializer(), root).also { decode(it) }
    }

    fun decode(text: String): PreparedBackup {
        val root = json.parseToJsonElement(text)
        if (root is JsonArray) return PreparedBackup(BackupSource.SYMFONIUM, ratings = RatingsBackupFormat.decode(text))
        require(root is JsonObject) { "Not a supported backup" }
        val kind = root["kind"]
        if (kind == JsonPrimitive("ratings")) {
            return PreparedBackup(BackupSource.ARIA, ratings = RatingsBackupFormat.decode(text))
        }
        if (kind != JsonPrimitive("backup")) {
            require(kind == null) { "Unsupported backup type" }
            val legacy = Backup.decodeBackup(text)
            require(legacy.settings.values.all { it.decoded() != null }) { "Invalid backup preference" }
            return PreparedBackup(BackupSource.ARIA, legacy.settings, legacy.listening)
        }
        require(root["app"] == JsonPrimitive("aria") && root["version"] == JsonPrimitive(2)) {
            "Unsupported Aria backup version"
        }
        // Validate all included sections, even if the user later deselects them.
        require(!root.containsKey("settings") || root["settings"] is JsonObject)
        require(!root.containsKey("listening") || root["listening"] is JsonArray)
        require(!root.containsKey("ratings") || root["ratings"] is JsonArray)
        val legacyShape = JsonObject(mapOf(
            "app" to JsonPrimitive("aria"),
            "version" to JsonPrimitive(1),
            "settings" to (root["settings"] ?: JsonObject(emptyMap())),
            "listening" to (root["listening"] ?: JsonArray(emptyList())),
        ))
        val validated = Backup.decodeBackup(legacyShape.toString())
        require(validated.settings.values.all { it.decoded() != null }) { "Invalid backup preference" }
        val ratings = root["ratings"]?.let {
            RatingsBackupFormat.decode(JsonObject(mapOf(
                "app" to JsonPrimitive("aria"), "kind" to JsonPrimitive("ratings"),
                "version" to JsonPrimitive(1), "ratings" to it,
            )).toString())
        }
        return PreparedBackup(
            BackupSource.ARIA,
            settings = validated.settings.takeIf { root.containsKey("settings") },
            listening = validated.listening.takeIf { root.containsKey("listening") },
            ratings = ratings,
        ).also { require(it.available.isNotEmpty()) { "Backup contains no supported components" } }
    }
}

internal object BackupCenter {
    private const val MAX_BYTES = 32 * 1024 * 1024
    private val operations = Mutex()

    data class RestoreSummary(
        val restored: Set<BackupComponent>,
        val failures: Set<BackupComponent>,
        val ratingSummary: RatingsBackup.Summary?,
    )

    fun suggestedName(automatic: Boolean = false): String {
        val timestamp = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss").format(Instant.now().atZone(ZoneId.systemDefault()))
        val prefix = if (automatic) "aria-auto-backup" else "aria-backup"
        return "$prefix-$timestamp-${UUID.randomUUID().toString().take(8)}.json"
    }

    suspend fun prepare(context: Context, source: Uri): Result<PreparedBackup> = withContext(Dispatchers.IO) {
        attempt {
            val text = context.contentResolver.openInputStream(source)?.use { input ->
                val bytes = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(bytes.size() + n <= MAX_BYTES) { "Backup exceeds size limit" }
                    bytes.write(buffer, 0, n)
                }
                bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
            } ?: error("Couldn't open backup")
            BackupCenterFormat.decode(text)
        }
    }

    suspend fun create(context: Context, selected: Set<BackupComponent>, target: Uri): Result<Int> =
        withContext(Dispatchers.IO) {
            operations.withLock {
                attempt {
                    val bytes = snapshot(context, selected)
                    context.contentResolver.openOutputStream(target, "wt")?.use { it.write(bytes) }
                        ?: error("Couldn't write backup")
                    selected.size
                }
            }
        }

    private suspend fun snapshot(context: Context, selected: Set<BackupComponent>): ByteArray {
        require(selected.isNotEmpty() && BackupComponent.all.containsAll(selected))
        val file = ModularBackupFile(
            versionName = BuildConfig.VERSION_NAME,
            exportedAt = Instant.now().toString(),
            settings = if (BackupComponent.SETTINGS in selected) AppSettings.exportPrefs()
                .mapNotNull { (key, value) -> Backup.PrefValue.of(value)?.let { key to it } }.toMap() else null,
            listening = if (BackupComponent.REPLAY in selected) ListeningStats.exportAll() else null,
            ratings = if (BackupComponent.RATINGS in selected) RatingsBackup.snapshot(context) else null,
        )
        return BackupCenterFormat.encode(file).encodeToByteArray().also {
            require(it.size <= MAX_BYTES) { "Backup exceeds size limit" }
        }
    }

    /** Automatic files are created only after snapshot/validation succeeded. */
    suspend fun createAutomatic(context: Context, directory: Uri, authorized: () -> Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            operations.withLock {
                attempt {
                    val bytes = snapshot(context, BackupComponent.all)
                    require(authorized()) { "Automatic backup is no longer authorized" }
                    val resolver = context.contentResolver
                    val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                        directory, android.provider.DocumentsContract.getTreeDocumentId(directory),
                    )
                    val document = android.provider.DocumentsContract.createDocument(
                        resolver, parent, "application/json", suggestedName(automatic = true),
                    ) ?: error("Couldn't create automatic backup")
                    try {
                        resolver.openOutputStream(document, "wt")?.use { it.write(bytes) }
                            ?: error("Couldn't write automatic backup")
                        require(authorized()) { "Automatic backup is no longer authorized" }
                    } catch (failure: Throwable) {
                        // Only the just-created incomplete document may be removed.
                        runCatching { android.provider.DocumentsContract.deleteDocument(resolver, document) }
                        throw failure
                    }
                }
            }
        }

    /** The validated in-memory document is exactly what is restored. No second URI read. */
    suspend fun restore(context: Context, prepared: PreparedBackup, selected: Set<BackupComponent>): RestoreSummary =
        withContext(Dispatchers.IO) {
            require(selected.isNotEmpty() && prepared.available.containsAll(selected))
            val operationId = UUID.randomUUID().toString()
            android.util.Log.i("RatingsBackup", "op=$operationId phase=restore_start components=${selected.size} ratings=${prepared.ratings?.ratings?.size ?: 0} unsupported=${prepared.ratings?.unsupported ?: 0}")
            Diagnostics.event(category = DiagnosticCategory.DATABASE, name = "ratings_backup_v1", metadata = mapOf(
                "operationId" to operationId, "stage" to "restore_start",
                "selectedComponents" to selected.size.toString(),
                "ratingInputs" to (prepared.ratings?.ratings?.size ?: 0).toString(),
                "ratingUnsupported" to (prepared.ratings?.unsupported ?: 0).toString(),
                "parseReasons" to prepared.ratings?.unsupportedReasons.orEmpty().toSortedMap()
                    .entries.joinToString(",") { "${it.key}:${it.value}" },
            ))
            operations.withLock {
                // A confirmed restore should not stop halfway because the page closes.
                withContext(NonCancellable) {
                    val restored = linkedSetOf<BackupComponent>()
                    val failed = linkedSetOf<BackupComponent>()
                    var ratingSummary: RatingsBackup.Summary? = null
                    for (component in selected) {
                        try {
                            when (component) {
                                BackupComponent.SETTINGS -> {
                                    AppSettings.importPrefs(requireNotNull(prepared.settings).mapValues { it.value.decoded() })
                                    SearchHistory.reload()
                                }
                                BackupComponent.REPLAY -> ListeningStats.importAll(requireNotNull(prepared.listening))
                                BackupComponent.RATINGS -> ratingSummary = RatingsBackup.restore(context, requireNotNull(prepared.ratings), operationId)
                            }
                            restored += component
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            android.util.Log.w("RatingsBackup", "op=$operationId phase=restore_component_failed component=${component.name} error=${failure.javaClass.simpleName}")
                            failed += component
                        }
                    }
                    android.util.Log.i("RatingsBackup", "op=$operationId phase=restore_complete ratingsImported=${ratingSummary?.imported ?: 0} ratingsUnmatched=${ratingSummary?.unmatched ?: 0} ratingsConflicts=${ratingSummary?.conflicts ?: 0}")
                    Diagnostics.event(category = DiagnosticCategory.DATABASE, name = "ratings_backup_v1", metadata = mapOf(
                        "operationId" to operationId, "stage" to "restore_complete",
                        "restoredComponents" to restored.size.toString(), "failedComponents" to failed.size.toString(),
                        "ratingsImported" to (ratingSummary?.imported ?: 0).toString(),
                        "ratingsCatalogPrepared" to (ratingSummary?.catalogPrepared ?: 0).toString(),
                        "ratingsCatalogPreviouslySaved" to (ratingSummary?.catalogAlreadyPrepared ?: 0).toString(),
                        "ratingsUnmatched" to (ratingSummary?.unmatched ?: 0).toString(),
                    ))
                    RestoreSummary(restored, failed, ratingSummary)
                }
            }
        }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }
}
