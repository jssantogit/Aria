package com.music.aria.ui.screens

import android.content.Context
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.catalog.provider.applemusicweb.discoverAmsRatedGenreAlbums
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.PreparedCatalogRating
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderQueryExecutor
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.diagnostics.Diagnostics
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val QUERY_BATCH = 400
private const val MAX_NOTE_ROWS = 1_500
private const val MAX_STATE = 8
private const val FINISHED_INTERVAL_MS = 5 * 60_000L
private const val CANCELLED_INTERVAL_MS = 30_000L

internal typealias AmsRatedAlbumDiscovery = suspend (
    owner: ProviderPolicyGate, market: String, genre: String?,
    choose: suspend (List<AppleMusicWebItem>) -> List<String>,
) -> List<AppleMusicWebAlbum>

private data class AmsRatedDiscoveryCandidate(val albumId: String, val songId: String, val key: String,
    val disc: Int, val track: Int)

internal suspend fun nominateAmsPlaylistRatingAlbums(
    rows: List<AppleMusicWebItem>,
    market: String,
    findNotes: suspend (List<String>, Int) -> List<PreparedCatalogRating>,
): List<String> {
    val candidates = rows.filter { it.kind == AppleMusicWebKind.SONG && it.storefront == market }
        .groupBy { it.scopedId }.values.mapNotNull { it.distinct().singleOrNull() }
        .flatMap { row ->
            val artist = row.artistName ?: return@flatMap emptyList()
            val album = row.albumName ?: return@flatMap emptyList()
            val disc = row.discNumber?.takeIf { it in 1..99 } ?: return@flatMap emptyList()
            val track = row.trackNumber?.takeIf { it in 1..999 } ?: return@flatMap emptyList()
            val parent = provenAmsRatingAlbumRoute(row.scopedId,
                row.albumId?.let { "apple_music_web:$market:album:$it" }, row.storeUrl)
                ?.substringAfterLast(':') ?: return@flatMap emptyList()
            listOfNotNull(album, amsPlainFolderTitle(album, artist, null)).distinct().mapNotNull { title ->
                val key = SymfoniumCatalogRatingEvidence.matchKey(row.title, artist, title)
                    ?: return@mapNotNull null
                AmsRatedDiscoveryCandidate(parent, row.scopedId, key, disc, track)
            }
        }
    val notes = mutableListOf<PreparedCatalogRating>()
    for (chunk in candidates.map { it.key }.distinct().chunked(QUERY_BATCH)) {
        val bounded = findNotes(chunk, MAX_NOTE_ROWS + 1 - notes.size)
        notes += bounded
        if (notes.size > MAX_NOTE_ROWS) return emptyList()
    }
    val notesByKey = notes.groupBy { it.matchKey }
    // This merely nominates public album IDs. No score or archive names leave
    // the app. The complete proof/clear/permission checks happen at promotion.
    val byPath = candidates.mapNotNull { candidate ->
        val note = notesByKey[candidate.key]?.singleOrNull {
            it.trackNumber == candidate.track && (it.discNumber ?: 1) == candidate.disc
        } ?: return@mapNotNull null
        note.pathKey to candidate
    }.groupBy({ it.first }, { it.second })
    return byPath.values.mapNotNull { it.distinct().singleOrNull() }
        .groupBy { it.albumId }
        .entries.sortedWith(compareByDescending<Map.Entry<String, List<AmsRatedDiscoveryCandidate>>> {
            it.value.map(AmsRatedDiscoveryCandidate::songId).distinct().size
        }.thenBy { it.key })
        .map { it.key }
}

/** Single-flight per bounded process; rerender/invalidation does not call Apple again. */
internal class AmsPlaylistRatingRefresh(private val clockMs: () -> Long) {
    private data class Attempt(val lease: ProviderReadLease, val nextAt: Long)
    private var gate: ProviderPolicyGate? = null
    private val attempts = linkedMapOf<Pair<String, String?>, Attempt>()
    private val mutex = Mutex()

    suspend fun refresh(
        owner: ProviderPolicyGate,
        currentGate: () -> ProviderPolicyGate?,
        market: String,
        genre: String?,
        work: suspend (isCurrent: () -> Boolean) -> Unit,
    ) {
        val capability = ProviderCapability.EDITORIAL_DISCOGRAPHY
        val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val lease = ProviderReadLease.acquire(owner, listOf(capability to provider)) ?: return
        fun current() = currentGate() === owner && lease.isCurrent()
        ProviderQueryExecutor(owner).execute(capability, provider) {
            mutex.withLock {
                if (!current()) return@withLock
                val key = market to genre
                if (gate !== owner) { attempts.clear(); gate = owner }
                if (attempts[key]?.let { it.lease.isCurrent() && it.nextAt > clockMs() } == true) return@withLock
                attempts.remove(key)
                if (attempts.size >= MAX_STATE) {
                    val expired = attempts.entries.firstOrNull { (_, attempt) ->
                        !attempt.lease.isCurrent() || attempt.nextAt <= clockMs()
                    } ?: return@withLock
                    attempts.remove(expired.key)
                }
                attempts[key] = Attempt(lease, clockMs() + CANCELLED_INTERVAL_MS)
                work(::current)
                if (current()) attempts[key] = Attempt(lease, clockMs() + FINISHED_INTERVAL_MS)
            }
        }
    }
}

private val ratingsRefresh = AmsPlaylistRatingRefresh { System.nanoTime() / 1_000_000L }

internal suspend fun refreshAmsPlaylistRatingCandidates(
    context: Context,
    owner: ProviderPolicyGate,
    currentGate: () -> ProviderPolicyGate?,
    market: String,
    genre: String?,
    listening: ListeningEventDatabase,
    canonical: CanonicalCatalogDatabase,
    discovery: AmsRatedAlbumDiscovery = ::discoverAmsRatedGenreAlbums,
    refresh: AmsPlaylistRatingRefresh? = null,
) {
    val prepared = listening.preparedCatalogRatingDao()
    if (!prepared.hasAnyPending()) return
    (refresh ?: ratingsRefresh).refresh(owner, currentGate, market, genre) { current ->
        var discovered = 0
        var nominated = 0
        val albums = discovery(owner, market, genre) { songs ->
            discovered = songs.size
            nominateAmsPlaylistRatingAlbums(songs, market, prepared::findBoundedByKeys).also { nominated = it.size }
        }
        if (!current()) return@refresh
        // Full native admission uses the same proof, receipts, edit/CLEAR
        // precedence and metadata anchors as visiting an album, as one batch.
        val promoted = promoteAmsPreparedRatings(context, albums, current, listening, canonical)
        if (current()) Diagnostics.event(
            category = DiagnosticCategory.CATALOG, name = "smart_playlist_ams_rating_discovery_v1",
            metadata = mapOf("publicTracks" to discovered.toString(), "nominatedAlbums" to nominated.toString(),
                "completeAlbums" to albums.size.toString(), "promotedRatings" to promoted.saved.toString(),
                "protectedRatings" to promoted.shadowed.toString()),
        )
    }
}
