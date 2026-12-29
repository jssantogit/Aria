package com.music.aria.ui

import kotlinx.coroutines.sync.withLock

import android.content.Context
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.*
import com.music.aria.data.catalog.metadata.safeAppleArtwork
import com.music.aria.ui.screens.appleMusicWebVerifiedStoreUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Native AMS identity, never an iTunes ID or a MediaAsset. */
internal data class AppleMusicWebNativeRoute(
    val storefront: String, val kind: AppleMusicWebKind, val id: String,
) {
    val browseId: String get() = "apple_music_web:" + storefront + ":" + kind.identityType + ":" + id
    companion object {
        fun parse(browseId: String?): AppleMusicWebNativeRoute? {
            val fields = browseId?.split(':') ?: return null
            if (fields.size != 4 || fields[0] != "apple_music_web" ||
                !fields[1].matches(Regex("[a-z]{2}"))) return null
            val kind = when (fields[2]) {
                "album" -> AppleMusicWebKind.ALBUM
                "artist" -> AppleMusicWebKind.ARTIST
                "playlist" -> AppleMusicWebKind.PLAYLIST
                else -> return null
            }
            val valid = if (kind == AppleMusicWebKind.PLAYLIST)
                fields[3].matches(Regex("pl\\.[A-Za-z0-9-]{6,120}"))
            else fields[3].matches(Regex("[1-9][0-9]{0,11}"))
            if (!valid) return null
            return AppleMusicWebNativeRoute(fields[1],kind,fields[3])
        }
    }
}

internal sealed interface AppleMusicWebNativeDetail {
    data class Album(val value: AppleMusicWebAlbum) : AppleMusicWebNativeDetail
    data class Artist(val value: AppleMusicWebArtist) : AppleMusicWebNativeDetail
    data class Playlist(val value: AppleMusicWebPlaylist) : AppleMusicWebNativeDetail
}

/** Accept recording length only from the exact source-owned song, never from the sample player. */
internal fun amsPreviewRecordingDuration(key: String, item: AppleMusicWebItem?): Long? =
    item?.takeIf { amsSongStorefront(key) != null && it.scopedId == key && it.kind == AppleMusicWebKind.SONG }
        ?.durationMillis?.takeIf { it > 0L }

/** Exact artist-view membership may supply a missing child artist ID, never contradict one. */
internal fun amsArtistSearchProduct(artist: CatalogSearchItem, item: AppleMusicWebItem, expected: AppleMusicWebKind): CatalogSearchItem? {
    val identity = artist.identity
    if (identity.provider != BuiltInProviderKeys.APPLE_MUSIC_WEB || identity.kind != CatalogSearchKind.ARTIST ||
        item.storefront != identity.storefront || item.kind != expected ||
        item.kind !in setOf(AppleMusicWebKind.SONG,AppleMusicWebKind.ALBUM) ||
        !item.id.matches(Regex("[1-9][0-9]{0,11}")) || item.title.isBlank() ||
        (item.artistId != null && item.artistId != identity.nativeId)) return null
    val kind = if (item.kind == AppleMusicWebKind.SONG) CatalogSearchKind.TRACK else CatalogSearchKind.ALBUM
    return CatalogSearchItem(CatalogNativeIdentity(identity.provider,kind,item.id,item.storefront),
        item.title,item.artistName ?: artist.title,artworkUrl=item.artworkUrl,storeUrl=item.storeUrl,
        artistNativeId=identity.nativeId,albumNativeId=item.albumId,releaseDate=item.releaseDate,
        durationMs=item.durationMillis,recordingIsrc=item.isrc.takeIf { kind == CatalogSearchKind.TRACK },
        hasAudioPreview=kind == CatalogSearchKind.TRACK &&
            appleMusicWebAudioPreviewUrl(item.previewUrl) != null)
}

internal fun amsSongStorefront(key: String?): String? =
    key?.let { Regex("^apple_music_web:([a-z]{2}):song:([1-9][0-9]{0,11})$").matchEntire(it) }
        ?.groupValues?.get(1)

internal fun appleMusicWebGenreSupported(tag: String): Boolean = amsSupportsEditorialTag(tag) ||
    com.music.aria.data.catalog.metadata.amsNativeGenreId(tag) != null

/** Only a verified song URL containing the exact song query proves the
 * album link. Do not guess from names, genre labels or track artwork. */
private fun amsStyleSongUrlAlbumId(song: AppleMusicWebItem, market: String): String? {
    if (song.kind != AppleMusicWebKind.SONG || song.storefront != market) return null
    val uri = appleMusicWebVerifiedStoreUrl(song)?.let { java.net.URI(it) } ?: return null
    val fields = uri.path.trim('/').split('/')
    if (fields.getOrNull(1) != "album") return null
    return fields.last()
}

internal fun amsStyleSongAlbumId(song: AppleMusicWebItem, market: String): String? =
    amsStyleSongUrlAlbumId(song,market)?.takeIf { song.albumId == null || song.albumId == it }

/** Keep observations until the song-to-album linkage is validated. A
 * second response may supply missing fields but cannot contradict identity. */
internal fun amsStyleVerifiedSongRows(songs: List<AppleMusicWebItem>, market: String): List<AppleMusicWebItem> =
    songs.filter { it.kind == AppleMusicWebKind.SONG && it.storefront == market &&
        amsSongStorefront(it.scopedId) == market }.groupBy { it.scopedId }.values.flatMap { rows ->
        // Keep URL evidence even when an explicit albumId contradicts it.
        // Filtering that row out first would silently hide the contradiction.
        val album = rows.mapNotNull { amsStyleSongUrlAlbumId(it,market) }.distinct()
            .singleOrNull() ?: return@flatMap emptyList()
        if (rows.any { !it.albumId.isNullOrBlank() && it.albumId != album } ||
            rows.mapNotNull { it.isrc?.trim()?.takeIf(String::isNotEmpty) }.distinct().size > 1 ||
            rows.mapNotNull { it.title.trim().takeIf(String::isNotEmpty) }.distinct().size > 1 ||
            rows.mapNotNull { it.artistName?.trim()?.takeIf(String::isNotEmpty) }.distinct().size > 1 ||
            rows.mapNotNull { it.artistId?.takeIf(String::isNotBlank) }.distinct().size > 1)
            return@flatMap emptyList()
        rows.filter { amsStyleSongAlbumId(it,market) == album }
    }

/** A matching track proves that its containing album has a matching track,
 * not that every track on the album belongs to the style. */
internal fun amsStyleTrackAlbumIds(songs: List<AppleMusicWebItem>, market: String, tag: String): List<String> =
    if (tag !in amsEditorialStyleParents) emptyList() else amsStyleVerifiedSongRows(songs,market).asSequence()
        .filter { it.genreNames.any { label -> appleMusicWebGenreNameMatches(label,tag) } }
        .mapNotNull { amsStyleSongAlbumId(it,market) }.distinct().toList()

/** Search ranking nominates IDs, but only an exact album-owned label or
 * an exact linked track can authorize membership of the style shelf. */
internal fun amsStyleAlbumLabelIds(albums: List<AppleMusicWebItem>, market: String, tag: String): List<String> =
    if (tag !in amsEditorialStyleParents) emptyList() else albums.asSequence()
        .filter { it.kind == AppleMusicWebKind.ALBUM && it.storefront == market &&
            AppleMusicWebNativeRoute.parse(it.scopedId) != null &&
            it.genreNames.any { label -> appleMusicWebGenreNameMatches(label,tag) } }
        .map { it.id }.distinct().toList()

internal fun amsStyleSupplementalAlbumIds(
    songs: List<AppleMusicWebItem>, albumSearch: List<AppleMusicWebItem>,
    market: String, alreadyRequested: Set<String>,
): List<String> {
    val fromSearch = albumSearch.asSequence().filter { it.kind == AppleMusicWebKind.ALBUM &&
        it.storefront == market && AppleMusicWebNativeRoute.parse(it.scopedId) != null }.map { it.id }
    val fromSongs = amsStyleVerifiedSongRows(songs,market).asSequence().mapNotNull { amsStyleSongAlbumId(it,market) }
    // Alternate sources so one ranked result list cannot starve the other.
    val a = fromSearch.distinct().filterNot { it in alreadyRequested }.toList()
    val b = fromSongs.distinct().filterNot { it in alreadyRequested }.toList()
    return (0 until maxOf(a.size,b.size)).asSequence()
        .flatMap { index -> sequenceOf(a.getOrNull(index),b.getOrNull(index)).filterNotNull() }
        .distinct().take(50).toList()
}

internal const val AMS_STYLE_METADATA_TARGET = 12

/** Discovery budget is measured on admitted albums, not raw search hits. */
internal fun amsStyleNeedsTrackDiscovery(
    songs: List<AppleMusicWebItem>, market: String, tag: String, albums: List<AppleMusicWebItem>,
): Boolean = (amsStyleTrackAlbumShelf(amsStyleTrackAlbumIds(songs,market,tag),market,albums)
    ?.items?.size ?: 0) < AMS_STYLE_METADATA_TARGET ||
    (amsStyleSongShelf(songs,market,tag)?.items?.size ?: 0) < 12

internal fun amsStyleTrackAlbumShelf(ids: List<String>, market: String, albums: List<AppleMusicWebItem>,maxItems:Int=24): HomeShelf? {
    val byId = albums.asSequence().filter {
        it.kind == AppleMusicWebKind.ALBUM && it.storefront == market && it.title.isNotBlank()
    }.groupBy { it.id }
    val cards = ids.distinct().mapNotNull { id ->
        val observations = byId[id] ?: return@mapNotNull null
        val album = observations.first()
        // Search and exact metadata batches can legitimately differ in optional
        // artwork/genre fields. Contradictory identity facts cannot be hidden by
        // first-wins deduplication.
        if (observations.map { it.title.trim() }.distinct().size != 1 ||
            observations.mapNotNull { it.artistName?.trim()?.takeIf(String::isNotEmpty) }.distinct().size > 1 ||
            observations.mapNotNull { it.artistId?.takeIf(String::isNotBlank) }.distinct().size > 1 ||
            observations.mapNotNull { it.upc?.takeIf(String::isNotBlank) }.distinct().size > 1)
            return@mapNotNull null
        val route = AppleMusicWebNativeRoute.parse(album.scopedId) ?: return@mapNotNull null
        // Reuse available optional fields only after all identity observations agree.
        ShelfItem(title=album.title,subtitle=observations.firstNotNullOfOrNull {
                it.artistName?.takeIf(String::isNotBlank) }.orEmpty(),
            thumbnailUrl=observations.firstNotNullOfOrNull { appleMusicWebArtworkUrl(it.artworkUrl) },videoId=null,
            browseId=route.browseId,appleStoreUrl=observations.firstNotNullOfOrNull { appleMusicWebVerifiedStoreUrl(it) })
    }
    return cards.take(maxItems).takeIf { it.isNotEmpty() }?.let { HomeShelf("Álbuns do estilo",it, catalogRole = CatalogShelfRole.GENRE_STYLE_ALBUMS) }
}

/** Independent exact track labels and verified editorial playlist membership
 * are distinct evidence. Do not relabel an entire playlist as exact style. */
internal fun amsStyleSongShelf(songs: List<AppleMusicWebItem>, market: String, exactTag: String?): HomeShelf? {
    val cards = amsStyleVerifiedSongRows(songs,market).groupBy { it.scopedId }.values.mapNotNull { rows ->
        val item = rows.firstOrNull { row ->
            row.title.isNotBlank() && !row.artistName.isNullOrBlank() &&
                (exactTag == null || row.genreNames.any { appleMusicWebGenreNameMatches(it,exactTag) })
        } ?: return@mapNotNull null
        val url = appleMusicWebVerifiedStoreUrl(item) ?: return@mapNotNull null
        ShelfItem(title=item.title,subtitle=item.artistName.orEmpty(),
            thumbnailUrl=rows.firstNotNullOfOrNull { appleMusicWebArtworkUrl(it.artworkUrl) },
            videoId=null,browseId=item.scopedId,appleStoreUrl=url,
            hasAudioPreview=rows.any { appleMusicWebAudioPreviewUrl(it.previewUrl) != null },
            recordingDurationMs=rows.mapNotNull { it.durationMillis }.distinct().singleOrNull(),
            recordingIsrc=com.music.aria.data.catalog.identity.IsrcNormalizer.normalizeDistinct(rows.map { it.isrc }).singleOrNull())
    }
    val selected = if (exactTag == null) cards.take(24) else
        editorialDiversePrefix(cards,24) { editorialCreditKey(it.subtitle) }
    return selected.takeIf { it.isNotEmpty() }?.let {
        HomeShelf(if (exactTag == null) "Músicas das playlists" else "Músicas do estilo",it,
            catalogRole = if (exactTag == null) CatalogShelfRole.GENRE_PLAYLIST_SONGS else CatalogShelfRole.GENRE_STYLE_SONGS)
    }
}

internal fun amsStyleArtistShelf(artists: List<AppleMusicWebItem>, market: String, tag: String): HomeShelf? {
    val cards = artists.filter { it.kind == AppleMusicWebKind.ARTIST && it.storefront == market }
        .groupBy { it.scopedId }.values.mapNotNull { rows ->
            if (rows.map { it.title.trim() }.distinct().size != 1) return@mapNotNull null
            val artist = rows.firstOrNull { it.title.isNotBlank() &&
                it.genreNames.any { label -> appleMusicWebGenreNameMatches(label,tag) } } ?: return@mapNotNull null
            val route = AppleMusicWebNativeRoute.parse(artist.scopedId) ?: return@mapNotNull null
            ShelfItem(title=artist.title,subtitle="",thumbnailUrl=appleMusicWebArtworkUrl(artist.artworkUrl),
                videoId=null,browseId=route.browseId,appleStoreUrl=appleMusicWebVerifiedStoreUrl(artist))
        }
    return cards.take(24).takeIf { it.isNotEmpty() }?.let { HomeShelf("Artistas do estilo",it, catalogRole = CatalogShelfRole.GENRE_STYLE_ARTISTS) }
}

/** Coverage counts native identities, not repeated cards or arbitrary headings. */
internal data class AmsStyleCoverage(
    val albums: Set<String>, val songs: Set<String>, val artists: Set<String>,
    val releases: Set<String>, val sections: Int,
) {
    val needsEnrichment: Boolean get() = albums.size < 12 || songs.size < 12 ||
        artists.size < 8 || releases.size < 4 || sections < 5
}

/** Continue exact album discovery when artist diversity is still below its
 * floor, even if the album-count floor has already been reached. */
internal fun amsStyleNeedsAlbumDiscovery(albumCount: Int, artistCount: Int): Boolean =
    albumCount < AMS_STYLE_METADATA_TARGET || artistCount < 8

/** A search-nominated artist is displayable only when its own native metadata
 * independently confirms the exact style through the artist, a track or an album. */
internal fun amsArtistSearchCandidateHasExactStyleEvidence(
    identity: AppleMusicWebItem,
    latestRelease: AppleMusicWebItem?,
    topSongs: List<AppleMusicWebItem>,
    albums: List<AppleMusicWebItem>,
    singlesAndEps: List<AppleMusicWebItem>,
    featuredAlbums: List<AppleMusicWebItem>,
    tag: String,
    market: String,
): Boolean {
    if (identity.kind != AppleMusicWebKind.ARTIST || identity.storefront != market) return false
    val exactArtist = identity.genreNames.any { appleMusicWebGenreNameMatches(it,tag) }
    val exactSong = topSongs.any { row ->
        row.kind == AppleMusicWebKind.SONG && row.storefront == market &&
            (row.artistId == null || row.artistId == identity.id) &&
            row.genreNames.any { appleMusicWebGenreNameMatches(it,tag) }
    }
    val exactAlbum = (listOfNotNull(latestRelease) + albums + singlesAndEps + featuredAlbums).any { row ->
        row.kind == AppleMusicWebKind.ALBUM && row.storefront == market &&
            (row.artistId == null || row.artistId == identity.id) &&
            row.genreNames.any { appleMusicWebGenreNameMatches(it,tag) }
    }
    return exactArtist || exactSong || exactAlbum
}

internal fun amsArtistSimilarShelfHasExactStyleEvidence(
    identity: AppleMusicWebItem,
    similarRows: List<AppleMusicWebItem>,
    tag: String,
    market: String,
): Boolean {
    if (identity.kind != AppleMusicWebKind.ARTIST || identity.storefront != market) return false
    return similarRows.any { row ->
        val route = AppleMusicWebNativeRoute.parse(row.scopedId)
        row.id == identity.id && row.kind == AppleMusicWebKind.ARTIST &&
            row.storefront == market && route?.kind == AppleMusicWebKind.ARTIST &&
            route.storefront == market && route.id == identity.id &&
            row.genreNames.any { appleMusicWebGenreNameMatches(it,tag) }
    }
}

/** Optional artist-owned enrichment is not a prerequisite when existing
 * verified modules already satisfy every floor. Direct exact evidence still
 * has its original semantics; combined coverage is only a request budget. */
internal fun amsNeedsDirectArtistEnrichment(
    combined: AmsStyleCoverage,
    exactArtistCount: Int,
    exactReleaseCount: Int,
    hasExactAlbumEvidence: Boolean,
): Boolean = combined.needsEnrichment &&
    (exactArtistCount < 8 || exactReleaseCount < 4 || combined.sections < 5) &&
    (hasExactAlbumEvidence || exactArtistCount > 0)

/** Same normalization for the request budget and the actual native landing.
 * A shared heading is one module, and repeated identities cannot create an
 * extra artist-essential or playlist-track section. */
internal fun amsNormalizeStyleRails(rails: List<HomeShelf>, rejectedIds: Set<String>): List<HomeShelf> {
    val merged = rails.groupBy { it.title }.map { (heading, parts) ->
        HomeShelf(heading,parts.flatMap { it.items }.filterNot { it.browseId in rejectedIds }
            .distinctBy { it.browseId }.take(24), catalogRole = parts.mapNotNull { it.catalogRole }
            .distinct().singleOrNull() ?: amsGenreModuleRole(heading))
    }.filter { it.items.isNotEmpty() }
    val exactIds = merged.filter { it.title == "Músicas do estilo" }
        .flatMap { it.items }.mapNotNull { it.browseId }.toSet()
    val songs = merged.map { rail ->
        if (rail.title == "Músicas das playlists")
            rail.copy(items=rail.items.filterNot { it.browseId in exactIds })
        else rail
    }.filter { it.items.isNotEmpty() }
    val otherAlbumIds = songs.filterNot { it.title=="Essenciais dos artistas" }
        .flatMap { it.items }.mapNotNull { it.browseId }.toSet()
    val withoutEssentials = songs.map { rail ->
        if (rail.title=="Essenciais dos artistas")
            rail.copy(items=rail.items.filterNot { it.browseId in otherAlbumIds })
        else rail
    }.filter { it.items.isNotEmpty() }

    // One native album should not occupy multiple equivalent release/album
    // rails. Keep the most editorially specific placement first, while leaving
    // distinct semantic roles (for example exact style albums) untouched.
    val albumRolePriority = listOf(
        CatalogShelfRole.GENRE_PLAYLIST_RELEASES,
        CatalogShelfRole.GENRE_ARTIST_RELEASES,
        CatalogShelfRole.GENRE_PLAYLIST_ALBUMS,
    )
    val claimedAlbumIds = linkedSetOf<String>()
    val retainedAlbumIds = mutableMapOf<Int,Set<String>>()
    for (role in albumRolePriority) {
        for ((index,rail) in withoutEssentials.withIndex()) {
            if ((rail.catalogRole ?: amsGenreModuleRole(rail.title)) != role) continue
            val retained = rail.items.filter { card ->
                AppleMusicWebNativeRoute.parse(card.browseId)?.kind != AppleMusicWebKind.ALBUM ||
                    card.browseId?.let(claimedAlbumIds::add) == true
            }
            retainedAlbumIds[index] = retained.mapNotNull { it.browseId }.toSet()
        }
    }
    return withoutEssentials.mapIndexed { index,rail ->
        val retained = retainedAlbumIds[index] ?: return@mapIndexed rail
        rail.copy(items=rail.items.filter { card ->
            AppleMusicWebNativeRoute.parse(card.browseId)?.kind != AppleMusicWebKind.ALBUM ||
                card.browseId in retained
        })
    }.filter { it.items.isNotEmpty() }
}

internal fun amsStyleCoverage(shelves: List<HomeShelf>, market: String): AmsStyleCoverage {
    val albums = linkedSetOf<String>()
    val songs = linkedSetOf<String>()
    val artists = linkedSetOf<String>()
    val releases = linkedSetOf<String>()
    val releaseRoles = setOf(CatalogShelfRole.GENRE_RELEASES, CatalogShelfRole.GENRE_PLAYLIST_RELEASES,
        CatalogShelfRole.GENRE_ARTIST_RELEASES)
    val sectionIdentities = hashSetOf<Set<String>>()
    for (shelf in shelves) {
        val valid = linkedSetOf<String>()
        for (card in shelf.items) {
            if (card.videoId != null || card.title.isBlank()) continue
            val id = card.browseId ?: continue
            if (amsSongStorefront(id) == market) {
                songs += id
                valid += id
                continue
            }
            val route = AppleMusicWebNativeRoute.parse(id)?.takeIf { it.storefront == market } ?: continue
            valid += id
            when (route.kind) {
                AppleMusicWebKind.ALBUM -> {
                    albums += id
                    if ((shelf.catalogRole ?: amsGenreModuleRole(shelf.title)) in releaseRoles) releases += id
                }
                AppleMusicWebKind.ARTIST -> artists += id
                else -> Unit
            }
        }
        if (valid.isNotEmpty()) sectionIdentities += valid
    }
    return AmsStyleCoverage(albums, songs, artists, releases, sectionIdentities.size)
}

/** At most 25 exact linked album nominations per search page. Dates on songs
 * prioritize reads only; foreign, conflicting and already-read links never qualify. */
internal fun amsStyleRecentHydrationIds(
    songs: List<AppleMusicWebItem>, market: String, tag: String, today: java.time.LocalDate,
    hydrated: Set<String>, excluded: Set<String>,
): List<String> {
    val ids=amsStyleTrackAlbumIds(songs,market,tag).filterNot {
        it in hydrated || "apple_music_web:$market:album:$it" in excluded
    }
    val linked=amsStyleVerifiedSongRows(songs,market).groupBy { amsStyleSongAlbumId(it,market) }
    val cutoff=today.minusDays(180)
    val dated=ids.mapNotNull { id ->
        linked[id].orEmpty().mapNotNull { row ->
            row.releaseDate?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
        }.filter { it >= cutoff && it <= today }.maxOrNull()?.let { id to it }
    }.sortedByDescending { it.second }.map { it.first }
    return (dated + ids).distinct().take(25)
}

/** Recent broad search hits nominate native album IDs only. An exact
 * album genre label and its own recent date must still be established
 * before admission; neither search rank nor the linked track's date suffices. */
internal fun amsRecentBroadAlbumNominations(
    albums: List<AppleMusicWebItem>, songs: List<AppleMusicWebItem>,
    market: String, today: java.time.LocalDate, excluded: Set<String>, hydrated: Set<String>,
): List<String> {
    fun recent(row: AppleMusicWebItem): Boolean {
        val date=row.releaseDate?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() } ?: return false
        return date >= today.minusDays(180) && date <= today
    }
    val direct=amsStyleVerifiedLinkedAlbumIds(albums.filter(::recent),market)
    val linked=amsStyleVerifiedSongRows(songs,market).filter(::recent)
        .mapNotNull { amsStyleSongAlbumId(it,market) }.distinct()
    return (0 until maxOf(direct.size,linked.size)).flatMap { index ->
        listOfNotNull(direct.getOrNull(index),linked.getOrNull(index))
    }.distinct().filterNot { it in hydrated || "apple_music_web:$market:album:$it" in excluded }.take(25)
}

/** Artist-owned release views sometimes omit dates. Exact album hydration
 * can fill missing metadata but must never override an observed date or
 * conflicting identity. The source-proven artist relationship is retained. */
internal fun amsUndatedArtistReleaseHydrationIds(
    rows: List<AppleMusicWebItem>, market: String, excluded: Set<String>,
    limit: Int = 25,
): List<String> {
    val candidates = rows.filter { it.kind == AppleMusicWebKind.ALBUM && it.storefront == market }
        .groupBy { it.id }
        .filterValues { observations -> observations.all { it.releaseDate.isNullOrBlank() } }
    return amsStyleVerifiedLinkedAlbumIds(candidates.values.flatten(),market)
        .filterNot { "apple_music_web:$market:album:$it" in excluded }
        .take(limit.coerceIn(0,25))
}

/** Exact root genre and date, not the mere fact that a search hit was returned. */
internal fun amsRootRecentAlbumShelf(rows: List<AppleMusicWebItem>, market: String, tag: String,
    today: java.time.LocalDate): HomeShelf? {
    val exact = rows.filter { it.kind == AppleMusicWebKind.ALBUM && it.storefront == market &&
        AppleMusicWebNativeRoute.parse(it.scopedId) != null &&
        it.genreNames.any { label -> appleMusicWebGenreNameMatches(label,tag) } }.map { it.id }.distinct()
    return amsStyleRecentReleaseShelf(exact,market,rows,today,maxItems=rows.size)?.copy(catalogRole=CatalogShelfRole.GENRE_RELEASES)
}

internal fun amsArtistReleaseContinuationOrder(
    requests: List<Triple<String,AppleMusicWebArtistShelf,String>>,
): List<Triple<String,AppleMusicWebArtistShelf,String>> {
    val perArtist=requests.distinct().groupBy { it.first }.values
    return (0 until (perArtist.maxOfOrNull { it.size } ?: 0)).flatMap { index ->
        perArtist.mapNotNull { it.getOrNull(index) }
    }
}

/** Date is independent evidence: a popular or remastered old album is not a new release. */
internal fun amsStyleRecentReleaseShelf(
    ids: List<String>, market: String, albums: List<AppleMusicWebItem>,
    today: java.time.LocalDate = java.time.LocalDate.now(),
    heading: String = "Lançamentos",
    maxAgeDays: Long = 180,
    maxItems:Int=24,
): HomeShelf? {
    require(maxAgeDays > 0)
    val dates = albums.filter { it.kind == AppleMusicWebKind.ALBUM && it.storefront == market }
        .groupBy { it.id }.mapNotNull { (id, rows) ->
            val observed = rows.mapNotNull { row ->
                row.releaseDate?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
            }.distinct()
            val date = observed.singleOrNull() ?: return@mapNotNull null
            if (date.isAfter(today) || date.isBefore(today.minusDays(maxAgeDays))) null else id to date
        }.toMap()
    val ordered = ids.distinct().filter { it in dates }.sortedByDescending { dates[it] }
    return amsStyleTrackAlbumShelf(ordered,market,albums,maxItems)?.let{shelf->
        shelf.copy(items=shelf.items.map{card->card.copy(catalogReleaseDate=AppleMusicWebNativeRoute.parse(card.browseId)?.id?.let{dates[it]?.toString()})}).withAmsGenreHeading(heading)
    }
}

/** Only source-confirmed album credits nominate artists. Neither search rank nor
 * the parent genre implies that an artist's entire catalog belongs to a style. */
internal fun amsStyleVerifiedLinkedAlbumIds(rows: List<AppleMusicWebItem>,market: String): List<String> =
    rows.filter { it.kind == AppleMusicWebKind.ALBUM && it.storefront == market }
        .map { it.id }.distinct().chunked(24).flatMap { ids ->
            amsStyleTrackAlbumShelf(ids,market,rows)?.items.orEmpty().mapNotNull {
                AppleMusicWebNativeRoute.parse(it.browseId)?.id
            }
        }

internal fun amsStylePlaylistArtistCandidates(
    albums: List<AppleMusicWebItem>, market: String, limit: Int = 24,
): List<String> = albums.filter { it.kind == AppleMusicWebKind.ALBUM && it.storefront == market }
    .groupBy { it.id }.values.mapNotNull { rows ->
        val ids=rows.mapNotNull { it.artistId }.distinct()
        ids.singleOrNull()?.takeIf { it.matches(Regex("[1-9][0-9]{0,11}")) &&
            rows.map { row -> row.title.trim() }.distinct().size==1 }
    }.distinct().take(limit.coerceIn(0,36))

/** Rank source-proven artist IDs by the newest observed dates when releases
 * are underfilled. This is a request priority, never a release admission
 * criterion. Conflicting identity observations are eliminated before ranking. */
internal fun amsRecentArtistNominations(
    albums: List<AppleMusicWebItem>, playlistSongs: List<AppleMusicWebItem>,
    market: String, today: java.time.LocalDate = java.time.LocalDate.now(),
): List<String> {
    fun date(row: AppleMusicWebItem): java.time.LocalDate? = row.releaseDate
        ?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
        ?.takeIf { !it.isAfter(today) }
    val verifiedAlbums=amsStyleVerifiedLinkedAlbumIds(albums,market).toSet()
    val albumGroups=albums.filter { it.id in verifiedAlbums && it.storefront==market && it.kind==AppleMusicWebKind.ALBUM }
        .groupBy { it.id }.values
    val nominations=albumGroups.flatMap { rows ->
        val id=amsStylePlaylistArtistCandidates(rows,market,1).singleOrNull() ?: return@flatMap emptyList()
        listOf(id to rows.mapNotNull(::date).maxOrNull())
    } + amsStyleVerifiedSongRows(playlistSongs,market)
        .filter { !it.artistName.isNullOrBlank() }
        .mapNotNull { row -> row.artistId?.takeIf { it.matches(Regex("[1-9][0-9]{0,11}")) }
            ?.let { it to date(row) } }
    return nominations.groupBy { it.first }.entries.sortedByDescending {
        it.value.mapNotNull { nomination -> nomination.second }.maxOrNull()
    }.map { it.key }.take(36)
}

/** Exact style songs can nominate their explicit native artist relationships.
 * A matching title, broad label, or a disputed song link cannot nominate one. */
internal fun amsStyleExactSongArtistIds(songs: List<AppleMusicWebItem>, market: String, tag: String): List<String> =
    amsStyleVerifiedSongRows(songs,market).filter { row ->
        row.genreNames.any { appleMusicWebGenreNameMatches(it,tag) } && !row.artistName.isNullOrBlank()
    }.mapNotNull { it.artistId?.takeIf { id -> id.matches(Regex("[1-9][0-9]{0,11}")) } }
        .distinct().take(24)

/** Already linked albums can still contain other exact-style track credits.
 * Keep the existing unresolved budget; append at most four distinct known
 * albums for exact-style recovery only, without repeating an album read. */
internal fun amsStyleArtistAlbumDetailIds(
    unresolvedIds: List<String>, verifiedIds: List<String>, alreadyLinked: Set<String>,
    exactAlbumEvidence: Boolean,
): List<String> {
    val unresolved = unresolvedIds.distinct().take(18)
    if (!exactAlbumEvidence) return unresolved
    val linked = verifiedIds.distinct().filter { it in alreadyLinked && it !in unresolved }.take(4)
    return unresolved + linked
}

internal fun amsStylePlaylistArtistCards(artists: List<AppleMusicWebItem>,market: String): HomeShelf? {
    val cards=artists.filter { it.kind==AppleMusicWebKind.ARTIST && it.storefront==market }
        .groupBy { it.scopedId }.values.mapNotNull { rows ->
            val first=rows.first()
            if (first.title.isBlank() || rows.any { it.title.trim()!=first.title.trim() }) return@mapNotNull null
            val route=AppleMusicWebNativeRoute.parse(first.scopedId) ?: return@mapNotNull null
            ShelfItem(title=first.title,subtitle="",thumbnailUrl=appleMusicWebArtworkUrl(first.artworkUrl),
                videoId=null,browseId=route.browseId,appleStoreUrl=appleMusicWebVerifiedStoreUrl(first))
        }
    return cards.take(24).takeIf { it.isNotEmpty() }?.let { HomeShelf("Artistas das playlists",it, catalogRole = CatalogShelfRole.GENRE_PLAYLIST_ARTISTS) }
}

private data class AmsStyleMetadataDiscovery(
    val albums: HomeShelf?, val songs: HomeShelf?, val artists: HomeShelf?, val releases: HomeShelf?,
    val related: List<HomeShelf> = emptyList(),
    val incomplete: Boolean = false,
    val searchCandidateArtistIds: List<String> = emptyList(),
)

/** A playlist is already bounded by the catalog's track paging policy.
 * Allow up to four metadata batches for a preview, never consume visible
 * slots with missing or contradictory album metadata. */
internal fun amsStylePlaylistAlbumIds(
    playlist: AppleMusicWebPlaylist, market: String, existing: Set<String> = emptySet(),
): List<String> {
    if (playlist.identity.kind != AppleMusicWebKind.PLAYLIST || playlist.identity.storefront != market)
        return emptyList()
    return amsStyleVerifiedSongRows(playlist.tracks,market).asSequence().mapNotNull { amsStyleSongAlbumId(it,market) }.distinct()
        .filter { "apple_music_web:$market:album:$it" !in existing }.take(100).toList()
}

/** Preserve the first visible batch, then prioritize still-unread albums with
 * recent linked tracks and artist diversity. Track dates only nominate IDs;
 * release dates must be verified on the album itself. */
internal fun amsStylePlaylistHydrationIds(
    playlist: AppleMusicWebPlaylist,market: String,ids: List<String>,
    today: java.time.LocalDate = java.time.LocalDate.now(),
): List<String> {
    val first=ids.distinct().take(25)
    val linked=amsStyleVerifiedSongRows(playlist.tracks,market).groupBy {
        amsStyleSongAlbumId(it,market)
    }
    val later=ids.distinct().drop(25)
    val dated=later.mapNotNull { id ->
        val latest=linked[id].orEmpty().mapNotNull {
            it.releaseDate?.let { date -> runCatching { java.time.LocalDate.parse(date) }.getOrNull() }
        }.filter { !it.isAfter(today) && !it.isBefore(today.minusDays(180)) }.maxOrNull()
        latest?.let { id to it }
    }.sortedByDescending { it.second }.map { it.first }
    val seenArtists=first.flatMap { linked[it].orEmpty() }
        .mapNotNull { it.artistName?.trim()?.lowercase()?.takeIf(String::isNotBlank) }.toMutableSet()
    val diverse=later.filter { id ->
        val artist=linked[id].orEmpty().mapNotNull { it.artistName?.trim()?.lowercase() }
            .filter(String::isNotBlank).distinct().singleOrNull()
        artist!=null && seenArtists.add(artist)
    }
    return (first+dated+diverse+later).distinct().take(75)
}

internal fun amsStylePlaylistAlbumShelf(
    playlist: AppleMusicWebPlaylist, market: String, albums: List<AppleMusicWebItem>,
): HomeShelf? =
    amsStyleTrackAlbumShelf(amsStylePlaylistAlbumIds(playlist,market),market,albums)
        ?.withAmsGenreHeading("Álbuns das playlists")

internal data class AmsStyleMetadataMerge(
    val shelves: List<HomeShelf>,
    val rejectedIds: Set<String>,
) {
    /** Rejected identities remain excluded when another producer runs. */
    val excludedIds: Set<String> get() = rejectedIds +
        shelves.flatMap { it.items }.mapNotNull { it.browseId }
}

/** Preserve the strongest available style evidence. A curated release must
 * not suppress the same album's independently proven metadata membership.
 * Contradictory album identity across sources is not resolved by ordering. */
internal fun amsMergeStyleMetadataShelf(
    metadata: HomeShelf?, curated: List<HomeShelf>, market: String,
): AmsStyleMetadataMerge {
    val candidates = metadata?.items.orEmpty().filter { card ->
        val route = AppleMusicWebNativeRoute.parse(card.browseId)
        route?.kind == AppleMusicWebKind.ALBUM && route.storefront == market &&
            card.videoId == null && card.title.isNotBlank()
    }.groupBy { it.browseId }
    val existing = curated.flatMap { it.items }.groupBy { it.browseId }
    val conflicted = hashSetOf<String>()
    val verified = candidates.values.mapNotNull { rows ->
        val first = rows.first()
        val observations = rows + existing[first.browseId].orEmpty()
        if (observations.map { it.title.trim() }.distinct().size > 1 ||
            observations.mapNotNull { it.subtitle.trim().takeIf(String::isNotEmpty) }.distinct().size > 1) {
            first.browseId?.let { conflicted += it }
            return@mapNotNull null
        }
        first.copy(
            subtitle=observations.firstNotNullOfOrNull { it.subtitle.takeIf(String::isNotBlank) }.orEmpty(),
            thumbnailUrl=observations.firstNotNullOfOrNull { appleMusicWebArtworkUrl(it.thumbnailUrl) },
            appleStoreUrl=observations.firstNotNullOfOrNull {
                com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(it.appleStoreUrl,first.browseId)
            },
        )
    }
    val occupied = verified.mapTo(hashSetOf()) { it.browseId }
    val releaseRoles = setOf(CatalogShelfRole.GENRE_RELEASES,
        CatalogShelfRole.GENRE_PLAYLIST_RELEASES,CatalogShelfRole.GENRE_ARTIST_RELEASES)
    val remainder = curated.map { shelf ->
        // Exact style membership and a verified release placement are
        // independent editorial functions. Keep both without double-counting
        // unique albums. Contradictory identities are withdrawn everywhere.
        val release = (shelf.catalogRole ?: amsGenreModuleRole(shelf.title)) in releaseRoles
        shelf.copy(items=shelf.items.filterNot {
            it.browseId in conflicted || (!release && it.browseId in occupied)
        })
    }.filter { it.items.isNotEmpty() }
    return AmsStyleMetadataMerge(
        listOfNotNull(verified.takeIf { it.isNotEmpty() }?.let { HomeShelf("Álbuns do estilo",it, catalogRole = CatalogShelfRole.GENRE_STYLE_ALBUMS) }) + remainder,
        conflicted.toSet(),
    )
}

/** Prioritize explicit style titles before generic room membership. Keep
 * stable room order within each evidence level and bound detail requests. */
internal fun amsStyleCuratorPlaylistCandidates(cards: List<ShelfItem>, tag: String): List<ShelfItem> =
    cards.groupBy { it.browseId }.values.mapNotNull { group ->
        group.first().takeIf { first -> group.all { it == first } &&
            AppleMusicWebNativeRoute.parse(first.browseId)?.kind == AppleMusicWebKind.PLAYLIST }
    }.sortedByDescending { amsExactStylePlaylistTitle(it.title,tag) }.take(2)

/** Identity and semantic membership are separate: a verified dedicated room
 * can contain an editorial playlist not suitable for the style album shelf. */
internal fun amsStyleCuratorPlaylistIdentityMatches(
    identity: AppleMusicWebItem, candidateId: String, market: String, roomCard: ShelfItem?,
): Boolean =
    identity.kind == AppleMusicWebKind.PLAYLIST && identity.id == candidateId &&
        identity.storefront == market && identity.playlistType == "editorial" &&
        appleMusicWebVerifiedStoreUrl(identity) != null && identity.title.isNotBlank() &&
        (roomCard == null || (roomCard.browseId == identity.scopedId &&
            roomCard.title.trim() == identity.title.trim() &&
            (roomCard.subtitle.isBlank() || roomCard.subtitle.trim() == identity.artistName.orEmpty().trim())))

/** Do not hydrate albums from a replaced or foreign list. */
internal fun amsVerifiedProfessionalStylePlaylist(
    item: AppleMusicWebItem, tag: String, market: String,
): Boolean {
    if (item.kind != AppleMusicWebKind.PLAYLIST || item.storefront != market ||
        item.playlistType != "editorial") return false
    val title = java.text.Normalizer.normalize(item.title,java.text.Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"),"").lowercase(java.util.Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()
    val credit = item.artistName.orEmpty().trim().lowercase(java.util.Locale.ROOT)
    return when (tag) {
        "death metal" -> (item.id=="pl.642867a8628840ac89b53163dcd4ad91" &&
            title=="death metal" && credit=="metal blade records") ||
            (item.id=="pl.1056bc6abc6c40f396e35b6a836679b9" &&
                title=="the new wave of death metal" && credit=="metalsucks")
        "alternative rock" -> item.id=="pl.b4de572d4291497089de07bead01ef0d" &&
            title.matches(Regex("alternative rock essentials( 20[0-9]{2})?")) && credit=="topsify"
        "drone" -> item.id=="pl.61c6956ec0f848dda593a2405a989ead" &&
            title=="intense focus ambient drone" && credit=="nettwerk records"
        else -> false
    }
}

internal fun amsStyleCuratorPlaylistDetailMatches(
    identity: AppleMusicWebItem, candidateId: String, market: String, tag: String,
    roomCard: ShelfItem?,
): Boolean {
    if (!amsStyleCuratorPlaylistIdentityMatches(identity,candidateId,market,roomCard)) return false
    if (roomCard == null) return amsVerifiedStylePlaylistReference(identity,tag,market) ||
        amsVerifiedProfessionalStylePlaylist(identity,tag,market)
    return amsExactStylePlaylistTitle(identity.title,tag) ||
        identity.genreNames.any { appleMusicWebGenreNameMatches(it,tag) } ||
        amsVerifiedProfessionalStylePlaylist(identity,tag,market)
}

internal fun amsRecentCompleteDate(raw:String?,today:java.time.LocalDate):java.time.LocalDate? =
    raw?.let{runCatching{java.time.LocalDate.parse(it)}.getOrNull()}?.takeIf{!it.isAfter(today)&&!it.isBefore(today.minusDays(180))}

internal fun projectAmsCuratorSpatialRoom(curator:AppleMusicWebCuratorRef,tag:String,page:AppleMusicWebMixedRoomPage):HomeShelf?{
    val allowed=setOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.PLAYLIST)
    if(page.kinds!=allowed||page.room.curatorId!=curator.id||page.room.storefront!=curator.storefront||
        !amsCuratorSpatialRoom(page.room)||!appleMusicWebCuratorMatches(curator,page.room.storefront,tag))return null
    val shared=appleMusicWebCuratorIsSharedForTag(curator,tag)
    val seen=HashSet<String>()
    val cards=page.items.mapNotNull{item->
        val route=AppleMusicWebNativeRoute.parse(item.scopedId)?:return@mapNotNull null
        if(item.kind !in allowed||route.kind!=item.kind||route.storefront!=curator.storefront||item.title.isBlank()||
            (shared&&item.genreNames.none{appleMusicWebGenreNameMatches(it,tag)})||!seen.add(route.browseId))return@mapNotNull null
        ShelfItem(item.title,item.artistName.orEmpty(),appleMusicWebArtworkUrl(item.artworkUrl),null,route.browseId,
            appleStoreUrl=appleMusicWebVerifiedStoreUrl(item))
    }
    return cards.takeIf{it.isNotEmpty()}?.let{HomeShelf("Seleções em áudio espacial",it,catalogRole=CatalogShelfRole.GENRE_SPATIAL_COLLECTIONS)}
}

/** Existing HomeShelf model; no new screen and no fake playable IDs. */
internal fun projectAppleMusicWebGenreLanding(
    landing: AppleMusicWebCuratorLanding, storefront: String, tag: String,
    releasesHeading: String = "Lançamentos",
    today:java.time.LocalDate=java.time.LocalDate.now(),
): List<HomeShelf> {
    if (landing.tag != tag || !appleMusicWebGenreSupported(tag) ||
        !appleMusicWebCuratorMatches(landing.curator.identity, storefront, tag)) return emptyList()
    val seen = hashSetOf<String>()
    val items = landing.albums.mapNotNull { row ->
        val item = row.item
        val date=amsRecentCompleteDate(item.releaseDate,today)?:return@mapNotNull null
        val route = AppleMusicWebNativeRoute.parse(item.scopedId) ?: return@mapNotNull null
        if (route.kind != AppleMusicWebKind.ALBUM || route.storefront != storefront ||
            row.room !in landing.curator.rooms ||
            row.evidence == AppleMusicWebCuratedAlbumEvidence.REJECTED ||
            appleMusicWebCuratedAlbumEvidence(landing.curator.identity, tag, item, row.room) != row.evidence ||
            !seen.add(route.browseId)) return@mapNotNull null
        ShelfItem(title = item.title, subtitle = item.artistName.orEmpty(),
            thumbnailUrl = appleMusicWebArtworkUrl(item.artworkUrl),
            videoId = null, browseId = route.browseId,
            appleStoreUrl = appleMusicWebVerifiedStoreUrl(item),catalogReleaseDate=date.toString())
    }.sortedByDescending{it.catalogReleaseDate}
    return if (items.isEmpty()) emptyList() else listOf(HomeShelf(releasesHeading,items, catalogRole = CatalogShelfRole.GENRE_RELEASES))
}

internal fun projectAppleMusicWebGenrePlaylistRoom(
    curator: AppleMusicWebCuratorRef, tag: String, page: AppleMusicWebRoomPage,
): HomeShelf? {
    if (page.kind != AppleMusicWebKind.PLAYLIST) return null
    val cards = page.items.filter {
        appleMusicWebCuratedPlaylistMatches(curator,tag,it,page.room)
    }.groupBy { it.scopedId }.values.mapNotNull { group ->
        val item = group.first()
        if (group.any { it != item } || item.title.isBlank()) return@mapNotNull null
        val route = AppleMusicWebNativeRoute.parse(item.scopedId) ?: return@mapNotNull null
        if (route.kind != AppleMusicWebKind.PLAYLIST) return@mapNotNull null
        ShelfItem(title=item.title,subtitle=item.artistName.orEmpty(),
            thumbnailUrl=appleMusicWebArtworkUrl(item.artworkUrl),
            videoId=null,browseId=route.browseId,appleStoreUrl=appleMusicWebVerifiedStoreUrl(item))
    }
    return cards.takeIf { it.isNotEmpty() }?.let { HomeShelf("Playlists",it, catalogRole = CatalogShelfRole.GENRE_PLAYLISTS) }
}

/** Admit extra rooms only from the same verified curator and market. Shared
 * curators still require exact item genre evidence. */
internal fun projectAmsCuratorExtraRoom(
    curator: AppleMusicWebCuratorRef, tag: String, page: AppleMusicWebRoomPage,
): HomeShelf? {
    val room = page.room
    val spec = amsCuratorExtraShelf(room) ?: return null
    if (page.kind != spec.kind || room.curatorId != curator.id ||
        room.storefront != curator.storefront ||
        !appleMusicWebCuratorMatches(curator,room.storefront,tag)) return null
    val shared = appleMusicWebCuratorIsSharedForTag(curator,tag)
    val admitted = page.items.filter {
        it.kind == spec.kind && it.storefront == curator.storefront && it.title.isNotBlank() &&
            (!shared || it.genreNames.any { label -> appleMusicWebGenreNameMatches(label,tag) }) &&
            (spec.heading != "Em breve" || it.releaseDate?.let { raw ->
                runCatching { java.time.LocalDate.parse(raw) }.getOrNull()?.isAfter(java.time.LocalDate.now())
            } == true)
    }
    if (spec.kind == AppleMusicWebKind.SONG) {
        // Preserve each complete source page, not the style-preview limit.
        val items = admitted.groupBy { it.scopedId }.values.flatMap { rows ->
            amsStyleSongShelf(rows,curator.storefront,if(shared) tag else null)?.items.orEmpty()
        }
        return items.takeIf { it.isNotEmpty() }?.let {
            HomeShelf(spec.heading,it,catalogRole=amsGenreModuleRole(spec.heading))
        }
    }
    val cards = admitted.groupBy { it.scopedId }.values.mapNotNull { group ->
        val item = group.first()
        if (group.any { it != item }) return@mapNotNull null
        if (spec.kind == AppleMusicWebKind.STATION) {
            val url = appleMusicWebVerifiedStoreUrl(item) ?: return@mapNotNull null
            return@mapNotNull ShelfItem(title=item.title,subtitle="",thumbnailUrl=appleMusicWebArtworkUrl(item.artworkUrl),
                videoId=null,browseId=item.scopedId,appleStoreUrl=url)
        }
        val route = AppleMusicWebNativeRoute.parse(item.scopedId) ?: return@mapNotNull null
        if (route.kind != spec.kind) return@mapNotNull null
        ShelfItem(title=item.title,subtitle=if (item.kind == AppleMusicWebKind.ARTIST) "" else item.artistName.orEmpty(),
            thumbnailUrl=appleMusicWebArtworkUrl(item.artworkUrl),videoId=null,browseId=route.browseId,
            appleStoreUrl=appleMusicWebVerifiedStoreUrl(item),catalogReleaseDate=item.releaseDate)
    }
    val ordered=if(spec.heading=="Em breve")cards.sortedBy{it.catalogReleaseDate}else cards
    return ordered.takeIf { it.isNotEmpty() }?.let { HomeShelf(spec.heading,it, catalogRole = amsGenreModuleRole(spec.heading)) }
}

/** The existing Explore grid can use only art already admitted by its
 * exact curator and genre projection. No Home album is repurposed by name,
 * no other market, no eager 15-curator network fan-out.
 */
internal fun amsExploreGenreCoverMap(
    genres: Map<String, UiState<List<HomeShelf>>>,
    storefront: String = "br",
    artistsOnly: Boolean = false,
): Map<String, String> = genres.mapNotNull { (tag,state) ->
    if (!appleMusicWebGenreSupported(tag)) return@mapNotNull null
    val cards = (state as? UiState.Success)?.data.orEmpty().flatMap { it.items }
    val kinds = if (artistsOnly) listOf(AppleMusicWebKind.ARTIST)
        else listOf(AppleMusicWebKind.ARTIST, AppleMusicWebKind.ALBUM, AppleMusicWebKind.SONG)
    val cover = kinds.firstNotNullOfOrNull { kind ->
            cards.asSequence().filter { card ->
                val route = AppleMusicWebNativeRoute.parse(card.browseId)
                card.videoId == null && if (kind == AppleMusicWebKind.SONG)
                    amsSongStorefront(card.browseId) == storefront
                else route?.kind == kind && route.storefront == storefront
            }.mapNotNull { safeAppleArtwork(it.thumbnailUrl) }.firstOrNull()
        }
    cover?.let { tag to it }
}.toMap()

/** Exact AMS metadata only; a search term on its own is never genre evidence. */
internal fun amsGenreSearchRows(
    category: CanonicalExploreGenre, rows: List<AppleMusicWebItem>, storefront: String,
    kind: AppleMusicWebKind,
): List<AppleMusicWebItem> {
    fun label(value: String) = com.music.aria.data.catalog.metadata.nativeGenreLabelKey(value)
    val labels = setOfNotNull(label(category.tag), label(category.title))
    return rows.asSequence().filter { it.kind == kind && it.storefront == storefront && it.title.isNotBlank() }
        .groupBy { it.scopedId }.values.asSequence().mapNotNull { group ->
            val row = group.first()
            if (group.any { it != row }) return@mapNotNull null
            val validRoute = if (kind == AppleMusicWebKind.SONG) amsSongStorefront(row.scopedId) == storefront
                else AppleMusicWebNativeRoute.parse(row.scopedId)?.kind == kind
            if (!validRoute) return@mapNotNull null
            val exact = row.genreNames.any { label(it) in labels || appleMusicWebGenreNameMatches(it, category.tag) }
            val verifiedPlaylist = kind == AppleMusicWebKind.PLAYLIST &&
                (amsVerifiedStylePlaylistReference(row, category.tag, storefront) ||
                    amsVerifiedProfessionalStylePlaylist(row, category.tag, storefront))
            if (kind == AppleMusicWebKind.PLAYLIST && !verifiedPlaylist ||
                kind != AppleMusicWebKind.PLAYLIST && !exact) return@mapNotNull null
            row
        }.toList()
}

internal fun amsGenreSearchArtwork(
    category: CanonicalExploreGenre, rows: List<AppleMusicWebItem>, storefront: String,
    kind: AppleMusicWebKind,
): String? = amsGenreSearchRows(category,rows,storefront,kind)
    .firstNotNullOfOrNull { safeAppleArtwork(appleMusicWebArtworkUrl(it.artworkUrl)) }

/** Select existing verified covers by configured Apple provider order.
 * No cross-source identity merge; the selected image is just genre art.
 */
internal fun orderedAppleExploreGenreCovers(
    order: List<ProviderKey>,
    itunes: Map<String,String>,
    ams: Map<String,String>,
): Map<String,String> = buildMap {
    for (provider in order.asReversed()) when (provider) {
        BuiltInProviderKeys.ITUNES -> putAll(itunes)
        BuiltInProviderKeys.APPLE_MUSIC_WEB -> putAll(ams)
        else -> Unit
    }
}

/** A globally linked room proves editorial membership, not playback or a
 * fabricated chart. Never reinterpret a genre/curator room as global Home.
 */
internal fun projectAppleMusicWebHomeRoom(
    room: AppleMusicWebRoomRef, page: AppleMusicWebRoomPage,
    storefront: String, shelf: AppleMusicWebHomeShelf,
    excluded: Set<String> = emptySet(),
): HomeShelf? {
    if (resolveAppleMusicWebHomeRoom(listOf(room), storefront, shelf) != room ||
        page.room != room || page.kind != shelf.kind) return null
    val cards = page.items.filter {
        it.kind == shelf.kind && it.storefront == storefront &&
            it.title.isNotBlank() && it.scopedId !in excluded
    }.groupBy { it.scopedId }.values.mapNotNull { group ->
        val item = group.first()
        if (group.any { it != item }) return@mapNotNull null
        val id = if (shelf.kind == AppleMusicWebKind.SONG) {
            if (amsSongStorefront(item.scopedId) != storefront ||
                appleMusicWebVerifiedStoreUrl(item) == null) return@mapNotNull null
            item.scopedId
        } else if(shelf.kind==AppleMusicWebKind.STATION) {
            if(appleMusicWebVerifiedStoreUrl(item)==null)return@mapNotNull null
            item.scopedId
        } else AppleMusicWebNativeRoute.parse(item.scopedId)?.browseId ?: return@mapNotNull null
        ShelfItem(title = item.title, subtitle = item.artistName.orEmpty(),
            thumbnailUrl = appleMusicWebArtworkUrl(item.artworkUrl),
            videoId = null, browseId = id,
            appleStoreUrl = appleMusicWebVerifiedStoreUrl(item),
            hasAudioPreview = item.kind == AppleMusicWebKind.SONG &&
                appleMusicWebAudioPreviewUrl(item.previewUrl) != null,
            recordingDurationMs=item.durationMillis.takeIf { item.kind == AppleMusicWebKind.SONG },
            recordingIsrc=com.music.aria.data.catalog.identity.IsrcNormalizer.normalize(item.isrc).takeIf { item.kind == AppleMusicWebKind.SONG })
    }
    val heading = when (shelf) {
        AppleMusicWebHomeShelf.RECENT_RELEASES -> "Lançamentos recentes"
        AppleMusicWebHomeShelf.NEW_THIS_WEEK -> "Novidades da semana"
        AppleMusicWebHomeShelf.TRENDING_SONGS -> "Músicas em alta"
        AppleMusicWebHomeShelf.BEST_NEW_SONGS -> "Novas músicas em destaque"
        AppleMusicWebHomeShelf.UPDATED_PLAYLISTS -> "Playlists atualizadas"
        AppleMusicWebHomeShelf.CITY_CHARTS -> "Mais tocadas por cidade"
        AppleMusicWebHomeShelf.ON_TOUR -> "Agora em turnê"
        AppleMusicWebHomeShelf.COMING_SOON -> "Em breve"
        AppleMusicWebHomeShelf.DJ_MIXES -> "DJ mixes"
        AppleMusicWebHomeShelf.RADIO_LIVE,AppleMusicWebHomeShelf.RADIO_CATALOG -> "Estações de rádio"
        AppleMusicWebHomeShelf.SEASON_SUMMER -> "Sons do verão"
        AppleMusicWebHomeShelf.YEAR_REVIEW -> "Retrospectiva de "+(appleMusicWebHomeReviewYear(room.title)?:return null)
    }
    val role = when (shelf) {
        AppleMusicWebHomeShelf.RECENT_RELEASES -> CatalogShelfRole.HOME_RELEASES
        AppleMusicWebHomeShelf.NEW_THIS_WEEK -> CatalogShelfRole.HOME_NEW_THIS_WEEK
        AppleMusicWebHomeShelf.TRENDING_SONGS -> CatalogShelfRole.HOME_TRENDING_SONGS
        AppleMusicWebHomeShelf.BEST_NEW_SONGS -> CatalogShelfRole.HOME_BEST_NEW_SONGS
        AppleMusicWebHomeShelf.UPDATED_PLAYLISTS -> CatalogShelfRole.HOME_UPDATED_PLAYLISTS
        AppleMusicWebHomeShelf.CITY_CHARTS -> CatalogShelfRole.HOME_CITY_CHARTS
        AppleMusicWebHomeShelf.ON_TOUR -> CatalogShelfRole.HOME_ON_TOUR
        AppleMusicWebHomeShelf.COMING_SOON -> CatalogShelfRole.HOME_COMING_SOON
        AppleMusicWebHomeShelf.DJ_MIXES -> CatalogShelfRole.HOME_DJ_MIXES
        AppleMusicWebHomeShelf.RADIO_LIVE,AppleMusicWebHomeShelf.RADIO_CATALOG -> CatalogShelfRole.HOME_STATIONS
        AppleMusicWebHomeShelf.SEASON_SUMMER -> CatalogShelfRole.HOME_SEASONAL_PLAYLISTS
        AppleMusicWebHomeShelf.YEAR_REVIEW -> CatalogShelfRole.HOME_YEAR_REVIEW
    }
    return cards.takeIf { it.isNotEmpty() }?.let { HomeShelf(heading, it, catalogRole = role) }
}

/** A new optional rail must provide real, distinct content. Once the
 * station rail exists, a second verified source contributes new IDs to the
 * same destination, never a fabricated episode or a duplicate rail. */
internal fun amsHomeOptionalProjection(initial:List<HomeShelf>,candidate:HomeShelf):List<HomeShelf>{
    val role=candidate.catalogRole
    if(role !in setOf(CatalogShelfRole.HOME_DJ_MIXES,CatalogShelfRole.HOME_STATIONS,CatalogShelfRole.HOME_ESSENTIAL_ALBUMS,CatalogShelfRole.HOME_SEASONAL_PLAYLISTS,CatalogShelfRole.HOME_YEAR_REVIEW))return initial
    val existing=initial.indexOfFirst{it.catalogRole==role}
    if(role==CatalogShelfRole.HOME_YEAR_REVIEW&&existing>=0&&initial[existing].title!=candidate.title)return initial
    val seen=initial.flatMap{it.items}.mapNotNull{it.browseId}.toSet()
    val valid=candidate.items.filter{amsHomeContinuationCardAdmitted(candidate.title,role,it)}.distinctBy{it.browseId}
    val fresh=valid.filter{it.browseId !in seen}
    if(existing>=0){
        if(fresh.isEmpty())return initial
        return initial.mapIndexed{i,shelf->if(i==existing)shelf.copy(items=shelf.items+fresh)else shelf}
    }
    val minimum=if(role==CatalogShelfRole.HOME_STATIONS)3 else 6
    if(fresh.size<minimum||fresh.size*5<valid.size*3)return initial
    return initial+candidate.copy(items=fresh)
}

/** Rotate independently of personal history and resolve just one public
 * curator whose actual current essential-album room can be authenticated. */
internal fun amsHomeEssentialTag(day:java.time.LocalDate):String{
    val tags=listOf("k-pop","rock","jazz","metal","electronic","pop")
    val week=day.minusDays((day.dayOfWeek.value-1).toLong())
    return tags[Math.floorMod(Math.floorDiv(week.toEpochDay(),7L),tags.size.toLong()).toInt()]
}
internal fun amsHomeEssentialRoom(curator:AppleMusicWebCuratorRef,tag:String,room:AppleMusicWebRoomRef):Boolean =
    appleMusicWebPublicCuratorReference(room.storefront,tag)==curator.id&&
        appleMusicWebCuratorMatches(curator,room.storefront,tag)&&room.curatorId==curator.id&&room.genreId==null&&
        amsCuratorExtraShelf(room)?.let{it.kind==AppleMusicWebKind.ALBUM&&it.heading=="Álbuns essenciais"}==true
internal fun projectAmsHomeEssentialRoom(curator:AppleMusicWebCuratorRef,tag:String,page:AppleMusicWebRoomPage):HomeShelf?{
    if(!amsHomeEssentialRoom(curator,tag,page.room))return null
    return projectAmsCuratorExtraRoom(curator,tag,page)?.takeIf{it.catalogRole==CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS}
        ?.copy(title="Álbuns essenciais",catalogRole=CatalogShelfRole.HOME_ESSENTIAL_ALBUMS)
}

/** Nominate only exact linked artists from cards admitted on this Home.
 * Round-robin room order avoids dedicating the entire batch to one release rail. */
internal fun amsHomeLinkedArtistIds(
    shelves: List<HomeShelf>, source: List<AppleMusicWebItem>, market: String,
): List<String> {
    val admitted = shelves.filter { it.catalogRole in setOf(
        CatalogShelfRole.HOME_RELEASES, CatalogShelfRole.HOME_NEW_THIS_WEEK,
        CatalogShelfRole.HOME_TRENDING_SONGS, CatalogShelfRole.HOME_BEST_NEW_SONGS,
    ) }
    val linked = source.filter { it.storefront == market &&
        it.kind in setOf(AppleMusicWebKind.ALBUM, AppleMusicWebKind.SONG) }
        .groupBy { it.scopedId }.mapValues { (_, rows) ->
            rows.mapNotNull { it.artistId }.distinct().singleOrNull()
                ?.takeIf { it.matches(Regex("[1-9][0-9]{0,11}")) }
        }
    val result = linkedSetOf<String>()
    for (index in 0 until (admitted.maxOfOrNull { it.items.size } ?: 0)) {
        for (shelf in admitted) {
            val route = shelf.items.getOrNull(index)?.browseId
            linked[route]?.let(result::add)
            if (result.size >= 12) return result.toList()
        }
    }
    return result.toList()
}

/** Hydrate only displayed, exact album IDs. Credits are used for diversity
 * of nominations, not for artist identity or cross-catalog matching. */
internal fun amsHomeArtistAlbumNominations(shelves: List<HomeShelf>, market: String): List<String> {
    val albums = shelves.filter { it.catalogRole in setOf(
        CatalogShelfRole.HOME_RELEASES, CatalogShelfRole.HOME_NEW_THIS_WEEK,
    ) }.flatMap { it.items }.mapNotNull { card ->
        val route = AppleMusicWebNativeRoute.parse(card.browseId) ?: return@mapNotNull null
        if (route.storefront != market || route.kind != AppleMusicWebKind.ALBUM) return@mapNotNull null
        route.id to card.subtitle.trim().lowercase(java.util.Locale.ROOT)
    }.distinctBy { it.first }
    val diverse = albums.distinctBy { (id, credit) -> credit.ifBlank { id } }
    return (diverse + albums).distinctBy { it.first }.take(25).map { it.first }
}

internal fun amsHomeLinkedArtistShelf(
    ids: List<String>, artists: List<AppleMusicWebItem>, market: String,
): HomeShelf? {
    val accepted = artists.filter { it.id in ids && it.storefront == market &&
        it.kind == AppleMusicWebKind.ARTIST }.groupBy { it.id }
        .mapNotNull { (id, rows) -> rows.first().takeIf { first ->
            first.title.isNotBlank() && rows.all { it == first }
        }?.let { id to it } }.toMap()
    val cards = ids.distinct().take(12).mapNotNull { id ->
        val item = accepted[id] ?: return@mapNotNull null
        val route = AppleMusicWebNativeRoute.parse(item.scopedId) ?: return@mapNotNull null
        ShelfItem(item.title, "", appleMusicWebArtworkUrl(item.artworkUrl), null,
            route.browseId, appleStoreUrl = appleMusicWebVerifiedStoreUrl(item))
    }
    return cards.takeIf { it.isNotEmpty() }?.let {
        HomeShelf("Artistas em destaque no catálogo", it, catalogRole = CatalogShelfRole.HOME_MEMBER_ARTISTS)
    }
}

/** A provider-native label is exact evidence; no substring or parent fallback. */
internal fun projectNativeAmsGenreShelf(
    label: String, market: String, kind: AppleMusicWebKind, rows: List<AppleMusicWebItem>,
): HomeShelf? {
    val key = com.music.aria.data.catalog.metadata.nativeGenreLabelKey(label) ?: return null
    val matched = rows.filter { it.kind == kind && it.storefront == market && it.title.isNotBlank() }
        .groupBy { it.scopedId }.values.mapNotNull { group ->
            val first = group.first()
            if (group.any { it != first } || first.genreNames.none {
                    com.music.aria.data.catalog.metadata.nativeGenreLabelKey(it) == key
                }) null else first
        }
    val cards = matched.mapNotNull { item ->
        val id = if (kind == AppleMusicWebKind.SONG) {
            if (amsSongStorefront(item.scopedId) != market ||
                appleMusicWebVerifiedStoreUrl(item) == null || item.artistName.isNullOrBlank()) return@mapNotNull null
            item.scopedId
        } else AppleMusicWebNativeRoute.parse(item.scopedId)?.browseId ?: return@mapNotNull null
        ShelfItem(item.title,item.artistName.orEmpty(),appleMusicWebArtworkUrl(item.artworkUrl),null,id,
            appleStoreUrl=appleMusicWebVerifiedStoreUrl(item),
            hasAudioPreview=kind == AppleMusicWebKind.SONG && appleMusicWebAudioPreviewUrl(item.previewUrl) != null,
            recordingDurationMs=item.durationMillis.takeIf { kind == AppleMusicWebKind.SONG },
            recordingIsrc=com.music.aria.data.catalog.identity.IsrcNormalizer.normalize(item.isrc).takeIf { kind == AppleMusicWebKind.SONG })
    }
    val (title, role) = when (kind) {
        AppleMusicWebKind.ALBUM -> "Álbuns" to CatalogShelfRole.GENRE_ALBUMS
        AppleMusicWebKind.SONG -> "Músicas do estilo" to CatalogShelfRole.GENRE_STYLE_SONGS
        AppleMusicWebKind.ARTIST -> "Artistas do estilo" to CatalogShelfRole.GENRE_STYLE_ARTISTS
        else -> return null
    }
    return cards.takeIf { it.isNotEmpty() }?.let { HomeShelf(title,it,catalogRole=role) }
}

/** ViewModel-owned runtime boundary with the current provider gate and Room.
 * No reader creation before admission. Display callers still recheck consent.
 */
internal class AppleMusicWebNativeCatalogSession(
    private val currentGate: () -> ProviderPolicyGate?,
    private val createGateway: (ProviderPolicyGate) -> AppleMusicWebEditorialGateway,
) {
    private var loadSourceArtists: () -> List<AriaSourceArtistSeed> = { emptyList() }
    private var loadSourceTracks: () -> List<AriaSourceTrackSeed> = { emptyList() }
    private var loadArtworkHints: () -> Map<String,AriaArtworkHint> = { emptyMap() }
    private val artworkHints by lazy { runCatching(loadArtworkHints).getOrDefault(emptyMap()) }
    private val sourceTrackSeeds by lazy { runCatching(loadSourceTracks).getOrDefault(emptyList()) }
    private val sourceArtistSeeds by lazy {
        runCatching(loadSourceArtists).getOrDefault(emptyList())
    }
    private val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val editorial = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private var owner: ProviderPolicyGate? = null
    private var reader: AppleMusicWebEditorialGateway? = null
    // Optional live-audit sink; runtime capture independently observes aggregate-only quality rows.
    internal var styleAudit: ((String) -> Unit)? = null
    // Aggregate-only trace: no source titles, IDs, URLs or card payloads.
    internal var styleQualityAudit: ((String) -> Unit)? = null
    internal var homeArtistAudit: ((String) -> Unit)? = null
    private fun traceStyle(
        tag: String, stage: String, status: String, counts: String = "", candidateId: String? = null,
    ) {
        styleQualityAudit?.invoke("tag=$tag|stage=$stage|status=$status" +
            counts.takeIf { it.isNotEmpty() }?.let { "|$it" }.orEmpty())
        if (CatalogDecisionTrace.enabled()) {
            val fields = linkedMapOf("catalogProvider" to "ams", "surface" to "GENRE",
                "operation" to "style_acquisition", "stage" to stage, "reason" to status,
                "genreRef" to CatalogDecisionTrace.scopeRef(tag))
            // Keep aggregate values in every capture. Source identity is an opaque,
            // salted reference only in verbose capture; never write raw IDs or titles.
            if (candidateId != null && CatalogDecisionTrace.observationEpoch().detailed) {
                fields["candidateRef"] = CatalogDecisionTrace.scopeRef(candidateId)
            }
            counts.split('|').forEach { part ->
                val key = part.substringBefore('=')
                val value = part.substringAfter('=', "")
                if (key.matches(Regex("[A-Za-z][A-Za-z0-9]{0,31}")) &&
                    (value.toLongOrNull() != null || value == "true" || value == "false" ||
                        (key in setOf("read", "reason") && value.matches(Regex("[A-Za-z0-9_]{1,64}"))))) {
                    fields["count_" + key] = value
                }
            }
            fields.putAll(CatalogDecisionTrace.currentFields())
            CatalogDecisionTrace.recordAggregate(fields)
        }
    }

    constructor(context: Context) : this(
        currentGate = { ProviderRuntime.gateOrNull() },
        createGateway = { gate ->
            AppleMusicWebEditorialGateway(
                AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
                    admission = RateLimitedProviderTransport { ProviderRuntime.gateOrNull() },
                )), gate,
                RoomAppleMusicWebLandingCache(
                    CanonicalCatalogDatabase.get(context.applicationContext),
                    ProviderCachedReadAccess { ProviderRuntime.gateOrNull() },
                ),
            )
        },
    ) {
        loadSourceArtists = {
            context.applicationContext.assets.open("aria-source-artists-v1.json")
                .bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf = CharArray(8192)
                    val raw = StringBuilder()
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        if (raw.length + n > 1_500_000) return@use emptyList<AriaSourceArtistSeed>()
                        raw.append(buf,0,n)
                    }
                    parseAriaSourceArtistSeeds(raw.toString())
                }
        }
        loadSourceTracks = {
            context.applicationContext.assets.open("aria-source-tracks-v1.json")
                .bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf=CharArray(8192);val raw=StringBuilder()
                    while(true){
                        val n=reader.read(buf);if(n<0)break
                        if(raw.length+n>4_000_000)return@use emptyList<AriaSourceTrackSeed>()
                        raw.append(buf,0,n)
                    }
                    parseAriaSourceTrackSeeds(raw.toString())
                }
        }
        loadArtworkHints = {
            context.applicationContext.assets.open("aria-source-artwork-v1.json")
                .bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf=CharArray(8192);val raw=StringBuilder()
                    while(true){
                        val count=reader.read(buf);if(count<0)break
                        if(raw.length+count>24_000_000)return@use emptyMap<String,AriaArtworkHint>()
                        raw.append(buf,0,count)
                    }
                    parseAriaArtworkHints(raw.toString())
                }
        }
    }

    @Synchronized
    private fun gateway(gate: ProviderPolicyGate): AppleMusicWebEditorialGateway {
        if (owner !== gate || reader == null) {
            reader = createGateway(gate)
            owner = gate
        }
        return requireNotNull(reader)
    }

    private suspend fun <T> admitted(
        capability: ProviderCapability,
        read: suspend (AppleMusicWebEditorialGateway) -> ProviderCallResult<T>,
    ): ProviderCallResult<T> {
        val gate = currentGate() ?: return ProviderCallResult.Denied
        // The ViewModel callers publish UI state on Main, but the web bundle
        // can be several MB and catalog parsing/projection is synchronous.
        // Keep the entire admitted read, including gateway creation, off Main.
        val result = withContext(Dispatchers.IO) {
            if (currentGate() !== gate) ProviderCallResult.Stale
            else ProviderQueryExecutor(gate).execute(capability, provider) { read(gateway(gate)) }
        }
        if (currentGate() !== gate) return ProviderCallResult.Stale
        return when (result) {
            is ProviderCallResult.Success -> result.value
            is ProviderCallResult.Failed -> result
            ProviderCallResult.Denied -> ProviderCallResult.Denied
            ProviderCallResult.Stale -> ProviderCallResult.Stale
        }
    }

    private val mbArtPortraitResolver = com.music.aria.data.catalog.metadata.MusicBrainzArtistApplePortraitResolver()

    private fun amsCover(item: AppleMusicWebItem): String? =
        safeAppleArtwork(appleMusicWebArtworkUrl(item.artworkUrl))

    private suspend fun linkedArtworkPortrait(gateway: AppleMusicWebEditorialGateway, id: String): String? {
        if (!id.matches(Regex("[1-9][0-9]{0,11}"))) return null
        val result = gateway.linkedArtistMetadata(listOf(id), "br")
        val rows = ((result as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
        return rows.singleOrNull { it.id == id && it.kind == AppleMusicWebKind.ARTIST && it.storefront == "br" }?.let(::amsCover)
    }

    /** Independent category image lookup; the caller can supplement from verified MB index membership. */
    suspend fun genreArtwork(category: CanonicalExploreGenre,
        kinds: List<AppleMusicWebKind> = listOf(AppleMusicWebKind.ARTIST, AppleMusicWebKind.ALBUM, AppleMusicWebKind.SONG),
    ): ProviderCallResult<AmsCategoryArtwork?> =
        admitted(editorial) { gateway ->
            val market = "br"
            if (AppleMusicWebKind.ARTIST in kinds) {
                val candidates=ariaSourceArtistCandidates(sourceArtistSeeds,category.tag,market).take(3)
                if(candidates.isNotEmpty()){
                    when(val read=gateway.linkedArtistMetadata(candidates.map{it.id},market)){
                        ProviderCallResult.Denied->return@admitted ProviderCallResult.Denied
                        ProviderCallResult.Stale->return@admitted ProviderCallResult.Stale
                        is ProviderCallResult.Failed->{
                            if((read.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))return@admitted read
                        }
                        is ProviderCallResult.Success->{
                            val rows=(read.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
                            ariaSourceArtistShelf(candidates,rows,market)?.items?.firstNotNullOfOrNull{it.thumbnailUrl}?.let{
                                return@admitted ProviderCallResult.Success(AmsCategoryArtwork(it,true))
                            }
                        }
                    }
                }
            }
            val query = when (category.tag) {
                "rnb" -> "R&B"
                "classical" -> "Classical"
                else -> if (category.tag.contains(':')) category.title else category.tag
            }
            var fallback: AmsCategoryArtwork? = null
            for (kind in kinds) {
                when (val result = gateway.search(kind, query, market, limit = 25)) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> {
                        if ((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))
                            return@admitted result
                    }
                    is ProviderCallResult.Success -> {
                        val page = (result.value.outcome as? AppleMusicWebOutcome.Complete)?.value ?: continue
                        val matching = amsGenreSearchRows(category,page.items,market,kind)
                        if (matching.isEmpty()) continue
                        val art = matching.firstNotNullOfOrNull(::amsCover)
                        if (kind == AppleMusicWebKind.ARTIST && art != null)
                            return@admitted ProviderCallResult.Success(AmsCategoryArtwork(art,true))
                        // Use exact artist relationships in one batch, independent of the album/track artwork.
                        val artistIds = matching.mapNotNull {
                            if (kind == AppleMusicWebKind.ARTIST) it.id else it.artistId
                        }.distinct().take(12)
                        if (artistIds.isNotEmpty()) {
                            val linked = gateway.linkedArtistMetadata(artistIds,market)
                            val linkedRows = ((linked as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
                            val portrait = artistIds.firstNotNullOfOrNull { id ->
                                linkedRows.filter { it.id == id && it.kind == AppleMusicWebKind.ARTIST &&
                                    it.storefront == market }.distinct().singleOrNull()?.let(::amsCover)
                            }
                            if (portrait != null) return@admitted ProviderCallResult.Success(AmsCategoryArtwork(portrait,true))
                        }
                        if (kind == AppleMusicWebKind.ARTIST) continue
                        if (art != null && fallback == null) fallback = AmsCategoryArtwork(art, false)
                        for (credit in matching.mapNotNull { it.artistName?.takeIf(String::isNotBlank) }.distinct().take(8)) {
                            val portrait = lookupNamedArtistArtwork(gateway,credit,category)
                            if (portrait is ProviderCallResult.Success) portrait.value?.let {
                                return@admitted ProviderCallResult.Success(AmsCategoryArtwork(it,true))
                            }
                            if (portrait == ProviderCallResult.Denied || portrait == ProviderCallResult.Stale)
                                return@admitted if (portrait == ProviderCallResult.Denied) ProviderCallResult.Denied else ProviderCallResult.Stale
                        }
                    }
                }
            }
            ProviderCallResult.Success(fallback)
        }

    /** Use MBID's verified Apple artist relation when present; search remains a visual-only fallback. */
    private suspend fun mbLinkedArtistArtwork(card: ShelfItem, gateway: AppleMusicWebEditorialGateway): String? {
        val gate = currentGate() ?: return null
        val ticket = gate.open(ProviderCapability.IDENTITY, BuiltInProviderKeys.MUSICBRAINZ) ?: return null
        val id = card.browseId?.removePrefix("catalog:ARTIST:") ?: return null
        fun authorized() = currentGate() === gate && gate.accept(ticket)
        val link = mbArtPortraitResolver.resolve(id, gate, ticket.revision, ::authorized) ?: return null
        val route = link.browseId.split(':')
        val artistId = route.lastOrNull() ?: return null
        val art = linkedArtworkPortrait(gateway, artistId)
        return art.takeIf { authorized() }
    }

    /** A genre nomination already established by the editorial taxonomy or signed MB index.
     * Exact artist name in the same AMS storefront; no album is used as a portrait. */
    suspend fun namedArtistArtwork(name: String, category: CanonicalExploreGenre? = null): ProviderCallResult<String?> =
        admitted(editorial) { gateway -> lookupNamedArtistArtwork(gateway,name,category) }

    private suspend fun lookupNamedArtistArtwork(gateway: AppleMusicWebEditorialGateway,
        name: String, category: CanonicalExploreGenre?): ProviderCallResult<String?> =
        when (val result = gateway.search(AppleMusicWebKind.ARTIST, name, "br", limit = 25)) {
            is ProviderCallResult.Success -> {
                val rows = (result.value.outcome as? AppleMusicWebOutcome.Complete)?.value?.items.orEmpty()
                fun key(value: String) = java.text.Normalizer.normalize(value.trim(),java.text.Normalizer.Form.NFKC)
                    .lowercase(java.util.Locale.ROOT)
                val exact = rows.filter { it.kind == AppleMusicWebKind.ARTIST && it.storefront == "br" &&
                    AppleMusicWebNativeRoute.parse(it.scopedId)?.kind == AppleMusicWebKind.ARTIST &&
                    key(it.title) == key(name) }.distinct()
                val artist = exact.singleOrNull() ?: category?.let {
                    amsGenreSearchRows(it,exact,"br",AppleMusicWebKind.ARTIST).singleOrNull()
                }
                ProviderCallResult.Success(artist?.let { amsCover(it) ?: linkedArtworkPortrait(gateway,it.id) })
            }
            is ProviderCallResult.Failed -> result
            ProviderCallResult.Denied -> ProviderCallResult.Denied
            ProviderCallResult.Stale -> ProviderCallResult.Stale
        }

    private data class ShelfArtworkMemo(val lease: ProviderReadLease, val owner: ProviderPolicyGate,
        val art: String?, val created: Long)
    private val shelfArtworkMemo = LinkedHashMap<ShelfItem, ShelfArtworkMemo>()
    private val mbArtworkWorker = kotlinx.coroutines.sync.Semaphore(1)

    @Synchronized private fun shelfArtworkEntry(card: ShelfItem): ShelfArtworkMemo? {
        val memo = shelfArtworkMemo[card] ?: return null
        val age = System.nanoTime() - memo.created
        if (currentGate() !== memo.owner || !memo.lease.isCurrent() ||
            age !in 0L until (if (memo.art == null) 10_000_000_000L else 3_600_000_000_000L)) {
            shelfArtworkMemo.remove(card)
            return null
        }
        return memo
    }

    fun cachedShelfArtwork(card: ShelfItem): String? = shelfArtworkEntry(card)?.art

    @Synchronized private fun rememberShelfArtwork(card: ShelfItem, memo: ShelfArtworkMemo) {
        if (shelfArtworkMemo.size >= 1024) shelfArtworkMemo.remove(shelfArtworkMemo.keys.first())
        shelfArtworkMemo[card] = memo
    }

    /** Use the already admitted MB card as the search nomination; live MB is
     * only needed for ambiguous/unresolved matches. Never change its action ID. */
    private val shelfArtworkLocks = Array(32) { kotlinx.coroutines.sync.Mutex() }

    /** Batch only mounted cards with exact offline MB identities. Neither search
     * permission nor a MusicBrainz network lookup is necessary for this bridge. */
    suspend fun sourceArtworkBatch(cards:List<ShelfItem>):ProviderCallResult<Map<ShelfItem,String>> {
        val gate=currentGate()?:return ProviderCallResult.Denied
        val ticket=gate.open(editorial,provider)?:return ProviderCallResult.Denied
        fun current()=currentGate()===gate && gate.accept(ticket)
        val nominations=withContext(Dispatchers.IO){cards.distinct().take(60).mapNotNull{card->
            ariaArtworkHintFor(card,artworkHints)?.let{card to it}
        }}
        if(!current())return ProviderCallResult.Stale
        if(nominations.isEmpty())return ProviderCallResult.Success(emptyMap())
        val trace=CatalogDecisionTrace.begin(provider,CatalogEditorialSurface.GENRE,"aria_source_artwork",null)
        trace?.event("exact_hint","nominated",cards.size,nominations.size)
        val result:ProviderCallResult<Map<ShelfItem,String>> = admitted(editorial){ gateway->
            val found=mutableMapOf<ShelfItem,String>()
            for((kind,group) in nominations.groupBy{it.second.kind}) {
                for(ids in group.map{it.second.appleId}.distinct().chunked(if(kind==AppleMusicWebKind.ARTIST)12 else 25)) {
                    if(!current())return@admitted ProviderCallResult.Stale
                    val rows:ProviderCallResult<List<AppleMusicWebItem>> = when(kind){
                        AppleMusicWebKind.ARTIST->when(val r=gateway.linkedArtistMetadata(ids,"br")){
                            is ProviderCallResult.Success->ProviderCallResult.Success(
                                (r.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty())
                            is ProviderCallResult.Failed->r
                            ProviderCallResult.Denied->ProviderCallResult.Denied
                            ProviderCallResult.Stale->ProviderCallResult.Stale
                        }
                        AppleMusicWebKind.ALBUM->when(val r=gateway.linkedAlbumMetadata(ids,"br")){
                            is ProviderCallResult.Success->ProviderCallResult.Success(
                                (r.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty())
                            is ProviderCallResult.Failed->r
                            ProviderCallResult.Denied->ProviderCallResult.Denied
                            ProviderCallResult.Stale->ProviderCallResult.Stale
                        }
                        AppleMusicWebKind.SONG->when(val r=gateway.linkedSongMetadata(ids,emptyList(),"br")){
                            is ProviderCallResult.Success->ProviderCallResult.Success(
                                (r.value.outcome as? AppleMusicWebOutcome.Complete)?.value?.rows.orEmpty())
                            is ProviderCallResult.Failed->r
                            ProviderCallResult.Denied->ProviderCallResult.Denied
                            ProviderCallResult.Stale->ProviderCallResult.Stale
                        }
                        else->ProviderCallResult.Success(emptyList())
                    }
                    when(rows){
                        ProviderCallResult.Denied->return@admitted ProviderCallResult.Denied
                        ProviderCallResult.Stale->return@admitted ProviderCallResult.Stale
                        is ProviderCallResult.Failed->{
                            if((rows.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))return@admitted rows
                            trace?.event("exact_hint","batch_failed",ids.size,0)
                        }
                        is ProviderCallResult.Success->{
                            val byId=rows.value.groupBy{it.id}.mapNotNull{(id,rs)->rs.distinct().singleOrNull()?.let{id to it}}.toMap()
                            for((card,hint) in group)byId[hint.appleId]?.let{row->
                                ariaArtworkFromHint(hint,row)?.let{found[card]=it}
                            }
                        }
                    }
                }
            }
            ProviderCallResult.Success(found.toMap())
        }
        if(!current())return ProviderCallResult.Stale
        if(result is ProviderCallResult.Success)trace?.event("exact_hint","hydrated",nominations.size,result.value.size)
        return result
    }

    /** Batch exact, globally unique signed recording codes through AMS metadata.
     * The index nominates identity only, never availability or playback. */
    suspend fun signedSongArtworkBatch(evidence:Map<ShelfItem,AmsMbArtworkEvidence>,
        signedCurrent:()->Boolean):ProviderCallResult<Map<ShelfItem,String>> = admitted(editorial){gateway->
        if(!signedCurrent())return@admitted ProviderCallResult.Stale
        val inputs=evidence.filterValues{it.signedStrong&&it.isrcs.isNotEmpty()}
        val rows=mutableListOf<AppleMusicWebItem>()
        for(codes in inputs.values.flatMap{it.isrcs}.distinct().chunked(20)){
            if(!signedCurrent())return@admitted ProviderCallResult.Stale
            when(val result=gateway.linkedSongMetadata(emptyList(),codes,"br")){
                ProviderCallResult.Denied->return@admitted ProviderCallResult.Denied
                ProviderCallResult.Stale->return@admitted ProviderCallResult.Stale
                is ProviderCallResult.Failed->if((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))return@admitted result
                is ProviderCallResult.Success->rows+=((result.value.outcome as? AppleMusicWebOutcome.Complete)?.value?.rows.orEmpty())
            }
        }
        if(!signedCurrent())return@admitted ProviderCallResult.Stale
        val found=inputs.mapNotNull{(card,proof)->
            amsIdentityArtworkRows(proof,rows,AppleMusicWebKind.SONG).firstNotNullOfOrNull(::amsCover)?.let{card to it}
        }.toMap()
        CatalogDecisionTrace.begin(provider,CatalogEditorialSurface.GENRE,"aria_signed_artwork",null)?.event("signed_isrc","hydrated",inputs.size,found.size)
        ProviderCallResult.Success(found)
    }
    /** Native UPC filter proves requested-code associations; no text search
     * is necessary for album editions with positive signed barcode evidence. */
    suspend fun signedAlbumArtworkBatch(evidence:Map<ShelfItem,AmsMbArtworkEvidence>,
        signedCurrent:()->Boolean):ProviderCallResult<Map<ShelfItem,String>> = admitted(editorial){gateway->
        if(!signedCurrent())return@admitted ProviderCallResult.Stale
        val inputs=evidence.filterValues{it.signedStrong&&it.barcodes.isNotEmpty()}
        val rows=mutableListOf<AppleMusicWebItem>()
        val linked=mutableMapOf<String,MutableSet<String>>()
        for(codes in inputs.values.flatMap{it.barcodes}.distinct().chunked(8)){
            if(!signedCurrent())return@admitted ProviderCallResult.Stale
            when(val result=gateway.filteredIdentityMetadata(AppleMusicWebKind.ALBUM,"upc",codes,"br",positiveArtworkOnly=true)){
                ProviderCallResult.Denied->return@admitted ProviderCallResult.Denied
                ProviderCallResult.Stale->return@admitted ProviderCallResult.Stale
                is ProviderCallResult.Failed->if((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))return@admitted result
                is ProviderCallResult.Success->{
                    val batch=(result.value.outcome as? AppleMusicWebOutcome.Complete)?.value?:continue
                    for((code,ids) in batch.requestedLinks)linked.getOrPut(code){mutableSetOf()}.addAll(ids)
                    rows+=batch.rows.map{it.item}
                }
            }
        }
        if(!signedCurrent())return@admitted ProviderCallResult.Stale
        val found=inputs.mapNotNull{(card,proof)->
            val linkedIds=proof.barcodes.flatMap{linked[it].orEmpty()}.toSet()
            amsIdentityArtworkRows(proof,rows.filter{it.id in linkedIds},AppleMusicWebKind.ALBUM)
                .firstNotNullOfOrNull(::amsCover)?.let{card to it}
        }.toMap()
        CatalogDecisionTrace.begin(provider,CatalogEditorialSurface.GENRE,"aria_signed_artwork",null)?.event("signed_gtin","hydrated",inputs.size,found.size)
        ProviderCallResult.Success(found)
    }
    suspend fun supplementalShelfArtwork(card: ShelfItem,signed:AmsMbArtworkEvidence?=null,
        signedCurrent:()->Boolean={false}): ProviderCallResult<String?> =
        shelfArtworkLocks[(card.hashCode() and Int.MAX_VALUE) % shelfArtworkLocks.size].withLock {
            resolveSupplementalShelfArtwork(card,signed,signedCurrent)
        }

    private suspend fun resolveSupplementalShelfArtwork(card: ShelfItem,signed:AmsMbArtworkEvidence?,signedCurrent:()->Boolean): ProviderCallResult<String?> {
        val gate = currentGate() ?: return ProviderCallResult.Denied
        val optionalMb = listOf(ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ)
            .filter { (capability, provider) -> gate.open(capability, provider) != null }
        val lease = ProviderReadLease.acquire(gate, listOf(editorial to provider,
            ProviderCapability.CATALOG_SEARCH to provider) + optionalMb) ?: return ProviderCallResult.Denied
        if(signed!=null&&!signedCurrent())return ProviderCallResult.Stale
        if(signed==null)shelfArtworkEntry(card)?.let { return ProviderCallResult.Success(it.art) }
        val result: ProviderCallResult<String?> = admitted(editorial) { gateway ->
            val kind = amsSupplementalArtworkKind(card) ?: return@admitted ProviderCallResult.Success(null)
            val query = (if (kind == AppleMusicWebKind.ARTIST) card.title else "${card.title} ${card.subtitle}").take(120)
            if (query.isBlank()) return@admitted ProviderCallResult.Success(null)
            when (val response = gateway.search(kind, query, "br", limit = 25)) {
                is ProviderCallResult.Success -> {
                    var rows = (response.value.outcome as? AppleMusicWebOutcome.Complete)?.value?.items.orEmpty()
                    if(signed!=null){
                        if(!signedCurrent())return@admitted ProviderCallResult.Stale
                        amsIdentityArtworkRows(signed,rows,kind).firstNotNullOfOrNull(::amsCover)?.let{return@admitted ProviderCallResult.Success(it)}
                    }else amsSupplementalArtwork(card, rows, kind)?.let { return@admitted ProviderCallResult.Success(it) }
                    if (kind == AppleMusicWebKind.SONG) {
                        // A title-only query can recover tracks hidden behind long or joined credits.
                        val alternate = card.title.take(120)
                        if (alternate.isNotBlank() && alternate != query) {
                            val retry = gateway.search(kind, alternate, "br", limit = 25)
                            if (retry == ProviderCallResult.Denied || retry == ProviderCallResult.Stale)
                                return@admitted if (retry == ProviderCallResult.Denied) ProviderCallResult.Denied else ProviderCallResult.Stale
                            val additional = ((retry as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete)?.value?.items.orEmpty()
                            rows = (rows + additional).distinct()
                            if(signed!=null){
                                if(!signedCurrent())return@admitted ProviderCallResult.Stale
                                amsIdentityArtworkRows(signed,rows,kind).firstNotNullOfOrNull(::amsCover)?.let{return@admitted ProviderCallResult.Success(it)}
                            }else amsSupplementalArtwork(card, rows, kind)?.let { return@admitted ProviderCallResult.Success(it) }
                        }
                    }
                    if (kind == AppleMusicWebKind.ARTIST) {
                        val exact = rows.filter { it.kind == kind && it.storefront == "br" &&
                            it.title.trim().equals(card.title.trim(), true) }.distinct().singleOrNull()
                        exact?.id?.let { linkedArtworkPortrait(gateway,it) }?.let {
                            return@admitted ProviderCallResult.Success(it)
                        }
                    }
                    // A bounded optional lookup must not hold all AMS workers during MB overload.
                    // A signed strong identifier cannot be replaced by weaker name evidence.
                    if(signed!=null)return@admitted ProviderCallResult.Success(null)
                    if (!mbArtworkWorker.tryAcquire()) return@admitted ProviderCallResult.Failed(AmsArtworkWorkerBusy())
                    try {
                        val fallback = kotlinx.coroutines.withTimeoutOrNull(4_000L) {
                            if (kind == AppleMusicWebKind.ARTIST) mbLinkedArtistArtwork(card, gateway)
                            else {
                                val evidence = readAmsMbArtworkEvidence(card) ?: return@withTimeoutOrNull null
                                val identified = amsIdentityArtworkRows(evidence, rows, kind)
                                identified.firstNotNullOfOrNull(::amsCover) ?: run {
                                    // MB's explicit provider relationship can reach results not returned
                                    // by text search. Keep the source action and recheck AMS BR metadata.
                                    val linked = when (kind) {
                                        AppleMusicWebKind.SONG -> evidence.linkedSongIds.take(2).mapNotNull { id ->
                                            val result = gateway.songCollections(id,"br")
                                            when (val outcome = (result as? ProviderCallResult.Success)?.value?.outcome) {
                                                is AppleMusicWebOutcome.Complete -> outcome.value.song
                                                is AppleMusicWebOutcome.Partial -> outcome.value.song
                                                else -> null
                                            }?.takeIf { it.id == id }
                                        }
                                        AppleMusicWebKind.ALBUM -> if (evidence.linkedAlbumIds.isNotEmpty()) {
                                            val result = gateway.linkedAlbumMetadata(evidence.linkedAlbumIds,"br")
                                            ((result as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete)
                                                ?.value.orEmpty().filter { it.id in evidence.linkedAlbumIds }
                                        } else emptyList()
                                        else -> emptyList()
                                    }
                                    amsIdentityArtworkRows(evidence,linked,kind).firstNotNullOfOrNull(::amsCover)
                                }
                            }
                        }
                        ProviderCallResult.Success(fallback)
                    } finally { mbArtworkWorker.release() }
                }
                is ProviderCallResult.Failed -> response
                ProviderCallResult.Denied -> ProviderCallResult.Denied
                ProviderCallResult.Stale -> ProviderCallResult.Stale
            }
        }
        if (currentGate() !== gate || !lease.isCurrent() || (signed!=null&&!signedCurrent())) return ProviderCallResult.Stale
        if (signed==null&&result is ProviderCallResult.Success)
            rememberShelfArtwork(card, ShelfArtworkMemo(lease,gate,result.value,System.nanoTime()))
        return result
    }

    suspend fun nativeGenreDirectory(storefront: String):
        ProviderCallResult<List<AppleMusicWebGenre>> = admitted(editorial) { gateway ->
        when (val result = gateway.genres(storefront)) {
            is ProviderCallResult.Success -> {
                val rows = (result.value.outcome as? AppleMusicWebOutcome.Complete)?.value
                    ?: return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Incomplete genre directory"))
                ProviderCallResult.Success(rows)
            }
            is ProviderCallResult.Failed -> result
            ProviderCallResult.Denied -> ProviderCallResult.Denied
            ProviderCallResult.Stale -> ProviderCallResult.Stale
        }
    }

    /** Native genre IDs authorize directory lookup, not arbitrary search text.
     * Exact source labels establish membership; no ranking or freshness claim. */
    private suspend fun nativeGenreLanding(id: String, storefront: String, tag:String):
        ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> = admitted(editorial) { gateway ->
        val directory = when (val result = gateway.genres(storefront)) {
            is ProviderCallResult.Success -> (result.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
            is ProviderCallResult.Failed -> return@admitted result
            ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
            ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
        }
        val category = com.music.aria.data.catalog.metadata.observedAmsGenres(directory,storefront)
            .singleOrNull { it.key.nativeId == id }
            ?: return@admitted ProviderCallResult.Success(AppleMusicWebOutcome.Unavailable("Genre not in native directory"))
        val shelves = mutableListOf<HomeShelf>()
        val pending=mutableListOf<AmsEditorialRequest>()
        var incomplete = false
        for (kind in listOf(AppleMusicWebKind.ALBUM, AppleMusicWebKind.SONG, AppleMusicWebKind.ARTIST)) {
            when (val result = gateway.search(kind,category.title,storefront,limit=25)) {
                ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                is ProviderCallResult.Failed -> {
                    if ((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))
                        return@admitted result
                    incomplete = true
                }
                is ProviderCallResult.Success -> {
                    val page = (result.value.outcome as? AppleMusicWebOutcome.Complete)?.value
                    if (page == null) incomplete = true
                    else {
                        if(page.unresolvedReferences>0)incomplete=true
                        page.nextCursor?.let{pending+=AmsEditorialRequest.SearchGenre(tag,id,category.title,storefront,kind,it)}
                        projectNativeAmsGenreShelf(category.title,storefront,kind,page.items)?.let { shelves += it }
                    }
                }
            }
        }
        val page = AmsEditorialPage(shelves,pending)
        ProviderCallResult.Success(if (incomplete)
            AppleMusicWebOutcome.Partial(page,AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED)
            else AppleMusicWebOutcome.Complete(page))
    }

    /** Read the official directory once, under charts rather than editorial permission. */
    suspend fun dailyChartTiles(): ProviderCallResult<List<AmsDailyChartTile>> =
        admitted(ProviderCapability.CHART_MOST_PLAYED) { gateway ->
            when (val result = gateway.dailyChartDirectory()) {
                is ProviderCallResult.Success -> {
                    val directory = (result.value.outcome as? AppleMusicWebOutcome.Complete)?.value
                        ?: return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Incomplete chart directory"))
                    ProviderCallResult.Success(projectAmsDailyChartDirectory(directory))
                }
                is ProviderCallResult.Failed -> result
                ProviderCallResult.Denied -> ProviderCallResult.Denied
                ProviderCallResult.Stale -> ProviderCallResult.Stale
            }
        }

    suspend fun dailyChartSharedDetail(tile: AmsDailyChartTile):
        ProviderCallResult<AppleMusicWebOutcome<com.music.aria.ui.screens.AppleSharedDetail>> =
        admitted(ProviderCapability.CHART_MOST_PLAYED) { gateway ->
            val route = AppleMusicWebNativeRoute.parse(tile.card.browseId)
            if (route == null || route.kind != AppleMusicWebKind.PLAYLIST ||
                route.storefront != tile.country || route.id != tile.ref.id ||
                resolveAppleMusicWebDailyChart(listOf(tile.ref),tile.country) != tile.ref)
                return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Invalid daily chart identity"))
            when (val result = gateway.dailyChart(tile.country,tile.ref)) {
                is ProviderCallResult.Success -> {
                    val source = result.value.outcome
                    val chart = when (source) {
                        is AppleMusicWebOutcome.Complete -> source.value
                        is AppleMusicWebOutcome.Partial -> source.value
                        is AppleMusicWebOutcome.Unavailable -> return@admitted ProviderCallResult.Success(source)
                    }
                    if (chart.region != tile.country || chart.playlist.scopedId != route.browseId)
                        return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Wrong daily chart identity"))
                    val partial = source is AppleMusicWebOutcome.Partial
                    val identity = chart.playlist.copy(artworkUrl=chart.playlist.artworkUrl ?: tile.ref.artworkUrl)
                    val detail = com.music.aria.ui.screens.appleMusicWebAsSharedDetail(
                        route.browseId,AppleMusicWebNativeDetail.Playlist(AppleMusicWebPlaylist(identity,chart.songs)),partial)
                        ?: return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Invalid chart detail"))
                    ProviderCallResult.Success(if (source is AppleMusicWebOutcome.Partial)
                        AppleMusicWebOutcome.Partial(detail,source.reason) else AppleMusicWebOutcome.Complete(detail))
                }
                is ProviderCallResult.Failed -> result
                ProviderCallResult.Denied -> ProviderCallResult.Denied
                ProviderCallResult.Stale -> ProviderCallResult.Stale
            }
        }

    /** Country chart reads never borrow editorial or search permission.
     * Follow only the source cursor; do not re-sort, merge or infer positions. */
    suspend fun countryChart(country: String, albums: Boolean):
        ProviderCallResult<AmsCountryChartResult> =
        admitted(ProviderCapability.CHART_MOST_PLAYED) { gateway ->
            val territory = com.music.aria.data.catalog.metadata.knownAppleChartTerritory(country)
                ?: return@admitted ProviderCallResult.Failed(IllegalArgumentException("Unknown chart territory"))
            val kind = if (albums) AppleMusicWebKind.ALBUM else AppleMusicWebKind.SONG
            // Rankings can change between requests. Ask for one atomic Top 100
            // album snapshot first; the existing proven song path is unchanged.
            // If the API caps the page, follow only its own continuation.
            var limit = if (albums) 100 else 25
            var restarted = false
            while (true) {
                val rows = mutableListOf<AppleMusicWebItem>()
                val seen = hashSetOf<String>()
                val visited = hashSetOf<String>()
                var cursor: String? = null
                var restart = false
                for (index in 1..8) {
                    val page = when (val result = gateway.mostPlayedChart(kind,country,limit=limit,cursor=cursor)) {
                        is ProviderCallResult.Success -> (result.value.outcome as? AppleMusicWebOutcome.Complete)?.value
                            ?: return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Partial chart page"))
                        is ProviderCallResult.Failed -> {
                            // A storefront may reject a larger requested page.
                            // Retry once using the established smaller request,
                            // only for explicit request-validation HTTP errors.
                            if (index == 1 && limit == 100 &&
                                (result.cause as? AppleMusicWebHttpException)?.status in setOf(400,422)) {
                                limit = 25
                                restart = true
                                break
                            }
                            return@admitted result
                        }
                        ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                        ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    }
                    if (page.storefront != country || page.genreId != null || page.kind != kind ||
                        page.items.any { it.kind != kind || it.storefront != country })
                        return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Invalid chart membership"))
                    if (page.items.any { !seen.add(it.scopedId) }) {
                        // Never deduplicate and renumber a moving chart. Discard
                        // the entire snapshot, then retry from the origin once.
                        if (index > 1 && !restarted) {
                            restarted = true
                            restart = true
                            break
                        }
                        return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Overlapping chart pages"))
                    }
                    rows += page.items
                    cursor = page.nextCursor
                    if (rows.size >= 100 || cursor == null) break
                    if (page.items.isEmpty() || !visited.add(cursor))
                        return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Invalid chart cursor"))
                }
                if (restart) continue
                if (rows.isEmpty() || (rows.size < 100 && cursor != null))
                    return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Incomplete chart"))
                val projected = projectAmsCountryChart(territory,albums,rows.take(100),System.currentTimeMillis())
                    ?: return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("No verified chart rows"))
                return@admitted ProviderCallResult.Success(projected)
            }
            @Suppress("UNREACHABLE_CODE")
            ProviderCallResult.Failed(AppleMusicWebProtocolException("Incomplete chart"))
        }

    /** Track evidence supplements curators and also works without a curator.
     * Search permission is independent and optional; never promote a search
     * keyword, broad parent label or foreign storefront into a style match. */
    /** The source index is local. Only the existing Apple provider hydrates
     * known artist IDs in one bounded metadata batch; no specialist endpoint
     * is called and no artist context becomes recording genre membership. */
    suspend fun genre(tag: String, storefront: String, refresh: Boolean = false):
        ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> =
        enrichSourceGenre(tag,storefront) { providerGenre(tag,storefront,refresh) }

    /** Source index hydration independent of native genre availability or editorial ownership.
     * Only known typed IDs are requested; does not fetch the provider genre landing. */
    suspend fun sourceGenre(tag: String, storefront: String): ProviderCallResult<AriaSourceGenreProjection> {
        val trace = CatalogDecisionTrace.begin(provider,CatalogEditorialSurface.GENRE,"aria_source_index",tag)
        val result = enrichSourceGenre(tag,storefront) {
            ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(emptyList())))
        }
        return when (result) {
            is ProviderCallResult.Success -> {
                val page = when(val outcome=result.value) {
                    is AppleMusicWebOutcome.Complete -> outcome.value
                    is AppleMusicWebOutcome.Partial -> outcome.value
                    else -> AmsEditorialPage(emptyList())
                }
                val projection=withContext(Dispatchers.IO) {
                    ariaSourceGenreProjection(tag,storefront,page.shelves,sourceArtistSeeds,sourceTrackSeeds)
                }
                trace?.snapshot("source_projection","hydrated",projection.shelves)
                ProviderCallResult.Success(projection)
            }
            is ProviderCallResult.Failed -> result
            ProviderCallResult.Denied -> ProviderCallResult.Denied
            ProviderCallResult.Stale -> ProviderCallResult.Stale
        }
    }

    private suspend fun enrichSourceGenre(tag:String,storefront:String,
        readBase:suspend () -> ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>>):
        ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> {
        val trace = CatalogDecisionTrace.begin(provider,CatalogEditorialSurface.GENRE,"aria_source_index",tag)
        val (hasArtists,hasTracks)=withContext(Dispatchers.IO) {
            ariaSourceArtistCandidates(sourceArtistSeeds,tag,storefront).isNotEmpty() to
                ariaSourceTrackCandidates(sourceTrackSeeds,tag,storefront).isNotEmpty()
        }
        if(!hasArtists && !hasTracks) {
            trace?.event("source_candidates","no_local_rows")
            return readBase()
        }
        trace?.event("source_candidates","local_rows_available",counts=mapOf("artistRoutes" to if(hasArtists) 1 else 0,"trackRoutes" to if(hasTracks) 1 else 0))
        val gate=currentGate()?:return ProviderCallResult.Denied
        val ticket=gate.open(editorial,provider)?:return ProviderCallResult.Denied
        fun current()=currentGate()===gate && gate.accept(ticket)
        fun terminal(r:ProviderCallResult<*>)=r is ProviderCallResult.Failed &&
            (r.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)
        val existing=readBase()
        if(!current() || existing==ProviderCallResult.Stale)return ProviderCallResult.Stale
        if(existing==ProviderCallResult.Denied || terminal(existing))return existing
        val outcome=(existing as? ProviderCallResult.Success)?.value
        val baseline=when(outcome){
            is AppleMusicWebOutcome.Complete->outcome.value
            is AppleMusicWebOutcome.Partial->outcome.value
            else->AmsEditorialPage(emptyList())
        }
        var page=baseline
        fun result():ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> =
            if(page==baseline)existing else ProviderCallResult.Success(when(outcome){
                is AppleMusicWebOutcome.Complete->AppleMusicWebOutcome.Complete(page)
                is AppleMusicWebOutcome.Partial->AppleMusicWebOutcome.Partial(page,outcome.reason)
                else->AppleMusicWebOutcome.Partial(page,AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED)
            })
        if(hasArtists) {
            val excluded=(page.shelves.flatMap{it.items}.mapNotNull{it.browseId}+page.rejectedIds)
                .mapNotNull{AppleMusicWebNativeRoute.parse(it)?.takeIf{r->r.kind==AppleMusicWebKind.ARTIST && r.storefront==storefront}?.id}.toSet()
            val candidates=withContext(Dispatchers.IO){ariaSourceArtistCandidates(sourceArtistSeeds,tag,storefront,excluded)}
            if(candidates.isNotEmpty()){
                val supplement=admitted(editorial){gateway->
                    when(val read=gateway.linkedArtistMetadata(candidates.map{it.id},storefront)){
                        is ProviderCallResult.Success->{
                            val rows=(read.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
                            ProviderCallResult.Success(ariaSourceArtistShelf(candidates,rows,storefront))
                        }
                        is ProviderCallResult.Failed->read
                        ProviderCallResult.Denied->ProviderCallResult.Denied
                        ProviderCallResult.Stale->ProviderCallResult.Stale
                    }
                }
                if(!current() || supplement==ProviderCallResult.Stale)return ProviderCallResult.Stale
                if(supplement==ProviderCallResult.Denied)return ProviderCallResult.Denied
                if(terminal(supplement))return result()
                (supplement as? ProviderCallResult.Success)?.value?.let { page=withAriaSourceArtists(page,it) }
            }
        }
        if(hasTracks){
            val known=page.shelves.flatMap{it.items}
            val prefix="apple_music_web:$storefront:song:"
            val excluded=(known.mapNotNull{it.browseId}+page.rejectedIds)
                .filter{it.startsWith(prefix)}.map{it.removePrefix(prefix)}.toSet()
            val excludedIsrc=known.mapNotNull{it.recordingIsrc}.toSet()
            val candidates=withContext(Dispatchers.IO){ariaSourceTrackCandidates(sourceTrackSeeds,tag,storefront,excluded,excludedIsrc)}
            if(candidates.isNotEmpty()){
                val supplement=admitted(editorial){gateway->
                    when(val read=gateway.linkedSongMetadata(candidates.map{it.id},emptyList(),storefront)){
                        is ProviderCallResult.Success->{
                            val rows=(read.value.outcome as? AppleMusicWebOutcome.Complete)?.value?.rows.orEmpty()
                            ProviderCallResult.Success(ariaSourceTrackShelf(candidates,rows,storefront))
                        }
                        is ProviderCallResult.Failed->read
                        ProviderCallResult.Denied->ProviderCallResult.Denied
                        ProviderCallResult.Stale->ProviderCallResult.Stale
                    }
                }
                if(!current() || supplement==ProviderCallResult.Stale)return ProviderCallResult.Stale
                if(supplement==ProviderCallResult.Denied)return ProviderCallResult.Denied
                (supplement as? ProviderCallResult.Success)?.value?.let{page=withAriaSourceTracks(page,it)}
            }
        }
        if(!current())return ProviderCallResult.Stale
        trace?.event("source_admission","complete",baseline.shelves.sumOf{it.items.size},page.shelves.sumOf{it.items.size})
        return result()
    }

    private suspend fun providerGenre(tag: String, storefront: String, refresh: Boolean = false):
        ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> {
        com.music.aria.data.catalog.metadata.amsNativeGenreId(tag)?.let { id ->
            return nativeGenreLanding(id, storefront,tag)
        }
        if (tag !in amsEditorialStyleParents) {
            val curated = curatedGenre(tag,storefront,refresh)
            val outcome = (curated as? ProviderCallResult.Success)?.value ?: return curated
            val existing = when (outcome) {
                is AppleMusicWebOutcome.Complete -> outcome.value
                is AppleMusicWebOutcome.Partial -> outcome.value
                is AppleMusicWebOutcome.Unavailable -> AmsEditorialPage(emptyList())
            }
            if (existing.shelves.any { it.catalogRole == CatalogShelfRole.GENRE_RELEASES && it.items.isNotEmpty() })
                return curated
            val gate = currentGate() ?: return ProviderCallResult.Stale
            val ticket = gate.open(ProviderCapability.CATALOG_SEARCH,provider) ?: return curated
            // Only an absent native release room needs this bounded current-release
            // bridge. The signed index supplies the independent complete catalog.
            val supplement = rootRecentReleaseSearch(tag,storefront)
            if (currentGate() !== gate || !gate.accept(ticket) || supplement == ProviderCallResult.Stale)
                return ProviderCallResult.Stale
            if (supplement == ProviderCallResult.Denied) return ProviderCallResult.Denied
            if (supplement is ProviderCallResult.Failed) {
                if ((supplement.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return supplement
                return curated
            }
            val searchPage = (supplement as? ProviderCallResult.Success)?.value ?: return curated
            val merged = existing.copy(shelves=searchPage.shelves+existing.shelves,pending=(existing.pending+searchPage.pending).distinct())
            return ProviderCallResult.Success(if (outcome is AppleMusicWebOutcome.Partial)
                AppleMusicWebOutcome.Partial(merged,outcome.reason) else AppleMusicWebOutcome.Complete(merged))
        }
        val gate = currentGate() ?: return ProviderCallResult.Denied
        val editorialTicket = gate.open(editorial,provider) ?: return ProviderCallResult.Denied
        val searchTicket = gate.open(ProviderCapability.CATALOG_SEARCH,provider)
        fun editorialCurrent() = currentGate() === gate && gate.accept(editorialTicket)
        val styleArtistCache = mutableMapOf<String,AppleMusicWebArtist>()
        val curated = curatedGenre(tag,storefront,refresh,styleArtistCache)
        if (!editorialCurrent()) return ProviderCallResult.Stale
        if (curated == ProviderCallResult.Denied || curated == ProviderCallResult.Stale ||
            searchTicket == null) return curated
        if (curated is ProviderCallResult.Failed &&
            (curated.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return curated
        if (!editorialCurrent() || !gate.accept(searchTicket)) return ProviderCallResult.Stale
        // Curator modules already prove releases and artists. Use their
        // coverage only to budget the optional direct-metadata enrichment,
        // never to claim exact style membership for their native items.
        val curatedOutcome = (curated as? ProviderCallResult.Success)?.value
        val curatedShelves = when (curatedOutcome) {
            is AppleMusicWebOutcome.Complete -> curatedOutcome.value.shelves
            is AppleMusicWebOutcome.Partial -> curatedOutcome.value.shelves
            else -> emptyList()
        }
        val priorRejected = when (curatedOutcome) {
            is AppleMusicWebOutcome.Complete -> curatedOutcome.value.rejectedIds
            is AppleMusicWebOutcome.Partial -> curatedOutcome.value.rejectedIds
            else -> emptySet()
        }
        val curatedArtistIds = curatedShelves.flatMap { shelf -> shelf.items.mapNotNull { item ->
            AppleMusicWebNativeRoute.parse(item.browseId)?.takeIf {
                it.kind==AppleMusicWebKind.ARTIST && it.storefront==storefront
            }?.id
        } }.toSet()
        val tracks = trackStyleShelf(tag,storefront,styleArtistCache,curatedShelves,priorRejected)
        if (!editorialCurrent() || !gate.accept(searchTicket) || tracks == ProviderCallResult.Stale)
            return ProviderCallResult.Stale
        if (tracks is ProviderCallResult.Failed &&
            (tracks.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return tracks
        if (tracks == ProviderCallResult.Denied) return ProviderCallResult.Denied
        val discovery = (tracks as? ProviderCallResult.Success)?.value
        val outcome = (curated as? ProviderCallResult.Success)?.value
            ?: AppleMusicWebOutcome.Partial(AmsEditorialPage(emptyList()),AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED)
        val page = when (outcome) {
            is AppleMusicWebOutcome.Complete -> outcome.value
            is AppleMusicWebOutcome.Partial -> outcome.value
            is AppleMusicWebOutcome.Unavailable -> AmsEditorialPage(emptyList())
        }
        val composition = amsMergeStyleMetadataShelf(discovery?.albums,page.shelves,storefront)
        if (styleQualityAudit != null || CatalogDecisionTrace.enabled()) traceStyle(tag,"curator","observed",
            "read=${when(outcome) { is AppleMusicWebOutcome.Complete -> "complete"; is AppleMusicWebOutcome.Partial -> outcome.reason.name; else -> "unavailable" }}|releases=${amsStyleCoverage(page.shelves,storefront).releases.size}|afterMerge=${amsStyleCoverage(composition.shelves,storefront).releases.size}|conflicts=${composition.rejectedIds.size}")
        if (styleQualityAudit != null || CatalogDecisionTrace.enabled()) traceStyle(tag,"exact-metadata","observed",
            "releases=${discovery?.releases?.items?.size ?: 0}|relatedReleases=${amsStyleCoverage(discovery?.related.orEmpty(),storefront).releases.size}")
        val rejectedIds = page.rejectedIds + composition.rejectedIds
        var rails = amsNormalizeStyleRails(
            listOfNotNull(discovery?.releases,discovery?.songs,discovery?.artists) +
                composition.shelves + discovery?.related.orEmpty(),rejectedIds)
        val coverageBeforePlaylistFallback = amsStyleCoverage(rails,storefront)
        if (coverageBeforePlaylistFallback.needsEnrichment) {
            val fallback = searchedStylePlaylists(tag,storefront,composition.excludedIds,styleArtistCache,
                rejectedIds=composition.rejectedIds,knownCoverage=coverageBeforePlaylistFallback,
                searchCandidateArtistIds=discovery?.searchCandidateArtistIds.orEmpty(),
                seedArtistIds=curatedArtistIds)
            if (!editorialCurrent() || !gate.accept(searchTicket) || fallback == ProviderCallResult.Stale)
                return ProviderCallResult.Stale
            if (fallback == ProviderCallResult.Denied) return ProviderCallResult.Denied
            if (fallback is ProviderCallResult.Failed &&
                (fallback.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return fallback
            for (observed in (fallback as? ProviderCallResult.Success)?.value.orEmpty()) {
                val extra = observed.copy(items=observed.items.filterNot { it.browseId in composition.rejectedIds })
                if (extra.items.isEmpty()) continue
                val index = rails.indexOfFirst { it.title == extra.title }
                rails = if (index < 0) rails + extra else rails.mapIndexed { i,rail ->
                    if (i == index) rail.copy(items=(rail.items + extra.items).distinctBy { it.browseId }) else rail
                }
            }
        }
        if (!editorialCurrent() || !gate.accept(searchTicket)) return ProviderCallResult.Stale
        // Exact, reviewed album nominations are a distinct evidence source.
        // Only use this bounded fallback when no songs or albums survived.
        if (rails.none { rail -> rail.items.any {
            amsSongStorefront(it.browseId)==storefront ||
                AppleMusicWebNativeRoute.parse(it.browseId)?.kind==AppleMusicWebKind.ALBUM
        } }) {
            val references = referencedStyleAlbums(tag,storefront,styleArtistCache)
            if (!editorialCurrent() || !gate.accept(searchTicket) || references==ProviderCallResult.Stale)
                return ProviderCallResult.Stale
            if (references==ProviderCallResult.Denied) return ProviderCallResult.Denied
            if (references is ProviderCallResult.Failed &&
                (references.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return references
            for (shelf in (references as? ProviderCallResult.Success)?.value.orEmpty()) {
                val safe=shelf.copy(items=shelf.items.filterNot { it.browseId in composition.rejectedIds })
                if (safe.items.isEmpty()) continue
                val index=rails.indexOfFirst { it.title==safe.title }
                rails=if (index<0) rails+safe else rails.mapIndexed { i,old ->
                    if (i==index) old.copy(items=(old.items+safe.items).distinctBy { it.browseId }.take(24)) else old
                }
            }
        }
        val knownRecent = amsStyleCoverage(rails,storefront).releases
        if (styleQualityAudit != null || CatalogDecisionTrace.enabled()) traceStyle(tag,"before-recent-search","observed","releases=${knownRecent.size}")
        if (knownRecent.size < 4) {
            val recent = searchedRecentStyleReleases(tag,storefront,knownRecent + composition.rejectedIds,
                target = 4 - knownRecent.size)
            if (!editorialCurrent() || !gate.accept(searchTicket) || recent == ProviderCallResult.Stale)
                return ProviderCallResult.Stale
            if (recent == ProviderCallResult.Denied) return ProviderCallResult.Denied
            if (recent is ProviderCallResult.Failed &&
                (recent.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return recent
            (recent as? ProviderCallResult.Success)?.value?.let { shelf ->
                val index=rails.indexOfFirst { it.title==shelf.title }
                rails=if (index<0) rails+shelf else rails.mapIndexed { i,rail ->
                    if (i==index) rail.copy(items=(rail.items+shelf.items).distinctBy { it.browseId }.take(24)) else rail
                }
            }
        }
        // Never restore the pre-validation snapshot if all candidates conflicted.
        rails = amsNormalizeStyleRails(rails,rejectedIds)
        val finalCoverage = amsStyleCoverage(rails,storefront)
        traceStyle(tag,"final-coverage",if(finalCoverage.needsEnrichment) "underfilled" else "target_met",
            "albums=${finalCoverage.albums.size}|songs=${finalCoverage.songs.size}|" +
                "artists=${finalCoverage.artists.size}|releases=${finalCoverage.releases.size}|" +
                "sections=${finalCoverage.sections}|missingAlbums=${(12-finalCoverage.albums.size).coerceAtLeast(0)}|" +
                "missingSongs=${(12-finalCoverage.songs.size).coerceAtLeast(0)}|" +
                "missingArtists=${(8-finalCoverage.artists.size).coerceAtLeast(0)}|" +
                "missingReleases=${(4-finalCoverage.releases.size).coerceAtLeast(0)}|" +
                "missingSections=${(5-finalCoverage.sections).coerceAtLeast(0)}|" +
                "pending=${page.pending.size}|rejected=${rejectedIds.size}")
        val exactIds = rails.filter { it.title == "Músicas do estilo" }
            .flatMap { it.items }.mapNotNull { it.browseId }.toSet()
        android.util.Log.d("AMSStyle", "tag=$tag exactAlbums=${discovery?.albums?.items?.size ?: 0}" +
            " exactSongs=${exactIds.size} exactArtists=${discovery?.artists?.items?.size ?: 0}" +
            " playlistSongs=${rails.filter { it.title == "Músicas das playlists" }.sumOf { it.items.size }}")
        if (rails.isEmpty() && composition.rejectedIds.isEmpty()) return curated
        // Keep exclusion evidence even when no cards survive. A refresh may
        // need to withdraw those identities from an earlier visible snapshot.
        val merged = page.copy(shelves=rails.map { it.withAmsGenreRole() },rejectedIds=page.rejectedIds + composition.rejectedIds)
        return ProviderCallResult.Success(when {
            outcome is AppleMusicWebOutcome.Partial -> AppleMusicWebOutcome.Partial(merged,outcome.reason)
            discovery?.incomplete == true || tracks is ProviderCallResult.Failed ->
                AppleMusicWebOutcome.Partial(merged,AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED)
            else -> AppleMusicWebOutcome.Complete(merged)
        })
    }

    /** Search terms nominate candidates only. A recent date AND an exact
     * album label or verified linked song are mandatory, never a parent label. */
    /**
     * Reviewed work-level references, not an artist-level genre assignment.
     * See AllMusic Ambient Techno artist overview and Apple album pages:
     * 1753966586, 1668862636, 1018640096, 1250961234, 260885119,
     * 157212562, 1687117665. Storefront availability is revalidated on every read.
     */
    private suspend fun referencedStyleAlbums(tag: String, market: String,
        artistCache: MutableMap<String,AppleMusicWebArtist>):
        ProviderCallResult<List<HomeShelf>> = admitted(editorial) { gateway ->
            val references=if (tag=="ambient techno" && market=="br") listOf(
                Triple("1753966586","Gas","Gas"),
                Triple("1668862636","Selected Ambient Works 85-92","Aphex Twin"),
                Triple("1018640096","Microgravity","Biosphere"),
                Triple("1250961234","Electro-Soma","B12"),
                Triple("260885119","Bytes","Black Dog Productions"),
                Triple("157212562","Colourform","Higher Intelligence Agency"),
                Triple("1687117665","76:14","Global Communication"),
            ) else emptyList()
            if (references.isEmpty()) return@admitted ProviderCallResult.Success(emptyList())
            val albums=mutableListOf<AppleMusicWebItem>()
            val songs=mutableListOf<AppleMusicWebItem>()
            val artists=mutableListOf<AppleMusicWebItem>()
            for ((id,title,credit) in references) {
                val album=when(val result=gateway.album(id,market)) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> {
                        if ((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return@admitted result
                        styleAudit?.invoke("reference-album tag=$tag id=$id failed")
                        continue
                    }
                    is ProviderCallResult.Success -> when(val outcome=result.value.outcome) {
                        is AppleMusicWebOutcome.Complete -> outcome.value
                        is AppleMusicWebOutcome.Partial -> outcome.value
                        else -> continue
                    }
                }
                val item=album.identity
                if (item.kind!=AppleMusicWebKind.ALBUM || item.id!=id || item.storefront!=market ||
                    !item.title.trim().equals(title,true) || !item.artistName.orEmpty().trim().equals(credit,true) ||
                    appleMusicWebVerifiedStoreUrl(item)==null) {
                    styleAudit?.invoke("reference-album tag=$tag id=$id rejected title=${item.title} credit=${item.artistName}")
                    continue
                }
                val linked=amsStyleVerifiedSongRows(album.tracks,market).filter { amsStyleSongAlbumId(it,market)==id }
                albums += item
                songs += linked
                artists += album.artists.filter { it.kind==AppleMusicWebKind.ARTIST && it.storefront==market &&
                    it.title.trim().equals(credit,true) && appleMusicWebVerifiedStoreUrl(it)!=null }
                styleAudit?.invoke("reference-album tag=$tag id=$id tracks=${linked.size} artists=${album.artists.size}")
            }
            val shelf=amsStyleTrackAlbumShelf(albums.map { it.id },market,albums)
                ?: return@admitted ProviderCallResult.Success(emptyList())
            val related=when(val result=enrichPlaylistStyle(gateway,tag,market,shelf.items,albums,
                seedArtistIds=artists.map { it.id }.toSet(),exactAlbumEvidence=true,artistCache=artistCache)) {
                ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                is ProviderCallResult.Failed -> return@admitted result
                is ProviderCallResult.Success -> result.value.shelves
            }
            ProviderCallResult.Success(listOfNotNull(
                shelf,
                amsStyleSongShelf(songs,market,null)?.withAmsGenreHeading("Músicas dos álbuns do estilo"),
                amsStylePlaylistArtistCards(artists,market)?.withAmsGenreHeading("Artistas dos álbuns do estilo"),
            )+related)
        }

    private suspend fun rootRecentReleaseSearch(tag: String, market: String):
        ProviderCallResult<AmsEditorialPage> = admitted(editorial) { gateway ->
            val today = java.time.LocalDate.now()
            val rows = mutableListOf<AppleMusicWebItem>()
            var cursor: String? = null
            var following:String?=null
            val visited = hashSetOf<String>()
            for (index in 1..2) {
                val result = gateway.search(AppleMusicWebKind.ALBUM,tag,market,page=index,limit=25,continuation=cursor)
                val page = when (result) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> return@admitted result
                    is ProviderCallResult.Success -> when (val outcome = result.value.outcome) {
                        is AppleMusicWebOutcome.Complete -> outcome.value
                        is AppleMusicWebOutcome.Partial -> outcome.value
                        else -> break
                    }
                }
                cursor?.let{visited.add(it)}
                rows += page.items
                val next=page.nextCursor
                if(next!=null&&next in visited)return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Cyclic root search"))
                following=next
                val shelf = amsRootRecentAlbumShelf(rows,market,tag,today)
                if ((shelf?.items?.size ?: 0) >= 4 || next==null) break
                cursor=next
            }
            val pending=following?.let{AmsEditorialRequest.SearchGenre(tag,null,tag,market,AppleMusicWebKind.ALBUM,it,visited.toSet())}
            ProviderCallResult.Success(AmsEditorialPage(listOfNotNull(amsRootRecentAlbumShelf(rows,market,tag,today)),listOfNotNull(pending)))
        }

    private suspend fun searchedRecentStyleReleases(tag: String, market: String, excluded: Set<String>, target: Int):
        ProviderCallResult<HomeShelf?> = admitted(editorial) { gateway ->
            val today=java.time.LocalDate.now()
            val rows=mutableListOf<AppleMusicWebItem>()
            val songs=mutableListOf<AppleMusicWebItem>()
            val hydrated=mutableSetOf<String>()
            fun shelf(): HomeShelf? {
                val ids=(amsStyleAlbumLabelIds(rows,market,tag)+amsStyleTrackAlbumIds(songs,market,tag))
                    .filterNot { "apple_music_web:$market:album:$it" in excluded }
                return amsStyleRecentReleaseShelf(ids,market,rows,today)
            }
            val needed=target.coerceIn(1,4)
            val localized=amsStyleDiscoveryQueries(tag).last()
            val queries=listOf("$tag ${today.year}","$tag new releases","$localized lançamentos").distinct()
            suspend fun hydrate(): ProviderCallResult<Unit> {
                // Prefer exact linked tracks with a recent date as nominations,
                // but require the album's own verified release date for display.
                val ids=amsStyleRecentHydrationIds(songs,market,tag,today,hydrated,excluded)
                if (ids.isEmpty()) return ProviderCallResult.Success(Unit)
                hydrated += ids
                return when (val result=gateway.linkedAlbumMetadata(ids,market)) {
                    ProviderCallResult.Denied -> ProviderCallResult.Denied
                    ProviderCallResult.Stale -> ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> {
                        if ((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) result
                        else ProviderCallResult.Success(Unit)
                    }
                    is ProviderCallResult.Success -> {
                        val metadata=when (val outcome=result.value.outcome) {
                            is AppleMusicWebOutcome.Complete -> outcome.value
                            is AppleMusicWebOutcome.Partial -> outcome.value
                            else -> emptyList()
                        }
                        rows += metadata.filter { it.id in ids }
                        ProviderCallResult.Success(Unit)
                    }
                }
            }
            // Preserve the first-page budget; follow a second source-issued
            // cursor only when the verified release shortfall remains.
            for (query in queries) {
                for (kind in listOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.SONG)) {
                    var cursor: String? = null
                    val visited=hashSetOf<String>()
                    for (index in 1..2) {
                        val page=when (val result=gateway.search(kind,query,market,
                            page=index,limit=25,continuation=cursor)) {
                            ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                            ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                            is ProviderCallResult.Failed -> {
                                if ((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return@admitted result
                                break
                            }
                            is ProviderCallResult.Success -> when(val outcome=result.value.outcome) {
                                is AppleMusicWebOutcome.Complete -> outcome.value
                                is AppleMusicWebOutcome.Partial -> outcome.value
                                else -> break
                            }
                        }
                        if (kind==AppleMusicWebKind.ALBUM) rows += page.items
                        else {
                            songs += page.items
                            when (val result=hydrate()) {
                                ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                                ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                                is ProviderCallResult.Failed -> return@admitted result
                                is ProviderCallResult.Success -> Unit
                            }
                        }
                        if ((shelf()?.items?.size ?: 0)>=needed) break
                        val next=page.nextCursor ?: break
                        if (page.items.isEmpty() || !visited.add(next)) break
                        cursor=next
                    }
                    if ((shelf()?.items?.size ?: 0)>=needed) break
                }
                if ((shelf()?.items?.size ?: 0)>=needed) break
            }
            // Ranked results may expose only parent labels. Re-read a small
            // pool of date-nominated native album IDs before giving up. The
            // same strict shelf projection requires independent exact labels.
            if ((shelf()?.items?.size ?: 0)<needed) {
                val nominations=amsRecentBroadAlbumNominations(rows,songs,market,today,excluded,hydrated)
                if (nominations.isNotEmpty()) when(val result=gateway.linkedAlbumMetadata(nominations,market)) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> {
                        if ((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return@admitted result
                    }
                    is ProviderCallResult.Success -> {
                        val metadata=when(val outcome=result.value.outcome) {
                            is AppleMusicWebOutcome.Complete -> outcome.value
                            is AppleMusicWebOutcome.Partial -> outcome.value
                            else -> emptyList()
                        }
                        rows += metadata.filter { it.id in nominations && it.storefront==market && it.kind==AppleMusicWebKind.ALBUM }
                    }
                }
                if (styleQualityAudit != null || CatalogDecisionTrace.enabled()) traceStyle(tag,"recent-hydration","observed","nominated=${nominations.size}|accepted=${shelf()?.items?.size ?: 0}")
            }
            val projected=shelf()
            if (styleQualityAudit != null || CatalogDecisionTrace.enabled()) traceStyle(tag,"recent-search","observed","albumRows=${rows.size}|songRows=${songs.size}|exactAlbums=${amsStyleAlbumLabelIds(rows,market,tag).size}|exactSongAlbums=${amsStyleTrackAlbumIds(songs,market,tag).size}|accepted=${projected?.items?.size ?: 0}")
            styleAudit?.invoke("recent-search tag=$tag albums=${rows.size} songs=${songs.size} exactAlbums=${amsStyleAlbumLabelIds(rows,market,tag).size} exactSongs=${amsStyleTrackAlbumIds(songs,market,tag).size} accepted=${projected?.items?.size ?: 0}")
            android.util.Log.d("AMSStyle","recent-search tag=$tag albums=${rows.size} songs=${songs.size} accepted=${projected?.items?.size ?: 0}")
            ProviderCallResult.Success(projected)
        }

    private data class PlaylistStyleEnrichment(val shelves: List<HomeShelf>, val incomplete: Boolean)

    private suspend fun enrichPlaylistStyle(
        gateway: AppleMusicWebEditorialGateway, tag: String, market: String,
        playlistAlbums: List<ShelfItem>, playlistAlbumMetadata: List<AppleMusicWebItem>,
        seedArtistIds: Set<String> = emptySet(), exactAlbumEvidence: Boolean = false,
        knownReleaseIds: Set<String> = emptySet(),
        artistCache: MutableMap<String,AppleMusicWebArtist> = mutableMapOf(),
        exactAlbumIds: List<String> = emptyList(),
        exactSongArtistIds: List<String> = emptyList(),
        verifiedPlaylistSongs: List<AppleMusicWebItem> = emptyList(),
        searchCandidateArtistIds: List<String> = emptyList(),
    ): ProviderCallResult<PlaylistStyleEnrichment> {
        val shelves=mutableListOf<HomeShelf>()
        var incomplete=false
        // Direct playlist releases retain their editorial provenance.
        val visibleAlbumIds=playlistAlbums.mapNotNull {
            AppleMusicWebNativeRoute.parse(it.browseId)?.id
        }.distinct()
        // Playlist metadata came from verified track links. The visual cap must
        // not truncate the identity pool. Direct search still uses only admitted IDs.
        val verifiedAlbumIds = if (exactAlbumEvidence)
            (visibleAlbumIds + exactAlbumIds).distinct()
        else (visibleAlbumIds + amsStyleVerifiedLinkedAlbumIds(playlistAlbumMetadata,market)).distinct()
        if (!exactAlbumEvidence) amsStyleRecentReleaseShelf(verifiedAlbumIds,market,playlistAlbumMetadata,
            heading="Lançamentos das playlists")?.let { shelves += it }
        // Artist identity is resolved from exact album relationships, not names.
        // Reuse verified metadata artist IDs first; fall back to bounded album detail reads.
        val admittedAlbums=playlistAlbumMetadata.filter { it.id in verifiedAlbumIds }
        val albumArtists=amsStylePlaylistArtistCandidates(admittedAlbums,market,36)
        val releasesUnderfilled=(knownReleaseIds+amsStyleCoverage(shelves,market).releases).size<4
        val recentArtists=if (releasesUnderfilled) amsRecentArtistNominations(admittedAlbums,
            if (exactAlbumEvidence) emptyList() else verifiedPlaylistSongs,market) else emptyList()
        val exactArtistNominations=(seedArtistIds+recentArtists+albumArtists+
            (if (exactAlbumEvidence) exactSongArtistIds else emptyList())).distinct()
        // Search results are only supplementary nominations. First inspect
        // already verified exact albums for exact-style track credits; a
        // compilation may expose additional credited artists not represented
        // by the album's primary artist relationship.
        val artistIds=exactArtistNominations.toMutableList()
        val artistEvidence=mutableListOf<AppleMusicWebItem>()
        val albumTrackArtistIds=linkedSetOf<String>()
        var albumDetailsExamined=0
        var searchCandidateAdmitted=0
        var searchCandidateRejected=0
        var similarCandidateAdmitted=0
        var similarCandidateRejected=0
        if (artistIds.distinct().size<8) {
            val alreadyLinked=admittedAlbums.filter { it.artistId in artistIds }.map { it.id }.toSet()
            val dateRank=admittedAlbums.groupBy { it.id }.mapValues { (_,rows) ->
                rows.mapNotNull { it.releaseDate?.let { value ->
                    runCatching { java.time.LocalDate.parse(value) }.getOrNull()
                } }.maxOrNull()
            }
            val unresolved=verifiedAlbumIds.filterNot { it in alreadyLinked }
                .let { ids -> if (releasesUnderfilled) ids.sortedByDescending { dateRank[it] } else ids }
            val unresolvedByArtist = unresolved.distinctBy { id ->
                playlistAlbumMetadata.firstOrNull { it.id==id }?.artistName?.trim()?.lowercase() ?: id
            }
            val detailIds = amsStyleArtistAlbumDetailIds(
                unresolvedByArtist,verifiedAlbumIds,alreadyLinked,exactAlbumEvidence,
            )
            for (albumId in detailIds) {
                val supplementalAlbum = albumId in alreadyLinked
                if (supplementalAlbum && artistIds.distinct().size >= 8) break
                when (val result=gateway.album(albumId,market)) {
                    ProviderCallResult.Denied -> return ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> {
                        if ((result.cause as? AppleMusicWebHttpException)?.status in listOf(401,403,429)) return result
                        if (!supplementalAlbum) incomplete=true
                    }
                    is ProviderCallResult.Success -> {
                        val album=when(val value=result.value.outcome) {
                            is AppleMusicWebOutcome.Complete -> value.value
                            is AppleMusicWebOutcome.Partial -> value.value
                            else -> null
                        }
                        if (album?.identity?.id==albumId &&
                            album.identity.storefront==market && album.identity.kind==AppleMusicWebKind.ALBUM) {
                            albumDetailsExamined++
                            val linked=album.artists.filter {
                                it.storefront==market && it.kind==AppleMusicWebKind.ARTIST &&
                                AppleMusicWebNativeRoute.parse(it.scopedId)!=null
                            }
                            artistEvidence += linked
                            artistIds += linked.map { it.id }
                            val exactTrackArtists=amsStyleExactSongArtistIds(
                                album.tracks.filter { amsStyleSongAlbumId(it,market)==albumId },market,tag,
                            )
                            albumTrackArtistIds += exactTrackArtists
                            artistIds += exactTrackArtists
                        }
                    }
                }
            }
        }
        traceStyle(tag,"album-track-artist-nominations","observed",
            "albumsExamined=$albumDetailsExamined|distinctExactTrackArtists=${albumTrackArtistIds.size}")
        val searchArtistNominations = if (artistIds.distinct().size < 8)
            searchCandidateArtistIds.distinct().filterNot { it in artistIds }.take(12)
        else emptyList()
        artistIds += searchArtistNominations
        val similarSeedIds=if (artistIds.distinct().size<8)
            (seedArtistIds+exactArtistNominations).distinct().take(7)
        else emptyList()
        val similarRows=mutableListOf<AppleMusicWebItem>()
        var similarSourceStopped=false
        for (seedId in similarSeedIds) {
            when (val result=gateway.artistCollection(seedId,market,
                AppleMusicWebArtistShelf.SIMILAR_ARTISTS,limit=25)) {
                ProviderCallResult.Denied -> return ProviderCallResult.Denied
                ProviderCallResult.Stale -> return ProviderCallResult.Stale
                is ProviderCallResult.Failed -> {
                    val status=(result.cause as? AppleMusicWebHttpException)?.status
                    traceStyle(tag,"artist-similar-source","failed",
                        "httpStatus=${status ?: 0}|transportFailure=${if (status==null) 1 else 0}")
                    if (status in listOf(401,403,429)) {
                        similarSourceStopped=true
                        break
                    }
                }
                is ProviderCallResult.Success -> when (val value=result.value.outcome) {
                    is AppleMusicWebOutcome.Complete -> similarRows += value.value.items
                    is AppleMusicWebOutcome.Partial -> similarRows += value.value.items
                    is AppleMusicWebOutcome.Unavailable -> Unit
                }
            }
        }
        val validSimilarRows=similarRows.filter {
            it.kind==AppleMusicWebKind.ARTIST && it.storefront==market &&
                AppleMusicWebNativeRoute.parse(it.scopedId)?.let { route ->
                    route.kind==AppleMusicWebKind.ARTIST && route.storefront==market && route.id==it.id
                } == true
        }
        val exactLabelSimilarRows=validSimilarRows.filter { row ->
            row.genreNames.any { appleMusicWebGenreNameMatches(it,tag) }
        }
        val similarArtistNominations=(exactLabelSimilarRows+validSimilarRows.filterNot {
            it in exactLabelSimilarRows
        }).map { it.id }.distinct().filterNot {
            it in artistIds || it in searchArtistNominations
        }.take(10)
        artistIds += similarArtistNominations
        traceStyle(tag,"artist-similar-candidate-pool","observed",
            "seeds=${similarSeedIds.size}|rows=${similarRows.size}|valid=${validSimilarRows.size}|" +
                "exactLabels=${exactLabelSimilarRows.size}|selected=${similarArtistNominations.size}|" +
                "stopped=${if (similarSourceStopped) 1 else 0}")
        val artistReleases=mutableListOf<AppleMusicWebItem>()
        val latestArtistReleases=mutableListOf<AppleMusicWebItem>()
        val releaseContinuations=mutableListOf<Triple<String,AppleMusicWebArtistShelf,String>>()
        val additionalExactSongs=mutableListOf<AppleMusicWebItem>()
        val additionalExactAlbums=mutableListOf<AppleMusicWebItem>()
        val featuredAlbums=mutableListOf<AppleMusicWebItem>()
        // Use the provider's artist-owned latest-release and release views.
        // They are explicitly labelled as releases by these artists, not as
        // independently established Death Metal (or any other exact style).
        fun releaseCoverage(): Int = (knownReleaseIds +
            amsStyleCoverage(shelves,market).releases +
            amsStyleRecentReleaseShelf(artistReleases.map { it.id },market,artistReleases)
                ?.items.orEmpty().mapNotNull { it.browseId }).size
        val artistBudget=if (releasesUnderfilled) 36 else 24
        if (styleQualityAudit != null || CatalogDecisionTrace.enabled()) traceStyle(tag,"artist-nominations","observed",
            "albumArtists=${albumArtists.size}|albumTrackArtists=${albumTrackArtistIds.size}|" +
            "recentRanked=${recentArtists.size}|searchCandidates=${searchArtistNominations.size}|" +
            "similarCandidates=${similarArtistNominations.size}|distinct=${artistIds.distinct().size}|budget=$artistBudget")
        for ((index,artistId) in artistIds.distinct().take(artistBudget).withIndex()) {
            val visibleArtistIds=amsStylePlaylistArtistCards(artistEvidence,market)?.items.orEmpty()
                .mapNotNull { AppleMusicWebNativeRoute.parse(it.browseId)?.id }
            if (index >= 12 && (seedArtistIds + visibleArtistIds).size >= 8 &&
                releaseCoverage() >= 4) break
            val isSearchNominee = artistId in searchArtistNominations
            val isSimilarNominee = artistId in similarArtistNominations
            val isSupplementalNominee = isSearchNominee || isSimilarNominee
            var stopSupplementalCandidates = false
            val cached = artistCache[artistId]
            // Cache complete, verified results only, scoped to this genre load.
            val result = if (cached == null) gateway.artist(artistId,market,editorialOnly=true) else null
            val artist = if (cached != null) cached else when (result) {
                ProviderCallResult.Denied -> return ProviderCallResult.Denied
                ProviderCallResult.Stale -> return ProviderCallResult.Stale
                is ProviderCallResult.Failed -> {
                    val http = (result.cause as? AppleMusicWebHttpException)?.status
                    // Report only bounded categories, not raw response payloads,
                    // request URLs, tokens or artist identifiers.
                    val reason = when (result.cause) {
                        is AppleMusicWebHttpException -> "http_$http"
                        is AppleMusicWebProtocolException -> when (result.cause.message) {
                            "Wrong artist shelf resource type" -> "wrong_view_type"
                            "Duplicate artist shelf resource" -> "duplicate_view_resource"
                            "Missing or ambiguous Apple detail" -> "missing_or_ambiguous_detail"
                            "Wrong Apple resource identity" -> "wrong_detail_identity"
                            "Missing title" -> "missing_title"
                            "Invalid artist collection envelope" -> "invalid_view_envelope"
                            else -> "protocol_other"
                        }
                        is java.io.IOException -> "io"
                        is IllegalArgumentException -> "invalid_argument"
                        else -> "unexpected"
                    }
                    traceStyle(tag,"artist-read","failed","reason=$reason")
                    if (http in listOf(401,403,429)) {
                        if (isSupplementalNominee) {
                            if (isSearchNominee) searchCandidateRejected++ else similarCandidateRejected++
                            stopSupplementalCandidates=true
                            traceStyle(tag,"artist-supplemental-candidates","stopped",
                                "source=${if (isSearchNominee) "search" else "similar"}|reason=provider_gate|httpStatus=${http ?: 0}")
                            null
                        } else return result
                    } else {
                        if (isSearchNominee) searchCandidateRejected++
                        else if (isSimilarNominee) similarCandidateRejected++
                        else incomplete=true
                        null
                    }
                }
                is ProviderCallResult.Success -> when(val value=result.value.outcome) {
                    is AppleMusicWebOutcome.Complete -> value.value.also {
                        if (it.identity.id==artistId && it.identity.storefront==market) artistCache[artistId]=it
                    }
                    is AppleMusicWebOutcome.Partial -> {
                        traceStyle(tag,"artist-read","partial",
                            "reason=${value.reason.name}|views=${value.value.unresolvedShelves.entries.joinToString(",") { "${it.key.name}:${it.value}" }}")
                        if (isSupplementalNominee) {
                            if (isSearchNominee) searchCandidateRejected++ else similarCandidateRejected++
                            null
                        } else {
                            incomplete=true
                            value.value
                        }
                    }
                    is AppleMusicWebOutcome.Unavailable -> {
                        // The exact root identity was confirmed absent in
                        // this storefront, not an interrupted transport.
                        // Admit no data and continue within the existing
                        // bounded candidate budget.
                        traceStyle(tag,"artist-read","unavailable","reason=confirmed_root_404")
                        if (isSearchNominee) searchCandidateRejected++
                        else if (isSimilarNominee) similarCandidateRejected++
                        null
                    }
                }
                null -> null
            }
            if (stopSupplementalCandidates) break
            if (artist?.identity?.id==artistId && artist.identity.storefront==market) {
                val exactDetailEvidence=amsArtistSearchCandidateHasExactStyleEvidence(
                    artist.identity,artist.latestRelease,artist.topSongs,artist.albums,
                    artist.singlesAndEps,artist.featuredAlbums,tag,market)
                val exactSimilarShelfEvidence=isSimilarNominee &&
                    amsArtistSimilarShelfHasExactStyleEvidence(artist.identity,similarRows,tag,market)
                if (isSupplementalNominee && !exactDetailEvidence && !exactSimilarShelfEvidence) {
                    if (isSearchNominee) searchCandidateRejected++ else similarCandidateRejected++
                    continue
                }
                if (isSearchNominee) searchCandidateAdmitted++
                if (isSimilarNominee) similarCandidateAdmitted++
                artistEvidence += artist.identity
                    featuredAlbums += artist.featuredAlbums.filter {
                        it.kind==AppleMusicWebKind.ALBUM && it.storefront==market &&
                            (it.artistId==null || it.artistId==artistId)
                    }
                    additionalExactSongs += artist.topSongs.filter { row ->
                        row.genreNames.any { appleMusicWebGenreNameMatches(it,tag) }
                    }
                    additionalExactAlbums += (artist.albums+artist.singlesAndEps).filter { row ->
                        row.genreNames.any { appleMusicWebGenreNameMatches(it,tag) }
                    }
                val latest = artist.latestRelease?.takeIf {
                    it.kind==AppleMusicWebKind.ALBUM && it.storefront==market &&
                        (it.artistId==null || it.artistId==artistId)
                }
                latest?.let { latestArtistReleases += it }
                artistReleases += (listOfNotNull(latest)+artist.albums+artist.singlesAndEps+artist.featuredAlbums)
                    .filter { it.kind==AppleMusicWebKind.ALBUM && it.storefront==market &&
                        (it.artistId==null || it.artistId==artistId) }
                for (view in listOf(AppleMusicWebArtistShelf.SINGLES_AND_EPS,AppleMusicWebArtistShelf.STUDIO_ALBUMS)) {
                    artist.nextCursors[view]?.let { releaseContinuations += Triple(artistId,view,it) }
                }
            }
        }
        traceStyle(tag,"artist-search-candidates","observed",
            "nominated=${searchArtistNominations.size}|admitted=$searchCandidateAdmitted|rejected=$searchCandidateRejected")
        traceStyle(tag,"artist-similar-candidates","observed",
            "nominated=${similarArtistNominations.size}|admitted=$similarCandidateAdmitted|rejected=$similarCandidateRejected")
        if (styleQualityAudit != null || CatalogDecisionTrace.enabled()) traceStyle(tag,"artist-releases","observed","candidates=${artistReleases.distinctBy { it.id }.size}|dated=${artistReleases.count { !it.releaseDate.isNullOrBlank() }}|recent=${releaseCoverage()}|cursors=${releaseContinuations.size}")
        styleAudit?.invoke("artist-releases tag=$tag candidates=${artistReleases.distinctBy { it.id }.size} dated=${artistReleases.count { !it.releaseDate.isNullOrBlank() }} recent=${releaseCoverage()} cursors=${releaseContinuations.size}")
        if (releaseCoverage()<4) styleAudit?.invoke("artist-releases-dates tag=$tag rows="+artistReleases.distinctBy { it.id }.take(80).joinToString(";") { "${it.id}:${it.releaseDate}:${it.artistName}" })
        // Prefer exact metadata for undated latest releases before paying
        // for more artist pages. Only IDs already observed in artist-owned
        // collections are eligible; all returned facts must still agree.
        if (releaseCoverage()<4) {
            val ids=amsUndatedArtistReleaseHydrationIds(latestArtistReleases+artistReleases,
                market,knownReleaseIds)
            if (ids.isNotEmpty()) when(val result=gateway.linkedAlbumMetadata(ids,market)) {
                ProviderCallResult.Denied -> return ProviderCallResult.Denied
                ProviderCallResult.Stale -> return ProviderCallResult.Stale
                is ProviderCallResult.Failed -> {
                    if ((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return result
                    incomplete=true
                }
                is ProviderCallResult.Success -> {
                    val rows=when(val outcome=result.value.outcome) {
                        is AppleMusicWebOutcome.Complete -> outcome.value
                        is AppleMusicWebOutcome.Partial -> { incomplete=true; outcome.value }
                        is AppleMusicWebOutcome.Unavailable -> { incomplete=true; emptyList() }
                    }
                    artistReleases += rows.filter { it.id in ids && it.kind==AppleMusicWebKind.ALBUM && it.storefront==market }
                }
            }
        }
        // Only follow provider-issued same-artist/view cursors; no date widening
        // or generic search. One page per selected view, bounded per invocation.
        // Give distinct artists a chance before spending a second view on
        // the same artist. The fallback remains a bounded six-page scan.
        var artistCollectionRetryBudget = 1
        for ((artistId,view,cursor) in amsArtistReleaseContinuationOrder(releaseContinuations).take(6)) {
            if (releaseCoverage() >= 4) break
            val isSearchNominee = artistId in searchArtistNominations
            val candidateSource = if (isSearchNominee) "search" else "exact"
            var result = gateway.artistCollection(artistId,market,view,limit=25,continuation=cursor)
            var retried = false
            if (result is ProviderCallResult.Failed) {
                val status = (result.cause as? AppleMusicWebHttpException)?.status
                val retryable = result.cause is java.io.IOException || (status != null && status in 500..599)
                if (retryable && !isSearchNominee && artistCollectionRetryBudget > 0) {
                    artistCollectionRetryBudget--
                    retried = true
                    traceStyle(tag,"artist-release-continuation","retry",
                        "source=$candidateSource|view=${view.name}|httpStatus=${status ?: 0}|transportFailure=${if (status == null) 1 else 0}")
                    result = gateway.artistCollection(artistId,market,view,limit=25,continuation=cursor)
                }
            }
            when (result) {
                ProviderCallResult.Denied -> return ProviderCallResult.Denied
                ProviderCallResult.Stale -> return ProviderCallResult.Stale
                is ProviderCallResult.Failed -> {
                    val status = (result.cause as? AppleMusicWebHttpException)?.status
                    traceStyle(tag,"artist-release-continuation","failed",
                        "source=$candidateSource|view=${view.name}|httpStatus=${status ?: 0}|transportFailure=${if (status == null) 1 else 0}")
                    if (status in listOf(401,403,429)) {
                        if (isSearchNominee) break else return result
                    }
                    if (!isSearchNominee) incomplete=true
                }
                is ProviderCallResult.Success -> {
                    val page = when (val value=result.value.outcome) {
                        is AppleMusicWebOutcome.Complete -> value.value.also {
                            traceStyle(tag,"artist-release-continuation","complete",
                                "source=$candidateSource|view=${view.name}|items=${it.items.size}")
                        }
                        is AppleMusicWebOutcome.Partial -> {
                            traceStyle(tag,"artist-release-continuation","partial",
                                "source=$candidateSource|view=${view.name}|reason=${value.reason.name}|items=${value.value.items.size}")
                            if (isSearchNominee) {
                                value.value
                            } else if (retried || artistCollectionRetryBudget <= 0) {
                                incomplete=true
                                value.value
                            } else {
                                artistCollectionRetryBudget--
                                retried = true
                                when (val retry = gateway.artistCollection(artistId,market,view,limit=25,continuation=cursor)) {
                                    ProviderCallResult.Denied -> return ProviderCallResult.Denied
                                    ProviderCallResult.Stale -> return ProviderCallResult.Stale
                                    is ProviderCallResult.Failed -> {
                                        val status = (retry.cause as? AppleMusicWebHttpException)?.status
                                        traceStyle(tag,"artist-release-continuation","retry_failed",
                                            "source=$candidateSource|view=${view.name}|httpStatus=${status ?: 0}|transportFailure=${if (status == null) 1 else 0}")
                                        if (status in listOf(401,403,429)) return retry
                                        incomplete=true
                                        value.value
                                    }
                                    is ProviderCallResult.Success -> when (val recovered=retry.value.outcome) {
                                        is AppleMusicWebOutcome.Complete -> recovered.value.also {
                                            traceStyle(tag,"artist-release-continuation","recovered",
                                                "source=$candidateSource|view=${view.name}|items=${it.items.size}")
                                        }
                                        is AppleMusicWebOutcome.Partial -> {
                                            incomplete=true
                                            traceStyle(tag,"artist-release-continuation","retry_partial",
                                                "source=$candidateSource|view=${view.name}|reason=${recovered.reason.name}|items=${recovered.value.items.size}")
                                            value.value
                                        }
                                        is AppleMusicWebOutcome.Unavailable -> {
                                            incomplete=true
                                            traceStyle(tag,"artist-release-continuation","retry_unavailable",
                                                "source=$candidateSource|view=${view.name}")
                                            value.value
                                        }
                                    }
                                }
                            }
                        }
                        is AppleMusicWebOutcome.Unavailable -> {
                            traceStyle(tag,"artist-release-continuation","unavailable",
                                "source=$candidateSource|view=${view.name}")
                            null
                        }
                    }
                    artistReleases += page?.items.orEmpty().filter {
                        it.kind==AppleMusicWebKind.ALBUM && it.storefront==market &&
                            (it.artistId==null || it.artistId==artistId)
                    }
                }
            }
        }
        if (styleQualityAudit != null || CatalogDecisionTrace.enabled()) traceStyle(tag,"artist-release-final","observed","candidates=${artistReleases.distinctBy { it.id }.size}|recent=${releaseCoverage()}|incomplete=$incomplete")
        amsStylePlaylistArtistCards(artistEvidence.filterNot { it.id in seedArtistIds },market)?.let {
            shelves += if (exactAlbumEvidence) it.withAmsGenreHeading("Artistas dos álbuns do estilo") else it
        }
        fun unclaimedArtistReleases(shelf: HomeShelf?): HomeShelf? = shelf
            ?.copy(items=shelf.items.filterNot { it.browseId in knownReleaseIds })
            ?.takeIf { it.items.isNotEmpty() }
        val artistReleaseIds = artistReleases.map { it.id }
        val recent180 = unclaimedArtistReleases(amsStyleRecentReleaseShelf(
            artistReleaseIds,market,artistReleases,heading="Lançamentos dos artistas",
        ))
        val recent365 = if ((recent180?.items?.size ?: 0) < 4)
            unclaimedArtistReleases(amsStyleRecentReleaseShelf(
                artistReleaseIds,market,artistReleases,heading="Lançamentos dos artistas",maxAgeDays=365,
            ))
        else recent180
        val selectedArtistReleases = recent365?.takeIf {
            it.items.size > (recent180?.items?.size ?: 0)
        } ?: recent180
        traceStyle(tag,"artist-release-window","observed",
            "within180=${recent180?.items?.size ?: 0}|within365=${recent365?.items?.size ?: 0}|" +
                "selectedDays=${if (selectedArtistReleases === recent365 && recent365 !== recent180) 365 else 180}")
        selectedArtistReleases?.let { shelves += it }
        amsStyleSongShelf(additionalExactSongs,market,tag)?.let { shelves += it }
        amsStyleTrackAlbumShelf(amsStyleAlbumLabelIds(additionalExactAlbums,market,tag),market,additionalExactAlbums)
            ?.let { shelves += it }
        // Artist-owned editorial highlights are not exact style claims.
        amsStyleTrackAlbumShelf(amsStyleVerifiedLinkedAlbumIds(featuredAlbums,market),market,featuredAlbums)
            ?.let { shelf -> shelves += shelf.withAmsGenreHeading("Essenciais dos artistas") }
        return ProviderCallResult.Success(PlaylistStyleEnrichment(shelves,incomplete))
    }

    /** Bounded supplemental discovery for underfilled styles. The playlist's
     * verified editorial membership is not a genre claim for every album. */
    private fun styleVerifiedPlaylistMatches(item: AppleMusicWebItem,tag: String,market: String): Boolean {
        // Exact public seed identity is never salvaged via title rewriting.
        if (amsIsExpandedStylePlaylistSeed(item.id)) return amsVerifiedExpandedStylePlaylist(item,tag,market)
        if (amsVerifiedSearchedStylePlaylist(item,tag,market) ||
            amsVerifiedFreshnessPlaylist(item,tag,market)) return true
        val title=java.text.Normalizer.normalize(item.title,java.text.Normalizer.Form.NFKD)
            .replace(Regex("\\p{M}+"),"").lowercase(java.util.Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()
        val style=title
            .replace(Regex(" (?:vol|volume) [0-9]+$"),"")
            .replace(Regex("^best of (?:19|20)?[0-9]{2}s? "),"")
            .replace(Regex("^(?:o melhor d[oea]|lo mejor del) "),"")
            .replace(Regex(" (?:dos anos|da decada de|de los) (?:19|20)?[0-9]{2}$"),"")
            .trim()
        if (style!=title && amsVerifiedSearchedStylePlaylist(item.copy(title=style),tag,market)) return true
        // Public professional curator references, validated by exact native
        // identity, title and credit; never allow arbitrary user playlists.
        return amsVerifiedProfessionalStylePlaylist(item,tag,market)
    }

    private suspend fun searchedStylePlaylists(tag: String, market: String, existing: Set<String>,
        artistCache: MutableMap<String,AppleMusicWebArtist>,
        rejectedIds: Set<String>, knownCoverage: AmsStyleCoverage,
        searchCandidateArtistIds: List<String> = emptyList(),
        seedArtistIds: Set<String> = emptySet()):
        ProviderCallResult<List<HomeShelf>> = admitted(editorial) { gateway ->
            val knownReleaseIds = knownCoverage.releases
            val candidates = mutableListOf<AppleMusicWebItem>()
            val examined=linkedMapOf<String,AppleMusicWebItem>()
            // Keep established style discovery first; supplementary freshness
            // queries must not replace already proven source nominations.
            val baseline=(amsStylePlaylistDiscoveryQueries(tag)+listOf("$tag essentials","$tag classics")).distinct()
            val queries=baseline + if (knownReleaseIds.size<4)
                listOf("new music $tag","novidades ${amsStyleDiscoveryQueries(tag).last()}") else emptyList()
            for ((queryIndex, query) in queries.distinct().withIndex()) {
                when (val read = gateway.search(AppleMusicWebKind.PLAYLIST,query,market,limit=25)) {
                    ProviderCallResult.Denied -> {
                        traceStyle(tag,"playlist_search","denied","queryIndex=$queryIndex")
                        return@admitted ProviderCallResult.Denied
                    }
                    ProviderCallResult.Stale -> {
                        traceStyle(tag,"playlist_search","stale","queryIndex=$queryIndex")
                        return@admitted ProviderCallResult.Stale
                    }
                    is ProviderCallResult.Failed -> {
                        val httpStatus=(read.cause as? AppleMusicWebHttpException)?.status
                        traceStyle(tag,"playlist_search","failed",
                            "queryIndex=$queryIndex|httpStatus=${httpStatus ?: 0}|transportFailure=${if(httpStatus==null) 1 else 0}")
                        if (httpStatus in setOf(401,403,429)) return@admitted read
                        continue
                    }
                    is ProviderCallResult.Success -> {
                        val items=(read.value.outcome as? AppleMusicWebOutcome.Complete)?.value?.items.orEmpty()
                        items.forEach { examined[it.id]=it }
                        val exact=items.filter { styleVerifiedPlaylistMatches(it,tag,market) }
                        val usable=exact.filter { appleMusicWebVerifiedStoreUrl(it) != null }
                        val before=candidates.map { it.id }.toSet()
                        candidates += usable.filter { it.scopedId !in existing }
                        val after=candidates.map { it.id }.toSet()
                        traceStyle(tag,"playlist_search","observed",
                            "queryIndex=$queryIndex|resultRows=${items.size}|exactMatches=${exact.size}|" +
                                "usableMatches=${usable.size}|newDistinct=${(after-before).size}")
                    }
                }
                // Run every baseline spelling while any landing floor is
                // still missing. Only the supplementary freshness tail is
                // shortened after two exact nominations are already available.
                if (candidates.distinctBy { it.id }.size >= 2 && query !in baseline) break
            }
            val playlists = mutableListOf<ShelfItem>()
            val albums = mutableListOf<ShelfItem>()
            val playlistSongs = mutableListOf<AppleMusicWebItem>()
            val playlistAlbumMetadata = mutableListOf<AppleMusicWebItem>()
            val primaryIds = amsStylePrimaryPlaylistCandidates(tag,market,candidates.map { it.id },existing)
            val freshnessIds = if (knownReleaseIds.size<4)
                amsStyleFreshnessPlaylistCandidates(tag,market).filter {
                    it !in primaryIds && "apple_music_web:$market:playlist:$it" !in existing
                } else emptyList()
            // Keep the source request budget bounded, but measure actual catalog
            // yield instead of treating two playlist cards as two useful results.
            // Sparse subgenres have a wider candidate ceiling; they still stop as
            // soon as the track and linked-album floors are genuinely represented.
            fun distinctNewPlaylistTracks() = playlistSongs.distinctBy { it.scopedId }
                .count { it.scopedId !in knownCoverage.songs }
            fun distinctNewPlaylistAlbums() = albums.distinctBy { it.browseId }
                .count { it.browseId !in knownCoverage.albums && it.browseId !in existing }
            fun distinctPlaylistArtists() = (
                knownCoverage.artists.mapNotNull { AppleMusicWebNativeRoute.parse(it)?.id }.toSet() +
                    amsRecentArtistNominations(playlistAlbumMetadata,playlistSongs,market)
                ).size
            fun distinctPlaylistReleases() = (knownCoverage.releases +
                amsStyleRecentReleaseShelf(playlistAlbumMetadata.map { it.id },market,playlistAlbumMetadata)
                    ?.items.orEmpty().mapNotNull { it.browseId }).size
            fun playlistCoverageSatisfied(minimumPlaylists: Int = amsStylePlaylistMinimumCount(tag)) = amsStylePlaylistCoverageSatisfied(
                playlists.distinctBy { it.browseId }.size,
                knownCoverage.songs.size + distinctNewPlaylistTracks(),
                knownCoverage.albums.size + distinctNewPlaylistAlbums(),
                distinctPlaylistArtists(),
                distinctPlaylistReleases(),
                minimumPlaylists,
            )
            var hydrationIdsUsed = 0
            var remainingPlaylistHydrationBudget = AMS_STYLE_PLAYLIST_HYDRATION_ID_BUDGET
            val candidateIds=primaryIds+freshnessIds
            for ((candidateIndex,candidateId) in candidateIds.withIndex()) {
                if (candidateId in primaryIds && playlistCoverageSatisfied()) {
                    traceStyle(tag,"playlist_detail","primary_coverage_satisfied",
                        "candidateIndex=$candidateIndex|playlistCards=${playlists.distinctBy { it.browseId }.size}|" +
                            "distinctTracks=${knownCoverage.songs.size + distinctNewPlaylistTracks()}|" +
                            "distinctAlbums=${knownCoverage.albums.size + distinctNewPlaylistAlbums()}|" +
                            "distinctArtists=${distinctPlaylistArtists()}|distinctReleases=${distinctPlaylistReleases()}",
                        candidateId)
                    continue
                }
                if (candidateId in freshnessIds && playlistCoverageSatisfied(3)) {
                    traceStyle(tag,"playlist_detail","freshness_coverage_satisfied",
                        "candidateIndex=$candidateIndex|distinctTracks=${knownCoverage.songs.size + distinctNewPlaylistTracks()}|" +
                            "distinctAlbums=${knownCoverage.albums.size + distinctNewPlaylistAlbums()}|" +
                            "distinctArtists=${distinctPlaylistArtists()}|distinctReleases=${distinctPlaylistReleases()}",
                        candidateId)
                    break
                }
                val record = when (val read = gateway.playlist(candidateId,market)) {
                    ProviderCallResult.Denied -> {
                        traceStyle(tag,"playlist_detail","denied","candidateIndex=$candidateIndex",candidateId)
                        return@admitted ProviderCallResult.Denied
                    }
                    ProviderCallResult.Stale -> {
                        traceStyle(tag,"playlist_detail","stale","candidateIndex=$candidateIndex",candidateId)
                        return@admitted ProviderCallResult.Stale
                    }
                    is ProviderCallResult.Failed -> {
                        val httpStatus=(read.cause as? AppleMusicWebHttpException)?.status
                        traceStyle(tag,"playlist_detail","failed",
                            "candidateIndex=$candidateIndex|httpStatus=${httpStatus ?: 0}|transportFailure=${if(httpStatus==null) 1 else 0}",
                            candidateId)
                        if (httpStatus in setOf(401,403,429)) return@admitted read
                        continue
                    }
                    is ProviderCallResult.Success -> when(val outcome = read.value.outcome) {
                        is AppleMusicWebOutcome.Complete -> outcome.value
                        is AppleMusicWebOutcome.Partial -> {
                            traceStyle(tag,"playlist_detail","partial",
                                "candidateIndex=$candidateIndex|trackRows=${outcome.value.tracks.size}",candidateId)
                            outcome.value
                        }
                        else -> {
                            traceStyle(tag,"playlist_detail","unavailable","candidateIndex=$candidateIndex",candidateId)
                            continue
                        }
                    }
                }
                val identity = record.identity
                val identityMatches=identity.id==candidateId
                val evidenceMatches=styleVerifiedPlaylistMatches(identity,tag,market)
                val storeUrl=appleMusicWebVerifiedStoreUrl(identity)
                if (!identityMatches || !evidenceMatches || storeUrl == null) {
                    traceStyle(tag,"playlist_detail","rejected",
                        "candidateIndex=$candidateIndex|identityMatch=${if(identityMatches) 1 else 0}|" +
                            "evidenceMatch=${if(evidenceMatches) 1 else 0}|storeUrlValid=${if(storeUrl!=null) 1 else 0}",
                        candidateId)
                    styleAudit?.invoke("playlist-rejected tag=$tag id=$candidateId title=${identity.title} credit=${identity.artistName} type=${identity.playlistType}")
                    continue
                }
                traceStyle(tag,"playlist_detail","admitted",
                    "candidateIndex=$candidateIndex|trackRows=${record.tracks.size}",candidateId)
                styleAudit?.invoke("playlist-admitted tag=$tag id=$candidateId tracks=${record.tracks.size}")
                playlists += ShelfItem(title=identity.title,subtitle=identity.artistName.orEmpty(),
                    thumbnailUrl=appleMusicWebArtworkUrl(identity.artworkUrl),videoId=null,
                    browseId=identity.scopedId,appleStoreUrl=storeUrl)
                playlistSongs += record.tracks
                // Album membership already visible in another module is
                // not evidence that its recent release placement was admitted.
                val ids = amsStylePlaylistAlbumIds(record,market,rejectedIds +
                    playlistAlbumMetadata.map { it.scopedId })
                val metadata = mutableListOf<AppleMusicWebItem>()
                val proposedHydrationIds=amsStylePlaylistHydrationIds(record,market,ids)
                val hydrationIds=proposedHydrationIds.take(remainingPlaylistHydrationBudget)
                hydrationIdsUsed += hydrationIds.size
                remainingPlaylistHydrationBudget =
                    (remainingPlaylistHydrationBudget - hydrationIds.size).coerceAtLeast(0)
                if (hydrationIds.size < proposedHydrationIds.size) traceStyle(tag,"playlist_hydration","budget_truncated",
                    "candidateIndex=$candidateIndex|proposedIds=${proposedHydrationIds.size}|" +
                        "admittedIds=${hydrationIds.size}|remainingBudget=$remainingPlaylistHydrationBudget",candidateId)
                var requestedIds=0
                var failedBatches=0
                for (batch in hydrationIds.chunked(25)) {
                    requestedIds += batch.size
                    when (val read = gateway.linkedAlbumMetadata(batch,market)) {
                        ProviderCallResult.Denied -> {
                            traceStyle(tag,"playlist_hydration","denied",
                                "candidateIndex=$candidateIndex|requestedIds=$requestedIds",candidateId)
                            return@admitted ProviderCallResult.Denied
                        }
                        ProviderCallResult.Stale -> {
                            traceStyle(tag,"playlist_hydration","stale",
                                "candidateIndex=$candidateIndex|requestedIds=$requestedIds",candidateId)
                            return@admitted ProviderCallResult.Stale
                        }
                        is ProviderCallResult.Failed -> {
                            failedBatches++
                            val httpStatus=(read.cause as? AppleMusicWebHttpException)?.status
                            traceStyle(tag,"playlist_hydration","batch_failed",
                                "candidateIndex=$candidateIndex|batchSize=${batch.size}|" +
                                    "httpStatus=${httpStatus ?: 0}|transportFailure=${if(httpStatus==null) 1 else 0}",
                                candidateId)
                            if (httpStatus in setOf(401,403,429)) return@admitted read
                        }
                        is ProviderCallResult.Success -> {
                            val rows=(read.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
                            metadata += rows
                            traceStyle(tag,"playlist_hydration","batch_observed",
                                "candidateIndex=$candidateIndex|requestedIds=${batch.size}|metadataRows=${rows.size}",
                                candidateId)
                        }
                    }
                    val recent=amsStyleRecentReleaseShelf(ids,market,metadata)?.items.orEmpty()
                        .mapNotNull { it.browseId }.toSet()
                    if ((amsStyleTrackAlbumShelf(ids,market,metadata)?.items?.size ?: 0) >= 24 &&
                        (knownReleaseIds.union(recent).size>=4 || metadata.size>=50)) break
                }
                val acceptedAlbums=amsStyleTrackAlbumShelf(ids,market,metadata)?.items.orEmpty()
                traceStyle(tag,"playlist_hydration",if(failedBatches==0) "complete" else "partial",
                    "candidateIndex=$candidateIndex|trackRows=${record.tracks.size}|albumCandidates=${ids.size}|" +
                        "requestedIds=$requestedIds|metadataRows=${metadata.size}|" +
                        "matchedRows=${metadata.count { it.id in ids }}|acceptedAlbums=${acceptedAlbums.size}|" +
                        "failedBatches=$failedBatches",candidateId)
                albums += acceptedAlbums
                playlistAlbumMetadata += metadata.filter { it.id in ids }
            }
            if (playlists.isEmpty()) styleAudit?.invoke("playlist-gap tag=$tag candidates="+examined.values.take(20).joinToString(";") {
                    "${it.id}:${it.title}:${it.artistName}:${it.playlistType}"
                })
            if (playlists.isEmpty()) android.util.Log.d("AMSStyle",
                "playlist-gap tag=$tag candidates="+examined.values.take(20).joinToString(";") {
                    "${it.id}:${it.title}:${it.artistName}:${it.playlistType}"
                })
            if (styleQualityAudit != null || CatalogDecisionTrace.enabled()) traceStyle(tag,"playlist-sources","observed",
                "searchCandidates=${candidates.distinctBy { it.id }.size}|primary=${primaryIds.size}|" +
                    "freshness=${freshnessIds.size}|detailCandidates=${candidateIds.size}|" +
                    "primaryLimit=${amsStylePrimaryPlaylistCandidateLimit(tag)}|" +
                    "admitted=${playlists.distinctBy { it.browseId }.size}|" +
                    "playlistTracks=${playlistSongs.size}|distinctNewTracks=${distinctNewPlaylistTracks()}|" +
                    "albumRows=${playlistAlbumMetadata.size}|albumCards=${albums.distinctBy { it.browseId }.size}|" +
                    "distinctNewAlbums=${distinctNewPlaylistAlbums()}|distinctArtists=${distinctPlaylistArtists()}|" +
                    "distinctReleases=${distinctPlaylistReleases()}|coverageSatisfied=${playlistCoverageSatisfied()}|" +
                    "knownAlbums=${knownCoverage.albums.size}|knownSongs=${knownCoverage.songs.size}|" +
                    "knownArtists=${knownCoverage.artists.size}|knownReleases=${knownCoverage.releases.size}|" +
                    "knownSections=${knownCoverage.sections}|hydrationIdsUsed=$hydrationIdsUsed|" +
                    "hydrationIdsRemaining=$remainingPlaylistHydrationBudget")
            val enrichment = when(val result=enrichPlaylistStyle(gateway,tag,market,albums,playlistAlbumMetadata,
                seedArtistIds=seedArtistIds,knownReleaseIds=knownReleaseIds,artistCache=artistCache,
                verifiedPlaylistSongs=playlistSongs.filterNot {
                    "apple_music_web:$market:album:${amsStyleSongAlbumId(it,market)}" in rejectedIds
                },searchCandidateArtistIds=searchCandidateArtistIds)) {
                ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                is ProviderCallResult.Failed -> return@admitted result
                is ProviderCallResult.Success -> result.value
            }
            ProviderCallResult.Success(listOfNotNull(
                playlists.distinctBy { it.browseId }.takeIf { it.isNotEmpty() }?.let { HomeShelf("Playlists",it, catalogRole = CatalogShelfRole.GENRE_PLAYLISTS) },
                albums.distinctBy { it.browseId }.filterNot { it.browseId in existing }
                    .takeIf { it.isNotEmpty() }?.let { HomeShelf("Álbuns das playlists",it, catalogRole = CatalogShelfRole.GENRE_PLAYLIST_ALBUMS) },
                amsStyleSongShelf(playlistSongs,market,null),
            ) + enrichment.shelves)
        }

    private suspend fun trackStyleShelf(tag: String, storefront: String,
        artistCache: MutableMap<String,AppleMusicWebArtist>,
        priorShelves: List<HomeShelf> = emptyList(),
        priorRejected: Set<String> = emptySet()):
        ProviderCallResult<AmsStyleMetadataDiscovery> = admitted(editorial) { gateway ->
            val songs = mutableListOf<AppleMusicWebItem>()
            val albums = mutableListOf<AppleMusicWebItem>()
            val requested = hashSetOf<String>()
            suspend fun hydrateNewTrackCandidates(): ProviderCallResult<Unit> {
                val ids = amsStyleTrackAlbumIds(songs,storefront,tag)
                for (batch in ids.filterNot { it in requested }.chunked(25)) {
                    if ((amsStyleTrackAlbumShelf(ids,storefront,albums)?.items?.size ?: 0) >= 24) break
                    requested += batch
                    when (val read = gateway.linkedAlbumMetadata(batch,storefront)) {
                        ProviderCallResult.Denied -> return ProviderCallResult.Denied
                        ProviderCallResult.Stale -> return ProviderCallResult.Stale
                        is ProviderCallResult.Failed -> {
                            if ((read.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return read
                        }
                        is ProviderCallResult.Success -> albums +=
                            (read.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
                    }
                }
                return ProviderCallResult.Success(Unit)
            }
            var cursor: String? = null
            val visited = hashSetOf<String>()
            for (index in 1..4) {
                if (index > 2 && !amsStyleNeedsTrackDiscovery(songs,storefront,tag,albums)) break
                when (val read = gateway.search(AppleMusicWebKind.SONG,tag,storefront,
                    page=index,limit=25,continuation=cursor)) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> {
                        if ((read.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return@admitted read
                        break
                    }
                    is ProviderCallResult.Success -> {
                        val page = (read.value.outcome as? AppleMusicWebOutcome.Complete)?.value ?: break
                        songs += page.items
                        // Collect the first two pages together, then hydrate
                        // before deciding whether more discovery is necessary.
                        val next = page.nextCursor
                        if (index >= 2 || next == null) when (val result = hydrateNewTrackCandidates()) {
                            ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                            ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                            is ProviderCallResult.Failed -> return@admitted result
                            is ProviderCallResult.Success -> Unit
                        }
                        if (next == null || !visited.add(next)) break
                        cursor = next
                    }
                }
            }
            // Cover first-page candidates even if a second page failed.
            when (val result = hydrateNewTrackCandidates()) {
                ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                is ProviderCallResult.Failed -> return@admitted result
                is ProviderCallResult.Success -> Unit
            }
            if (amsStyleNeedsTrackDiscovery(songs,storefront,tag,albums)) {
                for (query in amsStyleDiscoveryQueries(tag).drop(1).take(1)) {
                    when (val read = gateway.search(AppleMusicWebKind.SONG,query,storefront,limit=25)) {
                        ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                        ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                        is ProviderCallResult.Failed -> {
                            if ((read.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return@admitted read
                        }
                        is ProviderCallResult.Success -> songs += (read.value.outcome as? AppleMusicWebOutcome.Complete)?.value?.items.orEmpty()
                    }
                }
                when (val result = hydrateNewTrackCandidates()) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> return@admitted result
                    is ProviderCallResult.Success -> Unit
                }
            }
            val ids = amsStyleTrackAlbumIds(songs,storefront,tag)
            // Album-owned exact labels are independent evidence and do not
            // require a specific playlist or that a song search ranks well.
            val direct = mutableListOf<AppleMusicWebItem>()
            fun admittedShelf(): HomeShelf? {
                val combined = albums + direct
                val verifiedIds = ids + amsStyleAlbumLabelIds(combined,storefront,tag)
                return amsStyleTrackAlbumShelf(verifiedIds,storefront,combined)
            }
            fun exactAlbumArtistCount(): Int {
                val combined = albums + direct
                val verifiedIds = ids + amsStyleAlbumLabelIds(combined,storefront,tag)
                return amsStylePlaylistArtistCandidates(
                    combined.filter { it.id in verifiedIds },storefront,36,
                ).size
            }
            fun needsAlbumDiscovery(): Boolean = amsStyleNeedsAlbumDiscovery(
                admittedShelf()?.items?.size ?: 0,exactAlbumArtistCount(),
            )
            var albumPages = 0
            if (needsAlbumDiscovery()) {
                var albumCursor: String? = null
                val albumVisited = hashSetOf<String>()
                for (index in 1..4) {
                    when (val read = gateway.search(AppleMusicWebKind.ALBUM,tag,storefront,
                        page=index,limit=25,continuation=albumCursor)) {
                        ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                        ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                        is ProviderCallResult.Failed -> {
                            if ((read.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return@admitted read
                            break
                        }
                        is ProviderCallResult.Success -> {
                            val page = (read.value.outcome as? AppleMusicWebOutcome.Complete)?.value ?: break
                            direct += page.items.filter { it.kind == AppleMusicWebKind.ALBUM &&
                                it.storefront == storefront }
                            albumPages++
                            val next = page.nextCursor ?: break
                            if (!albumVisited.add(next)) break
                            albumCursor = next
                            if (!needsAlbumDiscovery()) break
                        }
                    }
                }
            }
            if (needsAlbumDiscovery()) {
                for (query in amsStyleDiscoveryQueries(tag).drop(1).take(1)) {
                    when (val read = gateway.search(AppleMusicWebKind.ALBUM,query,storefront,limit=25)) {
                        ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                        ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                        is ProviderCallResult.Failed -> {
                            if ((read.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return@admitted read
                        }
                        is ProviderCallResult.Success -> direct += (read.value.outcome as? AppleMusicWebOutcome.Complete)
                            ?.value?.items.orEmpty().filter { it.kind == AppleMusicWebKind.ALBUM &&
                                it.storefront == storefront }
                    }
                }
            }
            // Some search rows or linked songs carry only a broad label.
            // Reuse their exact album IDs in at most two additional batches.
            // Do not admit them unless the hydrated album itself has the style.
            if (needsAlbumDiscovery()) {
                val supplemental = amsStyleSupplementalAlbumIds(songs,direct,storefront,requested + ids)
                for (batch in supplemental.chunked(25)) {
                    when (val read = gateway.linkedAlbumMetadata(batch,storefront)) {
                        ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                        ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                        is ProviderCallResult.Failed -> {
                            if ((read.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return@admitted read
                        }
                        is ProviderCallResult.Success -> albums +=
                            (read.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
                    }
                    if (!needsAlbumDiscovery()) break
                }
            }
            traceStyle(tag,"album-search","observed",
                "pages=$albumPages|exactAlbums=${admittedShelf()?.items?.size ?: 0}|albumArtists=${exactAlbumArtistCount()}")
            val artists = mutableListOf<AppleMusicWebItem>()
            var artistCursor: String? = null
            val artistVisited = hashSetOf<String>()
            var artistPages = 0
            // Continue only while exact artist membership is sparse, following
            // provider-issued cursors and a strict four-page ceiling.
            for (index in 1..4) {
                when (val read = gateway.search(AppleMusicWebKind.ARTIST,tag,storefront,
                    page=index,limit=25,continuation=artistCursor)) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> {
                        if ((read.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)) return@admitted read
                        break
                    }
                    is ProviderCallResult.Success -> {
                        val page = (read.value.outcome as? AppleMusicWebOutcome.Complete)?.value ?: break
                        artists += page.items
                        artistPages++
                        if ((amsStyleArtistShelf(artists,storefront,tag)?.items?.size ?: 0) >= 8) break
                        val next = page.nextCursor ?: break
                        if (!artistVisited.add(next)) break
                        artistCursor = next
                    }
                }
            }
            traceStyle(tag,"artist-search","observed",
                "pages=$artistPages|candidateRows=${artists.size}|exactArtists=${amsStyleArtistShelf(artists,storefront,tag)?.items?.size ?: 0}")
            val combined = albums + direct
            val provenIds = ids + amsStyleAlbumLabelIds(combined,storefront,tag)
            val exactAlbums = admittedShelf()
            val exactArtists = amsStyleArtistShelf(artists,storefront,tag)
            val exactReleases = amsStyleRecentReleaseShelf(provenIds,storefront,combined)
            val exactArtistIds = exactArtists?.items.orEmpty().mapNotNull {
                AppleMusicWebNativeRoute.parse(it.browseId)?.id
            }.toSet()
            val searchArtistKindRows = artists.count { it.kind==AppleMusicWebKind.ARTIST }
            val searchArtistMarketRows = artists.count {
                it.kind==AppleMusicWebKind.ARTIST && it.storefront==storefront
            }
            val searchArtistRouteRows = artists.count {
                it.kind==AppleMusicWebKind.ARTIST && it.storefront==storefront &&
                    AppleMusicWebNativeRoute.parse(it.scopedId)!=null
            }
            val searchArtistIds = if (exactArtistIds.size < 8)
                artists.filter { it.kind==AppleMusicWebKind.ARTIST && it.storefront==storefront &&
                    AppleMusicWebNativeRoute.parse(it.scopedId)!=null }
                    .map { it.id }.distinct().filterNot { it in exactArtistIds }.take(12)
            else emptyList()
            traceStyle(tag,"artist-search-candidate-pool","observed",
                "rows=${artists.size}|artistKind=$searchArtistKindRows|storefront=$searchArtistMarketRows|" +
                    "validNativeRoutes=$searchArtistRouteRows|selected=${searchArtistIds.size}|exactAlreadyKnown=${exactArtistIds.size}")
            val exactReleaseIds = exactReleases?.items.orEmpty().mapNotNull { it.browseId }.toSet()
            val directSongs = amsStyleSongShelf(songs,storefront,tag)
            val mergedPrior = amsMergeStyleMetadataShelf(exactAlbums,priorShelves,storefront)
            val rejected = priorRejected + mergedPrior.rejectedIds
            val priorCoverage = amsStyleCoverage(amsNormalizeStyleRails(mergedPrior.shelves,rejected),storefront)
            val combinedCoverage = amsStyleCoverage(
                amsNormalizeStyleRails(listOfNotNull(exactReleases,directSongs,exactArtists) +
                    mergedPrior.shelves,rejected),
                storefront)
            // Preserve direct search and all proof checks. Only skip the costly
            // artist-owned follow-up when the already observed modules meet
            // every landing floor; final composition still repairs deficits.
            val enrichRelated = amsNeedsDirectArtistEnrichment(
                combinedCoverage,exactArtistIds.size,exactReleaseIds.size,exactAlbums != null)
            traceStyle(tag,"direct-artist-budget",if (enrichRelated) "requested" else "skipped",
                "albums=${combinedCoverage.albums.size}|songs=${combinedCoverage.songs.size}|artists=${combinedCoverage.artists.size}|releases=${combinedCoverage.releases.size}|sections=${combinedCoverage.sections}")
            val related = if (enrichRelated) {
                when (val enriched = enrichPlaylistStyle(gateway,tag,storefront,
                    exactAlbums?.items.orEmpty(),combined, exactArtistIds,
                    exactAlbumEvidence=true, knownReleaseIds=exactReleaseIds + priorCoverage.releases, artistCache=artistCache,
                    exactAlbumIds=amsStyleVerifiedLinkedAlbumIds(combined.filter { it.id in provenIds },storefront),
                    exactSongArtistIds=amsStyleExactSongArtistIds(songs,storefront,tag),
                    searchCandidateArtistIds=searchArtistIds)) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> return@admitted enriched
                    is ProviderCallResult.Success -> enriched.value
                }
            } else PlaylistStyleEnrichment(emptyList(),false)
            ProviderCallResult.Success(AmsStyleMetadataDiscovery(exactAlbums,
                directSongs,exactArtists,exactReleases,related.shelves,related.incomplete,
                searchCandidateArtistIds=searchArtistIds))
        }

    private suspend fun curatedGenre(tag: String, storefront: String, refresh: Boolean,
        artistCache: MutableMap<String,AppleMusicWebArtist> = mutableMapOf()):
        ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> =
        admitted(editorial) { gateway ->
            val result = gateway.curatedGenreLanding(tag, storefront, refresh)
            when (result) {
                is ProviderCallResult.Success -> {
                    val market = result.value.storefront
                    suspend fun project(landing: AppleMusicWebCuratorLanding): ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> {
                        val shelves = projectAppleMusicWebGenreLanding(landing,market,tag).toMutableList()
                        val requests = landing.continuations.map<AppleMusicWebRoomContinuation,AmsEditorialRequest> {
                            AmsEditorialRequest.Room(it, curator = landing.curator.identity, tag = tag)
                        }.ifEmpty {
                            if (landing.bounded && !refresh && (shelves.isNotEmpty() || tag in amsEditorialStyleParents))
                                listOf(AmsEditorialRequest.RefreshGenre(tag,landing.curator.identity))
                            else emptyList()
                        }
                        val pending = requests.toMutableList()
                        val playlistCards = mutableListOf<ShelfItem>()
                        var playlistIncomplete = false
                        fun interrupted(stage: String, status: String) {
                            playlistIncomplete = true
                            traceStyle(tag,stage,status)
                        }
                        // Each verified editorial room is independently eligible.
                        // Root K-pop can have playlists even when its release room is absent.
                        // Never promote playlist tracks to fabricated style release evidence.
                        run {
                            val curator = landing.curator.identity
                            val playlistRooms = landing.curator.rooms.filter {
                                isAppleMusicWebCuratorPlaylistRoom(it) && it.storefront == market &&
                                    it.curatorId == curator.id && it.genreId == null
                            }
                            for (room in playlistRooms.take(2)) {
                                var cursor: String? = null
                                val visited = hashSetOf<String>()
                                val budget = if (tag in amsEditorialStyleParents) 3 else 1
                                for (index in 1..budget) {
                                val result = gateway.roomContents(room,AppleMusicWebKind.PLAYLIST,limit=25,cursor=cursor)
                                val page = when (result) {
                                    ProviderCallResult.Denied -> return ProviderCallResult.Denied
                                    ProviderCallResult.Stale -> return ProviderCallResult.Stale
                                    is ProviderCallResult.Failed -> {
                                        val failure = result.cause
                                        if (failure is AppleMusicWebHttpException && failure.status in listOf(401,403,429))
                                            return result
                                        interrupted("playlist-room","failed")
                                        continue
                                    }
                                    is ProviderCallResult.Success -> when (val outcome = result.value.outcome) {
                                        is AppleMusicWebOutcome.Complete -> outcome.value
                                        is AppleMusicWebOutcome.Partial -> { interrupted("playlist-room",outcome.reason.name); outcome.value }
                                        is AppleMusicWebOutcome.Unavailable -> { interrupted("playlist-room","unavailable"); continue }
                                    }
                                }
                                playlistCards += projectAppleMusicWebGenrePlaylistRoom(curator,tag,page)?.items.orEmpty()
                                if (page.unresolvedReferences != 0) break
                                val next = page.nextCursor ?: break
                                if (!visited.add(next)) {
                                    interrupted("playlist-room","cursor-cycle")
                                    break
                                }
                                if (index == budget) pending += AmsEditorialRequest.Room(
                                    AppleMusicWebRoomContinuation(room,next,visited - next),
                                    curator=curator,tag=tag,resourceKind=AppleMusicWebKind.PLAYLIST)
                                cursor = next
                                }
                            }
                            pending += playlistRooms.drop(2).map {
                                AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(it,null),
                                    curator=curator,tag=tag,resourceKind=AppleMusicWebKind.PLAYLIST)
                            }
                        }
                        val playlistAlbums = mutableListOf<ShelfItem>()
                        val playlistSongs = mutableListOf<AppleMusicWebItem>()
                        val playlistAlbumMetadata = mutableListOf<AppleMusicWebItem>()
                        // Revalidate up to two exact room candidates, only
                        // trying the second if the first is underfilled.
                        if (tag in amsEditorialStyleParents) {
                            val candidates = amsStyleCuratorPlaylistCandidates(playlistCards,tag).mapNotNull { card ->
                                AppleMusicWebNativeRoute.parse(card.browseId)?.id?.let { it to card }
                            }.take(2).ifEmpty {
                                listOfNotNull(amsStylePlaylistReference(tag,market)?.let { it to null })
                            }
                            val rejected = hashSetOf<String>()
                            for ((id,card) in candidates) {
                                val record = when (val result = gateway.playlist(id,market)) {
                                    ProviderCallResult.Denied -> return ProviderCallResult.Denied
                                    ProviderCallResult.Stale -> return ProviderCallResult.Stale
                                    is ProviderCallResult.Failed -> {
                                        if ((result.cause as? AppleMusicWebHttpException)?.status in listOf(401,403,429)) return result
                                        interrupted("playlist-detail","failed")
                                        continue
                                    }
                                    is ProviderCallResult.Success -> when (val outcome = result.value.outcome) {
                                        is AppleMusicWebOutcome.Complete -> outcome.value
                                        is AppleMusicWebOutcome.Partial -> { interrupted("playlist-detail",outcome.reason.name); outcome.value }
                                        else -> { interrupted("playlist-detail","unavailable"); continue }
                                    }
                                }
                                val identity = record.identity
                                if (!amsStyleCuratorPlaylistDetailMatches(identity,id,market,tag,card)) {
                                    // A complete response can conclusively reject a
                                    // style nomination. That is not a transport failure.
                                    // Only contradicted identity invalidates the room card.
                                    if (!amsStyleCuratorPlaylistIdentityMatches(identity,id,market,card)) {
                                        interrupted("playlist-detail","identity-conflict")
                                        rejected += "apple_music_web:$market:playlist:$id"
                                    }
                                    continue
                                }
                                if (card == null) playlistCards += ShelfItem(title=identity.title,
                                    subtitle=identity.artistName.orEmpty(),thumbnailUrl=appleMusicWebArtworkUrl(identity.artworkUrl),
                                    videoId=null,browseId=identity.scopedId,appleStoreUrl=appleMusicWebVerifiedStoreUrl(identity))
                                playlistSongs += record.tracks
                                val ids = amsStylePlaylistAlbumIds(record,market,playlistAlbums.mapNotNull { it.browseId }.toSet())
                                val metadata = mutableListOf<AppleMusicWebItem>()
                                for (batch in amsStylePlaylistHydrationIds(record,market,ids).chunked(25)) {
                                    when (val result = gateway.linkedAlbumMetadata(batch,market)) {
                                        ProviderCallResult.Denied -> return ProviderCallResult.Denied
                                        ProviderCallResult.Stale -> return ProviderCallResult.Stale
                                        is ProviderCallResult.Failed -> {
                                            if ((result.cause as? AppleMusicWebHttpException)?.status in listOf(401,403,429)) return result
                                            interrupted("playlist-album-metadata","failed")
                                        }
                                        is ProviderCallResult.Success -> when (val outcome=result.value.outcome) {
                                            is AppleMusicWebOutcome.Complete -> metadata += outcome.value
                                            is AppleMusicWebOutcome.Partial -> {
                                                interrupted("playlist-album-metadata",outcome.reason.name)
                                                metadata += outcome.value
                                            }
                                            is AppleMusicWebOutcome.Unavailable -> interrupted("playlist-album-metadata","unavailable")
                                        }
                                    }
                                    val recent=amsStyleRecentReleaseShelf(ids,market,metadata)?.items?.size ?: 0
                                    if ((amsStyleTrackAlbumShelf(ids,market,metadata)?.items?.size ?: 0) + playlistAlbums.size >= 24 &&
                                        (recent>=4 || metadata.size>=50)) break
                                }
                                playlistAlbums += amsStyleTrackAlbumShelf(ids,market,metadata)?.items.orEmpty()
                                playlistAlbumMetadata += metadata.filter { row -> row.id in ids }
                                // One playlist can fill the album rail but not artist diversity.
                                // Revalidate both bounded candidates when available.
                            }
                            playlistCards.removeAll { it.browseId in rejected }
                        }
                        val playlists = playlistCards.groupBy { it.browseId }.values.mapNotNull { group ->
                            group.first().takeIf { first -> group.all { it == first } }
                        }
                        if (playlists.isNotEmpty()) shelves += HomeShelf("Playlists",playlists, catalogRole = CatalogShelfRole.GENRE_PLAYLISTS)
                        amsStyleSongShelf(playlistSongs,market,null)?.let { shelves += it }
                        if (playlistAlbums.isNotEmpty()) shelves += HomeShelf("Álbuns das playlists",
                            playlistAlbums.distinctBy { it.browseId }.take(24), catalogRole = CatalogShelfRole.GENRE_PLAYLIST_ALBUMS)
                        when(val enriched=enrichPlaylistStyle(gateway,tag,market,playlistAlbums,playlistAlbumMetadata,
                            artistCache=artistCache,verifiedPlaylistSongs=playlistSongs)) {
                            ProviderCallResult.Denied -> return ProviderCallResult.Denied
                            ProviderCallResult.Stale -> return ProviderCallResult.Stale
                            is ProviderCallResult.Failed -> return enriched
                            is ProviderCallResult.Success -> {
                                shelves += enriched.value.shelves
                                if (enriched.value.incomplete) interrupted("artist-enrichment","partial")
                            }
                        }
                        // Keep first paint bounded; independently verified rooms
                        // remain eligible even when no releases/playlists survived.
                        run {
                            val curator = landing.curator.identity
                            val extras = landing.curator.rooms.mapNotNull { room ->
                                amsCuratorExtraShelf(room)?.takeIf {
                                    room.curatorId == curator.id && room.storefront == market
                                }?.let { room to it }
                            }.distinctBy { (room,spec)->Triple(room.id,room.storefront,spec.kind) }
                                .sortedBy { (_,spec) -> when(spec.heading) {
                                    "Álbuns essenciais" -> 0
                                    "Artistas que amamos" -> 1
                                    "Estações" -> 2
                                    "Playlists de artistas" -> 3
                                    else -> 4
                                } }
                            // A cursor-only room has no visible expansion target. Every allowlisted room gets a bounded first page.
                            for ((room,spec) in extras) {
                                val result = gateway.roomContents(room,spec.kind,limit=12)
                                val page = when (result) {
                                    ProviderCallResult.Denied -> return ProviderCallResult.Denied
                                    ProviderCallResult.Stale -> return ProviderCallResult.Stale
                                    is ProviderCallResult.Failed -> {
                                        if ((result.cause as? AppleMusicWebHttpException)?.status in listOf(401,403,429)) return result
                                        interrupted("curator-extra-room","failed")
                                        continue
                                    }
                                    is ProviderCallResult.Success -> when (val outcome = result.value.outcome) {
                                        is AppleMusicWebOutcome.Complete -> outcome.value
                                        is AppleMusicWebOutcome.Partial -> { interrupted("curator-extra-room",outcome.reason.name); outcome.value }
                                        is AppleMusicWebOutcome.Unavailable -> { interrupted("curator-extra-room","unavailable"); continue }
                                    }
                                }
                                projectAmsCuratorExtraRoom(curator,tag,page)?.let { shelves += it }
                                if (page.unresolvedReferences == 0) page.nextCursor?.let {
                                    pending += AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(room,it),
                                        curator=curator,tag=tag,resourceKind=spec.kind)
                                }
                            }
                        }
                        for(room in landing.curator.rooms.filter(::amsCuratorSpatialRoom).distinctBy{it.id}){
                            val result=gateway.mixedRoomContents(room,setOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.PLAYLIST),limit=20)
                            val page=when(result){
                                ProviderCallResult.Denied->return ProviderCallResult.Denied
                                ProviderCallResult.Stale->return ProviderCallResult.Stale
                                is ProviderCallResult.Failed->{
                                    if((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))return result
                                    interrupted("spatial-room","failed");continue
                                }
                                is ProviderCallResult.Success->when(val outcome=result.value.outcome){
                                    is AppleMusicWebOutcome.Complete->outcome.value
                                    is AppleMusicWebOutcome.Partial->{interrupted("spatial-room",outcome.reason.name);outcome.value}
                                    is AppleMusicWebOutcome.Unavailable->continue
                                }
                            }
                            projectAmsCuratorSpatialRoom(landing.curator.identity,tag,page)?.let{shelves+=it}
                            page.nextCursor?.let{pending+=AmsEditorialRequest.MixedRoom(AppleMusicWebRoomContinuation(room,it),landing.curator.identity,tag)}
                        }
                        val projected=shelves.map { it.withAmsGenreRole() }.groupBy{it.title to it.catalogRole}.values.map{group->
                            val first=group.first()
                            first.copy(items=group.flatMap{it.items}.distinctBy{it.browseId?:it.title})
                        }
                        val page = AmsEditorialPage(projected,pending.distinct(),landing.curator.identity)
                        val previous = result.value.outcome as? AppleMusicWebOutcome.Partial<AppleMusicWebCuratorLanding>
                        if (previous != null) traceStyle(tag,"curator-landing",previous.reason.name)
                        return ProviderCallResult.Success(when {
                            previous != null -> AppleMusicWebOutcome.Partial(page,previous.reason)
                            playlistIncomplete -> AppleMusicWebOutcome.Partial(page,AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED)
                            else -> AppleMusicWebOutcome.Complete(page)
                        })
                    }
                    when (val outcome = result.value.outcome) {
                        is AppleMusicWebOutcome.Complete -> project(outcome.value)
                        is AppleMusicWebOutcome.Partial -> project(outcome.value)
                        is AppleMusicWebOutcome.Unavailable -> ProviderCallResult.Success(outcome)
                    }
                }
                is ProviderCallResult.Failed -> result
                ProviderCallResult.Denied -> ProviderCallResult.Denied
                ProviderCallResult.Stale -> ProviderCallResult.Stale
            }
        }

    /** Bounded initial album sample, using the source's actual global rooms. */
    suspend fun home(storefront: String): ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> =
        homeProgressive(storefront){}

    /** The first useful native room is published independently of optional
     * rooms and artist hydration. Each callback is an immutable admitted
     * snapshot; final completeness and source cursors remain authoritative. */
    suspend fun homeProgressive(storefront:String,onProgress:suspend(AmsEditorialPage)->Unit):
        ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> =
        admitted(editorial) { gateway ->
            val rooms = when (val result = gateway.browseRooms(storefront)) {
                ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                is ProviderCallResult.Failed -> return@admitted result
                is ProviderCallResult.Success -> when (val source = result.value.outcome) {
                    is AppleMusicWebOutcome.Complete -> source.value
                    else -> return@admitted ProviderCallResult.Success(
                        AppleMusicWebOutcome.Unavailable("Global AMS rooms unavailable"))
                }
            }
            val shelves = mutableListOf<HomeShelf>()
            val continuations = mutableListOf<AmsEditorialRequest>()
            val homeSource = mutableListOf<AppleMusicWebItem>()
            val seen = hashSetOf<String>()
            var incomplete: AppleMusicWebCompleteness? = null
            for (kind in listOf(AppleMusicWebHomeShelf.RECENT_RELEASES,
                AppleMusicWebHomeShelf.TRENDING_SONGS,AppleMusicWebHomeShelf.NEW_THIS_WEEK,
                AppleMusicWebHomeShelf.UPDATED_PLAYLISTS,AppleMusicWebHomeShelf.BEST_NEW_SONGS,
                AppleMusicWebHomeShelf.CITY_CHARTS,AppleMusicWebHomeShelf.ON_TOUR,AppleMusicWebHomeShelf.COMING_SOON,
                AppleMusicWebHomeShelf.DJ_MIXES,AppleMusicWebHomeShelf.RADIO_LIVE,AppleMusicWebHomeShelf.RADIO_CATALOG,
                AppleMusicWebHomeShelf.SEASON_SUMMER,AppleMusicWebHomeShelf.YEAR_REVIEW)) {
                val room = resolveAppleMusicWebHomeRoom(rooms, storefront, kind)
                if (room == null) {
                    CatalogDecisionTrace.observeCurrent("ams_home_room", "room_missing", mapOf("roomKind" to kind.name))
                    if (kind in setOf(AppleMusicWebHomeShelf.RECENT_RELEASES,AppleMusicWebHomeShelf.NEW_THIS_WEEK)) incomplete = AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED
                    continue
                }
                val outcome = when (val result = gateway.roomContents(room,kind.kind,limit=AMS_HOME_VISIBLE_PAGE)) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> {
                        val failure = result.cause
                        if (failure is AppleMusicWebHttpException && failure.status in listOf(401,403,429))
                            return@admitted result
                        incomplete = AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED
                        continue
                    }
                    is ProviderCallResult.Success -> result.value.outcome
                }
                val page = when (outcome) {
                    is AppleMusicWebOutcome.Complete -> outcome.value
                    is AppleMusicWebOutcome.Partial -> {
                        incomplete = outcome.reason
                        outcome.value
                    }
                    is AppleMusicWebOutcome.Unavailable -> {
                        incomplete = AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED
                        continue
                    }
                }
                if (page.nextCursor != null) {
                    continuations += AmsEditorialRequest.Room(
                        AppleMusicWebRoomContinuation(room,page.nextCursor), homeKind=kind,resourceKind=kind.kind)
                    if (incomplete == null) incomplete = AppleMusicWebCompleteness.PAGE_LIMIT
                }
                val optional=kind in setOf(AppleMusicWebHomeShelf.DJ_MIXES,AppleMusicWebHomeShelf.RADIO_LIVE,AppleMusicWebHomeShelf.RADIO_CATALOG,AppleMusicWebHomeShelf.SEASON_SUMMER,AppleMusicWebHomeShelf.YEAR_REVIEW)
                val projected = projectAppleMusicWebHomeRoom(room, page, storefront, kind, if(optional)emptySet()else seen)
                CatalogDecisionTrace.observeCurrent("ams_home_room", "projected", mapOf(
                    "roomKind" to kind.name, "inputCount" to page.items.size.toString(),
                    "outputCount" to (projected?.items?.size ?: 0).toString(),
                    "unresolvedReferences" to page.unresolvedReferences.toString(),
                    "hasNext" to if (page.nextCursor == null) "0" else "1"))
                projected?.let { shelf ->
                    if(optional){
                        val updated=amsHomeOptionalProjection(shelves,shelf)
                        if(updated!=shelves){shelves.clear();shelves.addAll(updated);seen+=shelves.flatMap{it.items}.mapNotNull{it.browseId}}
                    }else{
                        shelves += shelf
                        seen += shelf.items.mapNotNull { it.browseId }
                        homeSource += page.items
                    }
                }
                if(shelves.isNotEmpty())onProgress(AmsEditorialPage(shelves.toList(),continuations.toList()))
            }
            // One optional verified curator, no genre fan-out and no release
            // room prefetch. A missing or ambiguous essential room is omitted.
            val essentialTag=amsHomeEssentialTag(java.time.LocalDate.now())
            val curatorId=appleMusicWebPublicCuratorReference(storefront,essentialTag)
            if(curatorId!=null){
                val read=gateway.appleCurator(curatorId,storefront)
                val curator=when(read){
                    ProviderCallResult.Denied->return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale->return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed->{
                        if((read.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))return@admitted read
                        null
                    }
                    is ProviderCallResult.Success->(read.value.outcome as? AppleMusicWebOutcome.Complete)?.value
                }
                val essentialRoom=curator?.let{value->value.rooms.filter{amsHomeEssentialRoom(value.identity,essentialTag,it)}
                    .distinctBy{it.id}.singleOrNull()}
                if(curator!=null&&essentialRoom!=null){
                    when(val readRoom=gateway.roomContents(essentialRoom,AppleMusicWebKind.ALBUM,limit=20)){
                        ProviderCallResult.Denied->return@admitted ProviderCallResult.Denied
                        ProviderCallResult.Stale->return@admitted ProviderCallResult.Stale
                        is ProviderCallResult.Failed->if((readRoom.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))return@admitted readRoom
                        is ProviderCallResult.Success->{
                            val outcome=readRoom.value.outcome
                            val page=when(outcome){
                                is AppleMusicWebOutcome.Complete->outcome.value
                                is AppleMusicWebOutcome.Partial->outcome.value
                                else->null
                            }
                            if(page!=null){
                                val projected=projectAmsHomeEssentialRoom(curator.identity,essentialTag,page)
                                projected?.let{candidate->
                                    val updated=amsHomeOptionalProjection(shelves,candidate)
                                    if(updated!=shelves){shelves.clear();shelves.addAll(updated);seen+=shelves.flatMap{it.items}.mapNotNull{it.browseId}}
                                }
                                page.nextCursor?.let{cursor->
                                    continuations+=AmsEditorialRequest.Room(AppleMusicWebRoomContinuation(essentialRoom,cursor),
                                        curator=curator.identity,tag=essentialTag,resourceKind=AppleMusicWebKind.ALBUM,homeEssentials=true)
                                    if(incomplete==null)incomplete=AppleMusicWebCompleteness.PAGE_LIMIT
                                }
                                if(shelves.isNotEmpty())onProgress(AmsEditorialPage(shelves.toList(),continuations.toList()))
                            }
                        }
                    }
                }
            }
            var artistIds = amsHomeLinkedArtistIds(shelves, homeSource, storefront)
            homeArtistAudit?.invoke("stage=room_links|count=${artistIds.size}")
            if (artistIds.size < 8) {
                val nominations = amsHomeArtistAlbumNominations(shelves, storefront)
                if (nominations.isNotEmpty()) {
                    homeArtistAudit?.invoke("stage=album_nominations|count=${nominations.size}")
                    when (val read = gateway.linkedAlbumMetadata(nominations, storefront)) {
                        ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                        ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                        is ProviderCallResult.Failed ->
                            incomplete = incomplete ?: AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED
                        is ProviderCallResult.Success -> {
                            val metadata = (read.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
                            homeSource += metadata.filter { it.id in nominations }
                            artistIds = amsHomeLinkedArtistIds(shelves, homeSource, storefront)
                            homeArtistAudit?.invoke("stage=album_links|rows=${metadata.size}|count=${artistIds.size}")
                        }
                    }
                }
            }
            if (artistIds.isNotEmpty()) {
                when (val read = gateway.linkedArtistMetadata(artistIds, storefront)) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> {
                        homeArtistAudit?.invoke("stage=artist_metadata|requested=${artistIds.size}|status=failed")
                        incomplete = incomplete ?: AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED
                    }
                    is ProviderCallResult.Success -> {
                        val rows = (read.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
                        val artistShelf = amsHomeLinkedArtistShelf(artistIds, rows, storefront)
                        homeArtistAudit?.invoke("stage=artist_metadata|requested=${artistIds.size}|returned=${rows.size}|admitted=${artistShelf?.items?.size ?: 0}")
                        artistShelf?.let(shelves::add)
                    }
                }
            }
            ProviderCallResult.Success(when {
                shelves.isEmpty() && incomplete != null ->
                    AppleMusicWebOutcome.Unavailable("No verified global AMS album rooms")
                incomplete != null -> AppleMusicWebOutcome.Partial(AmsEditorialPage(shelves.toList(),continuations), incomplete)
                else -> AppleMusicWebOutcome.Complete(AmsEditorialPage(shelves.toList(),continuations))
            })
        }

    /** Search continuations are bound to their original exact market, label, type and native genre. */
    private suspend fun nextGenreSearch(request:AmsEditorialRequest.SearchGenre):ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> =
        admitted(editorial){gateway->
            if(request.cursor in request.visited||request.cursor.isBlank()||request.kind !in setOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.ARTIST,AppleMusicWebKind.SONG))
                return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Invalid genre search cursor"))
            if(request.nativeId==null){
                if(request.label!=request.tag||request.kind!=AppleMusicWebKind.ALBUM||!appleMusicWebGenreSupported(request.tag)||request.tag in amsEditorialStyleParents)
                    return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Invalid root genre query"))
            }else{
                if(com.music.aria.data.catalog.metadata.amsNativeGenreId(request.tag)!=request.nativeId)
                    return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Foreign native genre"))
                val directory=when(val result=gateway.genres(request.market)){
                    ProviderCallResult.Denied->return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale->return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed->return@admitted result
                    is ProviderCallResult.Success->(result.value.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
                }
                if(com.music.aria.data.catalog.metadata.observedAmsGenres(directory,request.market).none{it.key.nativeId==request.nativeId&&it.title==request.label})
                    return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Changed native genre label"))
            }
            when(val result=gateway.search(request.kind,request.label,request.market,page=2,limit=25,continuation=request.cursor)){
                ProviderCallResult.Denied->ProviderCallResult.Denied
                ProviderCallResult.Stale->ProviderCallResult.Stale
                is ProviderCallResult.Failed->result
                is ProviderCallResult.Success->{
                    val page=(result.value.outcome as? AppleMusicWebOutcome.Complete)?.value
                        ?:return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Incomplete search page"))
                    val seen=request.visited+request.cursor
                    if(page.nextCursor!=null&&page.nextCursor in seen)return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Cyclic genre search"))
                    val shelf=if(request.nativeId==null)amsRootRecentAlbumShelf(page.items,request.market,request.label,java.time.LocalDate.now())
                        else projectNativeAmsGenreShelf(request.label,request.market,request.kind,page.items)
                    val pending=page.nextCursor?.let{request.copy(cursor=it,visited=seen)}
                    ProviderCallResult.Success(AppleMusicWebOutcome.Complete(AmsEditorialPage(listOfNotNull(shelf),listOfNotNull(pending))))
                }
            }
        }

    private suspend fun nextSpatialRoom(request:AmsEditorialRequest.MixedRoom):ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> = admitted(editorial){gateway->
        val room=request.position.room;val cursor=request.position.cursor
        if(cursor==null||cursor in request.position.visited||room.curatorId!=request.curator.id||
            room.storefront!=request.curator.storefront||!amsCuratorSpatialRoom(room)||
            !appleMusicWebCuratorMatches(request.curator,room.storefront,request.tag))
            return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Invalid mixed room cursor"))
        val allowed=setOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.PLAYLIST)
        when(val result=gateway.mixedRoomContents(room,allowed,cursor=cursor)){
            ProviderCallResult.Denied->ProviderCallResult.Denied
            ProviderCallResult.Stale->ProviderCallResult.Stale
            is ProviderCallResult.Failed->result
            is ProviderCallResult.Success->{
                val outcome=result.value.outcome
                val page=when(outcome){
                    is AppleMusicWebOutcome.Complete->outcome.value
                    is AppleMusicWebOutcome.Partial->outcome.value.takeIf{it.nextCursor!=null}
                    else->null
                }?:return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Incomplete mixed room"))
                val visited=request.position.visited+cursor
                if(page.room!=room||page.kinds!=allowed||(page.nextCursor!=null&&page.nextCursor in visited))
                    return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Changed mixed room cursor"))
                val shelf=projectAmsCuratorSpatialRoom(request.curator,request.tag,page)
                val pending=page.nextCursor?.let{request.copy(position=AppleMusicWebRoomContinuation(room,it,visited))}
                val output=AmsEditorialPage(listOfNotNull(shelf),listOfNotNull(pending),request.curator)
                ProviderCallResult.Success(if(outcome is AppleMusicWebOutcome.Partial)AppleMusicWebOutcome.Partial(output,outcome.reason)else AppleMusicWebOutcome.Complete(output))
            }
        }
    }

    /** One deliberate continuation, never a synthetic offset or another source. */
    suspend fun nextEditorial(request: AmsEditorialRequest):
        ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> {
        if(request is AmsEditorialRequest.MixedRoom)return nextSpatialRoom(request)
        if(request is AmsEditorialRequest.SearchGenre)return nextGenreSearch(request)
        if (request is AmsEditorialRequest.RefreshGenre) {
            return when (val result = genre(request.tag,request.curator.storefront,true)) {
                is ProviderCallResult.Success -> {
                    val value = when (val outcome = result.value) {
                        is AppleMusicWebOutcome.Complete -> outcome.value
                        is AppleMusicWebOutcome.Partial -> outcome.value
                        is AppleMusicWebOutcome.Unavailable -> return result
                    }
                    if (value.curator?.id != request.curator.id ||
                        value.curator?.storefront != request.curator.storefront)
                        ProviderCallResult.Failed(AppleMusicWebProtocolException("Changed curator"))
                    else result
                }
                else -> result
            }
        }
        request as AmsEditorialRequest.Room
        val position = request.position
        val room = position.room
        val market = room.storefront
        val tag = request.tag
        val curator = request.curator
        val homeKind = request.homeKind
        val resourceKind = request.resourceKind
        val valid = if(request.homeEssentials)homeKind==null&&curator!=null&&tag!=null&&resourceKind==AppleMusicWebKind.ALBUM&&amsHomeEssentialRoom(curator,tag,room)
        else if (homeKind != null) curator == null && tag == null &&
            resolveAppleMusicWebHomeRoom(listOf(room),market,homeKind) == room &&
            homeKind.kind == resourceKind
        else tag != null && curator != null && appleMusicWebGenreSupported(tag) &&
            appleMusicWebCuratorMatches(curator,market,tag) && room.curatorId == curator.id &&
            room.genreId == null && (amsCuratorExtraShelf(room)?.kind == resourceKind || when (resourceKind) {
                AppleMusicWebKind.ALBUM -> isAppleMusicWebCuratorReleaseRoom(room)
                AppleMusicWebKind.PLAYLIST -> isAppleMusicWebCuratorPlaylistRoom(room)
                else -> false
            })
        if (!valid || (position.cursor != null && position.cursor in position.visited))
            return ProviderCallResult.Failed(AppleMusicWebProtocolException("Invalid editorial continuation"))
        return admitted(editorial) { gateway ->
            when (val result = gateway.roomContents(room,resourceKind,limit=if(homeKind!=null||request.homeEssentials)AMS_HOME_VISIBLE_PAGE else 25,cursor=position.cursor)) {
                is ProviderCallResult.Success -> {
                    val roomOutcome=result.value.outcome
                    val page=when(roomOutcome){
                        is AppleMusicWebOutcome.Complete->roomOutcome.value
                        is AppleMusicWebOutcome.Partial->roomOutcome.value.takeIf{roomOutcome.reason==AppleMusicWebCompleteness.UNRESOLVED_EDITORIAL_REFERENCES&&it.nextCursor!=null}
                        else->null
                    }?:return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Incomplete editorial page"))
                    val visited = position.visited + listOfNotNull(position.cursor)
                    val next = page.nextCursor
                    if (page.room != room || page.kind != resourceKind || (next != null && next in visited))
                        return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Invalid editorial page or cyclic cursor"))
                    val shelf = if(request.homeEssentials)
                        projectAmsHomeEssentialRoom(requireNotNull(curator),requireNotNull(tag),page)
                    else if (homeKind != null)
                        projectAppleMusicWebHomeRoom(room,page,market,homeKind)
                    else if (amsCuratorExtraShelf(room) != null)
                        projectAmsCuratorExtraRoom(requireNotNull(curator),requireNotNull(tag),page)
                    else if (resourceKind == AppleMusicWebKind.PLAYLIST)
                        projectAppleMusicWebGenrePlaylistRoom(requireNotNull(curator),requireNotNull(tag),page)
                    else {
                        val verified = page.items.filter {
                            appleMusicWebCuratedAlbumEvidence(requireNotNull(curator),requireNotNull(tag),it,room) !=
                                AppleMusicWebCuratedAlbumEvidence.REJECTED
                        }
                        val cards = verified.mapNotNull { item ->
                            val route = AppleMusicWebNativeRoute.parse(item.scopedId)
                                ?: return@mapNotNull null
                            if (route.kind != AppleMusicWebKind.ALBUM || route.storefront != market ||
                                item.title.isBlank()) return@mapNotNull null
                            val date=amsRecentCompleteDate(item.releaseDate,java.time.LocalDate.now())?:return@mapNotNull null
                            ShelfItem(title=item.title,subtitle=item.artistName.orEmpty(),
                                thumbnailUrl=appleMusicWebArtworkUrl(item.artworkUrl),
                                videoId=null,browseId=route.browseId,
                                appleStoreUrl=appleMusicWebVerifiedStoreUrl(item),catalogReleaseDate=date.toString())
                        }.sortedByDescending{it.catalogReleaseDate}
                        cards.takeIf { it.isNotEmpty() }?.let { HomeShelf("Lançamentos",it, catalogRole = CatalogShelfRole.GENRE_RELEASES) }
                    }
                    val pending = next?.let {
                        request.copy(position=AppleMusicWebRoomContinuation(room,it,visited))
                    }
                    val editorialPage=AmsEditorialPage(listOfNotNull(shelf),listOfNotNull(pending),curator)
                    ProviderCallResult.Success(if(roomOutcome is AppleMusicWebOutcome.Partial)AppleMusicWebOutcome.Partial(editorialPage,roomOutcome.reason)else AppleMusicWebOutcome.Complete(editorialPage))
                }
                is ProviderCallResult.Failed -> result
                ProviderCallResult.Denied -> ProviderCallResult.Denied
                ProviderCallResult.Stale -> ProviderCallResult.Stale
            }
        }
    }

    suspend fun detail(browseId: String): ProviderCallResult<AppleMusicWebOutcome<AppleMusicWebNativeDetail>> {
        val route = AppleMusicWebNativeRoute.parse(browseId)
            ?: return ProviderCallResult.Failed(IllegalArgumentException("Invalid AMS route"))
        return admitted(editorial) { gateway ->
            when (route.kind) {
                AppleMusicWebKind.ALBUM -> mapDetail(gateway.album(route.id,route.storefront)) { AppleMusicWebNativeDetail.Album(it) }
                AppleMusicWebKind.ARTIST -> mapDetail(gateway.artist(route.id,route.storefront)) { AppleMusicWebNativeDetail.Artist(it) }
                AppleMusicWebKind.PLAYLIST -> mapDetail(gateway.playlist(route.id,route.storefront)) { AppleMusicWebNativeDetail.Playlist(it) }
                else -> error("Unsupported AMS route")
            }
        }
    }

    private fun <T> mapDetail(
        result: ProviderCallResult<AppleMusicWebEditorialResult<T>>,
        project: (T) -> AppleMusicWebNativeDetail,
    ): ProviderCallResult<AppleMusicWebOutcome<AppleMusicWebNativeDetail>> = when (result) {
        is ProviderCallResult.Success -> ProviderCallResult.Success(when (val outcome = result.value.outcome) {
            is AppleMusicWebOutcome.Complete -> AppleMusicWebOutcome.Complete(project(outcome.value))
            is AppleMusicWebOutcome.Partial -> AppleMusicWebOutcome.Partial(project(outcome.value),outcome.reason)
            is AppleMusicWebOutcome.Unavailable -> outcome
        })
        is ProviderCallResult.Failed -> result
        ProviderCallResult.Denied -> ProviderCallResult.Denied
        ProviderCallResult.Stale -> ProviderCallResult.Stale
    }

    /** A bounded first page per supplemental view. Only the artist's own
     * source identity authorizes the request; 401/403/429 never become a
     * successful partial. Unknown/failed optional views remain incomplete.
     */
    private suspend fun supplementalDetail(
        gateway: AppleMusicWebEditorialGateway,
        source: AppleMusicWebNativeDetail,
    ): ProviderCallResult<com.music.aria.ui.screens.AmsArtistShelfSnapshot?> {
        val artist = when (source) {
            is AppleMusicWebNativeDetail.Artist -> source.value.identity
            is AppleMusicWebNativeDetail.Playlist -> return ProviderCallResult.Success(null)
            is AppleMusicWebNativeDetail.Album -> {
                val album = source.value.identity
                val candidates = source.value.artists.filter {
                    it.kind == AppleMusicWebKind.ARTIST && it.storefront == album.storefront &&
                        AppleMusicWebNativeRoute.parse(it.scopedId) != null
                }.distinctBy { it.scopedId }
                candidates.singleOrNull()?.takeIf {
                    !album.artistName.isNullOrBlank() && it.title.equals(album.artistName,ignoreCase=true)
                }
            }
        } ?: return ProviderCallResult.Success(null)
        val route = AppleMusicWebNativeRoute.parse(artist.scopedId)
            ?.takeIf { it.kind == AppleMusicWebKind.ARTIST } ?: return ProviderCallResult.Success(null)
        val views = when (source) {
            is AppleMusicWebNativeDetail.Artist -> listOf(
                AppleMusicWebArtistShelf.LIVE_ALBUMS,
                AppleMusicWebArtistShelf.COMPILATIONS,
                AppleMusicWebArtistShelf.APPEARS_ON,
            )
            is AppleMusicWebNativeDetail.Playlist -> emptyList()
            is AppleMusicWebNativeDetail.Album -> listOf(
                AppleMusicWebArtistShelf.STUDIO_ALBUMS,
                AppleMusicWebArtistShelf.SINGLES_AND_EPS,
            )
        }
        val rows = linkedMapOf<AppleMusicWebArtistShelf,List<AppleMusicWebItem>>()
        val cursors = linkedMapOf<AppleMusicWebArtistShelf,String>()
        var incomplete = false
        for (view in views) {
            val result = gateway.artistCollection(route.id,route.storefront,view,limit=24)
            when (result) {
                ProviderCallResult.Denied -> return ProviderCallResult.Denied
                ProviderCallResult.Stale -> return ProviderCallResult.Stale
                is ProviderCallResult.Failed -> {
                    val failure = result.cause
                    if (failure is AppleMusicWebHttpException && failure.status in listOf(401,403,429))
                        return result
                    incomplete = true
                }
                is ProviderCallResult.Success -> when (val outcome = result.value.outcome) {
                    is AppleMusicWebOutcome.Complete -> {
                        rows[view] = outcome.value.items
                        if (source is AppleMusicWebNativeDetail.Artist) {
                            outcome.value.nextCursor?.let { cursors[view] = it }
                        } else incomplete = incomplete || outcome.value.hasMore
                    }
                    is AppleMusicWebOutcome.Partial -> {
                        rows[view] = outcome.value.items
                        incomplete = true
                    }
                    is AppleMusicWebOutcome.Unavailable -> incomplete = true
                }
            }
        }
        return ProviderCallResult.Success(com.music.aria.ui.screens.AmsArtistShelfSnapshot(
            route.browseId,rows,incomplete,cursors))
    }

    /** Projection remains inside an outer editorial ticket. Reuse the
     * existing native DetailScreen payload, without publishing foreign IDs. */
    suspend fun sharedDetail(browseId: String):
        ProviderCallResult<AppleMusicWebOutcome<com.music.aria.ui.screens.AppleSharedDetail>> =
        admitted(editorial) { gateway ->
            when (val result = detail(browseId)) {
                is ProviderCallResult.Success -> {
                    val source = result.value
                    val value = when (source) {
                        is AppleMusicWebOutcome.Complete -> source.value
                        is AppleMusicWebOutcome.Partial -> source.value
                        is AppleMusicWebOutcome.Unavailable ->
                            return@admitted ProviderCallResult.Success(source)
                    }
                    val extra = when (val supplemental = supplementalDetail(gateway,value)) {
                        is ProviderCallResult.Success -> supplemental.value
                        is ProviderCallResult.Failed -> return@admitted supplemental
                        ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                        ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    }
                    val page = com.music.aria.ui.screens.appleMusicWebAsSharedDetail(
                        browseId,value,source is AppleMusicWebOutcome.Partial,extra)
                        ?: return@admitted ProviderCallResult.Success(
                            AppleMusicWebOutcome.Unavailable("Invalid AMS presentation identity"))
                    ProviderCallResult.Success(when {
                        source is AppleMusicWebOutcome.Partial -> AppleMusicWebOutcome.Partial(page,source.reason)
                        extra?.incomplete == true -> AppleMusicWebOutcome.Partial(page,AppleMusicWebCompleteness.PAGE_LIMIT)
                        else -> AppleMusicWebOutcome.Complete(page)
                    })
                }
                is ProviderCallResult.Failed -> result
                ProviderCallResult.Denied -> ProviderCallResult.Denied
                ProviderCallResult.Stale -> ProviderCallResult.Stale
            }
        }

    /** Advance one exact view and re-project through the same classification
     * rules, including conflicts across studio/singles/live/compilation views. */
    suspend fun nextArtistDetail(previous: com.music.aria.ui.screens.AppleSharedDetail,
        requestedView: AppleMusicWebArtistShelf? = null):
        ProviderCallResult<AppleMusicWebOutcome<com.music.aria.ui.screens.AppleSharedDetail>> {
        val paging = previous.amsArtistPaging
            ?: return ProviderCallResult.Failed(IllegalArgumentException("No artist continuation"))
        val route = AppleMusicWebNativeRoute.parse(previous.page.browseId)
        val request = paging.pending.firstOrNull { requestedView == null || it.view == requestedView }
        if (route == null || route.kind != AppleMusicWebKind.ARTIST || !paging.hasMore ||
            request == null || paging.source.identity.scopedId != route.browseId ||
            request.cursor in request.visited)
            return ProviderCallResult.Failed(IllegalArgumentException("Invalid artist continuation"))
        val allowed = setOf(AppleMusicWebArtistShelf.STUDIO_ALBUMS,AppleMusicWebArtistShelf.SINGLES_AND_EPS,
            AppleMusicWebArtistShelf.ESSENTIAL_ALBUMS,AppleMusicWebArtistShelf.LIVE_ALBUMS,
            AppleMusicWebArtistShelf.COMPILATIONS,AppleMusicWebArtistShelf.APPEARS_ON,
            AppleMusicWebArtistShelf.ARTIST_PLAYLISTS,AppleMusicWebArtistShelf.SIMILAR_ARTISTS,AppleMusicWebArtistShelf.TOP_SONGS)
        if (request.view !in allowed)
            return ProviderCallResult.Failed(IllegalArgumentException("Unsupported artist view"))
        return admitted(editorial) { gateway ->
            when (val result = gateway.artistCollection(route.id,route.storefront,request.view,
                limit=20,continuation=request.cursor)) {
                is ProviderCallResult.Success -> {
                    val outcome=result.value.outcome
                    val page=when(outcome){
                        is AppleMusicWebOutcome.Complete->outcome.value
                        is AppleMusicWebOutcome.Partial->outcome.value
                        is AppleMusicWebOutcome.Unavailable->return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Unavailable artist continuation"))
                    }
                    val incomplete=paging.incomplete||outcome is AppleMusicWebOutcome.Partial
                    val visited = request.visited + request.cursor
                    val next = page.nextCursor
                    if (next != null && next in visited)
                        return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Cyclic artist continuation"))
                    fun append(rows: List<AppleMusicWebItem>) = (rows + page.items).distinctBy { it.scopedId }
                    var source = paging.source
                    var extra = paging.supplemental
                    when (request.view) {
                        AppleMusicWebArtistShelf.STUDIO_ALBUMS -> source = source.copy(albums=append(source.albums))
                        AppleMusicWebArtistShelf.SINGLES_AND_EPS -> source = source.copy(singlesAndEps=append(source.singlesAndEps))
                        AppleMusicWebArtistShelf.ESSENTIAL_ALBUMS -> source = source.copy(featuredAlbums=append(source.featuredAlbums))
                        AppleMusicWebArtistShelf.ARTIST_PLAYLISTS -> source = source.copy(artistPlaylists=append(source.artistPlaylists))
                        AppleMusicWebArtistShelf.SIMILAR_ARTISTS -> source = source.copy(similarArtists=mergeAmsSimilarArtists(source.identity,source.similarArtists,page.items))
                        AppleMusicWebArtistShelf.TOP_SONGS -> source = source.copy(topSongs=append(source.topSongs))
                        else -> {
                            val old = extra?.takeIf { it.artistBrowseId == route.browseId }
                                ?: return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Missing artist view evidence"))
                            extra = old.copy(byView=old.byView + (request.view to append(old.byView[request.view].orEmpty())))
                        }
                    }
                    val advanced = paging.pending.filterNot { it == request } +
                        listOfNotNull(next?.let { request.copy(cursor=it,visited=visited) })
                    val projected = com.music.aria.ui.screens.appleMusicWebAsSharedDetail(
                        route.browseId,AppleMusicWebNativeDetail.Artist(source),incomplete,extra)
                        ?: return@admitted ProviderCallResult.Failed(AppleMusicWebProtocolException("Invalid artist detail"))
                    ProviderCallResult.Success(AppleMusicWebOutcome.Complete(projected.copy(
                        amsArtistPaging=paging.copy(source=source,supplemental=extra,pending=advanced,incomplete=incomplete,pages=paging.pages+1))))
                }
                is ProviderCallResult.Failed -> result
                ProviderCallResult.Denied -> ProviderCallResult.Denied
                ProviderCallResult.Stale -> ProviderCallResult.Stale
            }
        }
    }

    /** Exact recording duration for lyrics matching, not a media seek or offset. */
    suspend fun previewRecordingDuration(key: String): Long? {
        if (amsSongStorefront(key) == null) return null
        val result = admitted(editorial) { gateway -> gateway.songPreview(key) }
        val complete = (result as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete
        return amsPreviewRecordingDuration(key, complete?.value)
    }

    /** Exact native song metadata, not a title lookup or preview length. */
    suspend fun genreSongIdentity(card: ShelfItem): com.music.aria.data.catalog.metadata.AmsRecordingIdentityClaim? {
        val key = card.browseId ?: return null
        val market = amsSongStorefront(key) ?: return null
        val album = amsGenreIdentityAlbumIds(market, listOf(HomeShelf(
            "Músicas do estilo", listOf(card), catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS,
        ))).singleOrNull()?.substringAfterLast(':') ?: return null
        val result = admitted(editorial) { gateway -> gateway.songCollections(key.substringAfterLast(':'), market) }
        val complete = (result as? ProviderCallResult.Success)?.value?.outcome
            as? AppleMusicWebOutcome.Complete ?: return null
        val collection = complete.value
        val song = collection.song
        if (collection.hasMore || collection.albumIds.singleOrNull() != album ||
            song.scopedId != key || song.kind != AppleMusicWebKind.SONG ||
            song.storefront != market || song.title != card.title || song.artistName != card.subtitle ||
            (song.albumId != null && song.albumId != album)) return null
        val isrc = song.isrc?.let { com.music.aria.data.catalog.metadata.normalizedRecordingIsrc(it) }
            ?: return null
        val duration = song.durationMillis?.takeIf { it > 0 } ?: return null
        return com.music.aria.data.catalog.metadata.AmsRecordingIdentityClaim(
            isrc, card.title, card.subtitle, duration,
        )
    }

    /** Resolve the exact provider recording's credited artist, only on navigation. */
    suspend fun songArtistRoute(key: String, name: String): String? {
        val parts = key.split(':')
        if (parts.size != 4 || parts[0] != "apple_music_web" || parts[2] != "song" ||
            !parts[1].matches(Regex("[a-z]{2}")) || !parts[3].matches(Regex("[1-9][0-9]{0,11}"))) return null
        val result = admitted(editorial) { gateway -> gateway.songCollections(parts[3],parts[1]) }
        val outcome = (result as? ProviderCallResult.Success)?.value?.outcome ?: return null
        // Artist identity belongs to the song resource itself. A truncated album
        // relationship must not hide a valid, exact artist credit.
        val song = when (outcome) {
            is AppleMusicWebOutcome.Complete -> outcome.value.song
            is AppleMusicWebOutcome.Partial -> outcome.value.song
            is AppleMusicWebOutcome.Unavailable -> return null
        }
        if (song.scopedId != key || !song.artistName.orEmpty().trim().equals(name.trim(), ignoreCase = true)) return null
        val artist = song.artistId?.takeIf { it.matches(Regex("[1-9][0-9]{0,11}")) } ?: return null
        return AppleMusicWebNativeRoute.parse("apple_music_web:${parts[1]}:artist:$artist")?.browseId
    }

    /** Do not infer an album from a song title or query parameter. */
    suspend fun songAlbumRoute(key: String): String? {
        val parts = key.split(':')
        if (parts.size != 4 || parts[0] != "apple_music_web" || parts[2] != "song" ||
            !parts[1].matches(Regex("[a-z]{2}")) || !parts[3].matches(Regex("[1-9][0-9]{0,11}"))) return null
        val result = admitted(editorial) { gateway -> gateway.songCollections(parts[3],parts[1]) }
        val source = (result as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete
            ?: return null
        val song = source.value
        if (song.song.scopedId != key || song.hasMore) return null
        val album = song.albumIds.singleOrNull() ?: return null
        return AppleMusicWebNativeRoute.parse("apple_music_web:${parts[1]}:album:$album")?.browseId
    }

    /** Bounded first page from exact artist-owned views, separate from search cursors. */
    suspend fun searchArtistProducts(artist: CatalogSearchItem): List<CatalogSearchItem> {
        val identity = artist.identity
        val market = identity.storefront ?: return emptyList()
        if (identity.provider != BuiltInProviderKeys.APPLE_MUSIC_WEB || identity.kind != CatalogSearchKind.ARTIST ||
            AppleMusicWebNativeRoute.parse("apple_music_web:$market:artist:${identity.nativeId}") == null) return emptyList()
        val result = admitted(editorial) { gateway ->
            val rows = mutableListOf<CatalogSearchItem>()
            for (shelf in listOf(AppleMusicWebArtistShelf.TOP_SONGS,AppleMusicWebArtistShelf.STUDIO_ALBUMS,
                AppleMusicWebArtistShelf.SINGLES_AND_EPS)) {
                when (val response = gateway.artistCollection(identity.nativeId,market,shelf,limit=24)) {
                    ProviderCallResult.Denied -> return@admitted ProviderCallResult.Denied
                    ProviderCallResult.Stale -> return@admitted ProviderCallResult.Stale
                    is ProviderCallResult.Failed -> continue
                    is ProviderCallResult.Success -> {
                        val page = when (val outcome = response.value.outcome) {
                            is AppleMusicWebOutcome.Complete -> outcome.value
                            is AppleMusicWebOutcome.Partial -> outcome.value
                            else -> continue
                        }
                        val expected = if (shelf == AppleMusicWebArtistShelf.TOP_SONGS) AppleMusicWebKind.SONG else AppleMusicWebKind.ALBUM
                        rows += page.items.mapNotNull { amsArtistSearchProduct(artist,it,expected) }
                    }
                }
            }
            ProviderCallResult.Success(rows.distinctBy { it.identity })
        }
        return (result as? ProviderCallResult.Success)?.value.orEmpty()
    }

    suspend fun search(request: CatalogSearchRequest): ProviderCallResult<CatalogSearchPage> =
        admitted(ProviderCapability.CATALOG_SEARCH) { gateway ->
            com.music.aria.data.providers.AriaCatalogContributionReader(
                currentGate,listOf(AppleMusicWebSearchAdapter(gateway)),
            ).read(provider,request)
        }
}

/** Keep the first source position for each artist across overlapping pages. */
internal fun mergeAmsSimilarArtists(
    root: AppleMusicWebItem,
    previous: List<AppleMusicWebItem>,
    incoming: List<AppleMusicWebItem>,
): List<AppleMusicWebItem> = (previous + incoming).filter {
    it.kind == AppleMusicWebKind.ARTIST && it.storefront == root.storefront &&
        it.scopedId != root.scopedId && it.title.isNotBlank() &&
        AppleMusicWebNativeRoute.parse(it.scopedId) != null
}.distinctBy { it.scopedId }
