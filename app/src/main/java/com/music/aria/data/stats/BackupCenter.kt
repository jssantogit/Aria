package com.music.aria.data.stats

import android.content.Context
import android.net.Uri
import com.music.aria.BuildConfig
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.SmartPlaylistDefinitionDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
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
internal enum class BackupComponent(val bit: Int, val replacesData: Boolean = false) {
    PLAYLISTS(8), RATINGS(4), REPEATS(16), SKIPS(32),
    APPEARANCE(64, true), PLAYBACK(128, true), DOWNLOADS(256, true);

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
    val version: Int = 3,
    val versionName: String = "",
    val exportedAt: String = "",
    val playlists: PortablePlaylists? = null,
    val ratings: List<PortableRating>? = null,
    val repeats: List<PortableListeningEvent>? = null,
    val skips: List<PortableListeningEvent>? = null,
    val appearance: Map<String, Backup.PrefValue>? = null,
    val playback: Map<String, Backup.PrefValue>? = null,
    val downloads: Map<String, Backup.PrefValue>? = null,
)

internal data class PreparedBackup(
    val source: BackupSource,
    val settings: Map<BackupComponent, Map<String, Backup.PrefValue>> = emptyMap(),
    /** Still parsed and validated; aggregates cannot be converted into individual playback events. */
    val listening: List<StoredBucket>? = null,
    val ratings: ParsedRatings? = null,
    val playlists: PortablePlaylists? = null,
    val repeats: List<PortableListeningEvent>? = null,
    val skips: List<PortableListeningEvent>? = null,
) {
    val available: Set<BackupComponent> get() = BackupComponent.entries.filterTo(linkedSetOf()) {
        when (it) {
            BackupComponent.PLAYLISTS -> playlists != null
            BackupComponent.RATINGS -> ratings != null
            BackupComponent.REPEATS -> repeats != null
            BackupComponent.SKIPS -> skips != null
            else -> it in settings
        }
    }

    fun count(component: BackupComponent): Int = when (component) {
        BackupComponent.PLAYLISTS -> playlists?.size ?: 0
        BackupComponent.RATINGS -> ratings?.let { it.ratings.size + it.unsupported } ?: 0
        BackupComponent.REPEATS -> repeats?.size ?: 0
        BackupComponent.SKIPS -> skips?.size ?: 0
        else -> settings[component]?.size ?: 0
    }
}

internal enum class BackupSource { ARIA, SYMFONIUM }

internal object BackupCenterFormat {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; prettyPrint = true }

    fun encode(file: ModularBackupFile): String {
        require(file.app == "aria" && file.kind == "backup" && file.version == 3)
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
        if (kind == null) {
            val legacy = Backup.decodeBackup(text)
            return PreparedBackup(BackupSource.ARIA, PortableBackupPreferences.fromLegacy(legacy.settings), legacy.listening)
        }
        require(kind == JsonPrimitive("backup") && root["app"] == JsonPrimitive("aria")) {
            "Unsupported backup type"
        }
        val ratings = root["ratings"]?.let {
            require(it is JsonArray)
            RatingsBackupFormat.decode(JsonObject(mapOf(
                "app" to JsonPrimitive("aria"), "kind" to JsonPrimitive("ratings"),
                "version" to JsonPrimitive(1), "ratings" to it,
            )).toString())
        }
        return when (root["version"]) {
            JsonPrimitive(2) -> decodeLegacyModular(root, ratings)
            JsonPrimitive(3) -> {
                require("settings" !in root && "listening" !in root) { "Mixed backup schemas" }
                for (key in listOf("playlists", "appearance", "playback", "downloads")) {
                    require(key !in root || root[key] is JsonObject)
                }
                for (key in listOf("repeats", "skips")) require(key !in root || root[key] is JsonArray)
                val typed = json.decodeFromJsonElement(ModularBackupFile.serializer(), root)
                val settings = mapOf(
                    BackupComponent.APPEARANCE to typed.appearance,
                    BackupComponent.PLAYBACK to typed.playback,
                    BackupComponent.DOWNLOADS to typed.downloads,
                ).mapNotNull { (component, values) ->
                    values?.also { PortableBackupPreferences.validate(component, it) }?.let { component to it }
                }.toMap()
                typed.playlists?.validate()
                typed.repeats?.validateListeningEvents(BackupComponent.REPEATS)
                typed.skips?.validateListeningEvents(BackupComponent.SKIPS)
                val ids = typed.repeats.orEmpty().mapTo(hashSetOf()) { it.id }
                require(typed.skips.orEmpty().none { it.id in ids }) { "Repeated listening event id" }
                PreparedBackup(BackupSource.ARIA, settings, ratings = ratings, playlists = typed.playlists,
                    repeats = typed.repeats, skips = typed.skips)
                    .also { require(it.available.isNotEmpty()) { "Backup contains no supported components" } }
            }
            else -> error("Unsupported Aria backup version")
        }
    }

    private fun decodeLegacyModular(root: JsonObject, ratings: ParsedRatings?): PreparedBackup {
        require(listOf("playlists", "appearance", "playback", "downloads", "repeats", "skips").none(root::containsKey))
        require("settings" !in root || root["settings"] is JsonObject)
        require("listening" !in root || root["listening"] is JsonArray)
        require("settings" in root || "listening" in root || ratings != null)
        val legacyShape = JsonObject(mapOf(
            "app" to JsonPrimitive("aria"), "version" to JsonPrimitive(1),
            "settings" to (root["settings"] ?: JsonObject(emptyMap())),
            "listening" to (root["listening"] ?: JsonArray(emptyList())),
        ))
        val legacy = Backup.decodeBackup(legacyShape.toString())
        return PreparedBackup(BackupSource.ARIA, PortableBackupPreferences.fromLegacy(legacy.settings),
            legacy.listening.takeIf { "listening" in root }, ratings)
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

    suspend fun create(
        context: Context,
        selected: Set<BackupComponent>,
        target: Uri,
        onComponentStarted: (BackupComponent) -> Unit = {},
        onComponentResult: (BackupComponent, Boolean) -> Unit = { _, _ -> },
    ): Result<Int> = withContext(Dispatchers.IO) {
        operations.withLock {
            val result = attempt {
                val bytes = snapshot(context, selected, onComponentStarted)
                context.contentResolver.openOutputStream(target, "wt")?.use { it.write(bytes) }
                    ?: error("Couldn't write backup")
                selected.size
            }
            // A selected section only succeeds after the single document is
            // closed. Snapshot-only progress is not a durable success.
            selected.forEach { onComponentResult(it, result.isSuccess) }
            result
        }
    }

    private suspend fun snapshot(
        context: Context,
        selected: Set<BackupComponent>,
        onComponentStarted: (BackupComponent) -> Unit = {},
    ): ByteArray {
        require(selected.isNotEmpty() && BackupComponent.all.containsAll(selected))
        var file = ModularBackupFile(versionName = BuildConfig.VERSION_NAME, exportedAt = Instant.now().toString())
        val prefs = AppSettings.exportPrefs()
        for (component in selected) {
            onComponentStarted(component)
            file = when (component) {
                BackupComponent.PLAYLISTS -> file.copy(playlists = BackupPlaylists.snapshot(SmartPlaylistDefinitionDatabase.get(context)))
                BackupComponent.RATINGS -> file.copy(ratings = RatingsBackup.snapshot(context))
                BackupComponent.REPEATS -> file.copy(repeats = BackupListeningEvents.snapshot(ListeningEventDatabase.get(context), component))
                BackupComponent.SKIPS -> file.copy(skips = BackupListeningEvents.snapshot(ListeningEventDatabase.get(context), component))
                BackupComponent.APPEARANCE -> file.copy(appearance = PortableBackupPreferences.snapshot(component, prefs))
                BackupComponent.PLAYBACK -> file.copy(playback = PortableBackupPreferences.snapshot(component, prefs))
                BackupComponent.DOWNLOADS -> file.copy(downloads = PortableBackupPreferences.snapshot(component, prefs))
            }
        }
        return BackupCenterFormat.encode(file).encodeToByteArray().also {
            require(it.size <= MAX_BYTES) { "Backup exceeds size limit" }
        }
    }

    /** Automatic files are created only after snapshot/validation succeeded. */
    suspend fun createAutomatic(
        context: Context,
        directory: Uri,
        selected: Set<BackupComponent>,
        authorized: () -> Boolean,
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            operations.withLock {
                attempt {
                    require(authorized()) { "Automatic backup is no longer authorized" }
                    val bytes = snapshot(context, selected)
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
    suspend fun restore(
        context: Context,
        prepared: PreparedBackup,
        selected: Set<BackupComponent>,
        searchUnknownAmsReleases: Boolean = false,
        onAmsRestoreProgress: (AmsRestoreSearchProgress) -> Unit = {},
        stopAmsRestoreSearch: Deferred<Unit>? = null,
        onComponentStarted: (BackupComponent) -> Unit = {},
        onComponentResult: (BackupComponent, Boolean) -> Unit = { _, _ -> },
    ): RestoreSummary =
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
                val onlineOptIn = searchUnknownAmsReleases && prepared.source == BackupSource.SYMFONIUM &&
                    BackupComponent.RATINGS in selected
                val restored = linkedSetOf<BackupComponent>()
                val failed = linkedSetOf<BackupComponent>()
                var ratingSummary: RatingsBackup.Summary? = null
                // Only local confirmed writes are noncancellable. An optional
                // provider lookup must never continue after leaving the restore.
                withContext(NonCancellable) {
                    for (component in selected) {
                        onComponentStarted(component)
                        val result = attempt {
                            when (component) {
                                BackupComponent.PLAYLISTS -> BackupPlaylists.restore(
                                    SmartPlaylistDefinitionDatabase.get(context), requireNotNull(prepared.playlists))
                                BackupComponent.REPEATS -> BackupListeningEvents.restore(
                                    ListeningEventDatabase.get(context), component, requireNotNull(prepared.repeats))
                                BackupComponent.SKIPS -> BackupListeningEvents.restore(
                                    ListeningEventDatabase.get(context), component, requireNotNull(prepared.skips))
                                BackupComponent.RATINGS -> {
                                    ratingSummary = RatingsBackup.restore(context, requireNotNull(prepared.ratings), operationId)
                                }
                                else -> AppSettings.mergePortableBackupPrefs(
                                    prepared.settings.getValue(component).mapValues { requireNotNull(it.value.decoded()) })
                            }
                        }
                        result.fold(onSuccess = { restored += component }, onFailure = { failure ->
                            android.util.Log.w("RatingsBackup", "op=$operationId phase=restore_component_failed component=${component.name} error=${failure.javaClass.simpleName}")
                            failed += component
                        })
                        if (!(component == BackupComponent.RATINGS && onlineOptIn && result.isSuccess &&
                            (ratingSummary?.catalogPending ?: 0) > 0)) onComponentResult(component, result.isSuccess)
                    }
                }
                val localRatings = ratingSummary
                if (onlineOptIn && localRatings != null && localRatings.catalogPending > 0) {
                    val ratings = requireNotNull(prepared.ratings)
                    ratingSummary = coroutineScope {
                        var committed = AmsRestoreSearchProgress(0, 0)
                        val online = async {
                            if (stopAmsRestoreSearch?.isCompleted == true) return@async localRatings
                            RatingsBackup.finishOptInCatalogSearch(context, ratings, localRatings, operationId,
                                onProgress = { committed = it; onAmsRestoreProgress(it) })
                        }
                        select {
                            online.onAwait { it }
                            stopAmsRestoreSearch?.let { stop -> stop.onAwait {
                                online.cancelAndJoin()
                                // Recount authoritative receipts after the
                                // optional child stopped; local work stays done.
                                RatingsBackup.finishOptInCatalogSearch(context, ratings, localRatings, operationId,
                                    onProgress = {}, searchCatalog = {
                                        AmsOnlineRestoreResult(committed.linked, committed.protected,
                                            committed.searched, committed.checked, committed.total, "user_stopped")
                                    })
                            } }
                        }
                    }
                    onComponentResult(BackupComponent.RATINGS, true)
                }
                android.util.Log.i("RatingsBackup", "op=$operationId phase=restore_complete ratingsImported=${ratingSummary?.imported ?: 0} ratingsUnmatched=${ratingSummary?.unmatched ?: 0} ratingsConflicts=${ratingSummary?.conflicts ?: 0}")
                Diagnostics.event(category = DiagnosticCategory.DATABASE, name = "ratings_backup_v1", metadata = mapOf(
                    "operationId" to operationId, "stage" to "restore_complete",
                    "restoredComponents" to restored.size.toString(), "failedComponents" to failed.size.toString(),
                    "ratingsImported" to (ratingSummary?.imported ?: 0).toString(),
                    "ratingsCatalogPrepared" to (ratingSummary?.catalogPrepared ?: 0).toString(),
                    "ratingsCatalogPreviouslySaved" to (ratingSummary?.catalogAlreadyPrepared ?: 0).toString(),
                    "ratingsCatalogLinked" to (ratingSummary?.catalogLinked ?: 0).toString(),
                    "ratingsCatalogProtected" to (ratingSummary?.catalogProtected ?: 0).toString(),
                    "ratingsCatalogPending" to (ratingSummary?.catalogPending ?: 0).toString(),
                    "ratingsCatalogPreviouslyResolved" to (ratingSummary?.catalogPreviouslyResolved ?: 0).toString(),
                    "ratingsUnmatched" to (ratingSummary?.unmatched ?: 0).toString(),
                ))
                RestoreSummary(restored, failed, ratingSummary)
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
