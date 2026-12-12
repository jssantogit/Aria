package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.music.aria.data.settings.LibrarySort
import com.music.aria.data.settings.LibraryViewType
import kotlinx.coroutines.flow.StateFlow

/**
 * What the shared pages — Home, Explore, Library, Search and the rows they are
 * built from — need from the app around them: a handful of the user's settings
 * and which tracks are on disk. The phone answers from `AppSettings` and
 * `Downloads`, the desktop from its own stores; the pages read the same values
 * either way. Installed once at start, beside [com.music.aria.ui.player.PlayerPlatform].
 */
interface AppUiHost {
    /** Optional local diagnostic hook; the host must sanitize identities before recording. */
    fun catalogArtworkObservationEnabled(): Boolean = false
    fun observeCatalogArtwork(route: String?, declared: String?, requested: String?, stage: String, layout: String) = Unit

    /** A swipe on a track row plays it next rather than adding it to the end of the queue. */
    val swipeToPlayNext: StateFlow<Boolean>

    /** Home's Recents shelf as a paged list of rows or as a row of cards. */
    val homeRecentsViewType: StateFlow<LibraryViewType>

    fun setHomeRecentsViewType(value: LibraryViewType)

    /** Playlist browse ids pinned to the front of the Library's Playlists shelf, in pin order. */
    val pinnedPlaylists: StateFlow<List<String>>

    /** How a Library "Show all" grid is ordered. */
    val librarySort: StateFlow<LibrarySort>

    /** Video ids of the tracks already downloaded, for the mark on their rows. */
    @Composable
    fun downloadedIds(): Set<String>
}

object AppUi {
    @Volatile
    private var installed: AppUiHost? = null

    fun install(host: AppUiHost) {
        installed = host
    }

    val host: AppUiHost
        get() = checkNotNull(installed) { "AppUi.install was not called" }

    /** Optional read for source-independent row previews and isolated UI tests.
     * Runtime still installs the real host before the Library is shown. */
    val hostOrNull: AppUiHost? get() = installed
}

/**
 * Whether the feeds answer a pull at the top with a refresh.
 *
 * On a phone that is a drag with a finger. A window has no such gesture — only
 * the mouse wheel, which scrolling up past the top of a page would turn into a
 * refresh nobody asked for — so the desktop switches it off.
 */
val LocalPullToRefreshEnabled = staticCompositionLocalOf { true }

/**
 * Platform-hosted motion preference for shared Compose components.
 * Android provides AppSettings.reduceAnimation once at the root; other hosts
 * can provide their own preference. Defaults to normal motion in previews.
 */
val LocalReduceAnimations = staticCompositionLocalOf { false }
