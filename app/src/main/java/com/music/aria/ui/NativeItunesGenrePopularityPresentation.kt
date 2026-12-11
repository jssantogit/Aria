package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys

/** A track retains its own browse ID; the independently verified collection
 * is the explicit detail destination, never inferred from the track ID. */
internal fun nativeItunesGenreAlbumRoute(
    recording: NativeGenreRecordingEvidence,
): String? {
    if (recording.provider != BuiltInProviderKeys.ITUNES ||
        recording.title.isBlank() || recording.artist.isBlank()) return null
    val track = AppleCatalogBrowseRoute.parse(recording.nativeTrackId)
        ?.takeIf { it.kind == ItunesCatalogItemType.TRACK } ?: return null
    val album = AppleCatalogBrowseRoute.parse(recording.nativeAlbumId)
        ?.takeIf { it.kind == ItunesCatalogItemType.ALBUM && it.storefront == track.storefront }
        ?: return null
    return "itunes:${album.storefront}:album:${album.id}"
}

internal fun nativeItunesGenrePopularityShelf(
    ranked: List<NativeGenreRankedRecording>,
): HomeShelf? {
    val cards = ranked.mapNotNull { entry ->
        val recording = entry.recording
        nativeItunesGenreAlbumRoute(recording) ?: return@mapNotNull null
        ShelfItem(
            title = recording.title, subtitle = recording.artist,
            thumbnailUrl = null, videoId = null, browseId = recording.nativeTrackId,
        )
    }.distinctBy { it.browseId }
    return cards.takeIf { it.isNotEmpty() }?.let {
        HomeShelf("Músicas populares", it, catalogRole = CatalogShelfRole.GENRE_POPULAR_SONGS)
    }
}

/** Click resolution must use the currently authorized ranking and the exact
 * card that was rendered, not a track ID supplied by an old shelf. */
internal fun nativeItunesGenrePopularityClick(
    item: ShelfItem,
    ranked: List<NativeGenreRankedRecording>,
): NativeGenreRecordingEvidence? {
    val recording = ranked.filter { it.recording.nativeTrackId == item.browseId }
        .singleOrNull()?.recording ?: return null
    if (nativeItunesGenreAlbumRoute(recording) == null ||
        item.title != recording.title || item.subtitle != recording.artist) return null
    return recording
}
