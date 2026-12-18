package com.music.aria.data.stats

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.room.withTransaction
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.UnifiedLocalCatalogIndex
import com.music.aria.data.LocalMediaRepository
import com.music.aria.data.listening.CanonicalEntityRatingEntity
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.PreparedCatalogRating
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.UUID
import com.music.aria.diagnostics.Diagnostics
import com.music.aria.diagnostics.DiagnosticCategory

/** Ratings only: uses the current canonical tables (and the normal recording history). */
internal object RatingsBackup {
    private const val MAX_BYTES = 32 * 1024 * 1024
    private const val TAG = "RatingsBackup"

    data class Summary(
        val imported: Int,
        val unchanged: Int,
        val conflicts: Int,
        val unmatched: Int,
        val catalogPrepared: Int = 0,
        val catalogAlreadyPrepared: Int = 0,
        val catalogPending: Int = 0,
        val catalogLinked: Int = 0,
        val catalogProtected: Int = 0,
        val catalogPreviouslyResolved: Int = 0,
    )

    fun suggestedName() = "aria-ratings-${LocalDate.now()}.json"

    suspend fun exportTo(context: Context, target: Uri): Result<Int> = withContext(Dispatchers.IO) {
        attempt {
            val ratings = snapshot(context)
            val encoded = RatingsBackupFormat.encode(ratings).encodeToByteArray()
            require(encoded.size <= MAX_BYTES) { "Ratings backup exceeds size limit" }
            context.contentResolver.openOutputStream(target, "wt")?.use { it.write(encoded) }
                ?: error("Couldn't open ratings backup for writing")
            ratings.size
        }
    }

    internal suspend fun snapshot(context: Context): List<PortableRating> {
        val catalog = CanonicalCatalogDatabase.get(context)
        val index = RatingsBackupFormat.LocalIndex(catalog.catalogDao().ratingBackupLocalRows())
        return snapshot(ListeningEventDatabase.get(context), index)
    }

    internal suspend fun restore(
        context: Context,
        parsed: ParsedRatings,
        operationId: String = "internal",
        catalog: CanonicalCatalogDatabase = CanonicalCatalogDatabase.get(context),
        listening: ListeningEventDatabase = ListeningEventDatabase.get(context),
        linkCatalog: suspend (Set<Pair<String, String>>) -> AmsRestoreLinkResult = { keys ->
            linkAmsRatingsDuringRestore(context, catalog, listening, keys)
        },
    ): Summary {
        val hasStoragePermission = LocalMediaRepository.hasStoragePermission(context)
        val indexWasComplete = UnifiedLocalCatalogIndex.isComplete()
        val refreshOutcome = if (!shouldRefreshLocalRatingIndex(hasStoragePermission, indexWasComplete)) {
            if (!hasStoragePermission) "permission_missing" else "already_indexed_this_process"
        } else try {
            // Use the existing bounded process-wide MediaStore indexer.
            // This does not toggle provider preferences and runs once per process.
            UnifiedLocalCatalogIndex.ensure(context.applicationContext)
            "indexed_or_reused"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            "refresh_failed_${failure.javaClass.simpleName}"
        }
        val rows = catalog.catalogDao().ratingBackupLocalRows()
        diagnostic(operationId, "local_index", mapOf(
            "refreshOutcome" to refreshOutcome,
            "storagePermission" to hasStoragePermission.toString(),
            "localRows" to rows.size.toString(),
            "rowsWithPath" to rows.count { it.path.isNotBlank() }.toString(),
            "rowsWithRelease" to rows.count { it.releaseId != null }.toString(),
            "indexState" to if (rows.isEmpty()) "empty" else "available",
        ))
        val index = RatingsBackupFormat.LocalIndex(rows)
        val prepared = catalogEvidence(parsed)
        val persisted = apply(listening, parsed, index, operationId = operationId, pending = prepared)
        if (prepared.isEmpty()) {
            if (parsed.symfonium) diagnostic(operationId, "catalog_link", mapOf(
                "catalogReason" to "no_pending_in_restore", "catalogLinked" to "0", "catalogPending" to "0",
            ))
            return persisted
        }
        val keys = prepared.mapTo(hashSetOf()) { it.matchKey to it.pathKey }
        val linked = if (persisted.catalogPending == 0) AmsRestoreLinkResult(reason = "already_processed")
            else try {
                linkCatalog(keys)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Optional proof cannot undo a successful component restore.
                // Exception messages may contain private source data.
                AmsRestoreLinkResult(reason = "proof_unavailable")
            }
        // The album route could concurrently settle a note after local preparation.
        // Count live outcomes by exact receipts for this archive only; do not
        // present a protected/CLEAR receipt as a newly saved rating.
        val pendingAfter = if (keys.size <= 1_500) listening.withTransaction {
            val dao = listening.preparedCatalogRatingDao()
            val processed = keys.map { it.first }.distinct().chunked(400)
                .flatMap { dao.receiptsByKeys(it) }.count { (it.matchKey to it.pathKey) in keys }
            keys.size - processed
        } else (persisted.catalogPending - linked.linked - linked.protected).coerceAtLeast(0)
        val result = persisted.copy(catalogLinked = linked.linked, catalogProtected = linked.protected,
            catalogPending = pendingAfter)
        diagnostic(operationId, "catalog_link", mapOf(
            "catalogReason" to linked.reason,
            "admittedAlbums" to linked.admittedAlbums.toString(),
            "catalogLinked" to result.catalogLinked.toString(),
            "catalogProtected" to result.catalogProtected.toString(),
            "catalogPending" to result.catalogPending.toString(),
            "catalogPreviouslyResolved" to result.catalogPreviouslyResolved.toString(),
        ))
        return result
    }

    internal suspend fun finishOptInCatalogSearch(
        context: Context,
        parsed: ParsedRatings,
        local: Summary,
        operationId: String,
        onProgress: (AmsRestoreSearchProgress) -> Unit,
        catalog: CanonicalCatalogDatabase = CanonicalCatalogDatabase.get(context),
        listening: ListeningEventDatabase = ListeningEventDatabase.get(context),
        searchCatalog: suspend (Set<Pair<String, String>>) -> AmsOnlineRestoreResult = { keys ->
            linkUnknownAmsRatingsDuringRestore(context, parsed, keys, catalog, listening, onProgress)
        },
    ): Summary {
        if (!parsed.symfonium || local.catalogPending == 0) return local
        val keys = catalogEvidence(parsed).mapTo(hashSetOf()) { it.matchKey to it.pathKey }
        val remote = try {
            searchCatalog(keys)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Local preparation was already committed; no provider failure
            // turns it into a failed restore or leaks a search term in logs.
            AmsOnlineRestoreResult(reason = "proof_unavailable")
        }
        val pending = try {
            if (keys.size <= 1_500) listening.withTransaction {
                val consumed = keys.map { it.first }.distinct().chunked(400)
                    .flatMap { listening.preparedCatalogRatingDao().receiptsByKeys(it) }
                    .count { (it.matchKey to it.pathKey) in keys }
                keys.size - consumed
            } else local.catalogPending
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            (local.catalogPending - remote.linked - remote.protected).coerceAtLeast(0)
        }
        val result = local.copy(catalogLinked = local.catalogLinked + remote.linked,
            catalogProtected = local.catalogProtected + remote.protected, catalogPending = pending)
        diagnostic(operationId, "catalog_online_link", mapOf(
            "onlineReason" to remote.reason, "catalogGroupsSearched" to remote.searched.toString(),
            "catalogGroupsChecked" to remote.checked.toString(), "catalogGroupsTotal" to remote.total.toString(),
            "catalogLinked" to result.catalogLinked.toString(), "catalogProtected" to result.catalogProtected.toString(),
            "catalogPending" to result.catalogPending.toString(),
        ))
        return result
    }

    internal suspend fun snapshot(
        listening: ListeningEventDatabase,
        index: RatingsBackupFormat.LocalIndex,
    ): List<PortableRating> = listening.withTransaction {
        val recordings = listening.recordingRatingDao().ratedRecordings(Int.MAX_VALUE).map {
            PortableRating("RECORDING", it.ratingValue, it.recordingId,
                index.pathsFor("RECORDING", it.recordingId), ratedAt = it.ratedAtEpochMs)
        }
        val entities = listening.canonicalEntityRatingDao().allCurrent().map {
            PortableRating(it.entityType, it.ratingValue, it.entityId,
                index.pathsFor(it.entityType, it.entityId),
                index.albumTitle(it.entityId), it.ratedAtEpochMs)
        }
        recordings + entities
    }

    suspend fun importFrom(context: Context, source: Uri): Result<Summary> = withContext(Dispatchers.IO) {
        val operationId = UUID.randomUUID().toString()
        Log.i(TAG, "op=$operationId phase=import_start")
        attempt {
            val text = context.contentResolver.openInputStream(source)?.use { input ->
                // Read at most the bound + 1; do not allocate based on a provider's reported size.
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    require(buffer.size() + n <= MAX_BYTES) { "Ratings backup exceeds size limit" }
                    buffer.write(chunk, 0, n)
                }
                buffer.toByteArray().decodeToString()
            } ?: error("Couldn't open ratings backup")
            Log.i(TAG, "op=$operationId phase=validation bytes=${text.encodeToByteArray().size}")
            val parsed = RatingsBackupFormat.decode(text)
            Log.i(TAG, "op=$operationId phase=validated ratings=${parsed.ratings.size} unsupported=${parsed.unsupported} reasons=${parsed.unsupportedReasons}")
            restore(context, parsed, operationId)
        }.onFailure { error ->
            // Never log provider URI, filenames, entry data, or exception text.
            Log.w(TAG, "op=$operationId phase=import_failed error=${error.javaClass.simpleName}")
        }
    }

    internal suspend fun apply(
        listening: ListeningEventDatabase,
        parsed: ParsedRatings,
        index: RatingsBackupFormat.LocalIndex,
        now: Long = System.currentTimeMillis(),
        operationId: String = "internal",
        pending: List<PreparedCatalogRating> = catalogEvidence(parsed),
    ): Summary {
        val reasons = mutableMapOf<String, Int>()
        val resolved = parsed.ratings.mapNotNull { rating ->
            val (target, reason) = index.resolveWithReason(rating)
            reasons[reason] = (reasons[reason] ?: 0) + 1
            target?.let { it to rating }
        }
        val unmatched = parsed.unsupported + parsed.ratings.size - resolved.size
        diagnostic(operationId, "resolution", mapOf(
            "inputRatings" to parsed.ratings.size.toString(),
            "resolvedRatings" to resolved.size.toString(),
            "unmatchedRatings" to unmatched.toString(),
            "unsupportedRatings" to parsed.unsupported.toString(),
            "resolutionReasons" to reasons.toSortedMap().entries.joinToString(",") { "${it.key}:${it.value}" },
            "parseReasons" to parsed.unsupportedReasons.toSortedMap().entries.joinToString(",") { "${it.key}:${it.value}" },
        ))
        if (operationId != "internal") Log.i(TAG, "op=$operationId phase=resolution input=${parsed.ratings.size} resolved=${resolved.size} unmatched=$unmatched unsupported=${parsed.unsupported} reasons=${parsed.unsupportedReasons}")
        var catalogPrepared = 0
        var catalogAlreadyPrepared = 0
        var catalogPending = 0
        var catalogPreviouslyResolved = 0
        var imported = 0
        var unchanged = 0
        var conflicts = 0
        // The whole resolved batch is written atomically. Existing ratings
        // (including explicitly cleared recordings) always win over an import.
        listening.withTransaction {
            if (pending.isNotEmpty()) {
                val preparedDao = listening.preparedCatalogRatingDao()
                val consumed = pending.map { it.matchKey }.distinct().chunked(400)
                    .flatMap { preparedDao.receiptsByKeys(it) }
                    .mapTo(hashSetOf()) { it.matchKey to it.pathKey }
                val fresh = pending.filter { (it.matchKey to it.pathKey) !in consumed }
                val inserted = if (fresh.isEmpty()) emptyList() else preparedDao.insert(fresh)
                catalogPrepared = inserted.count { it != -1L }
                catalogAlreadyPrepared = pending.size - catalogPrepared
                catalogPending = fresh.size
                catalogPreviouslyResolved = pending.size - fresh.size
            }
            if (parsed.symfonium && parsed.preparedCatalogReleases.isNotEmpty()) {
                listening.preparedCatalogReleaseDao().upsert(parsed.preparedCatalogReleases)
            }
            val recordings = listening.recordingRatingDao()
            val entities = listening.canonicalEntityRatingDao()
            for ((target, entries) in resolved.groupBy({ it.first }, { it.second })) {
                val values = entries.map { it.value }.distinct()
                if (values.size != 1) {
                    conflicts += entries.size
                    continue
                }
                val value = values.single()
                val at = entries.mapNotNull { it.ratedAt }.minOrNull() ?: now
                val previous = if (target.type == "RECORDING")
                    recordings.current(target.id)?.ratingValue
                else entities.current(target.type, target.id)?.ratingValue
                if (previous == value) {
                    unchanged += entries.size
                } else if (previous != null || (target.type == "RECORDING" && recordings.latestChange(target.id) != null)) {
                    conflicts += entries.size
                } else {
                    if (target.type == "RECORDING") recordings.setRating(target.id, value, at)
                    else entities.upsert(CanonicalEntityRatingEntity(target.type, target.id, value, at))
                    imported++
                    unchanged += entries.size - 1
                }
            }
        }
        val summary = Summary(imported, unchanged, conflicts, unmatched, catalogPrepared, catalogAlreadyPrepared,
            catalogPending = catalogPending, catalogPreviouslyResolved = catalogPreviouslyResolved)
        diagnostic(operationId, "persistence", mapOf(
            "imported" to summary.imported.toString(), "unchanged" to summary.unchanged.toString(),
            "conflicts" to summary.conflicts.toString(), "unmatched" to summary.unmatched.toString(),
            "preparedReleaseFolders" to parsed.preparedCatalogReleases.size.toString(),
        ))
        if (operationId != "internal") Log.i(TAG, "op=$operationId phase=persistence imported=${summary.imported} unchanged=${summary.unchanged} conflicts=${summary.conflicts} unmatched=${summary.unmatched}")
        return summary
    }

    private fun catalogEvidence(parsed: ParsedRatings): List<PreparedCatalogRating> {
        val catalogCandidates = if (parsed.symfonium) parsed.ratings.mapNotNull { entry ->
            if (entry.type != "RECORDING") null else entry.paths.singleOrNull()?.let {
                SymfoniumCatalogRatingEvidence.fromVerifiedPath(it, entry.value)
            }
        } else emptyList()
        // Conflicting snapshots of the same verified source path must not
        // select a rating by arrival order within one backup.
        return catalogCandidates.groupBy { it.matchKey to it.pathKey }.values
            .mapNotNull { it.distinct().singleOrNull() }
    }

    private fun diagnostic(operationId: String, stage: String, values: Map<String, String>) {
        if (operationId == "internal") return
        Diagnostics.event(category = DiagnosticCategory.DATABASE, name = "ratings_backup_v1",
            metadata = mapOf("operationId" to operationId, "stage" to stage) + values)
    }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}


/** The identity index depends on Android permission and process state, never provider visibility. */
internal fun shouldRefreshLocalRatingIndex(hasStoragePermission: Boolean, indexComplete: Boolean): Boolean =
    hasStoragePermission && !indexComplete
