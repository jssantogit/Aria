package com.music.aria.data.stats

import android.content.Context
import com.music.aria.data.catalog.AmsSmartPlaylistCatalog
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebPage
import com.music.aria.data.catalog.provider.applemusicweb.AmsRestoreCatalogStopped
import com.music.aria.data.catalog.provider.applemusicweb.AmsRestoreCatalogStopReason
import com.music.aria.data.catalog.provider.applemusicweb.withAmsRestoreCatalogReader
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.ui.screens.AMS_SMART_PLAYLIST_STOREFRONT
import com.music.aria.ui.screens.AmsPromotionSourceExpired
import com.music.aria.ui.screens.amsReleaseCandidate
import com.music.aria.ui.screens.amsReleaseSearchTerm
import com.music.aria.ui.screens.promoteAmsPreparedRatings
import com.music.aria.ui.screens.provesAmsRelease
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal data class AmsRestoreSearchProgress(
    val checked: Int, val total: Int, val linked: Int = 0, val protected: Int = 0, val searched: Int = 0,
)
internal data class AmsOnlineRestoreResult(
    val linked: Int = 0,
    val protected: Int = 0,
    val searched: Int = 0,
    val checked: Int = 0,
    val total: Int = 0,
    val reason: String,
)

private const val RELEASES_PER_BATCH = 12
private const val RELEASES_PER_SESSION = 120
private const val EXCHANGES_PER_SESSION = 280
private const val SESSION_MS = 180_000L
private const val RELEASE_MS = 8_000L
private const val PAUSE_MS = 400L
private const val MAX_PENDING_KEYS = 1_500

internal interface AmsRestoreCursor {
    fun load(archive: String): Int
    fun save(archive: String, position: Int)
}

/** Only an opaque digest of the existing hashed evidence and a numeric offset. */
private class AmsDeviceRestoreCursor(context: Context) : AmsRestoreCursor {
    private val prefs = context.applicationContext.getSharedPreferences("ams_restore_offsets_v1", Context.MODE_PRIVATE)
    override fun load(archive: String) = prefs.getInt(archive, 0)
    override fun save(archive: String, position: Int) {
        val edit = prefs.edit()
        val all = prefs.all.keys
        if (archive !in all && all.size >= 8) all.sorted().take(all.size - 7).forEach(edit::remove)
        edit.putInt(archive, position).apply()
    }
}

private fun restoreArchiveKey(groups: List<SymfoniumCatalogRatingEvidence.PlaylistHint>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("ams-restore-v1:$AMS_SMART_PLAYLIST_STOREFRONT:".encodeToByteArray())
    groups.flatMap { it.ratedKeys }.sortedWith(compareBy({ it.first }, { it.second })).forEach { (match, path) ->
        digest.update("$match:$path;".encodeToByteArray())
    }
    return digest.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 0xff) }
}

private data class ExaminedRelease(val album: AppleMusicWebAlbum?)

/**
 * The only outbound data from each archive is one artist+album term. Track
 * membership is compared with the album response locally. Successful small
 * cohorts commit before the next network batch, and the cursor moves only
 * after each cohort's local proof completes.
 */
internal suspend fun searchUnknownAmsRestoreReleases(
    hints: List<SymfoniumCatalogRatingEvidence.PlaylistHint>,
    pending: Set<Pair<String, String>>,
    known: List<AppleMusicWebItem>,
    cursor: AmsRestoreCursor,
    current: () -> Boolean,
    search: suspend (String) -> AppleMusicWebPage?,
    album: suspend (String) -> AppleMusicWebAlbum?,
    promote: suspend (List<AppleMusicWebAlbum>, Set<Pair<String, String>>) -> Pair<Int, Int>,
    onProgress: (AmsRestoreSearchProgress) -> Unit = {},
    clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    pause: suspend () -> Unit = { delay(PAUSE_MS) },
): AmsOnlineRestoreResult {
    val market = AMS_SMART_PLAYLIST_STOREFRONT
    // Ordering is stable across replays even as native receipts consume some
    // entries. Cursor keys/positions never depend on first search results.
    val groups = hints.filter { it.ratedKeys.isNotEmpty() }.sortedBy { group -> group.ratedKeys.minOf { it.second } }
    if (groups.isEmpty()) return AmsOnlineRestoreResult(reason = "no_verified_album_hints")
    val archive = restoreArchiveKey(groups)
    var position = cursor.load(archive).coerceIn(0, groups.size)
    val covered = known.filter { it.storefront == market }
    val attemptedTerms = hashSetOf<String>()
    val albumResults = linkedMapOf<String, AppleMusicWebAlbum?>()
    val lookedUpAlbums = hashSetOf<String>()
    val deadline = clockMs() + SESSION_MS
    var searched = 0
    var linked = 0
    var protected = 0
    var stop: String? = null
    onProgress(AmsRestoreSearchProgress(position, groups.size))
    while (position < groups.size && searched < RELEASES_PER_SESSION && stop == null) {
        currentCoroutineContext().ensureActive()
        if (!current()) { stop = "source_changed"; break }
        var next = position
        var networkAttempts = 0
        val proved = linkedMapOf<String, AppleMusicWebAlbum>()
        val admittedNotes = hashSetOf<Pair<String, String>>()
        while (next < groups.size && networkAttempts < RELEASES_PER_BATCH &&
            searched < RELEASES_PER_SESSION && stop == null) {
            currentCoroutineContext().ensureActive()
            if (!current()) { stop = "source_changed"; break }
            val remaining = deadline - clockMs()
            if (remaining <= 0) { stop = "session_timeout"; break }
            val hint = groups[next]
            val notes = hint.ratedKeys.intersect(pending)
            val term = hint.amsReleaseSearchTerm()
            if (notes.isEmpty() || term == null || covered.any { hint.amsReleaseCandidate(it, market) } ||
                !attemptedTerms.add(SymfoniumCatalogRatingEvidence.identityText(term))) {
                next++
                continue
            }
            networkAttempts++
            searched++
            val examined = try {
                withTimeoutOrNull(minOf(remaining, RELEASE_MS)) {
                    val page = search(term)
                    val candidate = page?.takeIf { !it.hasMore && it.page == 1 && it.unresolvedReferences == 0 }
                        ?.items?.filter { hint.amsReleaseCandidate(it, market) }?.singleOrNull()
                    val full = candidate?.let {
                        // Same native release is fetched at most once in the
                        // entire session, even for two portable spellings.
                        if (!lookedUpAlbums.add(it.id)) albumResults[it.id]
                        else album(it.id).also { result ->
                            if (albumResults.size >= RELEASES_PER_BATCH) albumResults.remove(albumResults.keys.first())
                            albumResults[it.id] = result
                        }
                    }
                    ExaminedRelease(full?.takeIf { hint.provesAmsRelease(requireNotNull(candidate), it) })
                }
            } catch (failure: AmsRestoreCatalogStopped) {
                stop = when (failure.reason) {
                    AmsRestoreCatalogStopReason.RATE_LIMITED -> "rate_limited"
                    AmsRestoreCatalogStopReason.OFFLINE -> "offline"
                    AmsRestoreCatalogStopReason.REVOKED -> "source_changed"
                    AmsRestoreCatalogStopReason.REQUEST_LIMIT -> "exchange_budget"
                    AmsRestoreCatalogStopReason.UNAVAILABLE -> "provider_stopped"
                }
                null
            }
            if (examined == null) {
                if (stop == null) stop = "session_timeout"
                break // This group remains the next explicit resume point.
            }
            examined.album?.let { native ->
                if (proved.values.sumOf { it.tracks.size } + (if (native.identity.id in proved) 0 else native.tracks.size) >
                    AmsSmartPlaylistCatalog.MAX_READ_TRACKS) {
                    stop = "catalog_evidence_limit"
                } else {
                    proved[native.identity.id] = native
                    admittedNotes += notes
                }
            }
            if (stop == null) next++
        }
        if (!current()) { stop = "source_changed"; break }
        if (proved.isNotEmpty()) {
            val (saved, shadowed) = promote(proved.values.toList(), admittedNotes)
            linked += saved
            protected += shadowed
        }
        currentCoroutineContext().ensureActive()
        if (!current()) { stop = "source_changed"; break }
        if (next > position) {
            position = next
            cursor.save(archive, position)
            onProgress(AmsRestoreSearchProgress(position, groups.size, linked, protected, searched))
        }
        if (position < groups.size && searched < RELEASES_PER_SESSION && stop == null) pause()
    }
    return AmsOnlineRestoreResult(linked, protected, searched, position, groups.size,
        reason = stop ?: if (position == groups.size) "completed" else "session_budget")
}

internal suspend fun linkUnknownAmsRatingsDuringRestore(
    context: Context,
    parsed: ParsedRatings,
    keys: Set<Pair<String, String>>,
    catalog: CanonicalCatalogDatabase,
    listening: ListeningEventDatabase,
    onProgress: (AmsRestoreSearchProgress) -> Unit,
): AmsOnlineRestoreResult {
    if (parsed.onlineReleaseHints.isEmpty()) return AmsOnlineRestoreResult(reason = "no_verified_album_hints")
    if (keys.size > MAX_PENDING_KEYS) return AmsOnlineRestoreResult(reason = "restore_evidence_limit")
    val owner: ProviderPolicyGate? = ProviderRuntime.gateOrNull()
    val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
    val lease = ProviderReadLease.acquire(owner, listOf(
        ProviderCapability.CATALOG_SEARCH to ams, ProviderCapability.EDITORIAL_DISCOGRAPHY to ams,
    )) ?: return AmsOnlineRestoreResult(reason = "source_not_admitted")
    fun current() = ProviderRuntime.gateOrNull() === owner && lease.isCurrent()
    val cached = AmsSmartPlaylistCatalog(catalog)
    val inventory = cached.read(storefront = AMS_SMART_PLAYLIST_STOREFRONT)
    if (!current()) return AmsOnlineRestoreResult(reason = "source_changed")
    if (inventory.budgetExceeded) return AmsOnlineRestoreResult(reason = "catalog_evidence_limit")
    val dao = listening.preparedCatalogRatingDao()
    val pending = keys.map { it.first }.distinct().chunked(400).flatMap { batch ->
        val observed = dao.findBoundedByKeys(batch, MAX_PENDING_KEYS + 1)
        if (observed.size > MAX_PENDING_KEYS) return AmsOnlineRestoreResult(reason = "restore_evidence_limit")
        observed
    }.map { it.matchKey to it.pathKey }.filter { it in keys }.toSet()
    if (pending.isEmpty()) return AmsOnlineRestoreResult(reason = "already_processed")
    var committed = AmsRestoreSearchProgress(0, parsed.onlineReleaseHints.size)
    return try {
        withAmsRestoreCatalogReader(::current, maxExchanges = EXCHANGES_PER_SESSION) { reader ->
            searchUnknownAmsRestoreReleases(parsed.onlineReleaseHints, pending, inventory.albums.map { it.identity },
                AmsDeviceRestoreCursor(context), ::current, reader::search, reader::album,
                promote = { albums, batch ->
                    val results = try {
                        promoteAmsPreparedRatings(context, albums, ::current, listening, catalog, restoreKeys = batch)
                    } catch (_: AmsPromotionSourceExpired) {
                        null // Rollback; the producer will leave the cursor untouched.
                    }
                    (results?.saved ?: 0) to (results?.shadowed ?: 0)
                }, onProgress = { committed = it; onProgress(it) })
        } ?: AmsOnlineRestoreResult(reason = "source_changed")
    } catch (_: AmsRestoreCatalogStopped) {
        AmsOnlineRestoreResult(committed.linked, committed.protected, committed.searched,
            committed.checked, committed.total, "source_changed")
    }
}
