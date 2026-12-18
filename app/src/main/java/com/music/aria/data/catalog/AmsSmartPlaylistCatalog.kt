package com.music.aria.data.catalog

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.catalog.provider.applemusicweb.appleMusicWebAudioPreviewUrl
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCachedReadAccess
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderReadLease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.net.URI
import java.text.Normalizer
import java.util.Locale

/** Local, passive evidence from previously admitted AMS album responses.
 * It does not turn a provider key into a canonical ID, a score or a stream. */
internal class AmsSmartPlaylistCatalog(
    private val db: CanonicalCatalogDatabase,
    private val access: ProviderCachedReadAccess = ProviderCachedReadAccess(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    internal data class Snapshot(
        val albums: List<AppleMusicWebAlbum>,
        /** The verified native response offered a sample. It must be rechecked before playback. */
        val previewTrackIds: Set<String>,
        val budgetExceeded: Boolean,
    )

    @Serializable
    private data class Stored(
        val album: AppleMusicWebItem,
        val tracks: List<AppleMusicWebItem>,
        val artists: List<AppleMusicWebItem>,
        val previewTrackIds: Set<String>,
    ) {
        fun album() = AppleMusicWebAlbum(album, tracks, artists, possiblyTruncated = false)
    }

    private val dao get() = db.amsSmartPlaylistCatalogDao()

    /** Not a network fetch. The original native request still owns its admission. */
    suspend fun remember(album: AppleMusicWebAlbum, sourceCurrent: () -> Boolean = { true }) =
        withContext(Dispatchers.IO) {
            val gate = access.currentGateOrNull()
            val lease = ProviderReadLease.acquire(gate, listOf(CAPABILITY to AMS)) ?: return@withContext
            fun current() = access.currentGateOrNull() === gate && lease.isCurrent() && sourceCurrent()
            if (!current()) return@withContext
            val safe = sanitize(album) ?: return@withContext
            val payload = JSON.encodeToString(Stored.serializer(), safe)
            val bytes = payload.encodeToByteArray().size.takeIf { it in 1..MAX_ALBUM_BYTES } ?: return@withContext
            val now = clockMs().takeIf { it >= 0 } ?: return@withContext
            val albumId = safe.album.id
            val market = safe.album.storefront
            val genres = safe.tracks.flatMap { it.genreNames }.mapNotNull(::genreKey).distinct()
                .map { AmsSmartPlaylistGenreEntity(market, it, albumId) }
            try {
                db.withTransaction {
                    if (!current()) throw Revoked()
                    dao.pruneExpired(earliest(now), now)
                    val exactMembers = safe.tracks.joinToString("|", prefix = "|", postfix = "|") { it.id }
                    dao.rememberAlbum(AmsSmartPlaylistAlbumEntity(
                        market, albumId, now, safe.tracks.size, bytes, payload, exactMembers,
                    ))
                    dao.clearGenres(market, albumId)
                    if (genres.isNotEmpty()) dao.rememberGenres(genres)
                    val headers = dao.retentionHeaders(MAX_STORED_ALBUMS + 1)
                    val keep = withinBudget(headers, MAX_STORED_ALBUMS, MAX_STORED_TRACKS, MAX_STORED_BYTES).size
                    if (headers.size > keep) dao.pruneOverflow(keep)
                    if (!current()) throw Revoked()
                }
            } catch (_: Revoked) {
                // Drop stale evidence without interfering with the native detail result.
            } catch (_: SQLiteException) {
                // This optional cache must not fail a successful provider read.
            }
        }

    /** An exact genre narrows album reads; returned albums retain every track
     * so callers can still prove edition membership and apply their own song predicate. */
    suspend fun read(exactGenre: String? = null, storefront: String = "br"): Snapshot =
        withContext(Dispatchers.IO) {
            if (!MARKET.matches(storefront)) return@withContext EMPTY
            val genre = exactGenre?.let { genreKey(it) ?: return@withContext EMPTY }
            val gate = access.currentGateOrNull() ?: return@withContext EMPTY
            val snapshot = access.read(CAPABILITY, AMS, EMPTY) load@{
                val now = clockMs().takeIf { it >= 0 } ?: return@load EMPTY
                val (rows, limited) = db.withTransaction {
                    val limit = MAX_READ_ALBUMS + 1
                    val headers = if (genre == null) dao.headers(storefront, earliest(now), now, limit)
                    else dao.headersForGenre(storefront, genre, earliest(now), now, limit)
                    val selected = withinBudget(headers, MAX_READ_ALBUMS, MAX_READ_TRACKS, MAX_READ_BYTES)
                    val byId = if (selected.isEmpty()) emptyMap() else dao.payloads(
                        storefront, selected.map { it.albumId }, MAX_ALBUM_BYTES,
                    ).associateBy { it.albumId }
                    // SQL's IN order has no meaning. Preserve the bounded recency order.
                    selected.mapNotNull { byId[it.albumId] } to (headers.size > selected.size)
                }
                val safe = rows.mapNotNull { row ->
                    val value = try { JSON.decodeFromString(Stored.serializer(), row.payload) }
                    catch (_: SerializationException) { return@mapNotNull null }
                    if (value.album.storefront != row.storefront || value.album.id != row.albumId ||
                        value.tracks.size != row.trackCount) return@mapNotNull null
                    val revalidated = sanitize(value.album()) ?: return@mapNotNull null
                    val trackIds = revalidated.tracks.mapTo(hashSetOf()) { it.scopedId }
                    if (value.previewTrackIds.any { it !in trackIds }) return@mapNotNull null
                    revalidated.copy(previewTrackIds = value.previewTrackIds)
                }
                Snapshot(safe.map { it.album() }, safe.flatMap { it.previewTrackIds }.toSet(), limited)
            }
            if (access.currentGateOrNull() === gate) snapshot else EMPTY
        }

    /** One explicit metadata rating can retain its verified, already cached
     * album membership. Multiple admitted parents cause no pin. */
    suspend fun readKnownSongAlbum(market: String, songId: String): Snapshot = withContext(Dispatchers.IO) {
        if (!MARKET.matches(market) || !NATIVE_ID.matches(songId)) return@withContext EMPTY
        val gate = access.currentGateOrNull() ?: return@withContext EMPTY
        val snapshot = access.read(CAPABILITY, AMS, EMPTY) known@{
            val now = clockMs().takeIf { it >= 0 } ?: return@known EMPTY
            val row = db.withTransaction {
                val id = dao.albumIdsForKnownSong(market, "|$songId|", earliest(now), now).singleOrNull()
                    ?: return@withTransaction null
                dao.payloads(market, listOf(id), MAX_ALBUM_BYTES).singleOrNull()
            } ?: return@known EMPTY
            val stored = try { JSON.decodeFromString(Stored.serializer(), row.payload) }
                catch (_: SerializationException) { return@known EMPTY }
            val album = sanitize(stored.album())?.album() ?: return@known EMPTY
            if (album.identity.storefront != market || album.identity.id != row.albumId ||
                album.tracks.size != row.trackCount || album.tracks.none { it.id == songId } ||
                stored.previewTrackIds.any { key -> album.tracks.none { it.scopedId == key } }) return@known EMPTY
            Snapshot(listOf(album), stored.previewTrackIds, false)
        }
        if (access.currentGateOrNull() === gate) snapshot else EMPTY
    }

    /** Verify before persisting/after decoding; construct an explicit whitelist rather than copying a web response.
     * In particular, neither an artwork link nor a preview URL, cookie, path or rating can enter these rows. */
    private fun sanitize(source: AppleMusicWebAlbum): Stored? {
        val album = source.identity
        val market = album.storefront
        val tracks = source.tracks
        if (source.possiblyTruncated || album.kind != AppleMusicWebKind.ALBUM || !album.valid(market) ||
            album.trackCount != tracks.size || tracks.size !in 1..MAX_ALBUM_TRACKS ||
            source.artists.size > MAX_ARTISTS || source.artists.any {
                it.kind != AppleMusicWebKind.ARTIST || !it.valid(market)
            } || source.artists.map { it.id }.distinct().size != source.artists.size
        ) return null
        val ids = hashSetOf<String>()
        val positions = hashSetOf<Pair<Int, Int>>()
        val previews = linkedSetOf<String>()
        val members = tracks.map { song ->
            if (song.kind != AppleMusicWebKind.SONG || !song.valid(market) ||
                safeLabel(song.artistName) == null || !ids.add(song.id) ||
                (song.albumName?.isNotBlank() == true && safeLabel(song.albumName) == null)) return null
            val disc = song.discNumber?.takeIf { it in 1..99 } ?: return null
            val track = song.trackNumber?.takeIf { it in 1..999 } ?: return null
            if (!positions.add(disc to track)) return null
            val linkedParent = nativeUrlParent(song)
            if ((song.albumId != null && song.albumId != album.id) ||
                (linkedParent != null && linkedParent != album.id)) return null
            if (appleMusicWebAudioPreviewUrl(song.previewUrl) != null) previews += song.scopedId
            song.clean(
                // Preserve an independently verified source edge without retaining a URL.
                albumId = song.albumId ?: linkedParent,
                genres = song.genreNames.asSequence().filter { genreKey(it) != null }.distinct().take(16).toList(),
            )
        }
        return Stored(album.clean(), members, source.artists.map { it.clean() }, previews)
    }

    private fun AppleMusicWebItem.valid(market: String) = MARKET.matches(market) && storefront == market &&
        NATIVE_ID.matches(id) && safeLabel(title) != null && (artistId == null || NATIVE_ID.matches(artistId))

    private fun AppleMusicWebItem.clean(albumId: String? = null, genres: List<String> = emptyList()) =
        AppleMusicWebItem(
            id = id, kind = kind, storefront = storefront, title = title,
            artistName = safeLabel(artistName), artistId = artistId?.takeIf(NATIVE_ID::matches),
            albumId = albumId, isrc = com.music.aria.data.catalog.identity.IsrcNormalizer.normalize(isrc),
            releaseDate = releaseDate?.takeIf { it.matches(DATE) },
            trackCount = trackCount?.takeIf { it in 1..MAX_ALBUM_TRACKS },
            isSingle = isSingle, isCompilation = isCompilation,
            durationMillis = durationMillis?.takeIf { it in 1L..86_400_000L },
            discNumber = discNumber, trackNumber = trackNumber,
            genreNames = genres, albumName = safeLabel(albumName),
        )

    private fun nativeUrlParent(song: AppleMusicWebItem): String? {
        val raw = song.storeUrl?.takeIf { it.length <= 2048 } ?: return null
        val uri = try { URI(raw) } catch (_: java.net.URISyntaxException) { return null }
        if (uri.scheme != "https" || uri.host != "music.apple.com" || uri.userInfo != null ||
            uri.port != -1 || uri.fragment != null || uri.rawQuery != "i=${song.id}") return null
        val path = uri.path.orEmpty().trim('/').split('/')
        if (path.size < 3 || path[0] != song.storefront || path[1] != "album") return null
        return path.last().takeIf(NATIVE_ID::matches)
    }

    private class Revoked : RuntimeException()

    companion object {
        private val AMS = BuiltInProviderKeys.APPLE_MUSIC_WEB
        private val CAPABILITY = ProviderCapability.EDITORIAL_DISCOGRAPHY
        private val EMPTY = Snapshot(emptyList(), emptySet(), false)
        private val MARKET = Regex("[a-z]{2}")
        private val NATIVE_ID = Regex("[1-9][0-9]{0,11}")
        private val DATE = Regex("\\d{4}(-\\d{2}(-\\d{2})?)?")
        private val SPACE = Regex("\\s+")
        private val JSON = Json { ignoreUnknownKeys = false; encodeDefaults = false }
        private const val MAX_AGE_MS = 30L * 24L * 60L * 60L * 1_000L
        private const val MAX_ARTISTS = 32
        private const val MAX_ALBUM_TRACKS = 250
        private const val MAX_ALBUM_BYTES = 192_000
        internal const val MAX_STORED_ALBUMS = 192
        internal const val MAX_STORED_TRACKS = 4_800
        internal const val MAX_STORED_BYTES = 4_000_000
        internal const val MAX_READ_ALBUMS = MAX_STORED_ALBUMS
        internal const val MAX_READ_TRACKS = 1_500
        internal const val MAX_READ_BYTES = 1_200_000

        private fun earliest(now: Long) = (now - MAX_AGE_MS).coerceAtLeast(0)
        private fun safeLabel(value: String?) = value?.takeIf {
            it.isNotBlank() && it.length <= 512 && !it.contains("://") && it.none(Char::isISOControl)
        }

        internal fun genreKey(value: String): String? = safeLabel(value)
            ?.let { Normalizer.normalize(it.trim(), Normalizer.Form.NFC).replace(SPACE, " ").lowercase(Locale.ROOT) }
            ?.takeIf { it.length in 1..100 }

        /** Snapshot budgets count full decoded album inventories, not just matching results. */
        internal fun withinBudget(
            rows: List<AmsSmartPlaylistAlbumHeader>, albums: Int, tracks: Int, bytes: Int,
        ): List<AmsSmartPlaylistAlbumHeader> {
            var trackCount = 0
            var byteCount = 0
            return rows.take(albums).takeWhile { row ->
                if (row.trackCount !in 1..MAX_ALBUM_TRACKS || row.payloadBytes !in 1..MAX_ALBUM_BYTES ||
                    row.trackCount > tracks - trackCount || row.payloadBytes > bytes - byteCount) false
                else {
                    trackCount += row.trackCount
                    byteCount += row.payloadBytes
                    true
                }
            }
        }

        fun get(context: Context) = AmsSmartPlaylistCatalog(CanonicalCatalogDatabase.get(context.applicationContext))
    }
}
