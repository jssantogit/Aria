package com.music.aria.data.catalog.provider.youtubemusic

import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderKey

internal data class YouTubeMusicArtistRef(
    val name: String,
    val browseId: String? = null,
)

internal data class YouTubeMusicAlbumRef(
    val title: String,
    val browseId: String? = null,
)

/**
 * Public YouTube Music catalog item. Identifiers are strictly scoped to
 * `youtube_music:<storefront>:<kind>:<nativeId>` and never promoted to MBIDs
 * or synthetic canonical identities.
 */
internal data class YouTubeMusicItem(
    val kind: YouTubeMusicKind,
    val id: String,
    val market: String,
    val title: String,
    val artists: List<YouTubeMusicArtistRef> = emptyList(),
    val album: YouTubeMusicAlbumRef? = null,
    val releaseType: YouTubeMusicReleaseType = YouTubeMusicReleaseType.UNKNOWN,
    val releaseYear: Int? = null,
    val durationMs: Long? = null,
    val artworkUrl: String? = null,
    val explicit: Boolean = false,
    val subtitle: String? = null,
    val sourcePosition: Int? = null,
    val musicVideoType: String? = null,
) {
    val scopedId: String get() = "youtube_music:$market:${kind.identityType}:$id"
    val storeUrl: String
        get() = when (kind) {
            YouTubeMusicKind.SONG -> "https://music.youtube.com/watch?v=$id"
            YouTubeMusicKind.PLAYLIST, YouTubeMusicKind.RADIO -> "https://music.youtube.com/playlist?list=$id"
            YouTubeMusicKind.ARTIST -> "https://music.youtube.com/channel/$id"
            YouTubeMusicKind.ALBUM -> "https://music.youtube.com/browse/$id"
        }
}

internal data class YouTubeMusicPage(
    val items: List<YouTubeMusicItem>,
    val page: Int,
    val hasMore: Boolean,
    val nextCursor: String? = null,
    val filteredVideoCount: Int = 0,
    /** Physical recording rows, including excluded videos and unknown entries. */
    val rawPositionCount: Int = 0,
)

internal data class YouTubeMusicShelf(
    val title: String,
    val items: List<YouTubeMusicItem>,
    val browseId: String? = null,
    val params: String? = null,
    val continuation: String? = null,
    val filteredVideoCount: Int = 0,
)

internal data class YouTubeMusicHomePage(
    val shelves: List<YouTubeMusicShelf>,
    val continuation: String? = null,
)

internal data class YouTubeMusicMoodCategory(
    val sectionTitle: String,
    val title: String,
    val params: String,
    val stripeColor: Long? = null,
)

internal data class YouTubeMusicSearchSuggestion(
    val text: String,
    val query: String,
)

internal data class YouTubeMusicBrowseLink(
    val browseId: String,
    val params: String? = null,
)

internal data class YouTubeMusicArtistPage(
    val id: String,
    val market: String,
    val name: String,
    val description: String? = null,
    val artworkUrl: String? = null,
    val subscribersText: String? = null,
    val topSongs: List<YouTubeMusicItem> = emptyList(),
    val albums: List<YouTubeMusicItem> = emptyList(),
    val singlesAndEps: List<YouTubeMusicItem> = emptyList(),
    val relatedArtists: List<YouTubeMusicItem> = emptyList(),
    val shelves: List<YouTubeMusicShelf> = emptyList(),
    val allSongsLink: YouTubeMusicBrowseLink? = null,
    val allAlbumsLink: YouTubeMusicBrowseLink? = null,
    val allSinglesLink: YouTubeMusicBrowseLink? = null,
)

internal data class YouTubeMusicCollectionPage(
    val kind: YouTubeMusicKind,
    val id: String,
    val market: String,
    val title: String,
    val subtitle: String? = null,
    val artworkUrl: String? = null,
    val releaseType: YouTubeMusicReleaseType = YouTubeMusicReleaseType.UNKNOWN,
    val releaseYear: Int? = null,
    val artists: List<YouTubeMusicArtistRef> = emptyList(),
    val tracks: List<YouTubeMusicItem> = emptyList(),
    val continuation: String? = null,
    val filteredVideoCount: Int = 0,
    val rawPositionCount: Int = 0,
)

internal data class YouTubeMusicWatchPlaylist(
    val playlistId: String,
    val seedVideoId: String?,
    val tracks: List<YouTubeMusicItem>,
    val continuation: String? = null,
    val lyricsBrowseId: String? = null,
    val relatedBrowseId: String? = null,
    val filteredVideoCount: Int = 0,
)

internal data class YouTubeMusicCatalogResponse<out T>(
    val provider: ProviderKey,
    val capability: ProviderCapability,
    val storefront: String,
    val outcome: YouTubeMusicOutcome<T>,
)
