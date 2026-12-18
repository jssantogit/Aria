package com.music.aria.data.catalog.provider.applemusicweb

import android.content.Context
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCallResult
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderQueryExecutor
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRequestDeniedException
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.RateLimitedProviderTransport
import com.music.aria.ui.screens.appleMusicWebVerifiedStoreUrl
import java.io.IOException
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_CANDIDATES = 1_200
private const val MAX_LOGICAL_READS = 20
private const val MAX_HTTP_EXCHANGES = 28
private const val MAX_DURATION_MS = 18_000L
private const val MARKET = "br"
private val editorial = ProviderCapability.EDITORIAL_DISCOGRAPHY
private val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
private val nativeId = Regex("[1-9][0-9]{0,11}")
private val playlistId = Regex("""pl\.[A-Za-z0-9-]{6,120}""")
private val diverseStyles = listOf(
    "indie pop", "alternative rock", "trap", "jazz fusion", "baroque", "indie folk", "música caipira", "arabic pop",
)

private sealed interface SampleSource {
    data class Room(val room: AppleMusicWebRoomRef) : SampleSource
    data class Playlist(val id: String, val nomination: AppleMusicWebItem? = null,
        val verifiedStyle: String? = null) : SampleSource
}
private data class SamplePage(val source: SampleSource, val cursor: String? = null)
internal class SampleExchangeLimit : IOException()
private class StopSample : IOException()

/** Counts physical exchanges including anonymous token fetches and retries. */
internal class AmsEditorialSampleExchange(
    private val exchange: AppleMusicWebExchange,
    maxExchanges: Int = MAX_HTTP_EXCHANGES,
) : AppleMusicWebExchange {
    private var remaining = maxExchanges
    override suspend fun get(host: AppleMusicWebHost, path: String, parameters: Map<String, String>,
        headers: Map<String, String>, maxBytes: Int): AppleMusicWebHttpResponse {
        if (remaining == 0) throw SampleExchangeLimit()
        remaining--
        return exchange.get(host, path, parameters, headers, maxBytes)
    }
}

internal fun AppleMusicWebItem.isOfficialPlaylist(market: String): Boolean {
    val credit = artistName?.trim()?.lowercase(Locale.ROOT) ?: return false
    return storefront == market && kind == AppleMusicWebKind.PLAYLIST && id.matches(playlistId) &&
        playlistType == "editorial" && (credit == "apple music" || credit.startsWith("apple music:") ||
            credit.startsWith("apple music ") || credit.endsWith(" apple music"))
}

private fun safeText(value: String?, maxLength: Int = 512): String? = value?.trim()
    ?.takeIf { it.isNotEmpty() && it.length <= maxLength && it.none(Char::isISOControl) && "://" !in it }

internal fun AppleMusicWebItem.sampleSong(): AppleMusicWebItem? {
    val cleanTitle = safeText(title) ?: return null
    val cleanArtist = safeText(artistName) ?: return null
    if (albumId != null && !albumId.matches(nativeId) || artistId != null && !artistId.matches(nativeId)) return null
    val verifiedUrl = appleMusicWebVerifiedStoreUrl(this)
    if (storeUrl != null && verifiedUrl == null) return null
    val urlAlbum = verifiedUrl?.let { URI(it).path.trim('/').split('/') }
        ?.takeIf { it.getOrNull(1) == "album" }?.last()
    if (urlAlbum != null && albumId != null && urlAlbum != albumId) return null
    return AppleMusicWebItem(
        id, kind, storefront, cleanTitle, artistName = cleanArtist, artistId = artistId,
        albumId = albumId ?: urlAlbum, albumName = safeText(albumName),
        artworkUrl = appleMusicWebArtworkUrl(artworkUrl, 192), storeUrl = verifiedUrl,
        isrc = isrc?.uppercase(Locale.ROOT)?.takeIf { it.matches(Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")) },
        releaseDate = releaseDate?.takeIf { it.matches(Regex("[0-9]{4}(-[0-9]{2}(-[0-9]{2})?)?")) },
        durationMillis = durationMillis?.takeIf { it in 1L..86_400_000L },
        discNumber = discNumber?.takeIf { it in 1..99 }, trackNumber = trackNumber?.takeIf { it in 1..999 },
        genreNames = genreNames.asSequence().mapNotNull { safeText(it, 128) }.distinct().take(16).toList(),
        // In-memory source metadata only; playback re-resolves the exact song under its own gate.
        previewUrl = appleMusicWebAudioPreviewUrl(previewUrl),
    )
}

internal fun AppleMusicWebItem.conflictsWith(other: AppleMusicWebItem): Boolean {
    fun conflict(a: Any?, b: Any?) = a != null && b != null && a != b
    return title != other.title || artistName != other.artistName ||
        conflict(artistId, other.artistId) || conflict(albumId, other.albumId) ||
        conflict(albumName, other.albumName) || conflict(isrc, other.isrc) ||
        conflict(discNumber, other.discNumber) || conflict(trackNumber, other.trackNumber) ||
        conflict(durationMillis, other.durationMillis)
}

/** Sample already materialized track pages, never a catalog scan or one request per song.
 * Stop at 1,200 unique candidates, 20 logical reads, 28 physical exchanges or 18 seconds. */
internal suspend fun collectAmsEditorialSample(catalog: AppleMusicWebCatalog, market: String): List<AppleMusicWebItem> {
    if (market != MARKET) return emptyList()
    val byId = linkedMapOf<String, AppleMusicWebItem>()
    val rejected = hashSetOf<String>()
    val usedPlaylists = hashSetOf<String>()
    val queue = ArrayDeque<SamplePage>()
    var remaining = MAX_LOGICAL_READS
    suspend fun <T> page(read: suspend () -> T): T? {
        if (remaining == 0) return null
        remaining--
        return try {
            read()
        } catch (_: SampleExchangeLimit) {
            throw StopSample()
        } catch (_: ProviderRequestDeniedException) {
            throw StopSample()
        } catch (failure: AppleMusicWebHttpException) {
            if (failure.status in setOf(401, 403, 429)) throw StopSample()
            null
        } catch (_: AppleMusicWebProtocolException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IOException) {
            null
        }
    }
    fun observe(rows: List<AppleMusicWebItem>) {
        for (raw in rows.take(100)) {
            if (raw.kind != AppleMusicWebKind.SONG || raw.storefront != market || !raw.id.matches(nativeId)) continue
            val id = raw.scopedId
            if (id in rejected) continue
            val song = raw.sampleSong()
            val old = byId[id]
            if (song == null || (old != null && old.conflictsWith(song))) {
                byId.remove(id)
                rejected += id
            } else if (old == null && byId.size < MAX_CANDIDATES) {
                byId[id] = song
            } else if (old != null && old.previewUrl == null && song.previewUrl != null) {
                byId[id] = old.copy(previewUrl = song.previewUrl)
            }
        }
    }
    // Exactly one source-issued continuation per source. New sources enter
    // before the continuations, so the first long playlist cannot fill the sample.
    fun continuation(at: SamplePage, cursor: String?) {
        if (at.cursor == null && cursor != null) queue += at.copy(cursor = cursor)
    }
    fun nominate(source: SampleSource.Playlist, firstPages: MutableList<SamplePage>) {
        if (source.id.matches(playlistId) && usedPlaylists.add(source.id)) firstPages += SamplePage(source)
    }
    try {
        withTimeoutOrNull(MAX_DURATION_MS) {
            val rooms = page { catalog.browseRooms(market) }.orEmpty()
            for (shelf in listOf(AppleMusicWebHomeShelf.TRENDING_SONGS, AppleMusicWebHomeShelf.BEST_NEW_SONGS)) {
                val room = resolveAppleMusicWebHomeRoom(rooms, market, shelf) ?: continue
                val result = page { catalog.roomContents(room, AppleMusicWebKind.SONG, limit = 100) } ?: continue
                observe(result.items)
                if (result.unresolvedReferences == 0)
                    continuation(SamplePage(SampleSource.Room(room)), result.nextCursor)
            }
            val directory = resolveAppleMusicWebHomeRoom(rooms, market, AppleMusicWebHomeShelf.UPDATED_PLAYLISTS)
                ?.let { page { catalog.roomContents(it, AppleMusicWebKind.PLAYLIST, limit = 25,
                    enrichPlaylistArtwork = false) } }
                ?.items.orEmpty().filter { it.isOfficialPlaylist(market) }.take(6)
            val firstPages = mutableListOf<SamplePage>()
            diverseStyles.forEachIndexed { index, style ->
                directory.getOrNull(index)?.let { nominate(SampleSource.Playlist(it.id, it), firstPages) }
                if (index < 12 - directory.size) {
                    amsStylePublicPlaylistCandidates(style, market).firstOrNull()?.let {
                        nominate(SampleSource.Playlist(it, verifiedStyle = style), firstPages)
                    }
                }
            }
            firstPages.asReversed().forEach(queue::addFirst)
            while (queue.isNotEmpty() && remaining > 0 && byId.size < MAX_CANDIDATES) {
                ensureActive()
                val at = queue.removeFirst()
                when (val source = at.source) {
                    is SampleSource.Room -> {
                        val result = page { catalog.roomContents(source.room, AppleMusicWebKind.SONG,
                            limit = 100, cursor = at.cursor) } ?: continue
                        observe(result.items)
                    }
                    is SampleSource.Playlist -> {
                        val result = page { catalog.editorialPlaylistPage(source.id, market, at.cursor) } ?: continue
                        if (at.cursor == null) {
                            val identity = result.identity ?: continue
                            if (!identity.isOfficialPlaylist(market) || identity.id != source.id) continue
                            if (source.verifiedStyle != null &&
                                !amsVerifiedSearchedStylePlaylist(identity, source.verifiedStyle, market)) continue
                            if (source.nomination != null && (identity.title != source.nomination.title ||
                                    identity.artistName != source.nomination.artistName)) continue
                        }
                        observe(result.songs)
                        continuation(at, result.nextCursor)
                    }
                }
            }
        }
    } catch (_: StopSample) {
        // Publish only received, validated rows. Empty or short samples are not exhaustive.
    }
    return byId.values.toList()
}

internal class AmsEditorialSampleCache(private val clockMs: () -> Long) {
    private data class Entry(val owner: ProviderPolicyGate, val lease: ProviderReadLease,
        val expiresAt: Long, val rows: List<AppleMusicWebItem>)
    private val mutex = Mutex()
    private var cached: Entry? = null

    suspend fun read(market: String, currentGate: () -> ProviderPolicyGate?,
        capture: suspend (ProviderPolicyGate) -> List<AppleMusicWebItem>): List<AppleMusicWebItem> {
        if (market != MARKET) return emptyList()
        val owner = currentGate() ?: return emptyList()
        val lease = ProviderReadLease.acquire(owner, listOf(editorial to ams)) ?: return emptyList()
        fun current() = currentGate() === owner && lease.isCurrent()
        // Provider revocation cancels active and waiting readers. Caller
        // cancellation is not swallowed or published as an empty cached capture.
        val read = ProviderQueryExecutor(owner).execute(editorial, ams) {
            mutex.withLock {
                if (!current()) return@withLock emptyList()
                val hit = cached?.takeIf { it.owner === owner && it.lease.isCurrent() && clockMs() < it.expiresAt }
                if (hit != null) return@withLock hit.rows
                cached = null
                val fresh = capture(owner)
                if (!current()) return@withLock emptyList()
                val ttl = if (fresh.size >= 1000) 5 * 60_000L else 60_000L
                cached = Entry(owner, lease, clockMs() + ttl, fresh)
                fresh
            }
        }
        return (read as? ProviderCallResult.Success)?.value.orEmpty().takeIf { current() }.orEmpty()
    }
}

private val processSample = AmsEditorialSampleCache { System.nanoTime() / 1_000_000L }
private val sampleHttp by lazy { KtorAppleMusicWebExchange() }

/** Explicit source-only playlist caller. No database or network on cached repeats. */
@Suppress("UNUSED_PARAMETER")
internal suspend fun activeAmsSmartPlaylistSample(context: Context, market: String): List<AppleMusicWebItem> =
    withContext(Dispatchers.IO) {
        processSample.read(market, ProviderRuntime::gateOrNull) { owner ->
            val transport = AppleMusicWebPolicyTransport(
                exchange = AmsEditorialSampleExchange(sampleHttp),
                admission = RateLimitedProviderTransport { owner.takeIf { ProviderRuntime.gateOrNull() === it } },
            )
            collectAmsEditorialSample(AppleMusicWebCatalog(transport), market)
        }
    }
