package com.music.aria.ui.screens

import com.music.aria.ui.components.contextClick
import com.music.aria.ui.theme.appleMusicKeyColor
import com.music.aria.ui.theme.ariaAccentColor
import com.music.aria.ui.AppUi
import com.music.aria.sharedui.resources.*
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.DrawableResource
import androidx.compose.foundation.Image
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import com.music.aria.ui.components.longPressMenuClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import com.music.aria.ui.components.ShelfRow
import com.music.aria.ui.components.ResilientAppleCover
import com.music.aria.ui.components.appleVerifiedCdnCoverFallbackUrl
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import com.music.aria.ui.icons.PlaylistEditorIcons
import androidx.compose.material.icons.rounded.Storage
import com.music.aria.ui.icons.AriaIcons
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import com.music.aria.data.model.CARD_ART_PX
import com.music.aria.data.model.HEADER_ART_PX
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ROW_ART_PX
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.Song
import com.music.aria.playback.PlaybackPosition
import com.music.aria.data.model.UiState
import java.util.Locale
import com.music.aria.data.model.artworkAt
import com.music.aria.data.settings.LibraryViewType
import com.music.aria.ui.components.HERO_CARD_RATIO
import com.music.aria.ui.components.MessageState
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.components.RowMoreButton
import com.music.aria.ui.components.NativeCompactOverflowMenu
import com.music.aria.ui.components.NativeCompactMenuItem
import com.music.aria.ui.components.PullToRefresh
import com.music.aria.ui.components.SHELF_CARD_WIDTH
import com.music.aria.ui.components.NativeMediaCardMetrics
import com.music.aria.ui.components.NativePageHeaderMetrics
import com.music.aria.ui.components.SearchPlayingBars
import com.music.aria.ui.components.feedSkeleton
import com.music.aria.ui.components.recentlyPlayedSkeleton
import com.music.aria.ui.components.heroCardWidth
import com.music.aria.ui.components.thumbnailBorder
import com.music.aria.ui.components.trackColumnWidth
import com.music.aria.ui.performance.RuntimePerformanceUiContext
import com.music.aria.ui.player.MeshGradientBackground
import com.music.aria.ui.player.MeshPalette

/**
 * A 100px Search API thumbnail is fine for a 52dp list row, but never for a
 * full-bleed editorial hero or album-sized square. The Apple CDN's larger
 * URL is produced only after Android verified its actual dimensions; do not
 * upscale the original to hide a pending/failing probe.
 *
 * This is presentation only. It does not grant identity to any artwork URL.
 */
fun appleProminentArtworkOrNull(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val uri = try { java.net.URI(url) } catch (_: Exception) { return null }
    val host = uri.host?.lowercase(java.util.Locale.ROOT) ?: return url
    if (host != "mzstatic.com" && !host.endsWith(".mzstatic.com")) return url
    val match = Regex(
        """/(\d{2,4})x(\d{2,4})(?:bb|-[0-9]{2,3})\.(?:jpe?g|png|webp)$""",
        RegexOption.IGNORE_CASE,
    ).find(uri.path.orEmpty()) ?: return null
    val width = match.groupValues[1].toIntOrNull() ?: return null
    val height = match.groupValues[2].toIntOrNull() ?: return null
    return url.takeIf { width >= 600 && height >= 600 }
}

/** AMS publishes its own CDN variant (including editorial crop/quality suffixes).
 * The iTunes resolution-promotion guard must not erase it. Do not upgrade or
 * rewrite the URL; only accept the exact HTTPS Apple CDN resource. */
internal fun nativeShelfArtworkModel(browseId: String?, url: String?): String? {
    if (browseId?.startsWith("apple_music_web:") != true) return appleProminentArtworkOrNull(url)
    if (url.isNullOrBlank() || url.length > 3000 || '{' in url || '}' in url) return null
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
    val host = uri.host?.lowercase(java.util.Locale.ROOT) ?: return null
    return url.takeIf { uri.scheme.equals("https",ignoreCase=true) && uri.userInfo == null &&
        (host == "mzstatic.com" || host.endsWith(".mzstatic.com")) &&
        uri.port in listOf(-1,443) && !uri.path.isNullOrBlank() }
}

/** Home and other landing pages share one measured large-title baseline. */

/**
 * Home intentionally raises its large heading. Explore genre details have an
 * independent floating Back control, so they must use the FULL top-bar inset
 * instead of lifting the heading under that control.
 */
internal fun homeTitleTopInset(
    topBarInset: Dp,
    reserveFloatingBackSpace: Boolean,
): Dp = if (reserveFloatingBackSpace) {
    // Pushed categories share the heading Y of the native Library category:
    // safe chrome inset + resting action offset + the 8dp Text inner margin.
    topBarInset.coerceAtLeast(0.dp) + NativePageHeaderMetrics.pushedTitleClearance
} else rootLandingTitleListTopInset(topBarInset, titleInnerTop = 8.dp)

private const val RECENTS_TITLE = "Recents"
private const val RECENT_TRACKS_PER_COLUMN = 4

/**
 * A Home shelf's semantic role must not depend on loading order. Listening
 * history has cover art plus captions outside the covers, unlike an editorial
 * hero with its title over artwork. It may be first or follow another shelf.
 */
internal enum class HomeShelfPresentation {
    RECENT_COVERS, EDITORIAL_HERO, SQUARE_SHELF,
}

internal fun homeShelfPresentation(
    shelfTitle: String,
    index: Int,
    firstIsHero: Boolean,
): HomeShelfPresentation = when {
    shelfTitle.trim().equals(RECENTS_TITLE, ignoreCase = true) ->
        HomeShelfPresentation.RECENT_COVERS
    index == 0 && firstIsHero -> HomeShelfPresentation.EDITORIAL_HERO
    else -> HomeShelfPresentation.SQUARE_SHELF
}

/** Country charts and category navigation cannot consume the release hero.
 * Do not move shelves or alter provider ordering to obtain this layout. */
internal fun catalogEditorialHeroIndex(shelves: List<HomeShelf>, enabled: Boolean): Int? {
    if (!enabled || shelves.firstOrNull()?.title?.trim()?.equals(RECENTS_TITLE, ignoreCase = true) == true)
        return null
    val releaseRoles = setOf(
        CatalogShelfRole.HOME_RELEASES, CatalogShelfRole.HOME_NEW_THIS_WEEK,
        CatalogShelfRole.GENRE_RELEASES,
    )
    fun suitable(shelf: HomeShelf): Boolean = shelf.items.isNotEmpty() &&
        catalogShelfLayout(shelf.catalogRole, shelf.items.size) == CatalogShelfLayout.STANDARD &&
        shelf.items.none { homeShelfUsesArtistPortrait(it.browseId) || catalogChartTile(it.browseId) != null }
    val index = shelves.indexOfFirst { it.catalogRole in releaseRoles && suitable(it) }
    if (index >= 0) return index
    // Preserve pre-existing untyped non-catalog feeds, not typed music charts.
    return 0.takeIf { shelves.firstOrNull()?.let { it.catalogRole == null && suitable(it) &&
        it.items.none { card -> card.browseId.orEmpty().startsWith("catalog:GENRE:") } } == true }
}

internal fun List<ShelfItem>.playingItemMatcher(song: Song?): (ShelfItem) -> Boolean {
    song ?: return { false }
    // The card that was played, when the shelf holds it, and only that one —
    // see [com.music.aria.data.model.playingRowMatcher], which rows use.
    if (any { it.videoId == song.videoId }) return { it.videoId == song.videoId }
    val byName = firstOrNull { it.videoId != null && it.title == song.title && it.subtitle == song.artist }
        ?: return { false }
    return { it == byName }
}

/** Construct only exact, typed official source links. Never use free-form
 * browse IDs as URLs or route a release to a different Master. */
internal fun discogsAttributionUrlFor(browseId: String?): String? {
    val route = browseId.orEmpty()
    val entity = Regex("discogs:(artist|release):([1-9][0-9]{0,11})").matchEntire(route)
    if (entity != null) return "https://www.discogs.com/${entity.groupValues[1]}/${entity.groupValues[2]}"
    // Genre recording routes identify a position on an exact Discogs Release.
    // Discogs has no independent recording page for this internal route.
    val track = Regex(
        "discogs:genre-recording:([1-9][0-9]{0,11}):(?:(?:[1-9]|1[0-9]|2[0-4])|[1-8]-(?:[1-9]|1[0-9]|2[0-4])|[A-P](?:[1-9]|1[0-9]|2[0-4]))",
    ).matchEntire(route) ?: return null
    return "https://www.discogs.com/release/${track.groupValues[1]}"
}

@Composable
fun DiscogsSourceAttribution(
    browseId: String?,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val url = discogsAttributionUrlFor(browseId) ?: return
    val handler = LocalUriHandler.current
    Text(
        text = "Data provided by Discogs.",
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = modifier.clickable { runCatching { handler.openUri(url) } }
            .padding(vertical = 4.dp),
    )
}

/** Volatile display-only proof; callbacks retain the original ShelfItem. */
data class EditorialShelfArtwork(
    val artworkUrl: String,
    val storeUrl: String,
    val badgeUrl: String,
)

internal val LocalEditorialShelfArtwork =
    compositionLocalOf<Map<String, EditorialShelfArtwork>> { emptyMap() }

/** Display-only artwork; its resolver never modifies the card used for actions. */
internal val LocalAmsSupplementalArtwork =
    compositionLocalOf<@Composable (ShelfItem) -> String?> { { null } }

internal val LocalCatalogResolvedArtwork =
    compositionLocalOf<@Composable (String?, String?) -> String?> { { _, _ -> null } }

internal fun editorialShelfArtworkFor(
    browseId: String?,
    artwork: Map<String, EditorialShelfArtwork>,
): EditorialShelfArtwork? {
    if (browseId == null || !browseId.matches(Regex("discogs:release:[1-9][0-9]{0,11}")))
        return null
    return artwork[browseId]?.takeIf {
        appleProminentArtworkOrNull(it.artworkUrl) != null
    }
}

@Composable
private fun EditorialShelfArtworkBadge(proof: EditorialShelfArtwork, modifier: Modifier) {
    val handler = LocalUriHandler.current
    AsyncImage(
        model = proof.badgeUrl,
        contentDescription = "Abrir produto na Apple",
        contentScale = ContentScale.Fit,
        modifier = modifier.width(92.dp).height(28.dp)
            .clickable { runCatching { handler.openUri(proof.storeUrl) } },
    )
}

/** A late Coil success from an older card must never authorize a new badge. */
internal fun editorialShelfArtworkLoaded(
    proof: EditorialShelfArtwork,
    loadedModel: Any?,
): Boolean = com.music.aria.ui.components
    .appleVerifiedAssetLoadMatches(proof.artworkUrl, loadedModel)

/** Keep the official product badge coupled to an actually loaded cover.
 * If both CDN attempts fail, leave the honest native fallback without a badge.
 * Load state belongs to this exact card/proof, never the source ShelfItem. */
@Composable
internal fun EditorialShelfCardFrame(
    item: ShelfItem,
    modifier: Modifier,
    content: @Composable (((AsyncImagePainter.State) -> Unit)?) -> Unit,
) {
    val proof = editorialShelfArtworkFor(item.browseId, LocalEditorialShelfArtwork.current)
    var loaded by remember(item.browseId, proof) { mutableStateOf(false) }
    Column(modifier) {
        content(if (proof == null) null else { state ->
            loaded = state is AsyncImagePainter.State.Success &&
                editorialShelfArtworkLoaded(proof, state.result.request.data)
        })
        DiscogsSourceAttribution(item.browseId)
        if (proof != null && loaded) {
            EditorialShelfArtworkBadge(proof, Modifier.padding(top = 4.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: UiState<List<HomeShelf>>,
    listState: LazyListState,
    /** The tapped item and the recommendation shelf it came from. */
    onItemClick: (ShelfItem, String) -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    /** The page's heading, or null for none — the desktop's pages carry no heading. */
    title: String?,
    onBack: (() -> Unit)? = null,
    headerActions: List<HomeHeaderAction> = emptyList(),
    signedIn: Boolean = true,
    onSignIn: (() -> Unit)? = null,
    /**
     * Holding a card rather than tapping it. Every card on the feed answers,
     * whichever kind it is: the caller reads the item the same way it does for
     * a tap, so a track card opens the track menu and a card that points at a
     * collection opens the album / playlist one.
     */
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    // Explore doesn't page — only Home has a continuation worth following.
    onLoadMore: (() -> Unit)? = null,
    loadingMore: Boolean = false,
    recentlyPlayedLoading: Boolean = false,
    /**
     * Whether the feed's first shelf gets the big full-bleed cards. The phone
     * leads with them; on a window as wide as a desktop's they are posters, so
     * there every shelf is the ordinary row.
     */
    leadHero: Boolean = true,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    /** The live Media3 playhead (including a position restored from a real queue snapshot). */
    continuePosition: PlaybackPosition? = null,
    continueDurationMs: Long = 0L,
    /** Resume the *existing* player; never manufacture a Song or a new queue. */
    onContinue: ((String) -> Unit)? = null,
    /** Native account access while the floating Home actions are hidden. */
    headerTrailing: (@Composable () -> Unit)? = null,
    /** Compatibility only: editorial status must not create a visible shelf. */
    @Suppress("UNUSED_PARAMETER") publicPlaylistNotice: String? = null,
    /** Pushed Explore categories keep the full inset below the floating Back. */
    reserveFloatingBackSpace: Boolean = false,
    /** Genre/subgenre navigation is a square-card shelf, never the hero. */
    categoryNavigationShelf: HomeShelf? = null,
    /** Verified external source attribution, not a fabricated catalog card. */
    editorialAttribution: Pair<String, String>? = null,
    /** Verified supplemental Home/genre shelves share native horizontal paging. */
    onAdditionalGenrePage: (() -> Unit)? = null,
    editorialArtwork: Map<String, EditorialShelfArtwork> = emptyMap(),
    modulePagingRoles: Set<CatalogShelfRole> = emptySet(),
    onModuleRowEnd: ((CatalogShelfRole) -> Unit)? = null,
    shelfIdentityScope: String? = null,
    /** Preserve semantic shelf identity for catalog navigation, independent of its visible label. */
    onShelfItemClick: ((ShelfItem, HomeShelf) -> Unit)? = null,
    onShelfItemLongPress: ((ShelfItem, HomeShelf) -> Unit)? = null,
    catalogArtwork: @Composable (String?, String?) -> String? = { _, _ -> null },
    amsArtwork: @Composable (ShelfItem) -> String? = { null },
    expandedShelf: CatalogShelfExpansionKey? = null,
    onExpandedShelfChange: ((CatalogShelfExpansionKey?) -> Unit)? = null,
    indexedPagingKeys: Set<String> = emptySet(),
    onIndexedPage: ((String) -> Unit)? = null,
) {
    val recentsViewType by AppUi.host.homeRecentsViewType.collectAsStateWithLifecycle()
    val sourceUriHandler = LocalUriHandler.current
    val continueHeading = stringResource(Res.string.shelf_continue_listening)
    val resumeLabel = stringResource(Res.string.shelf_resume_from)
    // Read the rapidly changing playhead only in Home's own Compose scope.
    // Never pass positionMs up through AriaApp: that invalidates every tab.
    val pausedResumePosition = if (!isPlaying && onContinue != null)
        continuePosition?.positionMs ?: 0L else 0L
    val continueShelf = remember(
        currentSong, isPlaying, pausedResumePosition, continueDurationMs,
        onContinue != null, continueHeading, resumeLabel,
    ) {
        if (onContinue == null) null else canonicalContinueListeningShelf(
            currentSong, isPlaying, pausedResumePosition, continueDurationMs,
            heading = continueHeading, resumeLabel = resumeLabel,
        )
    }

    if (RuntimePerformanceUiContext.enabled) {
        val runtimePerformanceOwner = remember { Any() }
        DisposableEffect(runtimePerformanceOwner) {
            RuntimePerformanceUiContext.enter(
                runtimePerformanceOwner,
                if (listState.isScrollInProgress) "home_scroll" else "home",
            )
            onDispose { RuntimePerformanceUiContext.leave(runtimePerformanceOwner) }
        }
        LaunchedEffect(listState, runtimePerformanceOwner) {
            snapshotFlow { listState.isScrollInProgress }
                .collect { scrolling ->
                    RuntimePerformanceUiContext.update(
                        runtimePerformanceOwner,
                        if (scrolling) "home_scroll" else "home",
                    )
                }
        }
    }

    if (expandedShelf != null && onExpandedShelfChange != null) {
        val live = (state as? UiState.Success)?.data.orEmpty() + listOfNotNull(categoryNavigationShelf)
        val shelf = resolveCatalogShelfExpansion(live, expandedShelf)
        if (shelf == null) {
            // Never retain cards from a revoked or replaced catalog snapshot.
            LaunchedEffect(expandedShelf) { onExpandedShelfChange(null) }
        } else {
            if (expandedShelf.title != shelf.title) {
                LaunchedEffect(expandedShelf, shelf.title) {
                    onExpandedShelfChange(expandedShelf.copy(title = shelf.title))
                }
            }
            val safePaging = homeUnambiguousModulePagingRoles(live, modulePagingRoles)
            val role = shelf.catalogRole
            CompositionLocalProvider(LocalCatalogResolvedArtwork provides catalogArtwork,
                LocalAmsSupplementalArtwork provides amsArtwork) {
            CatalogExpandedShelfPage(
                shelf = shelf,
                contentPadding = contentPadding,
                editorialArtwork = editorialArtwork,
                currentSong = currentSong,
                isPlaying = isPlaying,
                onItemClick = { item ->
                    if (onShelfItemClick != null) onShelfItemClick(item, shelf)
                    else onItemClick(item, shelf.title)
                },
                onItemLongPress = if (onShelfItemLongPress != null || onItemLongPress != null) {
                    { item ->
                        if (onShelfItemLongPress != null) onShelfItemLongPress(item, shelf)
                        else onItemLongPress?.invoke(item)
                    }
                } else null,
                onLoadMore = when {
                    shelf.moreBrowseId in indexedPagingKeys && onIndexedPage != null -> ({ onIndexedPage(requireNotNull(shelf.moreBrowseId)) })
                    role != null && role in safePaging && onModuleRowEnd != null -> ({ onModuleRowEnd(role) })
                    shelf.title == "Mais do gênero" || shelf.title == "Mais do catálogo" -> onAdditionalGenrePage
                    else -> null
                },
                modifier = modifier,
            )
            }
            return
        }
    }

    PullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            // The three landing-page titles share one visual baseline
            // while content below them clears the floating top controls.
            contentPadding = if (title != null) {
                PaddingValues(
                    top = homeTitleTopInset(
                        contentPadding.calculateTopPadding(),
                        reserveFloatingBackSpace = reserveFloatingBackSpace,
                    ),
                    bottom = contentPadding.calculateBottomPadding(),
                )
            } else {
                contentPadding
            },
        ) {
            if (title != null) {
                item(key = "home-title") {
                    HomeTitle(
                        title = title,
                        actions = headerActions,
                        onBack = onBack,
                        trailing = headerTrailing,
                        pushedCategory = reserveFloatingBackSpace,
                    )
                }
            }
            when (state) {
                is UiState.Loading -> {
                    if (recentlyPlayedLoading) {
                        recentlyPlayedSkeleton(listLayout = recentsViewType == LibraryViewType.LIST)
                        // Recents owns the leading layout while its request is
                        // pending, so the feed behind it starts with ordinary
                        // shelf placeholders rather than another hero card.
                        feedSkeleton(firstIsHero = false)
                    } else {
                        feedSkeleton(firstIsHero = leadHero)
                    }
                    categoryNavigationShelf?.let { categoryShelf ->
                        item(key = "genre-navigation-loading") {
                            Shelf(
                                shelf = categoryShelf,
                                onItemClick = { onItemClick(it, categoryShelf.title) },
                            )
                        }
                    }
                }
                is UiState.Error -> {
                    item {
                        MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
                    }
                    categoryNavigationShelf?.let { categoryShelf ->
                        item(key = "genre-navigation-error") {
                            Shelf(
                                shelf = categoryShelf,
                                onItemClick = { onItemClick(it, categoryShelf.title) },
                            )
                        }
                    }
                }
                is UiState.Success -> {
                    // An already populated feed shows only real content. Pending
                    // sections and continuation work stay out of the layout.
                    val displayShelves = homeReadyEditorialShelves(state.data)
                    val visibleShelves = displayShelves.toMutableList().apply {
                        // Retained paused playback is an actual Media3 playhead,
                        // not guessed listening history. Keep the editorial hero
                        // in the first slot, then insert one native square card.
                        continueShelf?.let { add(if (isEmpty()) 0 else 1, it) }
                        // Navigation is the final module, after music discovery and all supplements.
                        categoryNavigationShelf?.let { add(it) }
                    }
                    itemsIndexedShelves(
                        shelves = visibleShelves,
                        editorialArtwork = editorialArtwork,
                        catalogArtwork = catalogArtwork,
                        amsArtwork = amsArtwork,
                        onItemClick = { item, shelf ->
                            if (item.browseId == CONTINUE_LISTENING_BROWSE_ID)
                                onContinue?.invoke(currentSong?.videoId.orEmpty())
                            else if (onShelfItemClick != null) onShelfItemClick(item, shelf)
                            else onItemClick(item, shelf.title)
                        },
                        onItemLongPress = if (onItemLongPress != null || onShelfItemLongPress != null) {
                            { item: ShelfItem, shelf: HomeShelf ->
                                if (item.browseId != CONTINUE_LISTENING_BROWSE_ID) {
                                    if (onShelfItemLongPress != null) onShelfItemLongPress(item, shelf)
                                    else onItemLongPress?.invoke(item)
                                }
                            }
                        } else null,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                        firstIsHero = leadHero && !recentlyPlayedLoading && displayShelves.isNotEmpty(),
                        recentsViewType = recentsViewType,
                        onAdditionalGenrePage = onAdditionalGenrePage,
                        modulePagingRoles = modulePagingRoles,
                        onModuleRowEnd = onModuleRowEnd,
                        shelfIdentityScope = shelfIdentityScope,
                        onExpandedShelfChange = onExpandedShelfChange,
                        indexedPagingKeys = indexedPagingKeys,
                        onRecentsViewTypeToggle = {
                            AppUi.host.setHomeRecentsViewType(
                                if (recentsViewType == LibraryViewType.LIST) {
                                    LibraryViewType.GRID
                                } else {
                                    LibraryViewType.LIST
                                },
                            )
                        },
                    )
                    if (editorialAttribution != null && state.data.any { shelf ->
                            shelf.items.any { it.browseId.orEmpty().startsWith("discogs:") }
                        }) {
                        item(key = "editorial-source-attribution") {
                            Text(
                                text = editorialAttribution.first,
                                modifier = Modifier.fillMaxWidth()
                                    .clickable {
                                        sourceUriHandler.openUri(editorialAttribution.second)
                                    }
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    if (onLoadMore != null && state is UiState.Success) {
        val loadMore by rememberUpdatedState(onLoadMore)
        // Re-checked on every layout change, rather than on the rising edge of
        // "the tail is in view". A page that appends only a shelf or two leaves
        // the list still near its end, so an edge-triggered effect would never
        // fire a second time. Restarting on [loadingMore] re-checks the
        // moment a page settles; continuation stays entirely out of the layout.
        LaunchedEffect(listState, loadingMore) {
            snapshotFlow {
                val layout = listState.layoutInfo
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
            }.collect { (lastVisible, total) ->
                if (!loadingMore && total > 0 && lastVisible >= total - 3) loadMore()
            }
        }
    }
}

/**
 * Recents mirrors the artist page's top-tracks pager. Any other lead shelf keeps
 * Apple's full-bleed treatment, while the remaining shelves use square cards.
 */
internal fun homeReadyEditorialShelves(shelves: List<HomeShelf>): List<HomeShelf> =
    shelves.filter { it.items.isNotEmpty() }

/**
 * Explicit native destinations distinguish same-role rooms. Use them even
 * when the room is currently unique so adding another room does not remount
 * the existing one. Unknown or conflicting identities remain positional.
 */
internal fun homeShelfRenderKeys(shelves: List<HomeShelf>, scope: String? = null): List<String> {
    fun field(value: String?): String = if (value == null) "-:" else value.length.toString() + ":" + value
    val candidates = shelves.map { shelf ->
        shelf.catalogRole?.let { role ->
            val destination = shelf.moreBrowseId?.takeIf { it.isNotBlank() }
            if (destination == null) "catalog-module:" + role.moduleId
            else "catalog-destination:" + role.moduleId + ":" + field(destination) + field(shelf.moreParams)
        }
    }
    val counts = candidates.filterNotNull().groupingBy { it }.eachCount()
    return shelves.mapIndexed { index, shelf ->
        val candidate = candidates[index]
        val key = if (candidate != null && counts[candidate] == 1) candidate
        else "legacy-shelf:" + index + ":" + shelf.title
        if (scope == null) key else "scope:" + scope.length + ":" + scope + ":" + key
    }
}

/** A role-only continuation cannot safely target one of several rooms. */
internal fun homeUnambiguousModulePagingRoles(
    shelves: List<HomeShelf>, requested: Set<CatalogShelfRole>,
): Set<CatalogShelfRole> {
    val counts = shelves.mapNotNull { it.catalogRole }.groupingBy { it }.eachCount()
    return requested.filterTo(mutableSetOf()) { counts[it] == 1 }
}

private fun androidx.compose.foundation.lazy.LazyListScope.itemsIndexedShelves(
    shelves: List<HomeShelf>,
    onItemClick: (ShelfItem, HomeShelf) -> Unit,
    onItemLongPress: ((ShelfItem, HomeShelf) -> Unit)?,
    currentSong: Song?,
    isPlaying: Boolean,
    firstIsHero: Boolean = true,
    recentsViewType: LibraryViewType,
    onRecentsViewTypeToggle: () -> Unit,
    onAdditionalGenrePage: (() -> Unit)? = null,
    editorialArtwork: Map<String, EditorialShelfArtwork> = emptyMap(),
    modulePagingRoles: Set<CatalogShelfRole> = emptySet(),
    onModuleRowEnd: ((CatalogShelfRole) -> Unit)? = null,
    shelfIdentityScope: String? = null,
    onExpandedShelfChange: ((CatalogShelfExpansionKey?) -> Unit)? = null,
    catalogArtwork: @Composable (String?, String?) -> String? = { _, _ -> null },
    amsArtwork: @Composable (ShelfItem) -> String? = { null },
    indexedPagingKeys: Set<String> = emptySet(),
) {
    val renderKeys = homeShelfRenderKeys(shelves, shelfIdentityScope)
    val safePagingRoles = homeUnambiguousModulePagingRoles(shelves, modulePagingRoles)
    val heroIndex = catalogEditorialHeroIndex(shelves, firstIsHero)
    shelves.forEachIndexed { index, shelf ->
        item(key = renderKeys[index]) {
            CompositionLocalProvider(
                LocalEditorialShelfArtwork provides editorialArtwork,
                LocalCatalogResolvedArtwork provides catalogArtwork,
                LocalAmsSupplementalArtwork provides amsArtwork,
            ) {
            val openItem: (ShelfItem) -> Unit = { item -> onItemClick(item, shelf) }
            val cardLongPress = if (shelf.items.singleOrNull()?.browseId ==
                CONTINUE_LISTENING_BROWSE_ID
            ) null else onItemLongPress?.let { hold -> { item: ShelfItem -> hold(item, shelf) } }
            val moduleRole = shelf.catalogRole
            val indexed = shelf.moreBrowseId.orEmpty().startsWith("aria-paged:")
            val previewShelf = if (indexed) shelf.copy(items = shelf.items.take(10)) else shelf
            val onRowEndReached: (() -> Unit)? = when {
                indexed -> null
                moduleRole != null && moduleRole in safePagingRoles && onModuleRowEnd != null ->
                    ({ onModuleRowEnd(moduleRole) })
                shelf.title == "Mais do gênero" || shelf.title == "Mais do catálogo" -> onAdditionalGenrePage
                else -> null
            }
            val expansion = catalogShelfExpansionKey(shelves, shelf, canContinue = onRowEndReached != null || shelf.moreBrowseId in indexedPagingKeys)
            val onExpand = if (expansion != null && onExpandedShelfChange != null)
                ({ onExpandedShelfChange(expansion) }) else null
            val presentation = homeShelfPresentation(shelf.title, if (index == heroIndex) 0 else 1, heroIndex != null)
            if (presentation == HomeShelfPresentation.RECENT_COVERS) {
                RecentShelf(
                    shelf = previewShelf,
                    onItemClick = openItem,
                    onItemLongPress = cardLongPress,
                    currentSong = currentSong,
                    isPlaying = isPlaying,
                    viewType = recentsViewType,
                    onViewTypeToggle = onRecentsViewTypeToggle,
                )
            } else if (presentation == HomeShelfPresentation.EDITORIAL_HERO &&
                catalogShelfLayout(shelf.catalogRole, shelf.items.size) == CatalogShelfLayout.STANDARD &&
                shelf.items.none { homeShelfUsesArtistPortrait(it.browseId) || catalogChartTile(it.browseId) != null }) {
                HeroShelf(
                    shelf = previewShelf,
                    onItemClick = openItem,
                    onItemLongPress = cardLongPress,
                    currentSong = currentSong,
                    isPlaying = isPlaying,
                    onExpand = onExpand,
                    onRowEndReached = onRowEndReached,
                )
            } else {
                Shelf(
                    shelf = previewShelf,
                    onItemClick = openItem,
                    onItemLongPress = cardLongPress,
                    currentSong = currentSong,
                    isPlaying = isPlaying,
                    onExpand = onExpand,
                    onRowEndReached = onRowEndReached,
                )
            }
            }
        }
    }
}

/** The same four-rows-per-page treatment used by an artist's Top songs. */
@Composable
private fun RecentShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    currentSong: Song?,
    isPlaying: Boolean,
    viewType: LibraryViewType,
    onViewTypeToggle: () -> Unit,
) {
    Column(Modifier.padding(bottom = 26.dp)) {
        RecentSectionHeader(
            title = localizeShelfTitle(shelf.title),
            subtitle = localizeShelfSubtitle(shelf.subtitle),
            viewType = viewType,
            onViewTypeToggle = onViewTypeToggle,
        )
        val isCurrentItem = shelf.items.playingItemMatcher(currentSong)
        if (viewType == LibraryViewType.LIST) {
            BoxWithConstraints {
                val columnWidth = trackColumnWidth(maxWidth)
                ShelfRow(
                    contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(shelf.items.chunked(RECENT_TRACKS_PER_COLUMN)) { column ->
                        Column(Modifier.width(columnWidth)) {
                            column.forEach { item ->
                                RecentTrackRow(
                                    item = item,
                                    onClick = { onItemClick(item) },
                                    onLongPress = onItemLongPress?.let { { it(item) } },
                                    isCurrent = isCurrentItem(item),
                                    isPlaying = isCurrentItem(item) && isPlaying,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // Listening history is a cover carousel, never the tall editorial
            // image with the track title painted on top. Preserve click/hold
            // and playing indicators using the existing native square card.
            ShelfRow(
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(shelf.items) { item ->
                    ShelfCard(
                        item = item,
                        onClick = { onItemClick(item) },
                        onLongPress = onItemLongPress?.let { { it(item) } },
                        modifier = Modifier
                            .width(NativeMediaCardMetrics.recentCoverWidth)
                            .testTag("home-recent-square-card"),
                        isCurrent = isCurrentItem(item),
                        isPlaying = isCurrentItem(item) && isPlaying,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentSectionHeader(
    title: String,
    subtitle: String,
    viewType: LibraryViewType,
    onViewTypeToggle: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShelfHeading(title, subtitle, false, Modifier.weight(1f).padding(vertical = 10.dp))
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(onClick = onViewTypeToggle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (viewType == LibraryViewType.LIST) {
                    AriaIcons.GridView
                } else {
                    AriaIcons.ListView
                },
                contentDescription = stringResource(
                    if (viewType == LibraryViewType.LIST) {
                        Res.string.switch_to_grid_view
                    } else {
                        Res.string.switch_to_list_view
                    },
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun RecentTrackRow(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    isCurrent: Boolean,
    isPlaying: Boolean,
) {
    CompactTrackRow(
        title = item.title,
        subtitle = item.subtitle,
        thumbnailUrl = item.thumbnailUrl,
        onClick = onClick,
        onLongPress = onLongPress,
        isCurrent = isCurrent,
        isPlaying = isPlaying,
    )
}

/** Compact rows may use the exact small iTunes thumbnail; the large-card
 * quality threshold is not a valid reason to hide artwork in a 48dp row. */
internal fun editorialTrackArtworkModel(browseId: String?, url: String?): String? =
    if (browseId?.startsWith("apple_music_web:") == true) nativeShelfArtworkModel(browseId, url)
    else url?.takeIf { it.isNotBlank() }

private val catalogRecordingArtworkId =
    Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

/** An artwork-only route must never replace the recording's action identity. */
internal fun catalogShelfArtworkLookupRoute(item: ShelfItem): String? {
    val browse = item.browseId ?: return null
    val recording = browse.removePrefix("catalog:RECORDING:")
    val edition = item.recordingArtworkReleaseMbid
    return if (browse.startsWith("catalog:RECORDING:") &&
        catalogRecordingArtworkId.matches(recording) &&
        edition != null && catalogRecordingArtworkId.matches(edition)
    ) "catalog:RECORDING_ARTWORK:$recording:$edition" else browse
}

/** Reports a mounted card model and painter outcomes, not actual pixels or viewport exposure. */
@Composable
private fun observeCatalogCardArtwork(
    item: ShelfItem, model: String?, layout: String,
    downstream: ((AsyncImagePainter.State) -> Unit)? = null,
): ((AsyncImagePainter.State) -> Unit)? {
    val host = com.music.aria.ui.AppUi.hostOrNull
    if (host?.catalogArtworkObservationEnabled() != true) return downstream
    LaunchedEffect(item.browseId, item.thumbnailUrl, model, layout) {
        host.observeCatalogArtwork(item.browseId, item.thumbnailUrl, model,
            if (model.isNullOrBlank()) "placeholder_no_model" else "model_mounted", layout)
    }
    return remember(host, item.browseId, item.thumbnailUrl, model, layout, downstream) {
        { state: AsyncImagePainter.State ->
            val actual = when (state) {
                is AsyncImagePainter.State.Success -> state.result.request.data as? String
                is AsyncImagePainter.State.Error -> state.result.request.data as? String
                else -> model
            }
            val stage = when (state) {
                is AsyncImagePainter.State.Success -> "painter_success"
                is AsyncImagePainter.State.Error -> "painter_error"
                is AsyncImagePainter.State.Loading -> "painter_loading"
                else -> "painter_empty"
            }
            host.observeCatalogArtwork(item.browseId, item.thumbnailUrl, actual ?: model, stage, layout)
            downstream?.invoke(state)
        }
    }
}

/** Both the rail and its expanded page consume the same display-only artwork. */
@Composable
internal fun CatalogEditorialTrackRow(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    isCurrent: Boolean,
    isPlaying: Boolean,
) {
    val proof = editorialShelfArtworkFor(item.browseId, LocalEditorialShelfArtwork.current)
    val ams = LocalAmsSupplementalArtwork.current(item)
    val resolved = LocalCatalogResolvedArtwork.current(catalogShelfArtworkLookupRoute(item), item.thumbnailUrl)
    val model = editorialTrackArtworkModel(item.browseId, ams ?: proof?.artworkUrl ?: resolved ?: item.thumbnailUrl)
    CompactTrackRow(
        title = item.title,
        subtitle = item.subtitle,
        thumbnailUrl = model,
        onArtworkState = observeCatalogCardArtwork(item, compactTrackArtworkModel(model), "track_row"),
        onClick = onClick,
        onLongPress = onLongPress,
        isCurrent = isCurrent,
        isPlaying = isPlaying,
    )
}

/** Essential lists and discovery panels share the exact same artwork and action path. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CatalogEssentialAlbumRow(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    isCurrent: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    featured: Boolean = false,
) {
    val proof = editorialShelfArtworkFor(item.browseId, LocalEditorialShelfArtwork.current)
    val ams = LocalAmsSupplementalArtwork.current(item)
    val resolved = LocalCatalogResolvedArtwork.current(catalogShelfArtworkLookupRoute(item), item.thumbnailUrl)
    val panel = if (featured) Modifier
        .clip(NativeMediaCardMetrics.squareCoverShape)
        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
        .thumbnailBorder(NativeMediaCardMetrics.squareCoverShape) else Modifier
    Row(
        modifier.fillMaxWidth().then(panel)
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress)
            .padding(horizontal = if (featured) 12.dp else 0.dp, vertical = if (featured) 12.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shape = RoundedCornerShape(7.dp)
        Box(Modifier.size(if (featured) 112.dp else 88.dp).clip(shape).thumbnailBorder(shape)) {
            CatalogArtworkFallback(hero = false, modifier = Modifier.fillMaxSize())
            val model = ams ?: nativeShelfArtworkModel(item.browseId, proof?.artworkUrl ?: resolved ?: item.thumbnailUrl)
            ResilientAppleCover(
                model = model,
                onState = observeCatalogCardArtwork(item, model, "essential_row") ?: {},
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, style = if (featured) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = if (isCurrent) appleMusicKeyColor() else MaterialTheme.colorScheme.onBackground,
                maxLines = if (featured) 3 else 2, overflow = TextOverflow.Ellipsis)
            if (item.subtitle.isNotBlank()) {
                Text(localizeCardSubtitle(item.subtitle), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Preserve a verified Apple asset URL so same-asset recovery can run. */
private fun compactTrackArtworkModel(url:String?):String? =
    if(appleVerifiedCdnCoverFallbackUrl(url)!=null)url else url.artworkAt(ROW_ART_PX)

/**
 * One row of Recents' four-to-a-column pager. Public so the desktop artist page
 * can list its top songs the same way.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CompactTrackRow(
    title: String,
    subtitle: String,
    thumbnailUrl: String?,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    onArtworkState: ((AsyncImagePainter.State) -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp)) {
            ResilientAppleCover(
                model = compactTrackArtworkModel(thumbnailUrl),
                onState = onArtworkState ?: {},
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .thumbnailBorder(RoundedCornerShape(7.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) appleMusicKeyColor() else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Song actions are available on hold; collection toolbar ⋮ remains.
    }
}

/**
 * Same 40dp native circular surface for the feed back and More controls.
 * Only the visible shape is measured here; the AM-DECOMP static trace does
 * not establish the final hit rectangle, shadow or pixel rendering.
 * Keep the native button semantics and the caller's original callbacks.
 */
@Composable
private fun NativeHomeHeaderIconAction(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    tag: String,
    glyphSize: androidx.compose.ui.unit.Dp,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(glyphSize),
        )
    }
}

/** An Android Home action. Desktop has no in-feed title or overflow. */
data class HomeHeaderAction(val label: String, val onClick: () -> Unit)

/**
 * Home header: a single title on the left, one overflow on the right.
 * Keep the action menu at the same scroll position as the large heading,
 * not in another floating pill above the feed.
 */
/**
 * Genre detail clears the floating Back vertically via homeTitleTopInset.
 * The title uses the same horizontal gutter as the shelves, not a second
 * inset for a control on the preceding row.
 */
internal fun homePushedGenreTitleLeadingInset(): Dp =
    0.dp

@Composable
fun HomeTitle(
    title: String,
    actions: List<HomeHeaderAction> = emptyList(),
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    pushedCategory: Boolean = false,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth()
            .padding(
                start = PAGE_GUTTER + (if (pushedCategory) homePushedGenreTitleLeadingInset() else 0.dp),
                end = PAGE_GUTTER,
                top = 8.dp,
                bottom = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).testTag("home-title"),
            style = if (pushedCategory) MaterialTheme.typography.headlineLarge.copy(
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            ) else MaterialTheme.typography.displayLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // An optional in-feed Back remains supported for legacy callers.
        if (onBack != null) {
            NativeHomeHeaderIconAction(
                icon = PlaylistEditorIcons.Back,
                description = "Voltar",
                onClick = onBack,
                tag = "home-back",
                glyphSize = 20.dp,
            )
        }
        trailing?.invoke()
        if (actions.isNotEmpty()) {
            Box {
                NativeHomeHeaderIconAction(
                    icon = PlaylistEditorIcons.More,
                    description = stringResource(Res.string.more),
                    onClick = { expanded = true },
                    tag = "home-overflow",
                    glyphSize = 24.dp,
                )
                NativeCompactOverflowMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                ) {
                    actions.forEach { action ->
                        NativeCompactMenuItem(label = action.label, onClick = {
                            expanded = false
                            action.onClick()
                        })
                    }
                }
            }
        }
    }
}

/**
 * Shared by the home feed, Explore and Library so headings line up across tabs.
 *
 * [onShowAll] is only ever set on Library, whose rows stop at five cards
 * rather than running the shelf's whole length — see [LibraryGridShelf].
 * Home and Explore never pass it, so their heading is unchanged.
 */
@Composable
internal fun SectionHeader(
    title: String,
    subtitle: String = "",
    onShowAll: (() -> Unit)? = null,
) = SectionHeader(title, subtitle, showAllChevron = false, onShowAll = onShowAll)

@Composable
private fun SectionHeader(
    title: String,
    subtitle: String = "",
    showAllChevron: Boolean,
    onShowAll: (() -> Unit)? = null,
) {
    val displayTitle = localizeShelfTitle(title)
    val displaySubtitle = localizeShelfSubtitle(subtitle)
    val action = shelfHeadingAction(showAllChevron, onShowAll != null)
    val label = stringResource(Res.string.show_all)
    val clickableHeader = if (action == ShelfHeadingAction.EXPAND && onShowAll != null)
        Modifier.clickable(
            onClickLabel = label,
            role = androidx.compose.ui.semantics.Role.Button,
            onClick = onShowAll,
        ) else Modifier
    Row(
        modifier = Modifier.fillMaxWidth().then(clickableHeader)
            .heightIn(min = 48.dp).padding(horizontal = PAGE_GUTTER),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShelfHeading(displayTitle, displaySubtitle, action == ShelfHeadingAction.EXPAND,
            Modifier.weight(1f).padding(vertical = 10.dp))
        if (action == ShelfHeadingAction.SHOW_ALL && onShowAll != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = appleMusicKeyColor(),
                modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onShowAll)
                    .heightIn(min = 48.dp).wrapContentHeight().padding(start = 12.dp),
            )
        }
    }
}

internal enum class ShelfHeadingAction { NONE, EXPAND, SHOW_ALL }

internal fun shelfHeadingAction(chevron: Boolean, hasDestination: Boolean) = when {
    !hasDestination -> ShelfHeadingAction.NONE
    chevron -> ShelfHeadingAction.EXPAND
    else -> ShelfHeadingAction.SHOW_ALL
}

private val shelfWhitespace = Regex("\\s+")
internal fun shelfSupportingText(title: String, subtitle: String): String {
    fun normalize(value: String) = value.trim().replace(shelfWhitespace, " ")
    return subtitle.trim().takeUnless { normalize(it).equals(normalize(title), ignoreCase = true) }.orEmpty()
}

@Composable
private fun ShelfHeading(title: String, subtitle: String, chevron: Boolean, modifier: Modifier) {
    val supporting = shelfSupportingText(title, subtitle)
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).semantics { heading() },
            )
            if (chevron) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (supporting.isNotBlank()) {
            Text(
                text = supporting,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun localizeShelfTitle(title: String): String {
    val trimmed = title.trim()
    return when {
        trimmed.equals("Recents", ignoreCase = true) ||
            trimmed.equals("Recently played", ignoreCase = true) ||
            trimmed.equals("Gần đây", ignoreCase = true) ||
            trimmed.equals("最近", ignoreCase = true) ->
            stringResource(Res.string.shelf_recents)
        trimmed.equals("Playlists", ignoreCase = true) ||
            trimmed.equals("Danh sách phát", ignoreCase = true) ||
            trimmed.equals("再生リスト", ignoreCase = true) ->
            stringResource(Res.string.playlists)
        trimmed.equals("Albums", ignoreCase = true) ||
            trimmed.equals("Album", ignoreCase = true) ||
            trimmed.equals("アルバム", ignoreCase = true) ->
            stringResource(Res.string.albums)
        trimmed.equals("Artists", ignoreCase = true) ||
            trimmed.equals("Nghệ sĩ", ignoreCase = true) ||
            trimmed.equals("アーティスト", ignoreCase = true) ->
            stringResource(Res.string.artists)
        trimmed.equals("Subscriptions", ignoreCase = true) ||
            trimmed.equals("Đã đăng ký", ignoreCase = true) ||
            trimmed.equals("登録チャンネル", ignoreCase = true) ->
            stringResource(Res.string.subscriptions)
        trimmed.equals("Trending community playlists", ignoreCase = true) ||
            trimmed.equals("Danh sách phát cộng đồng thịnh hành", ignoreCase = true) ||
            trimmed.equals("Danh sách phát thịnh hành trong cộng đồng người dùng", ignoreCase = true) ||
            trimmed.equals("急上昇のコミュニティ再生リスト", ignoreCase = true) ->
            stringResource(Res.string.shelf_trending_community_playlists)
        trimmed.equals("Featured playlists for you", ignoreCase = true) ||
            trimmed.equals("Danh sách phát đề xuất cho bạn", ignoreCase = true) ||
            trimmed.equals("Danh sách phát nổi bật dành cho bạn", ignoreCase = true) ||
            trimmed.equals("おすすめの再生リスト", ignoreCase = true) ->
            stringResource(Res.string.shelf_featured_playlists_for_you)
        trimmed.equals("Quick picks", ignoreCase = true) ||
            trimmed.equals("Lựa chọn nhanh", ignoreCase = true) ||
            trimmed.equals("Chọn nhanh đài phát", ignoreCase = true) ||
            trimmed.equals("クイック ミックス", ignoreCase = true) ->
            stringResource(Res.string.shelf_quick_picks)
        trimmed.equals("Listen again", ignoreCase = true) ||
            trimmed.equals("Nghe lại", ignoreCase = true) ||
            trimmed.equals("もう一度聴く", ignoreCase = true) ->
            stringResource(Res.string.shelf_listen_again)
        trimmed.equals("Mixed for you", ignoreCase = true) ||
            trimmed.equals("Dành riêng cho bạn", ignoreCase = true) ||
            trimmed.equals("ミックス", ignoreCase = true) ->
            stringResource(Res.string.shelf_mixed_for_you)
        trimmed.startsWith("Similar to", ignoreCase = true) -> {
            val rest = trimmed.substring(10).trim()
            stringResource(Res.string.shelf_similar_to, rest)
        }
        trimmed.startsWith("Tương tự như", ignoreCase = true) -> {
            val rest = trimmed.substring(12).trim()
            stringResource(Res.string.shelf_similar_to, rest)
        }
        trimmed.equals("Forgotten favorites", ignoreCase = true) ||
            trimmed.equals("Giai điệu quen thuộc", ignoreCase = true) ||
            trimmed.equals("よく聴いたお気に入りの曲", ignoreCase = true) ->
            stringResource(Res.string.shelf_forgotten_favorites)
        trimmed.equals("Recommended music videos", ignoreCase = true) ||
            trimmed.equals("Video âm nhạc đề xuất", ignoreCase = true) ||
            trimmed.equals("おすすめのミュージック ビデオ", ignoreCase = true) ->
            stringResource(Res.string.shelf_recommended_music_videos)
        trimmed.equals("From your library", ignoreCase = true) ||
            trimmed.equals("Từ thư viện của bạn", ignoreCase = true) ||
            trimmed.equals("ライブラリから", ignoreCase = true) ->
            stringResource(Res.string.shelf_from_your_library)
        trimmed.equals("Charts", ignoreCase = true) ||
            trimmed.equals("Bảng xếp hạng", ignoreCase = true) ||
            trimmed.equals("チャート", ignoreCase = true) ->
            stringResource(Res.string.shelf_charts)
        trimmed.equals("New releases", ignoreCase = true) ||
            trimmed.equals("Bản phát hành mới", ignoreCase = true) ||
            trimmed.equals("最新リリース", ignoreCase = true) ->
            stringResource(Res.string.shelf_new_releases)
        trimmed.equals("Top music videos", ignoreCase = true) ||
            trimmed.equals("Video âm nhạc hàng đầu", ignoreCase = true) ||
            trimmed.equals("人気のミュージック ビデオ", ignoreCase = true) ->
            stringResource(Res.string.shelf_top_music_videos)
        trimmed.equals("For you", ignoreCase = true) ||
            trimmed.equals("Dành cho bạn", ignoreCase = true) ||
            trimmed.equals("あなたへのおすすめ", ignoreCase = true) ->
            stringResource(Res.string.shelf_for_you)
        trimmed.equals("Hits today", ignoreCase = true) ||
            trimmed.equals("Today's Hits", ignoreCase = true) ||
            trimmed.equals("Bản hit hôm nay", ignoreCase = true) ||
            trimmed.equals("今日のヒット曲", ignoreCase = true) ->
            stringResource(Res.string.shelf_hits_today)
        trimmed.equals("Artists on the rise", ignoreCase = true) ||
            trimmed.equals("Nghệ sĩ đang lên", ignoreCase = true) ->
            stringResource(Res.string.shelf_artists_on_the_rise)
        trimmed.equals("Concerts", ignoreCase = true) ||
            trimmed.equals("Buổi hòa nhạc", ignoreCase = true) ||
            trimmed.equals("コンサート", ignoreCase = true) ->
            stringResource(Res.string.shelf_concerts)
        trimmed.startsWith("Shorts", ignoreCase = true) ||
            trimmed.equals("Shorts nổi bật", ignoreCase = true) ||
            trimmed.equals("ショート", ignoreCase = true) ->
            stringResource(Res.string.shelf_shorts)
        trimmed.equals("Trending", ignoreCase = true) ||
            trimmed.equals("Thịnh hành", ignoreCase = true) ||
            trimmed.equals("急上昇", ignoreCase = true) ->
            stringResource(Res.string.shelf_trending)
        else -> title
    }
}
@Composable
internal fun localizeShelfSubtitle(subtitle: String): String {
    val trimmed = subtitle.trim()
    return when {
        trimmed.equals("TOP TUNES RIGHT NOW", ignoreCase = true) ||
            trimmed.equals("Top tunes right now", ignoreCase = true) ||
            trimmed.equals("Giai điệu hàng đầu hiện nay", ignoreCase = true) ||
            trimmed.equals("注目の曲", ignoreCase = true) ->
            stringResource(Res.string.shelf_top_tunes_right_now)
        trimmed.equals("From the community", ignoreCase = true) ||
            trimmed.equals("Từ cộng đồng", ignoreCase = true) ||
            trimmed.equals("コミュニティより", ignoreCase = true) ->
            stringResource(Res.string.shelf_from_the_community)
        trimmed.equals("YouTube Charts", ignoreCase = true) ||
            trimmed.equals("Bảng xếp hạng YouTube", ignoreCase = true) ||
            trimmed.equals("YouTube チャート", ignoreCase = true) ->
            stringResource(Res.string.shelf_youtube_charts)
        else -> subtitle
    }
}

@Composable
internal fun localizeCardSubtitle(subtitle: String): String {
    if (subtitle.isBlank()) return subtitle
    val delimiter = " • "
    val parts = subtitle.split(delimiter)
    val songLabel = stringResource(Res.string.shelf_song_item)
    val singleLabel = stringResource(Res.string.shelf_single)
    val chartLabel = stringResource(Res.string.shelf_chart)
    val playlistLabel = stringResource(Res.string.playlist)
    val localizedParts = parts.map { part ->
        val trimmed = part.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        when {
            trimmed.equals("Song", ignoreCase = true) || trimmed.equals("Titre", ignoreCase = true) ||
                trimmed.equals("Bài hát", ignoreCase = true) || trimmed.equals("曲", ignoreCase = true) -> songLabel
            trimmed.equals("Single", ignoreCase = true) || trimmed.equals("Đĩa đơn", ignoreCase = true) ||
                trimmed.equals("シングル", ignoreCase = true) -> singleLabel
            trimmed.equals("Chart", ignoreCase = true) || trimmed.equals("Bảng xếp hạng", ignoreCase = true) ||
                trimmed.equals("チャート", ignoreCase = true) -> chartLabel
            trimmed.equals("Playlist", ignoreCase = true) || trimmed.equals("Danh sách phát", ignoreCase = true) ||
                trimmed.equals("再生リスト", ignoreCase = true) -> playlistLabel
            lower.endsWith(" views") || lower.endsWith(" view") || lower.endsWith(" lượt xem") ||
                lower.endsWith(" 回視聴") || lower.endsWith("回視聴") -> {
                val count = trimmed.substringBeforeLast(' ', "").trim()
                if (count.any { it.isDigit() }) stringResource(Res.string.card_views_format, count) else part
            }
            lower.endsWith(" plays") || lower.endsWith(" play") || lower.endsWith(" lượt phát") ||
                lower.endsWith(" 回再生") || lower.endsWith("回再生") -> {
                val count = trimmed.substringBeforeLast(' ', "").trim()
                if (count.any { it.isDigit() }) stringResource(Res.string.card_plays_format, count) else part
            }
            lower.endsWith(" songs") || lower.endsWith(" song") || lower.endsWith(" bài hát") ||
                lower.endsWith(" 曲") || lower.endsWith("曲") -> {
                val count = trimmed.substringBeforeLast(' ', "").trim()
                if (count.any { it.isDigit() }) stringResource(Res.string.card_songs_format, count) else part
            }
            else -> part
        }
    }
    return localizedParts.joinToString(delimiter)
}

@Composable
private fun HeroShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    onExpand: (() -> Unit)? = null,
    onRowEndReached: (() -> Unit)? = null,
    horizontal: Boolean = shelf.catalogRole in setOf(CatalogShelfRole.HOME_RELEASES, CatalogShelfRole.HOME_NEW_THIS_WEEK, CatalogShelfRole.GENRE_RELEASES),
) {
    Column(Modifier.padding(bottom = 26.dp).testTag(if(horizontal) "native-home-hero-horizontal" else "native-home-hero-vertical")) {
        SectionHeader(shelf.title, shelf.subtitle, showAllChevron = true, onShowAll = onExpand)
        val isCurrentItem = shelf.items.playingItemMatcher(currentSong)
        val rowState = rememberLazyListState()
        ObserveCatalogShelfEnd(rowState, onRowEndReached)
        // Measured rather than taken as a share of the parent, because the card
        // has a ceiling as well as a fraction — see [heroCardWidth]. A fixed
        // width is also the only one of the two the aspect ratio below can turn
        // into a height, so the card keeps its shape however it was arrived at.
        BoxWithConstraints {
            val cardWidth = if (horizontal) NativeMediaCardMetrics.horizontalEditorialWidth(maxWidth) else heroCardWidth(maxWidth)
            ShelfRow(
                state = rowState,
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(shelf.items) { item ->
                    EditorialShelfCardFrame(item, Modifier.width(cardWidth)) { onArtworkState ->
                        HeroCard(
                            item = item,
                            onClick = { onItemClick(item) },
                            onLongPress = onItemLongPress?.let { { it(item) } },
                            modifier = Modifier.fillMaxWidth(),
                            isCurrent = isCurrentItem(item),
                            isPlaying = isCurrentItem(item) && isPlaying,
                            onArtworkState = onArtworkState,
                            horizontal = horizontal,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Native background is always present underneath catalog artwork. Some CAA
 * URLs resolve metadata successfully but the actual image fails or takes
 * longer to decode; the old null-only branch left a completely black tile
 * despite a real release title. A valid image simply paints over this glyph.
 * This is a visual fallback only, never a substituted album cover.
 */
@Composable
private fun CatalogArtworkFallback(hero: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(
                Brush.linearGradient(
                    if (hero) listOf(Color(0xFF25304E), Color(0xFF485573))
                    else listOf(Color(0xFF222433), Color(0xFF374153)),
                ),
            )
            .testTag("catalog-art-fallback"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Rounded.LibraryMusic, contentDescription = null,
            tint = Color.White.copy(alpha = if (hero) 0.60f else 0.72f),
            modifier = Modifier.size(if (hero) 68.dp else 46.dp),
        )
    }
}

/** Big card: artwork with the caption laid over a scrim, as on Listen Now. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HeroCard(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    onArtworkState: ((AsyncImagePainter.State) -> Unit)? = null,
    horizontal: Boolean = false,
) {
    val pressSource = remember { MutableInteractionSource() }
    val pressed by pressSource.collectIsPressedAsState()
    Column(
        modifier = modifier
            .longPressMenuClickable(
                onClick = onClick, onLongClick = onLongPress,
                interactionSource = pressSource, suppressTapIndication = true,
            )
            .contextClick(onLongPress),
    ) {
        if (horizontal) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) Text(
                text = localizeCardSubtitle(item.subtitle),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
        }
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(if(horizontal) NativeMediaCardMetrics.horizontalEditorialAspect else HERO_CARD_RATIO)
                .clip(NativeMediaCardMetrics.heroShape)
                .thumbnailBorder(NativeMediaCardMetrics.heroShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
        val hasCatalogIdentity = item.browseId?.startsWith("catalog:") == true ||
            item.browseId?.startsWith("discogs:release:") == true
        val isAppleCard = item.browseId?.startsWith("itunes:") == true ||
            item.browseId?.startsWith("apple_music_web:") == true
        val proof = editorialShelfArtworkFor(item.browseId, LocalEditorialShelfArtwork.current)
        val ams = LocalAmsSupplementalArtwork.current(item)
        val prominent = ams ?: nativeShelfArtworkModel(
            item.browseId, proof?.artworkUrl ?: LocalCatalogResolvedArtwork.current(catalogShelfArtworkLookupRoute(item), item.thumbnailUrl) ?: item.thumbnailUrl,
        )
        if (hasCatalogIdentity || (isAppleCard && prominent == null)) CatalogArtworkFallback(
            hero = true, modifier = Modifier.fillMaxSize(),
        )
        val model = if (ams != null || proof != null || item.browseId?.startsWith("apple_music_web:") == true) prominent else prominent.artworkAt(HEADER_ART_PX)
        val observedArtwork = observeCatalogCardArtwork(item, model, "hero", onArtworkState)
        if (prominent != null || !(hasCatalogIdentity || isAppleCard)) {
            ResilientAppleCover(
                model = model,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onState = observedArtwork,
            )
        }
        if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
        if (pressed) {
            Box(Modifier.matchParentSize()
                .background(Color.Black.copy(alpha = NativeMediaCardMetrics.pressedArtworkAlpha)))
        }
        if (!horizontal) Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomStart)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = NativeMediaCardMetrics.heroScrimAlpha)),
                    ),
                )
                .padding(start = 16.dp, end = 16.dp, top = 34.dp, bottom = 14.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleLarge,
                // The artwork caption is always on a dark scrim, regardless of app theme.
                color = if (isCurrent) ariaAccentColor(dark = true) else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                val displaySubtitle = localizeCardSubtitle(item.subtitle)
                Text(
                    text = displaySubtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        }
    }
}

/** Shared pager trigger: changing a rail's geometry cannot disable continuation. */
internal fun catalogShelfNearEnd(total: Int, lastVisible: Int, scrolling: Boolean): Boolean =
    scrolling && total > 0 && lastVisible >= 0 && lastVisible >= (total - 3).coerceAtLeast(0)

@Composable
private fun ObserveCatalogShelfEnd(state: LazyListState, onEnd: (() -> Unit)?) {
    val latest by rememberUpdatedState(onEnd)
    LaunchedEffect(state, onEnd != null) {
        if (onEnd == null) return@LaunchedEffect
        snapshotFlow {
            val layout = state.layoutInfo
            catalogShelfNearEnd(layout.totalItemsCount,
                layout.visibleItemsInfo.lastOrNull()?.index ?: -1, state.isScrollInProgress)
        }.distinctUntilChanged().filter { it }.collect { latest?.invoke() }
    }
}

/**
 * [leadingCard] rides at the head of the row, ahead of the content — the
 * Library tab's "New playlist" tile, which belongs among the playlists rather
 * than in a bar somewhere above them. [onItemLongPress] opens the album /
 * playlist menu, and is null only where a card points at something with no
 * track list behind it to act on.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Shelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    leadingCard: (@Composable () -> Unit)? = null,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    onRowEndReached: (() -> Unit)? = null,
    onExpand: (() -> Unit)? = null,
) {
    val layout = if (leadingCard == null) catalogShelfLayout(shelf.catalogRole, shelf.items.size)
        else CatalogShelfLayout.STANDARD
    if (layout == CatalogShelfLayout.VERTICAL_EDITORIAL) {
        HeroShelf(shelf, onItemClick, onItemLongPress, currentSong, isPlaying,
            onExpand, onRowEndReached, horizontal = false)
        return
    }
    Column(Modifier.padding(bottom = 26.dp).testTag("native-home-rail-"+layout.name)) {
        SectionHeader(shelf.title, shelf.subtitle, showAllChevron = true, onShowAll = onExpand)
        val isCurrentItem = shelf.items.playingItemMatcher(currentSong)
        val rowState = rememberLazyListState()
        ObserveCatalogShelfEnd(rowState, onRowEndReached)
        if (layout == CatalogShelfLayout.TRACK_COLUMNS || layout == CatalogShelfLayout.ESSENTIAL_LIST) {
            val essential = layout == CatalogShelfLayout.ESSENTIAL_LIST
            BoxWithConstraints {
                val columnWidth = trackColumnWidth(maxWidth)
                ShelfRow(
                    state = rowState,
                    contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(shelf.items.chunked(if (essential) 3 else 4)) { column ->
                        Column(Modifier.width(columnWidth)) {
                            column.forEach { item ->
                                if (essential) {
                                    CatalogEssentialAlbumRow(
                                        item = item,
                                        onClick = { onItemClick(item) },
                                        onLongPress = onItemLongPress?.let { { it(item) } },
                                        isCurrent = isCurrentItem(item),
                                        isPlaying = isCurrentItem(item) && isPlaying,
                                    )
                                } else {
                                    CatalogEditorialTrackRow(
                                        item = item,
                                        onClick = { onItemClick(item) },
                                        onLongPress = onItemLongPress?.let { { it(item) } },
                                        isCurrent = isCurrentItem(item),
                                        isPlaying = isCurrentItem(item) && isPlaying,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else if (layout == CatalogShelfLayout.FEATURED_RELEASES) {
            BoxWithConstraints {
                val cardWidth = catalogFeaturedReleaseWidth(maxWidth)
                ShelfRow(
                    state = rowState,
                    contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(shelf.items) { item ->
                        CatalogEssentialAlbumRow(
                            item = item,
                            onClick = { onItemClick(item) },
                            onLongPress = onItemLongPress?.let { { it(item) } },
                            isCurrent = isCurrentItem(item),
                            isPlaying = isCurrentItem(item) && isPlaying,
                            modifier = Modifier.width(cardWidth),
                            featured = true,
                        )
                    }
                }
            }
        } else {
            ShelfRow(
                state = rowState,
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                leadingCard?.let { card -> item(key = "leading") { card() } }
                items(shelf.items.chunked(if (layout == CatalogShelfLayout.PLAYLIST_COLUMNS) 2 else 1)) { column ->
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        column.forEach { item ->
                            EditorialShelfCardFrame(item, Modifier.width(SHELF_CARD_WIDTH)) { onArtworkState ->
                                ShelfCard(
                                    item = item,
                                    onClick = { onItemClick(item) },
                                    onLongPress = onItemLongPress?.let { { it(item) } },
                                    isCurrent = isCurrentItem(item),
                                    isPlaying = isCurrentItem(item) && isPlaying,
                                    onArtworkState = onArtworkState,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A card that isn't a thing yet — the dashed "New playlist" tile at the head
 * of the Library's playlist row, sized to sit in line with the covers beside
 * it rather than as a button bolted above them.
 */
@Composable
internal fun NewShelfCard(
    icon: ImageVector,
    label: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.width(SHELF_CARD_WIDTH),
    /** A full-colour mark drawn in place of [icon], for a card that stands for a brand. */
    logo: DrawableResource? = null,
) {
    val pressSource = remember { MutableInteractionSource() }
    val pressed by pressSource.collectIsPressedAsState()
    Column(
        modifier = modifier.clickable(
            interactionSource = pressSource, indication = null, onClick = onClick,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(NativeMediaCardMetrics.squareCoverShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (logo != null) {
                // The mark is a disc with the bars cut out, so tinting it
                // leaves the bars clear: white on dark, black on light.
                Icon(
                    painter = painterResource(logo),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(44.dp),
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp),
                )
            }
            if (pressed) {
                Box(Modifier.matchParentSize()
                    .background(Color.Black.copy(alpha = NativeMediaCardMetrics.pressedArtworkAlpha)))
            }
        }
        Spacer(Modifier.height(NativeMediaCardMetrics.shelfCaptionGap))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A device-folder card: mesh gradient in the folder's colours with its glyph
 * on top. One composable for local music, WebDAV and SMB rather than three
 * copies of the same box.
 */
@Composable
private fun ServiceCard(colors: List<Color>, trackKey: String, icon: ImageVector) {
    val palette = remember { MeshPalette(colors) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(NativeMediaCardMetrics.squareCoverShape),
        contentAlignment = Alignment.Center,
    ) {
        MeshGradientBackground(
            palette = palette,
            trackKey = trackKey,
            continuous = true,
            blurRadius = 24.dp,
        )
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(40.dp),
        )
    }
}

/** Leave a visible next-card cue on phones, bound the panel on wider screens. */
internal fun catalogFeaturedReleaseWidth(viewport: Dp): Dp =
    (viewport * 0.82f).coerceAtMost(360.dp)

/** Explicit editorial roles choose layout independently of source or translated heading. */
internal enum class CatalogShelfLayout { STANDARD, TRACK_COLUMNS, PLAYLIST_COLUMNS, ESSENTIAL_LIST, FEATURED_RELEASES,
    VERTICAL_EDITORIAL,
}

internal fun catalogShelfLayout(role: CatalogShelfRole?, size: Int): CatalogShelfLayout = when {
    size <= 0 -> CatalogShelfLayout.STANDARD
    role in setOf(
        CatalogShelfRole.HOME_TRENDING_SONGS, CatalogShelfRole.HOME_BEST_NEW_SONGS, CatalogShelfRole.HOME_FOCUS,
        CatalogShelfRole.HOME_PUBLIC_WEEKLY_SONGS, CatalogShelfRole.HOME_PUBLIC_CUMULATIVE_SONGS,
        CatalogShelfRole.HOME_PUBLIC_SAMPLE_SONGS,
        CatalogShelfRole.GENRE_STYLE_SONGS, CatalogShelfRole.GENRE_PLAYLIST_SONGS,
        CatalogShelfRole.GENRE_STYLE_ALBUM_SONGS, CatalogShelfRole.GENRE_POPULAR_SONGS,
        CatalogShelfRole.GENRE_COMMUNITY_SONGS,
        CatalogShelfRole.GENRE_INDEX_RELEASE_CONTEXT, CatalogShelfRole.GENRE_INDEX_ARTIST_CONTEXT,
        CatalogShelfRole.GENRE_INDEX_DISCOGS_TITLES,
    ) -> CatalogShelfLayout.TRACK_COLUMNS
    role == CatalogShelfRole.HOME_DISCOVERY -> CatalogShelfLayout.VERTICAL_EDITORIAL
    role == CatalogShelfRole.GENRE_DISCOVERY ||
        (size >= 4 && role == CatalogShelfRole.HOME_NEW_THIS_WEEK) -> CatalogShelfLayout.FEATURED_RELEASES
    role in setOf(CatalogShelfRole.HOME_UPDATED_PLAYLISTS,CatalogShelfRole.HOME_SEASONAL_PLAYLISTS,CatalogShelfRole.HOME_YEAR_REVIEW, CatalogShelfRole.GENRE_PLAYLISTS,
        CatalogShelfRole.GENRE_PUBLIC_PLAYLISTS, CatalogShelfRole.GENRE_ARTIST_PLAYLISTS) && size >= 4 ->
        CatalogShelfLayout.PLAYLIST_COLUMNS
    role in setOf(CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS,CatalogShelfRole.HOME_ESSENTIAL_ALBUMS) ||
        (size >= 4 && role in setOf(CatalogShelfRole.HOME_SINGLES_EPS, CatalogShelfRole.GENRE_SINGLES_EPS,
            CatalogShelfRole.GENRE_LIVE_ALBUMS,CatalogShelfRole.HOME_LIVE)) ->
        CatalogShelfLayout.ESSENTIAL_LIST
    else -> CatalogShelfLayout.STANDARD
}

internal data class CatalogChartTile(val territory: String, val albums: Boolean)

internal fun catalogChartTile(browseId: String?): CatalogChartTile? {
    val route = Regex("catalog:(CHART|ALBUM_CHART):(itunes|apple_music_web):([a-z]{2})")
        .matchEntire(browseId.orEmpty()) ?: return null
    val territory = route.groupValues[3]
    if (territory !in setOf("br", "us", "jp", "kr", "gb", "fr", "de", "mx", "ca", "au")) return null
    return CatalogChartTile(territory, route.groupValues[1] == "ALBUM_CHART")
}

@Composable
private fun CatalogChartArtwork(chart: CatalogChartTile) {
    val colors = if (chart.albums) listOf(Color(0xFF713E28), Color(0xFFB67535))
        else listOf(Color(0xFF372759), Color(0xFF775B9A))
    val flag = chart.territory.uppercase(Locale.ROOT).map { letter ->
        String(Character.toChars(0x1F1E6 + (letter - 'A')))
    }.joinToString("")
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f)
            .clip(NativeMediaCardMetrics.squareCoverShape)
            .background(Brush.linearGradient(colors))
            .testTag("catalog-chart-tile"),
    ) {
        Column(Modifier.align(Alignment.CenterStart).padding(16.dp)) {
            Text(flag, style = MaterialTheme.typography.headlineMedium)
            Text("TOP 100", color = Color.White, style = MaterialTheme.typography.headlineMedium)
            Text(if (chart.albums) "ÁLBUNS" else "MÚSICAS",
                color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Only typed artist routes choose portrait geometry; labels are not identity. */
internal fun homeShelfUsesArtistPortrait(browseId: String?): Boolean =
    browseId?.let { id ->
        id.matches(Regex("catalog:ARTIST:[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) ||
            id.matches(Regex("itunes:[a-z]{2}:artist:[1-9][0-9]*")) ||
            id.matches(Regex("apple_music_web:[a-z]{2}:artist:[1-9][0-9]*")) ||
            id.matches(Regex("discogs:artist:[1-9][0-9]{0,11}"))
    } == true

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShelfCard(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier.width(SHELF_CARD_WIDTH),
    /** Set on a Library playlist card that's in [AppSettings.pinnedPlaylists][com.music.aria.data.settings.AppSettings.pinnedPlaylists]. */
    isPinned: Boolean = false,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    onArtworkState: ((AsyncImagePainter.State) -> Unit)? = null,
) {
    // The legacy source adapter retains custom folder artwork; Home and
    // Explore share the original source-independent title/card composition.
    val artistPortrait = homeShelfUsesArtistPortrait(item.browseId)
    NativeShelfCard(
        title = item.title,
        subtitle = localizeCardSubtitle(item.subtitle),
        onClick = onClick,
        onLongPress = onLongPress,
        modifier = modifier,
        isPinned = isPinned,
        isCurrent = isCurrent,
        artistPortrait = artistPortrait,
        artwork = {
        when (item.browseId) {
            "local:downloads" -> {
                val palette = remember { MeshPalette(listOf(Color(0xFF1E3C72), Color(0xFF2A5298))) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(NativeMediaCardMetrics.squareCoverShape),
                    contentAlignment = Alignment.Center,
                ) {
                    MeshGradientBackground(
                        palette = palette,
                        trackKey = "local:downloads",
                        continuous = true,
                        blurRadius = 24.dp,
                    )
                    Icon(
                        imageVector = AriaIcons.Download,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
            "local:all" -> ServiceCard(
                colors = listOf(Color(0xFF134E5E), Color(0xFF71B280)),
                trackKey = "local:all",
                icon = Icons.Rounded.LibraryMusic,
            )
            "local:cache" -> ServiceCard(
                colors = listOf(Color(0xFF42275A), Color(0xFF734B6D)),
                trackKey = "local:cache",
                icon = Icons.Rounded.Cached,
            )
            "local:webdav" -> ServiceCard(
                colors = listOf(Color(0xFF3A1C71), Color(0xFFD76D77)),
                trackKey = "local:webdav",
                icon = Icons.Rounded.Folder,
            )
            "local:smb" -> ServiceCard(
                colors = listOf(Color(0xFF0F2027), Color(0xFF2C5364)),
                trackKey = "local:smb",
                icon = Icons.Rounded.Storage,
            )
            else -> {
                val chart = catalogChartTile(item.browseId)
                if (chart != null) {
                    CatalogChartArtwork(chart)
                } else if (item.browseId?.startsWith("catalog:GENRE:") == true) {
                    // Keep the category title and gradient fallback. Admitted AMS
                    // artwork is decorative; the navigation identity is unchanged.
                    val palettes = listOf(
                        listOf(Color(0xFF412A82), Color(0xFF7B3B8E)),
                        listOf(Color(0xFF135960), Color(0xFF178A7C)),
                        listOf(Color(0xFF803B33), Color(0xFFBB6C41)),
                        listOf(Color(0xFF1C4279), Color(0xFF436CB6)),
                    )
                    val index = (item.browseId.orEmpty().hashCode() and Int.MAX_VALUE) % palettes.size
                    Box(
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                            .clip(NativeMediaCardMetrics.squareCoverShape)
                            .background(Brush.linearGradient(palettes[index]))
                            .testTag("explore-genre-card"),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        nativeShelfArtworkModel("apple_music_web:", item.thumbnailUrl)?.let { artwork ->
                            ResilientAppleCover(
                                model = artwork,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.48f)))
                        }
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.headlineMedium,
                            color = Color.White,
                            modifier = Modifier.padding(18.dp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else if (artistPortrait) {
                    Box(
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                            .clip(CircleShape).thumbnailBorder(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Person, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(44.dp))
                        val nativePortrait = nativeShelfArtworkModel(item.browseId, item.thumbnailUrl)
                        val ams = LocalAmsSupplementalArtwork.current(item)
                        val portrait = ams ?: nativePortrait ?: nativeShelfArtworkModel(item.browseId,
                            LocalCatalogResolvedArtwork.current(catalogShelfArtworkLookupRoute(item), item.thumbnailUrl))
                        val portraitModel = if (ams != null || item.browseId?.startsWith("apple_music_web:") == true)
                            portrait else portrait.artworkAt(CARD_ART_PX)
                        val observedPortrait = observeCatalogCardArtwork(item, portraitModel, "artist_portrait")
                        portrait?.let {
                            ResilientAppleCover(
                                model = portraitModel,
                                onState = observedPortrait,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                } else Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(NativeMediaCardMetrics.squareCoverShape)
                        .thumbnailBorder(NativeMediaCardMetrics.squareCoverShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    val hasCatalogIdentity = item.browseId?.startsWith("catalog:") == true ||
                        item.browseId?.startsWith("discogs:release:") == true
                    val isAppleCard = item.browseId?.startsWith("itunes:") == true ||
                        item.browseId?.startsWith("apple_music_web:") == true
                    val proof = editorialShelfArtworkFor(item.browseId, LocalEditorialShelfArtwork.current)
                    val ams = LocalAmsSupplementalArtwork.current(item)
                    val prominent = ams ?: nativeShelfArtworkModel(
                        item.browseId, proof?.artworkUrl
                            ?: LocalCatalogResolvedArtwork.current(catalogShelfArtworkLookupRoute(item), item.thumbnailUrl) ?: item.thumbnailUrl,
                    )
                    if (hasCatalogIdentity || (isAppleCard && prominent == null)) CatalogArtworkFallback(
                        hero = false, modifier = Modifier.fillMaxSize(),
                    )
                    val model = if (ams != null || proof != null || item.browseId?.startsWith("apple_music_web:") == true) prominent else prominent.artworkAt(CARD_ART_PX)
                    val observedArtwork = observeCatalogCardArtwork(item, model, "square", onArtworkState)
                    if (prominent != null || !(hasCatalogIdentity || isAppleCard)) {
                        ResilientAppleCover(
                            model = model,
                            contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                            onState = observedArtwork,
                        )
                    }
                    if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
                }
            }
        }
        },
    )
}
