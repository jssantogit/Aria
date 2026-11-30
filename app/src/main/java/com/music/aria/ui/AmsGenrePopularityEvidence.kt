package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl

private fun amsGenreIdentityAlbum(card: ShelfItem, market: String): String? {
    val song = card.browseId ?: return null
    if (amsSongStorefront(song) != market) return null
    val url = appleMusicWebVerifiedRouteUrl(card.appleStoreUrl, song) ?: return null
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
    val fields = uri.path.trim('/').split('/')
    if (fields.firstOrNull() != market || fields.getOrNull(1) != "album") return null
    val id = "itunes:$market:album:${fields.last()}"
    return id.takeIf { AppleCatalogBrowseRoute.parse(it)?.kind == ItunesCatalogItemType.ALBUM }
}

internal fun amsGenreIdentityAlbumIds(market: String, shelves: List<HomeShelf>): Set<String> =
    shelves.filter { it.catalogRole == CatalogShelfRole.GENRE_STYLE_SONGS }
        .flatMap { it.items }.mapNotNull { amsGenreIdentityAlbum(it, market) }.toSet()

/**
 * AMS supplies its own exact genre membership. An independently reconciled
 * iTunes track may supply a recording MBID only when the SAME storefront,
 * Apple song ID, official album URL and credits agree. Never reuse iTunes'
 * genre labels as AMS membership or transfer preview/playback permission.
 */
internal fun amsGenreRecordingEvidence(
    market: String,
    shelves: List<HomeShelf>,
    verifiedAppleTracks: List<NativeGenreRecordingEvidence>,
): List<NativeGenreRecordingEvidence> {
    val byTrack = verifiedAppleTracks.filter { it.provider == BuiltInProviderKeys.ITUNES }
        .groupBy { it.nativeTrackId }
    return shelves.filter { it.catalogRole == CatalogShelfRole.GENRE_STYLE_SONGS }
        .flatMap { it.items }.groupBy { it.browseId }.values.mapNotNull { cards ->
            val card = cards.distinct().singleOrNull() ?: return@mapNotNull null
            val songId = card.browseId ?: return@mapNotNull null
            if (amsSongStorefront(songId) != market || card.videoId != null ||
                card.title.isBlank() || card.subtitle.isBlank()) return@mapNotNull null
            val appleAlbumId = amsGenreIdentityAlbum(card, market) ?: return@mapNotNull null
            val appleTrackId = "itunes:$market:track:${songId.substringAfterLast(':')}"
            val proof = byTrack[appleTrackId]?.distinct()?.singleOrNull() ?: return@mapNotNull null
            if (proof.nativeAlbumId != appleAlbumId ||
                AppleCatalogBrowseRoute.parse(appleAlbumId)?.kind != ItunesCatalogItemType.ALBUM ||
                proof.title != card.title || proof.artist != card.subtitle) return@mapNotNull null
            NativeGenreRecordingEvidence(
                BuiltInProviderKeys.APPLE_MUSIC_WEB, songId, proof.recordingMbid,
                card.title, card.subtitle, "apple_music_web:$market:album:${appleAlbumId.substringAfterLast(':')}",
            )
        }
}

/** Preserve the actual authorized AMS card, including its artwork and preview
 * flags; a metrics result cannot fabricate a new card or its permissions. */
internal fun amsGenrePopularityShelf(
    shelves: List<HomeShelf>,
    ranked: List<NativeGenreRankedRecording>,
): HomeShelf? {
    val cards = shelves.filter { it.catalogRole == CatalogShelfRole.GENRE_STYLE_SONGS }
        .flatMap { it.items }.groupBy { it.browseId }
    val ordered = ranked.mapNotNull { entry ->
        val recording = entry.recording
        if (recording.provider != BuiltInProviderKeys.APPLE_MUSIC_WEB) return@mapNotNull null
        cards[recording.nativeTrackId]?.distinct()?.singleOrNull()?.takeIf {
            it.title == recording.title && it.subtitle == recording.artist
        }
    }.distinctBy { it.browseId }
    return ordered.takeIf { it.isNotEmpty() }?.let {
        HomeShelf("Músicas populares", it, catalogRole = CatalogShelfRole.GENRE_POPULAR_SONGS)
    }
}
