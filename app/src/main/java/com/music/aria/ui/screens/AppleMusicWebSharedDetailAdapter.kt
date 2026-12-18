package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.AmsPreviewRatingEvidence
import com.music.aria.data.model.BrowseType
import com.music.aria.data.model.DetailPage
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence.identityText
import com.music.aria.ui.AppleMusicWebNativeDetail
import com.music.aria.ui.AppleMusicWebNativeRoute
import java.net.URI
import java.time.LocalDate

/** Exact public metadata, rendered by the existing DetailScreen.
 * No iTunes aliases, MBIDs, fake Songs, or new visual hierarchy.
 */
private fun AppleMusicWebItem.validRoute(kind: AppleMusicWebKind, market: String): AppleMusicWebNativeRoute? =
    AppleMusicWebNativeRoute.parse(scopedId)?.takeIf {
        it.kind == kind && it.storefront == market && title.isNotBlank()
    }

private fun AppleMusicWebItem.cover(size: Int = 600): String? =
    appleMusicWebArtworkUrl(artworkUrl,size)

private fun AppleMusicWebItem.year(): String = releaseDate?.take(10)?.let {
    runCatching { LocalDate.parse(it).year.toString() }.getOrNull()
}.orEmpty()

internal fun appleMusicWebVerifiedStoreUrl(item: AppleMusicWebItem): String? =
    appleMusicWebVerifiedRouteUrl(item.storeUrl, item.scopedId)

internal fun appleMusicWebVerifiedRouteUrl(url: String?, browseId: String?): String? {
    val songRoute = browseId?.let { Regex("^apple_music_web:([a-z]{2}):song:([1-9][0-9]{0,11})$").matchEntire(it) }
    val route = AppleMusicWebNativeRoute.parse(browseId)
    if (route == null && songRoute == null) return null
    val link = url?.takeIf { it.length <= 2048 } ?: return null
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    if (uri.scheme != "https" || uri.host != "music.apple.com" || uri.userInfo != null ||
        uri.port != -1 || uri.fragment != null) return null
    val fields = uri.path.orEmpty().trim('/').split('/')
    if (songRoute != null) {
        val market = songRoute.groupValues[1]
        val id = songRoute.groupValues[2]
        return link.takeIf { fields.size >= 3 && fields.first() == market &&
            ((fields[1] == "song" && fields.last() == id && uri.rawQuery == null) ||
                (fields[1] == "album" && fields.last().matches(Regex("[1-9][0-9]{0,11}")) &&
                    uri.rawQuery == "i=$id")) }
    }
    val detail = route ?: return null
    return link.takeIf { uri.rawQuery == null && fields.size >= 3 && fields.first() == detail.storefront &&
        fields[1] == detail.kind.identityType && fields.last() == detail.id }
}

private fun AppleMusicWebItem.card(kind: AppleMusicWebKind, market: String): ShelfItem? {
    val route = validRoute(kind,market) ?: return null
    return ShelfItem(title,when(kind) {
        AppleMusicWebKind.ALBUM -> year()
        AppleMusicWebKind.PLAYLIST -> artistName.orEmpty()
        else -> ""
    },
        cover(),null,route.browseId,appleStoreUrl=appleMusicWebVerifiedStoreUrl(this))
}

internal fun amsDetailCanOpenTrackAlbum(parent: String?,track: NativeMetadataTrack): Boolean {
    val route = AppleMusicWebNativeRoute.parse(parent) ?: return false
    return route.kind in setOf(AppleMusicWebKind.ARTIST,AppleMusicWebKind.PLAYLIST) &&
        com.music.aria.ui.amsSongStorefront(track.key) == route.storefront
}

private fun tracks(
    items: List<AppleMusicWebItem>,
    market: String,
    artistReleases: List<AppleMusicWebItem> = emptyList(),
    parentAlbum: AppleMusicWebItem? = null,
): List<NativeMetadataTrack> =
    items.filter {
        it.kind == AppleMusicWebKind.SONG && it.storefront == market &&
            it.id.matches(Regex("[1-9][0-9]{0,11}")) && it.title.isNotBlank()
    }.groupBy { it.scopedId }.values.mapNotNull { group ->
        val song = group.first()
        if (group.any { it != song }) return@mapNotNull null
        val album = song.albumId?.let { albumId ->
            artistReleases.filter { it.kind == AppleMusicWebKind.ALBUM &&
                it.storefront == market && it.id == albumId &&
                it.validRoute(AppleMusicWebKind.ALBUM,market) != null }.distinct().singleOrNull()
        }
        val suppliedTitle = song.albumName?.trim()?.takeIf { it.isNotBlank() }
        val compatible = album?.takeIf { suppliedTitle == null || it.title == suppliedTitle }
        val releaseCaption = (suppliedTitle ?: compatible?.title)?.let { title ->
            listOf(title,compatible?.year().orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
        }
        // A verified album track relationship can supply missing edition metadata,
        // but must not overwrite a different, explicitly named edition for the rating.
        val verifiedStoreUrl = appleMusicWebVerifiedStoreUrl(song)
        val albumFromSongUrl = verifiedStoreUrl
            ?.let { URI(it).path.trim('/').split('/') }
            ?.takeIf { it.getOrNull(1) == "album" }?.last()
        val ratingAlbumTitle = when {
            parentAlbum != null -> parentAlbum.title.takeIf {
                (song.albumId == null || song.albumId == parentAlbum.id) &&
                    (albumFromSongUrl == null || albumFromSongUrl == parentAlbum.id) &&
                    (suppliedTitle == null || identityText(suppliedTitle) == identityText(it))
            }
            album != null && compatible == null -> null
            else -> suppliedTitle ?: compatible?.title
        }
        val ratingEvidence = AmsPreviewRatingEvidence(
            ratingAlbumTitle, song.durationMillis?.takeIf { it > 0 },
            com.music.aria.data.catalog.identity.IsrcNormalizer.normalize(song.isrc),
            song.trackNumber?.takeIf { it > 0 }, song.discNumber?.takeIf { it > 0 },
        )
        NativeMetadataTrack(key=song.scopedId,title=song.title,credit=song.artistName,
            trackNumber=song.trackNumber?.takeIf { it > 0 },discNumber=song.discNumber?.takeIf { it > 0 },
            durationMs=song.durationMillis?.takeIf { it > 0 },
            artworkUri=song.cover(),releaseCaption=releaseCaption,
            albumTitle=suppliedTitle ?: compatible?.title,
            sourceStoreUrl=verifiedStoreUrl,
            hasAudioPreview=appleMusicWebAudioPreviewUrl(song.previewUrl) != null,
            recordingIsrc=ratingEvidence.recordingIsrc, amsRatingEvidence=ratingEvidence,
            amsRatingAlbumRoute=provenAmsRatingAlbumRoute(song.scopedId,
                song.albumId?.let { "apple_music_web:$market:album:$it" }, verifiedStoreUrl))
    }

/** The source's verified fields fill the existing native genre/year caption.
 * A partial or filtered tracklist must never produce a fabricated total time.
 */
internal fun amsAlbumMetadata(
    album: AppleMusicWebItem,
    tracks: List<NativeMetadataTrack>,
    complete: Boolean,
): CanonicalAlbumFooterMetadata {
    val genre = album.genreNames.asSequence().map(String::trim).firstOrNull {
        it.isNotBlank() && !it.equals("Music",ignoreCase=true) && !it.equals("Música",ignoreCase=true)
    }
    val declaredCount = album.trackCount?.takeIf { it > 0 }
    val count = declaredCount?.takeIf { it >= tracks.size } ?: tracks.size.takeIf { complete && it > 0 }
    val total = if (complete && tracks.isNotEmpty() &&
        (declaredCount == null || declaredCount == tracks.size) &&
        tracks.all { (it.durationMs ?: 0L) > 0L })
        tracks.sumOf { it.durationMs ?: 0L } else null
    val minutes = total?.let { ((it + 30_000L) / 60_000L).coerceAtLeast(1L) }
    val summary = if (declaredCount != null && declaredCount > tracks.size) {
        "Mostrando ${tracks.size} de $declaredCount músicas"
    } else if (!complete && count == null) {
        "${tracks.size} faixas carregadas"
    } else count?.let {
        "$it ${if (it == 1) "música" else "músicas"}" +
            (minutes?.let { min -> ", $min ${if (min == 1L) "minuto" else "minutos"}" } ?: "")
    }
    return canonicalAlbumFooterMetadata(album.releaseDate,emptyList())
        .copy(summary=summary,genre=genre)
}

/** The supplemental pages were obtained from exact artist-view endpoints,
 * under the same editorial lease as the requested detail. Keep their
 * provenance tied to the artist route; no title-only crosswalk.
 */
internal data class AmsArtistShelfSnapshot(
    val artistBrowseId: String,
    val byView: Map<AppleMusicWebArtistShelf, List<AppleMusicWebItem>>,
    val incomplete: Boolean = false,
    val nextCursors: Map<AppleMusicWebArtistShelf,String> = emptyMap(),
)

internal data class AmsArtistCursor(
    val view: AppleMusicWebArtistShelf, val cursor: String,
    val visited: Set<String> = emptySet(),
)
internal data class AmsArtistPaging(
    val source: AppleMusicWebArtist,
    val supplemental: AmsArtistShelfSnapshot?,
    val pending: List<AmsArtistCursor>,
    val incomplete: Boolean = false,
    val pages: Int = 0,
) {
    val hasMore get() = pending.isNotEmpty() && pages < 40
}

private fun amsShelfCards(
    items: List<AppleMusicWebItem>, market: String,
): List<ShelfItem> = items.groupBy { it.scopedId }.values.mapNotNull { group ->
    val first = group.first()
    if (group.any { it != first }) null else first.card(AppleMusicWebKind.ALBUM,market)
}

internal fun appleMusicWebAsSharedDetail(
    requestedBrowseId: String,
    source: AppleMusicWebNativeDetail,
    incomplete: Boolean = false,
    supplemental: AmsArtistShelfSnapshot? = null,
): AppleSharedDetail? {
    val route = AppleMusicWebNativeRoute.parse(requestedBrowseId) ?: return null
    val identity = when (source) {
        is AppleMusicWebNativeDetail.Album -> source.value.identity
        is AppleMusicWebNativeDetail.Artist -> source.value.identity
        is AppleMusicWebNativeDetail.Playlist -> source.value.identity
    }
    if (identity.validRoute(route.kind,route.storefront) != route) return null
    val market = route.storefront
    return when (source) {
        is AppleMusicWebNativeDetail.Playlist -> {
            if (route.kind != AppleMusicWebKind.PLAYLIST) return null
            AppleSharedDetail(
                page=DetailPage(route.browseId,identity.title,identity.artistName.orEmpty(),
                    identity.cover(1024),UiState.Success(emptyList()),BrowseType.PLAYLIST),
                metadataTracks=source.value.tracks.flatMap { tracks(listOf(it),market) },
                sourceDeclaredTrackCount=identity.trackCount?.takeIf { it > 0 },
                releaseHeroUrl=identity.editorialTallHeroUrl,
                // Use the existing collection-header motion preference and
                // renderer; no separate playback session for playlist audio.
                releaseMotion=identity.editorialMotionUrl?.let { url ->
                    com.music.aria.data.canvas.CanvasArtwork(url=url,
                        fallbackUrl=identity.editorialMotionFallbackUrl,title=identity.title,
                        surface=com.music.aria.data.canvas.CanvasSurface.ALBUM)
                },
                notice=if (incomplete) "A lista de músicas desta playlist pode estar incompleta." else null,
                sourceStoreUrl=appleMusicWebVerifiedStoreUrl(identity),
            )
        }
        is AppleMusicWebNativeDetail.Album -> {
            if (route.kind != AppleMusicWebKind.ALBUM) return null
            val record = source.value
            val artists = record.artists.filter {
                it.validRoute(AppleMusicWebKind.ARTIST,market) != null
            }.distinctBy { it.scopedId }
            // A single positive relationship plus exact display credit is
            // required before offering album → artist navigation.
            val credit = identity.artistName.orEmpty()
            val artist = artists.singleOrNull()?.takeIf {
                credit.isNotBlank() && it.title.equals(credit,ignoreCase=true)
            }
            val evidence = supplemental?.takeIf { artist != null && it.artistBrowseId == artist.scopedId }
            val related = evidence?.byView.orEmpty().filterKeys {
                it == AppleMusicWebArtistShelf.STUDIO_ALBUMS ||
                    it == AppleMusicWebArtistShelf.SINGLES_AND_EPS
            }.values.flatten().filter {
                it.scopedId != route.browseId &&
                    it.artistName?.equals(credit,ignoreCase=true) == true &&
                    (it.artistId == null || it.artistId == artist?.id)
            }
            val cards = amsShelfCards(related,market).take(24)
            val notices = listOfNotNull(
                "A lista de faixas deste lançamento pode estar incompleta."
                    .takeIf { incomplete || record.possiblyTruncated },
                "Alguns lançamentos relacionados podem estar incompletos."
                    .takeIf { evidence?.incomplete == true },
            )
            val metadataTracks = tracks(record.tracks,market,parentAlbum=identity)
                .map { it.copy(albumTitle = identity.title) }
            val completeTracks = !incomplete && !record.possiblyTruncated &&
                metadataTracks.size == record.tracks.size
            val preparedRelease = verifiedAmsPreparedReleaseRating(record,completeTracks)
            val portable = verifiedAmsPortablePreparedRating(record, completeTracks)
            val individual = verifiedAmsIndividualReleaseRating(record, completeTracks)
            val individualRelease = individual?.copy(portable = portable)
                ?: portable?.let {
                    val folder = amsPlainFolderTitle(identity.title, credit, identity.isSingle) ?: identity.title
                    AmsIndividualReleaseRating(folder, emptyMap(), it)
                }
            // A confirmed display-only spelling difference inside this exact
            // source edition does not suppress a rating with the exact title.
            val ratingTracks = metadataTracks.map {
                if (preparedRelease != null || individualRelease?.members?.containsKey(it.key) == true ||
                    portable?.members?.containsKey(it.key) == true)
                    it.copy(amsRatingEvidence=it.amsRatingEvidence?.copy(albumTitle=identity.title))
                else it
            }
            AppleSharedDetail(
                page=DetailPage(route.browseId,identity.title,
                    listOf(credit,identity.year()).filter(String::isNotBlank).joinToString(" • "),
                    identity.cover(1024),UiState.Success(emptyList()),BrowseType.ALBUM,
                    sections=if (cards.isEmpty()) emptyList() else listOf(HomeShelf("Mais do artista",cards))),
                metadataTracks=ratingTracks,
                sourceDeclaredTrackCount=identity.trackCount?.takeIf { it > 0 },
                sourceAlbumMetadata=amsAlbumMetadata(identity,metadataTracks,completeTracks),
                amsPreparedReleaseRating=preparedRelease,
                amsIndividualReleaseRating=individualRelease,
                releaseHeroUrl=identity.editorialTallHeroUrl,
                releaseMotion=identity.editorialMotionUrl?.let { url ->
                    com.music.aria.data.canvas.CanvasArtwork(url=url,
                        fallbackUrl=identity.editorialMotionFallbackUrl,title=identity.title,
                        artist=identity.artistName,album=identity.title,
                        surface=com.music.aria.data.canvas.CanvasSurface.ALBUM)
                },
                albumArtistBrowseId=artist?.scopedId,
                albumArtistDisplayName=artist?.title,
                notice=notices.joinToString(" ").takeIf { it.isNotBlank() },
                sourceStoreUrl=appleMusicWebVerifiedStoreUrl(identity),
            )
        }
        is AppleMusicWebNativeDetail.Artist -> {
            if (route.kind != AppleMusicWebKind.ARTIST) return null
            val record = source.value
            // The source's exact full-albums and singles views determine
            // the editorial group. Conflicting memberships stay unresolved.
            val evidence = supplemental?.takeIf { it.artistBrowseId == route.browseId }
            val byCategory = linkedMapOf(
                "Álbuns" to amsShelfCards(record.albums,market),
                "Singles e EPs" to amsShelfCards(record.singlesAndEps,market),
                "Álbuns ao vivo" to amsShelfCards(evidence?.byView?.get(AppleMusicWebArtistShelf.LIVE_ALBUMS).orEmpty(),market),
                "Coletâneas" to amsShelfCards(evidence?.byView?.get(AppleMusicWebArtistShelf.COMPILATIONS).orEmpty(),market),
            )
            val conflicts = byCategory.values.flatten().groupBy { it.browseId }
                .filterValues { it.size > 1 }.keys
            val ambiguous = byCategory.values.flatten().filter { it.browseId in conflicts }
                .groupBy { it.browseId }.values.mapNotNull { group ->
                    group.first().takeIf { first -> group.all { it == first } }
                }
            val shelves = buildList {
                fun addShelf(title: String, cards: List<ShelfItem>) {
                    if (cards.isNotEmpty()) add(HomeShelf(title,cards))
                }
                byCategory.forEach { (title,cards) ->
                    addShelf(title,cards.filterNot { it.browseId in conflicts })
                }
                addShelf("Outros lançamentos",ambiguous)
                addShelf("Playlists",record.artistPlaylists.groupBy { it.scopedId }.values.mapNotNull { group ->
                    group.first().takeIf { first -> group.all { it == first } }
                        ?.card(AppleMusicWebKind.PLAYLIST,market)
                })
                addShelf("Com participação em",amsShelfCards(
                    evidence?.byView?.get(AppleMusicWebArtistShelf.APPEARS_ON).orEmpty(),market)
                    .filterNot { card -> byCategory.values.any { rows -> rows.any { it.browseId == card.browseId } } })
                addShelf("Álbuns essenciais",record.featuredAlbums.mapNotNull {
                    it.card(AppleMusicWebKind.ALBUM,market)
                }.distinctBy { it.browseId })
                addShelf("Artistas semelhantes",record.similarArtists.filterNot { it.scopedId == route.browseId }
                    .mapNotNull { it.card(AppleMusicWebKind.ARTIST,market) }.distinctBy { it.browseId })
            }
            AppleSharedDetail(
                page=DetailPage(route.browseId,identity.title,"Artista",identity.cover(1024),
                    UiState.Success(emptyList()),BrowseType.ARTIST,sections=shelves),
                metadataTracks=tracks(record.topSongs,market,record.albums + record.singlesAndEps +
                    record.featuredAlbums + listOfNotNull(record.latestRelease)).take(20),
                sourceArtistTracksRanked=true,
                amsArtistPaging=AmsArtistPaging(record,evidence,
                    (record.nextCursors + evidence?.nextCursors.orEmpty()).map { (view,cursor) ->
                        AmsArtistCursor(view,cursor)
                    },incomplete),
                artistHeroUrl=identity.cover(1024),
                featuredRelease=record.latestRelease?.card(AppleMusicWebKind.ALBUM,market),
                notice=if (incomplete || record.unresolvedShelves.isNotEmpty() || evidence?.incomplete == true)
                    "Algumas seções deste artista podem estar incompletas." else null,
                sourceStoreUrl=appleMusicWebVerifiedStoreUrl(identity),
            )
        }
    }
}
