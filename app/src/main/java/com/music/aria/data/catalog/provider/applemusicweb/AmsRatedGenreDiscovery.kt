package com.music.aria.data.catalog.provider.applemusicweb

import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderRequestDeniedException
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.RateLimitedProviderTransport
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.Locale

internal const val AMS_RATED_GENRE_MAX_ALBUMS = 10
private const val MAX_HTTP_EXCHANGES = 24
private const val MAX_MILLIS = 18_000L
private const val MAX_ROWS = 600

// Public Apple Music Brasil playlists, not a genre assertion. Each exact
// resource, editorial ownership and title is verified again before use.
private val kPopEditorial = linkedMapOf(
    "pl.48229b41bbfc47d7af39dae8e8b5276e" to setOf("kpopwrld", "a-list: k-pop"),
    "pl.6a3c854a49a542739e5d57291b27e122" to setOf("k-pop: essenciais", "k-pop essentials"),
    "pl.161503b34ff7441a949c81bd19525b35" to setOf("k-pop: hits de 2025", "k-pop hits: 2025", "k-pop hits of 2025"),
)

private class StopRatedDiscovery : IOException()

private fun completeRatedDiscoveryAlbum(
    album: AppleMusicWebAlbum,
    id: String,
    market: String,
    sampled: Map<String, AppleMusicWebItem>,
): AppleMusicWebAlbum? {
    val identity = album.identity
    if (identity.id != id || identity.storefront != market || identity.kind != AppleMusicWebKind.ALBUM ||
        album.possiblyTruncated || identity.trackCount != album.tracks.size || album.tracks.size !in 1..250) return null
    val memberIds = hashSetOf<String>()
    val positions = hashSetOf<Pair<Int, Int>>()
    var hasNominatedMember = false
    val provedTracks = album.tracks.map { member ->
        val clean = member.sampleSong() ?: return null
        val disc = clean.discNumber ?: return null
        val position = clean.trackNumber ?: return null
        if (clean.kind != AppleMusicWebKind.SONG || clean.storefront != market ||
            (clean.albumId != null && clean.albumId != id) ||
            !memberIds.add(clean.id) || !positions.add(disc to position)) return null
        val corroborated = sampled[member.scopedId]?.takeIf {
            it.albumId == id && it.trackNumber == position && it.discNumber == disc &&
                !it.conflictsWith(member)
        }
        if (corroborated != null) hasNominatedMember = true
        // Preserve exact track-level evidence that the same public song
        // endpoint supplied, but never replace the album member's genre.
        if (member.genreNames.isEmpty() && !corroborated?.genreNames.isNullOrEmpty())
            member.copy(genreNames = requireNotNull(corroborated).genreNames)
        else member
    }
    return album.copy(tracks = provedTracks).takeIf { hasNominatedMember }
}

/**
 * Explicit online rating/genre evaluation only. Fetch public native genre
 * track pages and selected complete album roots, never archives or individual
 * songs. The chooser performs local-only evidence reads and cannot introduce
 * any album ID that was not independently present in the source pages.
 */
internal suspend fun collectAmsRatedGenreAlbums(
    catalog: AppleMusicWebCatalog,
    market: String,
    genre: String?,
    maxDurationMs: Long = MAX_MILLIS,
    choose: suspend (List<AppleMusicWebItem>) -> List<String>,
): List<AppleMusicWebAlbum> {
    if (market != "br") return emptyList()
    val rows = linkedMapOf<String, AppleMusicWebItem>()
    val conflicts = hashSetOf<String>()
    val albums = mutableListOf<AppleMusicWebAlbum>()
    suspend fun <T> read(action: suspend () -> T): T? {
        currentCoroutineContext().ensureActive()
        return try {
            action()
        } catch (_: SampleExchangeLimit) {
            throw StopRatedDiscovery()
        } catch (_: ProviderRequestDeniedException) {
            throw StopRatedDiscovery()
        } catch (failure: AppleMusicWebHttpException) {
            if (failure.status in setOf(401, 403, 429)) throw StopRatedDiscovery()
            null
        } catch (_: AppleMusicWebProtocolException) {
            null
        } catch (_: IOException) {
            null
        }
    }
    fun observe(incoming: List<AppleMusicWebItem>) {
        for (raw in incoming.take(100)) {
            val id = raw.scopedId
            if (id in conflicts || raw.kind != AppleMusicWebKind.SONG || raw.storefront != market) continue
            val checked = raw.sampleSong()
            val old = rows[id]
            if (checked == null || (old != null && old.conflictsWith(checked))) {
                rows.remove(id)
                conflicts += id
            } else if (old == null && rows.size < MAX_ROWS) {
                rows[id] = checked
            } else if (old != null && old.albumId == null && checked.albumId != null) {
                rows[id] = checked
            }
        }
    }
    try {
        withTimeoutOrNull(maxDurationMs) {
            if (genre == "k-pop") {
                val continuations = mutableListOf<Pair<String, String>>()
                for ((id, titles) in kPopEditorial) {
                    val page = read { catalog.editorialPlaylistPage(id, market) } ?: continue
                    val identity = page.identity ?: continue
                    val title = identity.title.trim().lowercase(Locale.ROOT)
                    val credit = identity.artistName?.trim()?.lowercase(Locale.ROOT)
                    if (identity.id != id || !identity.isOfficialPlaylist(market) || title !in titles ||
                        credit !in setOf("apple music: k-pop", "apple music k-pop")) continue
                    observe(page.songs)
                    page.nextCursor?.let { continuations += id to it }
                }
                for ((id, cursor) in continuations.take(1)) {
                    read { catalog.editorialPlaylistPage(id, market, cursor) }?.let { observe(it.songs) }
                }
            }
            val match = if (genre == null) null else {
                val genres = read { catalog.genres(market) }.orEmpty()
                genres.filter { it.storefront == market && it.title.trim().lowercase(Locale.ROOT) == genre }
                    .distinctBy { it.id }.singleOrNull()
                    ?: resolveAppleMusicWebCanonicalGenre(genres, market, genre)
            }
            // Rating-only, nonmandatory genre, or no unambiguous matching
            // directory label: browse public general editorial, never search
            // by private backup metadata or interpret labels as track genre.
            val rooms = read { catalog.browseRooms(market, match?.id) }.orEmpty()
            if (match == null) {
                val featured = resolveAppleMusicWebHomeRoom(rooms, market, AppleMusicWebHomeShelf.UPDATED_PLAYLISTS)
                val nominations = featured?.let { room ->
                    read { catalog.roomContents(room, AppleMusicWebKind.PLAYLIST, limit = 25,
                        enrichPlaylistArtwork = false) }
                }?.items.orEmpty().filter { it.isOfficialPlaylist(market) }.take(3)
                for (nomination in nominations) {
                    val loaded = read { catalog.editorialPlaylistPage(nomination.id, market) } ?: continue
                    val official = loaded.identity ?: continue
                    if (official.isOfficialPlaylist(market) && official.id == nomination.id &&
                        official.title == nomination.title && official.artistName == nomination.artistName) {
                        observe(loaded.songs)
                    }
                }
            }
            for (shelf in listOf(AppleMusicWebHomeShelf.TRENDING_SONGS, AppleMusicWebHomeShelf.BEST_NEW_SONGS)) {
                val room = resolveAppleMusicWebHomeRoom(rooms, market, shelf, genreId = match?.id) ?: continue
                read { catalog.roomContents(room, AppleMusicWebKind.SONG, limit = 100) }?.let { observe(it.items) }
            }
            val approvedRoots = rows.values.mapNotNullTo(hashSetOf()) { it.albumId }
            if (approvedRoots.isEmpty()) return@withTimeoutOrNull
            val nominations = choose(rows.values.toList()).distinct().filter { it in approvedRoots }.take(AMS_RATED_GENRE_MAX_ALBUMS)
            for (id in nominations) {
                val outcome = read { catalog.albumOutcome(id, market, followTrackPages = false) }
                val complete = (outcome as? AppleMusicWebOutcome.Complete)?.value ?: continue
                completeRatedDiscoveryAlbum(complete, id, market, rows)?.let(albums::add)
            }
        }
    } catch (_: StopRatedDiscovery) {
        // Only albums independently received and validated in this attempt survive.
    }
    return albums
}

private val genreHttp by lazy { KtorAppleMusicWebExchange() }

internal suspend fun discoverAmsRatedGenreAlbums(
    owner: ProviderPolicyGate,
    market: String,
    genre: String?,
    choose: suspend (List<AppleMusicWebItem>) -> List<String>,
): List<AppleMusicWebAlbum> = collectAmsRatedGenreAlbums(
    AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
        exchange = AmsEditorialSampleExchange(genreHttp, MAX_HTTP_EXCHANGES),
        admission = RateLimitedProviderTransport { owner.takeIf { ProviderRuntime.gateOrNull() === it } },
    )), market, genre, choose = choose,
)
