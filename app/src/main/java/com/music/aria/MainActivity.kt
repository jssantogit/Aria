package com.music.aria

import com.music.aria.data.catalog.artistCreditFromSubtitle

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.ui.draw.blur
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Upgrade
import com.music.aria.data.listentogether.ServerConnectionState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import com.music.aria.ui.screens.discogsNativeDetailExtras
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.music.aria.auth.DiscordLoginScreen
import com.music.aria.auth.SpotifyLoginScreen
import com.music.aria.data.AppUpdateChecker
import com.music.aria.data.LocalMediaRepository
import com.music.aria.data.listentogether.JamInviteLink
import com.music.aria.data.listentogether.ListenTogether
import com.music.aria.data.listentogether.partyQueueIndexOf
import com.music.aria.data.NerdStats
import com.music.aria.data.TrackLog
import com.music.aria.data.model.BrowseType
import com.music.aria.ui.screens.ariaStaticEntityFooter
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.LikeStatus
import com.music.aria.data.library.shouldUseAppleQueueSongActions
import com.music.aria.data.library.shouldShowRatingEditorInSongActions
import com.music.aria.data.model.PlaybackSourceType
import com.music.aria.data.model.SearchFilter
import com.music.aria.data.model.SearchResult
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.Song
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.model.isUnresolvedSpotify
import com.music.aria.data.model.UiState
import com.music.aria.data.model.UserPlaylist
import com.music.aria.data.model.EntityType
import com.music.aria.data.model.SearchHistoryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.music.aria.data.model.durationMillis
import com.music.aria.data.scrobbling.LastFM
import com.music.aria.data.settings.AppSettings
import com.music.aria.ui.LocalReduceAnimations
import com.music.aria.data.settings.LibrarySort
import com.music.aria.data.settings.ThemeMode
import com.music.aria.ui.rememberCanonicalPublicArtistFeaturedRelease
import com.music.aria.ui.screens.AccountAndScrobblingScreen
import com.music.aria.ui.screens.DiscordDialog
import com.music.aria.ui.screens.DiscordDialogHost
import com.music.aria.ui.screens.DiscordScreen
import com.music.aria.ui.screens.EqualizerScreen
import com.music.aria.ui.screens.HistoryScreen
import com.music.aria.ui.screens.LibraryReplayEntry
import com.music.aria.ui.screens.libraryDeviceItems
import com.music.aria.ui.screens.SPOTIFY_BROWSE_ID
import com.music.aria.ui.screens.libraryLinks
import com.music.aria.ui.screens.CACHE_FOLDER_BROWSE_ID
import com.music.aria.ui.screens.ListenTogetherScreen
import com.music.aria.ui.screens.PartyServerEditor
import com.music.aria.ui.screens.SignatureApiEditor
import com.music.aria.ui.screens.SettingsScreen
import com.music.aria.ui.screens.SettingsSection
import com.music.aria.ui.screens.SourceEditorAlert
import com.music.aria.ui.screens.MusicExperienceScreen
import com.music.aria.ui.screens.MusicPanel
import com.music.aria.ui.musicShelves
import com.music.aria.data.providers.MusicFeature
import com.music.aria.data.sources.TrackMatcher
import com.music.aria.ui.screens.SpotifyCanvasAuthScreen
import com.music.aria.ui.screens.SpotifyLibraryScreen
import com.music.aria.data.spotify.SPOTIFY_PAGE_PREFIX
import com.music.aria.playback.AudioCache
import com.music.aria.playback.LinkRequest
import com.music.aria.playback.MusicLink
import com.music.aria.playback.PlayerDeepLink
import com.music.aria.playback.QueueBuilder
import com.music.aria.playback.QueueCoordinator
import com.music.aria.playback.QueueCoordinator.asQueueEntry
import com.music.aria.playback.QueueShuffle
import com.music.aria.playback.QueueSource
import com.music.aria.playback.cast.CastController
import com.music.aria.data.model.QueueTier
import com.music.aria.playback.autoplayEnabledFor
import com.music.aria.playback.autoplaySectionStart
import com.music.aria.playback.beginRadioQueue
import com.music.aria.playback.commitRadioQueue
import com.music.aria.playback.fromAutoplay
import com.music.aria.playback.hasYouTubeOriginal
import com.music.aria.playback.loadAutoplayTracks
import com.music.aria.playback.playSongs
import com.music.aria.playback.playBoundedContext
import com.music.aria.playback.contextEntryKey
import com.music.aria.playback.toMediaItem
import com.music.aria.playback.toSong
import com.music.aria.playback.toDirectYouTubeMediaItem
import com.music.aria.playback.toggleAutoplay
import com.music.aria.playback.toggleShuffle
import com.music.aria.playback.swapToVersion
import com.music.aria.download.DownloadSession
import com.music.aria.download.DownloadStore
import com.music.aria.download.MediaTagger
import com.music.aria.download.DownloadTarget
import com.music.aria.download.Downloads
import com.music.aria.download.SoulseekDownloadRouting
import com.music.aria.ui.screens.SoulseekAccountSettingsScreen
import com.music.aria.ui.components.BrowseActionsSheet
import com.music.aria.ui.components.BrowseTarget
import com.music.aria.ui.components.ConfirmationAlert
import com.music.aria.ui.components.DownloadManagerSheet
import com.music.aria.ui.components.ReorderPlaylistSheet
import com.music.aria.ui.components.LongPressOrigin
import com.music.aria.ui.components.SongActionsPresentation
import com.music.aria.ui.components.musicOnlyShareText
import com.music.aria.ui.components.SongActionsSheet
import com.music.aria.ui.components.HeldContextMenu
import com.music.aria.ui.legacyBrowsePlaybackAllowed
import com.music.aria.ui.components.HeldItem
import androidx.media3.session.MediaController
import com.music.aria.playback.rememberMediaController
import com.music.aria.playback.rememberPlayerState
import com.music.aria.playback.PlaybackRecoveryNotices
import com.music.aria.playback.retryCanonicalFailure
import com.music.aria.ui.components.PlaybackRecoveryBanner
import com.music.aria.playback.setQueueDragActive
import com.music.aria.ui.MainViewModel
import com.music.aria.ui.rememberNativeCatalogProviderState
import com.music.aria.ui.availableSearchProviderTabs
import com.music.aria.ui.SearchSource
import com.music.aria.ui.SearchOrigin
import com.music.aria.ui.searchOriginOf
import com.music.aria.ui.searchSourceForOrigin
import com.music.aria.ui.components.BottomFadeScrim
import com.music.aria.ui.components.FloatingBarsTapGuard
import com.music.aria.ui.components.BottomTab
import com.music.aria.ui.components.FLOATING_BAR_MAX_WIDTH
import com.music.aria.ui.components.AppleMusicBottomBar
import com.music.aria.ui.components.AppleMusicMiniPlayer
import com.music.aria.ui.components.AppleMusicChromeMotion
import com.music.aria.ui.components.FrostedTopBar
import com.music.aria.ui.components.NativeToolbarIconButton
import com.music.aria.ui.components.nativeCompactMenuLiftShadow
import com.music.aria.ui.components.neutralFrostedMaterial
import com.music.aria.ui.components.LastfmLoginAlert
import com.music.aria.ui.components.LocalAppBackdrop
import com.music.aria.ui.components.LocalLiquidGlassEnabled
import com.music.aria.ui.components.backdrop.backdrops.LayerBackdrop
import com.music.aria.ui.components.backdrop.backdrops.layerBackdrop
import com.music.aria.ui.components.backdrop.backdrops.rememberLayerBackdrop
import com.music.aria.ui.components.isGlassSupported
import com.music.aria.data.sources.SourceConfig
import com.music.aria.data.sources.SourceKind
import com.music.aria.data.sources.SourceRegistry
import com.music.aria.ui.shouldHandleExplicitLegacyYoutubeLink
import com.music.aria.ui.components.ListenBrainzTokenAlert
import com.music.aria.ui.components.QueueActionNotice
import com.music.aria.ui.components.QueueActionNoticeHost
import com.music.aria.ui.components.TopBarAccountButton
import com.music.aria.ui.screens.SegmentedControl
import com.music.aria.ui.components.SearchField
import com.music.aria.sharedui.resources.Res as SharedRes
import com.music.aria.sharedui.resources.search_hint
import com.music.aria.sharedui.resources.search_addons_hint
import com.music.aria.sharedui.resources.search_library_hint
import com.music.aria.ui.components.TopBarDownloadButton
import com.music.aria.ui.components.shouldBlurHeldContextBackdrop
import com.music.aria.ui.components.optimizedHazeEffect
import com.music.aria.ui.components.HomeFloatingActionRestOffset
import com.music.aria.ui.components.standaloneTopControlPadding
import com.music.aria.ui.components.topBarContentPadding
import com.music.aria.ui.components.AppLanguageDialog
import com.music.aria.ui.components.TranslationLanguageDialog
import com.music.aria.ui.components.LyricsSourcesDialog
import com.music.aria.ui.components.ServerEditorHost
import com.music.aria.ui.components.UpdateAvailableDialog
import com.music.aria.ui.components.WebDavConflictAlert
import com.music.aria.ui.components.FieldConfig
import com.music.aria.ui.icons.AriaIcons
import com.music.aria.ui.icons.PlaylistEditorIcons
import androidx.media3.common.Player
import com.music.aria.ui.player.NowPlayingScreen
import com.music.aria.ui.player.PlayerSheetMotion
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import com.music.aria.ui.components.MiniPlayerPull
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.onSizeChanged
import com.music.aria.ui.player.LocalPlayerDock
import com.music.aria.ui.player.PlayerDock
import com.music.aria.ui.screens.DetailScreen
import com.music.aria.ui.screens.CanonicalProviderDetailHost
import com.music.aria.ui.screens.sortedForDetail
import com.music.aria.ui.screens.LocalFolder
import com.music.aria.ui.screens.LocalFolderState
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import com.music.aria.ui.screens.localizedLabel
import com.music.aria.data.LocalGroups
import com.music.aria.data.settings.LibraryViewType
import com.music.aria.data.settings.LocalMusicSort
import com.music.aria.ui.screens.HomeHeaderAction
import com.music.aria.ui.screens.HomeScreen
import com.music.aria.ui.screens.LibraryGridPage
import com.music.aria.ui.screens.LEGACY_PLAYLISTS_SHELF_TITLE
import com.music.aria.ui.screens.LibraryScreen
import com.music.aria.ui.screens.CanonicalRediscoveryRecordingDetailsScreen
import com.music.aria.ui.screens.CanonicalRediscoveryRecordingContent
import com.music.aria.ui.screens.CanonicalRediscoveryRecordingState
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalServerSearchRow
import com.music.aria.ui.screens.CanonicalPublicPlaylistSearchRow
import com.music.aria.ui.screens.CanonicalSearchHeldMenus
import com.music.aria.ui.canonicalExistingHomeShelves
import com.music.aria.ui.canonicalCuratedHomeShelves
import com.music.aria.ui.canonicalExploreShelves
import com.music.aria.ui.canonicalPublicPopularityShelf
import com.music.aria.ui.canonicalPersonalRecommendationShelf
import com.music.aria.ui.canonicalPersonalRecommendationIsFresh
import com.music.aria.ui.canonicalPersonalRecommendationExpiresAtMs
import com.music.aria.ui.canonicalSitewideCommunityShelf
import com.music.aria.ui.canonicalSitewideDiscoveryIsFresh
import com.music.aria.ui.canonicalSitewideDiscoveryExpiresAtMs
import com.music.aria.ui.canonicalCommunityCardIsMetadataOnly
import com.music.aria.ui.canonicalEditorialRowForCard
import com.music.aria.ui.canonicalPublicPopularityCandidates
import com.music.aria.ui.canonicalEditorialPlaybackSource
import com.music.aria.ui.canonicalBrowseCardId
import com.music.aria.ui.screens.CanonicalSearchKind
import com.music.aria.ui.screens.CanonicalSongMenuRating
import com.music.aria.ui.screens.CanonicalSongRatingDialog
import com.music.aria.ui.screens.rememberCanonicalRatingDisplay
import com.music.aria.ui.components.LocalCanonicalRatingDisplay
import com.music.aria.ui.components.LocalCompactRatingStyle
import com.music.aria.ui.screens.CanonicalMyRatingsEntry
import com.music.aria.ui.screens.CanonicalMyRatingsScreen
import com.music.aria.ui.screens.LibraryRediscoveryShelfEntry
import com.music.aria.ui.screens.AdaptiveCollectionsLibraryEntry
import com.music.aria.playback.CanonicalCollectionIntent
import com.music.aria.playback.CanonicalRemotePlaybackRequest
import com.music.aria.playback.CanonicalRemotePlaybackMetadata
import com.music.aria.playback.playCanonicalRemote
import com.music.aria.ui.screens.rememberSmartCollectionBatchAction
import com.music.aria.ui.screens.SmartCollectionActionSource
import com.music.aria.ui.screens.SmartPlaylistBuilderEntry
import com.music.aria.ui.screens.explicitCoverUri
import com.music.aria.ui.screens.PlaylistCreatorDialogRoute
import com.music.aria.ui.screens.ExploreScreen
import com.music.aria.ui.screens.SearchScreen
import com.music.aria.ui.screens.AppleNativeDetailKind
import com.music.aria.ui.screens.appleNativeDetailKind
import com.music.aria.ui.screens.appleNativeDetailRouteKey
import com.music.aria.ui.screens.appleNativePendingDetail
import com.music.aria.ui.screens.appleNativeDetailDisplayAllowed
import com.music.aria.ui.screens.appleAlbumAsSharedDetail
import com.music.aria.ui.screens.appleArtistAsSharedDetail
import com.music.aria.ui.screens.AppleArtistCatalogExtras
import com.music.aria.ui.screens.NativeCatalogDetailNotes
import com.music.aria.data.settings.SongSort
import com.music.aria.ui.onboarding.OnboardingScreen
import com.music.aria.ui.replay.ReplayScreen
import com.music.aria.ui.replay.cards
import com.music.aria.ui.replay.ReplayShareSheet
import com.music.aria.ui.replay.ReplayStories
import com.music.aria.ui.replay.ReplayStoryPage
import com.music.aria.ui.replay.rememberReplayState
import com.music.aria.ui.theme.AriaTheme
import com.music.aria.ui.theme.rememberArtworkPalette
import com.music.aria.data.canvas.AppleArtistArtRepository
import com.music.aria.data.canvas.keyColors
import com.music.aria.ui.theme.SystemBarIcons
import com.music.aria.ui.utils.guardSheetFromContentTouches
import com.music.aria.ui.utils.rememberIosOverscrollFactory
import com.music.aria.ui.performance.resolvePerformanceRefreshRate
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import java.util.Locale

/** A full first screen of a native YouTube Music radio before AutoPlay tops it up. */
/** How much of an artist page's header scrolls away before the top fade begins. */
private const val TOP_FADE_START = 0.55f

/** How much of the header's height the fade takes to reach full strength. */
private const val TOP_FADE_RAMP = 0.3f

private const val INITIAL_RADIO_TRACKS = 24

internal fun shouldSkipAfterDislike(
    previousStatus: LikeStatus,
    targetVideoId: String,
    currentVideoId: String?,
): Boolean = previousStatus != LikeStatus.DISLIKE && targetVideoId == currentVideoId


class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Before the composition, so a cold launch from a widget's artwork has
        // the request already standing by the time AriaApp first reads it.
        PlayerDeepLink.consume(intent)
        JamInviteLink.consume(intent)
        // Likewise for a link tapped or shared from another app — see [MusicLink].
        MusicLink.consume(intent)
        setContent {
            val theme by AppSettings.themeMode.collectAsStateWithLifecycle()
            val compactRatingStyle by AppSettings.compactRatingStyle.collectAsStateWithLifecycle()
            val highPerformance by AppSettings.highPerformanceMode.collectAsStateWithLifecycle()
            val liquidGlassEnabled by AppSettings.liquidGlass.collectAsStateWithLifecycle()
            val reduceGlobalMotion by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
            val iosOverscrollFactory = rememberIosOverscrollFactory()
            val performanceRefreshRate by AppSettings.performanceRefreshRate.collectAsStateWithLifecycle()
            val composeView = LocalView.current
            LaunchedEffect(highPerformance, performanceRefreshRate, composeView) {
                applyPerformanceMode(highPerformance, performanceRefreshRate, composeView)
            }
            val darkTheme = when (theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            AriaTheme(darkTheme = darkTheme) {
                // The glass surfaces sample this layer, and a layer records only
                // what is drawn into it — which, for BitChord, is a page that
                // paints no background of its own. Everywhere a page is not
                // showing artwork the recording is transparent, so the glass had
                // nothing to blur there and you saw straight through it to the
                // sharp page underneath: album art came through the bar blurred
                // and text came through it untouched. The window's background is
                // the floor the pages have always been drawn against, so it is
                // laid down here too and the recording is opaque like the screen.
                val windowBackground = MaterialTheme.colorScheme.background
                val paintBackdrop: ContentDrawScope.() -> Unit = remember(windowBackground) {
                    {
                        drawRect(windowBackground)
                        drawContent()
                    }
                }
                val appBackdrop = rememberLayerBackdrop(onDraw = paintBackdrop)
                val canonicalRatings = rememberCanonicalRatingDisplay()
                // Every neutral popup and rating editor shares the page's real
                // backdrop capture. Its presence never overrides Reduce blur.
                val neutralOverlayHaze = remember { HazeState() }
                val neutralOverlayReduceBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
                CompositionLocalProvider(
                    com.music.aria.ui.components.LocalNeutralOverlayHazeState provides neutralOverlayHaze,
                    com.music.aria.ui.components.LocalNeutralOverlayReducedBlur provides neutralOverlayReduceBlur,
                    LocalCanonicalRatingDisplay provides canonicalRatings,
                    LocalCompactRatingStyle provides compactRatingStyle,
                    LocalReduceAnimations provides reduceGlobalMotion,
                    LocalOverscrollFactory provides iosOverscrollFactory,
                    LocalLiquidGlassEnabled provides liquidGlassEnabled,
                    LocalAppBackdrop provides appBackdrop,
                ) {
                // The window's width, measured rather than asked for.
                //
                // `Configuration.screenWidthDp` is the wrong question here: in a
                // freeform or desktop window it can report the display rather
                // than the window it is actually in, and it lands a beat late
                // when that window is dragged. The layout downstream splits in
                // two on the strength of this number and sizes both halves from
                // it, so a stale one is a player pane sized for a window that no
                // longer exists and a page squeezed to a sliver to pay for it.
                // A measured constraint cannot be stale — it is the very width
                // the split is about to be laid out in.
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    AriaApp(
                        darkTheme = darkTheme,
                        windowWidth = maxWidth,
                        windowHeight = maxHeight,
                        appBackdrop = appBackdrop,
                        neutralOverlayHaze = neutralOverlayHaze,
                    )
                }
                }
            }
        }
    }

    /**
     * Requests a window refresh rate without forcing a display mode or
     * resolution. Android may still lower it for temperature, battery state or
     * hardware limits, which is why Settings describes this as a preference.
     */
    private fun applyPerformanceMode(enabled: Boolean, refreshRate: Int, composeView: View) {
        val supportedRefreshRate = composeView.display.resolvePerformanceRefreshRate(refreshRate)
        window.attributes = window.attributes.apply {
            preferredRefreshRate = if (enabled) supportedRefreshRate.toFloat() else 0f
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.setFrameRatePowerSavingsBalanced(!enabled)
            composeView.requestedFrameRate = if (enabled) {
                supportedRefreshRate.toFloat()
            } else {
                View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            }
        }
    }

    /**
     * The other half of the relay. This activity is `singleTask`, so once it is
     * running a second tap on the widget does not rebuild anything — it arrives
     * here, and [onCreate] never runs again.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Replaces what getIntent() returns, so the extra this consumes is the
        // one that just arrived and not the one the task was started with.
        setIntent(intent)
        PlayerDeepLink.consume(intent)
        JamInviteLink.consume(intent)
        MusicLink.consume(intent)
    }
}

/**
 * Four independent policy-scoped Home/Explore effects, moved unchanged from
 * AriaApp when REA #212 and IDM #219 were combined. The helper is always
 * composed and takes the same snapshot keys, preserving update/revocation order
 * while preventing the host Composable from exceeding JVM's method-size limit.
 */
@Composable
private fun CanonicalHomeEditorialEffects(
    viewModel: MainViewModel,
    selectedTab: Int,
    popularityCandidateIds: Any?,
    cachedCanonicalRows: List<CanonicalCatalogSearchRow>,
    catalogEditorialOrder: List<com.music.aria.data.providers.ProviderKey>,
    listenBrainzAccountEnabled: Boolean,
    listenBrainzAccountToken: String,
    appleHomeReleases: UiState<List<com.music.aria.data.catalog.metadata.ItunesEditorialRelease>>,
    discogsHomeReleases: UiState<List<HomeShelf>>,
    discogsGenreReleases: Map<String, UiState<List<HomeShelf>>>,
    amsEditorial: com.music.aria.ui.AppleMusicWebEditorialUiState,
    activeCanonicalGenre: com.music.aria.ui.CanonicalExploreGenre?,
    canonicalGenreResults: UiState<List<CanonicalCatalogSearchRow>>,
    appleGenreReleases: Map<String, UiState<List<com.music.aria.data.catalog.metadata.ItunesEditorialRelease>>>,
    genrePopularityAuthorized: Boolean,
    canonicalWorldwideLoading: Boolean,
    canonicalHomeShelves: List<HomeShelf>,
    canonicalReleasesHeading: String,
) {
    LaunchedEffect(
        selectedTab, popularityCandidateIds, catalogEditorialOrder,
        listenBrainzAccountEnabled, listenBrainzAccountToken, genrePopularityAuthorized,
    ) {
        if (selectedTab == TAB_HOME) {
            if (catalogEditorialOrder.firstOrNull() in setOf(
                    com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ,
                    com.music.aria.data.providers.BuiltInProviderKeys.DISCOGS,
                    com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB,
                )
            ) com.music.aria.ui.CanonicalHomeEditorialDispatch.preferred(
                viewModel, catalogEditorialOrder,
            )
            viewModel.loadCanonicalExploreSitewide()
            viewModel.loadCanonicalExplorePublicPopularity(cachedCanonicalRows)
            // Explore now contains only genre navigation. An opted-in user's
            // private recommendations belong to Home, not the public grid.
            viewModel.loadCanonicalPersonalRecommendations()
        }
    }

    LaunchedEffect(selectedTab, catalogEditorialOrder, appleHomeReleases,
        discogsHomeReleases, amsEditorial.home,
    ) {
        if (selectedTab == TAB_HOME) {
            // Expired Discogs samples are actively evicted even when Home
            // stays mounted for hours. An idle/loading preferred source must
            // be refreshed here; the primary dispatch effect otherwise runs
            // only when tab/order changes, leaving a permanent spinner.
            if (catalogEditorialOrder.firstOrNull() ==
                    com.music.aria.data.providers.BuiltInProviderKeys.DISCOGS &&
                discogsHomeReleases is UiState.Loading
            ) viewModel.discogsNativeCatalog.loadHomeEditorial()
            com.music.aria.ui.CanonicalHomeEditorialDispatch.maybeStartMusicBrainz(
                viewModel, catalogEditorialOrder, appleHomeReleases, discogsHomeReleases,
            )
            com.music.aria.ui.CanonicalHomeEditorialDispatch.maybeStartAfterDiscogsMiss(
                viewModel, catalogEditorialOrder, discogsHomeReleases,
            )
        }
    }

    LaunchedEffect(activeCanonicalGenre?.tag, canonicalGenreResults,
        appleGenreReleases, discogsGenreReleases, amsEditorial.genres,
        catalogEditorialOrder, genrePopularityAuthorized,
    ) {
        val tag = activeCanonicalGenre?.tag ?: return@LaunchedEffect
        val mb = com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ
        val apple = com.music.aria.data.providers.BuiltInProviderKeys.ITUNES
        val discogs = com.music.aria.data.providers.BuiltInProviderKeys.DISCOGS
        val nativeOwner = com.music.aria.data.catalog.metadata.nativeGenreRouteProvider(tag)
        if (nativeOwner != null) {
            viewModel.clearCanonicalGenreSupplement()
            if (nativeOwner in catalogEditorialOrder) when (nativeOwner) {
                apple -> if (appleGenreReleases[tag] == null) viewModel.loadAppleGenreEditorial(tag, emptyList())
                discogs -> if (discogsGenreReleases[tag] == null) viewModel.discogsNativeCatalog.loadGenreEditorial(tag)
                mb -> if (viewModel.canonicalGenreResultTag != tag) viewModel.loadCanonicalGenre(tag)
                com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB ->
                    if (amsEditorial.genres[tag] == null) viewModel.loadAmsGenreEditorial(tag)
            }
            return@LaunchedEffect
        }
        if (mb !in catalogEditorialOrder) viewModel.clearCanonicalGenreSupplement()

        // Preserve the user's three-way order for every genre. Only a
        // settled miss makes the next provider eligible; unrelated MB tags
        // and Loading states never bypass the configured middle provider.
        for (source in catalogEditorialOrder) {
            if (!com.music.aria.ui.shouldDispatchCanonicalGenreSource(
                tag = tag,
                target = source,
                ordered = catalogEditorialOrder,
                mbResultTag = viewModel.canonicalGenreResultTag,
                // A provider started earlier in this SAME loop immediately
                // publishes Loading. The Compose captures above are older
                // than that synchronous state write. Reading them here would
                // mistake a previous empty result for a completed new miss
                // and start the third provider before the second responds.
                mbState = viewModel.canonicalGenreResults.value,
                appleByTag = viewModel.appleGenreReleases.value,
                discogsByTag = viewModel.discogsNativeCatalog.genreEditorial.value,
                amsByTag = viewModel.appleMusicWebEditorialUi.state.value.genres,
            )) continue
            when (source) {
                mb -> if (viewModel.canonicalGenreResultTag != tag)
                    viewModel.loadCanonicalGenre(tag)
                apple -> if (com.music.aria.data.catalog.metadata
                        .AppleExploreGenrePolicy.supports(tag)
                    ) viewModel.loadAppleGenreEditorial(tag, emptyList())
                discogs -> viewModel.discogsNativeCatalog.loadGenreEditorial(tag)
                com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB ->
                    viewModel.loadAmsGenreEditorial(tag)
            }
        }

        // Independent MB membership and ListenBrainz observations can
        // supplement any earlier editorial provider, without starting a
        // duplicate scan when the chain has already reached full MB fallback.
        if (com.music.aria.ui.shouldSupplementCanonicalGenre(
                tag, catalogEditorialOrder, viewModel.canonicalGenreResultTag,
                viewModel.appleGenreReleases.value[tag],
                viewModel.discogsNativeCatalog.genreEditorial.value[tag],
                viewModel.appleMusicWebEditorialUi.state.value.genres[tag],
            )
        ) viewModel.loadCanonicalGenreSupplement(tag)
    }

    LaunchedEffect(selectedTab, canonicalWorldwideLoading, canonicalHomeShelves,
        catalogEditorialOrder, appleHomeReleases, discogsHomeReleases, amsEditorial.home,
    ) {
        if (selectedTab == TAB_HOME) {
            // Start MB synchronously when it owns the priority before assessing an AMS fallback.
            if (catalogEditorialOrder.firstOrNull() ==
                com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ)
                viewModel.loadCanonicalWorldwideReleases()
            com.music.aria.ui.CanonicalHomeEditorialDispatch.maybeStartAms(
                viewModel, catalogEditorialOrder, canonicalHomeShelves, canonicalReleasesHeading,
            )
            com.music.aria.ui.CanonicalHomeEditorialDispatch.maybeStartApple(
                viewModel, catalogEditorialOrder, canonicalWorldwideLoading,
                canonicalHomeShelves, canonicalReleasesHeading,
                discogsHomeReleases,
            )
            com.music.aria.ui.CanonicalHomeEditorialDispatch.maybeStartDiscogs(
                viewModel, catalogEditorialOrder, viewModel.canonicalWorldwideLoading.value,
                canonicalHomeShelves, canonicalReleasesHeading, appleHomeReleases,
            )
        }
    }
}

/**
 * The native REA root delegates capability-scoped catalog subscriptions to
 * a small Compose boundary. This is a code-size extraction, not a second
 * provider authority or a cached snapshot.
 */
private data class CanonicalCatalogRuntime(
    val discovery: UiState<List<CanonicalCatalogSearchRow>>,
    val editorialOrder: List<com.music.aria.data.providers.ProviderKey>,
    val worldwideReleases: List<CanonicalCatalogSearchRow>,
    val appleHome: UiState<List<com.music.aria.data.catalog.metadata.ItunesEditorialRelease>>,
    val discogsHome: UiState<List<HomeShelf>>,
    val discogsGenres: Map<String, UiState<List<HomeShelf>>>,
    val amsEditorial: com.music.aria.ui.AppleMusicWebEditorialUiState,
    val worldwideLoading: Boolean,
    val genreResults: UiState<List<CanonicalCatalogSearchRow>>,
    val genreArtists: com.music.aria.ui.CanonicalGenreArtistSnapshot?,
    val genrePopular: com.music.aria.ui.CanonicalGenrePopularSnapshot?,
    val appleGenres: Map<String, UiState<List<com.music.aria.data.catalog.metadata.ItunesEditorialRelease>>>,
)

@Composable
private fun collectCanonicalCatalogRuntime(viewModel: MainViewModel): CanonicalCatalogRuntime {
    val discovery by viewModel.canonicalDiscoveryCatalog.collectAsStateWithLifecycle()
    val editorialOrder by viewModel.catalogEditorialOrder.collectAsStateWithLifecycle()
    val worldwideReleases by viewModel.canonicalWorldwideReleases.collectAsStateWithLifecycle()
    val appleHome by viewModel.appleHomeReleases.collectAsStateWithLifecycle()
    val discogsHome by viewModel.discogsNativeCatalog.homeEditorial.collectAsStateWithLifecycle()
    val discogsGenres by viewModel.discogsNativeCatalog.genreEditorial.collectAsStateWithLifecycle()
    val amsEditorial by viewModel.appleMusicWebEditorialUi.state.collectAsStateWithLifecycle()
    val worldwideLoading by viewModel.canonicalWorldwideLoading.collectAsStateWithLifecycle()
    val genreResults by viewModel.canonicalGenreResults.collectAsStateWithLifecycle()
    val genreArtists by viewModel.canonicalGenreArtists.collectAsStateWithLifecycle()
    val genrePopular by viewModel.canonicalGenrePopular.collectAsStateWithLifecycle()
    val appleGenres by viewModel.appleGenreReleases.collectAsStateWithLifecycle()
    return CanonicalCatalogRuntime(
        discovery = discovery,
        editorialOrder = editorialOrder,
        worldwideReleases = worldwideReleases,
        appleHome = appleHome,
        discogsHome = discogsHome,
        discogsGenres = discogsGenres,
        amsEditorial = amsEditorial,
        worldwideLoading = worldwideLoading,
        genreResults = genreResults,
        genreArtists = genreArtists,
        genrePopular = genrePopular,
        appleGenres = appleGenres,
    )
}

/**
 * Transient native UI and dialog visibility flags formerly initialized directly
 * in AriaApp. Keeping the same remember / rememberSaveable semantics here
 * prevents Compose's monolithic REA + IDM activity method from growing beyond
 * JVM's fixed 64 KiB bytecode ceiling.
 */
private data class NativeMainVisibility(
    val showSettings: androidx.compose.runtime.MutableState<Boolean>,
    val showReplay: androidx.compose.runtime.MutableState<Boolean>,
    val showReplayShare: androidx.compose.runtime.MutableState<Boolean>,
    val showAccountScrobbling: androidx.compose.runtime.MutableState<Boolean>,
    val showSources: androidx.compose.runtime.MutableState<Boolean>,
    val showListenTogether: androidx.compose.runtime.MutableState<Boolean>,
    val showEqualizer: androidx.compose.runtime.MutableState<Boolean>,
    val showSpotifyCanvasAuth: androidx.compose.runtime.MutableState<Boolean>,
    val confirmJioSaavn: androidx.compose.runtime.MutableState<Boolean>,
    val editingPartyServer: androidx.compose.runtime.MutableState<Boolean>,
    val editingSignatureApi: androidx.compose.runtime.MutableState<Boolean>,
    val showHistory: androidx.compose.runtime.MutableState<Boolean>,
    val showAllLocalRecentAdditions: androidx.compose.runtime.MutableState<Boolean>,
    val librarySortMenuOpen: androidx.compose.runtime.MutableState<Boolean>,
    val showLyricsSources: androidx.compose.runtime.MutableState<Boolean>,
    val showAppLanguage: androidx.compose.runtime.MutableState<Boolean>,
    val showTranslationLanguage: androidx.compose.runtime.MutableState<Boolean>,
    val showListenBrainzLogin: androidx.compose.runtime.MutableState<Boolean>,
    val showLastfmLogin: androidx.compose.runtime.MutableState<Boolean>,
    val showWebDavEditor: androidx.compose.runtime.MutableState<Boolean>,
    val showSmbEditor: androidx.compose.runtime.MutableState<Boolean>,
    val showDownloadManager: androidx.compose.runtime.MutableState<Boolean>,
    val showDiscord: androidx.compose.runtime.MutableState<Boolean>,
    val showSpotify: androidx.compose.runtime.MutableState<Boolean>,
    val showDiscordLogin: androidx.compose.runtime.MutableState<Boolean>,
    val showSpotifyLogin: androidx.compose.runtime.MutableState<Boolean>,
    val showLyricsOffset: androidx.compose.runtime.MutableState<Boolean>,
)

@Composable
private fun rememberNativeMainVisibility(): NativeMainVisibility = NativeMainVisibility(
    showSettings = rememberSaveable { mutableStateOf(false) },
    showReplay = rememberSaveable { mutableStateOf(false) },
    showReplayShare = rememberSaveable { mutableStateOf(false) },
    showAccountScrobbling = rememberSaveable { mutableStateOf(false) },
    showSources = rememberSaveable { mutableStateOf(false) },
    showListenTogether = rememberSaveable { mutableStateOf(false) },
    showEqualizer = rememberSaveable { mutableStateOf(false) },
    showSpotifyCanvasAuth = remember { mutableStateOf(false) },
    confirmJioSaavn = remember { mutableStateOf(false) },
    editingPartyServer = remember { mutableStateOf(false) },
    editingSignatureApi = remember { mutableStateOf(false) },
    showHistory = remember { mutableStateOf(false) },
    showAllLocalRecentAdditions = rememberSaveable { mutableStateOf(false) },
    librarySortMenuOpen = remember { mutableStateOf(false) },
    showLyricsSources = remember { mutableStateOf(false) },
    showAppLanguage = remember { mutableStateOf(false) },
    showTranslationLanguage = remember { mutableStateOf(false) },
    showListenBrainzLogin = remember { mutableStateOf(false) },
    showLastfmLogin = remember { mutableStateOf(false) },
    showWebDavEditor = remember { mutableStateOf(false) },
    showSmbEditor = remember { mutableStateOf(false) },
    showDownloadManager = remember { mutableStateOf(false) },
    showDiscord = remember { mutableStateOf(false) },
    showSpotify = remember { mutableStateOf(false) },
    showDiscordLogin = remember { mutableStateOf(false) },
    showSpotifyLogin = remember { mutableStateOf(false) },
    showLyricsOffset = remember { mutableStateOf(false) },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AriaApp(
    darkTheme: Boolean,
    /** The width of the window this is laid out in — see the call site. */
    windowWidth: Dp,
    /**
     * The window's height, measured the same way and for the same reason as
     * [windowWidth] — and needed alongside it for exactly one thing: telling
     * a portrait window apart from a landscape one. Width alone can't; a
     * big tablet's portrait width comfortably clears a phone's landscape
     * width, so the two-column player (see [landscapePlayerAvailable])
     * would fire in portrait too if it only ever asked about width.
     */
    windowHeight: Dp,
    appBackdrop: LayerBackdrop,
    neutralOverlayHaze: HazeState,
    viewModel: MainViewModel = viewModel(),
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val hazeState = neutralOverlayHaze
    // Recording the backdrop layer costs a draw pass, so it only runs when a
    // liquid-glass surface (the nav bar or artwork-page back button) can sample it.
    val glassActive = LocalLiquidGlassEnabled.current && isGlassSupported()
    // "Reduce dynamic blur" keeps the glass bar's *shape* — the folding
    // now-playing-and-tabs component is a layout, not an effect, and dropping
    // back to the two stacked bars would be answering a question about material
    // with a different screen. What it drops is the sampling: the surfaces fill
    // solid (see [Modifier.liquidGlass]) and the whole-page layer recording
    // below goes with them, which is the part that costs a draw pass.
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val glassSamplesBackdrop = glassActive && !reduceDynamicBlur
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    // Keep only the four root slots' saveable UI state, not their compositions or provider data.
    val rootTabStates = rememberSaveableStateHolder()
    /**
     * Whether the player's sheet is up. The player is always a full-screen
     * take-over raised over the page, on every window size — the library
     * stays full-screen behind a mini player rather than losing a lane to a
     * permanent pane.
     */
    var showNowPlaying by remember { mutableStateOf(false) }
    // Where the two ends of opening and closing the player meet: the mini
    // player's cover reports itself here, the sheet its offset, and the player
    // flies its artwork between them — see [PlayerDock].
    val playerDock = remember { PlayerDock() }
    // Who moves the player sheet when the app does rather than M3: a tap's
    // open, the pull up from the mini player, and every close — see
    // [PlayerSheetMotion].
    val playerSheetScope = rememberCoroutineScope()
    val playerSheetMotion = remember {
        PlayerSheetMotion(
            scope = playerSheetScope,
            dock = playerDock,
            shown = { showNowPlaying },
            setShown = { showNowPlaying = it },
        )
    }
    playerSheetMotion.windowInfo = LocalWindowInfo.current
    // "Reduce animation" keeps the player as it always was: M3's own slide up
    // and down, its own scrim and window animations, no pull from the mini
    // player and no artwork flying between the two. Everything below that
    // takes part in the docking asks for [activeDock] / this, never for the
    // dock or the motion directly.
    val reducePlayerMotion by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val activeDock = playerDock.takeIf { !reducePlayerMotion }
    playerSheetMotion.flingVelocity = with(LocalDensity.current) { PLAYER_PULL_FLING_VELOCITY.toPx() }
    // How the app takes the player down, whatever for: a back press, or a page
    // opened from inside it. Set straight to false, the sheet left in one frame
    // on its window's own exit animation — the old fast drop, with a copy of the
    // artwork slipping down out of the mini player's cover after it.
    val dismissPlayer: () -> Unit = {
        if (reducePlayerMotion) showNowPlaying = false else playerSheetMotion.close()
    }
    // The far end of the relay from a widget's artwork. Cleared here rather than
    // where it was set, so the request is spent by being served — see
    // [PlayerDeepLink.handled]. The sheet itself is gated on there being a track,
    // so on a cold launch this simply arms it and it opens as the controller
    // connects.
    val openPlayerRequested by PlayerDeepLink.pending.collectAsStateWithLifecycle()
    LaunchedEffect(openPlayerRequested) {
        if (openPlayerRequested) {
            showNowPlaying = true
            PlayerDeepLink.handled()
        }
    }
    /**
     * What the in-app browser is open for, or null while it is closed —
     * signing in, or picking a channel in YouTube Music's own Accounts list.
     */
    val mainVisibility = rememberNativeMainVisibility()
    var showSettings by mainVisibility.showSettings
    var settingsSection by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    // Replay: the page, the stories over it, and the share sheet over those.
    // Three states rather than one enum because they stack — the stories are
    // opened from the page and the share sheet from either, and closing one
    // has to reveal what it was opened from.
    var showReplay by mainVisibility.showReplay
    // Library cards use the same Replay page as every other entry point, but
    // category cards ask it to start at their matching ranked section.
    var replayLandingPage by rememberSaveable { mutableStateOf(ReplayStoryPage.INTRO) }
    var replayStory by rememberSaveable { mutableStateOf<ReplayStoryPage?>(null) }
    var showReplayShare by mainVisibility.showReplayShare
    /** Which story card the share sheet is for, or null for the whole Replay. */
    var replaySharePage by rememberSaveable { mutableStateOf<ReplayStoryPage?>(null) }
    // Track which sub-screen was opened from Settings so AnimatedContent keeps
    // SettingsSheet mounted underneath and back navigation restores scroll.
    // null = no sub-screen overlay; non-null = that key is rendered as overlay.
    var settingsSubScreen by rememberSaveable { mutableStateOf<String?>(null) }
    var showAccountScrobbling by mainVisibility.showAccountScrobbling
    var showSources by mainVisibility.showSources
    var musicOrigin by rememberSaveable { mutableStateOf<MusicPanel?>(null) }
    var musicPanel by rememberSaveable { mutableStateOf(MusicPanel.ROOT) }
    val openMusicSetting:(SettingsSection,MusicPanel)->Unit={ section,origin->
        musicOrigin=origin
        showSources=false
        if(section==SettingsSection.ACCOUNT) {
            settingsSubScreen="account_scrobbling"
            showAccountScrobbling=true
        } else {
            settingsSubScreen=null
            settingsSection=section
        }
    }
    fun finishMusicSetting(){
        settingsSection=null
        val origin=musicOrigin
        musicOrigin=null
        if(origin!=null) {
            musicPanel=origin
            settingsSubScreen="sources"
            showSources=true
        }
    }
    LaunchedEffect(showSettings) { if(!showSettings)musicOrigin=null }
    var showListenTogether by mainVisibility.showListenTogether
    var showEqualizer by mainVisibility.showEqualizer
    var showSpotifyCanvasAuth by mainVisibility.showSpotifyCanvasAuth

    // Hosted here rather than inside SourcesScreen so its frosted card has
    // something to blur: that screen is drawn inside the `hazeSource` subtree,
    // and a haze effect sampling the layer it is itself part of renders with no
    // background at all. Hosting it here also puts the scrim over the tab bar
    // and the mini player, like every other alert in the app.
    var editingSource by remember { mutableStateOf<SourceConfig?>(null) }
    var confirmJioSaavn by mainVisibility.confirmJioSaavn
    var editingPartyServer by mainVisibility.editingPartyServer
    var editingSignatureApi by mainVisibility.editingSignatureApi
    var showHistory by mainVisibility.showHistory
    // A Library shelf's "Show all" — the shelf it was opened from, so its own
    // cards can be laid out again as a full-screen grid. See [LibraryGridPage].
    var libraryShowAll by remember { mutableStateOf<HomeShelf?>(null) }
    var showAllLocalRecentAdditions by mainVisibility.showAllLocalRecentAdditions
    var detailActiveShelf by remember { mutableStateOf<HomeShelf?>(null) }
    var authorialOpened by remember { mutableStateOf<Pair<Int,com.music.aria.ui.AriaAuthorialPlaylistHandle>?>(null) }
    val authorialDetail=authorialOpened?.takeIf{it.first==selectedTab&&it.second.current()}?.second
    LaunchedEffect(selectedTab){if(authorialOpened?.first!=selectedTab)authorialOpened=null}

    var librarySortMenuOpen by mainVisibility.librarySortMenuOpen
    var showLyricsSources by mainVisibility.showLyricsSources
    var showAppLanguage by mainVisibility.showAppLanguage
    var showTranslationLanguage by mainVisibility.showTranslationLanguage
    var showListenBrainzLogin by mainVisibility.showListenBrainzLogin
    var showLastfmLogin by mainVisibility.showLastfmLogin
    var showWebDavEditor by mainVisibility.showWebDavEditor
    var showSmbEditor by mainVisibility.showSmbEditor
    /**
     * Whether the download manager is open.
     *
     * Not [rememberSaveable]: the list behind it does not survive the process
     * either (see [com.music.aria.download.DownloadSession]), and a sheet
     * restored over an empty one would be a manager with nothing to manage.
     */
    var showDownloadManager by mainVisibility.showDownloadManager
    // Discord Rich Presence: its own page under Account & integrations, its own
    // full-screen sign-in, and one slot for whichever of its alerts is open.
    // The alerts live out here rather than on the page because their scrim has
    // to cover the tab bar and mini player, which are drawn after it.
    var showDiscord by mainVisibility.showDiscord
    var showSpotify by mainVisibility.showSpotify
    var showDiscordLogin by mainVisibility.showDiscordLogin
    var showSpotifyLogin by mainVisibility.showSpotifyLogin
    var discordDialog by remember { mutableStateOf<DiscordDialog?>(null) }
    var songActions by remember { mutableStateOf<Song?>(null) }
    // Transient UI-only handoff: reuse the Now Playing image already rendered
    // when opening its three-dot menu. Never persist this model or its source.
    var openedPlayerArtwork by remember {
        mutableStateOf<Pair<com.music.aria.ui.player.CanonicalPlaybackArtworkIdentity, Any>?>(null)
    }
    var showLyricsOffset by mainVisibility.showLyricsOffset
    /**
     * Whether the track menu that is up was opened from the player.
     *
     * Its copy of the menu carries rows nothing else offers — a sleep timer,
     * the track log, share — and until now "opened from the player" and "the
     * player is on screen" were the same sentence, because the player was a
     * sheet and nothing else could be up behind it. On a tablet the player is
     * never *the* thing on screen: it is always beside whatever is, so the
     * question has to be answered by whoever opened the menu.
     */
    var menuFromPlayer by remember { mutableStateOf(false) }
    // Only the queue menu receives the Apple-specific Favorite/playlist action set.
    // Other Now Playing views keep their existing ⋮ behavior untouched.
    var menuFromAppleQueue by remember { mutableStateOf(false) }
    var playerMenuAnchor by remember {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    // The player is hosted in an M3 dialog. Its anchored action card opens in
    // another window, so capture a dedicated neutral Haze source while visible.
    val playerOverflowMenuHaze = remember { HazeState() }
    var playerShareLyricsRequestToken by remember { mutableIntStateOf(0) }
    /**
     * The row or card that was held to open the track menu, or null when it
     * was opened any other way. Non-null lifts that item into
     * [HeldContextMenu]; null keeps the bottom sheet — which is what the ⋮ on
     * the very same row still opens.
     */
    var songMenuOrigin by remember { mutableStateOf<HeldItem?>(null) }
    /** Holding a row anywhere but the player — the menu without the player's rows. */
    val openSongMenu: (Song) -> Unit = { song ->
        menuFromPlayer = false
        songMenuOrigin = LongPressOrigin.consume()
        songActions = song
    }
    // Whether the player's album/artist lookup (below, for the current track)
    // is still in flight — read by the long-press sheet so it can show a
    // loading row instead of the two just being absent while it waits.
    var linksLoading by remember { mutableStateOf(false) }
    // Which track the playlist picker is adding, or null when it's closed.
    // Separate from [songActions] so the menu can close behind it — the picker
    // is the next step, not a second sheet stacked on the first.
    var playlistTarget by remember { mutableStateOf<Song?>(null) }
    // The picker opened from the Library tab, where there is no track and
    // creating the playlist is the whole errand.
    var creatingPlaylist by remember { mutableStateOf(false) }
    // Which album or playlist the collection menu is open on, or null when it
    // is shut. One slot for every surface that can open it — the shelves on
    // three tabs, the search rows, the artist page's carousels, the release
    // page's own overflow — because only one of them can be held at a time.
    var browseActions by remember { mutableStateOf<BrowseTarget?>(null) }
    /** The card held to open [browseActions] — see [songMenuOrigin]. */
    var browseMenuOrigin by remember { mutableStateOf<HeldItem?>(null) }
    // Search holds are native metadata rows, not synthetic YouTube browse targets.
    var heldCatalogSearchRow by remember { mutableStateOf<CanonicalCatalogSearchRow?>(null) }
    var heldCatalogSearchOrigin by remember { mutableStateOf<HeldItem?>(null) }
    var heldCatalogTrackAction by remember { mutableStateOf<((CanonicalCollectionIntent) -> Unit)?>(null) }
    val amsSearchHeld = remember { com.music.aria.ui.screens.AmsSearchHeldState() }
    val amsShelfHeld = remember { com.music.aria.ui.screens.AmsShelfHeldState() }
    var heldPublicPlaylistSearchRow by remember { mutableStateOf<CanonicalPublicPlaylistSearchRow?>(null) }
    var heldPublicPlaylistSearchOrigin by remember { mutableStateOf<HeldItem?>(null) }
    // Remote search results retain provider/MediaAsset identity. They must not
    // fall back to a search-row-owned solid popup or synthetic Song/videoId.
    var heldServerSearchRow by remember {
        mutableStateOf<com.music.aria.ui.screens.CanonicalServerSearchRow?>(null)
    }
    var heldServerSearchOrigin by remember { mutableStateOf<HeldItem?>(null) }
    LaunchedEffect(selectedTab) {
        if (selectedTab != TAB_SEARCH) {
            heldServerSearchRow = null
            heldServerSearchOrigin = null
        }
    }
    // Catalog-only Recording IDs are valid playlist members without a playable
    // MediaAsset. The native picker never invents a Song or queues metadata.
    var searchMetadataPlaylistTarget by remember {
        mutableStateOf<com.music.aria.ui.screens.CatalogSearchPlaylistTarget?>(null)
    }
    var searchMetadataRatingTarget by remember {
        mutableStateOf<Pair<String, String>?>(null)
    }
    /** Rename asked for from the popup, which hands it on to the sheet's form. */
    var browseRenameInSheet by remember { mutableStateOf(false) }
    /** The playlist being rearranged, or null when the reorder sheet is shut. */
    var reorderTarget by remember { mutableStateOf<UserPlaylist?>(null) }
    /** Its entries as YouTube has them now — fetched fresh when the sheet opens. */
    var reorderEntries by remember { mutableStateOf<UiState<List<Song>>>(UiState.Loading) }
    var reorderSaving by remember { mutableStateOf(false) }
    /** Holding an album or playlist: the popup when it was a hold, else the sheet. */
    val openBrowseMenu: (BrowseTarget) -> Unit = { target ->
        browseMenuOrigin = LongPressOrigin.consume()
        browseRenameInSheet = false
        browseActions = target
    }
    val autoplay by AppSettings.autoplay.collectAsStateWithLifecycle()
    val partyState by ListenTogether.state.collectAsStateWithLifecycle()
    // The same answer the playback service acts on, rather than a second one
    // derived here — see [autoplayEnabledFor]. Drawing the local preference in
    // a party made the toggle lie in both directions: a listener whose own
    // switch was on sat under "AutoPlay on" in a party that had it off, got no
    // suggestions, and pressing the button appeared to do nothing, because it
    // turned the party's setting on while the label already said so.
    val autoplayEnabled = autoplayEnabledFor(partyState, autoplay)
    val partyServerStatus by ListenTogether.serverConnectionState.collectAsStateWithLifecycle()
    val listenBrainzToken by AppSettings.listenBrainzToken.collectAsStateWithLifecycle()
    // Set each time the search tab is tapped, which SearchScreen uses as a
    // signal to focus the input field.
    var searchFocusRequested by remember { mutableStateOf(false) }
    val searchFieldFocus = remember { FocusRequester() }
    // Invalidates an in-flight radio lookup when a later play request wins.
    var playRequestGeneration by remember { mutableIntStateOf(0) }
    var amsCardActionGeneration by remember { mutableIntStateOf(0) }
    // Starting radio from the item already playing must not replace that media
    // item just to add UI metadata. This temporary label covers that seed; all
    // following radio items carry radioName in their MediaItem extras.
    var activeRadioSeed by remember { mutableStateOf<Pair<String, String>?>(null) }

    // The modal player owns light status glyphs and its own contrast scrim.
    // Every other surface follows the theme; Replay's page and stories remain
    // dark artwork either way. So is the welcome, drawn over all of it.
    val onboardingComplete by AppSettings.onboardingComplete.collectAsStateWithLifecycle()
    // Held through the slide away as well, so the glyphs don't turn dark over
    // the mesh while it is still on its way off the screen.
    val onboardingShown = remember { MutableTransitionState(!onboardingComplete) }
    onboardingShown.targetState = !onboardingComplete
    val onboardingVisible = onboardingShown.currentState || onboardingShown.targetState
    SystemBarIcons(
        dark = !darkTheme && !showNowPlaying && !showReplay && replayStory == null && !onboardingVisible,
    )

    val catalogRuntime = collectCanonicalCatalogRuntime(viewModel)
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val nativeAppleSearch = com.music.aria.ui.collectNativeAppleSearchPresentation(viewModel,filter)
    val canonicalDiscoveryCatalog = catalogRuntime.discovery
    val catalogEditorialOrder = catalogRuntime.editorialOrder
    val canonicalWorldwideReleases = catalogRuntime.worldwideReleases
    val appleHomeReleases = catalogRuntime.appleHome
    val discogsHomeReleases = catalogRuntime.discogsHome
    val discogsGenreReleases = catalogRuntime.discogsGenres
    val canonicalWorldwideLoading = catalogRuntime.worldwideLoading
    val canonicalGenreResults = catalogRuntime.genreResults
    val canonicalGenreArtists = catalogRuntime.genreArtists
    val canonicalGenrePopular = catalogRuntime.genrePopular
    val genrePopularityAuthorized = com.music.aria.ui.rememberGenrePopularityAccess()
    val appleGenreReleases = catalogRuntime.appleGenres
    val discoveredGenres = com.music.aria.ui.rememberDynamicExploreGenres(
        catalogEditorialOrder, appleHomeReleases, appleGenreReleases, catalogRuntime.amsEditorial,
        viewModel.appleMusicWebEditorialUi, selectedTab == TAB_EXPLORE || selectedTab == TAB_SEARCH,
        viewModel.discogsNativeCatalog, viewModel.musicBrainzGenreDirectory,
        viewModel.itunesGenreDiscoverySession, viewModel.lastFmCommunityReader,
    )
    val canonicalExplorePublicPopularity by viewModel.canonicalExplorePublicPopularity.collectAsStateWithLifecycle()
    // World charts own their provider permissions and their own Home route.
    val chartRuntime = com.music.aria.ui.rememberCanonicalAppleChartRuntime(viewModel)
    val chartProvider = chartRuntime.provider
    val chartAuthorized = chartProvider != null
    val chartNavigation = com.music.aria.ui.rememberCountryChartNavigation(
        chartAuthorized, selectedTab == TAB_HOME, chartProvider,
    )
    val amsAlbumChartTerritory = chartNavigation.active?.takeIf {
        chartNavigation.albumActive && chartProvider == com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB && selectedTab == TAB_HOME
    }
    val amsAlbumChartRoute = amsAlbumChartTerritory?.let {
        com.music.aria.ui.canonicalAppleChartRoute(com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB,it.code,true)
    }
    val canonicalExploreSitewide by viewModel.canonicalExploreSitewide.collectAsStateWithLifecycle()
    // The pushed genre stack lives outside AriaApp's large Compose method.
    // Each callback reads its latest tab/provider state without rebuilding routes.
    val genreNavigation = rememberCanonicalGenreNavigation(
        onShowExplore = { selectedTab = TAB_EXPLORE },
        onReturnSearch = { selectedTab = TAB_SEARCH },
        loadMusicBrainz = { tag ->
            if (tag!=com.music.aria.ui.ARIA_GLOBAL_CATALOG_TAG && com.music.aria.data.catalog.metadata.nativeGenreRouteProvider(tag) == null &&
                catalogEditorialOrder.firstOrNull() ==
                com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ
            ) viewModel.loadCanonicalGenre(tag)
        },
    )
    val activeCanonicalGenre = genreNavigation.current
    val activeProviderGenre=activeCanonicalGenre?.takeUnless{it.tag==com.music.aria.ui.ARIA_GLOBAL_CATALOG_TAG}
    var catalogExpandedShelf by remember(selectedTab, activeCanonicalGenre?.tag, catalogEditorialOrder) {
        mutableStateOf<com.music.aria.ui.screens.CatalogShelfExpansionKey?>(null)
    }
    val publicPlaylistUi = com.music.aria.ui.rememberCanonicalPublicPlaylistUi(
        viewModel = viewModel,
        homeSelected = selectedTab == TAB_HOME,
        exploreSelected = selectedTab == TAB_EXPLORE,
        genreTag = activeProviderGenre?.tag,
        genreQuery = com.music.aria.ui.contextualPlaylistGenreQuery(
            activeProviderGenre?.tag, discoveredGenres, catalogEditorialOrder,
        ),
    )
    val canonicalPublicPlaylists = publicPlaylistUi.playlists
    val canonicalPublicPlaylistDetail = publicPlaylistUi.detail
    val canonicalPersonalRecommendations by viewModel.canonicalExplorePersonalRecommendations.collectAsStateWithLifecycle()
    val listenBrainzAccountEnabled by AppSettings.listenBrainzEnabled.collectAsStateWithLifecycle()
    val listenBrainzAccountToken by AppSettings.listenBrainzToken.collectAsStateWithLifecycle()
    val homeLoadingMore by viewModel.homeLoadingMore.collectAsStateWithLifecycle()
    val homeRecentlyPlayedLoading by viewModel.homeRecentlyPlayedLoading.collectAsStateWithLifecycle()

    // Fork builds never raise an upstream BitChord release alert on launch.
    // Keep the passive top-bar affordance for an explicit user action.
    var showUpdateDialog by remember { mutableStateOf(false) }
    val updateAvailable by viewModel.updateAvailable.collectAsStateWithLifecycle()

    /**
     * The single gate both surfaces read, so the icon can't announce the update
     * a beat before the popup does — they're one piece of news, and staggering
     * them made the top bar look like it had caught something the app hadn't.
     */
    val updateNotice = updateAvailable
    val query by viewModel.query.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()

    val libraryState by viewModel.library.collectAsStateWithLifecycle()
    val searchSource by viewModel.searchSource.collectAsStateWithLifecycle()
    val contributionSearchCommitted by viewModel.searchCommitted.collectAsStateWithLifecycle()
    val ariaEditorialSurface=when(selectedTab){
        TAB_HOME->"home"
        TAB_EXPLORE->activeProviderGenre?.tag?.let{"genre:"+it}
        else->null
    }
    val ariaYtmEditorial=com.music.aria.ui.rememberAriaYtmEditorial(ariaEditorialSurface)
    val ariaContribution = com.music.aria.ui.collectAriaContributionPresentation(
        viewModel.ariaContributionUi,selectedTab==TAB_SEARCH&&searchSource==SearchSource.CANONICAL,
        query,filter,contributionSearchCommitted,ariaEditorialSurface,
    )
    val canonicalGroupCardApplePromotions by
        viewModel.canonicalGroupCardApplePromotions.collectAsStateWithLifecycle()
    val nativeProviderState = rememberNativeCatalogProviderState(viewModel)
    val appleAlbumDetail = nativeProviderState.appleAlbumDetail
    val appleArtistDetail = nativeProviderState.appleArtistDetail
    val appleAlbumNavigation = nativeProviderState.appleAlbumNavigation
    val appleArtistNavigation = nativeProviderState.appleArtistNavigation
    val discogsRoute = nativeProviderState.discogsRoute
    val discogsBrowseId = nativeProviderState.discogsBrowseId
    val discogsDetail = nativeProviderState.discogsDetail
    val discogsReadAllowed = nativeProviderState.discogsReadAllowed
    val discogsNativeVisual = nativeProviderState.discogsNativeVisual
    val appleReadAllowed = nativeProviderState.appleReadAllowed
    val selectedSearchProviderKey by viewModel.selectedSearchProviderKey.collectAsStateWithLifecycle()
    // Preserve the existing origins and search validation, but collect their
    // Compose state outside this near-64-KiB activity method.
    val visibleSearchSources = com.music.aria.ui.rememberNativeSearchProviderTabs(
        viewModel = viewModel,
        searchTabSelected = selectedTab == TAB_SEARCH,
        searchSource = searchSource,
        selectedSearchProviderKey = selectedSearchProviderKey,
        catalogLabel = stringResource(R.string.search_origin_general),
        localLabel = stringResource(R.string.search_origin_local),
    )
    val libraryResults by viewModel.libraryResults.collectAsStateWithLifecycle()
    val addonResults by viewModel.addonResults.collectAsStateWithLifecycle()
    val signedIn by viewModel.signedIn.collectAsStateWithLifecycle()
    val incomingJamInvite by JamInviteLink.pending.collectAsStateWithLifecycle()
    var activeJamInviteCode by rememberSaveable { mutableStateOf<String?>(null) }
    var activeJamInviteServer by rememberSaveable { mutableStateOf<String?>(null) }

    // An invite is navigation and an action: reveal the Jam settings page now,
    // then let that page join once an account is available. Keeping the code
    // here lets a sign-in round trip return to the invite it started from.
    LaunchedEffect(incomingJamInvite) {
        val invite = incomingJamInvite ?: return@LaunchedEffect
        activeJamInviteCode = invite.code
        activeJamInviteServer = invite.serverUrl
        dismissPlayer()
        showReplay = false
        replayStory = null
        showReplayShare = false
        showAccountScrobbling = false
        showSources = false
        showEqualizer = false
        showHistory = false
        showDiscord = false
        showSpotify = false
        libraryShowAll = null
        viewModel.clearDetail()
        showSettings = true
        showListenTogether = true
        JamInviteLink.handled()
    }
    LaunchedEffect(signedIn, activeJamInviteCode) {
        if (signedIn && activeJamInviteCode != null) {
            showSettings = true
            showListenTogether = true
        }
    }
    val account by viewModel.account.collectAsStateWithLifecycle()
    val historyState by viewModel.history.collectAsStateWithLifecycle()
    val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
    val lyricsSource by viewModel.lyricsSource.collectAsStateWithLifecycle()
    val lyricsChecked by viewModel.lyricsChecked.collectAsStateWithLifecycle()
    val lyricsProviderStates by viewModel.lyricsProviderStates.collectAsStateWithLifecycle()
    val searchHistory by viewModel.searchHistory.collectAsStateWithLifecycle()
    val searchSuggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val searchLoadingMore by viewModel.searchLoadingMore.collectAsStateWithLifecycle()
    val searchScrollReset by viewModel.searchScrollReset.collectAsStateWithLifecycle()
    val detailStack by viewModel.detailStack.collectAsStateWithLifecycle()
    val releaseLibrary by viewModel.releaseLibrary.collectAsStateWithLifecycle()
    val detail = detailStack.lastOrNull()
    val artistAuthorial=com.music.aria.ui.rememberAriaArtistAuthorial(detail?.browseId,selectedTab)
    // Provider-owned album overlays retain the tab from which their card was
    // tapped. Only source/data changes; the user never "teleports" from
    // Home or Explore into the Search tab to view the same native album.
    var appleShelfReturnTab by remember { mutableStateOf<Int?>(null) }
    // Storefront-scoped IDs render through the same first-party native detail
    // building blocks. They never enter the MusicBrainz/YouTube detail stack.
    val appleNativeSelection = nativeProviderState.appleDetail(
        com.music.aria.ui.screens.appleDetailVisibleOnTab(
            selectedTab, TAB_SEARCH, appleShelfReturnTab,
        ) && detail == null,
    )
    val appleNativeKind = appleNativeSelection.kind
    val appleNativeDetailOpen = appleNativeKind != AppleNativeDetailKind.NONE
    val appleNativeRouteKey = appleNativeSelection.browseId
    val appleSharedVisual = appleNativeSelection.visual
    val visualDetail = detail ?: appleSharedVisual?.page ?: discogsNativeVisual?.page
    // Local Music, Downloads and the other device folders draw as release
    // pages, but they have no artwork to wash the top inset in, so they keep
    // the plain bar; their top bar trades the overflow for a sort-and-view
    // menu, and keeps the account photo.
    //
    // A downloaded playlist's page is under `local:` too and is none of that: it
    // has a cover and a track list, so it takes the bar every other release page
    // takes — as does an album or artist opened out of a folder. Hence the
    // folder question rather than the prefix.
    val isLocalDetail = detail?.browseId.isDeviceFolder()
    // An album or playlist page: the one whose top bar carries its search,
    // sort and overflow controls.
    val isReleaseDetail = detail != null && !isLocalDetail && detail.type != BrowseType.ARTIST
    // Not keyed on the browse id and not remembered here: each page's choice
    // lives in AppSettings keyed by that page — Spotify-style, one playlist's
    // order never imposes itself on another, and every page keeps its own
    // across visits.
    val detailSongSorts by AppSettings.detailSongSorts.collectAsStateWithLifecycle()
    val activeDetailSortId = detail?.browseId ?: appleSharedVisual?.page?.browseId
        ?: discogsNativeVisual?.page?.browseId
    val songSort = activeDetailSortId?.let { detailSongSorts[it] } ?: SongSort.DEFAULT
    var songSortMenuOpen by remember { mutableStateOf(false) }
    var detailSortMenuAnchor by remember {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    val pinEditorState = rememberLibraryPinsEditorState(
        context, selectedTab, TAB_LIBRARY,
    )
    var rootSettingsOverflowOpen by remember { mutableStateOf(false) }
    var rootSettingsOverflowAnchor by remember {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    // Close the root overlay on navigation; no menu state leaks to another tab.
    LaunchedEffect(selectedTab, detail?.browseId, showSettings) {
        rootSettingsOverflowOpen = false
    }
    var catalogAlbumOverflowOpen by remember(activeDetailSortId) { mutableStateOf(false) }
    var catalogAlbumOverflowAnchor by remember(activeDetailSortId) {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    // iTunes owns exact storefront IDs, so it uses the same native ⋯ launcher
    // but never inherits MusicBrainz ratings or legacy queue commands.
    var providerDetailOverflowOpen by remember(activeDetailSortId, selectedTab, activeCanonicalGenre?.tag) { mutableStateOf(false) }
    val providerShelfHeld = remember(activeDetailSortId, selectedTab, activeCanonicalGenre?.tag, detailActiveShelf?.title) {
        com.music.aria.ui.screens.ProviderShelfHeldState()
    }
    // A device folder's equivalents — its sort and whether it is a grid —
    // kept apart for Downloads and shared by every other folder, as they
    // always were. Up here because both the page and the top bar's menu read
    // them.
    val downloadedMusicSort by AppSettings.downloadedMusicSort.collectAsStateWithLifecycle()
    val localMusicSort by AppSettings.localMusicSort.collectAsStateWithLifecycle()
    val downloadedMusicViewType by AppSettings.downloadedMusicViewType.collectAsStateWithLifecycle()
    val localMusicViewType by AppSettings.localMusicViewType.collectAsStateWithLifecycle()
    val folderSortOf: (String) -> LocalMusicSort = { id ->
        if (id == "local:downloads") downloadedMusicSort else localMusicSort
    }
    val folderViewTypeOf: (String) -> LibraryViewType = { id ->
        if (id == "local:downloads") downloadedMusicViewType else localMusicViewType
    }
    var folderMenuOpen by remember { mutableStateOf(false) }
    var folderMenuAnchor by remember {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    // Whether the open release page's filter box is up. Held out here with the
    // sort control because the button that opens it sits in the top bar beside
    // it, and reset with the page so a filter never follows you to the next one.
    var detailSearching by rememberSaveable(activeDetailSortId) { mutableStateOf(false) }
    val likeStatuses by viewModel.likeStatuses.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()

    // Settings has no tab of its own — it sits on top of whatever tab was
    // selected. A pushed album/artist page (from the player, search, etc.)
    // should surface above it rather than being hidden behind it.
    LaunchedEffect(detail) { if (detail != null) showSettings = false }
    LaunchedEffect(signedIn, showAccountScrobbling, settingsSubScreen) {
        if (signedIn && (showAccountScrobbling || settingsSubScreen == "account_scrobbling")) {
            viewModel.loadAccount()
        }
    }
    LaunchedEffect(
        detail?.browseId, appleNativeRouteKey, discogsBrowseId,
    ) {
        detailActiveShelf = null
    }
    LaunchedEffect(showSettings) {
        if (!showSettings) {
            settingsSection = null
            showAccountScrobbling = false
            showSpotify = false
        }
    }

    // The Downloads page is a snapshot of the folder, taken when it was opened.
    // Saving a track or deleting one while it is on screen changes what belongs
    // on it — and now that the page groups by artist and album, a stale list is
    // stale counts and a missing row in three places rather than one. So it is
    // taken again whenever the record of what's on disk changes.
    val savedDownloads by Downloads.saved.collectAsStateWithLifecycle()
    val localMusicFolderUri by AppSettings.localMusicFolderUri.collectAsStateWithLifecycle()
    val filterNonMusicAudio by AppSettings.filterNonMusicAudio.collectAsStateWithLifecycle()
    val webdavUrl by AppSettings.webdavUrl.collectAsStateWithLifecycle()
    val smbHost by AppSettings.smbHost.collectAsStateWithLifecycle()
    val librarySort by AppSettings.librarySort.collectAsStateWithLifecycle()
    // The releases those files were asked for as — read here rather than in the
    // page so the Downloads folder recomposes when one is added, the same way it
    // does when a file is.
    val savedCollections by Downloads.collections.collectAsStateWithLifecycle()
    // The playlists and albums among them, for the Library page's On Device
    // shelf. Read off both records: the collection record is what says a
    // release was downloaded whole, and what is on disk is what says it still
    // has anything left to open.
    val downloadedReleases = remember(savedCollections, savedDownloads) {
        Downloads.savedReleases()
    }
    // Playlists imported without (or instead of) a YouTube Music account live
    // in the app's own store, and sit on the same shelf as the downloaded ones.
    val localPlaylists by com.music.aria.data.spotify.LocalPlaylistStore.playlists.collectAsStateWithLifecycle()
    val localPlaylistItems = localPlaylists.map { playlist ->
        ShelfItem(
            title = playlist.title,
            subtitle = stringResource(R.string.local_playlist_subtitle, playlist.songs.size),
            thumbnailUrl = playlist.songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl,
            videoId = null,
            browseId = playlist.browseId,
        )
    }

    // Feed content is provider-neutral. MusicBrainz is a metadata source,
    // not a second Home/Explore screen; continue using HomeScreen's cards.
    val cachedCanonicalRows =
        (canonicalDiscoveryCatalog as? UiState.Success)?.data.orEmpty()
    val canonicalReleasesHeading = stringResource(R.string.shelf_new_releases)
    val canonicalPicksHeading = stringResource(R.string.shelf_quick_picks)
    val canonicalTrendingHeading = stringResource(R.string.shelf_trending)
    val canonicalCommunityHeading = stringResource(R.string.shelf_listenbrainz_community)
    val canonicalPersonalHeading = stringResource(R.string.shelf_for_you)
    val canonicalGenresHeading = stringResource(R.string.explore_genres)
    val canonicalPublicAlbumsHeading = stringResource(R.string.albums)
    val canonicalPublicSinglesHeading = stringResource(R.string.canonical_singles_eps)
    val canonicalPublicMoreHeading = stringResource(R.string.more)
    val canonicalHomeGlobalDiscoveryHeading = stringResource(R.string.home_global_discovery)
    val popularityCandidateIds = remember(cachedCanonicalRows) {
        canonicalPublicPopularityCandidates(cachedCanonicalRows)
    }
    // Explore is only the genre index. Public and opted-in discovery requests
    // feed Home, and never manufacture a playable MediaAsset.

    val canonicalFeedDate = rememberCatalogEditorialUtcDate()
    // Apple-first only queries its eligible secondary if the primary really
    // settled without a usable Apple product. Loading is never a miss.


    // Apple genre discovery is native: no MusicBrainz seed is required.


    // Keep the saved-collection adapter, without private picks or playback rankings.
    val canonicalHomeShelves =
        com.music.aria.ui.rememberCanonicalCuratedHomeShelves(
            downloadedReleases, cachedCanonicalRows, canonicalWorldwideReleases,
            emptyList(), emptyList(),
            emptyList(), emptyList(),
            canonicalReleasesHeading, canonicalPicksHeading, canonicalTrendingHeading,
            canonicalFeedDate,
        )
    // Compose-side editorial effects are isolated so the merged REA/IDM
    // activity does not overflow the 64-KiB JVM limit on a single method.
    CanonicalHomeEditorialEffects(
        viewModel = viewModel,
        selectedTab = selectedTab,
        popularityCandidateIds = popularityCandidateIds,
        cachedCanonicalRows = cachedCanonicalRows,
        catalogEditorialOrder = catalogEditorialOrder,
        listenBrainzAccountEnabled = listenBrainzAccountEnabled,
        listenBrainzAccountToken = listenBrainzAccountToken,
        appleHomeReleases = appleHomeReleases,
        discogsHomeReleases = discogsHomeReleases,
        discogsGenreReleases = discogsGenreReleases,
        amsEditorial = catalogRuntime.amsEditorial,
        activeCanonicalGenre = activeProviderGenre,
        canonicalGenreResults = canonicalGenreResults,
        appleGenreReleases = appleGenreReleases,
        genrePopularityAuthorized = genrePopularityAuthorized,
        canonicalWorldwideLoading = canonicalWorldwideLoading,
        canonicalHomeShelves = canonicalHomeShelves,
        canonicalReleasesHeading = canonicalReleasesHeading,
    )


    // Explore reuses the native shelf UI, but not Home's entire curated feed.
    // The current community week chart leads only when its exact Recording
    // MBIDs have catalog rows. Otherwise keep the existing all-time public
    // evidence rather than suggesting that a chart with no matches is empty.
    // A remember block freezes time unless freshness is a state input. Wake
    // once at the earliest cache/upstream expiry to retire a weekly chart even
    // when Explore remains open without any unrelated recomposition.
    val sitewideFreshnessNowMs = rememberCatalogSitewideFreshness(
        active = selectedTab == TAB_HOME || selectedTab == TAB_EXPLORE,
        selectedTab = selectedTab,
        snapshot = canonicalExploreSitewide,
        onExpiry = viewModel::loadCanonicalExploreSitewide,
    )
    // Small composable projection, not more bytecode inside AriaApp.
    val homeCommunity = com.music.aria.ui.rememberCanonicalHomeCommunityShelves(
        cachedRows = cachedCanonicalRows,
        publicPopularity = canonicalExplorePublicPopularity,
        sitewide = canonicalExploreSitewide,
        nowMs = sitewideFreshnessNowMs,
        authorized = genrePopularityAuthorized,
        communityHeading = canonicalCommunityHeading,
        trendingHeading = canonicalTrendingHeading,
    )
    val canonicalCommunityShelf = homeCommunity.community
    val weeklyArtistShelf = homeCommunity.weeklyArtists
    val worldwideTrendingShelf = homeCommunity.weeklyTrending
    // The same HomeScreen shelf compositor displays private recommendations;
    // their MBIDs and per-user scores never contaminate public popularity.
    // Tick on expiration so the section disappears even if Explore stays open.
    val personalRecommendationNowMs = rememberCatalogPersonalFreshness(
        active = selectedTab == TAB_HOME && listenBrainzAccountEnabled &&
            listenBrainzAccountToken.isNotBlank(),
        selectedTab = selectedTab,
        snapshot = canonicalPersonalRecommendations,
        accountEnabled = listenBrainzAccountEnabled,
        accountToken = listenBrainzAccountToken,
        onExpiry = viewModel::loadCanonicalPersonalRecommendations,
    )
    val canonicalPersonalShelf = remember(
        canonicalPersonalRecommendations, canonicalPersonalHeading,
        personalRecommendationNowMs, listenBrainzAccountEnabled, listenBrainzAccountToken,
    ) {
        if (com.music.aria.ui.homePersonalAccessAllowed(
                listenBrainzAccountEnabled, listenBrainzAccountToken,
                canonicalPersonalRecommendationIsFresh(
                    canonicalPersonalRecommendations, personalRecommendationNowMs,
                ),
            )
        ) canonicalPersonalRecommendationShelf(
            rows = canonicalPersonalRecommendations.verifiedRows,
            rankings = canonicalPersonalRecommendations.recordings,
            heading = canonicalPersonalHeading,
        ) else null
    }
    val authorizedCountryChartShelf = chartRuntime.shelf
    val canonicalHomePublicPlaylists = publicPlaylistUi.homeShelf
    // Provider-neutral selection owns editorial precedence. Native source
    // adapters own their own cards and IDs; local/server media stays separate.
    val catalogMb = com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ
    val catalogApple = com.music.aria.data.providers.BuiltInProviderKeys.ITUNES
    val catalogDiscogs = com.music.aria.data.providers.BuiltInProviderKeys.DISCOGS
    val catalogAms = com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB
    val amsHomePaging = catalogRuntime.amsEditorial.paging[null]
    val canonicalHomeEditorialSelection =
        com.music.aria.ui.rememberCanonicalHomeEditorialSelection(
            canonicalHomeShelves, appleHomeReleases, catalogEditorialOrder,
            canonicalWorldwideLoading, canonicalReleasesHeading,
            canonicalHomeGlobalDiscoveryHeading, canonicalFeedDate,
            musicBrainzRows = cachedCanonicalRows + canonicalWorldwideReleases,
            picksHeading = canonicalPicksHeading,
            albumsHeading = canonicalPublicAlbumsHeading,
            singlesHeading = canonicalPublicSinglesHeading,
            moreHeading = canonicalPublicMoreHeading,
            discogsEditorial = discogsHomeReleases,
            amsEditorial = catalogRuntime.amsEditorial.home,
        )
    val canonicalHomePaging by viewModel.canonicalHomePaging.collectAsStateWithLifecycle()
    val appleHomeVerifiedPool by viewModel.appleHomeVerifiedPool.collectAsStateWithLifecycle()
    val appleHomeRevealedCount by viewModel.appleHomeRevealedCount.collectAsStateWithLifecycle()
    val discogsHomePaging by viewModel.discogsNativeCatalog.homePaging.collectAsStateWithLifecycle()
    val homeAppleEligibleExtras = com.music.aria.ui.appleHomeUnshownVerified(
        appleHomeVerifiedPool,
        (canonicalHomeEditorialSelection.state as? UiState.Success)?.data.orEmpty(), canonicalFeedDate,
    ).size
    val homeHasMoreVerified = when (canonicalHomeEditorialSelection.admittedProvider) {
        catalogMb -> canonicalHomePaging.hasMore
        catalogApple -> homeAppleEligibleExtras > appleHomeRevealedCount
        catalogDiscogs -> discogsHomePaging.hasMore
        catalogAms -> amsHomePaging?.hasMore == true
        else -> false
    }
    val loadNextVerifiedHomePage: () -> Unit = {
        when (canonicalHomeEditorialSelection.admittedProvider) {
            catalogMb -> viewModel.loadMoreCanonicalHome()
            catalogApple -> viewModel.revealMoreAppleHome()
            catalogDiscogs -> viewModel.discogsNativeCatalog.loadMoreHomeEditorial()
            catalogAms -> viewModel.appleMusicWebEditorialUi.loadNext(null)
        }
    }
    val canonicalHomeDisplayShelves =
        com.music.aria.ui.rememberCanonicalHomeDisplayShelves(
            canonicalHomeShelves, canonicalHomeEditorialSelection, canonicalHomePublicPlaylists,
            authorizedCountryChartShelf, canonicalCommunityShelf, canonicalPersonalShelf,
            weeklyArtistShelf, canonicalHomePaging,
            appleHomeVerifiedPool, appleHomeRevealedCount, discogsHomePaging, amsHomePaging, canonicalFeedDate,
        )
    val homeChartRole=com.music.aria.data.model.CatalogShelfRole.HOME_BR_ALBUM_CHART
    val brAlbumChart=if(chartProvider==catalogAms)(chartRuntime.albums["br"] as? UiState.Success)?.data else null
    val brAlbumSource=remember(brAlbumChart){brAlbumChart?.let{com.music.aria.ui.projectAmsAlbumChartCollection(it)}}
    var homeChartCount by remember(brAlbumChart?.fetchedAtMs,chartProvider){mutableIntStateOf(20)}
    val homeChartShelf=remember(brAlbumChart,homeChartCount){
        com.music.aria.ui.projectAmsBrazilHomeAlbumChart(brAlbumChart,homeChartCount)
    }
    LaunchedEffect(selectedTab,chartProvider,canonicalHomeDisplayShelves.isNotEmpty()){
        if(selectedTab==TAB_HOME&&chartProvider==catalogAms&&canonicalHomeDisplayShelves.isNotEmpty())
            viewModel.loadAppleCountryAlbumChart("br",provider=chartProvider)
    }
    val homeBaseWithChart=ariaYtmEditorial.home(canonicalHomeDisplayShelves+listOfNotNull(homeChartShelf))
    val homeHistory=com.music.aria.ui.rememberAriaHomeHistory(selectedTab==TAB_HOME)
    val homeFocus=com.music.aria.ui.rememberAriaHomeFocus(homeHistory.currentSession(),selectedTab==TAB_HOME)
    val homeFocusRole=com.music.aria.data.model.CatalogShelfRole.HOME_FOCUS
    val homeLiveRole=com.music.aria.data.model.CatalogShelfRole.HOME_LIVE
    val homeAuthorialRole=com.music.aria.data.model.CatalogShelfRole.HOME_AUTHORIAL_PLAYLISTS
    val homeFocusShelf=homeFocus.shelf(homeFocusRole,homeBaseWithChart)
    val homeLiveShelf=homeFocus.shelf(homeLiveRole,homeBaseWithChart+listOfNotNull(homeFocusShelf))
    val homeAuthorialShelf=homeFocus.authorialShelf()
    val homePeriods=com.music.aria.ui.rememberAriaHomePeriods(homeHistory.currentSession(),selectedTab==TAB_HOME)
    val homeYearsRole=com.music.aria.data.model.CatalogShelfRole.HOME_AUTHORIAL_YEARS
    val homeDecadesRole=com.music.aria.data.model.CatalogShelfRole.HOME_AUTHORIAL_DECADES
    val homeHistoryBase=homeFocus.stations(homeBaseWithChart)+listOfNotNull(homeAuthorialShelf,homePeriods.shelf(homeDecadesRole),homePeriods.shelf(homeYearsRole),homeFocusShelf,homeLiveShelf)
    val homeHistoryShelf=homeHistory.shelf(homeHistoryBase)
    androidx.compose.runtime.SideEffect{
        homeHistory.commitVisible(homeHistoryShelf);homeFocus.commitVisible(homeFocusShelf);homeFocus.commitVisible(homeLiveShelf);homeFocus.commitStations(homeHistoryBase);ariaYtmEditorial.commitHome(homeBaseWithChart)
    }
    val musicDisabled=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value?.disabledMusicFeatures.orEmpty()
    val canonicalHomeState = com.music.aria.ui.projectCanonicalHomeState(
        homeHistoryBase+listOfNotNull(homeHistoryShelf), canonicalHomeEditorialSelection,
    ).musicShelves(musicDisabled)
    /** Refresh only the preferred authorized editorial provider; retry
     * fallback is decided by the same ordered policy after an empty result. */
    val refreshCanonicalGenreEditorial: (String, Boolean) -> Unit = { tag, force ->
        // A source with no taxonomy contract for this style is not a
        // refresh target. In Apple -> Discogs mode a K-pop-substyle Retry
        // must reach Discogs, not turn into an inert Apple-only action.
        val refreshSource = catalogEditorialOrder.firstOrNull { source ->
            val nativeOwner = com.music.aria.data.catalog.metadata.nativeGenreRouteProvider(tag)
            if (nativeOwner != null) source == nativeOwner
            else when (source) {
                catalogApple -> com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy.supports(tag)
                com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB ->
                    com.music.aria.ui.appleMusicWebGenreSupported(tag)
                else -> true
            }
        }
        when (refreshSource) {
            catalogMb -> viewModel.loadCanonicalGenre(tag, force)
            catalogDiscogs -> viewModel.discogsNativeCatalog.loadGenreEditorial(tag, force)
            com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB ->
                viewModel.loadAmsGenreEditorial(tag, force)
            catalogApple -> {
                viewModel.loadAppleGenreEditorial(tag, emptyList(), force)
                if (catalogMb in catalogEditorialOrder)
                    viewModel.loadCanonicalGenreSupplement(tag, force)
            }
            else -> Unit
        }
    }
    val activeGenrePlaylists = activeProviderGenre?.tag?.let { tag ->
        canonicalPublicPlaylists[tag].orEmpty()
    }.orEmpty()
    val canonicalGenrePaging by viewModel.canonicalGenrePaging.collectAsStateWithLifecycle()
    val discogsGenrePaging by viewModel.discogsNativeCatalog.genrePaging
        .collectAsStateWithLifecycle()
    val appleGenreVisibleCounts by viewModel.appleGenreVisibleCounts.collectAsStateWithLifecycle()
    val activeGenrePagingTag = activeProviderGenre?.tag
    val appleGenreRevealed = activeGenrePagingTag?.let(appleGenreVisibleCounts::get) ?: 24
    val discoveryGenreLabel = com.music.aria.ui.contextualPlaylistGenreQuery(
        activeGenrePagingTag, discoveredGenres, catalogEditorialOrder,
    )
    val nativeGenrePopularity = com.music.aria.ui.rememberNativeItunesGenrePopularity(
        viewModel = viewModel,
        tag = activeGenrePagingTag,
        enabled = selectedTab == TAB_EXPLORE &&
            activeGenrePagingTag?.let { tag ->
                com.music.aria.ui.shouldDispatchCanonicalGenreSource(
                    tag, catalogApple, catalogEditorialOrder, viewModel.canonicalGenreResultTag,
                    canonicalGenreResults, appleGenreReleases, discogsGenreReleases,
                    catalogRuntime.amsEditorial.genres,
                )
            } == true,
        releases = activeGenrePagingTag?.let(appleGenreReleases::get),
        genreLabel = discoveryGenreLabel,
    )
    val amsGenrePopularity = com.music.aria.ui.rememberNativeAmsGenrePopularity(
        viewModel = viewModel,
        tag = activeGenrePagingTag,
        enabled = selectedTab == TAB_EXPLORE &&
            activeGenrePagingTag?.let { tag ->
                com.music.aria.ui.shouldDispatchCanonicalGenreSource(
                    tag, com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB,
                    catalogEditorialOrder, viewModel.canonicalGenreResultTag,
                    canonicalGenreResults, appleGenreReleases, discogsGenreReleases,
                    catalogRuntime.amsEditorial.genres,
                )
            } == true,
        shelves = activeGenrePagingTag?.let(catalogRuntime.amsEditorial.genres::get),
        genreLabel = discoveryGenreLabel,
    )
    val discogsGenrePopularity = com.music.aria.ui.rememberNativeDiscogsGenrePopularity(
        viewModel = viewModel,
        tag = activeGenrePagingTag,
        enabled = selectedTab == TAB_EXPLORE &&
            activeGenrePagingTag?.let { tag ->
                com.music.aria.ui.shouldDispatchCanonicalGenreSource(
                    tag, com.music.aria.data.providers.BuiltInProviderKeys.DISCOGS,
                    catalogEditorialOrder, viewModel.canonicalGenreResultTag,
                    canonicalGenreResults, appleGenreReleases, discogsGenreReleases,
                    catalogRuntime.amsEditorial.genres,
                )
            } == true,
        shelves = activeGenrePagingTag?.let(discogsGenreReleases::get),
        paging = discogsGenrePaging,
        genreLabel = discoveryGenreLabel,
    )
    val genreCommunityAccess = com.music.aria.ui.rememberGenreCommunityAccess()
    val activeMusicBrainzCommunityTag = activeGenrePagingTag?.takeIf { tag ->
        selectedTab == TAB_EXPLORE &&
            com.music.aria.ui.shouldDispatchCanonicalGenreSource(
                tag, catalogMb, catalogEditorialOrder, viewModel.canonicalGenreResultTag,
                canonicalGenreResults, appleGenreReleases, discogsGenreReleases,
                catalogRuntime.amsEditorial.genres,
            )
    }
    val musicBrainzCommunityRows = com.music.aria.ui.rememberMusicBrainzCommunityRows(
        viewModel, activeMusicBrainzCommunityTag,
    )
    val amsSignedIndexSupplement = selectedTab == TAB_EXPLORE &&
        activeGenrePagingTag?.let { tag ->
            com.music.aria.ui.shouldSupplementAmsWithSignedIndex(
                tag, catalogEditorialOrder, catalogRuntime.amsEditorial.genres[tag],
            )
        } == true
    val musicBrainzIndexResolution = com.music.aria.ui.rememberMusicBrainzInstalledIndexResolution(
        viewModel, if (amsSignedIndexSupplement) activeGenrePagingTag else activeMusicBrainzCommunityTag,
        amsSupplement = amsSignedIndexSupplement,
    )
    val canonicalGenreBase = com.music.aria.ui.projectCanonicalGenreDisplay(
        tag = activeProviderGenre?.tag,
        genrePlaylists = activeGenrePlaylists,
        playlistHeading = stringResource(R.string.playlists),
        appleByTag = appleGenreReleases,
        musicBrainzRows = canonicalGenreResults,
        ordered = catalogEditorialOrder,
        releasesHeading = canonicalReleasesHeading,
        musicBrainzResultTag = viewModel.canonicalGenreResultTag,
        genreArtists = canonicalGenreArtists,
        genrePopular = canonicalGenrePopular,
        genrePopularityAuthorized = genrePopularityAuthorized,
        todayIsoDate = canonicalFeedDate,
        discogsByTag = discogsGenreReleases,
        musicBrainzPaging = canonicalGenrePaging,
        discogsPaging = discogsGenrePaging,
        appleVisibleCount = appleGenreRevealed,
        amsByTag = catalogRuntime.amsEditorial.genres,
        amsPagingByTag = catalogRuntime.amsEditorial.paging,
        nativePopularity = nativeGenrePopularity.snapshot,
        nativeRecordingEvidence = nativeGenrePopularity.evidence,
        amsPopularity = amsGenrePopularity.snapshot,
        amsRecordingEvidence = amsGenrePopularity.evidence,
        discogsPopularity = discogsGenrePopularity.snapshot,
        discogsRecordingEvidence = discogsGenrePopularity.evidence,
        communityLabel = discoveryGenreLabel,
        itunesCommunity = nativeGenrePopularity.community,
        amsCommunity = amsGenrePopularity.community,
        discogsCommunity = discogsGenrePopularity.community,
        mbCommunityRows = musicBrainzCommunityRows,
        communityAuthorized = genreCommunityAccess,
        mbIndexResolution = musicBrainzIndexResolution,
    )
    val legacyGenreSourceDisplay = com.music.aria.ui.rememberAriaSourceGenreDisplay(
        viewModel.appleMusicWebEditorialUi, activeGenrePagingTag, selectedTab == TAB_EXPLORE,
        catalogEditorialOrder, canonicalGenreBase, catalogRuntime.amsEditorial.sourceGenre,
    )
    val canonicalGenreSourceDisplay=ariaYtmEditorial.genre(legacyGenreSourceDisplay)
    val pagedGenre = com.music.aria.ui.rememberAriaPagedGenreUiState(activeCanonicalGenre?.tag, selectedTab == TAB_EXPLORE)
    val canonicalGenreDisplay = pagedGenre.derive(canonicalGenreSourceDisplay).let { it.copy(state=it.state.musicShelves(musicDisabled)) }
    androidx.compose.runtime.SideEffect { pagedGenre.commitVisible(canonicalGenreDisplay) }
    val hiddenDiscoveryKey=pagedGenre.hiddenDiscoveryPrimeKey(canonicalGenreSourceDisplay)
    androidx.compose.runtime.LaunchedEffect(pagedGenre,hiddenDiscoveryKey,musicDisabled.contains(MusicFeature.DISCOVERY)) {
        if(MusicFeature.DISCOVERY !in musicDisabled && hiddenDiscoveryKey!=null)pagedGenre.primeHiddenDiscovery(canonicalGenreSourceDisplay)
    }
    val canonicalGenreState = canonicalGenreDisplay.state
    val genreMbOwnsReleases = canonicalGenreDisplay.editorialProvider == catalogMb
    val genreDiscogsOwnsReleases = canonicalGenreDisplay.editorialProvider == catalogDiscogs
    val genreAppleOwnsReleases = canonicalGenreDisplay.editorialProvider == catalogApple
    val genreAmsOwnsReleases = canonicalGenreDisplay.editorialProvider == catalogAms
    val amsGenrePaging = activeGenrePagingTag?.let { catalogRuntime.amsEditorial.paging[it] }
    val appleGenreAvailable = activeGenrePagingTag?.let { tag ->
        com.music.aria.ui.appleSourceGenreCandidates(
            tag, (appleGenreReleases[tag] as? UiState.Success)?.data.orEmpty(), canonicalFeedDate,
        ).size
    } ?: 0
    val genrePagingHasMore = when {
        genreMbOwnsReleases -> canonicalGenrePaging.tag == activeCanonicalGenre?.tag &&
            canonicalGenrePaging.nextOffset != null
        genreDiscogsOwnsReleases -> discogsGenrePaging.tag == activeCanonicalGenre?.tag &&
            discogsGenrePaging.hasMore
        genreAppleOwnsReleases -> appleGenreAvailable > appleGenreRevealed
        genreAmsOwnsReleases -> amsGenrePaging?.hasMore == true
        else -> false
    }
    val genrePagingIsLoading = when {
        genreMbOwnsReleases -> canonicalGenrePaging.loading
        genreDiscogsOwnsReleases -> discogsGenrePaging.loading
        genreAmsOwnsReleases -> amsGenrePaging?.loading == true
        else -> false
    }
    val loadNextVerifiedGenrePage: (String) -> Unit = { tag ->
        when {
            genreMbOwnsReleases -> viewModel.loadMoreCanonicalGenre(tag)
            genreDiscogsOwnsReleases ->
                viewModel.discogsNativeCatalog.loadMoreGenreEditorial(tag)
            genreAppleOwnsReleases -> viewModel.revealNextAppleGenrePage(tag)
            genreAmsOwnsReleases && tag == activeGenrePagingTag -> viewModel.appleMusicWebEditorialUi.loadNext(tag)
        }
    }
    // What a browse id is recorded under in Downloads.collections, when it names
    // a release downloaded whole — see BrowseTarget.downloadId. A downloaded
    // playlist's own page and its card both carry the id under the
    // `local:playlist:` prefix; a release still reachable by its real id (an
    // album's own page, a search hit) is looked up directly under that instead.
    val downloadIdFor: (String?) -> String? = { id ->
        id?.let { Downloads.recordIdOf(it) ?: it }?.takeIf { it in savedCollections }
    }
    com.music.aria.ui.LocalDetailFreshnessEffects(
        viewModel = viewModel,
        detail = detail,
        savedDownloads = savedDownloads,
        savedCollections = savedCollections,
        localMusicFolderUri = localMusicFolderUri,
        filterNonMusicAudio = filterNonMusicAudio,
        webdavUrl = webdavUrl,
        smbHost = smbHost,
    )
    val controller = rememberMediaController()
    val executeSmartCollection = rememberSmartCollectionBatchAction(controller)
    val executeAriaStation=com.music.aria.ui.rememberAriaStationAction(controller)
    val executeCatalogLibraryTrack = com.music.aria.ui.screens.rememberCatalogLibraryTrackAction(controller)
    val executeAmsCatalogCollection = com.music.aria.ui.screens.rememberAmsCatalogLibraryCollectionAction(controller)
    fun executeCatalogLibraryCollection(
        references: List<com.music.aria.ui.screens.CatalogLibraryTrackReference>,
        selectedIndex: Int?, shuffle: Boolean, isCurrent: () -> Boolean, onUnavailable: () -> Unit,
    ) = executeAmsCatalogCollection(
        references, CanonicalCollectionIntent.PLAY_NOW, selectedIndex, shuffle, emptyList(), null, isCurrent, onUnavailable,
    )
    fun executeCatalogLibraryCollectionIntent(
        references: List<com.music.aria.ui.screens.CatalogLibraryTrackReference>,
        intent: CanonicalCollectionIntent, requireFirst: Boolean, shuffle: Boolean,
        isCurrent: () -> Boolean, onUnavailable: () -> Unit,
    ) = executeAmsCatalogCollection(
        references, intent, if (requireFirst) 0 else null, shuffle, emptyList(), null, isCurrent, onUnavailable,
    )
    val player = rememberPlayerState(controller)
    val recoveryNotice by PlaybackRecoveryNotices.notice.collectAsStateWithLifecycle()
    // A resume in a party is performed on the instant the server schedules, not
    // when it was pressed, and nothing about the player moves in between — so
    // the transport spends that round trip drawn as though the tap never landed.
    // Folded into the buffering flag every play button already answers to, since
    // to a listener the two are the same fact: it is coming, wait.
    val awaitingPartyStart by ListenTogether.awaitingStart.collectAsStateWithLifecycle()
    val playPauseBusy = player.isLoading || awaitingPartyStart
    // Listening in a party whose host has taken the controls. Read once here
    // and handed to every surface, so the player, the mini player and the glass
    // bar can never disagree about whether this device may drive the music.
    val controlsLocked = partyState.controlsLocked
    var queueNotice by remember { mutableStateOf<QueueActionNotice?>(null) }
    var queueNoticeId by remember { mutableIntStateOf(0) }
    val showQueueNotice: (String) -> Unit = { message ->
        queueNoticeId += 1
        queueNotice = QueueActionNotice(queueNoticeId, message)
    }
    LaunchedEffect(queueNotice?.id) {
        val shown = queueNotice ?: return@LaunchedEffect
        delay(3_000)
        if (queueNotice?.id == shown.id) queueNotice = null
    }
    // Why a control did nothing, on the same strip above the mini player that
    // already answers "added to queue". Reached from every surface that had a
    // control taken away — see [ListenTogether.State.controlsLocked].
    val hostOnlyMessage = stringResource(R.string.listen_together_host_only_notice)
    val showHostOnlyNotice: () -> Unit = { showQueueNotice(hostOnlyMessage) }

    /**
     * Whether the host has taken the music, and say so if they have.
     *
     * Every way the app starts or reorders playback funnels through one of the
     * lambdas below, and each asks this first. Checked here rather than left to
     * the player: the service refuses these actions anyway, but by then the tap
     * has already been half-applied — a queue swapped with nothing to play it,
     * or a resume of whatever the party was on — which is what a listener saw
     * as the music flickering on and off.
     */
    val refusedByHost: () -> Boolean = {
        val locked = ListenTogether.state.value.controlsLocked
        if (locked) showHostOnlyNotice()
        locked
    }

    /**
     * The one play/pause every surface presses.
     *
     * In a locked party this still works — it stops and starts *this* device
     * without touching the party, which is the whole of what a listener is
     * left with. The exception is a party that is itself paused: there is
     * nothing to join and nothing to hold out of, so the tap says why instead
     * of starting a second of audio that [PartySync] then has to stop.
     */
    val togglePlayPause: () -> Unit = {
        controller?.let { c ->
            val party = ListenTogether.state.value
            if (party.controlsLocked && !party.playback.isPlaying && !c.isPlaying) {
                showHostOnlyNotice()
            } else if (c.isPlaying) {
                c.pause()
            } else {
                c.play()
            }
        }
    }
    val shuffleEnabled by QueueShuffle.enabled.collectAsStateWithLifecycle()
    // Lyrics follow whatever is playing; duration lands a beat after the track.
    // Keyed on the lyric settings too, so turning a source on or off applies to
    // the track already playing rather than only the next one.
    val syncedLyricsEnabled by AppSettings.syncedLyrics.collectAsStateWithLifecycle()
    val lyricsSources by AppSettings.lyricsSources.collectAsStateWithLifecycle()
    LaunchedEffect(player.song?.videoId, player.song?.isAudioPreview, player.durationMs, syncedLyricsEnabled, lyricsSources) {
        player.song?.let {
            viewModel.loadLyrics(
                it.videoId,
                it.title,
                it.artist,
                // The player's own length, and the catalogue's where it has
                // none yet. Paused, ExoPlayer never finishes preparing the
                // track it was skipped to, so it reports no duration at all —
                // and a lookup that waits for one waits for ever, which left
                // the lyrics of a paused track loading until it was played.
                if (it.isAudioPreview) 0L else player.durationMs.takeIf { ms -> ms > 0L } ?: it.durationMillis(),
                it.albumName,
                it.localUri.takeUnless { _ -> it.isAudioPreview },
                isAudioPreview = it.isAudioPreview,
            )
        }
    }

    // Dynamic genre decoration uses AMS evidence independently of editorial ownership.
    val appleExploreGenreCovers = com.music.aria.ui.rememberDynamicCatalogGenreCovers(
        catalogEditorialOrder, catalogRuntime.amsEditorial, viewModel.appleMusicWebEditorialUi,
        discoveredGenres, activeProviderGenre, selectedTab == TAB_EXPLORE && detail == null,
        query.takeIf { selectedTab == TAB_SEARCH && detail == null },
    )

    val homeListState = rememberLazyListState()
    // The worldwide continuation is only visible when MB owns editorial.
    // Scroll transitions are user-driven; recomposition never auto-fetches.
    com.music.aria.ui.CanonicalGenreGranularPagingEffect(
        tag = "home",
        enabled = selectedTab == TAB_HOME && detail == null &&
            canonicalHomeEditorialSelection.admittedProvider in
                setOf(catalogMb, catalogApple, catalogDiscogs, catalogAms),
        hasMore = homeHasMoreVerified,
        loading = when (canonicalHomeEditorialSelection.admittedProvider) {
            catalogMb -> canonicalHomePaging.loading
            catalogDiscogs -> discogsHomePaging.loading
            catalogAms -> amsHomePaging?.loading == true
            else -> false
        },
        listState = homeListState,
        onLoadMore = { loadNextVerifiedHomePage() },
    )
    val exploreListState = rememberLazyListState()
    // Keep expensive coroutine/composition machinery outside AriaApp's
    // enormous Compose bytecode method. One shared native warmup surface.
    CatalogArtworkWarmupEffects(
        showHome = selectedTab == TAB_HOME,
        homeShelves = canonicalHomeDisplayShelves,
        homeListState = homeListState,
        showSearch = selectedTab == TAB_SEARCH && detail == null,
        searchResults = viewModel.canonicalResults,
        showExplore = selectedTab == TAB_EXPLORE,
        showGenreDetail = activeCanonicalGenre != null,
        genreState = canonicalGenreState,
        genreCovers = appleExploreGenreCovers,
    )
    // Preserve the native genre-grid scroll when visiting an editorial detail.
    val genreListState = rememberLazyListState()
    LaunchedEffect(activeCanonicalGenre?.tag) {
        genreListState.scrollToItem(0)
    }
    // Observe real scroll-to-end transitions, not recomposition or a timer.
    // The existing HomeScreen remains the sole genre detail renderer.
    com.music.aria.ui.CanonicalGenreGranularPagingEffect(
        tag = activeProviderGenre?.tag,
        enabled = selectedTab == TAB_EXPLORE && detail == null &&
            (genreMbOwnsReleases || genreDiscogsOwnsReleases ||
                genreAppleOwnsReleases || genreAmsOwnsReleases),
        hasMore = genrePagingHasMore,
        loading = genrePagingIsLoading,
        listState = genreListState,
        onLoadMore = loadNextVerifiedGenrePage,
    )
    val libraryListState = rememberLazyListState()
    LibraryPinsEditorScrollToTop(pinEditorState, libraryListState)
    val historyListState = rememberLazyListState()
    val libraryShowAllGridState = rememberLazyGridState()
    val amsChartGridState = androidx.compose.runtime.key(amsAlbumChartRoute) { rememberLazyGridState() }
    val searchListState = rememberLazyListState()
    val currentListState = when (selectedTab) {
        TAB_HOME -> homeListState
        TAB_EXPLORE -> if (activeCanonicalGenre != null) genreListState else exploreListState
        TAB_LIBRARY -> libraryListState
        else -> searchListState
    }

    // Pull-to-refresh: the drag lives with the feed, but the indicator is the
    // line under the top bar, so the state has to be visible to both.
    val homePull = rememberPullToRefreshState()
    val explorePull = rememberPullToRefreshState()
    val libraryPull = rememberPullToRefreshState()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val currentFeed = when {
        showSettings || showAccountScrobbling || detail != null -> null
        selectedTab == TAB_HOME -> MainViewModel.Feed.HOME
        selectedTab == TAB_EXPLORE -> MainViewModel.Feed.EXPLORE
        selectedTab == TAB_LIBRARY -> MainViewModel.Feed.LIBRARY
        else -> null
    }
    // The lead shelf is listening history, so opening Home after playing
    // something is exactly when it needs re-fetching.
    LaunchedEffect(currentFeed) {
        if (currentFeed == MainViewModel.Feed.HOME) viewModel.onHomeShown()
        // Likewise for Library: a playlist created or a song liked since it
        // was last fetched is a change to exactly this page.
        if (currentFeed == MainViewModel.Feed.LIBRARY) viewModel.onLibraryShown()
    }

    val currentPull = when (currentFeed) {
        MainViewModel.Feed.HOME -> homePull
        MainViewModel.Feed.EXPLORE -> explorePull
        MainViewModel.Feed.LIBRARY -> libraryPull
        null -> null
    }
    val scrolled by remember(currentListState) {
        derivedStateOf {
            currentListState.firstVisibleItemIndex > 0 ||
                currentListState.firstVisibleItemScrollOffset > 24
        }
    }

    // A pushed album/artist/playlist page has a large header of its own — the
    // sleeve, or an artist's photo running edge to edge — which owns the title
    // until it is scrolled away, exactly as a tab's big heading does. The state
    // is hoisted because the bar lives beside that page rather than inside it,
    // and is rebuilt per page: pushing a second one must not inherit the
    // first's scroll offset.
    // As [detailListState], for Replay: its own large heading owns the title
    // until it is scrolled away, and the bar lives out here rather than on the
    // page. Rebuilt per opening so reopening starts at the top.
    val replayListState = remember(showReplay, replayLandingPage) { LazyListState() }
    val replayScrolled by remember(replayListState) {
        derivedStateOf {
            replayListState.firstVisibleItemIndex > 0 ||
                replayListState.firstVisibleItemScrollOffset > 24
        }
    }

    // AnimatedContent keeps the outgoing page composed during its fade. A
    // single state remembered from only the *current* detail id is therefore
    // handed to both the outgoing and incoming LazyColumns for that interval.
    // Compose lazy state is one-layout state: sharing it between those lists
    // can leave the incoming album attached to the disappearing artist/grid
    // layout and unable to consume scroll gestures. Keep one state per page
    // while it is on the navigation stack instead.
    val detailListStates = remember { mutableMapOf<String, LazyListState>() }
    val detailListState = detail?.browseId?.let { browseId ->
        detailListStates.getOrPut(browseId) { LazyListState() }
    } ?: remember { LazyListState() }
    // A device folder's tab and selection, kept the same way and for the same
    // reason: an album opened from the folder replaces its page until Back.
    val localFolderStates = remember { mutableMapOf<String, LocalFolderState>() }
    LaunchedEffect(
        detailStack.map { it.browseId },
        appleArtistNavigation?.browseId, appleAlbumNavigation?.browseId,
        discogsBrowseId, nativeProviderState.amsOpenRoutes,
    ) {
        val open = detailStack.mapTo(HashSet()) { it.browseId }
        // Source-native detail pages use the exact same list-state map as
        // MusicBrainz, but their identities live in their own provider
        // sessions. Keep the Apple parent artist state when an album opens.
        appleArtistNavigation?.browseId?.let(open::add)
        appleAlbumNavigation?.browseId?.let(open::add)
        discogsBrowseId?.let(open::add)
        open.addAll(nativeProviderState.amsOpenRoutes)
        detailListStates.keys.retainAll(open)
        localFolderStates.keys.retainAll(open)
    }
    val detailTitleDrop = with(LocalDensity.current) { DETAIL_TITLE_DROP.toPx() }
    val detailScrolled by remember(detailListState, detailTitleDrop) {
        derivedStateOf {
            detailListState.firstVisibleItemIndex > 0 ||
                detailListState.firstVisibleItemScrollOffset > detailTitleDrop
        }
    }

    // Held, not rebuilt. `listOf` hands back a new instance on every pass, and a
    // List is not a type the compiler can call stable, so under strong skipping
    // the bar this is handed to compares it by identity, never matches, and so
    // can never skip. This composable re-runs on every frame of a scroll — it
    // reads [scrolled] — which made the whole floating bar, both of its states
    // and every glass surface on them recompose once per frame for the length of
    // a fold. Keyed on the labels so a locale change still rebuilds it.
    val homeLabel = stringResource(R.string.home)
    val playLabel = stringResource(R.string.play)
    val exploreLabel = stringResource(R.string.explore)
    val libraryLabel = stringResource(R.string.library)
    val searchLabel = stringResource(R.string.search)
    val historyLabel = stringResource(R.string.history)
    val replayLabel = stringResource(R.string.replay)
    val queueLabel = stringResource(R.string.queue)
    val sharedLinkLabel = stringResource(R.string.shared_link)
    val tabs = remember(homeLabel, exploreLabel, libraryLabel, searchLabel) {
        listOf(
            BottomTab(homeLabel, AriaIcons.Home),
            BottomTab(exploreLabel, AriaIcons.TabExplore),
            BottomTab(libraryLabel, AriaIcons.TabLibrary),
            BottomTab(searchLabel, AriaIcons.TabSearch),
        )
    }

    val scope = rememberCoroutineScope()

    // Copies tracks to the WebDAV server, leaving the local files alone.
    // A clash suspends the batch on WebDavUploads.conflict until the dialog
    // above answers it, so this needs nothing more than the summary.
    fun uploadToWebDav(songs: List<Song>) {
        scope.launch {
            val summary = com.music.aria.data.webdav.WebDavUploads.upload(context, songs)
            if (summary.total > 0) {
                showQueueNotice(
                    context.getString(
                        R.string.webdav_upload_summary,
                        summary.uploaded,
                        summary.skipped,
                        summary.failed,
                    ),
                )
            }
            if (summary.uploaded > 0 &&
                detail?.browseId == com.music.aria.data.webdav.WebDavConfig.BROWSE_ID
            ) {
                viewModel.reloadLocalDetail(com.music.aria.data.webdav.WebDavConfig.BROWSE_ID)
            }
        }
    }

    fun playFrom(
        allSongs: List<Song>,
        allIndex: Int,
        source: QueueSource,
        boundedContext: Boolean = false,
        continuationToken: String? = null,
    ) {
        // A Spotify page lists songs it has not found on YouTube Music yet (or
        // never will); those can't be queued, so play the rest in their order.
        val selection = com.music.aria.ui.screens.selectPlayableQueueOccurrence(allSongs,allIndex) ?: return
        val songs = selection.first
        val index = selection.second
        if (songs.any { it.isAudioPreview } &&
            (CastController.state.value.casting || ListenTogether.state.value.inParty ||
                !com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull()))) return
        playRequestGeneration++
        activeRadioSeed = null
        scope.launch {
            if (refusedByHost()) return@launch
            val c = controller ?: return@launch
            val currentTimeline = player.queue.takeIf { it.size == c.mediaItemCount }
                ?: (0 until c.mediaItemCount).map { c.getMediaItemAt(it).toSong() }
            val currentIndex = c.currentMediaItemIndex

            if (ListenTogether.state.value.inParty) {
                val selectedSong = songs.getOrNull(index) ?: return@launch
                val party = ListenTogether.state.value
                val partyQueue = party.queue.items
                val partyIndex = partyQueueIndexOf(party.queue, party.playback, party.playback.track?.videoId)
                val upcomingPartyTracks = if (partyIndex >= 0) {
                    partyQueue.drop(partyIndex + 1)
                } else {
                    emptyList()
                }
                val timeline = QueueCoordinator.buildPartyPlaybackQueue(
                    tappedSong = selectedSong,
                    source = source,
                    upcomingPartyTracks = upcomingPartyTracks,
                )
                c.playSongs(timeline, 0)
            } else {
                // A Cast session still owns the full queue on the phone so the
                // receiver can follow its existing queue semantics. The bounded
                // service path is local-player-only; the service repeats this
                // guard for commands that race a newly connected receiver.
                if (boundedContext && !CastController.state.value.casting) {
                    c.playBoundedContext(songs, index, source, continuationToken)
                } else {
                    val result = QueueCoordinator.buildContextQueue(
                        currentTimeline = currentTimeline,
                        currentIndex = currentIndex,
                        newContextSongs = songs,
                        selectedIndex = index,
                        contextSource = source,
                    )
                    c.playSongs(result.timeline, result.startIndex)
                }
            }
            // Start playback in the mini-player; the user opens the full view by tapping it.
        }
    }
    // Kept for entry points whose rows already carry their origin (notably a
    // collection action fetched before this callback). The explicit wrappers
    // below are preferred because a track's album is not necessarily where it
    // was played from.
    val play: (List<Song>, Int) -> Unit = { songs, index ->
        val first = songs.getOrNull(index)
        val source = QueueSource(
            title = first?.playbackSource ?: first?.albumName ?: queueLabel,
            type = first?.playbackSourceType ?: PlaybackSourceType.QUEUE,
            id = first?.playbackSourceId,
        )
        playFrom(songs, index, source)
    }
    LaunchedEffect(player.song?.videoId) {
        if (activeRadioSeed?.first != player.song?.videoId) activeRadioSeed = null
    }

    /**
     * A song picked on its own — off a home card or a search hit — starts a
     * station rather than queueing the list it was shown in. Searching
     * "Perfect" and tapping the top hit otherwise queues twenty covers and
     * remixes of the same song. Album, artist and playlist pages keep [play],
     * where the surrounding list *is* the thing the user asked for.
     */
    val playRadio: (Song, QueueSource) -> Unit = { song, source ->
        playRequestGeneration++
        activeRadioSeed = null
        scope.launch {
            if (refusedByHost()) return@launch
            val c = controller ?: return@launch
            val currentTimeline = player.queue.takeIf { it.size == c.mediaItemCount }
                ?: (0 until c.mediaItemCount).map { c.getMediaItemAt(it).toSong() }
            val currentIndex = c.currentMediaItemIndex
            val oneOffQueue = QueueCoordinator.buildOneOffQueue(
                currentTimeline = currentTimeline,
                currentIndex = currentIndex,
                tappedSong = song,
                source = source,
            )
            c.playSongs(oneOffQueue, 0)
            // Start radio in the mini-player; the user opens the full view by tapping it.
        }
    }

    /**
     * Starts the explicit station offered by every song overflow menu.
     *
     * The related tracks come from YouTube Music's own RDAMVM watch queue.
     * Loading happens before the player is touched so a failed request cannot
     * destroy the queue already playing. Once ready, the whole old queue is
     * replaced in one Media3 operation.
     */
    val startRadio: (Song) -> Unit = { song ->
        val originalController = controller
        if (!song.isAudioPreview && originalController != null && !refusedByHost()) {
            val request = ++playRequestGeneration
            // Ignore AutoPlay's tail: it may legitimately grow while the
            // request is in flight and does not mean the listener chose a
            // different queue. A new album/song queue does.
            val originalManualQueue = (0 until originalController.mediaItemCount)
                .map { originalController.getMediaItemAt(it) }
                .filterNot { it.fromAutoplay }
                .map { it.mediaId }
            scope.launch {
                val seed = song.copy(
                    radioName = song.title,
                    playbackSource = song.title,
                    playbackSourceType = PlaybackSourceType.SHARED_LINK,
                    playbackSourceId = song.videoId,
                )
                val related = loadAutoplayTracks(
                    existing = listOf(seed),
                    seedSong = seed,
                    limit = INITIAL_RADIO_TRACKS,
                ).getOrElse {
                    if (request == playRequestGeneration) {
                        Toast.makeText(context, R.string.couldnt_load_tracks, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                if (related.isEmpty()) {
                    if (request == playRequestGeneration) {
                        Toast.makeText(context, R.string.couldnt_load_tracks, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                val activeController = controller
                val activeManualQueue = (0 until activeController.mediaItemCount)
                    .map { activeController.getMediaItemAt(it) }
                    .filterNot { it.fromAutoplay }
                    .map { it.mediaId }
                if (request != playRequestGeneration || activeManualQueue != originalManualQueue) {
                    return@launch
                }
                // Cancel any armed crossfade/AutoPlay work and erase the old
                // cold-start snapshot before the visible queue is replaced.
                activeController.beginRadioQueue()
                val currentIndex = activeController.currentMediaItemIndex
                val currentItem = activeController.currentMediaItem
                if (currentIndex >= 0 && currentItem?.mediaId == song.videoId) {
                    // Keep the current MediaItem itself untouched. Replacing it,
                    // even with the same song, reparses the source at position
                    // zero and audibly stops/restarts the track.
                    if (currentIndex + 1 < activeController.mediaItemCount) {
                        activeController.removeMediaItems(currentIndex + 1, activeController.mediaItemCount)
                    }
                    if (currentIndex > 0) activeController.removeMediaItems(0, currentIndex)
                    activeController.addMediaItems(1, related.map { it.toMediaItem() })
                    activeRadioSeed = song.videoId to song.title
                } else {
                    activeRadioSeed = null
                    activeController.playSongs(listOf(seed) + related, 0)
                }
                // Make this station — never the queue from before it — what a
                // fresh process restores, even if it is killed immediately.
                activeController.commitRadioQueue()
                Toast.makeText(
                    context,
                    context.getString(R.string.radio_started, song.title),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val addToQueue: (Song) -> Unit = { song ->
        scope.launch {
            if (song.isAudioPreview && (CastController.state.value.casting || ListenTogether.state.value.inParty ||
                    !com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull()))) return@launch
            if (refusedByHost()) return@launch
            // The end of what the user queued, not the end of the queue: a song
            // asked for by name outranks whatever AutoPlay lined up behind it.
            controller?.let {
                if (ListenTogether.state.value.inParty) {
                    val upcoming = (it.mediaItemCount - (it.currentMediaItemIndex + 1)).coerceAtLeast(0)
                    if (upcoming >= 25) {
                        showQueueNotice(context.getString(R.string.party_queue_full, 25))
                        return@launch
                    }
                }
                val current = it.currentMediaItem?.toSong()
                val timeline = player.queue.takeIf { q -> q.size == it.mediaItemCount }
                    ?: (0 until it.mediaItemCount).map { idx -> it.getMediaItemAt(idx).toSong() }
                val at = QueueCoordinator.findUserQueueInsertionIndex(
                    timeline = timeline,
                    currentIndex = it.currentMediaItemIndex,
                    isNext = false,
                )
                val queued = song.copy(
                    radioName = current?.radioName,
                    playbackSource = current?.playbackSource ?: queueLabel,
                    playbackSourceType = current?.playbackSourceType ?: PlaybackSourceType.QUEUE,
                    playbackSourceId = current?.playbackSourceId,
                ).asQueueEntry(QueueTier.USER_QUEUE)
                it.addMediaItem(at, queued.toMediaItem())
                showQueueNotice(context.getString(R.string.song_added_to_queue))
            }
        }
    }
    val playNext: (Song) -> Unit = { song ->
        scope.launch {
            if (song.isAudioPreview && (CastController.state.value.casting || ListenTogether.state.value.inParty ||
                    !com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull()))) return@launch
            if (refusedByHost()) return@launch
            controller?.let {
                if (ListenTogether.state.value.inParty) {
                    val upcoming = (it.mediaItemCount - (it.currentMediaItemIndex + 1)).coerceAtLeast(0)
                    if (upcoming >= 25) {
                        showQueueNotice(context.getString(R.string.party_queue_full, 25))
                        return@launch
                    }
                }
                val current = it.currentMediaItem?.toSong()
                val timeline = player.queue.takeIf { q -> q.size == it.mediaItemCount }
                    ?: (0 until it.mediaItemCount).map { idx -> it.getMediaItemAt(idx).toSong() }
                val at = QueueCoordinator.findUserQueueInsertionIndex(
                    timeline = timeline,
                    currentIndex = it.currentMediaItemIndex,
                    isNext = true,
                )
                val queued = song.copy(
                    radioName = current?.radioName,
                    playbackSource = current?.playbackSource ?: queueLabel,
                    playbackSourceType = current?.playbackSourceType ?: PlaybackSourceType.QUEUE,
                    playbackSourceId = current?.playbackSourceId,
                ).asQueueEntry(QueueTier.USER_QUEUE)
                it.addMediaItem(at, queued.toMediaItem())
                showQueueNotice(context.getString(R.string.song_will_play_next))
            }
        }
    }
    val onSongSwipe: (Song) -> Unit = { song ->
        if (AppSettings.swipeToPlayNext.value) playNext(song) else addToQueue(song)
    }

    /**
     * Opens an artist or release page given its browse id — or, failing that,
     * its name.
     *
     * Replay's charts are the reason this exists. An artist there is counted by
     * *name*, because a name is the only thing every track carries: a browse id
     * rides along only when the row that queued the track happened to have one,
     * which for a home-feed card or an AutoPlay suggestion it does not. So half
     * the rows on a chart would have nothing to open, and a row that does
     * nothing when tapped is worse than a row that isn't tappable — it reads as
     * the app having failed rather than as the app not offering.
     *
     * Searching for the name is what the user would do next anyway, and it is
     * what the app already does to find a video's catalogue release (see
     * the old provider-specific audio conversion). A search that finds nothing says so,
     * which is at least an answer.
     */
    fun openByName(
        browseId: String?,
        name: String,
        subtitle: String?,
        type: BrowseType,
        artwork: String? = null,
    ) {
        if (browseId != null) {
            val credit = subtitle ?: context.getString(
                if (type == BrowseType.ARTIST) R.string.artist else R.string.album,
            )
            viewModel.openDetail(browseId, name, credit, artwork, type)
            return
        }
        // Unknown legacy browse identity is metadata, not authority to
        // re-discover a YouTube page. Offer canonical catalog search instead.
        selectedTab = TAB_SEARCH
        viewModel.setSearchSource(SearchSource.CANONICAL)
        viewModel.searchFor(listOfNotNull(name, subtitle).joinToString(" "))
    }

    /**
     * A whole album, playlist or library list onto the queue in one go.
     *
     * [next] picks which of the two positions the single-track menu already
     * offers it lands in — straight after the current track, or behind
     * everything else the user queued but still ahead of AutoPlay (see
     * [addToQueue]). The list keeps its own running order either way: this
     * *adds* a release, it doesn't start one, so [QueueShuffle] has no say here.
     *
     * There is usually nothing on screen to show for it — the queue panel is
     * shut, the current track carries on — so the count is said out loud, the
     * same way a batch download is.
     */
    val queueSongs: (List<Song>, Boolean) -> Unit = { songs, next ->
        if (songs.isNotEmpty() && (songs.none { it.isAudioPreview } ||
                (!CastController.state.value.casting && !ListenTogether.state.value.inParty &&
                    com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull())))) {
            scope.launch {
                if (songs.any { it.isAudioPreview } &&
                    (CastController.state.value.casting || ListenTogether.state.value.inParty ||
                        !com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull()))) return@launch
                if (refusedByHost()) return@launch
                val c = controller
                if (c == null || c.mediaItemCount == 0) {
                    // Nothing to queue behind. "Add to queue" on a silent
                    // player can only mean start here — and adding without
                    // preparing would leave the list sitting in a player that
                    // never gets round to it.
                    play(songs, 0)
                } else {
                    val toAdd = if (ListenTogether.state.value.inParty) {
                        val upcoming = (c.mediaItemCount - (c.currentMediaItemIndex + 1)).coerceAtLeast(0)
                        val slotsLeft = (25 - upcoming).coerceAtLeast(0)
                        if (slotsLeft <= 0) {
                            showQueueNotice(context.getString(R.string.party_queue_full, 25))
                            return@launch
                        }
                        songs.take(slotsLeft)
                    } else {
                        songs
                    }
                    val timeline = player.queue.takeIf { q -> q.size == c.mediaItemCount }
                        ?: (0 until c.mediaItemCount).map { idx -> c.getMediaItemAt(idx).toSong() }
                    val at = QueueCoordinator.findUserQueueInsertionIndex(
                        timeline = timeline,
                        currentIndex = c.currentMediaItemIndex,
                        isNext = next,
                    )
                    val current = c.currentMediaItem?.toSong()
                    c.addMediaItems(
                        at,
                        toAdd.map {
                            it.copy(
                                radioName = current?.radioName,
                                playbackSource = current?.playbackSource ?: queueLabel,
                                playbackSourceType = current?.playbackSourceType
                                    ?: PlaybackSourceType.QUEUE,
                                playbackSourceId = current?.playbackSourceId,
                            ).asQueueEntry(QueueTier.USER_QUEUE).toMediaItem()
                        },
                    )
                    val message = context.resources.getQuantityString(
                        if (next) R.plurals.songs_will_play_next else R.plurals.songs_added_to_queue,
                        toAdd.size,
                        toAdd.size,
                    )
                    showQueueNotice(message)
                }
            }
        }
    }
    val addSongsToQueue: (List<Song>) -> Unit = { songs -> queueSongs(songs, false) }
    val playSongsNext: (List<Song>) -> Unit = { songs -> queueSongs(songs, true) }

    fun runAmsCardCollectionAction(id: String, title: String,
        action: com.music.aria.ui.screens.AmsCollectionPlaybackAction, isCurrent: () -> Boolean) {
        fun permitted() = isCurrent() && !showSettings && !CastController.state.value.casting &&
            !ListenTogether.state.value.inParty
        if (!permitted()) return
        val request = ++amsCardActionGeneration
        val playbackGeneration = ++playRequestGeneration
        scope.launch {
            if (!permitted()) return@launch
            val payload = viewModel.loadAmsCollectionPlayback(id)
            fun current() = request == amsCardActionGeneration &&
                playbackGeneration == playRequestGeneration && permitted() &&
                payload?.isCurrent?.invoke() == true && !refusedByHost()
            if (request != amsCardActionGeneration || playbackGeneration != playRequestGeneration ||
                !permitted() || refusedByHost()) return@launch
            if (payload == null) {
                Toast.makeText(context,context.getString(R.string.no_tracks_here),Toast.LENGTH_SHORT).show()
                return@launch
            }
            val intent = when (action) {
                com.music.aria.ui.screens.AmsCollectionPlaybackAction.PLAY,
                com.music.aria.ui.screens.AmsCollectionPlaybackAction.SHUFFLE -> CanonicalCollectionIntent.PLAY_NOW
                com.music.aria.ui.screens.AmsCollectionPlaybackAction.NEXT -> CanonicalCollectionIntent.ADD_NEXT
                com.music.aria.ui.screens.AmsCollectionPlaybackAction.QUEUE -> CanonicalCollectionIntent.ADD_TO_QUEUE
            }
            val previews = payload.previews.map {
                it.copy(playbackSource = title, playbackSourceType = PlaybackSourceType.BROWSE, playbackSourceId = id)
            }
            executeAmsCatalogCollection(payload.references, intent, null,
                action == com.music.aria.ui.screens.AmsCollectionPlaybackAction.SHUFFLE,
                previews, payload.sourceDeclaredTrackCount, ::current) {
                Toast.makeText(context, context.getString(R.string.no_tracks_here), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun runCatalogAlbumCardAction(
        id: String, title: String, intent: CanonicalCollectionIntent, shuffle: Boolean,
        admitted: () -> Boolean,
    ) {
        val tabAtTap = selectedTab
        val queryAtTap = viewModel.query.value
        val detailAtTap = viewModel.detailStack.value.lastOrNull()?.browseId
        val appleAlbumAtTap = viewModel.appleAlbumNavigation.value?.browseId
        val appleArtistAtTap = viewModel.appleArtistNavigation.value?.browseId
        fun current() = selectedTab == tabAtTap && viewModel.query.value == queryAtTap &&
            viewModel.detailStack.value.lastOrNull()?.browseId == detailAtTap &&
            viewModel.appleAlbumNavigation.value?.browseId == appleAlbumAtTap &&
            viewModel.appleArtistNavigation.value?.browseId == appleArtistAtTap &&
            admitted() && !showSettings && !refusedByHost() &&
            !CastController.state.value.casting && !ListenTogether.state.value.inParty
        if (!current()) return
        val generation = ++playRequestGeneration
        scope.launch {
            val loaded = viewModel.loadCatalogAlbumPlayback(id, title)
            if (generation != playRequestGeneration || !current()) return@launch
            if (loaded == null || loaded.references.isEmpty()) {
                Toast.makeText(context, "Não foi possível verificar as faixas do álbum.",
                    Toast.LENGTH_SHORT).show()
                return@launch
            }
            executeCatalogLibraryCollectionIntent(loaded.references, intent, false, shuffle,
                { generation == playRequestGeneration && current() && loaded.isCurrent() }) {
                Toast.makeText(context, "Nenhuma faixa do álbum disponível na biblioteca.",
                    Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun runCurrentCatalogCollectionAction(
        route: String, title: String, intent: CanonicalCollectionIntent, shuffle: Boolean,
        admitted: () -> Boolean,
    ) {
        val references = viewModel.currentCatalogCollectionReferences(route)
        val tabAtTap = selectedTab
        if (references.isEmpty() || !admitted() || showSettings || refusedByHost() ||
            CastController.state.value.casting || ListenTogether.state.value.inParty) return
        val generation = ++playRequestGeneration
        fun current() = generation == playRequestGeneration && selectedTab == tabAtTap &&
            !showSettings && !refusedByHost() && admitted() &&
            viewModel.currentCatalogCollectionReferences(route) == references &&
            !CastController.state.value.casting && !ListenTogether.state.value.inParty
        val live = viewModel.appleMusicWebDetailNavigation.stack.value.lastOrNull()
            ?.takeIf { it.route.browseId == route && it.lease.isCurrent() }?.visible()
        val previews = if (route.startsWith("apple_music_web:") && live != null)
            com.music.aria.ui.screens.amsCollectionPreviewSongs(route, live.page, live.metadataTracks).map {
                it.copy(playbackSource = title, playbackSourceType = PlaybackSourceType.BROWSE, playbackSourceId = route)
            } else emptyList()
        executeAmsCatalogCollection(references, intent, null, shuffle, previews, live?.sourceDeclaredTrackCount, ::current) {
            Toast.makeText(context, "Nenhuma faixa da coleção disponível para reprodução.",
                Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Links from outside the app ----

    /**
     * A YouTube Music link tapped elsewhere on the device, a link shared into
     * BitChord, or "play something" said to the assistant — see [MusicLink].
     *
     * Keyed on the controller as well as the request, because a link is as
     * often as not what cold-starts the app: the session it has to play into is
     * still connecting the first time this runs, and returning empty-handed
     * without spending the request is what lets the second run serve it.
     */
    val linkRequest by MusicLink.pending.collectAsStateWithLifecycle()
    NativeExternalMusicLinkEffect(
        request = linkRequest,
        controllerKey = controller,
        onUnavailable = {
            Toast.makeText(context, context.getString(R.string.couldnt_open_link),
                Toast.LENGTH_SHORT).show()
        },
        onSearch = { text ->
            dismissPlayer()
            selectedTab = TAB_SEARCH
            viewModel.setSearchSource(SearchSource.CANONICAL)
            viewModel.searchFor(text)
        },
        onResume = {
            if ((controller?.mediaItemCount ?: 0) > 0) controller?.play()
        },
    )

    // ---- Album / playlist menu ----

    /**
     * Holding an album or playlist card, wherever one is drawn.
     *
     * Artists are left out. An artist page is a selection of their work rather
     * than a running order, and "add Radiohead to the queue" has no answer that
     * isn't a guess — so holding an artist card does nothing, as it did before.
     */
    val amsHoldScope = com.music.aria.ui.screens.AmsShelfHoldScope(
        selectedTab, activeCanonicalGenre?.tag, appleNativeRouteKey?.takeIf {
            it.startsWith("apple_music_web:") || it.startsWith("itunes:")
        },
        chart = amsAlbumChartRoute,
    )
    val onBrowseLongPress: (ShelfItem) -> Unit = { item ->
        val id = item.browseId
        val type = id?.let { viewModel.browseTypeOf(it) }
        if (id?.startsWith(com.music.aria.ui.DISCOGS_GENRE_RECORDING_ROUTE_PREFIX) == true) {
            // The held menu rechecks the exact ranked recording proof.
            providerShelfHeld.hold(item)
        } else if (id?.startsWith("apple_music_web:") == true) {
            // Same lifted-card menu as native catalog search; no legacy media actions.
            amsShelfHeld.hold(item, amsHoldScope)
        } else if (id?.startsWith("discogs:") == true || id?.startsWith("itunes:") == true) {
            // Source-only metadata never enters the legacy collection actions.
            providerShelfHeld.hold(item)
        } else if (id != null) {
            openBrowseMenu(
                BrowseTarget(
                    browseId = id,
                    title = item.title,
                    subtitle = item.subtitle,
                    thumbnailUrl = item.thumbnailUrl,
                    type = type ?: BrowseType.OTHER,
                    downloadId = downloadIdFor(id),
                ),
            )
        }
    }

    /**
     * The track a song card stands for, or null if the card is a collection.
     *
     * The card's own subtitle is billed as "Song • Chelsea Wolfe"; only the
     * credit belongs in the field the player, mini player and everything
     * downstream read.
     */
    val shelfSong: (ShelfItem) -> Song? = { item ->
        item.videoId?.let { videoId ->
            Song(
                videoId = videoId,
                title = item.title,
                artist = artistCreditFromSubtitle(item.subtitle),
                thumbnailUrl = item.thumbnailUrl,
            )
        }
    }

    /**
     * Holding a card on a feed whose shelves mix tracks with collections —
     * Quick picks and Recently played are songs, Listen again is either.
     *
     * [onBrowseLongPress] alone answered only half of them: a track card
     * carries a videoId and no browse id, so holding one fell through its
     * null check and nothing opened. Dispatched on the same test as the tap
     * below, so a card that plays a song offers the track menu and a card that
     * opens a page offers the album / playlist one.
     */
    val onShelfLongPress: (ShelfItem) -> Unit = { item ->
        val song = shelfSong(item)
        if(item.browseId.orEmpty().matches(Regex("apple_music_web:[a-z]{2}:station:ra\\..+"))||
            item.browseId.orEmpty().startsWith(com.music.aria.ui.ARIA_AUTHORIAL_PLAYLIST_PREFIX)) Unit
        else if (song != null) openSongMenu(song) else onBrowseLongPress(item)
    }

    /**
     * Hands [action] the target's whole track list.
     *
     * A card has no tracks behind it — its page was never opened — so the
     * listing is fetched first, all of it, and the menu that asked has already
     * closed by the time it lands. A release page's overflow passes the rows it
     * is already showing and this is immediate.
     *
     * Album rows arrive with no album name of their own, the same way they do on
     * the page (see `withAlbum` below), so the title is stamped on here too —
     * otherwise a track queued from an album card reaches the player and the
     * download folder with nothing to file it under.
     */
    val withBrowseSongs: (BrowseTarget, (List<Song>) -> Unit) -> Unit = { target, action ->
        val stamp: (List<Song>) -> Unit = { songs ->
            action(
                songs.map { song ->
                    song.copy(
                        albumName = if (target.type == BrowseType.ALBUM) {
                            song.albumName ?: target.title
                        } else {
                            song.albumName
                        },
                        playbackSource = target.title,
                        playbackSourceType = PlaybackSourceType.BROWSE,
                        playbackSourceId = target.browseId,
                    )
                },
            )
        }
        when {
            target.songs.isNotEmpty() -> stamp(target.songs)
            target.browseId == null ->
                Toast.makeText(context, context.getString(R.string.no_tracks_here), Toast.LENGTH_SHORT).show()
            else -> viewModel.collectSongs(target.browseId, target.thumbnailUrl) { result ->
                result.fold(
                    onSuccess = stamp,
                    onFailure = {
                        val message = it.message ?: context.getString(R.string.couldnt_load_tracks)
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    }

    // ---- Downloads ----
    // Two permissions, and never both on one device: writing to the shared
    // Music folder needs storage access below API 29 and none at all from
    // 29 on, where MediaStore grants an app its own rows; notifications are
    // only asked for from API 33. So the branches below are mutually exclusive
    // by SDK level, and nothing here can stack two dialogs on each other.
    var downloadPending by remember { mutableStateOf<List<Song>>(emptyList()) }
    /**
     * What the pending batch was asked for as, held alongside it for the same
     * reason: the storage-permission dialog is a round trip through another
     * process, and the release has to survive it or a whole album granted
     * permission arrives as forty loose tracks.
     */
    var downloadPendingFrom by remember { mutableStateOf<DownloadTarget?>(null) }
    val notifyPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Refusing costs the progress notification, not the download. */ }
    val storagePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val songs = downloadPending
        val from = downloadPendingFrom
        downloadPending = emptyList()
        downloadPendingFrom = null
        when {
            songs.isEmpty() -> Unit
            granted -> {
                songs.forEach { Downloads.enqueue(context, it, from?.title) }
                if (from != null) Downloads.markRequested(from.id, songs.map { it.videoId })
            }
            // The one case where refusing is fatal: below API 29 there is no
            // other way to reach the Music folder.
            else -> Toast
                .makeText(context, context.getString(R.string.storage_required_save), Toast.LENGTH_SHORT)
                .show()
        }
    }
    // Permission may arrive after the unified page has already mounted and
    // attempted its first offline scan. Re-index in that case without closing
    // or replacing the Navidrome catalogue on screen.
    var pendingUnifiedLibraryScan by remember { mutableStateOf(false) }
    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val indexUnified = pendingUnifiedLibraryScan
        pendingUnifiedLibraryScan = false
        if (granted) {
            viewModel.reloadLocalDetail("local:all")
            viewModel.reloadLocalDetail("local:downloads")
            viewModel.loadLibrarySongs()
            if (indexUnified) {
                com.music.aria.data.catalog.UnifiedLocalCatalogIndex.invalidate()
                scope.launch {
                    try {
                        com.music.aria.data.catalog.UnifiedLocalCatalogIndex.ensure(
                            context.applicationContext,
                        )
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Index telemetry records failure; remote content stays visible.
                    }
                }
            }
        } else {
            Toast.makeText(context, context.getString(R.string.storage_required_read), Toast.LENGTH_SHORT).show()
        }
    }
    val mediaPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    // The Search tab's Library source reads the Local Music folder, so it asks
    // for the same permission opening that folder does.
    val onSearchSourceChange: (SearchSource) -> Unit = { source ->
        if (source == SearchSource.LIBRARY && !LocalMediaRepository.hasStoragePermission(context)) {
            mediaPermissionLauncher.launch(mediaPermission)
        }
        viewModel.setSearchSource(source)
    }
    val openCanonicalSearch = {
        viewModel.onQueryChange("")
        viewModel.setSearchSource(SearchSource.CANONICAL)
        selectedTab = TAB_SEARCH
        searchFocusRequested = true
    }
    var openedPublicPlaylist by remember {
        mutableStateOf<com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist?>(null)
    }
    val openPublicSearchPlaylist: (CanonicalPublicPlaylistSearchRow) -> Unit = { row ->
        val playlist = com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist(
            row.mbid, row.title, row.creator, null,
        )
        openedPublicPlaylist = playlist
        viewModel.loadCanonicalPublicPlaylistDetail(playlist)
    }
    var publicPlaylistSearching by remember { mutableStateOf(false) }
    var publicPlaylistQuery by rememberSaveable { mutableStateOf("") }
    var publicPlaylistSort by rememberSaveable {
        mutableStateOf(com.music.aria.ui.screens.PlaylistLibrarySort.DEFAULT)
    }
    var publicPlaylistSortOpen by remember { mutableStateOf(false) }
    var publicPlaylistOptionsOpen by remember { mutableStateOf(false) }
    var publicPlaylistOverflowAnchor by remember {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    LaunchedEffect(openedPublicPlaylist?.mbid) {
        publicPlaylistSearching = false
        publicPlaylistQuery = ""
        publicPlaylistSort = com.music.aria.ui.screens.PlaylistLibrarySort.DEFAULT
        publicPlaylistSortOpen = false
        publicPlaylistOptionsOpen = false
    }
    // Public recording metadata is a detail-only destination, not a local
    // RecordingId or a synthetic media item. Reuse the native recording shell.
    var communityMetadataRecording by remember { mutableStateOf<CanonicalCatalogSearchRow?>(null) }
    fun executePublicPlaylistRecording(
        track: com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistTrack,
        intent: CanonicalCollectionIntent,
    ) {
        val mbid = track.recordingMbid?.takeIf {
            com.music.aria.ui.screens.isVerifiedCatalogRecordingId(it)
        } ?: return
        val tabAtTap = selectedTab
        val playlistAtTap = openedPublicPlaylist?.mbid ?: return
        val generation = ++playRequestGeneration
        executeCatalogLibraryTrack(
            com.music.aria.ui.screens.CatalogLibraryTrackReference(
                "musicbrainz", mbid, track.title, track.artist,
            ),
            intent,
            {
                generation == playRequestGeneration && !showSettings &&
                    selectedTab == tabAtTap && openedPublicPlaylist?.mbid == playlistAtTap &&
                    viewModel.isPublicPlaylistPlaybackAllowed() &&
                    (viewModel.canonicalPublicPlaylistDetail.value as? UiState.Success)
                        ?.data?.tracks?.any {
                            it.recordingMbid == mbid && it.title == track.title && it.artist == track.artist
                        } == true &&
                    !CastController.state.value.casting && !ListenTogether.state.value.inParty
            },
            {
                android.widget.Toast.makeText(
                    context, "Faixa indisponível na biblioteca.", android.widget.Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }
    fun currentPublicPlaylistReferences(): List<com.music.aria.ui.screens.CatalogLibraryTrackReference> {
        if (openedPublicPlaylist == null || !viewModel.isPublicPlaylistPlaybackAllowed()) return emptyList()
        return com.music.aria.ui.screens.publicPlaylistPlaybackReferences(
            (viewModel.canonicalPublicPlaylistDetail.value as? UiState.Success)?.data?.tracks.orEmpty(),
        )
    }
    fun executePublicPlaylistCollection(intent: CanonicalCollectionIntent, shuffle: Boolean) {
        val playlistAtTap = openedPublicPlaylist?.mbid ?: return
        val tabAtTap = selectedTab
        val references = currentPublicPlaylistReferences()
        if (references.isEmpty()) return
        val generation = ++playRequestGeneration
        val declared = (viewModel.canonicalPublicPlaylistDetail.value as? UiState.Success)?.data?.sourceTrackCount
        executeAmsCatalogCollection(references, intent, null, shuffle, emptyList(), declared, {
            generation == playRequestGeneration && !showSettings &&
                selectedTab == tabAtTap && openedPublicPlaylist?.mbid == playlistAtTap &&
                currentPublicPlaylistReferences() == references &&
                !CastController.state.value.casting && !ListenTogether.state.value.inParty
        }, {
            Toast.makeText(context, "Nenhuma faixa da playlist disponível na biblioteca.",
                Toast.LENGTH_SHORT).show()
        })
    }
    fun executePublicPlaylistRow(
        entries: List<com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistTrack>,
        selectedIndex: Int,
    ) {
        val playlistAtTap = openedPublicPlaylist?.mbid ?: return
        val tabAtTap = selectedTab
        val references = com.music.aria.ui.screens.publicPlaylistPlaybackReferences(entries)
        if (references.getOrNull(selectedIndex)?.externalId.isNullOrBlank()) return
        fun membershipCurrent() =
            (viewModel.canonicalPublicPlaylistDetail.value as? UiState.Success)?.data?.tracks == entries &&
                currentPublicPlaylistReferences() == references
        if (!membershipCurrent()) return
        val generation = ++playRequestGeneration
        val declared = (viewModel.canonicalPublicPlaylistDetail.value as? UiState.Success)?.data?.sourceTrackCount
        executeAmsCatalogCollection(references, CanonicalCollectionIntent.PLAY_NOW, selectedIndex, false,
            emptyList(), declared, {
            generation == playRequestGeneration && !showSettings &&
                selectedTab == tabAtTap && openedPublicPlaylist?.mbid == playlistAtTap &&
                membershipCurrent() && !CastController.state.value.casting &&
                !ListenTogether.state.value.inParty
        }, {
            Toast.makeText(context, "Faixa indisponível na biblioteca.", Toast.LENGTH_SHORT).show()
        })
    }
    fun runPublicPlaylistCardAction(
        row: CanonicalPublicPlaylistSearchRow,
        intent: CanonicalCollectionIntent,
        shuffle: Boolean,
        currentPageRoute: () -> String,
    ) {
        val selected = com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist(
            row.mbid, row.title, row.creator, null,
        )
        val tabAtTap = selectedTab
        val routeAtTap = currentPageRoute()
        val queryAtTap = viewModel.query.value
        val detailAtTap = viewModel.detailStack.value.lastOrNull()?.browseId
        if (!viewModel.isPublicPlaylistPlaybackAllowed() || showSettings || refusedByHost() ||
            CastController.state.value.casting || ListenTogether.state.value.inParty) return
        val generation = ++playRequestGeneration
        fun current() = generation == playRequestGeneration && selectedTab == tabAtTap &&
            currentPageRoute() == routeAtTap && viewModel.query.value == queryAtTap &&
            viewModel.detailStack.value.lastOrNull()?.browseId == detailAtTap &&
            !showSettings && !refusedByHost() && viewModel.isPublicPlaylistPlaybackAllowed() &&
            !CastController.state.value.casting && !ListenTogether.state.value.inParty
        scope.launch {
            val snapshot = viewModel.loadPublicPlaylistPlaybackSnapshot(selected)
            if (!current()) return@launch
            if (snapshot == null || snapshot.references.isEmpty()) {
                Toast.makeText(context, "Não foi possível verificar as faixas da playlist.",
                    Toast.LENGTH_SHORT).show()
                return@launch
            }
            executeCatalogLibraryCollectionIntent(
                snapshot.references, intent, false, shuffle,
                { current() && snapshot.isCurrent() },
            ) {
                Toast.makeText(context, "Nenhuma faixa da playlist disponível na biblioteca.",
                    Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun tryCurrentMusicBrainzSearchPlayback(
        mbid: String,
        intent: CanonicalCollectionIntent,
        expected: CanonicalCatalogSearchRow? = null,
    ): Boolean {
        val row = viewModel.currentMusicBrainzSearchRecording(mbid) ?: return false
        fun sameRecording(candidate: CanonicalCatalogSearchRow?) =
            candidate != null && candidate.musicBrainzId == row.musicBrainzId &&
                candidate.title == row.title && candidate.subtitle == row.subtitle &&
                candidate.durationMs == row.durationMs
        if (expected != null && !sameRecording(expected)) return false
        if (selectedTab != TAB_SEARCH || showSettings ||
            CastController.state.value.casting || ListenTogether.state.value.inParty) return false
        val queryAtTap = viewModel.query.value
        val generation = ++playRequestGeneration
        executeCatalogLibraryTrack(
            com.music.aria.ui.screens.CatalogLibraryTrackReference(
                "musicbrainz", mbid, row.recordingTitle ?: row.title, row.subtitle.orEmpty(), row.durationMs,
            ),
            intent,
            {
                generation == playRequestGeneration && selectedTab == TAB_SEARCH &&
                    !showSettings && viewModel.query.value == queryAtTap &&
                    sameRecording(viewModel.currentMusicBrainzSearchRecording(mbid)) &&
                    !CastController.state.value.casting && !ListenTogether.state.value.inParty
            },
            {
                if (intent == CanonicalCollectionIntent.PLAY_NOW) communityMetadataRecording = row
                else android.widget.Toast.makeText(context, "Faixa indisponível na biblioteca.",
                    android.widget.Toast.LENGTH_SHORT).show()
            },
        )
        return true
    }
    // Home/Explore Apple cards use the existing Search-owned Apple detail.
    // Track the original tab so album back restores its origin, not Search.
    LaunchedEffect(selectedTab) {
        // Switching away from a source-owned overlay closes the old album.
        // Otherwise the next Search tab could reopen an unrelated product.
        val origin = appleShelfReturnTab
        if (selectedTab != (origin ?: TAB_SEARCH)) viewModel.appleMusicWebDetailNavigation.clear()
        if (origin != null && selectedTab != origin) {
            appleShelfReturnTab = null
            viewModel.backAppleEditorialAlbum()
            viewModel.backAppleEditorialArtist()
        }
    }
    val backAppleAlbum: () -> Unit = {
        viewModel.backAppleEditorialAlbum()
        // A nested artist remains the parent; only a root album closes
        // the originating Home/Explore overlay.
        appleShelfReturnTab = com.music.aria.ui.screens.appleOriginAfterAlbumBack(
            appleShelfReturnTab, viewModel.appleArtistNavigation.value,
        )
    }
    val backAmsDetail: () -> Unit = {
        viewModel.appleMusicWebDetailNavigation.back()
        if (viewModel.appleMusicWebDetailNavigation.stack.value.isEmpty()) appleShelfReturnTab = null
    }
    val latestCatalogHome = androidx.compose.runtime.rememberUpdatedState(canonicalHomeState)
    val latestCatalogGenre = androidx.compose.runtime.rememberUpdatedState(canonicalGenreState)
    val latestCatalogGenreTag = androidx.compose.runtime.rememberUpdatedState(activeCanonicalGenre?.tag)
    fun tryMusicBrainzShelfPlayback(
        row: CanonicalCatalogSearchRow,
        admitted: () -> Boolean,
    ): Boolean {
        if (row.kind != CanonicalSearchKind.RECORDING ||
            !com.music.aria.ui.screens.isVerifiedCatalogRecordingId(row.musicBrainzId) ||
            !admitted() || showSettings || CastController.state.value.casting ||
            ListenTogether.state.value.inParty) return false
        val generation = ++playRequestGeneration
        executeCatalogLibraryTrack(
            com.music.aria.ui.screens.CatalogLibraryTrackReference(
                "musicbrainz", row.musicBrainzId, row.recordingTitle ?: row.title, row.subtitle.orEmpty(), row.durationMs,
            ),
            CanonicalCollectionIntent.PLAY_NOW,
            {
                generation == playRequestGeneration && admitted() && !showSettings &&
                    !CastController.state.value.casting && !ListenTogether.state.value.inParty
            },
            { communityMetadataRecording = row },
        )
        return true
    }
    val onCanonicalShelfClick: (ShelfItem, String, PlaybackSourceType, com.music.aria.data.model.CatalogShelfRole?) -> Unit =
        click@{ item, shelfTitle, tabOrigin, shelfRole ->
        if(item.browseId.orEmpty().startsWith("youtube_music:")){
            val surface=ariaEditorialSurface
            fun exact(candidate:ShelfItem)=candidate==item&&ariaYtmEditorial.contains(candidate)&&when(selectedTab){
                TAB_HOME->(latestCatalogHome.value as? UiState.Success)?.data.orEmpty().any{candidate in it.items}
                TAB_EXPLORE->(latestCatalogGenre.value as? UiState.Success)?.data.orEmpty().any{candidate in it.items}
                else->false
            }
            if(surface!=null&&exact(item)){
                detailActiveShelf=null
                viewModel.ariaContributionUi.openEditorial(item,surface,::exact)
            }
            return@click
        }
        if(item.browseId.orEmpty().startsWith(com.music.aria.ui.ARIA_STATION_PREFIX)){
            val tag=latestCatalogGenreTag.value
            val tabAtTap=selectedTab
            val stationRole=com.music.aria.data.model.CatalogShelfRole.HOME_STATIONS
            val request=if(tabAtTap==TAB_HOME&&
                (latestCatalogHome.value as? UiState.Success)?.data.orEmpty().any{it.catalogRole==stationRole&&item in it.items}){
                homeFocus.openStation(item)
            }else tag?.takeIf{tabAtTap==TAB_EXPLORE&&
                (latestCatalogGenre.value as? UiState.Success)?.data.orEmpty().any{ shelf->item in shelf.items }}
                ?.let{pagedGenre.openStation(item,it)}
            if(request!=null&&viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed()){
                val generation=++playRequestGeneration
                executeAriaStation(request,{generation==playRequestGeneration&&selectedTab==tabAtTap&&
                    (if(tabAtTap==TAB_HOME)homeFocus.openStation(item)==request
                     else latestCatalogGenreTag.value==tag&&pagedGenre.openStation(item,tag.orEmpty())==request)&&!showSettings&&
                    !CastController.state.value.casting&&!ListenTogether.state.value.inParty&&
                    viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed()}){
                    Toast.makeText(context,"Nenhuma faixa da estação está disponível na biblioteca.",Toast.LENGTH_SHORT).show()
                }
            }
            return@click
        }
        if(item.browseId.orEmpty().startsWith(com.music.aria.ui.ARIA_AUTHORIAL_PLAYLIST_PREFIX)){
            val handle=when(selectedTab){
                TAB_HOME->if((latestCatalogHome.value as? UiState.Success)?.data.orEmpty().any{item in it.items})
                    (homeFocus.openAuthorial(item)?:homePeriods.open(item))else null
                TAB_EXPLORE->latestCatalogGenreTag.value?.let{tag->
                    if((latestCatalogGenre.value as? UiState.Success)?.data.orEmpty().any{item in it.items})
                        pagedGenre.openAuthorial(item,tag)else null}
                else->null
            }
            if(handle!=null&&handle.current()){detailActiveShelf=null;authorialOpened=selectedTab to handle}
            return@click
        }
        if(shelfRole==homeChartRole){
            if(selectedTab==TAB_HOME&&chartProvider==catalogAms&&homeChartShelf?.items?.contains(item)==true&&
                viewModel.amsCountryCharts.containsAlbum("br",item)){
                if(viewModel.openAppleMusicWebDetail(item))appleShelfReturnTab=TAB_HOME
                else Toast.makeText(context,"Ative a Discografia deste provedor nas configurações.",Toast.LENGTH_SHORT).show()
            }
            return@click
        }
        if(shelfRole==homeFocusRole||shelfRole==homeLiveRole){
            if(selectedTab==TAB_HOME&&(latestCatalogHome.value as? UiState.Success)?.data.orEmpty().any{
                it.catalogRole==shelfRole&&item in it.items
            })homeFocus.row(requireNotNull(shelfRole),item)?.let{row->
                if(row.kind==CanonicalSearchKind.RECORDING)communityMetadataRecording=row
                else viewModel.openCanonicalNativeDetail(row)
            }
            return@click
        }
        if(shelfRole==com.music.aria.data.model.CatalogShelfRole.HOME_HISTORY){
            if(selectedTab==TAB_HOME&&(latestCatalogHome.value as? UiState.Success)?.data.orEmpty().any{
                it.catalogRole==shelfRole&&item in it.items
            })homeHistory.row(item)?.let(viewModel::openCanonicalNativeDetail)
            return@click
        }
        com.music.aria.ui.parseCanonicalAppleChartRoute(item.browseId,chartProvider,true)?.let { territory ->
            if (chartAuthorized) {
                chartNavigation.openAlbums(territory)
                viewModel.loadAppleCountryAlbumChart(territory.code,provider=chartProvider)
            }
            return@click
        }
        com.music.aria.ui.parseCanonicalAppleChartRoute(item.browseId,chartProvider,false)?.let { territory ->
            if (chartAuthorized) {
                chartNavigation.open(territory)
                viewModel.loadAppleCountryChart(territory.code,provider=chartProvider)
            }
            return@click
        }
        if (item.browseId?.startsWith("catalog:CHART:") == true ||
            item.browseId?.startsWith("catalog:ALBUM_CHART:") == true) return@click
        com.music.aria.data.catalog.metadata.publicPlaylistMbid(item.browseId)?.let { id ->
            val candidate = canonicalPublicPlaylists.values.asSequence()
                .flatMap { it.asSequence() }.firstOrNull { it.mbid == id }
            if (candidate != null) {
                openedPublicPlaylist = candidate
                viewModel.loadCanonicalPublicPlaylistDetail(candidate)
                return@click
            }
        }
        com.music.aria.ui.canonicalExploreGenreForBrowseId(item.browseId, discoveredGenres)?.let { genre ->
            genreNavigation.open(genre, fromSearch = false)
            return@click
        }
        if (com.music.aria.ui.isGenreCommunityRole(shelfRole)) {
            val tag = activeGenrePagingTag ?: return@click
            if (selectedTab != TAB_EXPLORE ||
                !com.music.aria.ui.isVisibleGenreCommunityCard(
                    (canonicalGenreState as? UiState.Success)?.data.orEmpty(), item,
                )) return@click
            val label = discoveryGenreLabel
            when {
                genreAppleOwnsReleases && label != null &&
                    item.browseId?.startsWith("itunes:") == true -> {
                    if (viewModel.openLastFmItunesGenreTrack(tag, label, item, nativeGenrePopularity.community))
                        appleShelfReturnTab = selectedTab
                    return@click
                }
                genreDiscogsOwnsReleases && label != null &&
                    item.browseId?.startsWith(com.music.aria.ui.DISCOGS_GENRE_RECORDING_ROUTE_PREFIX) == true -> {
                    viewModel.discogsNativeCatalog.openCommunityGenreRecording(
                        tag, label, item, discogsGenrePopularity.community,
                    )
                    return@click
                }
                (genreMbOwnsReleases || genreAmsOwnsReleases && amsSignedIndexSupplement) &&
                    item.browseId?.startsWith("catalog:RECORDING:") == true -> {
                    val signedOnly = genreAmsOwnsReleases
                    val proof = viewModel.currentMusicBrainzCommunityActionSelection(
                        tag, item, musicBrainzIndexResolution, signedOnly = signedOnly,
                    )
                    if (proof != null) {
                        val admitted = {
                            selectedTab == TAB_EXPLORE && latestCatalogGenreTag.value == tag &&
                                (latestCatalogGenre.value as? UiState.Success)?.data.orEmpty()
                                    .any { item in it.items } &&
                                viewModel.currentMusicBrainzCommunityActionSelection(
                                    tag, item, musicBrainzIndexResolution, signedOnly = signedOnly,
                                )?.let { live ->
                                    live.musicBrainzId == proof.musicBrainzId &&
                                        live.title == proof.title && live.subtitle == proof.subtitle &&
                                        live.durationMs == proof.durationMs
                                } == true
                        }
                        if (!tryMusicBrainzShelfPlayback(proof, admitted))
                            communityMetadataRecording = proof
                    }
                    return@click
                }
                genreAmsOwnsReleases && label != null &&
                    item.browseId?.startsWith("apple_music_web:") == true -> {
                    if (!viewModel.isCurrentAmsCommunityCard(tag, label, item, amsGenrePopularity.community))
                        return@click
                    // Existing AMS path checks native membership and preview permission again.
                }
                else -> return@click
            }
        }
        if (item.browseId?.startsWith("apple_music_web:") == true) {
            if (item.browseId.orEmpty().contains(":station:")) {
                val tag = activeGenrePagingTag
                val gate = ProviderRuntime.gateOrNull() ?: return@click
                val ticket = gate.open(com.music.aria.data.providers.ProviderCapability.EDITORIAL_DISCOGRAPHY,
                    com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB) ?: return@click
                val homeStation=selectedTab==TAB_HOME&&canonicalHomeEditorialSelection.ownsHomeModule(
                    com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB,
                    com.music.aria.data.model.CatalogShelfRole.HOME_STATIONS)&&
                    (canonicalHomeState as? UiState.Success)?.data.orEmpty().any{shelf->
                        shelf.catalogRole==com.music.aria.data.model.CatalogShelfRole.HOME_STATIONS&&item in shelf.items
                    }&&viewModel.appleMusicWebEditorialUi.containsCard(null,item)
                val genreStation=selectedTab==TAB_EXPLORE&&tag!=null&&latestCatalogGenreTag.value==tag&&
                    (canonicalGenreState as? UiState.Success)?.data.orEmpty().any { shelf ->
                        shelf.catalogRole == com.music.aria.data.model.CatalogShelfRole.GENRE_STATIONS && item in shelf.items
                    } && (viewModel.appleMusicWebEditorialUi.containsCard(tag,item) ||
                        viewModel.appleMusicWebEditorialUi.containsSourceCard(tag,item))
                if ((homeStation||genreStation)&&gate.accept(ticket)) {
                    // Metadata-only station click opens its verified public page;
                    // never turn a radio identifier into a local playback track.
                    com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(item.appleStoreUrl,item.browseId)?.let { url ->
                        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(url))) }
                    }
                }
                return@click
            }
            if (com.music.aria.ui.amsSongStorefront(item.browseId) != null) {
                val admittedHome = selectedTab == TAB_HOME &&
                    viewModel.appleMusicWebEditorialUi.containsCard(null, item) &&
                    (canonicalHomeState as? UiState.Success)?.data.orEmpty().any { item in it.items }
                val admittedGenre = selectedTab == TAB_EXPLORE &&
                    activeGenrePagingTag?.let { tag ->
                        (genreAmsOwnsReleases && viewModel.appleMusicWebEditorialUi.containsCard(tag,item)) ||
                            viewModel.appleMusicWebEditorialUi.containsSourceCard(tag,item)
                    } == true &&
                    (canonicalGenreState as? UiState.Success)?.data.orEmpty().any { item in it.items }
                if (admittedHome || admittedGenre) {
                    val preview = com.music.aria.ui.screens.amsShelfPreviewSong(item)
                    val tabAtTap = selectedTab
                    val tagAtTap = activeGenrePagingTag
                    val admitted = {
                        selectedTab == tabAtTap && !CastController.state.value.casting &&
                            !ListenTogether.state.value.inParty &&
                            (if (admittedHome) {
                                viewModel.appleMusicWebEditorialUi.containsCard(null, item)
                            } else {
                                tagAtTap != null && latestCatalogGenreTag.value == tagAtTap &&
                                    (latestCatalogGenre.value as? UiState.Success)?.data.orEmpty().any{item in it.items} &&
                                    (viewModel.appleMusicWebEditorialUi.containsCard(tagAtTap,item) ||
                                        viewModel.appleMusicWebEditorialUi.containsSourceCard(tagAtTap,item))
                            })
                    }
                    val fallback: () -> Unit = {
                        if (preview != null && admitted() &&
                            com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull())) {
                            playFrom(listOf(preview),0,QueueSource(shelfTitle,tabOrigin))
                        } else {
                            com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(item.appleStoreUrl,item.browseId)?.let { url ->
                                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(url))) }
                            }
                            Unit
                        }
                    }
                    val key = item.browseId
                    if (key != null && admitted()) {
                        val generation = ++playRequestGeneration
                        executeCatalogLibraryTrack(
                            com.music.aria.ui.screens.CatalogLibraryTrackReference(
                                "apple_music_web", key, item.title, item.subtitle,
                                item.recordingDurationMs, item.recordingIsrc,
                            ),
                            CanonicalCollectionIntent.PLAY_NOW,
                            { generation == playRequestGeneration && admitted() }, fallback,
                        )
                    } else fallback()
                }
            } else if (viewModel.openAppleMusicWebDetail(item)) appleShelfReturnTab = selectedTab
            return@click
        }
        if (item.browseId?.startsWith(com.music.aria.ui.DISCOGS_GENRE_RECORDING_ROUTE_PREFIX) == true) {
            val tag = activeGenrePagingTag ?: return@click
            if (selectedTab == TAB_EXPLORE && genreDiscogsOwnsReleases && genrePopularityAuthorized &&
                (canonicalGenreState as? UiState.Success)?.data.orEmpty().any { shelf ->
                    shelf.catalogRole == com.music.aria.data.model.CatalogShelfRole.GENRE_POPULAR_SONGS &&
                        item in shelf.items
                }) viewModel.discogsNativeCatalog.openGenreRecording(tag, item, discogsGenrePopularity.snapshot)
            return@click
        }
        if (viewModel.discogsNativeCatalog.openFromShelf(item)) return@click
        // Storefront-scoped Apple cards cannot fall through to old MB browse
        // or playback navigation. No title-to-MBID lookup is performed here.
        if (item.browseId?.startsWith("itunes:") == true) {
            val kind = com.music.aria.ui.AppleCatalogBrowseRoute.parse(item.browseId)?.kind
            if (kind == com.music.aria.data.catalog.metadata.ItunesCatalogItemType.ARTIST) {
                val admitted = when {
                    selectedTab == TAB_HOME && canonicalHomeEditorialSelection.admittedProvider == catalogApple ->
                        canonicalHomeDisplayShelves
                    selectedTab == TAB_EXPLORE && genreAppleOwnsReleases ->
                        (canonicalGenreState as? UiState.Success)?.data.orEmpty()
                    else -> emptyList()
                }
                if (viewModel.openAppleShelfArtist(item, admitted)) appleShelfReturnTab = selectedTab
                return@click
            }
            if (kind == com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK) {
                val tag = activeGenrePagingTag ?: return@click
                if (selectedTab != TAB_EXPLORE || !genreAppleOwnsReleases ||
                    !genrePopularityAuthorized ||
                    (canonicalGenreState as? UiState.Success)?.data.orEmpty().none { shelf ->
                        shelf.catalogRole == com.music.aria.data.model.CatalogShelfRole.GENRE_POPULAR_SONGS &&
                            item in shelf.items
                    }) return@click
                if (viewModel.openNativeItunesGenreTrack(tag, item, nativeGenrePopularity.snapshot))
                    appleShelfReturnTab = selectedTab
                return@click
            }
            if (viewModel.openAppleHomeAlbum(
                item.browseId, item.title, item.subtitle, item.thumbnailUrl,
            )) {
                if (selectedTab != TAB_SEARCH) appleShelfReturnTab = selectedTab
            }
            // Even a malformed Apple ID must not fall through to the old
            // album browse or playback path.
            return@click
        }
        // Weekly artist credit cards have their own live chart authority.
        // A stale card must not fall through to the generic album route.
        if (tabOrigin == PlaybackSourceType.HOME && shelfTitle == "Artistas nas paradas") {
            viewModel.currentWeeklyChartArtist(item, cachedCanonicalRows)?.let(viewModel::openCanonicalNativeDetail)
            return@click
        }
        val isPublicCommunity = canonicalCommunityCardIsMetadataOnly(
            tabOrigin, shelfTitle, canonicalCommunityHeading, item.browseId,
            allowHome = true,
        ) || canonicalCommunityCardIsMetadataOnly(
            tabOrigin, shelfTitle, com.music.aria.ui.CANONICAL_CUMULATIVE_CHART_HEADING,
            item.browseId, allowHome = true,
        )
        // A stale card must remain metadata-only even if the user disabled the
        // account during a click: disabling removes the shelf, not its safety gate.
        val isPersonalRecommendation = canonicalCommunityCardIsMetadataOnly(
            tabOrigin, shelfTitle, canonicalPersonalHeading, item.browseId,
            allowHome = true,
        )
        // Reject stale taps before even resolving private rows from the cache.
        if (isPersonalRecommendation && !com.music.aria.ui.homePersonalTapAllowed(
                listenBrainzAccountEnabled, listenBrainzAccountToken,
                canonicalPersonalRecommendationIsFresh(
                    canonicalPersonalRecommendations, System.currentTimeMillis(),
                ),
                (latestCatalogHome.value as? UiState.Success)?.data.orEmpty(),
                shelfTitle, item,
            )
        ) return@click
        val isWorldwideChart = tabOrigin == PlaybackSourceType.HOME &&
            shelfTitle == canonicalTrendingHeading &&
            worldwideTrendingShelf?.items?.any { it.browseId == item.browseId } == true
        val isMetadataOnly = isPublicCommunity || isPersonalRecommendation || isWorldwideChart
        val cached = canonicalEditorialRowForCard(
            when {
                isPersonalRecommendation ->
                    canonicalPersonalRecommendations.verifiedRows + cachedCanonicalRows
                isPublicCommunity || isWorldwideChart ->
                    canonicalExploreSitewide.verifiedRows + cachedCanonicalRows
                else -> (canonicalGenreResults as? UiState.Success)?.data.orEmpty() +
                    canonicalGenreArtists?.rows.orEmpty() +
                    canonicalGenrePopular?.rows.orEmpty() +
                    canonicalWorldwideReleases + cachedCanonicalRows
            },
            item.browseId,
        )
        if (cached?.kind == CanonicalSearchKind.RECORDING) {
            val tabAtTap = selectedTab
            val tagAtTap = activeGenrePagingTag
            val admitted = {
                selectedTab == tabAtTap &&
                    viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed() &&
                    (if (tabAtTap == TAB_HOME) {
                        (latestCatalogHome.value as? UiState.Success)?.data.orEmpty()
                    } else if (tabAtTap == TAB_EXPLORE && latestCatalogGenreTag.value == tagAtTap) {
                        (latestCatalogGenre.value as? UiState.Success)?.data.orEmpty()
                    } else emptyList()).any { shelf ->
                        shelf.title == shelfTitle && item in shelf.items
                    }
            }
            if (!tryMusicBrainzShelfPlayback(cached, admitted))
                communityMetadataRecording = cached
        } else if (cached != null) {
            viewModel.openCanonicalNativeDetail(cached)
        } else if (isMetadataOnly) {
            // Stale public or personal metadata cards fail closed; never become an album
            // with an invented detail type or a fallback playback source.
            Unit
        } else {
            item.browseId?.let { id ->
                val collection = downloadedReleases.firstOrNull {
                    Downloads.pageIdFor(it.id) == id
                }
                viewModel.openDetail(
                    browseId = id,
                    title = item.title,
                    subtitle = item.subtitle,
                    thumbnailUrl = item.thumbnailUrl,
                    type = when {
                        collection?.playlist == true || id.startsWith("local:playlist:") ->
                            BrowseType.PLAYLIST
                        else -> BrowseType.ALBUM
                    },
                )
            }
        }
    }
    // Shared by the Library tab itself and by a shelf's "Show all" page, so a
    // card opens the same way from either.
    val onLibraryItemClick: (ShelfItem) -> Unit = { item ->
        item.browseId?.let { id ->
            if (id == SPOTIFY_BROWSE_ID) {
                showSpotify = true
                return@let
            }
            if ((id == "local:all" || id == "local:downloads") && !LocalMediaRepository.hasStoragePermission(context)) {
                mediaPermissionLauncher.launch(mediaPermission)
            }
            // Left set rather than cleared: a card opened from a shelf's
            // "Show all" page stacks a detail page over it exactly as one
            // opened from the Library tab stacks over that, so back from the
            // release lands on the grid rather than skipping past it. Every
            // place that reads `libraryShowAll` alongside `detail` favours
            // `detail` while both are set — see the AnimatedContent below.
            viewModel.openDetail(
                browseId = id,
                title = item.title,
                subtitle = item.subtitle,
                thumbnailUrl = item.thumbnailUrl,
            )
        }
    }
    // Takes a list so a single tap on an album/playlist header can queue the
    // whole thing — the permission dance only needs to happen once for the
    // batch, not once per track.
    //
    // [from] is what the list *is*, when it is a release rather than a
    // selection: an album or a playlist. It is recorded whole, so the Downloads
    // page can offer the thing that was tapped back rather than the forty rows
    // it decomposed into — see [Downloads.rememberCollection]. Null for a single
    // track, which is not a release however many of them are asked for one at a
    // time.
    // Issue #172: no YT Music acquisition, even for album/playlist actions.
    // Each supported request opens a manual Soulseek search; the picker alone
    // can authorize a specific file, and only in devDebug.
    val startDownload: (List<Song>, DownloadTarget?) -> Unit = { requested, _ ->
        val song = requested.singleOrNull()
        val decision = SoulseekDownloadRouting.route(
            artist = song?.artist.orEmpty(),
            title = song?.title.orEmpty(),
            count = requested.size,
            pilotAvailable = BuildConfig.FLAVOR == "dev" && BuildConfig.DEBUG,
        )
        when (decision) {
            is SoulseekDownloadRouting.Decision.ManualSearch -> {
                val intent = Intent().setClassName(
                    context.packageName,
                    "com.music.aria.acquisition.a0.A0ManualLoginActivity",
                ).putExtra("bitchord.soulseek.manual.query", decision.query)
                runCatching { context.startActivity(intent) }.onFailure {
                    Toast.makeText(
                        context, "Seletor Soulseek indisponível nesta instalação.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            SoulseekDownloadRouting.Decision.BulkNotSupported ->
                Toast.makeText(
                    context,
                    "Download em lote indisponível: escolha uma música por vez no Soulseek.",
                    Toast.LENGTH_LONG,
                ).show()
            SoulseekDownloadRouting.Decision.Unavailable ->
                Toast.makeText(
                    context,
                    "Download Soulseek indisponível nesta variante ou música sem artista/título.",
                    Toast.LENGTH_LONG,
                ).show()
        }
    }
    /**
     * One track on its own, which is never a release.
     *
     * A track reached through AutoPlay or a radio queue often has no duration
     * string at all — YouTube's watch-queue rows don't always send
     * `lengthText` — while the player itself knows exactly how long the same
     * track runs once it has loaded. Backfilled from there when it's the song
     * on screen, so downloading it isn't handed a duration of zero and
     * silently skipped for lyrics — see [LyricsTag.forTrack].
     */
    val downloadSong: (Song) -> Unit = { song ->
        // A 30-second sample is not evidence of the full recording's length.
        val withDuration = if (!song.isAudioPreview && song.durationMillis() <= 0L &&
            player.song?.videoId == song.videoId && player.durationMs > 0L
        ) {
            song.copy(durationText = formatDurationText(player.durationMs))
        } else {
            song
        }
        startDownload(listOf(withDuration), null)
    }

    // Content padding leaves room for the frosted bar above and the tab bar
    // (plus mini player) below, so nothing is ever trapped under the glass.
    //
    // The top is measured off the bar rather than guessed at: the bar is pinned
    // under the status bar inset, and that inset varies by device and by window,
    // so a fixed number only ever lines up on the one device it was picked on.
    // See [topBarContentPadding].
    val listPadding = PaddingValues(
        top = topBarContentPadding(),
        bottom = if (player.song != null) 210.dp else 140.dp,
    )

    // What colour the page currently under the bars is. The fades either end
    // of the screen are flat colour wherever their blur has least to say, so
    // handing them the theme's background puts a black band on a page that is
    // washed in an artwork's colour instead. Off a detail page this resolves
    // to the theme's background anyway, which is exactly right there.
    //
    // An artist page is coloured from Apple's art when it has some, so this has
    // to read the same source the page does or the bars stay the YouTube photo's
    // colour while the page beneath them has moved on.
    val appleArtVersion by AppleArtistArtRepository.updates.collectAsStateWithLifecycle()
    val detailApple = remember(detail?.title, detail?.type, appleArtVersion) {
        detail?.takeIf { it.type == BrowseType.ARTIST }
            ?.let { AppleArtistArtRepository.cached(it.title) }
    }
    val detailPalette = rememberArtworkPalette(
        imageUrl = detailApple?.heroUrl ?: detail?.thumbnailUrl,
        keyColors = detailApple?.keyColors(),
    )

    // One set of numbers for the cards, the page, the stories and the shared
    // picture, so they cannot disagree. Read while any of them is on screen —
    // which includes the Library tab, since the cards live at the top of it.
    // See [rememberReplayState].
    // Page navigation is keyed by the canonical RecordingId, never provider/source IDs.
    var rediscoveryRecordingId by rememberSaveable { mutableStateOf<String?>(null) }
    var showCanonicalMyRatings by rememberSaveable { mutableStateOf(false) }
    // One native Library destination shared by local and current-account
    // OpenSubsonic assets. This replaces the local-only category routes.
    var unifiedLibraryCategory by remember {
        mutableStateOf<com.music.aria.data.listening.CanonicalSmartFilterContext?>(null)
    }
    // A pinned card opens its canonical release/artist detail directly; Back
    // returns to the landing shelf instead of an unrelated category list.
    var pinnedLibraryRequest by remember {
        mutableStateOf<com.music.aria.ui.screens.CanonicalLibraryPin?>(null)
    }
    val unifiedControls = remember { UnifiedLibraryUiControls() }
    // All entry points (category links, pinned album/artist) share one owner.
    // Source, star and sorting filters remain untouched while the default
    // display matches Apple: albums as covers, songs/artists as rows.
    LaunchedEffect(unifiedLibraryCategory) {
        unifiedLibraryCategory?.let { unifiedControls.selectCategory(it) }
    }
    // "Ver todos" is local-only today; share the actual native Library filter
    // controls without pretending Navidrome additions were locally indexed.
    val recentControls = remember {
        UnifiedLibraryUiControls().apply {
            sort = LocalMusicSort.DATE_ADDED
            viewType = LibraryViewType.GRID
        }
    }
    var recentSearching by remember { mutableStateOf(false) }
    var recentHeldRecording by remember {
        mutableStateOf<com.music.aria.ui.screens.V2DisplayRow?>(null)
    }
    var recentHeldOrigin by remember { mutableStateOf<HeldItem?>(null) }
    var recentPlaylistTarget by remember {
        mutableStateOf<com.music.aria.ui.screens.V2DisplayRow?>(null)
    }
    var recentRatingTarget by remember { mutableStateOf<String?>(null) }
    val recentPinRepository = remember(context) {
        com.music.aria.ui.screens.CanonicalLibraryPinRepository.get(context)
    }
    val recentLibraryPins by recentPinRepository.pins.collectAsStateWithLifecycle()
    val onRecentTrackHold: (com.music.aria.ui.screens.V2DisplayRow) -> Unit = { row ->
        recentHeldOrigin = LongPressOrigin.consume()
        recentHeldRecording = row.takeIf { recentHeldOrigin != null }
    }
    var unifiedLibrarySearching by remember { mutableStateOf(false) }
    // An explicit artist destination must reopen the artist root even if the
    // same artist already owns a nested album in the mounted Library screen.
    var unifiedLibraryArtistOpenToken by remember { mutableIntStateOf(0) }
    var unifiedLibraryDetailOpen by remember { mutableStateOf(false) }
    var unifiedLibraryNestedAlbumOpen by remember { mutableStateOf(false) }
    var unifiedDetailMenuActiveType by remember {
        mutableStateOf<com.music.aria.ui.screens.CanonicalLibraryEntityType?>(null)
    }
    var unifiedDetailOverflowAnchor by remember {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    var unifiedLibraryBackToken by remember { mutableIntStateOf(0) }
    // Put album action/sort state outside AriaApp: it is already close
    // to the JVM Compose method-size limit, and its chrome is reused below.
    val unifiedAlbumUi = remember { UnifiedAlbumDetailUiState() }
    // A typed ReleaseId from the actual nested/native detail, never an album
    // guessed from text or another entity type. Used only by the top toolbar.
    var unifiedAlbumRatingSelection by remember {
        mutableStateOf<com.music.aria.ui.screens.CanonicalLibrarySelection?>(null)
    }
    LaunchedEffect(
        unifiedLibraryCategory, unifiedLibraryDetailOpen, unifiedLibraryNestedAlbumOpen,
    ) {
        if (!shouldUseUnifiedAlbumDetailToolbar(
                unifiedLibraryCategory, unifiedLibraryDetailOpen,
                unifiedLibraryNestedAlbumOpen,
            )
        ) unifiedAlbumUi.resetDetail()
    }
    var showPlaylistLibrary by rememberSaveable { mutableStateOf(false) }
    var pinnedPlaylistRequest by remember { mutableStateOf<String?>(null) }
    var openedCanonicalPlaylist by remember {
        mutableStateOf<com.music.aria.ui.screens.LibraryPlaylistCard?>(null)
    }
    var playlistLibraryQuery by rememberSaveable { mutableStateOf("") }
    var playlistLibrarySearching by remember { mutableStateOf(false) }
    var playlistLibrarySort by rememberSaveable {
        mutableStateOf(com.music.aria.ui.screens.PlaylistLibrarySort.DEFAULT)
    }
    var playlistLibraryFilter by rememberSaveable {
        mutableStateOf(com.music.aria.ui.screens.PlaylistLibraryTypeFilter.ALL)
    }
    var playlistLibrarySortMenu by remember { mutableStateOf(false) }
    var playlistLibraryOptionsMenu by remember { mutableStateOf(false) }
    var playlistSortOrFilterAnchor by remember {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    var playlistOverflowAnchor by remember {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    var playlistLibraryCount by remember { mutableIntStateOf(0) }
    val playlistLibraryListState = rememberLazyListState()
    val playlistDetailListState = rememberLazyListState()
    var playlistDetailSearching by remember { mutableStateOf(false) }
    var playlistDetailQuery by rememberSaveable { mutableStateOf("") }
    var playlistDetailRows by remember { mutableStateOf<List<com.music.aria.ui.screens.V2DisplayRow>?>(null) }
    var playlistDetailSort by rememberSaveable {
        mutableStateOf(com.music.aria.ui.screens.PlaylistLibrarySort.DEFAULT)
    }
    var playlistDetailSortMenu by remember { mutableStateOf(false) }
    var playlistDetailOptionsMenu by remember { mutableStateOf(false) }
    LaunchedEffect(openedCanonicalPlaylist?.id) {
        playlistDetailRows = null
        playlistDetailOptionsMenu = false
        playlistDetailSortMenu = false
        playlistDetailSearching = false
        playlistDetailQuery = ""
        playlistDetailSort = com.music.aria.ui.screens.PlaylistLibrarySort.DEFAULT
    }
    var showSmartPlaylistBuilder by rememberSaveable { mutableStateOf(false) }
    var editingSmartPlaylistId by remember { mutableStateOf<String?>(null) }
    var editingNormalPlaylistId by remember { mutableStateOf<String?>(null) }
    var startNormalPlaylistSongPicker by remember { mutableStateOf(false) }
    val replayOpen = showReplay || replayStory != null || showReplayShare ||
        (selectedTab == TAB_LIBRARY && detail == null && !showSettings)
    val (replay, setReplayPeriod) = rememberReplayState(replayOpen)
    val replayCards = remember(replay.summary) {
        replay.summary?.takeUnless { it.isEmpty }?.cards(context).orEmpty()
    }

    // ---- The track in the player ----
    // Whatever started this track knew its title and its artwork, but rarely
    // which album or artist page it belongs to. Fill that in while the player
    // is actually up — when the sheet is raised, so playing an album from the
    // mini player still costs nothing.
    val playerShowing = showNowPlaying
    var links by remember { mutableStateOf<Song?>(null) }
    // No page-link enrichment is requested from the retired YouTube backend.
    // Existing canonical IDs on the queued Song remain authoritative; a
    // historical video ID alone cannot establish an artist or album identity.
    LaunchedEffect(player.song?.videoId, playerShowing) {
        links = null
        linksLoading = false
    }
    // The latest queue identity must be read after an asynchronous artist
    // lookup, not from the stale PlayerState captured when the tap began.
    val currentPlayerArtistTapKey by androidx.compose.runtime.rememberUpdatedState(
        player.song?.queueEntryId to player.song?.videoId,
    )
    val currentPlayerSheetVisible by androidx.compose.runtime.rememberUpdatedState(
        showNowPlaying,
    )
    val playerSong = player.song?.let { current ->
        val extra = links?.takeIf { it.videoId == current.videoId } ?: return@let current
        current.copy(
            artistId = current.artistId ?: extra.artistId,
            albumId = current.albumId ?: extra.albumId,
            albumName = current.albumName ?: extra.albumName,
        )
    }
    // The three-dot menu snapshots the track into songActions when it's opened,
    // so a menu opened before the lookup above resolves would otherwise be
    // stuck without album/artist rows even after the ids come in. Keep it in
    // sync while it's showing this track.
    LaunchedEffect(playerSong) {
        if (playerSong != null && songActions?.videoId == playerSong.videoId) {
            songActions = playerSong
        }
    }

    // One provider-scoped destination shared by both the Now Playing credit
    // and the player's ⋮ "Open artist" action. Never convert a local artist
    // into a public-catalog query, even if its display name is identical.
    val openVerifiedPlayerArtistInLibrary:
        (com.music.aria.ui.components.SourceOwnedArtistEvidence) -> Unit = { artist ->
        songActions = null
        dismissPlayer()
        viewModel.clearDetail()
        openedPublicPlaylist = null
        showAllLocalRecentAdditions = false
        libraryShowAll = null
        showReplay = false
        settingsSubScreen = null
        showSettings = false
        selectedTab = TAB_LIBRARY
        unifiedControls.sourceKey = artist.providerKey
        unifiedControls.stars = null
        pinnedLibraryRequest = com.music.aria.ui.screens.CanonicalLibraryPin(
            com.music.aria.ui.screens.CanonicalLibrarySelection(
                com.music.aria.ui.screens.CanonicalLibraryEntityType.ARTIST,
                artist.artistId,
            ),
            artist.artistName,
            "",
        )
        unifiedLibrarySearching = false
        unifiedLibraryBackToken = 0
        unifiedLibraryArtistOpenToken++
        unifiedLibraryNestedAlbumOpen = false
        unifiedAlbumRatingSelection = null
        unifiedLibraryCategory =
            com.music.aria.data.listening.CanonicalSmartFilterContext.ARTISTS
    }

    // Both player album entry points resolve against queue provenance before
    // navigating. No local/public fallback may cross that source boundary.
    var playerAlbumResolving by remember { mutableStateOf(false) }
    val openPlayerAlbum: (Song, () -> Boolean) -> Unit = albumTap@{ targetSong, isCurrent ->
        if (playerAlbumResolving || !isCurrent()) return@albumTap
        playerAlbumResolving = true
        scope.launch {
            try {
                val target = com.music.aria.ui.components.resolvePlayerAlbumDestination(
                    song = targetSong,
                    resolveLibrary = { com.music.aria.ui.components.verifiedPlayerSourceOwnedAlbum(context, it) },
                    resolveCatalog = viewModel::resolveCatalogPlaybackAlbum,
                )
                if (!isCurrent()) return@launch
                when (target) {
                    is com.music.aria.ui.components.PlayerAlbumDestination.Library -> {
                        val album = target.album
                        songActions = null
                        dismissPlayer()
                        viewModel.clearDetail()
                        openedPublicPlaylist = null
                        showAllLocalRecentAdditions = false
                        libraryShowAll = null
                        showReplay = false
                        settingsSubScreen = null
                        showSettings = false
                        selectedTab = TAB_LIBRARY
                        unifiedControls.sourceKey = album.providerKey
                        unifiedControls.stars = null
                        pinnedLibraryRequest = com.music.aria.ui.screens.CanonicalLibraryPin(
                            com.music.aria.ui.screens.CanonicalLibrarySelection(
                                com.music.aria.ui.screens.CanonicalLibraryEntityType.ALBUM, album.releaseId,
                            ), album.title, album.artist,
                        )
                        unifiedLibrarySearching = false
                        unifiedLibraryBackToken = 0
                        unifiedLibraryNestedAlbumOpen = false
                        unifiedLibraryCategory =
                            com.music.aria.data.listening.CanonicalSmartFilterContext.ALBUMS
                    }
                    is com.music.aria.ui.components.PlayerAlbumDestination.Catalog -> {
                        val album = target.album
                        val title = album.title.ifBlank { context.getString(R.string.album) }
                        val artist = album.artist.ifBlank { targetSong.artist }
                        songActions = null
                        dismissPlayer()
                        showReplay = false
                        settingsSubScreen = null
                        when {
                            album.route.startsWith("apple_music_web:") -> {
                                if (viewModel.openAppleMusicWebDetail(ShelfItem(
                                    title, artist, null, null, album.route,
                                ))) appleShelfReturnTab = selectedTab
                                else showQueueNotice("Álbum indisponível neste catálogo")
                            }
                            album.route.startsWith("itunes:") -> {
                                viewModel.setSearchSource(SearchSource.CANONICAL)
                                viewModel.openAppleEditorialEntry(com.music.aria.ui.screens.AppleEditorialSearchRow(
                                    browseId = album.route, title = title, artistName = artist,
                                    artworkUri = null, releaseDate = null,
                                    kind = com.music.aria.ui.screens.AppleEditorialSearchKind.ALBUM,
                                ))
                                appleShelfReturnTab = selectedTab
                            }
                            else -> openVerifiedCanonicalPlayerAlbum(
                                album.route, title, artist, context.getString(R.string.album),
                            ) { id, name, credit, type ->
                                viewModel.openDetail(id, name, credit, null, type)
                            }
                        }
                    }
                    null -> showQueueNotice("Não foi possível identificar o álbum nesta fonte")
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent()) showQueueNotice("Não foi possível abrir o álbum desta fonte")
            } finally {
                playerAlbumResolving = false
            }
        }
    }

    // The player's whole parameter list, kept apart from the sheet that
    // mounts it so the sheet's own setup reads on its own.
    val nowPlaying: @Composable (Song) -> Unit = { song ->
        val effectiveSong = song
        val displayedSong = activeRadioSeed
            ?.takeIf { (videoId, _) -> effectiveSong.radioName == null && videoId == effectiveSong.videoId }
            ?.let { (videoId, name) ->
                effectiveSong.copy(
                    radioName = name,
                    playbackSource = name,
                    playbackSourceType = PlaybackSourceType.SHARED_LINK,
                    playbackSourceId = videoId,
                )
            }
            ?: effectiveSong
        val playedBy = partyState
            .takeIf {
                it.inParty && it.playback.track?.videoId == displayedSong.videoId
            }
            ?.playback
            ?.let { playback ->
                playback.startedByName?.takeIf(String::isNotBlank)
                    ?: partyState.members.firstOrNull {
                        it.memberId == playback.startedBy
                    }?.displayName?.takeIf(String::isNotBlank)
            }
        val verifiedQueueAlbum by produceState<String?>(
            initialValue = null,
            key1 = player.queue,
            key2 = player.queueIndex,
            key3 = displayedSong,
        ) {
            val contextualQueue = player.queue.mapIndexed { index, queued ->
                if (index == player.queueIndex) {
                    com.music.aria.ui.components.effectiveQueueAlbumSeed(queued, displayedSong)
                } else queued
            }
            value = try {
                com.music.aria.ui.components.verifiedQueueAlbumTitle(
                    context, contextualQueue, player.queueIndex,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        var artistTapResolving by remember(displayedSong.queueEntryId, displayedSong.videoId) {
            mutableStateOf(false)
        }
        var localRatingDialogOpen by remember(displayedSong.videoId) { mutableStateOf(false) }
        var playerRatingAnchor by remember(displayedSong.videoId) {
            mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
        }
        val openMenuFromPlayer: (Any?, Boolean) -> Unit = { loadedArtworkModel, appleQueue ->
            menuFromPlayer = true
            menuFromAppleQueue = appleQueue
            songMenuOrigin = null
            openedPlayerArtwork = com.music.aria.ui.player.CanonicalPlaybackArtworkIdentity
                .fromSong(displayedSong)
                ?.let { identity -> loadedArtworkModel?.let { identity to it } }
            songActions = displayedSong
        }
        // The cross-window dialog needs an already attached player source.
        // Do not attach it for the first time in the same frame as the dialog.
        // The source belongs to this visible player, never the catalog behind it.
        val ratingModalHaze = remember { HazeState() }
        Box(Modifier.fillMaxSize().then(
            if (!reduceDynamicBlur)
                Modifier.hazeSource(ratingModalHaze)
            else Modifier,
        ).then(
            if (menuFromPlayer && menuFromAppleQueue && songActions != null && !reduceDynamicBlur)
                Modifier.hazeSource(playerOverflowMenuHaze)
            else Modifier,
        )) {
        NowPlayingScreen(
            song = displayedSong,
            playedBy = playedBy,
            accountName = account?.name,
            windowWidth = windowWidth,
            windowHeight = windowHeight,
            isPlaying = player.isPlaying,
            isLoading = playPauseBusy,
            position = player.position,
            durationMs = player.durationMs,
            audioVersionSwitching = false,
            onPlayPause = {
                togglePlayPause()
            },
            onNext = { controller?.seekToNextMediaItem() },
            onPrevious = { controller?.seekToPrevious() },
            onBlockedControl = showHostOnlyNotice,
            onSeekFraction = { fraction ->
                controller?.let { player ->
                    // Read at the moment of the seek, not from the
                    // polled snapshot the screen draws with: a track
                    // change updates the current item before it updates
                    // the duration, so a fraction dropped seconds after
                    // a transition would otherwise be scaled by the
                    // previous song's length.
                    val duration = player.duration
                    if (duration > 0) {
                        player.seekTo(
                            (fraction * duration).toLong()
                                .coerceIn(0L, (duration - SEEK_END_GUARD_MS).coerceAtLeast(0L)),
                        )
                    }
                }
            },
            onSeek = { target ->
                controller?.let { player ->
                    // Clamped here rather than at each caller because
                    // not every caller can clamp. The scrubber's target
                    // is a fraction of the duration and cannot overrun,
                    // but a tapped lyric line seeks to a timestamp from
                    // whichever transcription matched on title, artist
                    // and duration — and a match against a slightly
                    // longer master puts every line late, so a tap near
                    // the end asks for a position past the end of this
                    // stream. Media3 answers that by clamping to the
                    // final millisecond, which ends the track and starts
                    // the next one: tapping the last line of a song
                    // skipped it.
                    val duration = player.duration
                    player.seekTo(
                        if (duration > 0) {
                            target.coerceIn(0L, (duration - SEEK_END_GUARD_MS).coerceAtLeast(0L))
                        } else {
                            target.coerceAtLeast(0L)
                        },
                    )
                }
            },
            queue = player.queue,
            queueIndex = player.queueIndex,
            hasPrevious = player.hasPrevious,
            hasNext = player.hasNext,
            repeatMode = player.repeatMode,
            shuffleEnabled = shuffleEnabled,
            autoplayEnabled = autoplayEnabled,
            signedIn = signedIn,
            onEditCanonicalRating = { localRatingDialogOpen = true },
            onRatingAnchorChange = { playerRatingAnchor = it },
            appleQueueStyle = true,
            verifiedQueueAlbumTitle = verifiedQueueAlbum,
            lyricsShareRequestToken = playerShareLyricsRequestToken,
            onLyricsShareRequestConsumed = { playerShareLyricsRequestToken = 0 },
            // The service owns both the queue and the Shuffle state. Keeping
            // the toggle on that side prevents the UI from changing the icon
            // before its asynchronous reorder command has actually landed.
            onToggleShuffle = { controller?.toggleShuffle() },
            onCycleRepeat = {
                controller?.let {
                    val next = when (it.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                    // Persist the new repeat mode so it survives app restarts.
                    AppSettings.setRepeatMode(next)
                    // Nothing else to do here: PlaybackService watches the
                    // repeat mode itself and takes AutoPlay's tracks out of
                    // the queue for the duration of repeat-all — and, unlike
                    // this screen, is still around to put them back when the
                    // loop ends.
                    it.repeatMode = next
                }
            },
            onToggleAutoplay = {
                // PlaybackService owns the setting and queue extension so
                // this path and the notification use exactly one loader.
                controller?.toggleAutoplay()
            },
            onJumpTo = { index ->
                controller?.let { c ->
                    // The session applies the jump plan to its own player (see
                    // its seekTo override); editing the queue from here would
                    // round-trip every item through the controller and lose
                    // their bounded-window metadata.
                    c.seekTo(index, 0L)
                    c.play()
                }
            },
            onRemoveFromQueue = { controller?.removeMediaItem(it) },
            onMoveInQueue = { from, to -> controller?.moveMediaItem(from, to) },
            onQueueDragActiveChange = { active -> controller?.setQueueDragActive(active) },
            // The enriched copy, not player.song — otherwise the menu
            // hides the album and artist rows even once their browse
            // ids have been resolved.
            onOpenMenu = { loadedArtworkModel -> openMenuFromPlayer(loadedArtworkModel, true) },
            onOpenQueueMenu = { loadedArtworkModel -> openMenuFromPlayer(loadedArtworkModel, true) },
            onOverflowAnchorChange = { bounds -> playerMenuAnchor = bounds },
            // Contextual menus no longer blur the entire Now Playing surface.
            // Only the compact card owns its neutral action material.
            modifier = Modifier,
            onOpenAlbum = {
                openPlayerAlbum(displayedSong) {
                    currentPlayerSheetVisible && currentPlayerArtistTapKey ==
                        (displayedSong.queueEntryId to displayedSong.videoId)
                }
            },
            // Artist credits are not catalog search terms. The tap uses the
            // same exact source-owned verification as the player ⋮ menu:
            // MediaStore -> local Library, OpenSubsonic -> that server's
            // Library, or an explicitly linked Apple/MusicBrainz artist ID.
            // A tag contains an artist *name*, not a globally verified person.
            onOpenArtist = artistTap@{ id, name ->
                if (artistTapResolving) return@artistTap
                artistTapResolving = true
                playerSheetScope.launch {
                    try {
                        val evidence = com.music.aria.ui.components
                            .verifiedPlayerSourceOwnedArtist(context, displayedSong)
                        val catalogArtistRoute = displayedSong.catalogRecordingSourceId?.let {
                            viewModel.resolveCatalogPlaybackArtist(it, name)
                        }
                        // A slow provider/Room read must not navigate away from
                        // a different track that played while this tap awaited.
                        if (!currentPlayerSheetVisible ||
                            currentPlayerArtistTapKey !=
                                (displayedSong.queueEntryId to displayedSong.videoId)
                        ) return@launch
                        when (val target = com.music.aria.ui.components.planPlayerArtistTapRoute(
                            song = displayedSong,
                            clickedId = id,
                            clickedName = name,
                            sourceOwned = evidence,
                            catalogArtistRoute = catalogArtistRoute,
                        )) {
                            is com.music.aria.ui.components.PlayerArtistTapRoute.SourceOwned -> {
                                openVerifiedPlayerArtistInLibrary(target.artist)
                            }
                            is com.music.aria.ui.components.PlayerArtistTapRoute.Catalog -> {
                                dismissPlayer()
                                showReplay = false
                                settingsSubScreen = null
                                when {
                                    target.browseId.startsWith("apple_music_web:") -> {
                                        if (viewModel.openAppleMusicWebDetail(ShelfItem(
                                            title = target.artistName, subtitle = "", thumbnailUrl = null,
                                            videoId = null, browseId = target.browseId,
                                        ))) appleShelfReturnTab = selectedTab
                                    }
                                    target.browseId.startsWith("itunes:") -> {
                                        viewModel.openAppleEditorialEntry(com.music.aria.ui.screens.AppleEditorialSearchRow(
                                            browseId = target.browseId, title = target.artistName,
                                            artistName = target.artistName, artworkUri = null, releaseDate = null,
                                            kind = com.music.aria.ui.screens.AppleEditorialSearchKind.ARTIST,
                                        ))
                                        appleShelfReturnTab = selectedTab
                                    }
                                    else -> viewModel.openDetail(
                                        target.browseId, target.artistName, context.getString(R.string.artist),
                                        null, BrowseType.ARTIST,
                                    )
                                }
                            }
                            null -> showQueueNotice("Artista não identificado nesta fonte")
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        showQueueNotice("Não foi possível abrir o artista desta fonte")
                    } finally {
                        artistTapResolving = false
                    }
                }
            },
            onOpenPlaybackSource = openSource@{
                val sourceType = displayedSong.playbackSourceType ?: PlaybackSourceType.QUEUE
                val sourceTitle = displayedSong.playbackSource
                    ?: displayedSong.albumName
                    ?: queueLabel
                val sourceId = displayedSong.playbackSourceId

                // A context link is navigation, not another page stacked over
                // Now Playing. Clear the current route before restoring it.
                dismissPlayer()
                viewModel.clearDetail()
                showSettings = false
                showAccountScrobbling = false
                showSources = false
                showListenTogether = false
                showEqualizer = false
                showReplay = false
                settingsSubScreen = null
                showHistory = false
                showDiscord = false
                showSpotify = false
                libraryShowAll = null

                when (sourceType) {
                    PlaybackSourceType.BROWSE -> {
                        val id = sourceId ?: return@openSource
                        viewModel.closeMoodGenre()
                        viewModel.openDetail(id, sourceTitle)
                    }
                    PlaybackSourceType.HOME -> {
                        viewModel.closeMoodGenre()
                        selectedTab = TAB_HOME
                    }
                    PlaybackSourceType.SEARCH -> {
                        viewModel.closeMoodGenre()
                        selectedTab = TAB_SEARCH
                    }
                    PlaybackSourceType.HISTORY -> showHistory = true
                    PlaybackSourceType.REPLAY -> {
                        replayLandingPage = ReplayStoryPage.INTRO
                        showReplay = true
                    }
                    PlaybackSourceType.EXPLORE -> selectedTab = TAB_EXPLORE
                    PlaybackSourceType.SHARED_LINK -> {
                        val id = sourceId ?: return@openSource
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse("https://music.youtube.com/watch?v=$id"),
                            ),
                        )
                    }
                    // Handled inside NowPlayingScreen by opening its queue.
                    PlaybackSourceType.QUEUE -> Unit
                }
            },
            lyrics = lyrics.takeUnless { displayedSong.isAudioPreview },
            lyricsSource = lyricsSource.takeUnless { displayedSong.isAudioPreview },
            lyricsProviderStates = if (displayedSong.isAudioPreview) emptyMap() else lyricsProviderStates,
            onSelectLyricsProvider = viewModel::selectLyricsProvider,
            lyricsUnavailable = lyricsChecked && lyrics.isNullOrEmpty(),
            lyricsOffsetOpen = showLyricsOffset && !displayedSong.isAudioPreview,
            onDismissLyricsOffset = { showLyricsOffset = false },
            onListenTogether = {
                // The player is a sheet over the page, so it has to come down
                // for the page to be read at all.
                dismissPlayer()
                showSettings = true
                showListenTogether = true
            },
            onClearQueue = {
                // Keep what's playing and context/autoplay; drop user-queued tracks.
                controller?.let { c ->
                    QueueCoordinator.clearUserQueue(c)
                }
            },
            onClearQueueHistory = {
                // Only the rows before the current song are played history.
                // Media3 preserves the current song and all upcoming entries.
                controller?.let { c ->
                    val endExclusive = c.currentMediaItemIndex.coerceIn(0, c.mediaItemCount)
                    if (endExclusive > 0) c.removeMediaItems(0, endExclusive)
                }
            },
        )
        val previewRatingLabel = com.music.aria.ui.screens.amsPreviewRatingLabel(displayedSong)
        if (localRatingDialogOpen && previewRatingLabel != null) {
            com.music.aria.ui.screens.CanonicalMetadataRecordingRatingDialog(
                recordingId = previewRatingLabel.recordingId,
                onDismiss = { localRatingDialogOpen = false },
                sourceLabel = previewRatingLabel,
                isCurrent = {
                    controller?.currentMediaItem?.toSong()?.let {
                        it.isAudioPreview && it.videoId == previewRatingLabel.recordingId &&
                            it.queueEntryId == displayedSong.queueEntryId
                    } == true && com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull())
                },
                anchorBounds = playerRatingAnchor,
                artworkUrl = displayedSong.thumbnailUrl,
                hazeState = ratingModalHaze,
            )
        } else if (localRatingDialogOpen) {
            CanonicalSongRatingDialog(
                song = displayedSong,
                onDismiss = { localRatingDialogOpen = false },
                anchorBounds = playerRatingAnchor,
                highlightPlayerLauncher = true,
                hazeState = ratingModalHaze,
            )
        }
        recoveryNotice?.let { notice ->
            PlaybackRecoveryBanner(
                notice = notice,
                onRetry = { controller?.retryCanonicalFailure(notice.entryId) },
                onDismiss = { PlaybackRecoveryNotices.dismiss(notice.entryId) },
                retryEnabled = controller != null && !controlsLocked,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 58.dp, start = 18.dp, end = 18.dp),
            )
        }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // Keep route-specific BackHandler order unchanged while compiling the
        // Compose callbacks outside the oversized AriaApp method. In
        // particular, the last enabled handler retains its navigation priority.
        val routeBackHandlers: @Composable () -> Unit = {
            // A pushed album/artist/playlist page replaces the tab content but
            // leaves the tab bar and mini player in place.
            // Replay's three layers unwind in the order they were opened. Ahead of
            // every other handler because they are drawn over everything else.
            BackHandler(enabled = showReplayShare) { showReplayShare = false }
            BackHandler(enabled = replayStory != null && !showReplayShare) { replayStory = null }
            BackHandler(
                enabled = showReplay && replayStory == null && !showReplayShare,
            ) {
                if (settingsSubScreen == "replay") {
                    // Dismiss Replay overlay and return to SettingsSheet beneath.
                    showReplay = false
                    settingsSubScreen = null
                } else {
                    showReplay = false
                }
            }
            BackHandler(
                enabled = detail != null && !showSettings && !showAccountScrobbling && !showSources && !showListenTogether &&
                    !showEqualizer && !showReplay,
            ) { viewModel.closeDetail() }

            BackHandler(enabled = showDiscord) {
                showDiscord = false
            }
            BackHandler(enabled = showSpotify && detail == null) {
                showSpotify = false
            }
            BackHandler(enabled = showAccountScrobbling && !showDiscord && !showSpotify) {
                showAccountScrobbling = false
                if (settingsSubScreen == "account_scrobbling") { settingsSubScreen=null; if(musicOrigin==MusicPanel.STATS)finishMusicSetting() }
            }
            BackHandler(enabled = showSources) {
                showSources = false
                if (settingsSubScreen == "sources") settingsSubScreen = null
            }
            BackHandler(enabled = showListenTogether) {
                showListenTogether = false
                if (settingsSubScreen == "listen_together") settingsSubScreen = null
            }
            BackHandler(enabled = showEqualizer) {
                showEqualizer = false
                if (settingsSubScreen == "equalizer") settingsSubScreen = null
            }
            BackHandler(enabled = settingsSubScreen == "soulseek" ||
                settingsSubScreen == "diagnostics") {
                settingsSubScreen = null
            }
            // One back step out of Settings, or out of any tab but Home, lands on
            // Home rather than exiting — only Home itself hands back to the system,
            // which is what actually closes/minimizes the app.
            BackHandler(enabled = showSettings && settingsSubScreen == null && !showSpotify && !showAccountScrobbling && !showSources && !showListenTogether && !showEqualizer && !showReplay) {
                if (settingsSection != null) {
                    finishMusicSetting()
                } else {
                    showSettings = false
                    // Closing the root settings page, not a nested category.
                    if (detail == null && !showReplay) selectedTab = TAB_HOME
                }
            }
            BackHandler(
                enabled = detail == null && !showSettings && !showAccountScrobbling && !showSpotify &&
                    !showSources && !showListenTogether && !showEqualizer && !showReplay &&
                    selectedTab != TAB_HOME && openedPublicPlaylist == null,
            ) {
                selectedTab = TAB_HOME
            }
            BackHandler(enabled = showUpdateDialog) { showUpdateDialog = false }
            BackHandler(enabled = showListenBrainzLogin) { showListenBrainzLogin = false }
            BackHandler(enabled = showLastfmLogin) { showLastfmLogin = false }
            BackHandler(enabled = discordDialog != null) { discordDialog = null }
            BackHandler(enabled = editingSource != null) { editingSource = null }
            BackHandler(enabled = editingPartyServer) { editingPartyServer = false }
            BackHandler(enabled = editingSignatureApi) { editingSignatureApi = false }
            BackHandler(enabled = showHistory) { showHistory = false }
            // Disabled while a detail page is open over the grid: that one's own
            // BackHandler below has to close first, or back would skip past it
            // straight to Library. See [onLibraryItemClick].
            BackHandler(enabled = libraryShowAll != null && detail == null) { libraryShowAll = null }
            BackHandler(enabled = amsAlbumChartRoute != null && detail == null && appleNativeRouteKey == null && !showSettings && !showReplay && !showSources) { chartNavigation.close() }
            BackHandler(enabled = showAllLocalRecentAdditions && detail == null) { showAllLocalRecentAdditions = false }
            BackHandler(enabled = detailActiveShelf != null) { detailActiveShelf = null }
            BackHandler(enabled = rediscoveryRecordingId != null) { rediscoveryRecordingId = null }
            BackHandler(enabled = communityMetadataRecording != null) { communityMetadataRecording = null }
            BackHandler(enabled = activeCanonicalGenre != null && selectedTab == TAB_EXPLORE &&
                detail == null && communityMetadataRecording == null && openedPublicPlaylist == null
            ) { genreNavigation.back() }
            BackHandler(enabled = catalogExpandedShelf != null && detail == null &&
                appleNativeRouteKey == null && discogsRoute == null && openedPublicPlaylist == null &&
                communityMetadataRecording == null && amsAlbumChartRoute == null &&
                !showSettings && !showReplay && !showSources
            ) { catalogExpandedShelf = null }
            BackHandler(enabled = openedPublicPlaylist != null) { openedPublicPlaylist = null }
            BackHandler(enabled = showCanonicalMyRatings) { showCanonicalMyRatings = false }
            BackHandler(enabled = unifiedLibraryCategory != null) {
                if (unifiedLibraryDetailOpen) unifiedLibraryBackToken++
                else unifiedLibraryCategory = null
            }
            BackHandler(enabled = showPlaylistLibrary && detail == null &&
                !showSmartPlaylistBuilder) {
                if (openedCanonicalPlaylist != null) openedCanonicalPlaylist = null
                else showPlaylistLibrary = false
            }
            BackHandler(enabled = showSmartPlaylistBuilder) { showSmartPlaylistBuilder = false }
            // Exact Apple storefront routes belong to the Search tab, not
            // the legacy MusicBrainz/native detail stack. Nested album back
            // returns to its Apple artist before Search, never to Home.
            BackHandler(
                enabled = (selectedTab == TAB_SEARCH || selectedTab == appleShelfReturnTab) && detail == null &&
                    !showSettings && !showReplay && !showSources &&
                    !showSmartPlaylistBuilder && appleAlbumNavigation != null &&
                    detailActiveShelf == null,
            ) { backAppleAlbum() }
            BackHandler(
                enabled = (selectedTab == TAB_SEARCH || selectedTab == appleShelfReturnTab) && detail == null &&
                    !showSettings && !showReplay && !showSources &&
                    !showSmartPlaylistBuilder && appleAlbumNavigation == null &&
                    appleArtistNavigation != null && detailActiveShelf == null,
            ) {
                viewModel.backAppleEditorialArtist()
                appleShelfReturnTab = null
            }
            BackHandler(
                enabled = detail == null && appleNativeRouteKey?.startsWith("apple_music_web:") == true &&
                    !showSettings && !showReplay && !showSources &&
                    !showSmartPlaylistBuilder && detailActiveShelf == null,
            ) { backAmsDetail() }
            BackHandler(
                enabled = detail == null &&
                    !showSettings && !showReplay && !showSources &&
                    !showSmartPlaylistBuilder && discogsRoute != null &&
                    detailActiveShelf == null,
            ) {
                viewModel.discogsNativeCatalog.back()
            }

        }
        routeBackHandlers()
        BackHandler(enabled = authorialDetail!=null && communityMetadataRecording==null && !showSettings && !showReplay && !showSources) {
            authorialOpened=null
        }
        BackHandler(enabled = ariaContribution.detail!=null && !showSettings && !showReplay && !showSources) {
            if(detailActiveShelf!=null)detailActiveShelf=null else viewModel.ariaContributionUi.backDetail()
        }


        // On a tablet the page and the player stand side by side rather than
        // one over the other: everything a phone stacks in a single column —
        // the feed, the frosted bars, the tab row — becomes the left half of
        // a row, and the player is the right. Off a tablet the row has the
        // one child it always had and changes nothing.
        // Capture the actual app page AND floating mini-player/navigation bar
        // as one blur source while a long-press preview is raised. Haze alone
        // cannot reliably sample pages nested inside AnimatedContent.
        val heldOverlayVisible =
            (songActions != null && songMenuOrigin != null) ||
            (browseActions != null && browseMenuOrigin != null) ||
            (recentHeldRecording != null && recentHeldOrigin != null) ||
            (heldCatalogSearchRow != null && heldCatalogSearchOrigin != null) ||
            amsSearchHeld.visible || amsShelfHeld.visible || providerShelfHeld.visible ||
            (heldPublicPlaylistSearchRow != null && heldPublicPlaylistSearchOrigin != null)
        // Keep the page stable while the held bitmap lifts and returns.
        // Re-blurring the whole Activity each frame flashed its content.
        // This owner is shared by the visible top bar AND its separately
        // hosted Haze popups. Keep it outside the nested page Box so no
        // stale page can mount a second row of controls in either layer.
        // The full-screen playlist editor owns a separate Android Dialog
        // window. Keep the real originating page mounted until that window is
        // drawn; routing to an empty activity slot first creates black gaps on
        // both entry and dismissal. The in-Library creation modal is unchanged.
        val playlistRoute = canonicalPlaylistModalBackgroundRoute(showPlaylistLibrary)
        val discogsPageRouteKey = com.music.aria.ui.discogsNativeDetailRouteKey(
            discogsRoute, discogsBrowseId,
        )
        // Preserve the existing page route and its Back stack. Only
        // the composited arrival changes for tab-to-tab navigation.
        val pageRouteKey = when {
                showSpotify && detail == null -> "spotify"
                showDiscord -> "discord"
                showHistory -> "history"
                // `&& detail == null`: a card opened from the grid
                // stacks a detail page over it exactly as one opened
                // from the Library tab does — see
                // [onLibraryItemClick] — so with both set this must
                // give way to the `detail != null` branch below it
                // rather than keep showing the grid underneath.
                libraryShowAll != null && detail == null -> "library_show_all"
                showAllLocalRecentAdditions && detail == null -> "local_recent_additions"
                // When a sub-screen overlay is active, keep SettingsSheet
                // mounted so its scroll position survives.  The overlay is
                // rendered below the AnimatedContent block.
                settingsSubScreen != null -> "settings"
                showAccountScrobbling -> "account_scrobbling"
                showSources -> "sources"
                showListenTogether -> "listen_together"
                showEqualizer -> "equalizer"
                // Above Replay, not below it. The top bar's account
                // button sets `showSettings` from every page including
                // this one, so with Replay winning the tie the button
                // was live, hit, and changed nothing on screen.
                showSettings -> "settings"
                showReplay -> "replay"
                // A metadata-only recording opened from an artist
                // overlays that detail; Back restores the artist intact.
                communityMetadataRecording != null -> "community_recording:" + communityMetadataRecording!!.musicBrainzId
                openedPublicPlaylist != null -> "public_playlist:" + openedPublicPlaylist!!.mbid
                authorialDetail!=null -> "aria-authorial:"+authorialDetail.playlist.id
                ariaContribution.detail!=null -> "aria-native-detail:"+ariaContribution.detail.key
                detail != null -> detail.browseId
                // Exactly like MusicBrainz's native DetailPage, route by
                // provider-owned browseId, never by a generic source screen.
                discogsPageRouteKey != null -> discogsPageRouteKey
                // Exact iTunes storefront identity, matching MB and Discogs
                // canonical DetailPage routes (including while loading).
                com.music.aria.ui.screens.appleDetailVisibleOnTab(
                    selectedTab, TAB_SEARCH, appleShelfReturnTab,
                ) && appleNativeRouteKey != null -> appleNativeRouteKey
                amsAlbumChartRoute != null -> amsAlbumChartRoute
                rediscoveryRecordingId != null -> "rediscovery:" + rediscoveryRecordingId
                showCanonicalMyRatings -> "my_ratings"
                unifiedLibraryCategory != null -> "unified_library"
                // The Dialog-owned creator overlays the preserved parent
                // playlist page instead of replacing it with a blank host.
                playlistRoute != null -> playlistRoute
                else -> "$TAB_KEY$selectedTab"
            }
        val latestPublicPlaylistPageRoute = androidx.compose.runtime.rememberUpdatedState(pageRouteKey)
        com.music.aria.ui.CatalogPublicationObservation(
            active = pageRouteKey == "$TAB_KEY$TAB_HOME",
            provider = canonicalHomeEditorialSelection.admittedProvider,
            surface = com.music.aria.ui.CatalogEditorialSurface.HOME,
            scope = null,
            state = canonicalHomeState,
            expanded = catalogExpandedShelf != null,
            loadingMore = when (canonicalHomeEditorialSelection.admittedProvider) {
                catalogMb -> canonicalHomePaging.loading
                catalogDiscogs -> discogsHomePaging.loading
                catalogAms -> amsHomePaging?.loading == true
                else -> false
            },
        )
        com.music.aria.ui.CatalogPublicationObservation(
            active = pageRouteKey == "$TAB_KEY$TAB_EXPLORE" && activeCanonicalGenre != null,
            provider = canonicalGenreDisplay.editorialProvider,
            surface = com.music.aria.ui.CatalogEditorialSurface.GENRE,
            scope = activeCanonicalGenre?.tag,
            state = canonicalGenreState,
            expanded = catalogExpandedShelf != null,
            loadingMore = genrePagingIsLoading,
        )
        // AnimatedContent is the route authority. Remembered Library
        // and Playlist navigation states cannot both draw controls.
        // iTunes and Discogs share the same native catalog top-bar owner as
        // MusicBrainz. The source changes identity/data, not screen chrome.
        val toolbarOwner = if (pageRouteKey.startsWith("apple_music_web:"))
            NativeTopBarRouteOwner.CATALOG_DETAIL
        else nativeTopBarRouteOwner(pageRouteKey, visualDetail?.browseId)
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                // Show the destination on the first frame, already nearly
                // opaque. The previous root page must never ghost behind it;
                // chrome/player remain outside this composited content host.
                AnimatedContent(
                    targetState = pageRouteKey,
                    // Settling fades keep alpha >= 0.985 and retire old slots
                    // immediately. This avoids blank frames when a destination
                    // is cold, and previously visible rows bleeding through.
                    transitionSpec = {
                        val libraryTabKey = "$TAB_KEY$TAB_LIBRARY"
                        val libraryShowAllSwap =
                            (initialState == "library_show_all" && targetState == libraryTabKey) ||
                                (targetState == "library_show_all" && initialState == libraryTabKey)
                        when {
                            // Search and playlist creation must never have
                            // both the old and new page visible in one frame.
                            // This takes precedence over the normal tab fade
                            // and the isolated pushed-page arrival.
                            com.music.aria.ui.components.mainPageMustReplaceImmediately(
                                initialState, targetState, TAB_KEY, "$TAB_KEY$TAB_SEARCH",
                            ) -> com.music.aria.ui.components.immediatePageContentTransform()
                            libraryShowAllSwap ->
                                com.music.aria.ui.components.rootTabContentTransform(reducedMotion = true)
                            com.music.aria.ui.components.mainPageRequiresImmediateExit(
                                initialState, targetState, TAB_KEY,
                            ) -> com.music.aria.ui.components.isolatedPageContentTransform(
                                reducedMotion = reducePlayerMotion,
                            )
                            else -> com.music.aria.ui.components.rootTabContentTransform(
                                reducedMotion = reducePlayerMotion,
                            )
                        }
                    },
                    modifier = Modifier
                        .hazeSource(hazeState)
                        .then(
                            if (glassActive) {
                                Modifier
                                    // Not under "reduce dynamic blur": nothing
                                    // samples the layer then, and recording a
                                    // whole page into one for no reader is the
                                    // cost that setting exists to remove.
                                    .then(
                                        if (glassSamplesBackdrop) {
                                            Modifier.layerBackdrop(appBackdrop)
                                        } else {
                                            Modifier
                                        },
                                    )
                            } else {
                                Modifier
                            },
                        ),
                    label = "content",
                ) { key ->
                    // A retired slot may still be composed while AnimatedContent
                    // completes its bookkeeping. Never render its rows, even
                    // for root peers or a cold destination whose Room snapshot
                    // has not arrived. Each visible frame belongs to ONE route.
                    if (!com.music.aria.ui.components.shouldDrawCurrentPageSlot(
                            slotRoute = key, activeRoute = pageRouteKey,
                        )) return@AnimatedContent

                    // Every branch below reads `key` rather than the state that
                    // produced it. The two are the same thing only for the page
                    // being entered: the one on its way out is still composed,
                    // and asking it what is selected *now* has it redraw itself
                    // as its own replacement — which then fades out from under
                    // the identical copy fading in behind it.
                    val live = detailStack.lastOrNull()?.takeIf {
                        it.browseId == key && key != "settings" && key != "account_scrobbling" &&
                            key != "discord" && key != "replay" && key != "history" &&
                            key != "library_show_all"
                    }
                    // Held for the same reason, one step further on: a popped
                    // page is off the stack before it has finished animating
                    // out, so `live` goes null under it and it would spend its
                    // exit drawing whatever is underneath instead of itself.
                    // Per slot, since each is remembered against its own key.
                    val held = remember(key) { mutableStateOf(live) }
                    if (live != null) held.value = live
                    val page = held.value
                    // This state belongs to this AnimatedContent slot, not to
                    // whichever detail happens to be at the top of the stack
                    // while the slot is fading out.
                    val pageDetailListState = remember(key) {
                        detailListStates.getOrPut(key) { LazyListState() }
                    }
                    if (key == "canonical_playlist_library") {
                        LaunchedEffect(key) {
                            com.music.aria.diagnostics.Diagnostics.event(
                                category = com.music.aria.diagnostics.DiagnosticCategory.UI,
                                name = "canonical_playlist_library_entered",
                            )
                        }
                        com.music.aria.ui.screens.UnifiedPlaylistLibraryShelf(
                            normalPlaylists = localPlaylistItems,
                            hazeState = hazeState,
                            onNewSmartPlaylist = {
                                com.music.aria.diagnostics.Diagnostics.event(
                                    category = com.music.aria.diagnostics.DiagnosticCategory.UI,
                                    name = "playlist_create_requested",
                                    metadata = mapOf("origin" to "playlist_library"),
                                )
                                startNormalPlaylistSongPicker = false
                                editingSmartPlaylistId = null
                                editingNormalPlaylistId = null
                                showSmartPlaylistBuilder = true
                            },
                            onOpenSmartPlaylist = { id ->
                                startNormalPlaylistSongPicker = false
                                editingSmartPlaylistId = id
                                editingNormalPlaylistId = null
                                showSmartPlaylistBuilder = true
                            },
                            onOpenCanonicalNormalPlaylist = { id ->
                                startNormalPlaylistSongPicker = false
                                editingNormalPlaylistId = id
                                editingSmartPlaylistId = null
                                showSmartPlaylistBuilder = true
                            },
                            onOpenCanonicalAlbum = { canonicalAlbumRoute, albumTitle, albumArtist ->
                                openedCanonicalPlaylist = null
                                showPlaylistLibrary = false
                                // Shelf lookup only searches already-open MusicBrainz lists and
                                // silently fails for a saved playlist. The canonical detail
                                // route also builds a typed row from this verified MBID.
                                viewModel.openDetail(
                                    browseId = canonicalAlbumRoute,
                                    title = albumTitle,
                                    subtitle = albumArtist,
                                    type = BrowseType.ALBUM,
                                )
                            },
                            onAddSongsToCanonicalNormalPlaylist = { id ->
                                startNormalPlaylistSongPicker = true
                                editingNormalPlaylistId = id
                                editingSmartPlaylistId = null
                                showSmartPlaylistBuilder = true
                            },
                            onLegacyPlay = { id, songs, index ->
                                if (songs.isNotEmpty()) {
                                    val browseId = id.removePrefix("local:")
                                    val title = com.music.aria.data.spotify.LocalPlaylistStore
                                        .getPlaylist(browseId)?.title ?: "Playlist"
                                    playFrom(
                                        songs,
                                        index.coerceIn(songs.indices),
                                        QueueSource(title, PlaybackSourceType.BROWSE, browseId),
                                    )
                                }
                            },
                            onLegacyShuffle = { id, songs ->
                                if (songs.isNotEmpty()) {
                                    val browseId = id.removePrefix("local:")
                                    val title = com.music.aria.data.spotify.LocalPlaylistStore
                                        .getPlaylist(browseId)?.title ?: "Playlist"
                                    QueueShuffle.enableForNextQueue()
                                    playFrom(
                                        songs,
                                        songs.indices.random(),
                                        QueueSource(title, PlaybackSourceType.BROWSE, browseId),
                                    )
                                }
                            },
                            onLegacyQueue = addSongsToQueue,
                            onLegacyNext = playSongsNext,
                            onLegacySongMenu = openSongMenu,
                            onLegacySongSwipe = onSongSwipe,
                            onSmartAction = { id, intent ->
                                executeSmartCollection(
                                    SmartCollectionActionSource.SavedV2Definition(id), intent,
                                )
                            },
                            onCanonicalNormalAction = { id, intent ->
                                executeSmartCollection(
                                    SmartCollectionActionSource.SavedStaticPlaylist(id), intent,
                                )
                            },
                            onSmartShuffle = { id ->
                                executeSmartCollection(
                                    SmartCollectionActionSource.SavedV2Definition(id, shuffle = true),
                                    com.music.aria.playback.CanonicalCollectionIntent.PLAY_NOW,
                                )
                            },
                            onCanonicalNormalShuffle = { id ->
                                executeSmartCollection(
                                    SmartCollectionActionSource.SavedStaticPlaylist(id, shuffle = true),
                                    com.music.aria.playback.CanonicalCollectionIntent.PLAY_NOW,
                                )
                            },
                            onSmartTrackAction = { id, recordingId, intent, includeFollowing ->
                                executeSmartCollection(
                                    SmartCollectionActionSource.SavedV2PlaylistFromTrack(
                                        id, recordingId, includeFollowing,
                                    ),
                                    intent,
                                )
                            },
                            onCanonicalNormalTrackAction = {
                                id, recordingId, intent, includeFollowing ->
                                executeSmartCollection(
                                    SmartCollectionActionSource.SavedStaticPlaylistFromTrack(
                                        id, recordingId, includeFollowing,
                                    ),
                                    intent,
                                )
                            },
                            contentPadding = listPadding,
                            query = playlistLibraryQuery,
                            searching = playlistLibrarySearching,
                            onSearchingChange = { playlistLibrarySearching = it },
                            onQueryChange = { playlistLibraryQuery = it },
                            sort = playlistLibrarySort,
                            filter = playlistLibraryFilter,
                            onResetFilters = {
                                playlistLibraryQuery = ""
                                playlistLibraryFilter =
                                    com.music.aria.ui.screens.PlaylistLibraryTypeFilter.ALL
                            },
                            selectedCard = openedCanonicalPlaylist,
                            onSelectedCardChange = { openedCanonicalPlaylist = it },
                            pinnedPlaylistRequest = pinnedPlaylistRequest,
                            onPinnedPlaylistRequestConsumed = { pinnedPlaylistRequest = null },
                            listState = playlistLibraryListState,
                            detailListState = playlistDetailListState,
                            detailSearching = playlistDetailSearching,
                            onDetailSearchingChange = { playlistDetailSearching = it },
                            detailQuery = playlistDetailQuery,
                            onDetailQueryChange = { playlistDetailQuery = it },
                            onDetailRowsReady = { playlistDetailRows = it },
                            detailSort = playlistDetailSort,
                            onPlaylistCountChange = { playlistLibraryCount = it },
                            // Never match title, legacy videoId or source alone.
                            currentCanonicalRecordingId =
                                com.music.aria.ui.player.CanonicalPlaybackArtworkIdentity
                                    .fromSong(player.song)?.recordingId,
                            isPlaying = player.isPlaying,
                        )
                    } else if (key == "unified_library") {
                        com.music.aria.ui.screens.CanonicalRemoteLibraryScreen(
                            providerKey = "library:unified",
                            hazeState = hazeState,
                            heldMenuBottomChromeClearance = if (player.song != null) 154.dp else 96.dp,
                            title = when (unifiedLibraryCategory) {
                                com.music.aria.data.listening.CanonicalSmartFilterContext.ALBUMS ->
                                    "Álbuns"
                                com.music.aria.data.listening.CanonicalSmartFilterContext.ARTISTS ->
                                    "Artistas"
                                else -> "Músicas"
                            },
                            unified = true,
                            selectedSourceKey = unifiedControls.sourceKey,
                            selectionBarBottomPadding = listPadding.calculateBottomPadding(),
                            selectedStarsFilter = unifiedControls.stars,
                            unifiedSort = unifiedControls.sort,
                            unifiedViewType = unifiedControls.viewType,
                            albumSort = unifiedAlbumUi.songSort,
                            albumMenuToken = unifiedAlbumUi.optionsToken,
                            albumPlaylistToken = unifiedAlbumUi.playlistToken,
                            artistMenuToken = unifiedAlbumUi.artistOptionsToken,
                            onAlbumRatingTargetChanged = { unifiedAlbumRatingSelection = it },
                            initialPinnedSelection = pinnedLibraryRequest,
                            artistOpenRequestToken = unifiedLibraryArtistOpenToken,
                            onSourceKeysChanged = unifiedControls::updateAvailableSources,
                            onOpenCatalogAlbum = { route, albumTitle, albumArtist ->
                                viewModel.openDetail(
                                    browseId = route,
                                    title = albumTitle,
                                    subtitle = albumArtist,
                                    type = BrowseType.ALBUM,
                                )
                            },
                            onOpenSourceOwnedArtist = { artistId, artistName, sourceKey ->
                                // The credit was verified against this exact provider's
                                // MediaAssets: Local does not jump to Navidrome or Apple.
                                viewModel.clearDetail()
                                openedPublicPlaylist = null
                                selectedTab = TAB_LIBRARY
                                unifiedControls.sourceKey = sourceKey
                                unifiedControls.stars = null
                                pinnedLibraryRequest =
                                    com.music.aria.ui.screens.CanonicalLibraryPin(
                                        com.music.aria.ui.screens.CanonicalLibrarySelection(
                                            com.music.aria.ui.screens.CanonicalLibraryEntityType.ARTIST,
                                            artistId,
                                        ),
                                        artistName,
                                        "",
                                    )
                                unifiedLibrarySearching = false
                                unifiedLibraryBackToken = 0
                                unifiedLibraryArtistOpenToken++
                                unifiedLibraryNestedAlbumOpen = false
                                unifiedAlbumRatingSelection = null
                                unifiedLibraryCategory =
                                    com.music.aria.data.listening.CanonicalSmartFilterContext.ARTISTS
                            },
                            onOpenNativeAlbum = { releaseId, albumTitle, albumArtist ->
                                // Source-backed albums already have verified
                                // Release → Recording → MediaAsset membership.
                                // Do not send local/Navidrome tracks through a
                                // MusicBrainz online ReleaseGroup lookup.
                                pinnedLibraryRequest =
                                    com.music.aria.ui.screens.CanonicalLibraryPin(
                                        com.music.aria.ui.screens.CanonicalLibrarySelection(
                                            com.music.aria.ui.screens.CanonicalLibraryEntityType.ALBUM,
                                            releaseId,
                                        ),
                                        albumTitle,
                                        albumArtist,
                                    )
                                unifiedLibrarySearching = false
                                unifiedLibraryBackToken = 0
                                unifiedLibraryCategory =
                                    com.music.aria.data.listening.CanonicalSmartFilterContext.ALBUMS
                            },
                            searchVisible = unifiedLibrarySearching,
                            detailBackToken = unifiedLibraryBackToken,
                            onDetailChanged = { unifiedLibraryDetailOpen = it },
                            onNestedAlbumChanged = { unifiedLibraryNestedAlbumOpen = it },
                            onDetailOverflowVisibilityChange = { unifiedDetailMenuActiveType = it },
                            detailOverflowAnchor = unifiedDetailOverflowAnchor,
                            onOpenSettings = {
                                unifiedDetailMenuActiveType = null
                                showSettings = true
                            },
                            initialContext = unifiedLibraryCategory
                                ?: com.music.aria.data.listening.CanonicalSmartFilterContext.SONGS,
                            onClose = {
                                pinnedLibraryRequest = null
                                unifiedLibraryCategory = null
                            },
                        )
                    } else if (key == "my_ratings") {
                        CanonicalMyRatingsScreen(onBack = { showCanonicalMyRatings = false })
                    } else if (key.startsWith("public_playlist:")) {
                        com.music.aria.ui.screens.CanonicalPublicPlaylistRoute(
                            routeKey = key,
                            selected = openedPublicPlaylist,
                            state = canonicalPublicPlaylistDetail,
                            listState = pageDetailListState,
                            contentPadding = listPadding,
                            onBack = { openedPublicPlaylist = null },
                            onRetry = viewModel::loadCanonicalPublicPlaylistDetail,
                            onRecordingPlay = { track ->
                                executePublicPlaylistRecording(track, CanonicalCollectionIntent.PLAY_NOW)
                            },
                            onRecordingAction = ::executePublicPlaylistRecording,
                            onRecordingRowPlay = ::executePublicPlaylistRow,
                            onCollectionPlay = { _, shuffle ->
                                executePublicPlaylistCollection(CanonicalCollectionIntent.PLAY_NOW, shuffle)
                            },
                            searching = publicPlaylistSearching,
                            onSearchingChange = { publicPlaylistSearching = it },
                            query = publicPlaylistQuery,
                            onQueryChange = { publicPlaylistQuery = it },
                            sort = publicPlaylistSort,
                        )
                    } else if (key.startsWith("rediscovery:")) {
                        CanonicalRediscoveryRecordingDetailsScreen(
                            recordingId = key.removePrefix("rediscovery:"),
                            onBack = { rediscoveryRecordingId = null },
                        )
                    } else if (key.startsWith("community_recording:")) {
                        val row = communityMetadataRecording
                        if (row != null && key == "community_recording:" + row.musicBrainzId) {
                            CanonicalRediscoveryRecordingContent(
                                state = CanonicalRediscoveryRecordingState.MetadataOnly(
                                    recordingMbid = row.musicBrainzId,
                                    title = row.title,
                                    artistDisplay = row.subtitle.orEmpty(),
                                ),
                                onBack = { communityMetadataRecording = null },
                            )
                        }
                    } else if (key == "history") {
                        HistoryScreen(
                            state = historyState,
                            listState = historyListState,
                            currentSong = player.song,
                            isPlaying = player.isPlaying,
                            onSongClick = { songs, index ->
                                playFrom(songs, index, QueueSource(historyLabel, PlaybackSourceType.HISTORY))
                            },
                            onSongLongPress = openSongMenu,
                            onSongSwipe = onSongSwipe,
                            onRetry = viewModel::loadHistory,
                            contentPadding = listPadding,
                        )
                    } else if (key == "local_recent_additions") {
                        com.music.aria.ui.screens.CanonicalLocalRecentAdditions(
                            showAll = true,
                            contentPadding = listPadding,
                            searchVisible = recentSearching,
                            sort = recentControls.sort,
                            viewType = recentControls.viewType,
                            sourceKey = recentControls.sourceKey,
                            stars = recentControls.stars,
                            onPlayTrack = { recordingId ->
                                executeSmartCollection(
                                    SmartCollectionActionSource.RecentLocalTrack(recordingId),
                                    CanonicalCollectionIntent.PLAY_NOW,
                                )
                            },
                            onTrackAction = { recordingId, intent ->
                                executeSmartCollection(
                                    SmartCollectionActionSource.RecentLocalTrack(recordingId),
                                    intent,
                                )
                            },
                            onTrackHold = onRecentTrackHold,
                        )
                    } else if (key == amsAlbumChartRoute && amsAlbumChartTerritory != null) {
                        com.music.aria.ui.screens.AmsAlbumChartCollectionPage(
                            state=chartRuntime.albums[amsAlbumChartTerritory.code] ?: UiState.Loading,
                            gridState=amsChartGridState,contentPadding=listPadding,
                            onRetry={ viewModel.loadAppleCountryAlbumChart(amsAlbumChartTerritory.code,force=true,provider=chartProvider) },
                            onItemClick={ item ->
                                if (viewModel.amsCountryCharts.containsAlbum(amsAlbumChartTerritory.code,item)) {
                                    if (viewModel.openAppleMusicWebDetail(item)) appleShelfReturnTab=TAB_HOME
                                    else Toast.makeText(context,"Ative Discografia do Apple Music Web em Provedores.",Toast.LENGTH_SHORT).show()
                                }
                            },onItemLongPress=onBrowseLongPress,
                        )
                    } else if (key == "library_show_all") {
                        libraryShowAll?.let { shelf ->
                            LibraryGridPage(
                                shelf = shelf,
                                gridState = libraryShowAllGridState,
                                onItemClick = onLibraryItemClick,
                                onItemLongPress = onBrowseLongPress,
                                // Only the Playlists shelf can grow one — see
                                // [PlaylistShelf].
                                onNewPlaylist = if (shelf.title == LEGACY_PLAYLISTS_SHELF_TITLE) {
                                    { creatingPlaylist = true }
                                } else {
                                    null
                                },
                                contentPadding = listPadding,
                            )
                        }
                    } else if (key == "replay") {
                        ReplayScreen(
                            state = replay,
                            holder = account?.name.orEmpty(),
                            onPeriodChange = setReplayPeriod,
                            onOpenStory = { replayStory = it },
                            // A track tapped on a chart is one the user already
                            // knows they like, so it starts a station off itself
                            // rather than queueing the chart it was on — the
                            // same reading [playRadio] makes of a search hit.
                            onPlaySong = { song ->
                                playRadio(song, QueueSource(replayLabel, PlaybackSourceType.REPLAY))
                            },
                            onOpenArtist = { id, name ->
                                showReplay = false
                                openByName(id, name, null, BrowseType.ARTIST)
                            },
                            onOpenAlbum = { id, title, artist, art ->
                                showReplay = false
                                openByName(id, title, artist, BrowseType.ALBUM, art)
                            },
                            onShare = {
                                replaySharePage = null
                                showReplayShare = true
                            },
                            contentPadding = listPadding,
                            listState = replayListState,
                            landingPage = replayLandingPage,
                        )
                    } else if (key == "spotify") {
                        SpotifyLibraryScreen(
                            onOpenPlaylist = { playlist ->
                                viewModel.openDetail(
                                    browseId = SPOTIFY_PAGE_PREFIX + playlist.id,
                                    title = playlist.name,
                                    subtitle = playlist.owner ?: context.getString(R.string.spotify),
                                    thumbnailUrl = playlist.imageUrl,
                                    type = BrowseType.PLAYLIST,
                                )
                            },
                            onOpenLogin = { showSpotifyLogin = true },
                            onOpenTokenSetup = { showSpotifyCanvasAuth = true },
                            contentPadding = listPadding,
                        )
                    } else if (key == "discord") {
                        DiscordScreen(
                            song = player.song,
                            positionMs = player.position.positionMs,
                            durationMs = player.durationMs,
                            onOpenLogin = { showDiscordLogin = true },
                            onOpenDialog = { discordDialog = it },
                            contentPadding = listPadding,
                        )
                    } else if (key == "account_scrobbling") {
                        AccountAndScrobblingScreen(
                            onOpenListenBrainzLogin = { showListenBrainzLogin = true },
                            onOpenDiscord = { showDiscord = true },
                            onOpenSpotify = { showSpotify = true },
                            contentPadding = listPadding,
                        )
                    } else if (key == "sources") {
                        MusicExperienceScreen(
                            initial=musicPanel, onSettings=openMusicSetting,
                            contentPadding = listPadding,
                            onEditSource = { editingSource = it },
                            onEditWebDav = { showWebDavEditor = true },
                            onEditSmb = { showSmbEditor = true },
                            onConfirmJioSaavn = { confirmJioSaavn = true },
                            onBack = {
                                showSources = false
                                if (settingsSubScreen == "sources") settingsSubScreen = null
                            },
                        )
                    } else if (key == "listen_together") {
                        ListenTogetherScreen(
                            inviteCode = activeJamInviteCode,
                            inviteServer = activeJamInviteServer,
                            onInviteHandled = {
                                activeJamInviteCode = null
                                activeJamInviteServer = null
                            },

                            contentPadding = listPadding,
                            onEditServer = { editingPartyServer = true },
                        )
                    } else if (key == "equalizer") {
                        EqualizerScreen(contentPadding = listPadding)
                    } else if (key == "settings") {
                        SettingsScreen(
                            windowWidth = windowWidth,
                            selectedSection = settingsSection,
                            onSelectSection = {
                                if(it==null) finishMusicSetting()
                                else if(it==SettingsSection.SOURCES){
                                    musicPanel=MusicPanel.ROOT
                                    settingsSubScreen="sources"
                                    showSources=true
                                } else settingsSection=it
                            },
                            onAccountScrobbling = {
                                settingsSubScreen = "account_scrobbling"
                                showAccountScrobbling = true
                            },
                            onEqualizer = {
                                settingsSubScreen = "equalizer"
                                showEqualizer = true
                            },
                            onOpenReplay = {
                                settingsSubScreen = "replay"
                                replayLandingPage = ReplayStoryPage.INTRO
                                showReplay = true
                            },
                            onOpenDiagnostics = { settingsSubScreen = "diagnostics" },
                            onLyricsSources = { showLyricsSources = true },
                            onTranslationLanguage = { showTranslationLanguage = true },
                            onSources = {
                                musicPanel=MusicPanel.ROOT
                                settingsSubScreen = "sources"
                                showSources = true
                            },
                            onSoulseek = { settingsSubScreen = "soulseek" },
                            onListenTogether = {
                                settingsSubScreen = "listen_together"
                                showListenTogether = true
                            },
                            onSpotifyCanvasAuth = { showSpotifyCanvasAuth = true },
                            onAppLanguage = { showAppLanguage = true },
                            onEditSignatureApi = { editingSignatureApi = true },
                            contentPadding = listPadding,
                        )
                    } else if(key.startsWith("aria-authorial:")){
                        authorialDetail?.takeIf{"aria-authorial:"+it.playlist.id==key}?.let { handle ->
                            fun authorialCurrent()=handle.current()&&authorialOpened?.second===handle&&
                                selectedTab==authorialOpened?.first&&viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed()&&
                                !showSettings&&!CastController.state.value.casting&&!ListenTogether.state.value.inParty
                            com.music.aria.ui.screens.AriaAuthorialPlaylistHost(handle,pageDetailListState,listPadding,
                                onCollection={ selection->
                                    if(authorialCurrent()&&selection.rows.all(handle::contains)){
                                        val references=selection.rows.map{row->
                                            com.music.aria.ui.screens.CatalogLibraryTrackReference(
                                                "musicbrainz",row.musicBrainzId,row.recordingTitle?:row.title,row.subtitle.orEmpty(),row.durationMs)
                                        }
                                        val generation=++playRequestGeneration
                                        executeCatalogLibraryCollection(references,selection.selectedIndex,selection.shuffle,
                                            {generation==playRequestGeneration&&authorialCurrent()&&selection.rows.all(handle::contains)}){
                                            if(authorialCurrent()){
                                                val selected=selection.selectedIndex?.let{selection.rows.getOrNull(it)}
                                                if(selected!=null&&handle.contains(selected))communityMetadataRecording=selected
                                                else Toast.makeText(context,"Nenhuma faixa da playlist está disponível na biblioteca.",Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                },onTrackHold={row->
                                    val origin=LongPressOrigin.consume()
                                    if(origin!=null&&authorialCurrent()&&handle.contains(row)){
                                        heldCatalogSearchOrigin=origin
                                        heldCatalogSearchRow=row
                                        heldCatalogTrackAction={intent->
                                            if(authorialCurrent()&&handle.contains(row)){
                                                val generation=++playRequestGeneration
                                                executeCatalogLibraryTrack(
                                                    com.music.aria.ui.screens.CatalogLibraryTrackReference(
                                                        "musicbrainz",row.musicBrainzId,row.recordingTitle?:row.title,
                                                        row.subtitle.orEmpty(),row.durationMs),
                                                    intent,
                                                    {generation==playRequestGeneration&&authorialCurrent()&&handle.contains(row)},
                                                    { Toast.makeText(context,"Faixa indisponível na biblioteca.",Toast.LENGTH_SHORT).show() },
                                                )
                                            }
                                        }
                                    }
                                },onStation={
                                    if(authorialCurrent()){
                                        val generation=++playRequestGeneration
                                        executeAriaStation(com.music.aria.ui.AriaStationRequest.Playlist(handle),
                                            {generation==playRequestGeneration&&authorialCurrent()}){
                                            if(authorialCurrent())Toast.makeText(context,"Nenhuma faixa da estação está disponível na biblioteca.",Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },onMembershipUnavailable={
                                    if(authorialCurrent())Toast.makeText(context,"Não foi possível carregar a playlist completa.",Toast.LENGTH_SHORT).show()
                                })
                        }
                    } else if(key.startsWith("aria-native-detail:")){
                        ariaContribution.detail?.takeIf{"aria-native-detail:"+it.key==key}?.let{
                            com.music.aria.ui.screens.AriaContributionDetailHost(
                                it,viewModel.ariaContributionUi,pageDetailListState,listPadding,
                                detailActiveShelf,{detailActiveShelf=it},
                            )
                        }
                    } else if (key.startsWith("itunes:") || key.startsWith("apple_music_web:") ||
                        key.startsWith("discogs:artist:") ||
                        key.startsWith("discogs:release:")
                    ) {
                        // Sole native provider detail compositor, extracted
                        // from AriaApp bytecode for Android/TV/Wear.
                        // Neither Apple nor Discogs creates a parallel screen.
                        CanonicalProviderDetailHost(
                            routeKey = key,
                            appleSharedVisual = appleSharedVisual,
                            appleArtistDetail = appleArtistDetail,
                            appleAlbumDetail = appleAlbumDetail,
                            appleReadAllowed = if (key.startsWith("apple_music_web:"))
                                nativeProviderState.amsReadAllowed else appleReadAllowed,
                            discogsNativeVisual = discogsNativeVisual,
                            discogsDetail = discogsDetail,
                            discogsReadAllowed = discogsReadAllowed,
                            discogsRoute = discogsRoute,
                            listState = pageDetailListState,
                            contentPadding = listPadding,
                            activeShelf = detailActiveShelf,
                            onActiveShelfChange = { detailActiveShelf = it },
                            searching = detailSearching,
                            onSearchingChange = { detailSearching = it },
                            songSort = songSort,
                            viewModel = viewModel,
                            currentSong = player.song,
                            isPlaying = player.isPlaying,
                            detailMotionVisible = !showNowPlaying,
                            onPlayMetadataSongs = { songs,index ->
                                if (!CastController.state.value.casting && !ListenTogether.state.value.inParty)
                                    playFrom(songs,index,QueueSource(appleSharedVisual?.page?.title.orEmpty(),PlaybackSourceType.BROWSE,key))
                            },
                            onShuffleMetadataSongs = { songs ->
                                if (songs.isNotEmpty() && !CastController.state.value.casting && !ListenTogether.state.value.inParty) {
                                    QueueShuffle.enableForNextQueue()
                                    playFrom(songs,songs.indices.random(),QueueSource(appleSharedVisual?.page?.title.orEmpty(),PlaybackSourceType.BROWSE,key))
                                }
                            },
                            onCatalogLibraryCollection = { route, tracks, selectedIndex, shuffle, fallback ->
                                val entryAtTap = viewModel.appleMusicWebDetailNavigation.stack.value.lastOrNull()
                                val tabAtTap = selectedTab
                                val isDiscogs = route.startsWith("discogs:release:")
                                val isItunes = route.startsWith("itunes:")
                                val releaseId = route.removePrefix("discogs:release:")
                                    .takeIf { isDiscogs && it.matches(Regex("[1-9][0-9]{0,11}")) }
                                val admitted = {
                                    val common = selectedTab == tabAtTap && !showSettings &&
                                        !CastController.state.value.casting && !ListenTogether.state.value.inParty
                                    common && when {
                                        isDiscogs -> {
                                            val owner = ProviderRuntime.gateOrNull()
                                            val ticket = owner?.open(
                                                com.music.aria.data.providers.ProviderCapability.EDITORIAL_DISCOGRAPHY,
                                                com.music.aria.data.providers.BuiltInProviderKeys.DISCOGS,
                                            )
                                            val live = (viewModel.discogsNativeCatalog.detail.value
                                                as? UiState.Success)?.data
                                            owner != null && ticket != null && owner.accept(ticket) &&
                                                viewModel.discogsNativeCatalog.browseId.value == route &&
                                                live?.page?.browseId == route && live.tracks == tracks
                                        }
                                        isItunes -> viewModel.isCurrentItunesAlbumTracks(route, tracks) ||
                                            viewModel.isCurrentItunesArtistTracks(route, tracks)
                                        else -> {
                                            val live = viewModel.appleMusicWebDetailNavigation.stack.value.lastOrNull()
                                            live != null && live.route.browseId == route && live.lease.isCurrent() &&
                                                live.lease === entryAtTap?.lease &&
                                                live.visible()?.let { page ->
                                                    tracks.all { native ->
                                                        page.metadataTracks.any { it == native } ||
                                                            page.artistTracks.any { source ->
                                                                com.music.aria.ui.screens.appleArtistTrackPlaybackEvidenceMatches(
                                                                    source, native,
                                                                )
                                                            }
                                                    }
                                                } == true
                                        }
                                    }
                                }
                                if (admitted()) {
                                    val parent = com.music.aria.ui.AppleMusicWebNativeRoute.parse(route)
                                    val itunesParent = com.music.aria.ui.AppleCatalogBrowseRoute.parse(route)
                                    val references = tracks.mapNotNull { track ->
                                        val valid = when {
                                            isDiscogs -> releaseId != null &&
                                                track.key.startsWith("discogs:track:$releaseId:") &&
                                                track.key.removePrefix("discogs:track:$releaseId:")
                                                    .matches(Regex("[0-9]{1,3}")) &&
                                                !track.credit.isNullOrBlank() &&
                                                track.durationMs?.let { it > 0 } == true
                                            isItunes -> {
                                                val native = com.music.aria.ui.AppleCatalogBrowseRoute.parse(track.key)
                                                native?.kind == com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK &&
                                                    native.storefront == itunesParent?.storefront
                                            }
                                            else -> com.music.aria.playback.AmsPreviewRoute.fromScopedId(track.key)
                                                ?.let { it.storefront == parent?.storefront } == true
                                        }
                                        if (!valid) null else com.music.aria.ui.screens.CatalogLibraryTrackReference(
                                            when {
                                                isDiscogs -> "discogs"
                                                isItunes -> "itunes"
                                                else -> "apple_music_web"
                                            }, track.key, track.title, track.credit.orEmpty(),
                                            track.durationMs, track.recordingIsrc, track.albumTitle, track.trackNumber,
                                        )
                                    }
                                    if (references.size == tracks.size && references.isNotEmpty()) {
                                        val generation = ++playRequestGeneration
                                        if (!isDiscogs && !isItunes && entryAtTap != null) {
                                            val live = entryAtTap.visible()
                                            val previews = live?.let { detail ->
                                                com.music.aria.ui.screens.amsDetailPreviewSongs(detail.page, tracks).values.map {
                                                    it.copy(playbackSource = detail.page.title,
                                                        playbackSourceType = PlaybackSourceType.BROWSE, playbackSourceId = route)
                                                }
                                            }.orEmpty()
                                            executeAmsCatalogCollection(references, CanonicalCollectionIntent.PLAY_NOW,
                                                selectedIndex, shuffle, previews, live?.sourceDeclaredTrackCount,
                                                { generation == playRequestGeneration && admitted() }) {
                                                if (previews.isEmpty() || (selectedIndex != null &&
                                                        previews.none { it.videoId == tracks.getOrNull(selectedIndex)?.key })) fallback()
                                                else Toast.makeText(context, "Não foi possível preparar a reprodução.",
                                                    Toast.LENGTH_SHORT).show()
                                            }
                                        } else executeCatalogLibraryCollection(references, selectedIndex, shuffle,
                                            { generation == playRequestGeneration && admitted() }, fallback)
                                    } else fallback()
                                }
                            },
                            onMetadataTrackHold = { track -> amsShelfHeld.holdTrack(track, amsHoldScope) },
                            onSectionItemLongPress = { item ->
                                val selected = item.browseId
                                if (selected?.startsWith("itunes:") == true ||
                                    selected?.startsWith("discogs:") == true) {
                                    providerShelfHeld.hold(item)
                                } else onBrowseLongPress(item)
                            },
                        )
                    } else if (page != null) {
                        // Local Music, Downloads and the other device folders are
                        // this same release page: the header any playlist has, then
                        // Songs / Artists / Albums under it. An album or artist
                        // picked there opens as a page of its own — see LocalGroups.
                        val folder = if (page.browseId.isDeviceFolder()) {
                            val isDownloads = page.browseId == "local:downloads"
                            val folderSongs = (page.songs as? UiState.Success)?.data.orEmpty()
                            // Only the Downloads folder has releases behind it: Local
                            // Music is files this app never asked for, so there is
                            // nothing on record about how they were grouped. Keyed on
                            // the record as well as the list, so downloading an album
                            // while its folder is open adds the folder rather than
                            // waiting for the page to be reopened.
                            val downloadCollections = remember(folderSongs, savedCollections, isDownloads) {
                                if (isDownloads) Downloads.collectionsAmong(folderSongs) else emptyList()
                            }
                            val folderState = localFolderStates.getOrPut(page.browseId) { LocalFolderState() }
                            LocalFolder(
                                state = folderState,
                                sort = folderSortOf(page.browseId),
                                viewType = folderState.viewTypeFor(
                                    folderState.tab, folderViewTypeOf(page.browseId),
                                ),
                                collections = downloadCollections,
                                selectable = isDownloads,
                                onOpenGroup = viewModel::openLocalGroup,
                                onGroupLongPress = { group ->
                                    openBrowseMenu(
                                        BrowseTarget(
                                            browseId = group.browseId,
                                            title = group.title,
                                            subtitle = group.subtitle,
                                            thumbnailUrl = group.thumbnailUrl,
                                            type = group.type,
                                            songs = group.songs,
                                            downloadId = group.downloadId,
                                        ),
                                    )
                                },
                                onDelete = if (isDownloads) {
                                    { selected ->
                                        scope.launch {
                                            selected.forEach { song -> Downloads.delete(context, song.videoId) }
                                        }
                                    }
                                } else {
                                    null
                                },
                                onUpload = if (isDownloads &&
                                    com.music.aria.data.webdav.WebDavConfig.isConfigured(webdavUrl)
                                ) {
                                    { selected -> uploadToWebDav(selected) }
                                } else {
                                    null
                                },
                            )
                        } else {
                            null
                        }
                        // An album page's rows carry no album name of their own — the
                        // release is billed once, in the header the rows hang under — so
                        // the page title is stamped on as they leave for the download
                        // queue or the track menu. Without it every track saved from an
                        // album arrives in the Downloads folder with nothing to group it
                        // under, and its Albums tab stays empty however much is in it.
                        val withAlbum: (Song) -> Song = { song ->
                            if (page.type == BrowseType.ALBUM) {
                                song.copy(albumName = song.albumName ?: page.title)
                            } else {
                                song
                            }
                        }
                        // The visible list can be one render behind the page
                        // while fill-in is completing. For a local release
                        // handoff, cancel that fill and use the newest complete
                        // page snapshot; Cast deliberately keeps the old full
                        // queue path.
                        fun playDetailSongs(songs: List<Song>, index: Int) {
                            // Do not cancel a page's fill-in merely because a
                            // listener tapped while the host owns playback.
                            if (ListenTogether.state.value.controlsLocked) {
                                refusedByHost()
                                return
                            }
                            val source = QueueSource(
                                page.title,
                                PlaybackSourceType.BROWSE,
                                page.browseId,
                            )
                            val selected = songs.getOrNull(index)
                            val pageSongKeys =
                                (page.songs as? UiState.Success)?.data.orEmpty().mapTo(HashSet()) { it.contextEntryKey() }
                            val useBounded =
                                (page.type == BrowseType.ALBUM || page.type == BrowseType.PLAYLIST) &&
                                    selected?.contextEntryKey()?.let(pageSongKeys::contains) == true &&
                                    !CastController.state.value.casting
                            val latestPage = if (useBounded) {
                                viewModel.takePlaybackContext(page.browseId)
                            } else {
                                null
                            }
                            val latestSongs = latestPage
                                ?.let { (it.songs as? UiState.Success)?.data.orEmpty() }
                                ?.map(withAlbum)
                                ?.takeIf { it.isNotEmpty() }
                            val queue = latestSongs ?: songs.map(withAlbum)
                            if (queue.isEmpty()) return
                            val queueIndex = selected?.let { tapped ->
                                queue.indexOfFirst { it.contextEntryKey() == tapped.contextEntryKey() }
                            }?.takeIf { it >= 0 } ?: index
                            playFrom(
                                queue,
                                queueIndex.coerceIn(queue.indices),
                                source,
                                boundedContext = useBounded,
                                continuationToken = latestPage?.continuation ?: page.continuation,
                            )
                        }
                        val publicArtistMbid = page.browseId.takeIf {
                            it.startsWith("catalog:ARTIST:")
                        }?.removePrefix("catalog:ARTIST:")
                        // Navigating through a nested album must not clear a
                        // still-fresh artist chart or trigger an extra public
                        // fetch when returning to that same artist.
                        val artistPublicTop = com.music.aria.ui.rememberArtistPublicTop(
                            viewModel, publicArtistMbid,
                        )
                        val artistFeaturedRelease = rememberCanonicalPublicArtistFeaturedRelease(
                            viewModel, publicArtistMbid,
                        )
                        val canonicalDetailState = viewModel.canonicalDetail.collectAsStateWithLifecycle().value
                        val canonicalTracksForPage = com.music.aria.ui.canonicalNativeDetailTracksForPage(
                            page.browseId, artistPublicTop, canonicalDetailState,
                        )
                        val staticEntity = com.music.aria.ui.screens.rememberAriaStaticEntityUi(page.browseId,page.browseId==detail?.browseId,pageDetailListState,detailActiveShelf,canonicalTracksForPage.isNotEmpty(),detailSearching)
                        val tabAtCanonicalPlayback = selectedTab
                        fun canonicalPlaybackIsCurrent(route: String, generation: Int): Boolean =
                            generation == playRequestGeneration && selectedTab == tabAtCanonicalPlayback &&
                                viewModel.detailStack.value.lastOrNull()?.browseId == route &&
                                viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed() &&
                                !showSettings && !CastController.state.value.casting &&
                                !ListenTogether.state.value.inParty
                        fun executeCanonicalRecording(row: com.music.aria.ui.screens.CanonicalCatalogSearchRow,
                            intent: CanonicalCollectionIntent) {
                            val routeAtTap = page.browseId
                            if (!row.musicBrainzId.matches(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"))) return
                            val generation = ++playRequestGeneration
                            executeCatalogLibraryTrack(
                                com.music.aria.ui.screens.CatalogLibraryTrackReference(
                                    "musicbrainz", row.musicBrainzId, row.recordingTitle ?: row.title,
                                    row.subtitle.orEmpty(), row.durationMs,
                                ),
                                intent,
                                { canonicalPlaybackIsCurrent(routeAtTap, generation) },
                                {
                                    android.widget.Toast.makeText(
                                        context, "Faixa indisponível na biblioteca.",
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                },
                            )
                        }
                        fun playCanonicalRecording(row: com.music.aria.ui.screens.CanonicalCatalogSearchRow) =
                            executeCanonicalRecording(row, CanonicalCollectionIntent.PLAY_NOW)
                        fun playCanonicalCollection(
                            rows: List<com.music.aria.ui.screens.CanonicalCatalogSearchRow>,
                            selectedIndex: Int?,
                            shuffle: Boolean,
                        ) {
                            val routeAtTap = page.browseId
                            val references = rows.mapNotNull { row ->
                                row.musicBrainzId.takeIf {
                                    it.matches(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"))
                                }?.let { mbid ->
                                    com.music.aria.ui.screens.CatalogLibraryTrackReference(
                                        "musicbrainz", mbid, row.recordingTitle ?: row.title, row.subtitle.orEmpty(), row.durationMs,
                                        albumTitle = page.title.takeIf { page.type == BrowseType.ALBUM },
                                    )
                                }
                            }
                            if (references.isEmpty() || (selectedIndex != null && references.size != rows.size)) {
                                android.widget.Toast.makeText(context,
                                    "Nenhuma faixa identificada para reprodução.", android.widget.Toast.LENGTH_SHORT).show()
                                return
                            }
                            val generation = ++playRequestGeneration
                            executeCatalogLibraryCollection(
                                references, selectedIndex, shuffle,
                                { canonicalPlaybackIsCurrent(routeAtTap, generation) },
                                {
                                    android.widget.Toast.makeText(context,
                                        "Nenhuma faixa do álbum está disponível na biblioteca.",
                                        android.widget.Toast.LENGTH_SHORT).show()
                                },
                            )
                        }
                        DetailScreen(
                            page = artistAuthorial.augment(staticEntity.augment(page),musicDisabled),
                            appleGroupCardPromotions =
                                if (page.browseId.startsWith("catalog:ARTIST:"))
                                    canonicalGroupCardApplePromotions else emptyMap(),
                            currentSong = player.song,
                            isPlaying = player.isPlaying,
                            listState = pageDetailListState,
                            activeShelf = detailActiveShelf,
                            onActiveShelfChange = { detailActiveShelf = it },
                            // Album/playlist playback hands the page snapshot to
                            // the service, which then owns continuation loading.
                            onSongClick = ::playDetailSongs,
                            onSongLongPress = { openSongMenu(withAlbum(it)) },
                            onSongSwipe = { onSongSwipe(withAlbum(it)) },
                            onShuffle = { songs ->
                                if (songs.isNotEmpty()) {
                                    // Shuffle goes on first so the queue is built shuffled
                                    // as it is set — the random pick here only decides
                                    // which track leads it.
                                    QueueShuffle.enableForNextQueue()
                                    playDetailSongs(songs, songs.indices.random())
                                }
                            },
                            onSectionItemClick = { item ->
                                item.browseId?.let { id ->
                                    if(id.startsWith(com.music.aria.ui.ARIA_STATION_PREFIX)){
                                        artistAuthorial.openStation(item)?.let{request->
                                            val generation=++playRequestGeneration
                                            executeAriaStation(request,{generation==playRequestGeneration&&artistAuthorial.current()&&
                                                viewModel.detailStack.value.lastOrNull()?.browseId==page.browseId&&
                                                !showSettings&&!CastController.state.value.casting&&!ListenTogether.state.value.inParty&&
                                                viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed()}){
                                                Toast.makeText(context,"Nenhuma faixa da estação está disponível na biblioteca.",Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    } else if(id.startsWith(com.music.aria.ui.ARIA_AUTHORIAL_PLAYLIST_PREFIX)){
                                        artistAuthorial.open(item)?.takeIf{it.current()}?.let{handle->
                                            detailActiveShelf=null;authorialOpened=selectedTab to handle
                                        }
                                    } else if (id.startsWith("catalog:")) {
                                        val indexRelease=staticEntity.selectedRelease(id)
                                        if(indexRelease!=null)viewModel.openCanonicalNativeDetail(indexRelease)
                                        else viewModel.openCanonicalNativeShelfItem(id)
                                    } else {
                                        viewModel.openDetail(
                                            browseId = id,
                                            title = item.title,
                                            subtitle = item.subtitle,
                                            thumbnailUrl = item.thumbnailUrl,
                                            type = BrowseType.ALBUM,
                                        )
                                    }
                                }
                            },
                            onSectionItemLongPress = onBrowseLongPress,
                            // Only the page on its way in answers to the bar's
                            // search button; one fading out keeps its list whole.
                            searching = detailSearching && page.browseId == detail?.browseId,
                            onSearchingChange = { detailSearching = it },
                            onArtistClick = { id, name ->
                                viewModel.openDetail(id, name, "Artist", null, BrowseType.ARTIST)
                            },
                            onAddSuggested = { song -> viewModel.addSuggestedSong(page.browseId, song) },
                            // Saving is an account action, so it isn't offered to a
                            // guest at all — same as the like and add-to-playlist rows
                            // in the track menu.
                            onToggleLibrary = if (signedIn) {
                                { viewModel.toggleLibrary(page.browseId) }
                            } else {
                                null
                            },
                            // Same rule for the artist page's subscribe circle:
                            // a channel subscription is the account's, so a
                            // guest is never shown the button.
                            onToggleSubscription = if (signedIn) {
                                { viewModel.toggleSubscription(page.browseId) }
                            } else {
                                null
                            },
                            releaseLibrary = releaseLibrary,
                            onLoadReleaseLibrary = viewModel::loadReleaseLibrary,
                            onToggleReleaseLibrary = if (signedIn) {
                                viewModel::toggleReleaseLibrary
                            } else {
                                null
                            },
                            songSort = songSort,
                            folder = folder,
                            canonicalTracks = canonicalTracksForPage,
                            onArtistReleaseLoadMore = when{
                                artistAuthorial.canContinue(detailActiveShelf)&&!artistAuthorial.loading->({artistAuthorial.next(detailActiveShelf)})
                                staticEntity.canContinueShelf(detailActiveShelf,page)&&!staticEntity.loading("artist_release_groups")->({staticEntity.nextReleaseShelf(detailActiveShelf,page)})
                                else->null
                            },
                            artistShelfCanContinue = { shelf -> artistAuthorial.canContinue(shelf)||staticEntity.canContinueShelf(shelf,page) },
                            footerContent = { palette ->
                                ariaStaticEntityFooter(staticEntity,canonicalTracksForPage.isNotEmpty(),palette,
                                    onOpen = { row -> if(row.kind==CanonicalSearchKind.RECORDING)playCanonicalRecording(row) else viewModel.openCanonicalNativeDetail(row) },
                                    onHold = { row ->
                                        val origin=LongPressOrigin.consume()
                                        if(origin!=null){heldCatalogSearchOrigin=origin;heldCatalogSearchRow=row;heldCatalogTrackAction=if(row.kind==CanonicalSearchKind.RECORDING)({intent->executeCanonicalRecording(row,intent)})else null}
                                    })
                            },
                            onCanonicalTrackPlay = ::playCanonicalRecording,
                            onCanonicalCollectionPlay = ::playCanonicalCollection,
                            onCanonicalTrackHold = { recording ->
                                val origin = LongPressOrigin.consume()
                                if (origin != null) {
                                    heldCatalogSearchOrigin = origin
                                    heldCatalogSearchRow = recording
                                    heldCatalogTrackAction = { intent -> executeCanonicalRecording(recording, intent) }
                                }
                            },
                            canonicalPublicTopTracks = if (publicArtistMbid != null &&
                                artistPublicTop.artistMbid?.equals(publicArtistMbid, ignoreCase = true) == true
                            ) artistPublicTop.rows else emptyList(),
                            canonicalPublicTopSampled = artistPublicTop.sampled,
                            onCanonicalPublicTopOpen = ::playCanonicalRecording,
                            canonicalFeaturedRelease = artistFeaturedRelease,
                            onCanonicalFeaturedReleaseOpen = { release ->
                                viewModel.openCanonicalNativeDetail(release)
                            },
                            onCanonicalArtistEntityHold = { row ->
                                val origin = LongPressOrigin.consume()
                                if (origin != null) {
                                    heldPublicPlaylistSearchRow = null
                                    heldPublicPlaylistSearchOrigin = null
                                    heldCatalogSearchOrigin = origin
                                    heldCatalogSearchRow = row
                                    heldCatalogTrackAction = if (row.kind == CanonicalSearchKind.RECORDING &&
                                        artistPublicTop.rows.any { it == row })
                                        ({ intent -> executeCanonicalRecording(row, intent) }) else null
                                }
                            },
                            onCanonicalArtistPlaylistHold = { mbid, title, creator, _ ->
                                val origin = LongPressOrigin.consume()
                                if (origin != null) {
                                    heldCatalogSearchRow = null
                                    heldCatalogSearchOrigin = null
                                    heldPublicPlaylistSearchOrigin = origin
                                    heldPublicPlaylistSearchRow = CanonicalPublicPlaylistSearchRow(
                                        mbid = mbid, title = title, creator = creator,
                                        artworkUri = null,
                                    )
                                }
                            },
                            onCanonicalArtistPlaylistOpen = { mbid, title, creator, description ->
                                val playlist = com.music.aria.data.catalog.metadata
                                    .ListenBrainzPublicPlaylist(mbid, title, creator, description)
                                openedPublicPlaylist = playlist
                                viewModel.loadCanonicalPublicPlaylistDetail(playlist)
                            },
                            contentPadding = listPadding,
                        )
                    } else if (com.music.aria.ui.components.isKnownRootTabSlot(
                            key, TAB_KEY, tabs.size,
                        )) {
                        rootTabStates.SaveableStateProvider(key) {
                        when (key.removePrefix(TAB_KEY).toIntOrNull()) {
                        // Home keeps its native feed. Explore's root reuses the
                        // existing native category grid, never Home shelves.
                        TAB_HOME -> com.music.aria.ui.screens.AppleCountryHomeRoute(
                            chartAuthorized = chartAuthorized,
                            navigation = chartNavigation,
                            charts = chartRuntime.songs,
                            albumCharts = chartRuntime.albums,
                            onAlbumRetry = { country ->
                                viewModel.loadAppleCountryAlbumChart(country, force = true,provider=chartProvider)
                            },
                            onRetry = { country ->
                                viewModel.loadAppleCountryChart(country, force = true,provider=chartProvider)
                            },
                            contentPadding = listPadding,
                            onSongClick = { row ->
                                val providerAtTap = chartProvider
                                val active = chartNavigation.active
                                val reference = providerAtTap?.let {
                                    com.music.aria.ui.appleChartCatalogTrackReference(row, it)
                                }
                                fun admitted(): Boolean {
                                    val sourceCurrent = when (providerAtTap) {
                                        com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB ->
                                            viewModel.amsCountryCharts.containsSong(row.country, row)
                                        com.music.aria.data.providers.BuiltInProviderKeys.ITUNES ->
                                            (viewModel.appleCountryCharts.value[row.country] as? UiState.Success)
                                                ?.data?.let { chart ->
                                                    chart.territory.code == row.country && row in chart.songs
                                                } == true
                                        else -> false
                                    }
                                    return providerAtTap != null && selectedTab == TAB_HOME &&
                                        chartNavigation.active?.code == row.country &&
                                        !chartNavigation.albumActive &&
                                        com.music.aria.ui.preferredAppleChartProvider(ProviderRuntime.gateOrNull()) == providerAtTap &&
                                        sourceCurrent && !showSettings &&
                                        !CastController.state.value.casting && !ListenTogether.state.value.inParty
                                }
                                if (providerAtTap != null && active != null && reference != null && admitted()) {
                                    val sourceId = com.music.aria.ui.canonicalAppleChartRoute(
                                        providerAtTap, row.country, false,
                                    )
                                    val sourceLabel = "Top 100 · ${active.displayName}"
                                    val preview = if (providerAtTap ==
                                        com.music.aria.data.providers.BuiltInProviderKeys.APPLE_MUSIC_WEB &&
                                        com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull())
                                    ) com.music.aria.ui.amsCountryChartPreview(row)?.takeIf { it.isAudioPreview }
                                        ?.copy(playbackSource = sourceLabel, playbackSourceType = PlaybackSourceType.HOME,
                                            playbackSourceId = sourceId)
                                    else null
                                    val generation = ++playRequestGeneration
                                    val fallback: () -> Unit = {
                                        if (generation == playRequestGeneration && admitted()) {
                                            if (preview != null &&
                                                com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull())
                                            ) playFrom(listOf(preview), 0,
                                                QueueSource(sourceLabel, PlaybackSourceType.HOME, sourceId))
                                            else runCatching {
                                                context.startActivity(android.content.Intent(
                                                    android.content.Intent.ACTION_VIEW,
                                                    android.net.Uri.parse(row.officialUrl),
                                                ))
                                            }
                                        }
                                    }
                                    executeCatalogLibraryTrack(reference, CanonicalCollectionIntent.PLAY_NOW,
                                        { generation == playRequestGeneration && admitted() }, fallback)
                                }
                            },
                        ) { HomeScreen(
                            state = canonicalHomeState,
                            amsArtwork = com.music.aria.ui.rememberAmsSupplementalShelfArtwork(
                                viewModel.appleMusicWebNativeCatalog, pageRouteKey == "$TAB_KEY$TAB_HOME", canonicalHomeState, "home"),
                            catalogArtwork = com.music.aria.ui.rememberCatalogShelfArtwork(
                                active = pageRouteKey == "$TAB_KEY$TAB_HOME",
                            ),
                            expandedShelf = catalogExpandedShelf,
                            onExpandedShelfChange = { catalogExpandedShelf = it },
                            editorialArtwork = com.music.aria.ui.rememberDiscogsEditorialArtwork(
                                viewModel.discogsNativeCatalog,
                                active = pageRouteKey == "$TAB_KEY$TAB_HOME" &&
                                    canonicalHomeEditorialSelection.admittedProvider == catalogDiscogs,
                                surfaceKey = "home", state = canonicalHomeState,
                            ),
                            listState = homeListState,
                            onItemClick = { item, heading ->
                                onCanonicalShelfClick(
                                    item, heading, canonicalEditorialPlaybackSource(explore = false), null,
                                )
                            },
                            onShelfItemClick = { item, shelf ->
                                onCanonicalShelfClick(
                                    item, shelf.title, canonicalEditorialPlaybackSource(explore = false), shelf.catalogRole,
                                )
                            },
                            onRetry = {
                                viewModel.loadCanonicalDiscoveryCatalog()
                                com.music.aria.ui.CanonicalHomeEditorialDispatch.preferred(
                                    viewModel, catalogEditorialOrder, force = true,
                                )
                            },
                            refreshing = MainViewModel.Feed.HOME in refreshing,
                            onRefresh = {
                                viewModel.refresh(MainViewModel.Feed.HOME)
                                com.music.aria.ui.CanonicalHomeEditorialDispatch.preferred(
                                    viewModel, catalogEditorialOrder, force = true,
                                )
                            },
                            pullState = homePull,
                            contentPadding = listPadding,
                            title = stringResource(R.string.home),
                            onItemLongPress = onShelfLongPress,
                            onShelfItemLongPress = homeHold@{ item,shelf ->
                                if(shelf.catalogRole in setOf(com.music.aria.data.model.CatalogShelfRole.HOME_HISTORY,homeFocusRole,homeLiveRole)){
                                    val role=requireNotNull(shelf.catalogRole)
                                    val row=if(role==com.music.aria.data.model.CatalogShelfRole.HOME_HISTORY)homeHistory.row(item)else homeFocus.row(role,item)
                                    if(selectedTab==TAB_HOME&&row!=null&&(latestCatalogHome.value as? UiState.Success)?.data.orEmpty().any{it.catalogRole==role&&item in it.items}){
                                        heldPublicPlaylistSearchRow=null;heldPublicPlaylistSearchOrigin=null
                                        heldCatalogSearchOrigin=LongPressOrigin.consume();heldCatalogSearchRow=row;heldCatalogTrackAction=null
                                    }else LongPressOrigin.consume()?.releaseLift()
                                    return@homeHold
                                }
                                onShelfLongPress(item)
                            },
                            signedIn = true,
                            editorialAttribution = if (
                                canonicalHomeEditorialSelection.admittedProvider ==
                                    com.music.aria.data.providers.BuiltInProviderKeys.DISCOGS
                            ) "Dados fornecidos pelo Discogs · Abrir fonte" to
                                "https://www.discogs.com/" else null,
                            leadHero = true,
                            loadingMore = homeHistory.loading || homeFocus.loading || homePeriods.loading || when (canonicalHomeEditorialSelection.admittedProvider) {
                                catalogMb -> canonicalHomePaging.loading
                                catalogDiscogs -> discogsHomePaging.loading
                                catalogAms -> amsHomePaging?.loading == true
                                else -> false
                            },
                            onAdditionalGenrePage = if (
                                homeHasMoreVerified
                            ) ({ loadNextVerifiedHomePage() }) else null,
                            modulePagingRoles = canonicalHomeEditorialSelection.homeModulePagingRoles(
                                catalogAms,amsHomePaging?.homeModuleRoles.orEmpty())+
                                (if(homeHistory.hasMore(homeHistoryBase))setOf(com.music.aria.data.model.CatalogShelfRole.HOME_HISTORY)else emptySet())+
                                (if(homeFocus.hasMore(homeFocusRole,homeBaseWithChart))setOf(homeFocusRole)else emptySet())+
                                (if(homeFocus.hasMore(homeLiveRole,homeBaseWithChart+listOfNotNull(homeFocusShelf)))setOf(homeLiveRole)else emptySet())+
                                 (if(homeFocus.hasMore(homeAuthorialRole,emptyList()))setOf(homeAuthorialRole)else emptySet())+
                                (if(homeFocus.hasMoreStations())setOf(com.music.aria.data.model.CatalogShelfRole.HOME_STATIONS)else emptySet())+
                                (if(ariaYtmEditorial.homeHasMore())setOf(com.music.aria.data.model.CatalogShelfRole.HOME_RELEASES)else emptySet())+
                                (if(homePeriods.hasMore(homeYearsRole))setOf(homeYearsRole)else emptySet())+
                                (if(homePeriods.hasMore(homeDecadesRole))setOf(homeDecadesRole)else emptySet())+
                                (if((brAlbumSource?.shelf?.items?.size?:0)>homeChartCount)setOf(homeChartRole)else emptySet()),
                            onModuleRowEnd = { role ->
                                if (pageRouteKey == "$TAB_KEY$TAB_HOME" && selectedTab == TAB_HOME && detail == null) {
                                    if(role==com.music.aria.data.model.CatalogShelfRole.HOME_HISTORY)
                                        homeHistory.loadNext(homeHistoryBase)
                                    else if(role==homeFocusRole)homeFocus.loadNext(role,homeBaseWithChart)
                                    else if(role==homeLiveRole)homeFocus.loadNext(role,homeBaseWithChart+listOfNotNull(homeFocusShelf))
                                     else if(role==homeAuthorialRole)homeFocus.loadNext(role,emptyList())
                                    else if(role==homeYearsRole||role==homeDecadesRole)homePeriods.next(role)
                                    else if(role==homeChartRole&&chartProvider==catalogAms)
                                        homeChartCount=(homeChartCount+20).coerceAtMost(brAlbumSource?.shelf?.items?.size?:homeChartCount)
                                    else if(role==com.music.aria.data.model.CatalogShelfRole.HOME_RELEASES){
                                        if(ariaYtmEditorial.homeHasMore())ariaYtmEditorial.homeNext()
                                        if(canonicalHomeEditorialSelection.ownsHomeModule(catalogAms,role))
                                            viewModel.appleMusicWebEditorialUi.loadHomeModuleNext(role)
                                    }
                                    else if(role==com.music.aria.data.model.CatalogShelfRole.HOME_STATIONS){
                                        if(homeFocus.hasMoreStations())homeFocus.nextStations()
                                        if(canonicalHomeEditorialSelection.ownsHomeModule(catalogAms,role))
                                            viewModel.appleMusicWebEditorialUi.loadHomeModuleNext(role)
                                    }
                                    else if(canonicalHomeEditorialSelection.ownsHomeModule(catalogAms,role))
                                        viewModel.appleMusicWebEditorialUi.loadHomeModuleNext(role)
                                }
                            },
                            currentSong = player.song,
                            isPlaying = player.isPlaying,
                            // Keep live playhead state inside HomeScreen, not AriaApp.
                            continuePosition = player.position,
                            continueDurationMs = player.durationMs,
                            onContinue = if (!partyState.inParty) ({ expectedId: String ->
                                // The card may have become stale while a new queue arrived.
                                // Never resume an unrelated player or override a party host.
                                if (!player.isPlaying && expectedId.isNotBlank() &&
                                    controller?.currentMediaItem?.mediaId == expectedId
                                ) togglePlayPause()
                            }) else null,
                        ) }
                        TAB_EXPLORE -> com.music.aria.ui.components.ExploreCategoryContentTransition(
                            category = activeCanonicalGenre,
                            reduceMotion = reducePlayerMotion,
                        ) { visibleGenre ->
                            if (visibleGenre == null) {
                            ExploreScreen(
                                state = UiState.Success(
                                    emptyList<com.music.aria.data.model.MoodGenreSection>(),
                                ),
                                listState = exploreListState,
                                onCategoryClick = {},
                                onRetry = {},
                                refreshing = MainViewModel.Feed.EXPLORE in refreshing,
                                onRefresh = { viewModel.refresh(MainViewModel.Feed.EXPLORE);pagedGenre.retry() },
                                pullState = explorePull,
                                contentPadding = listPadding,
                                canonicalGenres = (if(pagedGenre.globalReady)listOf(com.music.aria.ui.ariaGlobalCatalogCard)else emptyList())+com.music.aria.ui
                                    .canonicalExploreGenreShelf(
                                        canonicalGenresHeading, appleExploreGenreCovers, discoveredGenres,
                                    ).items,
                                onCanonicalGenreClick = click@{ item ->
                                    if(item.browseId==com.music.aria.ui.ARIA_GLOBAL_CATALOG_TILE){genreNavigation.open(com.music.aria.ui.ariaGlobalCatalogGenre,false);return@click}
                                    onCanonicalShelfClick(
                                        item, canonicalGenresHeading,
                                        canonicalEditorialPlaybackSource(explore = true), null,
                                    )
                                },
                            )
                        } else HomeScreen(
                            state = canonicalGenreState,
                            amsArtwork = com.music.aria.ui.rememberAmsSupplementalShelfArtwork(
                                viewModel.appleMusicWebNativeCatalog, pageRouteKey == "$TAB_KEY$TAB_EXPLORE" &&
                                    activeCanonicalGenre?.tag == visibleGenre.tag && visibleGenre.tag!=com.music.aria.ui.ARIA_GLOBAL_CATALOG_TAG, canonicalGenreState, visibleGenre.tag),
                            catalogArtwork = com.music.aria.ui.rememberCatalogShelfArtwork(
                                active = pageRouteKey == "$TAB_KEY$TAB_EXPLORE" &&
                                    activeCanonicalGenre?.tag == visibleGenre.tag,
                            ),
                            expandedShelf = catalogExpandedShelf,
                            onExpandedShelfChange = { catalogExpandedShelf = it },
                            editorialArtwork = com.music.aria.ui.rememberDiscogsEditorialArtwork(
                                viewModel.discogsNativeCatalog,
                                active = pageRouteKey == "$TAB_KEY$TAB_EXPLORE" &&
                                    genreDiscogsOwnsReleases &&
                                    activeCanonicalGenre?.tag == visibleGenre.tag,
                                surfaceKey = "genre:${visibleGenre.tag}", state = canonicalGenreState,
                            ),
                            listState = genreListState,
                            onItemClick = { item, heading ->
                                onCanonicalShelfClick(
                                    item, heading, canonicalEditorialPlaybackSource(explore = true), null,
                                )
                            },
                            onShelfItemClick = pagedTap@{ item, shelf ->
                                if(item.browseId.orEmpty().startsWith(com.music.aria.ui.ARIA_AUTHORIAL_PLAYLIST_PREFIX)){
                                    onCanonicalShelfClick(item,shelf.title,canonicalEditorialPlaybackSource(explore=true),shelf.catalogRole)
                                    return@pagedTap
                                }
                                if (shelf.moreBrowseId.orEmpty().startsWith(com.music.aria.ui.ARIA_PAGED_MODULE_PREFIX)) {
                                    val nativeIndex = pagedGenre.native(item, visibleGenre.tag)
                                    if (nativeIndex != null && selectedTab==TAB_EXPLORE && latestCatalogGenreTag.value==visibleGenre.tag) {
                                        val artist=nativeIndex.artist;val release=nativeIndex.release
                                        detailActiveShelf=null
                                        when{artist!=null->viewModel.discogsNativeCatalog.openArtist(artist)
                                            release!=null->viewModel.discogsNativeCatalog.openReleaseFromSearch(release)
                                            else->Toast.makeText(context,"Título catalogado, sem edição de referência.",Toast.LENGTH_SHORT).show()}
                                        return@pagedTap
                                    }
                                    if(item.browseId.orEmpty().startsWith(com.music.aria.ui.ARIA_NATIVE_GENRE_PREFIX)) return@pagedTap
                                    val row = pagedGenre.row(item, visibleGenre.tag)
                                    if (row != null) {
                                        val tag = visibleGenre.tag
                                        fun admitted() = selectedTab == TAB_EXPLORE && latestCatalogGenreTag.value == tag &&
                                            pagedGenre.contains(row, tag) && viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed()
                                        if (row.kind == CanonicalSearchKind.RECORDING) {
                                            if(pagedGenre.isVideo(item,tag)||!tryMusicBrainzShelfPlayback(row, ::admitted)) communityMetadataRecording = row
                                        } else viewModel.openCanonicalNativeDetail(row)
                                        return@pagedTap
                                    }
                                }
                                val originalShelf=com.music.aria.ui.ariaGenreOriginalShelf((canonicalGenreSourceDisplay.state as? UiState.Success)?.data.orEmpty(),shelf,item)
                                if(shelf.moreBrowseId.orEmpty().startsWith("aria-paged:group:")&&originalShelf==null)return@pagedTap
                                val sourceRole=originalShelf?.catalogRole?:shelf.catalogRole
                                if (!com.music.aria.ui.isGenreCommunityRole(sourceRole) ||
                                    (selectedTab == TAB_EXPLORE &&
                                        com.music.aria.ui.genreCommunityCardActionAllowed(
                                            visibleGenre.tag, activeGenrePagingTag,
                                            (canonicalGenreSourceDisplay.state as? UiState.Success)?.data.orEmpty(), item,
                                        ))) {
                                    onCanonicalShelfClick(
                                        item, shelf.title, canonicalEditorialPlaybackSource(explore = true), sourceRole,
                                    )
                                }
                            },
                            onRetry = { if(visibleGenre.tag==com.music.aria.ui.ARIA_GLOBAL_CATALOG_TAG)pagedGenre.retry() else refreshCanonicalGenreEditorial(visibleGenre.tag, true) },
                            loadingMore = genrePagingIsLoading &&
                                activeCanonicalGenre?.tag == visibleGenre.tag,
                            refreshing = MainViewModel.Feed.EXPLORE in refreshing,
                            onRefresh = { if(visibleGenre.tag==com.music.aria.ui.ARIA_GLOBAL_CATALOG_TAG)pagedGenre.retry() else refreshCanonicalGenreEditorial(visibleGenre.tag, true) },
                            pullState = explorePull,
                            contentPadding = listPadding,
                            title = visibleGenre.title,
                            shelfIdentityScope = visibleGenre.tag,
                            // The global floating Back sits above this in-list
                            // heading. Do not apply Home's upward title lift.
                            reserveFloatingBackSpace = true,
                            onItemLongPress = onShelfLongPress,
                            onShelfItemLongPress = pagedHold@{ item, shelf ->
                                if(item.browseId.orEmpty().startsWith(com.music.aria.ui.ARIA_NATIVE_GENRE_PREFIX)||pagedGenre.isVideo(item,visibleGenre.tag)) {
                                    LongPressOrigin.consume()?.releaseLift()
                                    return@pagedHold
                                }
                                if (shelf.moreBrowseId.orEmpty().startsWith(com.music.aria.ui.ARIA_PAGED_MODULE_PREFIX)) {
                                    val row = pagedGenre.row(item, visibleGenre.tag)
                                    if (row != null) {
                                        val tag = visibleGenre.tag
                                        heldPublicPlaylistSearchRow = null
                                        heldPublicPlaylistSearchOrigin = null
                                        heldCatalogSearchOrigin = LongPressOrigin.consume()
                                        heldCatalogSearchRow = row
                                        heldCatalogTrackAction = if (row.kind == CanonicalSearchKind.RECORDING &&
                                            viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed()) ({ intent ->
                                            if (pagedGenre.contains(row, tag) && selectedTab == TAB_EXPLORE && latestCatalogGenreTag.value == tag) {
                                                val generation = ++playRequestGeneration
                                                executeCatalogLibraryTrack(
                                                    com.music.aria.ui.screens.CatalogLibraryTrackReference(
                                                        "musicbrainz", row.musicBrainzId, row.title, row.subtitle.orEmpty(), row.durationMs,
                                                    ),
                                                    intent,
                                                    { generation == playRequestGeneration && selectedTab == TAB_EXPLORE &&
                                                        latestCatalogGenreTag.value == tag && pagedGenre.contains(row, tag) &&
                                                        viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed() },
                                                    { communityMetadataRecording = row },
                                                )
                                            }
                                        }) else null
                                        return@pagedHold
                                    }
                                }
                                val originalShelf=com.music.aria.ui.ariaGenreOriginalShelf((canonicalGenreSourceDisplay.state as? UiState.Success)?.data.orEmpty(),shelf,item)
                                if(shelf.moreBrowseId.orEmpty().startsWith("aria-paged:group:")&&originalShelf==null){LongPressOrigin.consume()?.releaseLift();return@pagedHold}
                                val sourceRole=originalShelf?.catalogRole?:shelf.catalogRole
                                if (com.music.aria.ui.isGenreCommunityRole(sourceRole)) {
                                    // A stale community card cannot fall through to a regular media menu.
                                    if (selectedTab == TAB_EXPLORE &&
                                        com.music.aria.ui.genreCommunityCardActionAllowed(
                                            visibleGenre.tag, activeGenrePagingTag,
                                            (canonicalGenreSourceDisplay.state as? UiState.Success)?.data.orEmpty(), item,
                                        )) {
                                        val tag = visibleGenre.tag
                                        val label = discoveryGenreLabel
                                        val proof = when {
                                            genreAmsOwnsReleases && label != null &&
                                                item.browseId?.startsWith("apple_music_web:") == true ->
                                                viewModel.currentAmsCommunityProof(tag, label, item, amsGenrePopularity.community)
                                            genreAppleOwnsReleases && label != null &&
                                                item.browseId?.startsWith("itunes:") == true ->
                                                viewModel.currentLastFmItunesGenreTrack(tag, label, item, nativeGenrePopularity.community)
                                            genreDiscogsOwnsReleases && label != null &&
                                                item.browseId?.startsWith(com.music.aria.ui.DISCOGS_GENRE_RECORDING_ROUTE_PREFIX) == true ->
                                                viewModel.discogsNativeCatalog.currentCommunityGenreRecordingSelection(
                                                    tag, label, item, discogsGenrePopularity.community,
                                                )
                                            (genreMbOwnsReleases || genreAmsOwnsReleases && amsSignedIndexSupplement) &&
                                                item.browseId?.startsWith("catalog:RECORDING:") == true ->
                                                viewModel.currentMusicBrainzCommunityActionSelection(tag, item, musicBrainzIndexResolution,
                                                    signedOnly = genreAmsOwnsReleases)
                                            else -> null
                                        }
                                        if (proof == null) LongPressOrigin.consume()?.releaseLift()
                                        else if (item.browseId?.startsWith("apple_music_web:") == true)
                                            amsShelfHeld.hold(item, amsHoldScope, fromCommunity = true, communityProof = proof)
                                        else providerShelfHeld.hold(item, fromCommunity = true, genreRoute = tag, proof = proof)
                                    }
                                } else onShelfLongPress(item)
                            },
                            editorialAttribution = if (
                                (canonicalGenreState as? UiState.Success)?.data?.any { shelf ->
                                    shelf.items.any { item ->
                                        item.browseId.orEmpty().startsWith("discogs:")
                                    }
                                } == true
                            ) "Dados fornecidos pelo Discogs · Abrir fonte" to
                                "https://www.discogs.com/" else null,
                            categoryNavigationShelf =
                                com.music.aria.ui.canonicalExploreGenreRelationsShelf(visibleGenre, discoveredGenres, appleExploreGenreCovers),
                            // The global FrostedTopBar owns this back button.
                            // An in-list back overlays the global ⋯ on genre pages.
                            onBack = null,
                            signedIn = true,
                            leadHero = true,
                            // Native horizontal shelf paging complements the
                            // vertical scroll boundary without changing screens.
                            onAdditionalGenrePage = if (
                                genrePagingHasMore && activeCanonicalGenre?.tag == visibleGenre.tag
                            ) ({ loadNextVerifiedGenrePage(visibleGenre.tag) })
                            else null,
                            indexedPagingKeys = pagedGenre.pagingKeys(canonicalGenreSourceDisplay),
                            onIndexedPage = { marker ->
                                val needsNative=pagedGenre.nativePagingNeeded(marker,canonicalGenreSourceDisplay)
                                pagedGenre.loadNext(marker,canonicalGenreSourceDisplay)
                                if(needsNative&&selectedTab==TAB_EXPLORE&&genreAmsOwnsReleases&&activeGenrePagingTag==visibleGenre.tag){
                                    val roles=catalogRuntime.amsEditorial.paging[visibleGenre.tag]?.moduleRoles(visibleGenre.tag).orEmpty()
                                    com.music.aria.ui.ariaGenreNativeRoleForMarker((canonicalGenreSourceDisplay.state as? UiState.Success)?.data.orEmpty(),marker,roles)?.let{viewModel.appleMusicWebEditorialUi.loadGenreModuleNext(visibleGenre.tag,it)}
                                }
                            },
                            modulePagingRoles = if (genreAmsOwnsReleases &&
                                activeCanonicalGenre?.tag == visibleGenre.tag)
                                com.music.aria.ui.ariaGenreDisplayedPagingRoles((canonicalGenreSourceDisplay.state as? UiState.Success)?.data.orEmpty(),(canonicalGenreState as? UiState.Success)?.data.orEmpty(),catalogRuntime.amsEditorial.paging[visibleGenre.tag]?.moduleRoles(visibleGenre.tag).orEmpty()) else emptySet(),
                            onModuleRowEnd = { role ->
                                if (selectedTab == TAB_EXPLORE && genreAmsOwnsReleases &&
                                    activeCanonicalGenre?.tag == visibleGenre.tag)
                                    com.music.aria.ui.ariaGenreNativePagingRole((canonicalGenreSourceDisplay.state as? UiState.Success)?.data.orEmpty(),role,catalogRuntime.amsEditorial.paging[visibleGenre.tag]?.moduleRoles(visibleGenre.tag).orEmpty())?.let{pagedGenre.revealProviderNext(role);viewModel.appleMusicWebEditorialUi.loadGenreModuleNext(visibleGenre.tag,it)}
                            },
                            currentSong = player.song,
                            isPlaying = player.isPlaying,
                        )
                        }
                        TAB_SEARCH -> {
                          // Strict public search owns the committed request. The hidden legacy index presentation must not start a second remote lookup.
                          val staticSearch = com.music.aria.ui.rememberAriaStaticSearchPresentation(viewModel,query,filter,active=false)
                          val ownSearch=com.music.aria.ui.rememberAriaOwnCollectionSearch(query,filter,
                              selectedTab==TAB_SEARCH&&searchSource==SearchSource.CANONICAL&&contributionSearchCommitted,
                              discoveredGenres.map{com.music.aria.ui.AriaOwnSearchGenre(it.tag,it.title)},ariaContribution.artistProof,
                              artistProofCurrent={ariaContribution.artistProof?.let{proof->
                                  com.music.aria.ui.ariaOwnArtistIntent(query)?.let{viewModel.ariaContributionUi.exactVerifiedArtist(it)}==proof
                              }==true})
                          val searchText=query
                          val searchFilter=filter
                          val currentOwnSearch=androidx.compose.runtime.rememberUpdatedState(ownSearch)
                          val searchCurrent={
                              selectedTab==TAB_SEARCH && viewModel.searchSource.value==SearchSource.CANONICAL &&
                                  viewModel.searchCommitted.value && viewModel.query.value==searchText &&
                                  viewModel.filter.value==searchFilter
                          }
                          val verifiedSearch=com.music.aria.ui.rememberVerifiedSearchWithOwnCollections(
                              ariaContribution.supplement,ownSearch,query,filter,
                              onPlaylist={handle->if(searchCurrent()&&handle.current()){detailActiveShelf=null;authorialOpened=selectedTab to handle}},
                              onStation={request,key->
                                  if(searchCurrent()&&currentOwnSearch.value.contains(key)&&viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed()){
                                      val generation=++playRequestGeneration
                                      executeAriaStation(request,{generation==playRequestGeneration&&searchCurrent()&&
                                          currentOwnSearch.value.contains(key)&&!showSettings&&!CastController.state.value.casting&&
                                          !ListenTogether.state.value.inParty&&viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed()}){
                                          Toast.makeText(context,"Nenhuma faixa da estação está disponível na biblioteca.",Toast.LENGTH_SHORT).show()
                                      }
                                  }
                              })
                          SearchScreen(
                            query = query,
                            onQueryChange = viewModel::onQueryChange,
                            filter = filter,
                            currentSong = player.song,
                            isPlaying = player.isPlaying,
                            onFilterChange = viewModel::onFilterChange,
                            results = results,
                            loadingMore = searchLoadingMore,
                            onLoadMore = viewModel::loadMoreSearchResults,
                            listState = searchListState,
                            scrollResetTrigger = searchScrollReset,
                            focusRequested = searchFocusRequested,
                            onFocusHandled = { searchFocusRequested = false },
                            // Search hits are alternatives to each other, not a running
                            // order — play the one tapped and build a station from it.
                            onSongClick = { songs, index ->
                                songs.getOrNull(index)?.let { song ->
                                    viewModel.recordEntity(SearchHistoryEntity(
                                        id = song.videoId,
                                        title = song.title,
                                        subtitle = song.artist.ifEmpty { "" },
                                        artworkUrl = song.thumbnailUrl,
                                        entityType = EntityType.TRACK,
                                    ))
                                    playRadio(song, QueueSource(searchLabel, PlaybackSourceType.SEARCH))
                                }
                            },
                            onSongLongPress = openSongMenu,
                            onSongSwipe = onSongSwipe,
                            onTopResultPlay = { song ->
                                viewModel.recordEntity(SearchHistoryEntity(
                                    id = song.videoId,
                                    title = song.title,
                                    subtitle = song.artist.ifEmpty { "" },
                                    artworkUrl = song.thumbnailUrl,
                                    entityType = EntityType.TRACK,
                                ))
                                playRadio(song, QueueSource(searchLabel, PlaybackSourceType.SEARCH))
                            },
                            onTopResultPlaylist = { song ->
                                viewModel.recordEntity(SearchHistoryEntity(
                                    id = song.videoId,
                                    title = song.title,
                                    subtitle = song.artist.ifEmpty { "" },
                                    artworkUrl = song.thumbnailUrl,
                                    entityType = EntityType.TRACK,
                                ))
                                playlistTarget = song
                            },
                            onBrowseClick = { item ->
                                viewModel.recordEntity(SearchHistoryEntity(
                                    id = item.browseId ?: "",
                                    title = item.title,
                                    subtitle = item.subtitle.ifBlank { "" },
                                    artworkUrl = item.thumbnailUrl,
                                    entityType = when (item.type) {
                                        BrowseType.ALBUM -> EntityType.ALBUM
                                        BrowseType.ARTIST -> EntityType.ARTIST
                                        BrowseType.PLAYLIST -> EntityType.PLAYLIST
                                        else -> EntityType.TRACK
                                    },
                                ))
                                viewModel.openDetail(
                                    browseId = item.browseId,
                                    title = item.title,
                                    subtitle = item.subtitle,
                                    thumbnailUrl = item.thumbnailUrl,
                                    type = item.type,
                                )
                            },
                            onBrowseLongPress = { item ->
                                // A search row does say what it is, so its own type is
                                // better than what the browse id can be read to mean.
                                if (item.browseId.isNotBlank()) {
                                    openBrowseMenu(
                                        BrowseTarget(
                                            browseId = item.browseId,
                                            title = item.title,
                                            subtitle = item.subtitle,
                                            thumbnailUrl = item.thumbnailUrl,
                                            type = item.type,
                                            downloadId = downloadIdFor(item.browseId),
                                        ),
                                    )
                                }
                            },
                            history = searchHistory,
                            suggestions = searchSuggestions,
                            typeaheadResults = viewModel.typeaheadResults.collectAsStateWithLifecycle().value,
                            onSubmit = viewModel::submitSearch,
                            // Suggestions land in search history via searchFor → recordSearch.
                            // History items (onHistoryClick) navigate/play without re-logging.
                            onSuggestionClick = viewModel::searchFor,
                            onHistoryClick = { entity ->
                                // Tap a history entity: navigate to it or play it directly.
                                // Do NOT recordEntity here — tapping an existing history item
                                // must not update its timestamp and push it to the top.
                                if (entity.id.startsWith("q:")) {
                                    // A stored query is NOT a Song/videoId.
                                    // Re-run it in the active General namespace.
                                    viewModel.searchFor(entity.title)
                                } else when (entity.entityType) {
                                    EntityType.TRACK -> {
                                        // A historical video ID is an archival lookup, never
                                        // proof of audio. Only a real local URI or validated
                                        // canonical remote request can reach the player.
                                        when (val action =
                                            com.music.aria.ui.historicalTrackHistoryAction(entity.id)
                                        ) {
                                            is com.music.aria.ui.HistoricalTrackHistoryAction.Local -> {
                                                val song = Song(
                                                    videoId = action.uri,
                                                    title = entity.title,
                                                    artist = entity.subtitle,
                                                    thumbnailUrl = entity.artworkUrl,
                                                    localUri = action.uri,
                                                )
                                                playFrom(
                                                    listOf(song), 0,
                                                    QueueSource(entity.title, PlaybackSourceType.SEARCH),
                                                )
                                            }
                                            is com.music.aria.ui.HistoricalTrackHistoryAction.Remote -> {
                                                controller?.playCanonicalRemote(
                                                    request = action.request,
                                                    metadata = CanonicalRemotePlaybackMetadata(
                                                        title = entity.title,
                                                        artistDisplay = entity.subtitle,
                                                    ),
                                                )
                                            }
                                            com.music.aria.ui.HistoricalTrackHistoryAction.Search ->
                                                viewModel.searchFor(entity.title)
                                        }
                                    }
                                    EntityType.ALBUM, EntityType.ARTIST, EntityType.PLAYLIST -> {
                                        viewModel.openDetail(
                                            browseId = entity.id,
                                            title = entity.title,
                                            subtitle = entity.subtitle,
                                            thumbnailUrl = entity.artworkUrl,
                                        )
                                    }
                                }
                            },
                            onHistoryRemove = viewModel::removeSearch,
                            onHistoryClear = viewModel::clearSearchHistory,
                            onTypeaheadLongPress = openSongMenu,
                            contentPadding = listPadding,
                            topPadding = topBarContentPadding(),
                            // The field is in the top bar; see the bar's accessory.
                            showField = false,
                            // Users choose an origin, not a metadata provider.
                            // General routes to canonical search (or legacy
                            // YouTube if explicitly in legacy mode) and also
                            // includes indexed server assets and enabled addons.
                            searchCommitted = viewModel.searchCommitted.collectAsStateWithLifecycle().value,
                            appleResultTabs = true,
                            categorySearchResults =
                                com.music.aria.ui.canonicalExploreGenreSearchHits(query, discovered = discoveredGenres, covers = appleExploreGenreCovers),
                            onCategoryOpen = { item ->
                                com.music.aria.ui.canonicalExploreGenreForBrowseId(
                                    item.browseId, discoveredGenres,
                                )?.let { genreNavigation.open(it, fromSearch = true) }
                            },
                            sourceSwitcher = {
                                com.music.aria.ui.screens.AppleSearchOriginTabs(
                                    options = visibleSearchSources.map { it.label },
                                    selectedIndex = visibleSearchSources.indexOfFirst { tab ->
                                        when (searchSource) {
                                            SearchSource.CANONICAL, SearchSource.YOUTUBE ->
                                                tab.key == "catalog"
                                            SearchSource.LIBRARY -> tab.key == "local"
                                            SearchSource.ADDONS ->
                                                tab.key == selectedSearchProviderKey
                                        }
                                    }.coerceAtLeast(0),
                                    onSelect = { index ->
                                        visibleSearchSources.getOrNull(index)?.let { tab ->
                                            if (tab.source == SearchSource.ADDONS) {
                                                viewModel.selectSearchProvider(tab.key)
                                            } else {
                                                onSearchSourceChange(tab.source)
                                            }
                                        }
                                    },
                                )
                            },
                            searchingLibrary = searchSource == SearchSource.LIBRARY,
                            libraryResults = libraryResults,
                            searchingAddons = searchSource == SearchSource.ADDONS,
                            searchingCanonical = searchSource == SearchSource.CANONICAL,
                            canonicalResults = staticSearch.results,
                            indexedCatalogSupplement = staticSearch.supplement,
                            nativeCatalogSupplement = verifiedSearch,
                            verifiedPublicCatalog = searchSource == SearchSource.CANONICAL,
                            catalogSearchMusicBrainzVisible =
                                viewModel.catalogSearchMusicBrainzVisible.collectAsStateWithLifecycle().value,
                            appleResults = nativeAppleSearch.albums,
                            appleArtistResults = nativeAppleSearch.artists,
                            appleTrackResults = nativeAppleSearch.tracks,
                            onAppleOpen = viewModel::openAppleEditorialEntry,
                            onAppleTrackOpen = { row ->
                                val search = viewModel.appleMusicWebSearchUi
                                val sample = com.music.aria.ui.screens.amsSearchPreviewSong(row)
                                val queryAtTap = search.state.value.query
                                val admitted = {
                                    selectedTab == TAB_SEARCH && searchSource == SearchSource.CANONICAL &&
                                        search.state.value.selected && search.state.value.query == queryAtTap &&
                                        search.current() &&
                                        search.admittedItems().any { com.music.aria.ui.amsSearchTrack(it) == row } &&
                                        !CastController.state.value.casting && !ListenTogether.state.value.inParty
                                }
                                val fallback: () -> Unit = {
                                    if (sample != null && admitted() &&
                                        com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull())) {
                                        playFrom(listOf(sample),0,QueueSource(searchLabel,PlaybackSourceType.SEARCH))
                                    } else viewModel.openAppleEditorialTrackAlbum(row)
                                }
                                if (com.music.aria.playback.AmsPreviewRoute.fromScopedId(row.key) != null && admitted()) {
                                    val generation = ++playRequestGeneration
                                    executeCatalogLibraryTrack(
                                        com.music.aria.ui.screens.CatalogLibraryTrackReference(
                                            "apple_music_web", row.key, row.title, row.artistName, row.durationMs, row.recordingIsrc,
                                            albumTitle = row.albumTitle, trackNumber = row.trackNumber,
                                        ),
                                        CanonicalCollectionIntent.PLAY_NOW,
                                        { generation == playRequestGeneration && admitted() },
                                        fallback,
                                    )
                                } else if (row.key.startsWith("itunes:") && viewModel.isCurrentItunesTrackSearchRow(row)) {
                                    val generation = ++playRequestGeneration
                                    val query = viewModel.query.value
                                    executeCatalogLibraryTrack(
                                        com.music.aria.ui.screens.CatalogLibraryTrackReference(
                                            "itunes", row.key, row.title, row.artistName, row.durationMs, row.recordingIsrc,
                                            albumTitle = row.albumTitle, trackNumber = row.trackNumber,
                                        ),
                                        CanonicalCollectionIntent.PLAY_NOW,
                                        { generation == playRequestGeneration && selectedTab == TAB_SEARCH &&
                                            viewModel.query.value == query && viewModel.isCurrentItunesTrackSearchRow(row) &&
                                            !CastController.state.value.casting && !ListenTogether.state.value.inParty },
                                        { viewModel.openAppleEditorialTrackAlbum(row) },
                                    )
                                } else fallback()
                            },
                            onAppleHold = amsSearchHeld::hold,
                            onAppleTrackHold = amsSearchHeld::holdTrack,
                            applePaging = nativeAppleSearch.paging,
                            onAppleLoadMore = viewModel::loadMoreApplePublicSearch,
                            discogsArtistResults = viewModel.discogsNativeCatalog.artists
                                .collectAsStateWithLifecycle().value.takeIf { nativeAppleSearch.discogsVisible },
                            discogsHasMore = viewModel.discogsNativeCatalog.searchHasMore
                                .collectAsStateWithLifecycle().value,
                            discogsArtistLoadingMore = viewModel.discogsNativeCatalog.searchLoadingMore
                                .collectAsStateWithLifecycle().value,
                            onDiscogsLoadMore = viewModel.discogsNativeCatalog::loadNextSearchPage,
                            onDiscogsArtistOpen = { row ->
                                detailActiveShelf = null
                                viewModel.discogsNativeCatalog.openArtist(row)
                            },
                            discogsReleaseResults = viewModel.discogsNativeCatalog.releaseSearch
                                .collectAsStateWithLifecycle().value.takeIf { nativeAppleSearch.discogsVisible },
                            discogsReleaseHasMore = viewModel.discogsNativeCatalog.releaseSearchHasMore
                                .collectAsStateWithLifecycle().value,
                            discogsReleaseLoadingMore = viewModel.discogsNativeCatalog.releaseSearchLoadingMore
                                .collectAsStateWithLifecycle().value,
                            onDiscogsReleaseLoadMore =
                                viewModel.discogsNativeCatalog::loadNextReleaseSearchPage,
                            onDiscogsReleaseOpen = { row ->
                                detailActiveShelf = null
                                viewModel.discogsNativeCatalog.openReleaseFromSearch(row)
                            },
                            canonicalPublicPlaylists = null, // raw external playlists are not independently admitted
                            onCanonicalPlaylistOpen = openPublicSearchPlaylist,
                            onCanonicalPlaylistLongPress = { row ->
                                heldServerSearchRow = null
                                heldServerSearchOrigin = null
                                heldCatalogSearchRow = null
                                heldCatalogSearchOrigin = null
                                heldPublicPlaylistSearchOrigin = LongPressOrigin.consume()
                                heldPublicPlaylistSearchRow = row
                            },
                            canonicalDetail = viewModel.canonicalDetail.collectAsStateWithLifecycle().value,
                            onCanonicalOpen = viewModel::openCanonicalNativeDetail,
                            onCanonicalLongPress = { row ->
                                heldServerSearchRow = null
                                heldServerSearchOrigin = null
                                heldPublicPlaylistSearchRow = null
                                heldPublicPlaylistSearchOrigin = null
                                heldCatalogSearchOrigin = LongPressOrigin.consume()
                                heldCatalogSearchRow = row
                                heldCatalogTrackAction = if (row.kind == CanonicalSearchKind.RECORDING &&
                                    viewModel.currentMusicBrainzSearchRecording(row.musicBrainzId) != null)
                                    ({ intent -> tryCurrentMusicBrainzSearchPlayback(row.musicBrainzId, intent, row); Unit })
                                else null
                            },
                            onCanonicalRecordingInfo = { row ->
                                if (!tryCurrentMusicBrainzSearchPlayback(
                                        row.musicBrainzId, CanonicalCollectionIntent.PLAY_NOW, row,
                                    )) communityMetadataRecording = row
                            },
                            onCanonicalBack = viewModel::backCanonicalCatalogEntry,
                            onCanonicalLoadMore = viewModel::loadMoreCanonicalDetail,
                            canonicalLoadingMore = viewModel.canonicalLoadingMore.collectAsStateWithLifecycle().value,
                            onCanonicalSearchLoadMore = staticSearch.loadMore,
                            canonicalSearchHasMore = staticSearch.hasMore,
                            canonicalSearchLoadingMore = staticSearch.loading,
                            onCanonicalPlay = { mbid ->
                                if (!tryCurrentMusicBrainzSearchPlayback(mbid, CanonicalCollectionIntent.PLAY_NOW))
                                    Toast.makeText(context, "Faixa indisponível ou resultado desatualizado.",
                                        Toast.LENGTH_SHORT).show()
                            },
                            onCanonicalAddToQueue = { mbid ->
                                if (!tryCurrentMusicBrainzSearchPlayback(mbid, CanonicalCollectionIntent.ADD_TO_QUEUE))
                                    Toast.makeText(context, "Faixa indisponível ou resultado desatualizado.",
                                        Toast.LENGTH_SHORT).show()
                            },
                            serverResults = viewModel.serverResults.collectAsStateWithLifecycle().value,
                            onServerPlay = { row ->
                                // Never invent a videoId for remote audio. The
                                // backend rechecks this canonical asset/account
                                // before any network URL is resolved by Media3.
                                controller?.playCanonicalRemote(
                                    request = CanonicalRemotePlaybackRequest(
                                        recordingId = row.recordingId,
                                        mediaAssetId = row.mediaAssetId,
                                        providerKey = row.providerKey,
                                    ),
                                    metadata = CanonicalRemotePlaybackMetadata(
                                        title = row.title,
                                        artistDisplay = row.artistDisplay,
                                    ),
                                )
                            },
                            onServerLongPress = { row ->
                                val source = LongPressOrigin.consume()
                                if (source != null) {
                                    heldCatalogSearchRow = null
                                    heldCatalogSearchOrigin = null
                                    heldPublicPlaylistSearchRow = null
                                    heldPublicPlaylistSearchOrigin = null
                                    heldServerSearchOrigin = source
                                    heldServerSearchRow = row
                                }
                            },
                            addonResults = addonResults,
                            addonHistory = viewModel.addonSearchHistory.collectAsStateWithLifecycle().value,
                            onAddonHistoryClick = { term ->
                                viewModel.onQueryChange(term)
                                viewModel.submitSearch()
                            },
                            onAddonHistoryRemove = viewModel::removeAddonSearch,
                            onAddonHistoryClear = viewModel::clearAddonSearchHistory,
                            // The same queue opening the Local Music folder and
                            // tapping the row there would give.
                            onLibrarySongClick = { songs, index ->
                                playFrom(
                                    songs, index,
                                    QueueSource(
                                        context.getString(R.string.local_music),
                                        PlaybackSourceType.BROWSE, "local:all",
                                    ),
                                )
                            },
                            onAddonSongClick = { songs, index ->
                                playFrom(
                                    songs, index,
                                    QueueSource(
                                        context.getString(R.string.search_origin_server),
                                        PlaybackSourceType.SEARCH, "addons:search",
                                    ),
                                )
                            },
                        )
                        }
                        else -> LibraryScreen(
                            signedIn = signedIn,
                            state = libraryState,
                            listState = libraryListState,
                            onShelfItemClick = onLibraryItemClick,
                            // Every shelf here has a menu behind it now — the account's
                            // own playlists get rename and delete on top of what a saved
                            // album or a Liked Music card gets. Holding an artist still
                            // does nothing; see [onBrowseLongPress].
                            onShelfItemLongPress = onBrowseLongPress,
                            onNewPlaylist = {
                                editingSmartPlaylistId = null
                                editingNormalPlaylistId = null
                                showSmartPlaylistBuilder = true
                            },
                            onShowAll = { shelf -> libraryShowAll = shelf },
                            replay = {},

                            onSignIn = { showQueueNotice(context.getString(R.string.legacy_library_youtube_disabled)) },
                            onRetry = viewModel::loadLibrary,
                            refreshing = MainViewModel.Feed.LIBRARY in refreshing,
                            onRefresh = {
                                com.music.aria.data.catalog.UnifiedLocalCatalogIndex.invalidate()
                                viewModel.refresh(MainViewModel.Feed.LIBRARY)
                            },
                            pullState = libraryPull,
                            contentPadding = listPadding,
                            navigationHome = true,
                            pinnedSection = {
                                com.music.aria.ui.screens.CanonicalPinnedLibraryHomeSection(
                                    editor = pinEditorState,
                                    refreshRequested = MainViewModel.Feed.LIBRARY in refreshing,
                                    onPlayRecording = { recordingId ->
                                        executeSmartCollection(
                                            SmartCollectionActionSource.LibraryTracks(
                                                listOf(recordingId), null, shuffle = false,
                                            ),
                                            CanonicalCollectionIntent.PLAY_NOW,
                                        )
                                    },
                                    localPlaylists = localPlaylistItems,
                                    onOpenCatalog = { pin ->
                                        // A saved catalog pin can be opened
                                        // from Library even if its MBID is not
                                        // in the current Search/Discovery shelf.
                                        com.music.aria.ui.screens.catalogMetadataPinNativeTarget(pin)
                                            ?.let { target ->
                                                if (pin.browseId.startsWith("catalog:RECORDING:")) {
                                                    val mbid = pin.browseId.removePrefix("catalog:RECORDING:")
                                                    if (com.music.aria.ui.screens.isVerifiedCatalogRecordingId(mbid)) {
                                                        communityMetadataRecording = CanonicalCatalogSearchRow(
                                                            musicBrainzId = mbid,
                                                            kind = CanonicalSearchKind.RECORDING,
                                                            title = pin.title,
                                                            subtitle = pin.subtitle,
                                                            artworkUri = pin.artworkUrl,
                                                        )
                                                    }
                                                } else if (pin.browseId.startsWith("apple_music_web:")) {
                                                    if (viewModel.openAppleMusicWebDetail(ShelfItem(
                                                        title=pin.title,subtitle=pin.subtitle,thumbnailUrl=pin.artworkUrl,
                                                        videoId=null,browseId=pin.browseId,
                                                    ))) appleShelfReturnTab = selectedTab
                                                } else viewModel.openDetail(
                                                    browseId = pin.browseId,
                                                    title = target.title,
                                                    subtitle = target.subtitle,
                                                    thumbnailUrl = target.thumbnailUrl,
                                                    type = target.type,
                                                )
                                            }
                                    },
                                    onOpenPlaylist = { playlistId ->
                                        // Public ListenBrainz playlists keep their own
                                        // identity and open the native online adapter.
                                        // Never disguise them as local static playlists.
                                        if (playlistId.startsWith("public:")) {
                                            val pin = com.music.aria.ui.screens
                                                .LibraryPlaylistPinRepository.get(context)
                                                .pins.value.firstOrNull { it.id == playlistId }
                                            if (pin != null) {
                                                val public = com.music.aria.data.catalog.metadata
                                                    .ListenBrainzPublicPlaylist(
                                                        mbid = playlistId.removePrefix("public:"),
                                                        title = pin.title,
                                                        creator = pin.creator,
                                                        description = null,
                                                    )
                                                openedPublicPlaylist = public
                                                viewModel.loadCanonicalPublicPlaylistDetail(public)
                                            }
                                        } else {
                                            openedCanonicalPlaylist = null
                                            pinnedPlaylistRequest = playlistId
                                            playlistLibraryQuery = ""
                                            playlistLibraryFilter =
                                                com.music.aria.ui.screens.PlaylistLibraryTypeFilter.ALL
                                            showPlaylistLibrary = true
                                        }
                                    },
                                    onOpenEntity = { pin, category ->
                                        // Pins belong to the unified catalog, not
                                        // whichever category source/star filter was
                                        // last used. Never hide a pinned release
                                        // behind stale browsing preferences.
                                        unifiedControls.sourceKey = null
                                        unifiedControls.stars = null
                                        pinnedLibraryRequest = pin
                                        unifiedLibrarySearching = false
                                        unifiedLibraryDetailOpen = false
                                        unifiedLibraryBackToken = 0
                                        unifiedLibraryCategory = category
                                    },
                                )
                            },
                            localAdditions = {
                                com.music.aria.ui.screens.CanonicalLocalRecentAdditions(
                                    refreshRequested = MainViewModel.Feed.LIBRARY in refreshing,
                                    onSeeAll = { showAllLocalRecentAdditions = true },
                                    onPlayTrack = { recordingId ->
                                        executeSmartCollection(
                                            SmartCollectionActionSource.RecentLocalTrack(recordingId),
                                            CanonicalCollectionIntent.PLAY_NOW,
                                        )
                                    },
                                    onTrackAction = { recordingId, intent ->
                                        executeSmartCollection(
                                            SmartCollectionActionSource.RecentLocalTrack(recordingId),
                                            intent,
                                        )
                                    },
                                    onTrackHold = onRecentTrackHold,
                                )
                            },
                            links = com.music.aria.ui.screens.libraryNavigationLinks(
                                labels = com.music.aria.ui.screens.LibraryCategoryLabels(
                                    playlists = androidx.compose.ui.res.stringResource(R.string.playlists),
                                    artists = androidx.compose.ui.res.stringResource(R.string.artists),
                                    albums = androidx.compose.ui.res.stringResource(R.string.albums),
                                    songs = androidx.compose.ui.res.stringResource(R.string.songs),
                                ),
                                deviceLinks = libraryLinks(),
                                onOpenPlaylists = { showPlaylistLibrary = true },
                                onOpenLocalCategory = { category ->
                                    com.music.aria.ui.screens.openUnifiedLibraryCategory(
                                        hasMediaPermission = LocalMediaRepository.hasStoragePermission(context),
                                        onOpenCategory = {
                                            pinnedLibraryRequest = null
                                            unifiedLibrarySearching = false
                                            unifiedLibraryDetailOpen = false
                                            unifiedLibraryBackToken = 0
                                            unifiedLibraryCategory = when (category) {
                                                com.music.aria.ui.screens.LocalFolderTab.ARTISTS ->
                                                    com.music.aria.data.listening.CanonicalSmartFilterContext.ARTISTS
                                                com.music.aria.ui.screens.LocalFolderTab.ALBUMS ->
                                                    com.music.aria.data.listening.CanonicalSmartFilterContext.ALBUMS
                                                com.music.aria.ui.screens.LocalFolderTab.SONGS ->
                                                    com.music.aria.data.listening.CanonicalSmartFilterContext.SONGS
                                            }
                                        },
                                        onRequestPermission = {
                                            pendingUnifiedLibraryScan = true
                                            mediaPermissionLauncher.launch(mediaPermission)
                                        },
                                    )
                                },
                            ),
                            deviceItems = emptyList(),
                        )
                        }
                        }
                    } else {
                        // A detail route can be selected before its stack item
                        // is available (or after it is popped). Previously the
                        // generic 'else when' fell through to Library and showed
                        // a stale root page for one frame. A neutral, opaque
                        // loading surface preserves route identity instead.
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                com.music.aria.ui.screens.NativeLoadingSpinner()
                            }
                        }
                    }
                }

                // The normal creator is a full-window Dialog. Compose it as a
                // sibling of the stable page rather than as a destination in
                // AnimatedContent: removing Library before Android attaches the
                // Dialog left the center of the screen completely black.
                if (showSmartPlaylistBuilder) {
                    PlaylistCreatorDialogRoute(
                        initialV2Id = editingSmartPlaylistId,
                        initialNormalId = editingNormalPlaylistId,
                        startOnNormalSongs = startNormalPlaylistSongPicker,
                        onBack = {
                            showSmartPlaylistBuilder = false
                            editingSmartPlaylistId = null
                            editingNormalPlaylistId = null
                            startNormalPlaylistSongPicker = false
                        },
                        onCollectionAction = executeSmartCollection,
                    )
                }

                // ---- Settings sub-screen overlays ----
                // When a sub-screen is opened from Settings, AnimatedContent keeps
                // "settings" as target so SettingsSheet stays mounted with its scroll.
                // Each overlay is wrapped in an opaque Surface so it fully obscures
                // the preserved SettingsSheet beneath — without it, both screens bleed
                // through each other and text becomes unreadable.
                //
                // Composed ahead of the top bar, inside the page's own Box: out at
                // the root they were drawn over the bar and swallowed its taps, so
                // these pages had no status-bar scrim, title or back button, and
                // Discord (pushed over Account) was covered by the page it opened
                // from — hence skipped while it is up.
                when (settingsSubScreen.takeUnless { showDiscord || showSpotify }) {
                    "account_scrobbling" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            AccountAndScrobblingScreen(
                                onOpenListenBrainzLogin = { showListenBrainzLogin = true },
                                    onOpenDiscord = { showDiscord = true },
                                onOpenSpotify = { showSpotify = true },
                                contentPadding = listPadding,
                            )
                        }
                    }
                    "soulseek" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            SoulseekAccountSettingsScreen(contentPadding = listPadding)
                        }
                    }
                    "diagnostics" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            com.music.aria.diagnostics.DiagnosticsPanel(
                                onBack = { settingsSubScreen = null },
                                embedded = true,
                            )
                        }
                    }
                    "sources" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            MusicExperienceScreen(
                            initial=musicPanel, onSettings=openMusicSetting,
                                contentPadding = listPadding,
                                onEditSource = { editingSource = it },
                                onEditWebDav = { showWebDavEditor = true },
                                onEditSmb = { showSmbEditor = true },
                                onConfirmJioSaavn = { confirmJioSaavn = true },
                            onBack = {
                                showSources = false
                                if (settingsSubScreen == "sources") settingsSubScreen = null
                            },
                            )
                        }
                    }
                    "listen_together" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            ListenTogetherScreen(
                                inviteCode = activeJamInviteCode,
                                inviteServer = activeJamInviteServer,
                                onInviteHandled = {
                                    activeJamInviteCode = null
                                    activeJamInviteServer = null
                                },

                                contentPadding = listPadding,
                                onEditServer = { editingPartyServer = true },
                            )
                        }
                    }
                    "equalizer" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            EqualizerScreen(contentPadding = listPadding)
                        }
                    }
                    "replay" -> {
                        if (showReplay && !showReplayShare) {
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                color = MaterialTheme.colorScheme.background,
                            ) {
                                ReplayScreen(
                                    state = replay,
                                    holder = account?.name.orEmpty(),
                                    onPeriodChange = setReplayPeriod,
                                    onOpenStory = { replayStory = it },
                                    onPlaySong = { song ->
                                        playRadio(song, QueueSource(replayLabel, PlaybackSourceType.REPLAY))
                                    },
                                    onOpenArtist = { id, name ->
                                        settingsSubScreen = null
                                        showReplay = false
                                        openByName(id, name, null, BrowseType.ARTIST)
                                    },
                                    onOpenAlbum = { id, title, artist, art ->
                                        settingsSubScreen = null
                                        showReplay = false
                                        openByName(id, title, artist, BrowseType.ALBUM, art)
                                    },
                                    onShare = {
                                        replaySharePage = null
                                        showReplayShare = true
                                    },
                                    contentPadding = listPadding,
                                    listState = replayListState,
                                    landingPage = replayLandingPage,
                                )
                            }
                        }
                    }
                }

                // The top-bar footprint is transparent on every page so the
                // shared app-level gradient is continuous; its controls float
                // as separate circles in both the glass and blur materials.
                val isDetailVisible =
                    toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL && visualDetail != null &&
                    (visualDetail.type == BrowseType.ALBUM ||
                        visualDetail.type == BrowseType.PLAYLIST ||
                        visualDetail.type == BrowseType.ARTIST) &&
                    !isLocalDetail && !showDiscord && !showHistory && !showSettings &&
                    !showAccountScrobbling && !showSources && !showListenTogether && !showEqualizer && !showReplay
                val appleDetailPalette = rememberArtworkPalette(
                    imageUrl = appleSharedVisual?.artistHeroUrl
                        ?: appleSharedVisual?.page?.thumbnailUrl,
                )
                val chromePageColor = when {
                    !isDetailVisible -> MaterialTheme.colorScheme.background
                    detail != null -> detailPalette.background
                    else -> appleDetailPalette.background
                }
                // This is the bottom floor itself turned upside down, not a
                // separately maintained approximation. Both edges therefore
                // share the same curve, height and page-aware colour — including
                // the white theme background in light mode.
                // On an artist page the photograph and logo run up under the status
                // bar, and a fade across them would only muddy them. It comes in as
                // the page scrolls past that header, when content starts passing
                // under the bar and needs the cover.
                val artistListState = visualDetail
                    ?.takeIf { isDetailVisible && it.type == BrowseType.ARTIST }
                    ?.let {
                        detailListStates.getOrPut(
                            if (detail != null) it.browseId else "apple:${it.browseId}"
                        ) { LazyListState() }
                    }
                val topFadeAlpha by remember(artistListState) {
                    derivedStateOf {
                        val list = artistListState ?: return@derivedStateOf 1f
                        if (list.firstVisibleItemIndex > 0) return@derivedStateOf 1f
                        val header = list.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.index == 0 }?.size?.toFloat()
                            ?: return@derivedStateOf 0f
                        ((list.firstVisibleItemScrollOffset - header * TOP_FADE_START) /
                            (header * TOP_FADE_RAMP)).coerceIn(0f, 1f)
                    }
                }
                BottomFadeScrim(
                    pageColor = chromePageColor,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .rotate(180f)
                        .graphicsLayer { alpha = topFadeAlpha },
                )

                // Home reuses the shared account/profile pill, with no overflow menu.
                // Never add separate Material 3 actions over its title.
                val homeRootVisible = pageRouteKey == "$TAB_KEY$TAB_HOME" &&
                    catalogExpandedShelf == null && detail == null &&
                    libraryShowAll == null && !showSettings &&
                    !showAccountScrobbling && !showSources && !showListenTogether &&
                    !showEqualizer && !showDiscord &&
                    !showHistory && !showSpotify && !showReplay &&
                    openedPublicPlaylist == null

                // Only the Library landing and its undrilled collections use
                // independently surfaced Apple-style round top actions.
                // The Home heading is a large in-list title below the compact
                // toolbar. Lower its Settings launcher only while that heading
                // is visible, then return it continuously as the list scrolls.
                val homeSettingsOffset = with(LocalDensity.current) {
                    homeSettingsOverflowOffsetDp(
                        homeVisible = homeRootVisible,
                        firstItemIndex = homeListState.firstVisibleItemIndex,
                        scrollOffsetDp = homeListState.firstVisibleItemScrollOffset.toFloat() / density,
                    ).dp
                }

                val appleLibraryLandingChrome = pageRouteKey == "$TAB_KEY$TAB_LIBRARY" &&
                    detail == null && libraryShowAll == null &&
                    unifiedLibraryCategory == null && !showPlaylistLibrary &&
                    !showSettings && !showHistory && !showReplay &&
                    !showAllLocalRecentAdditions &&
                    openedPublicPlaylist == null && !showAccountScrobbling &&
                    !showDiscord && !showSpotify
                val appleLibraryCategoryChrome =
                    toolbarOwner == NativeTopBarRouteOwner.UNIFIED_LIBRARY &&
                    !unifiedLibraryDetailOpen && detail == null && !showSettings
                val applePlaylistCategoryChrome =
                    toolbarOwner == NativeTopBarRouteOwner.PLAYLIST_LIBRARY &&
                    openedCanonicalPlaylist == null &&
                    detail == null && !showSettings
                // Explore keeps its own genre-only page, not Apple's search field.
                // Only its top overflow reuses the already-native Settings menu.
                val appleExploreRootChrome = pageRouteKey == "$TAB_KEY$TAB_EXPLORE" &&
                    activeCanonicalGenre == null && detail == null &&
                    libraryShowAll == null && unifiedLibraryCategory == null &&
                    !showPlaylistLibrary && !showSettings && !showHistory &&
                    !showReplay && !showSpotify && !showDiscord &&
                    !showAccountScrobbling && !showSources && !showListenTogether &&
                    !showEqualizer && !showSmartPlaylistBuilder &&
                    openedPublicPlaylist == null
                val appleSearchRootChrome = pageRouteKey == "$TAB_KEY$TAB_SEARCH"
                val appleDownloadsChrome =
                    toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL &&
                    shouldUseAppleDownloadsChrome(
                        detail?.browseId, settingsOpen = showSettings,
                    ) && !showHistory && !showReplay
                val appleExploreGenreChrome =
                    pageRouteKey == "$TAB_KEY$TAB_EXPLORE" &&
                    shouldShowExploreGenreTopBarBack(
                        selectedTab, TAB_EXPLORE, activeCanonicalGenre != null, detail != null,
                    ) && !showSettings && !showHistory && !showReplay &&
                    !showAccountScrobbling && !showSources && !showListenTogether &&
                    !showEqualizer && !showSmartPlaylistBuilder &&
                    openedPublicPlaylist == null
                val catalogExpandedChrome = catalogExpandedShelf != null &&
                    pageRouteKey == "$TAB_KEY$selectedTab" &&
                    (selectedTab == TAB_HOME || selectedTab == TAB_EXPLORE)
                val amsAlbumChartChrome = amsAlbumChartRoute != null && pageRouteKey == amsAlbumChartRoute
                val appleLibraryRoundChrome = amsAlbumChartChrome || appleLibraryLandingChrome ||
                    appleLibraryCategoryChrome || applePlaylistCategoryChrome ||
                    appleExploreRootChrome || appleExploreGenreChrome || appleDownloadsChrome

                // Provedores owns its REA floating controls and large title:
                // do not paint an empty second toolbar over its header.
                if (!showSources) FrostedTopBar(
                    title = when {
                        showSpotify && detail == null -> stringResource(R.string.spotify)
                        showDiscord -> "Discord"
                        showHistory -> stringResource(R.string.history)
                        libraryShowAll != null && detail == null -> libraryShowAll?.title.orEmpty()
                        showAllLocalRecentAdditions && detail == null -> "Adições recentes"
                        toolbarOwner == NativeTopBarRouteOwner.UNIFIED_LIBRARY -> when (unifiedLibraryCategory) {
                            com.music.aria.data.listening.CanonicalSmartFilterContext.ALBUMS -> "Álbuns"
                            com.music.aria.data.listening.CanonicalSmartFilterContext.ARTISTS -> "Artistas"
                            else -> "Músicas"
                        }
                        toolbarOwner == NativeTopBarRouteOwner.PLAYLIST_LIBRARY ->
                            openedCanonicalPlaylist?.title ?: "Playlists"
                        showAccountScrobbling -> stringResource(R.string.account_scrobbling)
                        showSources -> ""
                        showListenTogether -> stringResource(R.string.listen_together)
                        showEqualizer -> stringResource(R.string.equalizer)
                        settingsSubScreen == "diagnostics" -> "Logs"
                        showSettings -> settingsSection?.let { stringResource(it.titleRes) }
                            ?: stringResource(R.string.settings)
                        showReplay -> stringResource(R.string.replay)
                        toolbarOwner == NativeTopBarRouteOwner.PUBLIC_PLAYLIST ->
                            openedPublicPlaylist?.title.orEmpty()
                        // Same native artist shelf drill-down for MB, Apple
                        // and Discogs, regardless of which state owns the page.
                        visualDetail != null && detailActiveShelf != null ->
                            detailActiveShelf?.title.orEmpty()
                        pageRouteKey.startsWith("aria-authorial:") -> authorialDetail?.playlist?.title.orEmpty()
                        pageRouteKey.startsWith("aria-native-detail:") ->
                            detailActiveShelf?.title ?: ariaContribution.detail?.title.orEmpty()
                        detail != null -> detail.title
                        appleNativeKind == AppleNativeDetailKind.ALBUM ->
                            appleSharedVisual?.page?.title ?: appleAlbumNavigation?.title.orEmpty()
                        appleNativeKind == AppleNativeDetailKind.ARTIST ->
                            appleSharedVisual?.page?.title ?: appleArtistNavigation?.title.orEmpty()
                        discogsRoute != null ->
                            discogsNativeVisual?.page?.title ?: "Discogs"

                        catalogExpandedChrome -> catalogExpandedShelf?.title.orEmpty()
                        amsAlbumChartChrome && amsAlbumChartTerritory != null -> com.music.aria.ui.amsAlbumChartHeading(amsAlbumChartTerritory)
                        selectedTab == TAB_HOME -> stringResource(R.string.home)
                        else -> tabs[selectedTab].label
                    },
                    // Every page, in either material, uses separated floating
                    // circles over the shared gradient — no full-width pane.
                    transparentBackdrop = true,
                    artworkPageChrome = true,
                    // Root and detail toolbar actions share independent circular
                    // surfaces; only Search's editable root field uses this slot.
                    // The global ⋮ owns Settings rather than an account avatar.
                    showActions = !appleSearchRootChrome && !showSources,
                    separateActions = appleLibraryRoundChrome,
                    // Home alone retracts on scroll. At rest, every route
                    // (including Search's field) shares the same floating Y.
                    rootActionsOffset = nativeTopBarActionsOffset(
                        homeRootVisible = homeRootVisible,
                        homeSettingsOffset = homeSettingsOffset,
                    ),
                    categoryBackButton = catalogExpandedChrome || amsAlbumChartChrome || appleLibraryCategoryChrome || applePlaylistCategoryChrome ||
                        appleExploreGenreChrome || appleDownloadsChrome,
                    backButtonOffset = nativeTopBarBackOffset(),
                    // The generic top bar scroll flag flips after 24px,
                    // while the large Home heading is still fully legible.
                    // Only show its compact replacement when item 0 has left
                    // the LazyColumn viewport.
                    showScrolledTitle = homeRootVisible && homeListState.firstVisibleItemIndex > 0,
                    backButtonHazeState = hazeState,
                    trailingTitle = if (visualDetail != null && detailActiveShelf != null)
                        visualDetail.title else null,
                    // Search has no large in-list header to hand the title back to —
                    // the field takes that space — so its bar title is always up.
                    scrolled = when {
                        catalogExpandedChrome || amsAlbumChartChrome -> true
                        showSettings || showAccountScrobbling || showSources || showListenTogether ||
                            showEqualizer ||
                            showDiscord || showHistory ||
                            (libraryShowAll != null && detail == null) ||
                            (showAllLocalRecentAdditions && detail == null) ||
                            toolbarOwner == NativeTopBarRouteOwner.UNIFIED_LIBRARY ||
                            (toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL &&
                                detail != null && detailActiveShelf != null) -> true
                        toolbarOwner == NativeTopBarRouteOwner.PLAYLIST_LIBRARY ->
                            // Always identify the Library's playlists collection.
                            // The in-list header can be scrolled off or restored
                            // at an old position; the native top bar must not be blank.
                            openedCanonicalPlaylist == null ||
                                playlistDetailListState.firstVisibleItemIndex > 0 ||
                                playlistDetailListState.firstVisibleItemScrollOffset > 64
                        // The page leads with its own large "Replay", so the bar
                        // stays out of the way until that has been scrolled off.
                        showReplay -> replayScrolled
                        toolbarOwner == NativeTopBarRouteOwner.PUBLIC_PLAYLIST ->
                            // Reuse the same key-owned LazyListState as the
                            // AnimatedContent public playlist slot. A slot-local
                            // variable is not visible to the outer top bar.
                            (detailListStates["public_playlist:${openedPublicPlaylist!!.mbid}"]
                                ?.firstVisibleItemIndex ?: 0) > 0
                        detail != null -> detailScrolled
                        discogsNativeVisual != null -> {
                            val list = detailListStates[pageRouteKey]
                            (list?.firstVisibleItemIndex ?: 0) > 0
                        }
                        appleSharedVisual != null -> {
                            val list = detailListStates[appleSharedVisual.page.browseId]
                            (list?.firstVisibleItemIndex ?: 0) > 0 ||
                                (list?.firstVisibleItemScrollOffset ?: 0) > detailTitleDrop
                        }
                        else -> scrolled || selectedTab == TAB_SEARCH
                    },
                    refreshing = currentFeed != null && currentFeed in refreshing,
                    pullFraction = { currentPull?.distanceFraction ?: 0f },
                    onBack = when {
                        showSpotify && detail == null -> ({ showSpotify = false })
                        showDiscord -> ({ showDiscord = false })
                        showHistory -> ({ showHistory = false })
                        libraryShowAll != null && detail == null -> ({ libraryShowAll = null })
                        showAllLocalRecentAdditions && detail == null -> ({ showAllLocalRecentAdditions = false })
                        toolbarOwner == NativeTopBarRouteOwner.UNIFIED_LIBRARY -> ({
                            if (unifiedLibraryDetailOpen) unifiedLibraryBackToken++
                            else unifiedLibraryCategory = null
                        })
                        toolbarOwner == NativeTopBarRouteOwner.PLAYLIST_LIBRARY -> ({
                            if (openedCanonicalPlaylist != null) openedCanonicalPlaylist = null
                            else showPlaylistLibrary = false
                        })
                        showAccountScrobbling -> ({
                            showAccountScrobbling = false
                            if (settingsSubScreen == "account_scrobbling") { settingsSubScreen=null; if(musicOrigin==MusicPanel.STATS)finishMusicSetting() }
                        })
                        showSources -> null // Provedores draws its own REA-style back button
                        showListenTogether -> ({
                            showListenTogether = false
                            if (settingsSubScreen == "listen_together") settingsSubScreen = null
                        })
                        showEqualizer -> ({
                            showEqualizer = false
                            if (settingsSubScreen == "equalizer") settingsSubScreen = null
                        })
                        settingsSubScreen != null -> ({ settingsSubScreen = null })
                        showSettings -> ({
                            if (settingsSection != null) finishMusicSetting()
                            else showSettings = false
                        })
                        showReplay -> ({ showReplay = false })
                        toolbarOwner == NativeTopBarRouteOwner.PUBLIC_PLAYLIST -> ({ openedPublicPlaylist = null })
                        detailActiveShelf != null -> ({ detailActiveShelf = null })
                        pageRouteKey.startsWith("aria-authorial:") -> ({ authorialOpened=null })
                        pageRouteKey.startsWith("aria-native-detail:") -> ({
                            detailActiveShelf=null;viewModel.ariaContributionUi.backDetail();Unit
                        })
                        detail != null -> ({ viewModel.closeDetail(); Unit })
                        appleNativeRouteKey?.startsWith("apple_music_web:") == true ->
                            ({ backAmsDetail(); Unit })
                        appleNativeRouteKey != null &&
                            appleNativeKind == AppleNativeDetailKind.ALBUM ->
                            ({ backAppleAlbum() })
                        appleNativeRouteKey != null &&
                            appleNativeKind == AppleNativeDetailKind.ARTIST ->
                            ({
                                viewModel.backAppleEditorialArtist()
                                // Home/Explore overlay must not retain a stale
                                // source return token after the artist closes.
                                appleShelfReturnTab = null
                            })
                        discogsRoute != null -> ({
                            detailActiveShelf = null
                            viewModel.discogsNativeCatalog.back()
                        })
                        catalogExpandedChrome -> ({ catalogExpandedShelf = null })
                        amsAlbumChartChrome -> ({ chartNavigation.close() })
                        appleExploreGenreChrome -> ({ genreNavigation.back() })

                        else -> null
                    },
                    modifier = Modifier.align(Alignment.TopCenter),
                    // Only on the Search tab itself, not on anything pushed over it.
                    accessory = if (appleSearchRootChrome) {
                        {
                            // The search field lives up here in the bar, beside the
                            // account photo, so it answers the nav bar's Search tap
                            // itself: focus and keyboard, the way the page used to.
                            val keyboard = LocalSoftwareKeyboardController.current
                            LaunchedEffect(searchFocusRequested) {
                                if (searchFocusRequested) {
                                    searchFieldFocus.requestFocus()
                                    keyboard?.show()
                                    searchFocusRequested = false
                                }
                            }
                            val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                            SearchField(
                                query = query,
                                onQueryChange = viewModel::onQueryChange,
                                onSubmit = viewModel::submitSearch,
                                focusRequester = searchFieldFocus,
                                appleSearchChrome = true,
                                onBack = {
                                    if (query.isNotEmpty()) viewModel.onQueryChange("")
                                    focusManager.clearFocus()
                                },
                                placeholder = org.jetbrains.compose.resources.stringResource(
                                    if (searchSource == SearchSource.LIBRARY) {
                                        SharedRes.string.search_library_hint
                                    } else if (searchSource == SearchSource.ADDONS) {
                                        SharedRes.string.search_addons_hint
                                    } else {
                                        SharedRes.string.search_hint
                                    },
                                ),
                            )
                        }
                    } else null,
                    actions = {
                        if (appleLibraryLandingChrome && pinEditorState.editing) {
                            LibraryPinsDoneToolbarAction(pinEditorState, context)
                        } else if (appleLibraryRoundChrome) {
                            AppleLibraryRoundToolbarActions(
                                hazeState = hazeState,
                                showCreate = appleLibraryLandingChrome || applePlaylistCategoryChrome,
                                onCreate = {
                                    editingSmartPlaylistId = null
                                    editingNormalPlaylistId = null
                                    showSmartPlaylistBuilder = true
                                },
                                showCategoryFilters = appleLibraryCategoryChrome,
                                unifiedControls = unifiedControls,
                                showPlaylistFilters = applePlaylistCategoryChrome,
                                onPlaylistFilters = { playlistLibraryOptionsMenu = true },
                                showDownloadFilters = appleDownloadsChrome,
                                onDownloadFilters = { folderMenuOpen = true },
                                onDownloadAnchor = { folderMenuAnchor = it },
                                exploreRoot = appleExploreRootChrome || appleExploreGenreChrome,
                                rootExpanded = rootSettingsOverflowOpen,
                                onRootOpen = { rootSettingsOverflowOpen = true },
                                onRootAnchor = { rootSettingsOverflowAnchor = it },
                            )
                        } else {
                        UnifiedLibraryRouteToolbar(
                            recentPage = toolbarOwner == NativeTopBarRouteOwner.RECENT_ADDITIONS,
                            settingsOpen = showSettings,
                            otherDetailOpen = detail != null,
                            recentSearching = recentSearching,
                            onRecentSearch = { recentSearching = !recentSearching },
                            recentControls = recentControls,
                            category = unifiedLibraryCategory.takeIf {
                                toolbarOwner == NativeTopBarRouteOwner.UNIFIED_LIBRARY
                            },
                            detailOpen = unifiedLibraryDetailOpen,
                            nestedAlbumOpen = unifiedLibraryNestedAlbumOpen,
                            unifiedSearching = unifiedLibrarySearching,
                            onUnifiedSearch = {
                                unifiedLibrarySearching = !unifiedLibrarySearching
                            },
                            unifiedControls = unifiedControls,
                            albumUi = unifiedAlbumUi,
                            detailMenuActiveType = unifiedDetailMenuActiveType,
                            onDetailOverflowAnchor = { unifiedDetailOverflowAnchor = it },
                            albumRatingSelection = unifiedAlbumRatingSelection,
                        )
                        if (toolbarOwner == NativeTopBarRouteOwner.PUBLIC_PLAYLIST &&
                            openedPublicPlaylist != null && !showSettings && !showAccountScrobbling) {
                            NativePublicPlaylistTopBarActions(
                                playlist = openedPublicPlaylist!!,
                                searching = publicPlaylistSearching,
                                onToggleSearch = {
                                    publicPlaylistSearching = !publicPlaylistSearching
                                    if (!publicPlaylistSearching) publicPlaylistQuery = ""
                                },
                                sort = publicPlaylistSort,
                                onSort = { publicPlaylistSort = it },
                                sortOpen = publicPlaylistSortOpen,
                                optionsOpen = publicPlaylistOptionsOpen,
                                onShowSort = { publicPlaylistSortOpen = true },
                                onShowOptions = { publicPlaylistOptionsOpen = true },
                                onOverflowAnchor = { publicPlaylistOverflowAnchor = it },
                                onSortDismiss = { publicPlaylistSortOpen = false },
                                onOptionsDismiss = { publicPlaylistOptionsOpen = false },
                            )
                        }
                        if (toolbarOwner == NativeTopBarRouteOwner.PLAYLIST_LIBRARY &&
                            !showSettings && !showAccountScrobbling) {
                            CanonicalPlaylistToolbarActions(
                                hasDetail = openedCanonicalPlaylist != null,
                                ratingTarget = openedCanonicalPlaylist?.id?.let {
                                    com.music.aria.ui.screens.canonicalOwnedPlaylistRatingTarget(it)
                                },
                                showCreate = com.music.aria.ui.screens.showPlaylistHeaderCreateAction(
                                    playlistLibraryCount,
                                ),
                                searching = if (openedCanonicalPlaylist == null)
                                    playlistLibrarySearching else playlistDetailSearching,
                                onCreate = {
                                    com.music.aria.diagnostics.Diagnostics.event(
                                        category = com.music.aria.diagnostics.DiagnosticCategory.UI,
                                        name = "playlist_create_requested",
                                        metadata = mapOf("origin" to "toolbar"),
                                    )
                                    editingSmartPlaylistId = null
                                    editingNormalPlaylistId = null
                                    showSmartPlaylistBuilder = true
                                },
                                onSearch = {
                                    if (openedCanonicalPlaylist == null) {
                                        playlistLibrarySearching = !playlistLibrarySearching
                                        if (!playlistLibrarySearching) playlistLibraryQuery = ""
                                    } else {
                                        playlistDetailSearching = !playlistDetailSearching
                                        if (!playlistDetailSearching) playlistDetailQuery = ""
                                    }
                                },
                                onSortOrFilter = {
                                    if (openedCanonicalPlaylist == null) playlistLibraryOptionsMenu = true
                                    else playlistDetailSortMenu = true
                                },
                                onSortAnchor = { playlistSortOrFilterAnchor = it },
                                onOverflowAnchor = { playlistOverflowAnchor = it },
                                onOverflow = {
                                    if (openedCanonicalPlaylist == null) playlistLibrarySortMenu = true
                                    else playlistDetailOptionsMenu = true
                                },
                                overflowExpanded = if (openedCanonicalPlaylist == null)
                                    playlistLibrarySortMenu else playlistDetailOptionsMenu,
                            )
                        }
                        if (showListenTogether) {
                            ListenTogetherLatencyBadge(partyServerStatus)
                        }
                        // Only worth surfacing where there's room for it and it won't
                        // be mistaken for a per-page action — Home, at rest.
                        if (!showSettings && !showAccountScrobbling && !showSources && !showListenTogether && !showEqualizer &&
                            detail == null && openedPublicPlaylist == null &&
                            selectedTab == TAB_HOME
                        ) {
                            updateNotice?.let { update ->
                                NativeUpdateTopBarAction(update.version) {
                                    showUpdateDialog = true
                                }
                            }
                        }
                        if (!showSettings && !showAccountScrobbling &&
                            toolbarOwner != NativeTopBarRouteOwner.PLAYLIST_LIBRARY &&
                            toolbarOwner != NativeTopBarRouteOwner.PUBLIC_PLAYLIST) {
                            // Left of the account photo, and only on a Library
                            // "Show all" grid — the same control the Downloads
                            // folder offers (see `LocalSearchField`), adapted to
                            // the one thing a playlist or album card carries: a
                            // title.
                            if (libraryShowAll != null && detail == null) {
                                NativeLibraryTopBarSortAction(
                                    expanded = librarySortMenuOpen,
                                    current = librarySort,
                                    onOpen = { librarySortMenuOpen = true },
                                    onClose = { librarySortMenuOpen = false },
                                    onChange = { selected ->
                                        AppSettings.setLibrarySort(selected)
                                        librarySortMenuOpen = false
                                    },
                                )
                            }
                            // Sort, only on an album or playlist page or a device
                            // folder — an artist page has no single track list to
                            // reorder. A folder's opens its own menu: its sort
                            // orders, and list or grid for its tabs.
                            //
                            // Search and the overflow flank it, as the share and
                            // "…" pair do on Apple Music's album page: the header
                            // below is left with just the sleeve, the title and
                            // Shuffle / Play / Add.
                            val sourceOwnedAppleAlbum = detail == null &&
                                (if (pageRouteKey.startsWith("discogs:"))
                                    discogsNativeVisual?.page?.type == BrowseType.ALBUM
                                else appleSharedVisual?.page?.type == BrowseType.ALBUM ||
                                    (pageRouteKey.startsWith("apple_music_web:") && appleSharedVisual?.page?.type == BrowseType.PLAYLIST))
                            val toolbarAlbum = detail ?: if (pageRouteKey.startsWith("discogs:"))
                                discogsNativeVisual?.page else appleSharedVisual?.page
                            if (toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL &&
                                (isReleaseDetail || isLocalDetail || sourceOwnedAppleAlbum) &&
                                toolbarAlbum != null) {
                                val releaseSongs = (toolbarAlbum.songs as? UiState.Success)?.data.orEmpty()
                                NativeDetailAlbumTopBarActions(
                                    isReleaseDetail = isReleaseDetail || sourceOwnedAppleAlbum,
                                    isLocalDetail = isLocalDetail,
                                    browseId = toolbarAlbum.browseId,
                                    title = toolbarAlbum.title,
                                    subtitle = toolbarAlbum.subtitle.orEmpty(),
                                    thumbnailUrl = toolbarAlbum.thumbnailUrl,
                                    plateTint = if (sourceOwnedAppleAlbum)
                                        appleDetailPalette.elevated else detailPalette.elevated,
                                    songs = releaseSongs,
                                    searching = detailSearching,
                                    onToggleSearch = { detailSearching = !detailSearching },
                                    onSort = {
                                        if (isLocalDetail) folderMenuOpen = true
                                        else songSortMenuOpen = true
                                    },
                                    onSortAnchor = { bounds ->
                                        detailSortMenuAnchor = bounds
                                        if (isLocalDetail) folderMenuAnchor = bounds
                                    },
                                    catalogOverflowExpanded = if (sourceOwnedAppleAlbum)
                                        providerDetailOverflowOpen else catalogAlbumOverflowOpen,
                                    localOverflowExpanded = shouldAnchorNativeAlbumOverflow(
                                        browseActions, toolbarAlbum.browseId, browseMenuOrigin != null,
                                    ),
                                    onOpenCatalogOverflow = {
                                        if (sourceOwnedAppleAlbum) {
                                            providerShelfHeld.dismiss()
                                            providerDetailOverflowOpen = true
                                        } else catalogAlbumOverflowOpen = true
                                    },
                                    onCatalogOverflowAnchor = { catalogAlbumOverflowAnchor = it },
                                    onDismissCatalogOverflow = {
                                        if (sourceOwnedAppleAlbum) providerDetailOverflowOpen = false
                                        else catalogAlbumOverflowOpen = false
                                    },
                                    onAlbumActions = {
                                        if (sourceOwnedAppleAlbum) {
                                            providerShelfHeld.dismiss()
                                            providerDetailOverflowOpen = true
                                        } else browseActions = BrowseTarget(
                                            browseId = toolbarAlbum.browseId,
                                            title = toolbarAlbum.title,
                                            subtitle = toolbarAlbum.subtitle,
                                            thumbnailUrl = toolbarAlbum.thumbnailUrl,
                                            type = toolbarAlbum.type,
                                            songs = releaseSongs.sortedForDetail(songSort).map { song ->
                                                if (toolbarAlbum.type == BrowseType.ALBUM)
                                                    song.copy(albumName = song.albumName ?: toolbarAlbum.title)
                                                else song
                                            },
                                            fromCard = false,
                                            downloadId = downloadIdFor(toolbarAlbum.browseId),
                                        )
                                    },
                                )
                            }
                            // Artist details share the album/playlist frosted overflow.
                            // Preserve their existing BrowseActionsSheet commands instead
                            // of showing the legacy full-screen action sheet.
                            if (toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL &&
                                visualDetail?.type == BrowseType.ARTIST &&
                                detailActiveShelf == null) {
                                val currentArtist = visualDetail
                                val appleArtist = detail == null &&
                                    (appleSharedVisual?.page?.browseId == currentArtist.browseId ||
                                        discogsNativeVisual?.page?.browseId == currentArtist.browseId)
                                Box(Modifier.onGloballyPositioned {
                                    catalogAlbumOverflowAnchor = nativeMenuAnchorBounds(it)
                                }) {
                                    NativeCollectionOverflowAction(
                                        contentDescription = "Opções do artista",
                                        expanded = if (appleArtist) providerDetailOverflowOpen
                                            else shouldAnchorNativeAlbumOverflow(
                                                browseActions, currentArtist.browseId,
                                                browseMenuOrigin != null,
                                            ),
                                        onClick = {
                                            browseMenuOrigin = null
                                            if (appleArtist) {
                                                providerShelfHeld.dismiss()
                                                providerDetailOverflowOpen = true
                                            } else browseActions = BrowseTarget(
                                                browseId = currentArtist.browseId,
                                                title = currentArtist.title,
                                                subtitle = currentArtist.subtitle,
                                                thumbnailUrl = currentArtist.thumbnailUrl,
                                                type = BrowseType.ARTIST,
                                                fromCard = false,
                                            )
                                        },
                                    )
                                }
                            }
                            // Left of the account photo, and only there while
                            // there is a batch to report on — see
                            // [TopBarDownloadButton], which decides that for
                            // itself rather than being told.
                            if (unifiedLibraryCategory == null && !appleSearchRootChrome) {
                                TopBarDownloadButton(onClick = { showDownloadManager = true })
                            }
                            // Not on a release page, whose pill already carries
                            // three of its own controls — Apple Music leaves the
                            // profile off its album pages too.
                            if (!appleSearchRootChrome && !isReleaseDetail &&
                                !(toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL &&
                                    (visualDetail?.type == BrowseType.ALBUM ||
                                        (pageRouteKey.startsWith("apple_music_web:") && visualDetail?.type == BrowseType.PLAYLIST)) &&
                                    appleSharedVisual?.page?.browseId == visualDetail.browseId) &&
                                !(toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL &&
                                    visualDetail?.type == BrowseType.ARTIST &&
                                    detailActiveShelf == null) &&
                                openedPublicPlaylist == null &&
                                !shouldUseUnifiedAlbumDetailToolbar(
                                    unifiedLibraryCategory, unifiedLibraryDetailOpen,
                                    unifiedLibraryNestedAlbumOpen,
                                ) && !shouldUseUnifiedArtistDetailToolbar(
                                    unifiedLibraryCategory, unifiedLibraryDetailOpen,
                                    unifiedLibraryNestedAlbumOpen,
                                )
                            ) Box(Modifier.onGloballyPositioned {
                                rootSettingsOverflowAnchor = nativeMenuAnchorBounds(it)
                            }) {
                                TopBarAccountButton(
                                    account = account,
                                    // All Settings-only launchers use the same
                                    // frosted host as the artist toolbar.
                                    onClick = { showSettings = true },
                                    hazeState = hazeState,
                                    hostedExpanded = rootSettingsOverflowOpen,
                                    onShowHostedMenu = { rootSettingsOverflowOpen = true },
                                )
                            }
                        }
                        }
                    },
                )

                // Drawn before the bars so their own glass reads on top of it.
                BottomFadeScrim(
                    withMiniPlayer = player.song != null,
                    // Not the wash: by the foot of the screen the page has finished
                    // easing out of it and into this, so this is what is actually
                    // under the tab bar.
                    pageColor = chromePageColor,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )

                // Whichever bar is drawing reports its height here, for the
                // guard to read at layout — never in composition, see the guard.
                val floatingBarsHeight = remember { mutableIntStateOf(0) }
                FloatingBarsTapGuard(
                    barsHeight = { floatingBarsHeight.intValue },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )

                // A root-tab tap must win over ALL remembered pushed routes,
                // including a tap while a category of this SAME tab is open.
                // Previously only some Library layers were cleared: Recent
                // Additions, public playlists and secondary pages could keep
                // winning pageRouteKey after selectedTab changed, making the
                // navigation capsule appear unresponsive until several Backs.
                //
                // Keep per-tab scroll, sort, source and query preferences; only
                // close transient navigation destinations and their overlays.
                // One callback is shared by both bottom-bar implementations.
                val onTabSelected: (Int) -> Unit = { index ->
                    val startingTab = selectedTab
                    dispatchRootTabSelection(
                        index = index,
                        dismissPushedPages = {
                    viewModel.clearDetail()
                    viewModel.closeMoodGenre()
                    detailActiveShelf = null
                    catalogExpandedShelf = null
                    rediscoveryRecordingId = null
                    communityMetadataRecording = null
                    showCanonicalMyRatings = false
                    openedPublicPlaylist = null
                    publicPlaylistSearching = false
                    publicPlaylistSortOpen = false
                    publicPlaylistOptionsOpen = false
                    genreNavigation.clear()

                    // All Library routes, whether entered from a category,
                    // pinned entity, recent additions or a playlist detail.
                    libraryShowAll = null
                    showAllLocalRecentAdditions = false
                    unifiedLibraryCategory = null
                    unifiedLibraryDetailOpen = false
                    unifiedLibraryNestedAlbumOpen = false
                    unifiedLibraryBackToken = 0
                    pinnedLibraryRequest = null
                    showPlaylistLibrary = false
                    openedCanonicalPlaylist = null
                    pinnedPlaylistRequest = null
                    showSmartPlaylistBuilder = false
                    editingSmartPlaylistId = null
                    editingNormalPlaylistId = null
                    startNormalPlaylistSongPicker = false
                    playlistLibrarySortMenu = false
                    playlistLibraryOptionsMenu = false
                    playlistDetailSortMenu = false
                    playlistDetailOptionsMenu = false
                    librarySortMenuOpen = false

                    // Settings, Replay and external screens are also pushed
                    // routes, never owners of the bottom tabs. Modal alerts
                    // still own their own Back/dismiss until the user closes
                    // them; this only applies after a real tab tap arrives.
                    showSpotify = false
                    showDiscord = false
                    showHistory = false
                    showSettings = false
                    settingsSection = null
                    settingsSubScreen = null
                    showAccountScrobbling = false
                    showSources = false
                    showListenTogether = false
                    showEqualizer = false
                    showReplay = false
                    replayStory = null
                    showReplayShare = false
                    rootSettingsOverflowOpen = false

                    // Keep the navigation capsule and view-model destination
                    // consistent: dismissal precedes the selected tab write.
                        },
                        activateRoot = { target -> selectedTab = target },
                        focusFreshSearch = {
                            // A deliberate re-tap starts a new search. Returning from
                            // another tab resumes an existing query and its position.
                            if (startingTab == TAB_SEARCH || viewModel.query.value.isBlank()) {
                                viewModel.onQueryChange("")
                                searchFocusRequested = true
                            }
                        },
                    )
                }

                // Screenshot-matched experiment: two independent Apple Music
                // capsules on all devices, including those supporting liquid glass.
                // Radio is a disabled visual slot, not an additional route.
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .widthIn(max = FLOATING_BAR_MAX_WIDTH)
                        .fillMaxWidth()
                        .onSizeChanged { floatingBarsHeight.intValue = it.height },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    QueueActionNoticeHost(queueNotice)
                    recoveryNotice?.let { notice ->
                        PlaybackRecoveryBanner(
                            notice = notice,
                            onRetry = { controller?.retryCanonicalFailure(notice.entryId) },
                            onDismiss = { PlaybackRecoveryNotices.dismiss(notice.entryId) },
                            retryEnabled = controller != null && !controlsLocked,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        )
                    }
                    // Keep the last real song for the exit animation. An
                    // AnimatedVisibility child reading only player.song would
                    // disappear immediately when song becomes null.
                    val lastMiniSong = remember { mutableStateOf<Song?>(null) }
                    LaunchedEffect(player.song) {
                        if (player.song != null) lastMiniSong.value = player.song
                    }
                    val displayedMiniSong = player.song ?: lastMiniSong.value
                    AnimatedVisibility(
                        visible = player.song != null,
                        enter = if (reducePlayerMotion) EnterTransition.None else
                            fadeIn(tween(AppleMusicChromeMotion.miniAppearMillis)) + slideInVertically(
                                animationSpec = tween(AppleMusicChromeMotion.miniAppearMillis),
                                initialOffsetY = { it / 4 },
                            ),
                        exit = if (reducePlayerMotion) ExitTransition.None else
                            fadeOut(tween(AppleMusicChromeMotion.miniDisappearMillis)) + slideOutVertically(
                                animationSpec = tween(AppleMusicChromeMotion.miniDisappearMillis),
                                targetOffsetY = { it / 4 },
                            ),
                    ) {
                        displayedMiniSong?.let { song ->
                            Column {
                                AppleMusicMiniPlayer(
                                    song = song,
                                    isPlaying = player.isPlaying,
                                    isLoading = playPauseBusy,
                                    hazeState = hazeState,
                                    onPlayPause = { togglePlayPause() },
                                    onNext = { controller?.seekToNextMediaItem() },
                                    onPrevious = { controller?.seekToPrevious() },
                                    onExpand = if (reducePlayerMotion) {
                                        { showNowPlaying = true }
                                    } else {
                                        playerSheetMotion::open
                                    },
                                    controlsLocked = controlsLocked,
                                    onBlockedControl = showHostOnlyNotice,
                                    dock = activeDock,
                                    pull = playerSheetMotion.takeIf { !reducePlayerMotion },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                    }
                    AppleMusicBottomBar(
                        tabs = tabs,
                        selectedIndex = selectedTab,
                        hazeState = hazeState,
                        onTabSelected = onTabSelected,
                    )
                }
            }

        }

        val playerRaised = showNowPlaying && playerSong != null

        // ---- Now Playing ----
        if (playerRaised) {
            // What rememberModalBottomSheetState builds, but able to start open,
            // and with every hide routed through [playerSheetMotion] — a drag
            // released low, a back press, a tap on the scrim. Refused here and
            // carried out there, on a curve slow enough to watch the artwork
            // fly home on, rather than on the sheet's own.
            val sheetDensity = LocalDensity.current
            val confirmSheetValue: (SheetValue) -> Boolean = { value ->
                // Read when asked, not when the sheet was made: the setting
                // can change while the player is up.
                if (value == SheetValue.Hidden && !reducePlayerMotion) {
                    playerSheetMotion.close()
                    false
                } else {
                    true
                }
            }
            val nowPlayingSheetState = rememberSaveable(
                saver = SheetState.Saver(
                    skipPartiallyExpanded = true,
                    confirmValueChange = confirmSheetValue,
                    density = sheetDensity,
                    skipHiddenState = false,
                ),
            ) {
                SheetState(
                    skipPartiallyExpanded = true,
                    density = sheetDensity,
                    // Already open when the app is the one raising it: its
                    // content is held down, and slid up, by the motion.
                    initialValue = if (playerSheetMotion.holding) SheetValue.Expanded else SheetValue.Hidden,
                    confirmValueChange = confirmSheetValue,
                )
            }
            DisposableEffect(nowPlayingSheetState) {
                playerSheetMotion.sheet = nowPlayingSheetState
                playerDock.sheetOffset = playerSheetMotion::position
                onDispose {
                    playerDock.sheetOffset = null
                    playerSheetMotion.onSheetGone()
                }
            }
            ModalBottomSheet(
                onDismissRequest = { showNowPlaying = false },
                sheetState = nowPlayingSheetState,
                // None of M3's: it follows the sheet's own animation, which is
                // no longer what moves the player. The player draws its own,
                // off where the player actually is — see the content below.
                scrimColor = if (reducePlayerMotion) BottomSheetDefaults.ScrimColor else Color.Transparent,
                // The player fills the screen and paints its own background to
                // the very top, so the sheet's default 28.dp top corners would
                // only cut two notches out of the artwork behind the status bar.
                // Square, and not clipped along its top — see [PlayerSheetShape].
                shape = PlayerSheetShape,
                containerColor = Color.Transparent,
                dragHandle = null,
                contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
                // M3 caps a bottom sheet at [BottomSheetDefaults.SheetMaxWidth]
                // (640.dp) and centres it once the window is wider than that —
                // built for a sheet that's meant to look like a sheet next to
                // visible content either side. This one is the whole player;
                // capped at 640dp on a tablet it renders as a narrow card with
                // the page it's supposed to be covering visible down both
                // sides. Unspecified opts out of the cap entirely, so the
                // sheet always spans the full window this app draws it for.
                sheetMaxWidth = Dp.Unspecified,
                // Back is the app's to carry out, like every other close — see
                // the handler below. Left to M3, a back press is the one close
                // that never asks `confirmValueChange`: the sheet hides itself
                // straight away on its own curve, then the window leaves on its
                // exit animation with the artwork still drawn in it.
                properties = ModalBottomSheetProperties(shouldDismissOnBackPress = reducePlayerMotion),
            ) {
                // With M3's own back off, the dialog's dispatcher ends here.
                // Composed ahead of the player, so the player's own handlers —
                // the lyrics and the queue putting themselves away first — are
                // newer and are asked before this one.
                BackHandler(enabled = !reducePlayerMotion) { playerSheetMotion.close() }
                // Keeps a sheet still "settling" after a lyrics or queue
                // scroll from taking the next touch meant for that list.
                // See [PlayerSheetMotion.attachWindow].
                val sheetWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
                DisposableEffect(sheetWindow, reducePlayerMotion) {
                    if (!reducePlayerMotion) playerSheetMotion.attachWindow(sheetWindow)
                    onDispose { }
                }
                Box(
                    Modifier
                        // Where the app is holding the player, if it is — see
                        // [PlayerSheetMotion.contentOffsetPx]. Placement only.
                        .offset { IntOffset(0, playerSheetMotion.contentOffsetPx()) }
                        // The dim behind the player, from the window's top to
                        // its bottom whatever the player's offset, and as deep
                        // as the player is open.
                        .drawBehind {
                            val open = playerDock.openFraction()
                            // Not at all under a portrait player that is fully up:
                            // its own background is opaque, and a full-screen
                            // blend behind it is paid on every frame the window
                            // draws for nothing anyone can see.
                            if (!reducePlayerMotion && open > 0f && !(open >= 1f && playerDock.attached)) {
                                val top = playerSheetMotion.position().takeUnless { it.isNaN() } ?: 0f
                                drawRect(
                                    color = Color.Black.copy(alpha = PLAYER_SCRIM_ALPHA * open),
                                    topLeft = Offset(0f, -top.toInt().toFloat()),
                                    size = Size(size.width, size.height),
                                )
                            }
                        }
                        .guardSheetFromContentTouches(nowPlayingSheetState)
                        // The sheet fills the window, so its height is the
                        // whole of its travel: hidden sits that far down.
                        .onSizeChanged {
                            playerDock.sheetTravel = it.height.toFloat()
                            playerSheetMotion.laidOut = true
                        },
                ) {
                    CompositionLocalProvider(LocalPlayerDock provides activeDock) {
                        nowPlaying(playerSong)
                    }
                }
            }
        }

        // ---- Replay stories ----
        // Mounted out here rather than inside the pane above, because a story
        // covers the window: on a tablet the page is only the left half of the
        // row, and a story laid out inside it would run alongside the player
        // instead of over it.
        replayStory?.let { start ->
            replay.summary?.takeUnless { it.isEmpty }?.let { summary ->
                ReplayStories(
                    summary = summary,
                    start = start,
                    onClose = { replayStory = null },
                    onShare = { card ->
                        replaySharePage = card
                        showReplayShare = true
                    },
                    paused = showReplayShare,
                )
            }
        }

        // ---- Share the Replay ----
        if (showReplayShare) {
            replay.summary?.takeUnless { it.isEmpty }?.let { summary ->
                ModalBottomSheet(
                    onDismissRequest = { showReplayShare = false },
                    // Straight to full height. The sheet is a picture and two
                    // buttons, and half-open it showed the picture with both
                    // buttons below the fold — a sheet whose only two controls
                    // need a drag to reach.
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                    containerColor = MaterialTheme.colorScheme.background,
                ) {
                    ReplayShareSheet(
                        summary = summary,
                        holder = account?.name.orEmpty(),
                        memberSince = replay.memberSince,
                        page = replaySharePage,
                        onDismiss = { showReplayShare = false },
                    )
                }
            }
        }

        // Keep contextual menus and playlist sheets in a separate Compose
        // lambda, so AriaApp's JVM method stays below the 64 KiB limit.
        val contextualActionOverlays: @Composable () -> Unit = {
            // Menus must live at the window's top layer rather than inside a
            // 40dp toolbar Box. The same Haze source then samples the real page.
            detail?.takeIf {
                toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL &&
                    (it.browseId.startsWith("catalog:RELEASE:") ||
                    it.browseId.startsWith("catalog:RELEASE_GROUP:"))
            }?.let { catalogDetail ->
                com.music.aria.ui.screens.CanonicalCatalogReleaseOverflowMenu(
                    browseId = catalogDetail.browseId,
                    title = catalogDetail.title,
                    subtitle = catalogDetail.subtitle.orEmpty(),
                    cover = catalogDetail.thumbnailUrl,
                    expanded = catalogAlbumOverflowOpen,
                    onDismiss = { catalogAlbumOverflowOpen = false },
                    hazeState = hazeState,
                    anchorBounds = catalogAlbumOverflowAnchor,
                    isCurrent = {
                        !showSettings && viewModel.detailStack.value.lastOrNull()?.browseId == catalogDetail.browseId &&
                            viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed()
                    },
                    onSettings = {
                        catalogAlbumOverflowOpen = false
                        showSettings = true
                    },
                )
            }
            // One shared metadata menu for the active provider detail. Keep
            // it mounted after dismissal so the local rating editor survives.
            val sharedProviderRoot = if (toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL)
                com.music.aria.ui.providerOverflowPage(
                    pageRouteKey, detail?.browseId, appleNativeRouteKey, discogsBrowseId,
                    appleSharedVisual?.page, discogsNativeVisual?.page,
                    nativeProviderState.amsReadAllowed, appleReadAllowed, discogsReadAllowed,
                ) else null
            sharedProviderRoot?.let { source ->
                val ams = source.browseId.startsWith("apple_music_web:")
                val sourceUrl = if (ams) appleSharedVisual?.sourceStoreUrl
                    else when (appleNativeKind) {
                        AppleNativeDetailKind.ARTIST -> appleArtistNavigation?.appleStoreUrl
                        AppleNativeDetailKind.ALBUM ->
                            (appleAlbumDetail as? UiState.Success)?.data?.appleStoreUrl
                                ?: appleAlbumNavigation?.appleStoreUrl
                        else -> null
                    }
                val overflowAdmission = com.music.aria.ui.rememberProviderOverflowAdmission(
                    viewModel, source.browseId,
                )
                com.music.aria.ui.screens.CanonicalCatalogReleaseOverflowMenu(
                    browseId = source.browseId,
                    title = source.title,
                    subtitle = source.subtitle.orEmpty(),
                    cover = source.thumbnailUrl,
                    sourceStoreUrl = sourceUrl,
                    loadAmsLabels = if (ams) ({ viewModel.loadAmsCollectionLabels(source.browseId) }) else null,
                    isCurrent = overflowAdmission,
                    expanded = providerDetailOverflowOpen,
                    onDismiss = { providerDetailOverflowOpen = false },
                    hazeState = hazeState,
                    anchorBounds = catalogAlbumOverflowAnchor,
                    onSettings = { providerDetailOverflowOpen = false; showSettings = true },
                )
            }
            // The route can change without a new detail ID (e.g. Settings).
            // Do not let a retained card or expanded flag follow that route.
            LaunchedEffect(pageRouteKey) {
                providerDetailOverflowOpen = false
                providerShelfHeld.dismiss()
            }
            openedPublicPlaylist?.takeIf {
                toolbarOwner == NativeTopBarRouteOwner.PUBLIC_PLAYLIST
            }?.let { publicPlaylist ->
                com.music.aria.ui.screens.CanonicalPublicPlaylistOverflowMenu(
                    playlist = publicPlaylist,
                    expanded = publicPlaylistOptionsOpen,
                    onDismiss = { publicPlaylistOptionsOpen = false },
                    hazeState = hazeState,
                    anchorBounds = publicPlaylistOverflowAnchor,
                    onSettings = {
                        publicPlaylistOptionsOpen = false
                        showSettings = true
                    },
                )
            }
            // ---- Album / playlist detail ----
            // ---- Long-press track actions ----
            // One body for both presentations of the track menu: the sheet the ⋮
            // and the player open, and the popup a held row lifts into. Every
            // callback below is the same in either; only the frame differs.
            val songMenuBody: @Composable (Song, SongActionsPresentation) -> Unit = { song, presentation ->
                // Set by whoever opened it — see [menuFromPlayer]. It cannot be
                // read off the player's own visibility any more, because on a
                // tablet the player is visible whatever the menu was opened from.
                val fromPlayer = menuFromPlayer
                val fromAppleQueue = shouldUseAppleQueueSongActions(fromPlayer, menuFromAppleQueue)
                val verifiedMenuAlbum by produceState<String?>(
                    initialValue = null, key1 = song, key2 = fromAppleQueue,
                ) {
                    value = if (!fromAppleQueue) null else try {
                        com.music.aria.ui.components.verifiedPlayerAlbumTitle(context, song)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                val verifiedAlbumRoute by produceState<String?>(
                    initialValue = null, key1 = song,
                ) {
                    value = if (fromPlayer) null else try {
                        com.music.aria.ui.components.verifiedPlayerAlbumCatalogRoute(context, song)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                val sourceOwnedAlbum by produceState<
                    com.music.aria.ui.screens.SourceOwnedAlbumEvidence?
                >(initialValue = null, key1 = song) {
                    value = if (fromPlayer) null else try {
                        com.music.aria.ui.components.verifiedPlayerSourceOwnedAlbum(context, song)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                val sourceOwnedArtist by produceState<
                    com.music.aria.ui.components.SourceOwnedArtistEvidence?
                >(initialValue = null, key1 = song) {
                    value = try {
                        com.music.aria.ui.components.verifiedPlayerSourceOwnedArtist(context, song)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                val share: () -> Unit = {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, musicOnlyShareText(song.title, song.artist))
                    }
                    context.startActivity(Intent.createChooser(sendIntent, song.title))
                    songActions = null
                }
                // Navigating has to take the player down with the sheet, or the
                // page it opens lands behind a still-covering player.
                // The track's cover stands in for an album's, but never for an
                // artist's picture — that page loads its own.
                val openPage: (String, String, String, BrowseType) -> Unit = { id, title, sub, type ->
                    songActions = null
                    dismissPlayer()
                    val art = song.thumbnailUrl.takeUnless { type == BrowseType.ARTIST }
                    viewModel.openDetail(id, title, sub, art, type)
                }
                // "Remove from this playlist" is only a sentence on a playlist
                // page the account can actually edit, and only for a row that
                // carries the per-entry id a removal is expressed in.
                val editable = viewModel.editablePlaylist(detail?.browseId)
                    ?.takeIf { !fromPlayer && song.setVideoId != null }
                SongActionsSheet(
                    song = song,
                    presentation = presentation,
                    preloadedArtworkModel = if (fromPlayer) {
                        com.music.aria.ui.player.preloadedMenuArtworkFor(
                            song, openedPlayerArtwork?.first, openedPlayerArtwork?.second,
                        )
                    } else null,
                    signedIn = signedIn,
                    appleQueuePlayerMenu = fromAppleQueue,
                    // A proven provider-owned/Apple artist opens directly.
                    // If the recording lacks a verified artist identity, the
                    // menu still offers a clearly labelled search in the
                    // appropriate local/catalog source, never a fake route.
                    onFindArtist = song.artist.takeIf { name ->
                        com.music.aria.ui.components.shouldOfferFallbackArtistSearch(
                            song.localUri, name,
                        )
                    }?.let { name ->
                        {
                            songActions = null
                            dismissPlayer()
                            selectedTab = TAB_SEARCH
                            viewModel.setSearchSource(
                                if (song.localUri != null) SearchSource.LIBRARY else SearchSource.CANONICAL,
                            )
                            viewModel.searchFor(name)
                        }
                    },
                    onOpenAppleArtist = com.music.aria.ui.components.verifiedAppleArtistBrowseRoute(
                        song.artistId,
                    )?.let { route ->
                        { openPage(route, song.artist, context.getString(R.string.artist), BrowseType.ARTIST) }
                    },
                    verifiedAlbumTitle = verifiedMenuAlbum,
                    onOpenPlayerAlbum = if (fromPlayer) ({
                        openPlayerAlbum(song) {
                            songActions?.let { live ->
                                live.queueEntryId == song.queueEntryId && live.videoId == song.videoId &&
                                    live.catalogRecordingSourceId == song.catalogRecordingSourceId
                            } == true
                        }
                    }) else null,
                    verifiedCanonicalAlbumRoute = verifiedAlbumRoute,
                    onOpenSourceOwnedAlbum = sourceOwnedAlbum?.let { album ->
                        {
                            songActions = null
                            dismissPlayer()
                            // Preserve the proven source. A Navidrome release
                            // must open using its own assets, not another server
                            // or a public MusicBrainz edition with the same title.
                            viewModel.clearDetail()
                            openedPublicPlaylist = null
                            showAllLocalRecentAdditions = false
                            libraryShowAll = null
                            showReplay = false
                            settingsSubScreen = null
                            showSettings = false
                            selectedTab = TAB_LIBRARY
                            unifiedControls.sourceKey = album.providerKey
                            unifiedControls.stars = null
                            pinnedLibraryRequest =
                                com.music.aria.ui.screens.CanonicalLibraryPin(
                                    com.music.aria.ui.screens.CanonicalLibrarySelection(
                                        com.music.aria.ui.screens.CanonicalLibraryEntityType.ALBUM,
                                        album.releaseId,
                                    ),
                                    album.title,
                                    album.artist,
                                )
                            unifiedLibrarySearching = false
                            unifiedLibraryBackToken = 0
                            unifiedLibraryCategory =
                                com.music.aria.data.listening.CanonicalSmartFilterContext.ALBUMS
                        }
                    },
                    onOpenSourceOwnedArtist = sourceOwnedArtist?.let { artist ->
                        { openVerifiedPlayerArtistInLibrary(artist) }
                    },
                    onOpenCanonicalAlbum = { route ->
                        // A verified album need not be visible in the current
                        // MusicBrainz search/discovery shelf. The old
                        // openCanonicalNativeShelfItem() returned false in
                        // that case, making "Abrir álbum" silently do nothing.
                        openVerifiedCanonicalPlayerAlbum(
                            route = route,
                            albumName = verifiedMenuAlbum ?: song.albumName,
                            artist = song.artist,
                            fallbackAlbumTitle = context.getString(R.string.album),
                        ) { id, title, artist, type ->
                            songActions = null
                            dismissPlayer()
                            viewModel.openDetail(
                                browseId = id,
                                title = title,
                                subtitle = artist,
                                type = type,
                            )
                        }
                    },
                    // The player-wide star now owns rating edits.
                    // Other track-list menus retain the existing first-rating entry.
                    canonicalRatingContent = if (shouldShowRatingEditorInSongActions(fromPlayer)) {
                        ({ CanonicalSongMenuRating(song) })
                    } else null,
                    onPlayNext = { playNext(song); songActions = null },
                    onAddToQueue = { addToQueue(song); songActions = null },
                    onStartRadio = { startRadio(song); songActions = null },
                    // Stays open: the row it replaces itself with is the
                    // progress, and closing the sheet would hide the only
                    // answer to "did that work?".
                    onDownload = { downloadSong(song) },
                    // The other direction: a device file going up to the
                    // server. Closed first, unlike a download — progress and
                    // the summary notice live outside the sheet.
                    onUploadToWebDav =
                        if (com.music.aria.data.webdav.WebDavConfig.isConfigured(webdavUrl) &&
                            com.music.aria.data.webdav.WebDavUploads.isUploadable(song)
                        ) {
                            {
                                songActions = null
                                uploadToWebDav(listOf(song))
                            }
                        } else {
                            null
                        },
                    onPinToLibrary = if (fromAppleQueue) {
                        {
                            songActions = null
                            scope.launch {
                                // Same exact-asset resolver as canonical ratings. Never
                                // use legacy videoId, title or artist as a RecordingId.
                                val recordingId = try {
                                    withContext(Dispatchers.IO) {
                                        com.music.aria.ui.screens.CanonicalSongFeedbackTarget(
                                            com.music.aria.playback.androidCanonicalQueueResolver(context),
                                        ).recordingId(song)
                                    }
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    null
                                }
                                if (recordingId != null) {
                                    withContext(Dispatchers.IO) {
                                        com.music.aria.ui.screens.CanonicalLibraryPinRepository
                                            .get(context)
                                            .toggle(
                                                com.music.aria.ui.screens.CanonicalLibraryPin(
                                                    com.music.aria.ui.screens.CanonicalLibrarySelection(
                                                        com.music.aria.ui.screens.CanonicalLibraryEntityType.TRACK,
                                                        recordingId,
                                                    ),
                                                    song.title,
                                                    song.artist,
                                                ),
                                            )
                                    }
                                } else {
                                    Toast.makeText(
                                        context, "Faixa sem identidade canônica verificável",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        }
                    } else null,
                    onShareLyrics = if (fromAppleQueue && !song.isAudioPreview && player.song?.isAudioPreview != true) {
                        {
                            songActions = null
                            playerShareLyricsRequestToken++
                        }
                    } else null,
                    onAddToPlaylist = {
                        songActions = null
                        playlistTarget = song
                    },
                    onRemoveFromPlaylist = editable?.let {
                        {
                            songActions = null
                            viewModel.removeFromPlaylist(it.browseId, song)
                        }
                    },
                    onOpenAlbum = { id ->
                        openPage(
                            id,
                            song.albumName ?: song.title,
                            song.artist,
                            BrowseType.ALBUM,
                        )
                    },
                    onOpenArtist = { id ->
                        openPage(id, song.artist, context.getString(R.string.artist), BrowseType.ARTIST)
                    },
                    // Only the player's copy of a track is ever missing these
                    // and backfilling — a row opened from a list already has
                    // whatever ids it's ever going to have.
                    resolvingLinks = fromPlayer && linksLoading,
                    onShare = share,
                )
            }
            songActions?.takeIf { songMenuOrigin == null }?.let { song ->
                val applePlayerMenu = shouldUseAppleQueueSongActions(menuFromPlayer, menuFromAppleQueue)
                if (applePlayerMenu) {
                    // Unlike an ordinary track sheet, the player's menu must
                    // bloom beside the actual overflow puck in Now Playing.
                    // Its parent player is an M3 dialog: another dialog is used
                    // here so the popup always stays above that window.
                    com.music.aria.ui.components.PlayerAnchoredActionsMenu(
                        anchorBounds = playerMenuAnchor,
                        artworkUrl = song.thumbnailUrl,
                        hazeState = playerOverflowMenuHaze,
                        onDismiss = { songActions = null },
                    ) {
                        songMenuBody(song, SongActionsPresentation.Menu)
                    }
                } else {
                    ModalBottomSheet(
                        onDismissRequest = { songActions = null },
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
                        containerColor = Color.Transparent,
                        scrimColor = BottomSheetDefaults.ScrimColor,
                        dragHandle = null,
                    ) {
                        songMenuBody(song, SongActionsPresentation.Sheet)
                    }
                }
            }
            // Reserve the REAL floating chrome in all held-menu geometries.
            val heldChromeClearance = if (player.song != null) 154.dp else 96.dp
            // Drawn over everything, tab bar and mini player included, and kept
            // composed through its own exit — so it is not gated on songActions.
            HeldContextMenu(
                item = songActions,
                held = songMenuOrigin,
                hazeState = hazeState,
                bottomChromeClearance = heldChromeClearance,
                hostProvidesBlur = true,
                plateTint = detail?.let { detailPalette.elevated },
                onDismiss = { songActions = null },
                // A queue Song's albumId can be provider-local. Resolve its real
                // Recording → Release/ReleaseGroup relationship before navigating;
                // the same canonical route is used by the player overflow action.
                onPreviewClick = { song ->
                    songActions = null
                    scope.launch {
                        val opened = try {
                            openCanonicalHeldSongAlbum(
                                song = song,
                                resolveVerifiedRoute = { candidate ->
                                    com.music.aria.ui.components.verifiedPlayerAlbumCatalogRoute(
                                        context, candidate,
                                    )
                                },
                                fallbackAlbumTitle = context.getString(R.string.album),
                            ) { id, title, artist, type ->
                                dismissPlayer()
                                viewModel.openDetail(
                                    browseId = id,
                                    title = title,
                                    subtitle = artist,
                                    type = type,
                                )
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                        if (!opened) {
                            Toast.makeText(
                                context,
                                "Álbum sem vínculo canônico verificado",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
            ) { song ->
                songMenuBody(song, SongActionsPresentation.Menu)
            }
            // The shelf itself is nested in a scrolling Library. Host its
            // selected item above the whole window, not inside the shelf.
            HeldContextMenu(
                item = recentHeldRecording,
                held = recentHeldOrigin,
                hazeState = hazeState,
                bottomChromeClearance = heldChromeClearance,
                hostProvidesBlur = true,
                plateTint = detail?.let { detailPalette.elevated },
                onDismiss = {
                    recentHeldRecording = null
                    recentHeldOrigin = null
                },
                onPreviewClick = { row ->
                    recentHeldRecording = null
                    recentHeldOrigin = null
                    executeSmartCollection(
                        SmartCollectionActionSource.RecentLocalTrack(row.id),
                        CanonicalCollectionIntent.PLAY_NOW,
                    )
                },
            ) { row ->
                val selection = com.music.aria.ui.screens.CanonicalLibrarySelection(
                    com.music.aria.ui.screens.CanonicalLibraryEntityType.TRACK, row.id,
                )
                com.music.aria.ui.screens.CanonicalRecentHeldActions(
                    isPinned = recentLibraryPins.any { it.selection == selection },
                    onPlayNext = {
                        recentHeldRecording = null
                        recentHeldOrigin = null
                        executeSmartCollection(
                            SmartCollectionActionSource.RecentLocalTrack(row.id),
                            CanonicalCollectionIntent.ADD_NEXT,
                        )
                    },
                    onQueue = {
                        recentHeldRecording = null
                        recentHeldOrigin = null
                        executeSmartCollection(
                            SmartCollectionActionSource.RecentLocalTrack(row.id),
                            CanonicalCollectionIntent.ADD_TO_QUEUE,
                        )
                    },
                    onAddToPlaylist = {
                        recentHeldRecording = null
                        recentHeldOrigin = null
                        recentPlaylistTarget = row
                    },
                    onEditRating = {
                        recentHeldRecording = null
                        recentHeldOrigin = null
                        recentRatingTarget = row.id
                    },
                    onTogglePin = {
                        recentHeldRecording = null
                        recentHeldOrigin = null
                        recentPinRepository.toggle(
                            com.music.aria.ui.screens.CanonicalLibraryPin(
                                selection = selection, title = row.title, subtitle = row.artist,
                            ),
                        )
                    },
                )
            }

            recentPlaylistTarget?.let { row ->
                com.music.aria.ui.screens.CanonicalLibraryPlaylistPicker(
                    selection = listOf(com.music.aria.ui.screens.CanonicalLibrarySelection(
                        com.music.aria.ui.screens.CanonicalLibraryEntityType.TRACK, row.id,
                    )),
                    selectedSource = com.music.aria.data.catalog.CanonicalLocalLibrary
                        .LOCAL_MEDIASTORE_PROVIDER,
                    onDismiss = { recentPlaylistTarget = null },
                )
            }
            recentRatingTarget?.let { id ->
                com.music.aria.ui.screens.CanonicalRecordingRatingDialog(
                    recordingId = id,
                    onDismiss = { recentRatingTarget = null },
                )
            }

            // A closed menu forgets where it was held, so whatever opens it next
            // — the ⋮, the player — starts from the sheet.
            LaunchedEffect(songActions == null) {
                if (songActions == null) {
                    songMenuOrigin = null
                    openedPlayerArtwork = null // Release the handed-off Drawable on dismiss.
                }
            }

            // ---- Download manager ----
            // The batch view of what the top-bar indicator is counting. Dismissing
            // it is what marks the batch seen, and marking it on the way *out*
            // rather than on the way in is deliberate: it is the outcome the user is
            // signing off on, and while the sheet is up there may not be one yet.
            DownloadManagerOverlay(show = showDownloadManager) {
                showDownloadManager = false
                DownloadSession.markSeen()
            }

            // ---- Playlist entrypoints: canonical normal storage only ----
            // A displayed Song is a legacy playback adapter. Its exact
            // RecordingId must be proven before the canonical picker opens;
            // never store its videoId/title or create a parallel YouTube-style
            // LocalPlaylistStore entry.
            playlistTarget?.let { target ->
                com.music.aria.ui.screens.CanonicalSongPlaylistPicker(
                    song = target,
                    onDismiss = { playlistTarget = null },
                )
            }
            // The Library's own creation action remains the full native wizard
            // (normal OR smart). The "Add to playlist -> New" route inside the
            // canonical picker is intentionally restricted to normal only.
            if (creatingPlaylist) {
                com.music.aria.ui.screens.SmartPlaylistBuilderScreen(
                    onBack = { creatingPlaylist = false },
                )
            }

            // Root Library/Explore/Downloads settings use the same frosted
            // menu and action row as the artist detail overflow, not a second
            // oversized, solid NativeCompactOverflowMenu.
            if (rootSettingsOverflowOpen) {
                val canEditLibraryPins = selectedTab == TAB_LIBRARY &&
                    detail == null && libraryShowAll == null &&
                    unifiedLibraryCategory == null && !showPlaylistLibrary &&
                    !showAllLocalRecentAdditions && !showSettings &&
                    pinEditorState.hasPins()
                LibraryPinsRootOverflowMenu(
                    hazeState = hazeState,
                    anchorBounds = rootSettingsOverflowAnchor,
                    canEditPins = canEditLibraryPins,
                    onEditPins = {
                        rootSettingsOverflowOpen = false
                        pinEditorState.start()
                    },
                    onSettings = {
                        rootSettingsOverflowOpen = false
                        showSettings = true
                    },
                    onDismiss = { rootSettingsOverflowOpen = false },
                )
            }

            // ---- Album / playlist actions ----
            // Opened by holding a card on any tab, or from the release page's own
            // overflow. What a track's long-press menu is to one song, this is to
            // the whole release — the queue rows above all.
            // One body for the sheet and the popup alike — see songMenuBody.
            var browseRenameDirty by remember { mutableStateOf(false) }
            var confirmBrowseDismiss by remember { mutableStateOf(false) }
            val browseMenuBody: @Composable (BrowseTarget, SongActionsPresentation) -> Unit = { target, presentation ->
                val catalogId = target.browseId
                if (catalogId != null &&
                    com.music.aria.ui.screens.canonicalCatalogEntityMenuSpec(catalogId) != null
                ) {
                    val tabAtMenu = selectedTab
                    val genreAtMenu = activeGenrePagingTag
                    val routeAtMenu = viewModel.detailStack.value.lastOrNull()?.browseId
                    val catalogAlbumAdmitted = {
                        val shelves = if (routeAtMenu != null) {
                            viewModel.detailStack.value.lastOrNull()
                                ?.takeIf { it.browseId == routeAtMenu }?.sections.orEmpty()
                        } else if (tabAtMenu == TAB_HOME) {
                            (latestCatalogHome.value as? UiState.Success)?.data.orEmpty()
                        } else if (tabAtMenu == TAB_EXPLORE && latestCatalogGenreTag.value == genreAtMenu) {
                            (latestCatalogGenre.value as? UiState.Success)?.data.orEmpty()
                        } else emptyList()
                        selectedTab == tabAtMenu && viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed() &&
                            shelves.any { shelf -> shelf.items.any { it.browseId == catalogId && it.title == target.title } }
                    }
                    com.music.aria.ui.screens.CanonicalCatalogEntityMenuBody(
                        browseId = catalogId,
                        title = target.title,
                        subtitle = target.subtitle,
                        artworkUrl = target.thumbnailUrl,
                        presentation = presentation,
                        // Local collection playback is deliberately a long-press action.
                        // The same menu body also serves the release-page overflow and sheet.
                        onLocalCollectionAction = if (browseMenuOrigin != null &&
                            (catalogId.startsWith("catalog:RELEASE:") ||
                                catalogId.startsWith("catalog:RELEASE_GROUP:")) && catalogAlbumAdmitted())
                            ({ intent, shuffle ->
                                runCatalogAlbumCardAction(catalogId, target.title, intent, shuffle, catalogAlbumAdmitted)
                            }) else null,
                        onDismiss = { browseActions = null },
                        onRate = { spec ->
                            searchMetadataRatingTarget = catalogId to spec.ratingLabel
                        },
                        onAddVerifiedRecordings = { spec ->
                            spec.playlistKind?.let { kind ->
                                searchMetadataPlaylistTarget =
                                    com.music.aria.ui.screens.CatalogSearchPlaylistTarget(
                                        kind = kind,
                                        id = spec.ratingTarget.entityId,
                                        title = target.title,
                                        artist = target.subtitle,
                                    )
                            }
                        },
                    )
                } else LegacyBrowseActionsMenuBody(
                    target = target,
                    presentation = presentation,
                    viewModel = viewModel,
                    context = context,
                    signedIn = signedIn,
                    playlists = playlists,
                    startRenaming = browseRenameInSheet,
                    onRenameDraftChanged = { browseRenameDirty = it },
                    onBeginRename = {
                        browseRenameInSheet = true
                        browseMenuOrigin = null
                    },
                    onDismissBrowse = { browseActions = null },
                    withBrowseSongs = withBrowseSongs,
                    playSongsNext = playSongsNext,
                    addSongsToQueue = addSongsToQueue,
                    play = play,
                    startDownload = startDownload,
                    onBeginReorder = { p ->
                        browseActions = null
                        reorderTarget = p
                        reorderEntries = UiState.Loading
                        reorderSaving = false
                        viewModel.loadPlaylistEntries(p) { result ->
                            if (reorderTarget != p) return@loadPlaylistEntries
                            reorderEntries = result.fold(
                                onSuccess = { UiState.Success(it) },
                                onFailure = { UiState.Error(context.getString(R.string.failed)) },
                            )
                        }
                    },
                    onDeleteDownload = { id -> scope.launch { Downloads.deleteCollection(context, id) } },
                )
            }
            browseActions?.takeIf { browseMenuOrigin == null }?.let { target ->
                val fromAlbumToolbar = shouldAnchorNativeAlbumOverflow(
                    target = target,
                    currentBrowseId = detail?.browseId,
                    held = browseMenuOrigin != null,
                )
                if (fromAlbumToolbar) {
                    FrostedMenuPanel(
                        hazeState = hazeState,
                        anchorBounds = catalogAlbumOverflowAnchor,
                        menuWidth = FROSTED_SETTINGS_MENU_WIDTH,
                        onDismiss = { browseActions = null },
                    ) {
                        browseMenuBody(target, SongActionsPresentation.Menu)
                        FrostedSettingsAction {
                            browseActions = null
                            showSettings = true
                        }
                    }
                } else {
                val browseSheetState = rememberModalBottomSheetState(
                    skipPartiallyExpanded = true,
                    confirmValueChange = { destination ->
                        if (destination == androidx.compose.material3.SheetValue.Hidden && browseRenameDirty) {
                            confirmBrowseDismiss = true
                            false
                        } else true
                    },
                )
                ModalBottomSheet(
                    onDismissRequest = {
                        if (browseRenameDirty) confirmBrowseDismiss = true
                        else browseActions = null
                    },
                    sheetState = browseSheetState,
                    shape = androidx.compose.ui.graphics.RectangleShape,
                    dragHandle = null,
                    containerColor = MaterialTheme.colorScheme.background,
                ) {
                    browseMenuBody(target, SongActionsPresentation.Sheet)
                }
                }
            }
            if (confirmBrowseDismiss) {
                ConfirmationAlert(
                    hazeState = null,
                    title = androidx.compose.ui.res.stringResource(R.string.editor_discard_title),
                    description = androidx.compose.ui.res.stringResource(R.string.editor_discard_playlist_body),
                    confirmLabel = androidx.compose.ui.res.stringResource(R.string.editor_discard_confirm),
                    dismissLabel = androidx.compose.ui.res.stringResource(R.string.editor_keep_editing),
                    destructive = true,
                    onConfirm = {
                        confirmBrowseDismiss = false
                        browseRenameDirty = false
                        browseActions = null
                    },
                    onDismiss = { confirmBrowseDismiss = false },
                )
            }
            HeldContextMenu(
                item = browseActions,
                held = browseMenuOrigin,
                hazeState = hazeState,
                bottomChromeClearance = heldChromeClearance,
                hostProvidesBlur = true,
                plateTint = detail?.let { detailPalette.elevated },
                onDismiss = { browseActions = null },
                // Tapping the lifted card opens it, as a tap on it in the list
                // would have. Not for a Local Music grouping, which has no page.
                onPreviewClick = { target ->
                    target.browseId?.let { id ->
                        browseActions = null
                        viewModel.openDetail(
                            browseId = id,
                            title = target.title,
                            subtitle = target.subtitle,
                            thumbnailUrl = target.thumbnailUrl,
                            type = target.type,
                        )
                    }
                },
            ) { target ->
                browseMenuBody(target, SongActionsPresentation.Menu)
            }
            // Isolate search context menus from AriaApp's Compose-generated JVM method.
            // The original state owners remain in the parent composition.
            @Composable
            fun CanonicalSearchContextOverlays() {
                val handle=authorialDetail
                val seed=heldCatalogSearchRow
                val startByGenre:((CanonicalCatalogSearchRow)->Unit)? =
                    if(handle!=null && seed!=null && handle.canSeedGenreStation(seed) &&
                        com.music.aria.ui.ariaPlaylistStationEnabled()){
                        { row ->
                            fun active()=row===seed && authorialOpened?.second===handle &&
                                authorialOpened?.first==selectedTab && handle.canSeedGenreStation(row) &&
                                viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed() && !showSettings &&
                                !CastController.state.value.casting && !ListenTogether.state.value.inParty
                            if(active()){
                                val generation=++playRequestGeneration
                                executeAriaStation(com.music.aria.ui.AriaStationRequest.Playlist(handle,row),
                                    {generation==playRequestGeneration && active()}){
                                    if(active())Toast.makeText(context,"Nenhuma faixa da estação está disponível na biblioteca.",Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }else null
                CanonicalSearchHeldMenus(
                    onGenreStation = startByGenre,
                    catalogRow = heldCatalogSearchRow,
                    catalogOrigin = heldCatalogSearchOrigin,
                    publicPlaylist = heldPublicPlaylistSearchRow,
                    publicPlaylistOrigin = heldPublicPlaylistSearchOrigin,
                    hazeState = hazeState,
                    bottomChromeClearance = heldChromeClearance,
                    hostProvidesBlur = true,
                    plateTint = detail?.let { detailPalette.elevated },
                    onCatalogTrackPlayback = heldCatalogTrackAction,
                    onPublicPlaylistPlayback = if (viewModel.isPublicPlaylistPlaybackAllowed())
                        { row, intent, shuffle ->
                            runPublicPlaylistCardAction(row, intent, shuffle) {
                                latestPublicPlaylistPageRoute.value
                            }
                        } else null,
                    onCatalogAlbumPlayback = { row, intent, shuffle ->
                        val route = "catalog:${row.kind.name}:${row.musicBrainzId}"
                        runCatalogAlbumCardAction(route, row.title, intent, shuffle) {
                            (selectedTab == TAB_SEARCH && viewModel.isCurrentMusicBrainzSearchAlbum(row)) ||
                                (selectedTab == TAB_EXPLORE && latestCatalogGenreTag.value?.let { pagedGenre.contains(row, it) } == true &&
                                    viewModel.isMusicBrainzEditorialPlaybackReferenceAllowed())
                        }
                    },
                    onDismissCatalog = {
                        heldCatalogSearchRow = null
                        heldCatalogSearchOrigin = null
                        heldCatalogTrackAction = null
                    },
                    onDismissPublicPlaylist = {
                        heldPublicPlaylistSearchRow = null
                        heldPublicPlaylistSearchOrigin = null
                    },
                    onOpenCatalog = { row ->
                        if (row.kind == CanonicalSearchKind.RECORDING)
                            communityMetadataRecording = row
                        else viewModel.openCanonicalNativeDetail(row)
                    },
                    onOpenPublicPlaylist = openPublicSearchPlaylist,
                    onAddCatalogToPlaylist = { row ->
                        searchMetadataPlaylistTarget = com.music.aria.ui.screens.CatalogSearchPlaylistTarget(
                            kind = row.kind, id = row.musicBrainzId,
                            title = row.title, artist = row.subtitle.orEmpty(),
                        )
                    },
                    onAddPublicPlaylistToPlaylist = { row ->
                        searchMetadataPlaylistTarget = com.music.aria.ui.screens.CatalogSearchPlaylistTarget(
                            kind = null, id = row.mbid,
                            title = row.title, artist = row.creator,
                        )
                    },
                    onRateCatalog = { row ->
                        searchMetadataRatingTarget =
                            ("catalog:${row.kind.name}:${row.musicBrainzId}") to row.title
                    },
                    onRatePublicPlaylist = { row ->
                        searchMetadataRatingTarget = ("public:${row.mbid}") to row.title
                    },
                    onPinCatalog = { row ->
                        val route = "catalog:${row.kind.name}:${row.musicBrainzId}"
                        val pinned = com.music.aria.ui.screens.CatalogMetadataPinRepository
                            .get(context).toggle(com.music.aria.ui.screens.CatalogMetadataPin(
                                browseId = route,
                                title = row.title.trim(),
                                subtitle = row.subtitle.orEmpty().take(240),
                                artworkUrl = com.music.aria.ui.screens
                                    .trustedCatalogMetadataPinArtwork(row.artworkUri),
                            ))
                        Toast.makeText(context,
                            if (pinned) "Fixado na Biblioteca" else "Item desafixado",
                            Toast.LENGTH_SHORT).show()
                    },
                    onPinPublicPlaylist = { row ->
                        val pinned = com.music.aria.ui.screens.LibraryPlaylistPinRepository
                            .get(context).toggle(com.music.aria.ui.screens.LibraryPlaylistPin(
                                "public:${row.mbid}", row.title, row.creator,
                            ))
                        Toast.makeText(context,
                            if (pinned) "Playlist fixada" else "Playlist desafixada",
                            Toast.LENGTH_SHORT).show()
                    },
                    onShareCatalog = { row ->
                        val kind = when (row.kind) {
                            CanonicalSearchKind.ARTIST -> "artist"
                            CanonicalSearchKind.RELEASE_GROUP -> "release-group"
                            CanonicalSearchKind.RELEASE -> "release"
                            CanonicalSearchKind.RECORDING -> "recording"
                        }
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT,
                                "${row.title} — ${row.subtitle.orEmpty()}\n" +
                                    "https://musicbrainz.org/$kind/${row.musicBrainzId}")
                        }
                        context.startActivity(Intent.createChooser(share, "Compartilhar catálogo"))
                    },
                    onSharePublicPlaylist = { row ->
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, "${row.title} — ${row.creator}\n" +
                                "https://listenbrainz.org/playlist/${row.mbid}")
                        }
                        context.startActivity(Intent.createChooser(share, "Compartilhar playlist"))
                    },
                )
                // Indexed OpenSubsonic search results are real provider-owned
                // MediaAssets, but not Songs. This native frosted menu preserves
                // their exact source identity and never fabricates browse/video IDs.
                val playHeldRemoteSearch: (com.music.aria.ui.screens.CanonicalServerSearchRow) -> Unit =
                    { row ->
                        heldServerSearchRow = null
                        heldServerSearchOrigin = null
                        controller?.playCanonicalRemote(
                            request = CanonicalRemotePlaybackRequest(
                                recordingId = row.recordingId,
                                mediaAssetId = row.mediaAssetId,
                                providerKey = row.providerKey,
                            ),
                            metadata = CanonicalRemotePlaybackMetadata(
                                title = row.title,
                                artistDisplay = row.artistDisplay,
                            ),
                        )
                    }
                HeldContextMenu(
                    item = heldServerSearchRow,
                    held = heldServerSearchOrigin,
                    hazeState = hazeState,
                    bottomChromeClearance = heldChromeClearance,
                    hostProvidesBlur = true,
                    onDismiss = {
                        heldServerSearchRow = null
                        heldServerSearchOrigin = null
                    },
                    onPreviewClick = playHeldRemoteSearch,
                ) { row ->
                    com.music.aria.ui.components.NativeCompactMenuItem(
                        label = "Reproduzir",
                        onClick = { playHeldRemoteSearch(row) },
                    )
                }
                searchMetadataPlaylistTarget?.let { target ->
                    com.music.aria.ui.screens.CanonicalSearchMetadataPlaylistPicker(
                        target = target,
                        onDismiss = { searchMetadataPlaylistTarget = null },
                    )
                }
                searchMetadataRatingTarget?.let { (id, title) ->
                    if (id.startsWith("catalog:RECORDING:")) {
                        com.music.aria.ui.screens.CanonicalMetadataRecordingRatingDialog(
                            recordingId = id.removePrefix("catalog:RECORDING:"),
                            onDismiss = { searchMetadataRatingTarget = null },
                        )
                    } else {
                        val rating = if (id.startsWith("public:")) {
                            com.music.aria.ui.screens.canonicalPublicPlaylistRatingTarget(
                                id.removePrefix("public:"),
                            )
                        } else com.music.aria.ui.screens.canonicalCatalogEntityRatingTarget(id)
                        if (rating != null) {
                            com.music.aria.ui.screens.CanonicalCatalogEntityRatingDialog(
                                target = rating,
                                title = title,
                                onDismiss = { searchMetadataRatingTarget = null },
                            )
                        }
                    }
                }
                LaunchedEffect(browseActions == null) {
                    if (browseActions == null) {
                        browseMenuOrigin = null
                        browseRenameInSheet = false
                        browseRenameDirty = false
                    }
                }

            }
            CanonicalSearchContextOverlays()
            com.music.aria.ui.screens.AmsSearchHeldMenu(amsSearchHeld, viewModel, hazeState,
                heldChromeClearance, searchRouteActive = pageRouteKey == "$TAB_KEY$TAB_SEARCH",
                onCollectionPlayback = ::runAmsCardCollectionAction,
                onItunesAlbumPlayback = ::runCatalogAlbumCardAction,
                onPreviewPlay = { song -> playFrom(listOf(song),0,QueueSource(searchLabel,PlaybackSourceType.SEARCH)) },
                onLibraryTrackAction = { reference, intent, current, fallback ->
                    val generation = ++playRequestGeneration
                    executeCatalogLibraryTrack(reference, intent,
                        { generation == playRequestGeneration && current() &&
                            !CastController.state.value.casting && !ListenTogether.state.value.inParty }, fallback)
                },
                onPreviewNext = playNext, onPreviewQueue = addToQueue)
            val discogsHeldRecordingFor: (ShelfItem) -> com.music.aria.ui.DiscogsGenreRecordingProof? = recording@{ card ->
                val tag = activeGenrePagingTag ?: return@recording null
                if (pageRouteKey != "$TAB_KEY$TAB_EXPLORE" || !genreDiscogsOwnsReleases ||
                    !genrePopularityAuthorized ||
                    (canonicalGenreState as? UiState.Success)?.data.orEmpty().none { shelf ->
                        shelf.catalogRole == com.music.aria.data.model.CatalogShelfRole.GENRE_POPULAR_SONGS &&
                            card in shelf.items
                    }) return@recording null
                viewModel.discogsNativeCatalog.currentGenreRecordingSelection(tag, card, discogsGenrePopularity.snapshot)
            }
            val communityHeldFor: (ShelfItem) -> com.music.aria.ui.screens.GenreCommunityHeldProof? = community@{ card ->
                val tag = activeGenrePagingTag ?: return@community null
                if (pageRouteKey != "$TAB_KEY$TAB_EXPLORE" ||
                    !com.music.aria.ui.genreCommunityCardActionAllowed(
                        providerShelfHeld.communityGenreRoute, tag,
                        (canonicalGenreState as? UiState.Success)?.data.orEmpty(), card,
                    )) return@community null
                val label = discoveryGenreLabel
                val liveProof = when {
                    genreAppleOwnsReleases && label != null ->
                        viewModel.currentLastFmItunesGenreTrack(tag, label, card, nativeGenrePopularity.community)
                            ?.let { com.music.aria.ui.screens.GenreCommunityHeldProof(it, "Abrir álbum") }
                    genreDiscogsOwnsReleases && label != null ->
                        viewModel.discogsNativeCatalog.currentCommunityGenreRecordingSelection(
                            tag, label, card, discogsGenrePopularity.community,
                        )?.let { com.music.aria.ui.screens.GenreCommunityHeldProof(
                            it, "Abrir álbum", com.music.aria.ui.discogsNativeAttributionUrl("discogs:release:${it.releaseId}"),
                        ) }
                    (genreMbOwnsReleases || genreAmsOwnsReleases && amsSignedIndexSupplement) &&
                        card.browseId?.startsWith("catalog:RECORDING:") == true ->
                        viewModel.currentMusicBrainzCommunityActionSelection(tag, card, musicBrainzIndexResolution,
                            signedOnly = genreAmsOwnsReleases)?.let { com.music.aria.ui.screens.GenreCommunityHeldProof(
                        it, "Ver detalhes", "https://musicbrainz.org/recording/${it.musicBrainzId}",
                    ) }
                    else -> null
                }
                liveProof?.takeIf {
                    com.music.aria.ui.communityHeldProofMatches(providerShelfHeld.communityProof, it.proof)
                }
            }
            com.music.aria.ui.screens.ProviderShelfHeldMenu(
                held = providerShelfHeld,
                onAlbumPlayback = ::runCatalogAlbumCardAction,
                communityFor = communityHeldFor,
                discogsRecordingFor = discogsHeldRecordingFor,
                allowed = { card ->
                    if (providerShelfHeld.communityOrigin) communityHeldFor(card) != null
                    else if (card.browseId?.startsWith(com.music.aria.ui.DISCOGS_GENRE_RECORDING_ROUTE_PREFIX) == true)
                        discogsHeldRecordingFor(card) != null
                    else com.music.aria.ui.providerShelfHeldCardAllowed(
                        card, when (pageRouteKey) {
                            "$TAB_KEY$TAB_HOME" -> (canonicalHomeState as? UiState.Success)?.data.orEmpty()
                            "$TAB_KEY$TAB_EXPLORE" -> (canonicalGenreState as? UiState.Success)?.data.orEmpty()
                            else -> visualDetail?.takeIf { it.browseId == pageRouteKey }?.sections.orEmpty()
                        }, appleReadAllowed, discogsReadAllowed,
                    )
                },
                openFor = { card ->
                    when (pageRouteKey) {
                        "$TAB_KEY$TAB_HOME", "$TAB_KEY$TAB_EXPLORE" -> {
                            val explore = pageRouteKey == "$TAB_KEY$TAB_EXPLORE"
                            val shelves = if (explore) canonicalGenreState else canonicalHomeState
                            (shelves as? UiState.Success)?.data.orEmpty()
                                .firstOrNull { card in it.items &&
                                    (!providerShelfHeld.communityOrigin ||
                                        it.catalogRole == com.music.aria.data.model.CatalogShelfRole.GENRE_COMMUNITY_SONGS)
                                }?.let { shelf ->
                                    { onCanonicalShelfClick(card, shelf.title,
                                        canonicalEditorialPlaybackSource(explore = explore), shelf.catalogRole) }
                                }
                        }
                        else -> {
                            val apple = com.music.aria.ui.screens.appleNativeShelfEntryForRoute(
                                pageRouteKey, card.browseId, appleReadAllowed,
                                (appleArtistDetail as? UiState.Success)?.data,
                                (appleAlbumDetail as? UiState.Success)?.data,
                            )
                            val release = card.browseId?.takeIf {
                                pageRouteKey.startsWith("discogs:") && it.startsWith("discogs:release:")
                            }
                            when {
                                apple != null -> ({ detailActiveShelf = null; viewModel.openAppleEditorialEntry(apple); Unit })
                                release != null -> ({ detailActiveShelf = null; viewModel.discogsNativeCatalog.openRelease(release); Unit })
                                else -> null
                            }
                        }
                    }
                },
                hazeState = hazeState,
                bottomChromeClearance = heldChromeClearance,
            )
            com.music.aria.ui.screens.AmsShelfHeldMenu(
                held = amsShelfHeld,
                loadCollection = viewModel::loadAmsCollectionLabels,
                onLocalCollectionAction = ::runCurrentCatalogCollectionAction,
                isLocalCollectionAvailable = { id ->
                    viewModel.currentCatalogCollectionReferences(id).isNotEmpty()
                },
                onCollectionPlayback = ::runAmsCardCollectionAction,
                onPreviewPlay = { song ->
                    val source = if (amsHoldScope.detail == null)
                        QueueSource(context.getString(R.string.home),PlaybackSourceType.HOME)
                    else QueueSource(appleSharedVisual?.page?.title.orEmpty(),PlaybackSourceType.BROWSE,pageRouteKey)
                    playFrom(listOf(song),0,source)
                },
                onLibraryTrackAction = { reference, intent, current, fallback ->
                    val generation = ++playRequestGeneration
                    executeCatalogLibraryTrack(reference, intent,
                        { generation == playRequestGeneration && current() &&
                            !CastController.state.value.casting && !ListenTogether.state.value.inParty }, fallback)
                },
                onPreviewNext = playNext, onPreviewQueue = addToQueue,
                allowed = { target ->
                    val scope = target.scope
                    val card = target.card
                    val track = target.track
                    if (scope != amsHoldScope || showSettings) false
                    else if (scope.detail?.startsWith("itunes:") == true) {
                        val route = scope.detail
                        pageRouteKey == route && track != null &&
                            (viewModel.isCurrentItunesAlbumTracks(route, listOf(track)) ||
                                viewModel.isCurrentItunesArtistTracks(route, listOf(track)))
                    } else if (scope.detail != null) {
                        val page = viewModel.appleMusicWebDetailNavigation.stack.value.lastOrNull()
                            ?.visible()?.takeIf { it.page.browseId == scope.detail }
                        pageRouteKey == scope.detail && page != null &&
                            (if (track != null) track in page.metadataTracks
                            else card != null && com.music.aria.ui.appleMusicWebRelatedTarget(page, card.browseId) == card)
                    } else if (card != null && scope.chart != null && pageRouteKey == scope.chart && amsAlbumChartTerritory != null) {
                        viewModel.amsCountryCharts.containsAlbum(amsAlbumChartTerritory.code,card)
                    } else if (card != null && pageRouteKey == "$TAB_KEY$TAB_HOME" && scope.tab == TAB_HOME) {
                        (canonicalHomeState as? UiState.Success)?.data.orEmpty().any { card in it.items } &&
                            (viewModel.appleMusicWebEditorialUi.containsCard(null, card) ||
                                viewModel.amsDailyCharts.tile(card.browseId)?.card == card)
                    } else if (card != null && pageRouteKey == "$TAB_KEY$TAB_EXPLORE" && scope.tab == TAB_EXPLORE && scope.genre != null) {
                        (canonicalGenreState as? UiState.Success)?.data.orEmpty().any { card in it.items } &&
                            (viewModel.appleMusicWebEditorialUi.containsCard(scope.genre,card) ||
                                viewModel.appleMusicWebEditorialUi.containsSourceCard(scope.genre,card)) &&
                            (!target.fromCommunity ||
                                (genreAmsOwnsReleases && discoveryGenreLabel?.let { label ->
                                    com.music.aria.ui.isVisibleGenreCommunityCard(
                                        (canonicalGenreState as? UiState.Success)?.data.orEmpty(), card,
                                    ) && com.music.aria.ui.communityHeldProofMatches(
                                        target.communityProof,
                                        viewModel.currentAmsCommunityProof(
                                            scope.genre, label, card, amsGenrePopularity.community,
                                        ),
                                    )
                                } == true))
                    } else false
                },
                onOpen = { target ->
                    target.track?.let { track ->
                        viewModel.appleMusicWebDetailNavigation.openTrackAlbum(track) {
                            Toast.makeText(context,"Não foi possível identificar o álbum.",Toast.LENGTH_SHORT).show()
                        }
                    }
                    target.card?.let { card ->
                        if (target.scope.detail != null) {
                            if (viewModel.appleMusicWebDetailNavigation.openRelated(card.browseId))
                                detailActiveShelf = null
                        } else if (com.music.aria.ui.amsSongStorefront(card.browseId) != null) {
                            com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(card.appleStoreUrl,card.browseId)?.let { url ->
                                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(url))) }
                            }
                        } else if (viewModel.openAppleMusicWebDetail(card)) {
                            appleShelfReturnTab = selectedTab
                        }
                    }
                },
                hazeState = hazeState,
                bottomChromeClearance = heldChromeClearance,
            )

            // ---- Reorder playlist ----
            // Full height, and the list never hands its leftover scroll to the
            // sheet: every vertical drag inside it is meant for a row or the list,
            // and one that pulled the sheet down instead would throw the new order
            // away. (Material3 1.3 has no sheetGesturesEnabled; the row drags
            // consume their own events, so the list's overscroll is the only path.)
            ReorderPlaylistOverlay(
                target = reorderTarget,
                entries = reorderEntries,
                saving = reorderSaving,
                onClose = { reorderTarget = null },
                onSave = { target, reordered ->
                    val original = (reorderEntries as? UiState.Success)?.data.orEmpty()
                    reorderSaving = true
                    viewModel.reorderPlaylist(target, original, reordered) { saved ->
                        reorderSaving = false
                        showQueueNotice(
                            context.getString(
                                if (saved) R.string.playlist_reordered else R.string.reorder_failed,
                            ),
                        )
                        if (saved && reorderTarget == target) reorderTarget = null
                    }
                },
            )

        }
        contextualActionOverlays()

        // This late overlay group is a separate Compose method: keeping it
        // in AriaApp exceeds the JVM 64 KiB bytecode ceiling in Android/TV.
        // The original owners, order, and callbacks remain in this scope.
        @Composable
        fun LegacyFullWindowOverlays() {
            // ---- Welcome (once; under the sign-in WebView it can open) ----
            // There from the first frame, so no way in; on the way out it drops
            // like a dismissed sheet onto the app it was standing in front of.
            WelcomeOnboardingOverlay(visibleState = onboardingShown)

            // ---- Update available (once per launch; held until the welcome is done) ----
            if (showUpdateDialog && onboardingComplete) {
                updateNotice?.let { update ->
                    UpdateAvailableDialog(
                        version = update.version,
                        notes = update.notes,
                        hazeState = hazeState,
                        // A download in progress keeps running behind the closed
                        // sheet — only the sheet itself goes away. The top bar's
                        // update icon reopens it onto whatever state it reached.
                        onDismiss = { showUpdateDialog = false },
                        onDownload = {
                            if (update.apkUrl != null) {
                                scope.launch { AppUpdateChecker.downloadApk(context) }
                            } else {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.releaseUrl)))
                                showUpdateDialog = false
                            }
                        },
                        onCancelDownload = {
                            AppUpdateChecker.cancelDownload()
                        },
                        onInstall = {
                            val ready = AppUpdateChecker.download.value as? AppUpdateChecker.DownloadState.Ready
                            ready?.let { AppUpdateChecker.installApk(context, it.file) }
                        },
                        onOpenReleasePage = {
                            AppUpdateChecker.resetDownload()
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.releaseUrl)))
                            showUpdateDialog = false
                        },
                    )
                }
            }

            if (showLyricsSources) {
                BackHandler { showLyricsSources = false }
                LyricsSourcesDialog(
                    hazeState = hazeState,
                    onDismiss = { showLyricsSources = false },
                )
            }

            if (toolbarOwner == NativeTopBarRouteOwner.PLAYLIST_LIBRARY) {
                CanonicalPlaylistMenus(
                    hazeState = hazeState,
                    sortOrFilterAnchor = playlistSortOrFilterAnchor,
                    overflowAnchor = playlistOverflowAnchor,
                    librarySortOpen = playlistLibrarySortMenu,
                    onLibrarySortDismiss = { playlistLibrarySortMenu = false },
                    librarySort = playlistLibrarySort,
                    onLibrarySort = { playlistLibrarySort = it },
                    libraryFilterOpen = playlistLibraryOptionsMenu,
                    onLibraryFilterDismiss = { playlistLibraryOptionsMenu = false },
                    libraryFilter = playlistLibraryFilter,
                    onLibraryFilter = { playlistLibraryFilter = it },
                    detailSortOpen = playlistDetailSortMenu,
                    onDetailSortDismiss = { playlistDetailSortMenu = false },
                    detailSort = playlistDetailSort,
                    onDetailSort = { playlistDetailSort = it },
                    detailOptionsOpen = playlistDetailOptionsMenu,
                    onDetailOptionsDismiss = { playlistDetailOptionsMenu = false },
                    selectedCard = openedCanonicalPlaylist,
                    detailRows = playlistDetailRows,
                    onDetailQueue = { selected, intent ->
                        when (selected) {
                            is com.music.aria.ui.screens.LibraryPlaylistCard.Smart ->
                                executeSmartCollection(
                                    SmartCollectionActionSource.SavedV2Definition(selected.definition.id),
                                    intent,
                                )
                            is com.music.aria.ui.screens.LibraryPlaylistCard.CanonicalNormal ->
                                executeSmartCollection(
                                    SmartCollectionActionSource.SavedStaticPlaylist(selected.definition.id),
                                    intent,
                                )
                            else -> Unit
                        }
                    },
                    onSettings = {
                        playlistLibrarySortMenu = false
                        playlistDetailOptionsMenu = false
                        showSettings = true
                    },
                    onDetailEdit = { selected ->
                        openedCanonicalPlaylist = null
                        when (selected) {
                            is com.music.aria.ui.screens.LibraryPlaylistCard.Smart -> {
                                editingSmartPlaylistId = selected.definition.id
                                editingNormalPlaylistId = null
                                showSmartPlaylistBuilder = true
                            }
                            is com.music.aria.ui.screens.LibraryPlaylistCard.CanonicalNormal -> {
                                editingNormalPlaylistId = selected.definition.id
                                editingSmartPlaylistId = null
                                showSmartPlaylistBuilder = true
                            }
                            else -> Unit
                        }
                    },
                )
            }

            if (songSortMenuOpen &&
                toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL) {
                BackHandler { songSortMenuOpen = false }
                FrostedSortMenu(
                    hazeState = hazeState,
                    anchorBounds = detailSortMenuAnchor,
                    selected = songSort,
                    onSelect = { option ->
                        activeDetailSortId?.let { AppSettings.setDetailSongSort(it, option) }
                        songSortMenuOpen = false
                    },
                    // Flipping the date direction deliberately leaves the menu up:
                    // closing it here would cut the arrow's rotation animation off
                    // before it played, and the open menu lets the direction flip
                    // read against the list reordering behind the frost.
                    onFlipDateDirection = {
                        activeDetailSortId?.let { browseId ->
                            val next = when (songSort) {
                                SongSort.DATE_ADDED_DESC -> SongSort.DATE_ADDED_ASC
                                SongSort.DATE_ADDED_ASC -> SongSort.DATE_ADDED_DESC
                                else -> SongSort.DATE_ADDED_DESC
                            }
                            AppSettings.setDetailSongSort(browseId, next)
                        }
                    },
                    onDismiss = { songSortMenuOpen = false },
                )
            }

            UnifiedAlbumDetailSortMenu(
                visible = toolbarOwner == NativeTopBarRouteOwner.UNIFIED_LIBRARY &&
                    shouldUseUnifiedAlbumDetailToolbar(
                        unifiedLibraryCategory, unifiedLibraryDetailOpen, unifiedLibraryNestedAlbumOpen,
                ),
                state = unifiedAlbumUi,
                hazeState = hazeState,
            )

            UnifiedLibraryMenus(
                visible = toolbarOwner == NativeTopBarRouteOwner.UNIFIED_LIBRARY &&
                    shouldShowUnifiedLibraryBrowseFilters(unifiedLibraryDetailOpen),
                hazeState = hazeState,
                controls = unifiedControls,
            )
            UnifiedLibraryMenus(
                visible = toolbarOwner == NativeTopBarRouteOwner.RECENT_ADDITIONS,
                hazeState = hazeState,
                controls = recentControls,
            )

            val menuFolder = detail?.browseId?.takeIf { it.isDeviceFolder() }
            if (toolbarOwner == NativeTopBarRouteOwner.CATALOG_DETAIL &&
                folderMenuOpen && menuFolder != null) {
                BackHandler { folderMenuOpen = false }
                val downloadsFolder = menuFolder == "local:downloads"
                val folderState = localFolderStates.getOrPut(menuFolder) { LocalFolderState() }
                val selectedFolderTab = folderState.tab
                val viewType = folderState.viewTypeFor(selectedFolderTab, folderViewTypeOf(menuFolder))
                FrostedFolderMenu(
                    hazeState = hazeState,
                    anchorBounds = folderMenuAnchor,
                    sort = folderSortOf(menuFolder),
                    viewType = viewType,
                    onSort = { option ->
                        if (downloadsFolder) AppSettings.setDownloadedMusicSort(option)
                        else AppSettings.setLocalMusicSort(option)
                        folderMenuOpen = false
                    },
                    onToggleViewType = {
                        val next = if (viewType == LibraryViewType.GRID) LibraryViewType.LIST else LibraryViewType.GRID
                        folderState.setViewTypeFor(selectedFolderTab, next)
                        folderMenuOpen = false
                    },
                    onDismiss = { folderMenuOpen = false },
                )
            }

            LanguageSettingsOverlays(
                hazeState = hazeState,
                showAppLanguage = showAppLanguage,
                showTranslationLanguage = showTranslationLanguage,
                onDismissApp = { showAppLanguage = false },
                onDismissTranslation = { showTranslationLanguage = false },
            )

            ConnectionEditors(
                hazeState = hazeState,
                context = context,
                scope = scope,
                listenBrainzToken = listenBrainzToken,
                listenBrainzOpen = showListenBrainzLogin,
                lastfmOpen = showLastfmLogin,
                webDavOpen = showWebDavEditor,
                smbOpen = showSmbEditor,
                onCloseListenBrainz = { showListenBrainzLogin = false },
                onCloseLastfm = { showLastfmLogin = false },
                onCloseWebDav = { showWebDavEditor = false },
                onCloseSmb = { showSmbEditor = false },
            )

            // A clash mid-upload, answered here so the scrim covers the tab bar
            // and mini player like every other alert. Backing out is a skip —
            // leaving the batch suspended on a dismissed dialog would hang the
            // upload with no way to reach the question again.
            WebDavUploadConflictOverlay(hazeState)

            ExternalAccountLoginOverlays(
                showDiscordLogin = showDiscordLogin,
                onDismissDiscord = { showDiscordLogin = false },
                showSpotifyLogin = showSpotifyLogin,
                onDismissSpotify = { showSpotifyLogin = false },
                showSpotifyCanvasAuth = showSpotifyCanvasAuth,
                onDismissSpotifyCanvasAuth = { showSpotifyCanvasAuth = false },
            )

            discordDialog?.let { which ->
                DiscordDialogHost(
                    which = which,
                    hazeState = hazeState,
                    onDismiss = { discordDialog = null },
                )
            }

            // At the root with the source editor, and for the same two reasons: it
            // is a haze card that has to sample the backdrop it is *not* inside,
            // and a full-window scrim that has to be full-window.
            if (editingPartyServer) {
                PartyServerEditor(
                    hazeState = hazeState,
                    onDismiss = { editingPartyServer = false },
                )
            }

            if (editingSignatureApi) {
                SignatureApiEditor(
                    hazeState = hazeState,
                    onDismiss = { editingSignatureApi = false },
                )
            }

            editingSource?.let { config ->
                SourceEditorAlert(
                    hazeState = hazeState,
                    config = config,
                    onDismiss = { editingSource = null },
                    onSaved = { editingSource = null },
                    onDelete = {
                        SourceRegistry.remove(config.id)
                        editingSource = null
                    },
                    scope = scope,
                )
            }

            if (confirmJioSaavn) {
                ConfirmationAlert(
                    hazeState = hazeState,
                    title = stringResource(R.string.enable_jiosaavn),
                    description = stringResource(R.string.jiosaavn_mismatch_warning),
                    confirmLabel = stringResource(R.string.enable_anyway),
                    onConfirm = {
                        SourceRegistry.configs.value
                            .firstOrNull { it.kind == SourceKind.JIOSAAVN }
                            ?.let { SourceRegistry.setEnabled(it.id, true) }
                        confirmJioSaavn = false
                    },
                    onDismiss = { confirmJioSaavn = false },
                )
            }
        }
        LegacyFullWindowOverlays()

    }
}


/**
 * Keep these independent overlays out of AriaApp so the JVM's 64KB
 * per-method bytecode ceiling cannot be tripped by their Compose expansions.
 * Their state owners and callbacks remain in the original app composition.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadManagerOverlay(
    show: Boolean,
    onClose: () -> Unit,
) {
    if (show) {
        BackHandler(onBack = onClose)
        ModalBottomSheet(
            onDismissRequest = onClose,
            containerColor = MaterialTheme.colorScheme.background,
        ) {
            DownloadManagerSheet(onDismiss = onClose)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReorderPlaylistOverlay(
    target: UserPlaylist?,
    entries: UiState<List<Song>>,
    saving: Boolean,
    onClose: () -> Unit,
    onSave: (UserPlaylist, List<Song>) -> Unit,
) {
    if (target == null) return
    val keepSheetStill = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ) = available

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity,
            ) = available
        }
    }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        ReorderPlaylistSheet(
            modifier = Modifier.nestedScroll(keepSheetStill),
            playlist = target,
            entries = entries,
            saving = saving,
            onClose = onClose,
            onSave = { reordered -> onSave(target, reordered) },
        )
    }
}

@Composable
private fun WelcomeOnboardingOverlay(
    visibleState: MutableTransitionState<Boolean>,
) {
    AnimatedVisibility(
        visibleState = visibleState,
        enter = EnterTransition.None,
        exit = slideOutVertically(
            tween<IntOffset>(durationMillis = 560, easing = OnboardingDismissEasing),
        ) { it },
    ) {
        OnboardingScreen(
            initialName = remember { ListenTogether.nickname() },
            onNameChosen = ListenTogether::setNickname,
            onFinish = AppSettings::setOnboardingComplete,
        )
    }
}

@Composable
private fun LanguageSettingsOverlays(
    hazeState: HazeState,
    showAppLanguage: Boolean,
    showTranslationLanguage: Boolean,
    onDismissApp: () -> Unit,
    onDismissTranslation: () -> Unit,
) {
    if (showAppLanguage) {
        BackHandler(onBack = onDismissApp)
        AppLanguageDialog(
            hazeState = hazeState,
            onDismiss = onDismissApp,
        )
    }
    if (showTranslationLanguage) {
        BackHandler(onBack = onDismissTranslation)
        TranslationLanguageDialog(
            hazeState = hazeState,
            onDismiss = onDismissTranslation,
        )
    }
}

@Composable
private fun WebDavUploadConflictOverlay(hazeState: HazeState) {
    val uploadConflict by com.music.aria.data.webdav.WebDavUploads.conflict.collectAsStateWithLifecycle()
    uploadConflict?.let { req ->
        var applyToAll by remember(req) { mutableStateOf(false) }
        val answer: (com.music.aria.data.webdav.WebDavUploads.Choice) -> Unit = { choice ->
            req.answer.complete(
                com.music.aria.data.webdav.WebDavUploads.Resolution(choice, applyToAll),
            )
        }
        BackHandler { answer(com.music.aria.data.webdav.WebDavUploads.Choice.SKIP) }
        WebDavConflictAlert(
            hazeState = hazeState,
            fileName = req.fileName,
            showApplyToAll = req.remaining > 0,
            applyToAll = applyToAll,
            onApplyToAllChange = { applyToAll = it },
            onOverwrite = { answer(com.music.aria.data.webdav.WebDavUploads.Choice.OVERWRITE) },
            onKeepBoth = { answer(com.music.aria.data.webdav.WebDavUploads.Choice.KEEP_BOTH) },
            onSkip = { answer(com.music.aria.data.webdav.WebDavUploads.Choice.SKIP) },
            onDismiss = { answer(com.music.aria.data.webdav.WebDavUploads.Choice.SKIP) },
        )
    }
}

@Composable
private fun ExternalAccountLoginOverlays(
    showDiscordLogin: Boolean,
    onDismissDiscord: () -> Unit,
    showSpotifyLogin: Boolean,
    onDismissSpotify: () -> Unit,
    showSpotifyCanvasAuth: Boolean,
    onDismissSpotifyCanvasAuth: () -> Unit,
) {
    // ---- Discord sign-in (full screen WebView) ----
    if (showDiscordLogin) {
        BackHandler { onDismissDiscord() }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp)
                        .padding(top = standaloneTopControlPadding(48.dp), bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { onDismissDiscord() }) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.close),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Text(
                        "Sign in to Discord",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                DiscordLoginScreen(
                    onTokenCaptured = { token ->
                        AppSettings.setDiscordToken(token)
                        onDismissDiscord()
                    },
                )
            }
        }
    }

    // ---- Spotify sign-in (full screen WebView) ----
    // Out here with Discord's rather than on the Spotify page itself: see
    // SpotifyLoginScreen for what the blurred content tree does to a WebView.
    if (showSpotifyLogin) {
        BackHandler { onDismissSpotify() }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp)
                        .padding(top = standaloneTopControlPadding(48.dp), bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { onDismissSpotify() }) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.close),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Text(
                        stringResource(R.string.spotify_sign_in),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                SpotifyLoginScreen(
                    modifier = Modifier.navigationBarsPadding(),
                    onConnected = { token ->
                        AppSettings.setSpotifySpdcToken(token)
                        onDismissSpotify()
                    },
                )
            }
        }
    }

    if (showSpotifyCanvasAuth) {
        BackHandler { onDismissSpotifyCanvasAuth() }
        SpotifyCanvasAuthScreen(
            onNavigateUp = { onDismissSpotifyCanvasAuth() }
        )
    }

}

@Composable
private fun LegacyBrowseActionsMenuBody(
    target: BrowseTarget,
    presentation: SongActionsPresentation,
    viewModel: MainViewModel,
    context: Context,
    signedIn: Boolean,
    playlists: List<UserPlaylist>,
    startRenaming: Boolean,
    onBeginRename: () -> Unit,
    onRenameDraftChanged: (Boolean) -> Unit,
    onDismissBrowse: () -> Unit,
    withBrowseSongs: (BrowseTarget, (List<Song>) -> Unit) -> Unit,
    playSongsNext: (List<Song>) -> Unit,
    addSongsToQueue: (List<Song>) -> Unit,
    play: (List<Song>, Int) -> Unit,
    startDownload: (List<Song>, DownloadTarget?) -> Unit,
    onBeginReorder: (UserPlaylist) -> Unit,
    onDeleteDownload: (String) -> Unit,
) {
    // Every row here closes the menu first: the tracks may still have to
    // be fetched, and leaving the sheet up over a request nothing on it
    // reports on reads as a tap that didn't land.
    val act: ((List<Song>) -> Unit) -> () -> Unit = { action ->
        {
            onDismissBrowse()
            withBrowseSongs(target, action)
        }
    }
    // Whose playlist this is, asked here rather than carried in by
    // whatever opened the sheet.
    //
    // Only the playlist's own page states it (see
    // InnertubeParser.parsePlaylistOwned), so a card has to send for the
    // answer and the sheet is already up by the time it lands — hence
    // read as state rather than settled once when the target was built.
    // Rename and Delete are absent until the answer says they apply, so
    // the sheet's worst moment is a beat without them on the user's own
    // playlist, rather than offering to delete a stranger's.
    LaunchedEffect(target.browseId) {
        viewModel.resolvePlaylistOwnership(target.browseId)
    }
    // Spelt out here rather than left to MainViewModel.editablePlaylist,
    // which is the same rule over the same two lists: that reads them as
    // plain values, which is right for a click handler and invisible to
    // Compose. Both are read from collected state so this sheet actually
    // recomposes when the answer arrives.
    val ownedPlaylists by viewModel.playlistOwned.collectAsStateWithLifecycle()
    val playlist = target.browseId
        ?.takeIf { signedIn && ownedPlaylists[it] == true }
        ?.let { id -> playlists.firstOrNull { it.browseId == id } }
    val remote = target.browseId?.startsWith("local:") == false
    val pinnedPlaylists by AppSettings.pinnedPlaylists.collectAsStateWithLifecycle()
    val pinnableId = target.browseId?.takeIf { target.type == BrowseType.PLAYLIST }
    BrowseActionsSheet(
        // The live answer, not the one the target was built with.
        target = target.copy(playlist = playlist),
        presentation = presentation,
        onRenameInSheet = {
            onBeginRename()
        },
        startRenaming = startRenaming,
        onRenameDraftChanged = onRenameDraftChanged,
        // Artist pages are collections of multiple releases, not an ordered
        // album or playlist. Holding an artist opens its safe context menu,
        // never a fabricated all-tracks playback or download operation.
        onPlayNext = act(playSongsNext).takeIf {
            target.type != BrowseType.ARTIST && legacyBrowsePlaybackAllowed(target.browseId)
        },
        onAddToQueue = act(addSongsToQueue).takeIf {
            target.type != BrowseType.ARTIST && legacyBrowsePlaybackAllowed(target.browseId)
        },
        onPlay = act { songs -> play(songs, 0) }
            .takeIf {
                target.fromCard && target.type != BrowseType.ARTIST &&
                    legacyBrowsePlaybackAllowed(target.browseId)
            },
        onShuffle = act { songs ->
            // As on a release page: shuffle goes on before the queue
            // is built, so it is built shuffled rather than played
            // out of order.
            QueueShuffle.enableForNextQueue()
            play(songs, songs.indices.random())
        }.takeIf {
            target.fromCard && target.type != BrowseType.ARTIST &&
                legacyBrowsePlaybackAllowed(target.browseId)
        },
        onOpen = target.browseId
            ?.takeIf { target.fromCard }
            ?.let { id ->
                {
                    onDismissBrowse()
                    viewModel.openDetail(
                        browseId = id,
                        title = target.title,
                        subtitle = target.subtitle,
                        thumbnailUrl = target.thumbnailUrl,
                        type = target.type,
                    )
                }
            },
        // The one place a whole release is asked for, from a card and
        // from the release's own page alike — its header spends that
        // spot on the search now. Nothing on this device needs
        // fetching to be on it, so a local page is the exception.
        // What the target carries that the tracks don't is the
        // release's own name and cover, which is exactly what the
        // record wants.
        onDownloadAll = act { songs ->
            startDownload(
                songs,
                target.browseId
                    ?.takeIf { target.type != BrowseType.ARTIST }
                    ?.let { id ->
                        DownloadTarget(
                            id = id,
                            title = target.title,
                            subtitle = target.subtitle,
                            thumbnailUrl = target.thumbnailUrl,
                            playlist = target.type == BrowseType.PLAYLIST,
                        )
                    },
            )
        }.takeIf {
            remote && target.type != BrowseType.ARTIST &&
                legacyBrowsePlaybackAllowed(target.browseId)
        },
        // Share music metadata until canonical, provider-neutral links exist.
        onShare = if (target.type == BrowseType.ALBUM || target.type == BrowseType.PLAYLIST) {
            {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, musicOnlyShareText(target.title, target.subtitle))
                }
                context.startActivity(Intent.createChooser(sendIntent, target.title))
                onDismissBrowse()
            }
        } else null,
        isPinned = pinnableId != null && pinnableId in pinnedPlaylists,
        onTogglePin = pinnableId?.let { id ->
            {
                val nowPinned = AppSettings.togglePinnedPlaylist(id)
                if (!nowPinned && id !in pinnedPlaylists) {
                    Toast.makeText(
                        context,
                        context.getString(
                            R.string.pinned_playlist_limit,
                            AppSettings.MAX_PINNED_PLAYLISTS,
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                onDismissBrowse()
            }
        },
        onRename = playlist?.let { p ->
            { name: String ->
                onDismissBrowse()
                viewModel.renamePlaylist(p, name)
            }
        },
        onReorder = playlist?.let { p -> { onBeginReorder(p) } },
        onDelete = playlist?.let { p ->
            {
                onDismissBrowse()
                viewModel.deletePlaylist(p)
            }
        },
        onDeleteDownload = target.downloadId?.let { id ->
            {
                onDismissBrowse()
                onDeleteDownload(id)
            }
        },
    )
}

/** Shared status representation for the floating top bar. */
@Composable
private fun ListenTogetherLatencyBadge(status: ServerConnectionState) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            ) {
                                when (val state = status) {
                                    is ServerConnectionState.CustomFallback -> {
                                        Icon(
                                            Icons.Rounded.CloudOff,
                                            contentDescription = stringResource(R.string.listen_together_top_bar_fallback, stringResource(R.string.listen_together_ping, state.latencyMs)),
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = stringResource(R.string.listen_together_ping, state.latencyMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.error,
                                            maxLines = 1,
                                        )
                                    }
                                    is ServerConnectionState.CustomOnline -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_ping, state.latencyMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                    is ServerConnectionState.DefaultOnline -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_ping, state.latencyMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                    ServerConnectionState.Checking -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_server_checking),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                    ServerConnectionState.Offline -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_server_offline_dash),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.error,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

}

/**
 * First-party account and server editors are owned by a separate composable:
 * no duplicate UI, and AriaApp no longer emits their bytecode inline.
 */
@Composable
private fun ConnectionEditors(
    hazeState: HazeState,
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    listenBrainzToken: String,
    listenBrainzOpen: Boolean,
    lastfmOpen: Boolean,
    webDavOpen: Boolean,
    smbOpen: Boolean,
    onCloseListenBrainz: () -> Unit,
    onCloseLastfm: () -> Unit,
    onCloseWebDav: () -> Unit,
    onCloseSmb: () -> Unit,
) {
        if (listenBrainzOpen) {
            var tokenInput by remember { mutableStateOf(listenBrainzToken) }
            ListenBrainzTokenAlert(
                hazeState = hazeState,
                tokenInput = tokenInput,
                onTokenInputChange = { tokenInput = it },
                onSave = {
                    val token = tokenInput.trim()
                    scope.launch {
                        val refreshed = withContext(Dispatchers.IO) {
                            AppSettings.setListenBrainzToken(token)
                            ProviderRuntime.refreshListeningCredentialsFromLegacyUi()
                        }
                        if (refreshed == true) onCloseListenBrainz()
                        else android.widget.Toast.makeText(context,
                            "Token salvo; não foi possível atualizar o provedor.",
                            android.widget.Toast.LENGTH_SHORT).show()
                    }
                },
                onDismiss = { onCloseListenBrainz() },
            )
        }

        if (lastfmOpen) {
            var usernameInput by remember { mutableStateOf("") }
            var passwordInput by remember { mutableStateOf("") }
            var lastfmError by remember { mutableStateOf<String?>(null) }
            var lastfmLoading by remember { mutableStateOf(false) }
            LastfmLoginAlert(
                hazeState = hazeState,
                usernameInput = usernameInput,
                onUsernameInputChange = { usernameInput = it },
                passwordInput = passwordInput,
                onPasswordInputChange = { passwordInput = it },
                error = lastfmError,
                loading = lastfmLoading,
                onSignIn = {
                    lastfmLoading = true
                    lastfmError = null
                    scope.launch {
                        try {
                            LastFM.initialize(
                                apiKey = AppSettings.lastfmApiKey.value,
                                secret = AppSettings.lastfmSecret.value,
                            )
                            LastFM.getMobileSession(usernameInput.trim(), passwordInput)
                                .onSuccess { auth ->
                                    AppSettings.setLastfmSessionKey(auth.session.key)
                                    AppSettings.setLastfmUsername(auth.session.name)
                                    AppSettings.setLastfmEnabled(true)
                                    onCloseLastfm()
                                }
                                .onFailure { e ->
                                    lastfmError = e.message ?: context.getString(R.string.login_failed)
                                }
                        } catch (e: Exception) {
                            lastfmError = e.message ?: context.getString(R.string.login_failed)
                        } finally {
                            lastfmLoading = false
                        }
                    }
                },
                onDismiss = { if (!lastfmLoading) onCloseLastfm() },
            )
        }

        if (webDavOpen) {
            BackHandler { onCloseWebDav() }
            ServerEditorHost(
                hazeState = hazeState,
                title = stringResource(R.string.webdav),
                description = stringResource(R.string.webdav_description),
                fields = listOf(
                    FieldConfig(
                        initial = AppSettings.webdavUrl.value,
                        placeholder = stringResource(R.string.webdav_server_url_hint),
                        keyboardType = KeyboardType.Uri,
                    ),
                    FieldConfig(
                        initial = AppSettings.webdavUsername.value,
                        placeholder = stringResource(R.string.username),
                    ),
                    FieldConfig(
                        initial = AppSettings.webdavPassword.value,
                        placeholder = stringResource(R.string.password),
                        keyboardType = KeyboardType.Password,
                        isPassword = true,
                    ),
                ),
                canSubmit = { it[0].isNotBlank() },
                testFailedRes = R.string.webdav_test_failed,
                onTest = { (url, username, password) ->
                    com.music.aria.data.webdav.WebDavRepository.testConnection(
                        url.trim(),
                        username.trim(),
                        password,
                    )
                },
                onSave = { (url, username, password) ->
                    AppSettings.setWebDavUrl(url.trim())
                    AppSettings.setWebDavUsername(username.trim())
                    AppSettings.setWebDavPassword(password)
                    onCloseWebDav()
                },
                onDismiss = { onCloseWebDav() },
            )
        }

        if (smbOpen) {
            BackHandler { onCloseSmb() }
            ServerEditorHost(
                hazeState = hazeState,
                title = stringResource(R.string.smb),
                description = stringResource(R.string.smb_description),
                fields = listOf(
                    FieldConfig(
                        initial = AppSettings.smbHost.value,
                        placeholder = stringResource(R.string.smb_server_hint),
                        keyboardType = KeyboardType.Uri,
                    ),
                    FieldConfig(
                        initial = AppSettings.smbShare.value,
                        placeholder = stringResource(R.string.smb_share_hint),
                    ),
                    FieldConfig(
                        initial = AppSettings.smbBasePath.value,
                        placeholder = stringResource(R.string.smb_folder_hint),
                    ),
                    FieldConfig(
                        initial = AppSettings.smbUsername.value,
                        placeholder = stringResource(R.string.username),
                    ),
                    FieldConfig(
                        initial = AppSettings.smbPassword.value,
                        placeholder = stringResource(R.string.password),
                        keyboardType = KeyboardType.Password,
                        isPassword = true,
                    ),
                ),
                canSubmit = { it[0].isNotBlank() && it[1].isNotBlank() },
                testFailedRes = R.string.smb_test_failed,
                onTest = { (host, share, folder, username, password) ->
                    com.music.aria.data.smb.SmbRepository.testConnection(
                        host.trim(),
                        share.trim(),
                        folder.trim(),
                        username.trim(),
                        password,
                    )
                },
                onSave = { (host, share, folder, username, password) ->
                    AppSettings.setSmbHost(host.trim())
                    AppSettings.setSmbShare(share.trim())
                    AppSettings.setSmbBasePath(folder.trim())
                    AppSettings.setSmbUsername(username.trim())
                    AppSettings.setSmbPassword(password)
                    onCloseSmb()
                },
                onDismiss = { onCloseSmb() },
            )
        }


}

/** An album/artist toolbar overflow is not a held card or generic browse popup. */
internal fun shouldAnchorNativeAlbumOverflow(
    target: BrowseTarget?,
    currentBrowseId: String?,
    held: Boolean,
): Boolean = target != null && !held && !target.fromCard &&
    (target.type == BrowseType.ALBUM || target.type == BrowseType.ARTIST) &&
    target.browseId == currentBrowseId

/** Visible actions in the owned playlist overflow; no inherited legacy sheet. */
internal fun nativeOwnedPlaylistDetailOverflowLabels() = listOf(
    "Tocar a seguir", "Adicionar à fila", "Editar playlist", "Configurações",
)

internal fun nativeOwnedPlaylistDetailOverflowIsAnchored(): Boolean = true

/** Native toolbar actions shared by library and canonical playlist details. */
@Composable
private fun CanonicalPlaylistToolbarActions(
    hasDetail: Boolean,
    showCreate: Boolean,
    ratingTarget: com.music.aria.ui.screens.CanonicalEntityRatingTarget? = null,
    searching: Boolean,
    onCreate: () -> Unit,
    onSearch: () -> Unit,
    onSortOrFilter: () -> Unit,
    onOverflow: () -> Unit,
    overflowExpanded: Boolean = false,
    onSortAnchor: (androidx.compose.ui.unit.IntRect) -> Unit = {},
    onOverflowAnchor: (androidx.compose.ui.unit.IntRect) -> Unit = {},
    sortMenu: (@Composable () -> Unit)? = null,
    overflowMenu: (@Composable () -> Unit)? = null,
) {
    if (!searching && !hasDetail && showCreate) {
        NativeToolbarIconButton(onClick = onCreate, modifier = Modifier.size(40.dp)) {
            Icon(
                PlaylistEditorIcons.Add,
                contentDescription = "Nova playlist",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
    NativeCollectionSearchAction(
        searching = searching,
        contentDescription = if (searching) "Fechar pesquisa da playlist"
            else if (hasDetail) "Buscar na playlist" else "Pesquisar playlists",
        onClick = onSearch,
    )
    // A focused search must not fight three or four adjacent round actions.
    // The Close control remains visible until the query view is dismissed.
    if (searching) return
    if (hasDetail && ratingTarget != null) {
        CanonicalToolbarRatingAction(ratingTarget, "playlist")
    }
    val sortDescription = if (hasDetail) "Ordenar músicas" else "Filtrar playlists"
    if (sortMenu == null) {
        Box(Modifier.onGloballyPositioned { coords ->
            onSortAnchor(nativeMenuAnchorBounds(coords))
        }) {
            NativeCollectionSortAction(
                contentDescription = sortDescription, onClick = onSortOrFilter,
            )
        }
    } else {
        Box(Modifier.testTag("native-toolbar-sort-anchor")
            .onGloballyPositioned { coords ->
                onSortAnchor(nativeMenuAnchorBounds(coords))
            }) {
            NativeCollectionSortAction(
                contentDescription = sortDescription, onClick = onSortOrFilter,
            )
            sortMenu()
        }
    }
    val overflowDescription = if (hasDetail) "Opções da playlist" else "Ordenar playlists"
    if (overflowMenu == null) {
        // The launcher owns the same anchor semantics whether its card is
        // hosted here or by the parent detail screen.
        Box(Modifier.testTag("native-toolbar-overflow-anchor")
            .onGloballyPositioned { coords ->
                onOverflowAnchor(nativeMenuAnchorBounds(coords))
            }) {
            NativeCollectionOverflowAction(
                contentDescription = overflowDescription, onClick = onOverflow,
                expanded = overflowExpanded,
            )
        }
    } else {
        Box(Modifier.testTag("native-toolbar-overflow-anchor")
            .onGloballyPositioned { coords ->
                onOverflowAnchor(nativeMenuAnchorBounds(coords))
            }) {
            NativeCollectionOverflowAction(
                contentDescription = overflowDescription, onClick = onOverflow,
                expanded = overflowExpanded,
            )
            overflowMenu()
        }
    }
}

/**
 * The same top-bar actions used by native album/playlist details and canonical
 * playlist list/details. Keep icon geometry and tint in one place.
 */
@Composable
private fun NativeCollectionSearchAction(
    searching: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    NativeToolbarIconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
        Icon(
            if (searching) PlaylistEditorIcons.Close else AriaIcons.Search,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun NativeCollectionSortAction(contentDescription: String, onClick: () -> Unit) {
    NativeToolbarIconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
        Icon(PlaylistEditorIcons.Sort, contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * The only compact rating affordance in the album/playlist header: a new
 * top-right circular control reusing the exact standalone vector used by artists.
 * Geometry is independent of the user's colour/numeric style preference.
 */
@Composable
internal fun NativeCollectionRatingToolbarAction(
    rating: Double?,
    subject: String,
    onClick: () -> Unit,
    onBoundsChanged: (androidx.compose.ui.unit.IntRect) -> Unit = {},
) {
    val label = "Avaliar $subject · " +
        com.music.aria.ui.components.compactRatingAccessibility(rating)
    // Preserve the global 40dp control geometry even when rendered alone.
    // Compose still expands touch hit targets when the visual bounds are small.
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(40.dp)
                .clip(CircleShape)
                .onGloballyPositioned { coords ->
                    onBoundsChanged(nativeMenuAnchorBounds(coords))
                }
                .semantics(mergeDescendants = true) {
                    this.contentDescription = label
                },
        ) {
            com.music.aria.ui.components.CompactRatingIndicator(
                value = rating,
                geometry = com.music.aria.ui.components.CompactRatingGeometry.STANDALONE,
                showUnrated = true,
                size = 30.dp,
                neutralColor = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** Existing first-party half-star dialog, with the same identity as its page. */
@Composable
private fun CanonicalToolbarRatingAction(
    target: com.music.aria.ui.screens.CanonicalEntityRatingTarget,
    subject: String,
    artworkUrl: String? = null,
) {
    val score by com.music.aria.ui.screens.rememberCanonicalCatalogEntityRating(target)
    var editing by remember(target) { mutableStateOf(false) }
    var ratingAnchor by remember(target) {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    if (editing) {
        com.music.aria.ui.screens.CanonicalCatalogEntityRatingDialog(
            target = target,
            title = "Avaliar $subject",
            onDismiss = { editing = false },
            anchorBounds = ratingAnchor,
            artworkUrl = artworkUrl,
        )
    }
    NativeCollectionRatingToolbarAction(
        score, subject, onClick = { editing = true },
        onBoundsChanged = { ratingAnchor = it },
    )
}

/** Library albums use the existing membership-verified batch/single editor. */
@Composable
private fun CanonicalLibraryAlbumRatingToolbarAction(
    selection: com.music.aria.ui.screens.CanonicalLibrarySelection,
    selectedSource: String?,
) {
    val target = remember(selection) {
        com.music.aria.ui.screens.canonicalEntityRatingTarget(selection)
    }
    if (target != null) {
        // Library ReleaseIds can be provider-local canonical keys, not MBIDs.
        // Observe the same exact entity row as the native Library editor,
        // rather than applying the MBID-only online-catalog gate.
        val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
        // A Library album rating can be opened without a network artwork URL.
        // Resolve its existing release sleeve so this card can use the same
        // diffused artwork as the other frosted action surfaces.
        val ratingArtwork by produceState<String?>(null, selection.entityId) {
            value = withContext(Dispatchers.IO) {
                com.music.aria.data.catalog.CanonicalCatalogDatabase.get(context)
                    .catalogDao().releaseById(selection.entityId)?.artworkUri
            }
        }
        val dao = remember(context) {
            com.music.aria.data.listening.ListeningEventDatabase.get(context)
                .canonicalEntityRatingDao()
        }
        val observed = remember(dao, target) {
            dao.observe(target.entityType, target.entityId)
        }
        val saved by observed.collectAsStateWithLifecycle(initialValue = null)
        val score = saved?.ratingValue?.takeIf {
            com.music.aria.ui.screens.isValidCanonicalEntityRating(it)
        }
        var editing by remember(selection) { mutableStateOf(false) }
        var ratingAnchor by remember(selection) {
            mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
        }
        if (editing) {
            com.music.aria.ui.screens.CanonicalLibraryEntityRatingDialog(
                targets = listOf(selection),
                selectedSource = selectedSource,
                onDismiss = { editing = false },
                anchorBounds = ratingAnchor,
                artworkUrl = ratingArtwork,
            )
        }
        NativeCollectionRatingToolbarAction(
            score, "álbum", onClick = { editing = true },
            onBoundsChanged = { ratingAnchor = it },
        )
    }
}

/** Keep the detail toolbar's ⋯ identical to the editor, rows and player. */
internal fun nativeCollectionOverflowGlyph(): ImageVector =
    com.music.aria.ui.icons.PlaylistEditorIcons.More

/** True only while the exact album/artist toolbar's action menu is showing.
 * Event tokens are not booleans: they keep increasing after the sheet closes. */
internal fun canonicalLibraryDetailLauncherActive(
    menuOpen: Boolean,
    heldPreview: Boolean,
    menuType: com.music.aria.ui.screens.CanonicalLibraryEntityType,
    launcherType: com.music.aria.ui.screens.CanonicalLibraryEntityType,
): Boolean = menuOpen && !heldPreview && menuType == launcherType

/**
 * The outer native toolbar already paints a circular material and hairline.
 * Adding a filled selected circle over it (plus a square IconButton ripple)
 * gave album/artist ⋮ a bright double ring absent from adjacent actions.
 */
@Suppress("UNUSED_PARAMETER")
internal fun nativeCollectionOverflowActiveFill(expanded: Boolean, ink: Color): Color =
    Color.Transparent

@Composable
private fun NativeCollectionOverflowAction(
    contentDescription: String,
    onClick: () -> Unit,
    expanded: Boolean = false,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    NativeToolbarIconButton(
        onClick = onClick,
        modifier = Modifier.size(40.dp)
            // The ripple also belongs inside the existing circle; it must
            // not paint a pale rectangular halo around the launcher.
            .clip(CircleShape)
            .background(nativeCollectionOverflowActiveFill(expanded, ink), CircleShape),
    ) {
        Icon(nativeCollectionOverflowGlyph(), contentDescription = contentDescription,
            tint = ink)
    }
}

/**
 * Native playlist menus live outside AriaApp to keep its JVM method small.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CanonicalPlaylistMenus(
    hazeState: HazeState,
    sortOrFilterAnchor: androidx.compose.ui.unit.IntRect?,
    overflowAnchor: androidx.compose.ui.unit.IntRect?,
    librarySortOpen: Boolean,
    onLibrarySortDismiss: () -> Unit,
    librarySort: com.music.aria.ui.screens.PlaylistLibrarySort,
    onLibrarySort: (com.music.aria.ui.screens.PlaylistLibrarySort) -> Unit,
    libraryFilterOpen: Boolean,
    onLibraryFilterDismiss: () -> Unit,
    libraryFilter: com.music.aria.ui.screens.PlaylistLibraryTypeFilter,
    onLibraryFilter: (com.music.aria.ui.screens.PlaylistLibraryTypeFilter) -> Unit,
    detailSortOpen: Boolean,
    onDetailSortDismiss: () -> Unit,
    detailSort: com.music.aria.ui.screens.PlaylistLibrarySort,
    onDetailSort: (com.music.aria.ui.screens.PlaylistLibrarySort) -> Unit,
    detailOptionsOpen: Boolean,
    onDetailOptionsDismiss: () -> Unit,
    selectedCard: com.music.aria.ui.screens.LibraryPlaylistCard?,
    detailRows: List<com.music.aria.ui.screens.V2DisplayRow>?,
    onDetailQueue: (
        com.music.aria.ui.screens.LibraryPlaylistCard,
        com.music.aria.playback.CanonicalCollectionIntent,
    ) -> Unit,
    onDetailEdit: (com.music.aria.ui.screens.LibraryPlaylistCard) -> Unit,
    onSettings: () -> Unit,
) {
    if (librarySortOpen && selectedCard == null) {
        BackHandler { onLibrarySortDismiss() }
        FrostedMenuPanel(hazeState = hazeState, onDismiss = onLibrarySortDismiss,
            anchorBounds = overflowAnchor) {
            listOf(
                com.music.aria.ui.screens.PlaylistLibrarySort.DEFAULT to "Ordem padrão",
                com.music.aria.ui.screens.PlaylistLibrarySort.TITLE_ASC to "Nome: A a Z",
                com.music.aria.ui.screens.PlaylistLibrarySort.TITLE_DESC to "Nome: Z a A",
            ).forEach { (choice, label) ->
                FrostedMenuRow(
                    label = label,
                    checked = librarySort == choice,
                    onClick = { onLibrarySort(choice); onLibrarySortDismiss() },
                )
            }
            FrostedMenuRow(
                label = "Configurações",
                checked = false,
                icon = Icons.Rounded.Settings,
                onClick = {
                    onLibrarySortDismiss()
                    onSettings()
                },
            )
        }
    }
    if (libraryFilterOpen && selectedCard == null) {
        BackHandler { onLibraryFilterDismiss() }
        FrostedMenuPanel(hazeState = hazeState, onDismiss = onLibraryFilterDismiss,
            anchorBounds = sortOrFilterAnchor) {
            listOf(
                com.music.aria.ui.screens.PlaylistLibraryTypeFilter.ALL to "Todas as playlists",
                com.music.aria.ui.screens.PlaylistLibraryTypeFilter.NORMAL to "Playlists normais",
                com.music.aria.ui.screens.PlaylistLibraryTypeFilter.SMART to "Playlists inteligentes",
            ).forEach { (choice, label) ->
                FrostedMenuRow(
                    label = label,
                    checked = libraryFilter == choice,
                    onClick = { onLibraryFilter(choice); onLibraryFilterDismiss() },
                )
            }
        }
    }
    if (detailSortOpen && selectedCard != null) {
        BackHandler { onDetailSortDismiss() }
        FrostedMenuPanel(hazeState = hazeState, onDismiss = onDetailSortDismiss,
            anchorBounds = sortOrFilterAnchor) {
            listOf(
                com.music.aria.ui.screens.PlaylistLibrarySort.DEFAULT to "Ordem da playlist",
                com.music.aria.ui.screens.PlaylistLibrarySort.TITLE_ASC to "Música: A a Z",
                com.music.aria.ui.screens.PlaylistLibrarySort.TITLE_DESC to "Música: Z a A",
            ).forEach { (choice, label) ->
                FrostedMenuRow(
                    label = label,
                    checked = detailSort == choice,
                    onClick = { onDetailSort(choice); onDetailSortDismiss() },
                )
            }
        }
    }
    if (detailOptionsOpen && selectedCard != null) {
        val selected = selectedCard
        val queue: (com.music.aria.playback.CanonicalCollectionIntent) -> Unit = { intent ->
            onDetailOptionsDismiss()
            onDetailQueue(selected, intent)
        }
        FrostedMenuPanel(
            hazeState = hazeState,
            anchorBounds = overflowAnchor,
            onDismiss = onDetailOptionsDismiss,
        ) {
            FrostedMenuRow(
                label = "Tocar a seguir",
                checked = false,
                icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                onClick = { queue(com.music.aria.playback.CanonicalCollectionIntent.ADD_NEXT) },
            )
            FrostedMenuRow(
                label = "Adicionar à fila",
                checked = false,
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                onClick = { queue(com.music.aria.playback.CanonicalCollectionIntent.ADD_TO_QUEUE) },
            )
            FrostedMenuRow(
                label = "Editar playlist",
                checked = false,
                icon = PlaylistEditorIcons.Edit,
                onClick = {
                    onDetailOptionsDismiss()
                    onDetailEdit(selected)
                },
            )
            FrostedMenuRow(
                label = "Configurações",
                checked = false,
                icon = Icons.Rounded.Settings,
                onClick = {
                    onDetailOptionsDismiss()
                    onSettings()
                },
            )
        }
    }
}

/** UIKit's sheet curve: leaves at once, settles long — a sheet let go of, not pushed. */
private val OnboardingDismissEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

private fun tween(durationMillis: Int) =
    androidx.compose.animation.core.tween<Float>(durationMillis)

@Composable
private fun LibrarySort.localizedLabel(): String = when (this) {
    LibrarySort.DEFAULT -> stringResource(R.string.sort_default)
    LibrarySort.TITLE_ASC -> stringResource(R.string.sort_title_ascending)
    LibrarySort.TITLE_DESC -> stringResource(R.string.sort_title_descending)
}

/**
 * The track-list sort menu, styled after the account switcher: a full-screen
 * scrim to catch the dismissal tap, and the options on a frosted panel that
 * blurs the page behind it. Composed here in the main hierarchy rather than
 * as a popup window — which is exactly what lets the haze see the content it
 * is blurring.
 */
@Composable
private fun FrostedSortMenu(
    hazeState: HazeState,
    anchorBounds: androidx.compose.ui.unit.IntRect? = null,
    selected: SongSort,
    onSelect: (SongSort) -> Unit,
    onFlipDateDirection: () -> Unit,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(hazeState = hazeState, onDismiss = onDismiss,
        anchorBounds = anchorBounds) {
        // Date added is one row, Spotify-style: the arrow on it shows
        // the direction — up for newest first, down for oldest — and
        // tapping flips it, the rotation animating the flip. Up is
        // also where a fresh activation lands, newest first being the
        // point of the feature.
        val dateActive = selected == SongSort.DATE_ADDED_ASC ||
            selected == SongSort.DATE_ADDED_DESC
        val arrowRotation by animateFloatAsState(
            targetValue = if (selected == SongSort.DATE_ADDED_ASC) 180f else 0f,
            animationSpec = tween(durationMillis = 200),
            label = "dateAddedArrow",
        )
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { onFlipDateDirection() }
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.sort_date_added_toggle),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            if (dateActive) {
                Icon(
                    Icons.Rounded.ArrowUpward,
                    contentDescription = null,
                    tint = com.music.aria.ui.theme.appleMusicKeyColor(),
                    modifier = Modifier.rotate(arrowRotation),
                )
            }
        }
        SongSort.entries
            .filter { it != SongSort.DATE_ADDED_ASC && it != SongSort.DATE_ADDED_DESC }
            .forEach { option ->
                FrostedMenuRow(
                    label = option.localizedLabel(),
                    checked = option == selected,
                    onClick = { onSelect(option) },
                )
            }
    }
}

/**
 * A device folder's menu, off the same button: list or grid for its tabs, then
 * its sort orders — the Files app's arrangement, view first and order under it.
 */
@Composable
private fun FrostedFolderMenu(
    hazeState: HazeState,
    anchorBounds: androidx.compose.ui.unit.IntRect? = null,
    sort: LocalMusicSort,
    viewType: LibraryViewType,
    onSort: (LocalMusicSort) -> Unit,
    onToggleViewType: () -> Unit,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(hazeState = hazeState, onDismiss = onDismiss,
        anchorBounds = anchorBounds) {
        val grid = viewType == LibraryViewType.GRID
        FrostedMenuRow(
            label = stringResource(if (grid) R.string.switch_to_list_view else R.string.switch_to_grid_view),
            checked = false,
            onClick = onToggleViewType,
            icon = if (grid) AriaIcons.ListView else AriaIcons.GridView,
        )
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        LocalMusicSort.entries.forEach { option ->
            FrostedMenuRow(
                label = option.localizedLabel(),
                checked = option == sort,
                onClick = { onSort(option) },
            )
        }
    }
}

/**
 * Retain the Library's native presentation controls outside AriaApp.
 * The parent app was already near the JVM method-size ceiling; keeping menus
 * and their event state here prevents adding their Compose bytecode to it.
 */
internal fun appleLibraryDefaultViewType(
    category: com.music.aria.data.listening.CanonicalSmartFilterContext,
): LibraryViewType = when (category) {
    com.music.aria.data.listening.CanonicalSmartFilterContext.ALBUMS -> LibraryViewType.GRID
    com.music.aria.data.listening.CanonicalSmartFilterContext.SONGS,
    com.music.aria.data.listening.CanonicalSmartFilterContext.ARTISTS -> LibraryViewType.LIST
}

/** The existing filter/sort owner also remembers the user's preferred visual
 * format per category. Apple defaults are applied only on the first visit. */
internal class UnifiedLibraryUiControls {
    var sourceKey by mutableStateOf<String?>(null)
    var sourceKeys by mutableStateOf(listOf("local-mediastore"))
    var stars by mutableStateOf<Int?>(null)
    var sort by mutableStateOf(LocalMusicSort.TITLE_ASC)
    var viewType by mutableStateOf(LibraryViewType.LIST)
    var sortMenuOpen by mutableStateOf(false)
    var sourceMenuOpen by mutableStateOf(false)
    var sourceMenuAnchor by mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    var sortMenuAnchor by mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    private var activeCategory: com.music.aria.data.listening.CanonicalSmartFilterContext? = null
    private val categoryViews = mutableMapOf<com.music.aria.data.listening.CanonicalSmartFilterContext, LibraryViewType>()

    fun selectCategory(category: com.music.aria.data.listening.CanonicalSmartFilterContext) {
        if (activeCategory == category) return
        activeCategory?.let { categoryViews[it] = viewType }
        viewType = categoryViews[category] ?: appleLibraryDefaultViewType(category)
        activeCategory = category
    }

    fun updateAvailableSources(keys: List<String>) {
        sourceKeys = keys
        if (sourceKey != null && sourceKey !in keys) sourceKey = null
    }
}

/**
 * Album-specific chrome is held outside the massive AriaApp method.
 * The release detail reuses the existing frosted SongSort panel, while
 * the playlist action is delivered to the canonical picker as a one-shot token.
 */
private class UnifiedAlbumDetailUiState {
    var songSort by mutableStateOf(SongSort.DEFAULT)
    var sortMenuOpen by mutableStateOf(false)
    var sortMenuAnchor by mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    var optionsToken by mutableIntStateOf(0)
    var playlistToken by mutableIntStateOf(0)
    var artistOptionsToken by mutableIntStateOf(0)

    fun resetDetail() {
        songSort = SongSort.DEFAULT
        sortMenuOpen = false
        sortMenuAnchor = null
        // These are one-shot action tokens, not persistent screen preferences.
        // Reopening a pinned album/artist must never replay an old ⋮ or
        // PlaylistAdd tap from the previous detail destination.
        optionsToken = 0
        playlistToken = 0
        artistOptionsToken = 0
    }

    fun openSort() { sortMenuOpen = true }
    fun requestOptions() { optionsToken++ }
    fun requestArtistOptions() { artistOptionsToken++ }
    fun requestAddToPlaylist() { playlistToken++ }
    fun dismissSort() { sortMenuOpen = false }
    fun selectSort(option: SongSort) {
        songSort = option
        sortMenuOpen = false
    }
    fun flipDateDirection() {
        songSort = when (songSort) {
            SongSort.DATE_ADDED_DESC -> SongSort.DATE_ADDED_ASC
            SongSort.DATE_ADDED_ASC -> SongSort.DATE_ADDED_DESC
            else -> SongSort.DATE_ADDED_DESC
        }
    }
}

@Composable
private fun UnifiedAlbumDetailSortMenu(
    visible: Boolean,
    state: UnifiedAlbumDetailUiState,
    hazeState: HazeState,
) {
    if (!visible || !state.sortMenuOpen) return
    BackHandler(onBack = state::dismissSort)
    FrostedSortMenu(
        hazeState = hazeState,
        anchorBounds = state.sortMenuAnchor,
        selected = state.songSort,
        onSelect = state::selectSort,
        onFlipDateDirection = state::flipDateDirection,
        onDismiss = state::dismissSort,
    )
}

/**
 * Kept outside AriaApp: the host has already hit the JVM 64KB method limit.
 * The original ✓ is only an observed visual affordance, so save semantics are
 * an explicit BitChord transaction with an error state that keeps its draft.
 */
@Composable
private fun LibraryPinsDoneToolbarAction(
    editor: com.music.aria.ui.screens.LibraryPinsEditorState,
    context: Context,
) {
    Box(
        Modifier.size(44.dp).clip(CircleShape).background(com.music.aria.ui.theme.ariaAccentColor()),
        contentAlignment = Alignment.Center,
    ) {
        NativeToolbarIconButton(onClick = {
            when (editor.save()) {
                com.music.aria.ui.screens.LibraryPinEditResult.SAVED -> Unit
                com.music.aria.ui.screens.LibraryPinEditResult.STALE ->
                    Toast.makeText(
                        context, "As fixadas mudaram. Saia e edite novamente.",
                        Toast.LENGTH_LONG,
                    ).show()
                com.music.aria.ui.screens.LibraryPinEditResult.WRITE_FAILED ->
                    Toast.makeText(
                        context, "Não foi possível salvar as fixadas.",
                        Toast.LENGTH_LONG,
                    ).show()
            }
        }) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = "Concluir edição de fixadas",
                tint = com.music.aria.ui.theme.ariaOnAccentColor(),
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

@Composable
private fun LibraryPinsRootOverflowMenu(
    hazeState: HazeState,
    anchorBounds: androidx.compose.ui.unit.IntRect?,
    canEditPins: Boolean,
    onEditPins: () -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(
        hazeState = hazeState,
        anchorBounds = anchorBounds,
        menuWidth = if (canEditPins) 230.dp else FROSTED_ROOT_SETTINGS_SINGLE_ACTION_WIDTH,
        contentVerticalPadding = FROSTED_ROOT_SETTINGS_SINGLE_ACTION_VERTICAL_PADDING,
        onDismiss = onDismiss,
    ) {
        if (canEditPins) {
            FrostedMenuRow(
                label = "Editar Fixadas",
                checked = false,
                onClick = onEditPins,
                icon = Icons.Rounded.PushPin,
            )
            androidx.compose.material3.HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                thickness = 0.5.dp,
            )
        }
        FrostedSettingsAction(onClick = onSettings)
    }
}

/**
 * The Apple Music edit-pins command emits scrollToTop. Keep the pinned grid
 * visible when the command is entered from a scrolled Library landing page.
 * The exact Apple scroll animation is unknown; use a reliable jump to item 0.
 */
@Composable
private fun LibraryPinsEditorScrollToTop(
    editor: com.music.aria.ui.screens.LibraryPinsEditorState,
    state: androidx.compose.foundation.lazy.LazyListState,
) {
    LaunchedEffect(editor.editing) {
        if (editor.editing) state.scrollToItem(0)
    }
}

/** Small lifecycle owner: do not enlarge the 64KB AriaApp method. */
@Composable
private fun rememberLibraryPinsEditorState(
    context: Context,
    selectedTab: Int,
    libraryTab: Int,
): com.music.aria.ui.screens.LibraryPinsEditorState {
    val editor = remember(context) {
        com.music.aria.ui.screens.LibraryPinsEditorState(context)
    }
    BackHandler(enabled = editor.editing) { editor.cancel() }
    LaunchedEffect(selectedTab) {
        if (selectedTab != libraryTab && editor.editing) editor.cancel()
    }
    return editor
}

/**
 * The Library's floating action group is one reusable composable. Moving the
 * 80-line inline branch out of AriaApp prevents MethodTooLargeException.
 */
@Composable
private fun AppleLibraryRoundToolbarActions(
    hazeState: HazeState,
    showCreate: Boolean,
    onCreate: () -> Unit,
    showCategoryFilters: Boolean,
    unifiedControls: UnifiedLibraryUiControls,
    showPlaylistFilters: Boolean,
    onPlaylistFilters: () -> Unit,
    showDownloadFilters: Boolean,
    onDownloadFilters: () -> Unit,
    onDownloadAnchor: (androidx.compose.ui.unit.IntRect) -> Unit,
    exploreRoot: Boolean,
    rootExpanded: Boolean,
    onRootOpen: () -> Unit,
    onRootAnchor: (androidx.compose.ui.unit.IntRect) -> Unit,
) {
    if (showCreate) {
        com.music.aria.ui.components.FloatingLibraryTopBarCircle(hazeState) {
            NativeToolbarIconButton(onClick = onCreate) {
                Icon(
                    painter = androidx.compose.ui.res.painterResource(
                        com.music.aria.R.drawable.ic_apple_library_new_playlist,
                    ),
                    contentDescription = "Criar playlist",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
    if (showCategoryFilters) {
        com.music.aria.ui.components.FloatingLibraryTopBarCircle(
            hazeState = hazeState,
            modifier = Modifier.onGloballyPositioned { coords ->
                unifiedControls.sourceMenuAnchor = nativeMenuAnchorBounds(coords)
            },
        ) {
            NativeToolbarIconButton(onClick = { unifiedControls.sourceMenuOpen = true }) {
                Icon(
                    Icons.Rounded.Layers,
                    contentDescription = "Fonte do catálogo",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        com.music.aria.ui.components.FloatingLibraryTopBarCircle(
            hazeState = hazeState,
            modifier = Modifier.onGloballyPositioned { coords ->
                unifiedControls.sortMenuAnchor = nativeMenuAnchorBounds(coords)
            },
        ) {
            NativeToolbarIconButton(onClick = { unifiedControls.sortMenuOpen = true }) {
                Icon(
                    PlaylistEditorIcons.Sort,
                    contentDescription = "Filtros da biblioteca",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
    if (showPlaylistFilters) {
        com.music.aria.ui.components.FloatingLibraryTopBarCircle(hazeState) {
            NativeToolbarIconButton(onClick = onPlaylistFilters) {
                Icon(
                    PlaylistEditorIcons.Sort,
                    contentDescription = "Filtros de playlists",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
    if (showDownloadFilters) {
        com.music.aria.ui.components.FloatingLibraryTopBarCircle(
            hazeState = hazeState,
            modifier = Modifier.onGloballyPositioned {
                onDownloadAnchor(nativeMenuAnchorBounds(it))
            },
        ) {
            NativeToolbarIconButton(onClick = onDownloadFilters) {
                Icon(
                    PlaylistEditorIcons.Sort,
                    contentDescription = "Filtros de Downloads",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
    Box(Modifier.onGloballyPositioned { onRootAnchor(nativeMenuAnchorBounds(it)) }) {
        com.music.aria.ui.components.AppleRootSettingsOverflow(
            hazeState = hazeState,
            description = when {
                exploreRoot -> "Mais opções de Explorar"
                showDownloadFilters -> "Mais opções de Downloads"
                else -> "Mais opções da biblioteca"
            },
            expanded = rootExpanded,
            onOpen = onRootOpen,
        )
    }
}

/** Capture a real circular control; fixed top-right menu guesses fail for left actions. */
private fun nativeMenuAnchorBounds(
    coords: androidx.compose.ui.layout.LayoutCoordinates,
): androidx.compose.ui.unit.IntRect {
    val b = coords.boundsInWindow()
    return androidx.compose.ui.unit.IntRect(
        b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt(),
    )
}

/** Category-only source and sort controls are meaningless atop entity details. */
internal fun shouldShowUnifiedLibraryBrowseFilters(detailOpen: Boolean): Boolean =
    !detailOpen

/** The artist detail uses its three original hero controls; pin lives in ⋮. */
internal fun shouldUseUnifiedArtistDetailToolbar(
    category: com.music.aria.data.listening.CanonicalSmartFilterContext?,
    detailOpen: Boolean,
    nestedAlbumOpen: Boolean,
): Boolean = detailOpen && !nestedAlbumOpen &&
    category == com.music.aria.data.listening.CanonicalSmartFilterContext.ARTISTS

/** Album details are native release pages, not Library categories or artist pages. */
internal fun shouldUseUnifiedAlbumDetailToolbar(
    category: com.music.aria.data.listening.CanonicalSmartFilterContext?,
    detailOpen: Boolean,
    nestedAlbumOpen: Boolean = false,
): Boolean = detailOpen && (
    category == com.music.aria.data.listening.CanonicalSmartFilterContext.ALBUMS ||
        (category == com.music.aria.data.listening.CanonicalSmartFilterContext.ARTISTS &&
            nestedAlbumOpen)
)

/**
 * The route-aware right pill is shared by Recent Additions and the unified
 * Library. Extracted from AriaApp to leave JVM bytecode headroom: the
 * large host composable previously exceeded the 64KB method ceiling.
 */
@Composable
private fun UnifiedLibraryRouteToolbar(
    recentPage: Boolean,
    settingsOpen: Boolean,
    otherDetailOpen: Boolean,
    recentSearching: Boolean,
    onRecentSearch: () -> Unit,
    recentControls: UnifiedLibraryUiControls,
    category: com.music.aria.data.listening.CanonicalSmartFilterContext?,
    detailOpen: Boolean,
    nestedAlbumOpen: Boolean,
    unifiedSearching: Boolean,
    onUnifiedSearch: () -> Unit,
    unifiedControls: UnifiedLibraryUiControls,
    albumUi: UnifiedAlbumDetailUiState,
    detailMenuActiveType: com.music.aria.ui.screens.CanonicalLibraryEntityType?,
    onDetailOverflowAnchor: (androidx.compose.ui.unit.IntRect) -> Unit = {},
    albumRatingSelection: com.music.aria.ui.screens.CanonicalLibrarySelection?,
) {
    if (settingsOpen || otherDetailOpen) return
    if (recentPage) {
        UnifiedLibraryToolbarActions(
            searching = recentSearching,
            onSearch = onRecentSearch,
            controls = recentControls,
            showBrowseFilters = true,
        )
    } else if (category != null) {
        UnifiedLibraryToolbarActions(
            searching = unifiedSearching,
            onSearch = onUnifiedSearch,
            controls = unifiedControls,
            showBrowseFilters = shouldShowUnifiedLibraryBrowseFilters(detailOpen),
            searchInContent = !detailOpen,
            albumDetail = shouldUseUnifiedAlbumDetailToolbar(
                category, detailOpen, nestedAlbumOpen,
            ),
            onAlbumSort = albumUi::openSort,
            onAlbumSortAnchor = { albumUi.sortMenuAnchor = it },
            onAlbumOptions = albumUi::requestOptions,
            onDetailOverflowAnchor = onDetailOverflowAnchor,
            albumMenuActive = detailMenuActiveType ==
                com.music.aria.ui.screens.CanonicalLibraryEntityType.ALBUM,
            artistMenuActive = detailMenuActiveType ==
                com.music.aria.ui.screens.CanonicalLibraryEntityType.ARTIST,
            albumRatingSelection = albumRatingSelection,
            artistDetail = shouldUseUnifiedArtistDetailToolbar(
                category, detailOpen, nestedAlbumOpen,
            ),
            onArtistOptions = albumUi::requestArtistOptions,
        )
    }
}

@Composable
private fun UnifiedLibraryToolbarActions(
    searching: Boolean,
    onSearch: () -> Unit,
    controls: UnifiedLibraryUiControls,
    showBrowseFilters: Boolean,
    searchInContent: Boolean = false,
    albumDetail: Boolean = false,
    onAlbumSort: () -> Unit = {},
    onAlbumSortAnchor: (androidx.compose.ui.unit.IntRect) -> Unit = {},
    onAlbumOptions: () -> Unit = {},
    albumMenuActive: Boolean = false,
    artistMenuActive: Boolean = false,
    onDetailOverflowAnchor: (androidx.compose.ui.unit.IntRect) -> Unit = {},
    albumRatingSelection: com.music.aria.ui.screens.CanonicalLibrarySelection? = null,
    artistDetail: Boolean = false,
    onArtistOptions: () -> Unit = {},
) {
    // Root Músicas/Álbuns/Artistas already expose the live search field
    // inline. Keep the native toolbar search only in detail/recent pages.
    if (!searchInContent) {
        NativeCollectionSearchAction(
            searching = searching,
            contentDescription = if (searching)
                "Fechar pesquisa da biblioteca" else "Pesquisar na biblioteca",
            onClick = onSearch,
        )
    }
    if (searching && !searchInContent) return
    if (albumDetail) {
        // The same right-hand circle as playlist and catalog album routes.
        // Playlist addition stays in the existing verified ⋯ action sheet.
        if (albumRatingSelection != null) {
            CanonicalLibraryAlbumRatingToolbarAction(
                albumRatingSelection, controls.sourceKey,
            )
        }
        Box(Modifier.onGloballyPositioned { coords ->
            onAlbumSortAnchor(nativeMenuAnchorBounds(coords))
        }) {
            NativeCollectionSortAction(
                contentDescription = "Ordenar faixas do álbum",
                onClick = onAlbumSort,
            )
        }
        Box(Modifier.onGloballyPositioned { onDetailOverflowAnchor(nativeMenuAnchorBounds(it)) }) {
            NativeCollectionOverflowAction(
                contentDescription = "Opções do álbum",
                onClick = onAlbumOptions,
                expanded = albumMenuActive,
            )
        }
    } else if (artistDetail) {
        Box(Modifier.onGloballyPositioned { onDetailOverflowAnchor(nativeMenuAnchorBounds(it)) }) {
            NativeCollectionOverflowAction(
                contentDescription = "Opções do artista",
                onClick = onArtistOptions,
                expanded = artistMenuActive,
            )
        }
    } else if (showBrowseFilters) {
        Box(Modifier.onGloballyPositioned { coords ->
            controls.sourceMenuAnchor = nativeMenuAnchorBounds(coords)
        }) {
            NativeToolbarIconButton(onClick = { controls.sourceMenuOpen = true }) {
                Icon(
                    Icons.Rounded.Layers, contentDescription = "Fonte das músicas",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Box(Modifier.onGloballyPositioned { coords ->
            controls.sortMenuAnchor = nativeMenuAnchorBounds(coords)
        }) {
            NativeCollectionSortAction(
                contentDescription = "Ordenar e filtrar biblioteca",
                onClick = { controls.sortMenuOpen = true },
            )
        }
    }
}

@Composable
private fun UnifiedLibraryMenus(
    visible: Boolean,
    hazeState: HazeState,
    controls: UnifiedLibraryUiControls,
) {
    LaunchedEffect(visible) {
        if (!visible) {
            controls.sourceMenuOpen = false
            controls.sortMenuOpen = false
        }
    }
    if (!visible) return
    if (controls.sourceMenuOpen) {
        BackHandler { controls.sourceMenuOpen = false }
        FrostedUnifiedLibrarySourceMenu(
            hazeState = hazeState,
            anchorBounds = controls.sourceMenuAnchor,
            sources = controls.sourceKeys,
            selected = controls.sourceKey,
            onSelect = {
                controls.sourceKey = it
                controls.sourceMenuOpen = false
            },
            onDismiss = { controls.sourceMenuOpen = false },
        )
    }
    if (controls.sortMenuOpen) {
        BackHandler { controls.sortMenuOpen = false }
        FrostedUnifiedLibrarySortMenu(
            hazeState = hazeState,
            anchorBounds = controls.sortMenuAnchor,
            sort = controls.sort,
            viewType = controls.viewType,
            stars = controls.stars,
            onSort = {
                controls.sort = it
                controls.sortMenuOpen = false
            },
            onToggleViewType = {
                controls.viewType = if (controls.viewType == LibraryViewType.LIST)
                    LibraryViewType.GRID else LibraryViewType.LIST
                controls.sortMenuOpen = false
            },
            onStars = { value -> controls.stars = value },
            onDismiss = { controls.sortMenuOpen = false },
        )
    }
}

/**
 * The two menus belong to the very same native frosted panel as LocalFolder.
 * Source selection is distinct from sort/rating and never changes the route.
 */
@Composable
private fun FrostedUnifiedLibrarySourceMenu(
    hazeState: HazeState,
    anchorBounds: androidx.compose.ui.unit.IntRect?,
    sources: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(
        hazeState = hazeState,
        onDismiss = onDismiss,
        anchorBounds = anchorBounds,
    ) {
        FrostedMenuRow("Todas as fontes", selected == null, { onSelect(null) })
        sources.forEach { key ->
            val navidrome = sources.filter { it.startsWith("opensubsonic:") }
            val title = when {
                key == "local-mediastore" -> "Música local"
                key.startsWith("opensubsonic:") ->
                    if (navidrome.size > 1) "Navidrome ${navidrome.indexOf(key) + 1}"
                    else "Navidrome"
                else -> "Outra fonte"
            }
            FrostedMenuRow(title, selected == key, { onSelect(key) })
        }
    }
}

@Composable
private fun FrostedUnifiedLibrarySortMenu(
    hazeState: HazeState,
    anchorBounds: androidx.compose.ui.unit.IntRect?,
    sort: LocalMusicSort,
    viewType: LibraryViewType,
    stars: Int?,
    onSort: (LocalMusicSort) -> Unit,
    onToggleViewType: () -> Unit,
    onStars: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(
        hazeState = hazeState,
        onDismiss = onDismiss,
        anchorBounds = anchorBounds,
    ) {
        val grid = viewType == LibraryViewType.GRID
        FrostedMenuRow(
            label = stringResource(if (grid) R.string.switch_to_list_view else R.string.switch_to_grid_view),
            checked = false,
            onClick = onToggleViewType,
            icon = if (grid) AriaIcons.ListView else AriaIcons.GridView,
        )
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        LocalMusicSort.entries.forEach { option ->
            FrostedMenuRow(
                label = option.localizedLabel(),
                checked = option == sort,
                onClick = { onSort(option) },
            )
        }
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .padding(start = 20.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Avaliação", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.width(12.dp))
            (1..5).forEach { value ->
                IconButton(
                    onClick = { onStars(if (stars == value) null else value) },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        if (stars != null && value <= stars) Icons.Rounded.Star
                        else Icons.Rounded.StarBorder,
                        contentDescription = "Filtrar ${value} estrelas",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** Keep the established artist/album multi-action card width unchanged. */
internal val FROSTED_SETTINGS_MENU_WIDTH = 240.dp

/** Root ⋯ contains only Settings: use the existing compact one-action token. */
internal val FROSTED_ROOT_SETTINGS_SINGLE_ACTION_WIDTH =
    com.music.aria.ui.components.APPLE_SETTINGS_SINGLE_ACTION_WIDTH
/** Trim only the card's outer vertical inset; the full-width action row retains its hit target. */
internal val FROSTED_ROOT_SETTINGS_SINGLE_ACTION_VERTICAL_PADDING = 4.dp

/** Opaque canvas fallback: Haze can temporarily be missing its source while opening. */
internal fun frostedMenuPanelOpaquePlate(isDark: Boolean): Color =
    com.music.aria.ui.components.nativeCompactPlateColor(isDark, artworkElevation = null)

/**
 * Like the held-item spotlight, keep the original launcher fully visible through
 * the dimming scrim. The hole is circular, exactly centred on the native 40dp
 * button, not an added icon, background, border or oversized touch rectangle.
 * All coordinates are window pixels; the overlay may start below the status bar.
 */
internal fun frostedMenuLauncherSpotlightBounds(
    anchor: androidx.compose.ui.unit.IntRect?,
    overlayOrigin: androidx.compose.ui.unit.IntOffset,
    overlaySize: androidx.compose.ui.unit.IntSize,
    diameterPx: Int,
): Rect? {
    if (anchor == null || diameterPx <= 0 ||
        overlaySize.width <= 0 || overlaySize.height <= 0
    ) return null
    // Large/row anchors are not top-bar icons; never punch a misleading hole.
    if (anchor.width <= 0 || anchor.height <= 0 ||
        anchor.width > diameterPx * 3 / 2 || anchor.height > diameterPx * 3 / 2
    ) return null
    val diameter = minOf(diameterPx, anchor.width, anchor.height).toFloat()
    val centerX = (anchor.left.toFloat() + anchor.right.toFloat()) / 2f - overlayOrigin.x
    val centerY = (anchor.top.toFloat() + anchor.bottom.toFloat()) / 2f - overlayOrigin.y
    val radius = diameter / 2f
    val cutout = Rect(centerX - radius, centerY - radius, centerX + radius, centerY + radius)
    if (cutout.left < 0f || cutout.top < 0f ||
        cutout.right > overlaySize.width || cutout.bottom > overlaySize.height
    ) return null
    return cutout
}

/** The scrim and frosted panel both top-bar menus are drawn on. */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
internal fun FrostedMenuPanel(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    anchorBounds: androidx.compose.ui.unit.IntRect? = null,
    menuWidth: Dp = 280.dp,
    contentVerticalPadding: Dp = 8.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    // The menu owns Back just like the Popup it replaces; otherwise Android
    // navigates away from the album/playlist while the card is still open.
    BackHandler { onDismiss() }
    // Shared with the anchored catalog-source and compact ⋯ menus:
    // consistent opaque-looking neutral plate; only the page behind is dimmed.
    val darkPlate = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val solidPlate = frostedMenuPanelOpaquePlate(darkPlate)
    val reduceFilterBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    // Sort/filter cards sample the live page; only long-press cards stay solid.
    // The sort/source panels use the same native 18dp geometry.
    val shape = RoundedCornerShape(18.dp)
    val entrance = com.music.aria.ui.components.rememberFrostedMenuEntranceModifier(
        reduceMotion = LocalReduceAnimations.current,
    )
    var rootSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var popupSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var rootOrigin by remember { mutableStateOf(androidx.compose.ui.unit.IntOffset.Zero) }
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.roundToPx() }
    val margin = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.roundToPx() }
    val launcherDiameterPx = with(androidx.compose.ui.platform.LocalDensity.current) {
        com.music.aria.ui.components.AppleFloatingControlMetrics.libraryDiameter.roundToPx()
    }
    val menuScrimColor = MaterialTheme.colorScheme.scrim.copy(
        alpha = com.music.aria.ui.components.nativeCompactMenuScrimAlpha(darkPlate),
    )
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { rootSize = it }
            .onGloballyPositioned { coords ->
                val origin = coords.positionInWindow()
                rootOrigin = androidx.compose.ui.unit.IntOffset(origin.x.toInt(), origin.y.toInt())
            }
            .drawBehind {
                val spotlight = frostedMenuLauncherSpotlightBounds(
                    anchor = anchorBounds,
                    overlayOrigin = rootOrigin,
                    overlaySize = rootSize,
                    diameterPx = launcherDiameterPx,
                )
                if (spotlight == null) {
                    drawRect(menuScrimColor)
                } else {
                    // Even-odd excludes only the real circular launcher.
                    // No second control or border is painted over its glyph.
                    val mask = androidx.compose.ui.graphics.Path().apply {
                        fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                        addRect(Rect(0f, 0f, size.width, size.height))
                        addOval(spotlight)
                    }
                    drawPath(mask, menuScrimColor)
                }
            }
            .frostedMenuQuietClick(onClick = onDismiss),
        contentAlignment = Alignment.TopStart,
    ) {
        val position = if (anchorBounds == null) {
            Modifier.align(Alignment.TopEnd).padding(top = 56.dp, end = 20.dp)
        } else {
            Modifier.align(Alignment.TopStart).offset {
                com.music.aria.ui.components.anchoredFrostedMenuPosition(
                    anchor = anchorBounds,
                    popup = popupSize,
                    overlay = rootSize,
                    overlayOrigin = rootOrigin,
                    gap = gap,
                    margin = margin,
                )
            }
        }
        Surface(
            // Like NativeContextActionPlate and the Library filters, the
            // neutral base belongs to the *same clipped layer* as Haze.
            // A transparent outer Surface avoids a second opaque panel
            // competing with the live backdrop sample.
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = shape,
            shadowElevation = 0.dp,
            modifier = position
                // A fixed, window-clamped card width avoids unsupported intrinsic
                // measurement of nested scrollable legacy action rows.
                .width(
                    if (rootSize.width <= 0) menuWidth else
                        with(androidx.compose.ui.platform.LocalDensity.current) {
                            (rootSize.width - 2 * margin).coerceAtLeast(1).toDp()
                        }.coerceAtMost(menuWidth)
                )
                .then(
                    Modifier.nativeCompactMenuLiftShadow(
                        isDark = darkPlate, shape = shape,
                    ),
                )
                .onSizeChanged { popupSize = it }
                .then(entrance)
                .testTag("native-frosted-overflow")
                .clip(shape)
                .frostedMenuQuietClick(onClick = {}),
        ) {
            Box(
                Modifier.neutralFrostedMaterial(
                    shape = shape,
                    neutralColor = solidPlate,
                    hazeState = hazeState,
                    reduceBlur = reduceFilterBlur,
                ).testTag("native-frosted-neutral-material"),
            ) {
                Column(Modifier.padding(vertical = contentVerticalPadding), content = content)
            }
        }
    }
}

/**
 * A menu item owns a large accessible hit target, but should never splash
 * a bright rectangular Material ripple across the neutral frosted card.
 * This mirrors the press-neutral long-press action surface.
 */
@Composable
internal fun Modifier.frostedMenuQuietClick(
    role: Role? = null,
    interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource? = null,
    onClick: () -> Unit,
): Modifier = this.clickable(
    interactionSource = interactionSource
        ?: remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
    indication = null,
    role = role,
    onClick = onClick,
)

/** Shared frosted-menu rows follow ActionRow(Menu): text first, icon trailing. */
@Composable
internal fun FrostedMenuRow(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
) {
    val pressSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by pressSource.collectIsPressedAsState()
    val ink = MaterialTheme.colorScheme.onSurface.copy(
        alpha = com.music.aria.ui.components.nativeMenuPressInkAlpha(true, pressed),
    )
    Row(
        Modifier
            .fillMaxWidth()
            .frostedMenuQuietClick(
                role = Role.Button, interactionSource = pressSource, onClick = onClick,
            )
            .semantics { selected = checked }
            .heightIn(min = 46.dp)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = ink,
            modifier = Modifier.weight(1f),
        )
        if (icon != null) {
            Spacer(Modifier.width(14.dp))
            Icon(
                icon, contentDescription = null,
                tint = ink,
                modifier = Modifier.size(20.dp)
                    .testTag("native-frosted-trailing-icon"),
            )
        }
        if (checked) {
            Spacer(Modifier.width(14.dp))
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                tint = com.music.aria.ui.theme.appleMusicKeyColor(),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** Same Settings action for root tabs and album/artist detail overflow. */
@Composable
internal fun FrostedSettingsAction(onClick: () -> Unit) {
    FrostedMenuRow(
        label = stringResource(R.string.settings),
        checked = false,
        icon = Icons.Rounded.Settings,
        onClick = onClick,
    )
}

@Composable
private fun SongSort.localizedLabel(): String = when (this) {
    SongSort.DEFAULT -> stringResource(R.string.sort_default)
    SongSort.TITLE_ASC -> stringResource(R.string.sort_title_ascending)
    SongSort.TITLE_DESC -> stringResource(R.string.sort_title_descending)
    SongSort.DATE_ADDED_ASC -> stringResource(R.string.sort_date_added_oldest)
    SongSort.DATE_ADDED_DESC -> stringResource(R.string.sort_date_added)
}

/**
 * Whether this page id is one of the device folders — `local:downloads`,
 * `local:all` and the rest, the pages with Songs / Artists / Albums tabs.
 *
 * Asked rather than `startsWith("local:")` because that prefix covers unlike
 * pages: a folder, one downloaded playlist, and an album or artist grouped out
 * of a folder — the last two plain track listings that want the same chrome
 * every other release page gets. See [Downloads.PLAYLIST_PREFIX] and
 * [LocalGroups.PREFIX] for why they share a namespace at all.
 */
/** Downloads is a native Library category, not an account/profile page. */
internal fun shouldUseAppleDownloadsChrome(browseId: String?, settingsOpen: Boolean): Boolean =
    browseId == "local:downloads" && !settingsOpen

private fun String?.isDeviceFolder(): Boolean =
    this != null && startsWith("local:") &&
        !startsWith(Downloads.PLAYLIST_PREFIX) && !startsWith(LocalGroups.PREFIX)

/** `M:SS`/`H:MM:SS`, the same shape [String?.durationMillis] parses back. */
private fun formatDurationText(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(Locale.ROOT, minutes, seconds)
}

/**
 * How far short of the end a seek is allowed to land.
 *
 * Seeking to the final millisecond is indistinguishable from the track running
 * out, so it starts the next song — which is not what anyone dragging to the end
 * of the bar, or tapping the last line of a lyric, is asking for. A second back
 * from the end plays the outro instead.
 */
private const val SEEK_END_GUARD_MS = 1_000L

/**
 * How far a detail page scrolls before its title moves up into the bar.
 *
 * Roughly the height of the sleeve and the credit stacked above the Play pair,
 * so the two titles hand over as the header one leaves rather than sitting on
 * screen together. The bar cross-fades over 220ms, which absorbs the difference
 * between that estimate and a particular page's real header.
 */
private val DETAIL_TITLE_DROP = 320.dp

/**
 * How fast, a second, a mini-player pull has to be moving when the finger
 * lifts to decide open or closed on its own, wherever it got to — see
 * [MiniPlayerPull]. A flick is a whole gesture; only a slow pull is judged by
 * the distance it covered.
 */
private val PLAYER_PULL_FLING_VELOCITY = 400.dp

/** M3's own scrim strength, which the player's dim stands in for. */
private const val PLAYER_SCRIM_ALPHA = 0.32f

/**
 * The player sheet's shape: square, as [RectangleShape] was, but reaching a
 * whole sheet's height above the sheet's top edge.
 *
 * The sheet's Surface clips its content to this shape, and on the way down to
 * the mini player the artwork travels ahead of the sheet carrying it — up
 * above the sheet's top edge, where a plain rectangle cut it off mid-air,
 * leaving only its lower part to arrive in the bar. Nothing else is drawn
 * outside the sheet (its background is transparent and it casts no shadow),
 * so at rest this is the rectangle it replaces.
 */
private object PlayerSheetShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rectangle(Rect(0f, -size.height, size.width, size.height))
}

private const val TAB_HOME = 0
private const val TAB_EXPLORE = 1
private const val TAB_LIBRARY = 2
private const val TAB_SEARCH = 3

/**
 * What a tab's key is prefixed with in the content switcher above.
 *
 * The index is read back off it there rather than off `selectedTab`, so the
 * prefix has to be the one thing both the writing and the reading agree on.
 */
private const val TAB_KEY = "tab:"

/**
 * Source-aware link handling runs outside the AriaApp Compose body.
 * Historical YouTube links remain inert and plain text searches stay canonical.
 */
@Composable
private fun NativeExternalMusicLinkEffect(
    request: LinkRequest?,
    controllerKey: Any?,
    onUnavailable: () -> Unit,
    onSearch: (String) -> Unit,
    onResume: () -> Unit,
) {
    LaunchedEffect(request, controllerKey) {
        val pending = request ?: return@LaunchedEffect
        if (controllerKey == null) return@LaunchedEffect
        when (pending) {
            is LinkRequest.Track, is LinkRequest.Page -> onUnavailable()
            is LinkRequest.Search -> onSearch(pending.query)
            LinkRequest.Resume -> onResume()
        }
        MusicLink.handled()
    }
}

/** One native public-playlist toolbar, not a second renderer in the root app. */
@Composable
internal fun NativePublicPlaylistTopBarActions(
    playlist: com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist,
    searching: Boolean,
    onToggleSearch: () -> Unit,
    sort: com.music.aria.ui.screens.PlaylistLibrarySort,
    onSort: (com.music.aria.ui.screens.PlaylistLibrarySort) -> Unit,
    sortOpen: Boolean,
    optionsOpen: Boolean,
    onShowSort: () -> Unit,
    onShowOptions: () -> Unit,
    onOverflowAnchor: (androidx.compose.ui.unit.IntRect) -> Unit = {},
    onSortDismiss: () -> Unit,
    onOptionsDismiss: () -> Unit,
) {
    CanonicalPlaylistToolbarActions(
        hasDetail = true,
        showCreate = false,
        ratingTarget = com.music.aria.ui.screens.canonicalPublicPlaylistRatingTarget(playlist.mbid),
        searching = searching,
        onCreate = {},
        onSearch = onToggleSearch,
        onSortOrFilter = onShowSort,
        onOverflow = onShowOptions,
        overflowExpanded = optionsOpen,
        onOverflowAnchor = onOverflowAnchor,
        sortMenu = {
            com.music.aria.ui.screens.CanonicalPublicPlaylistSortMenu(
                expanded = sortOpen,
                onDismiss = onSortDismiss,
                sort = sort,
                onSort = onSort,
            )
        },

    )
}

/** Provider-neutral album toolbar. Keep Compose icon/menu groups out of the
 * oversized AriaApp bytecode method, while preserving its callbacks. */
@Composable
private fun NativeDetailAlbumTopBarActions(
    isReleaseDetail: Boolean,
    isLocalDetail: Boolean,
    browseId: String,
    title: String,
    subtitle: String,
    thumbnailUrl: String?,
    plateTint: Color,
    songs: List<Song>,
    searching: Boolean,
    onToggleSearch: () -> Unit,
    onSort: () -> Unit,
    onSortAnchor: (androidx.compose.ui.unit.IntRect) -> Unit = {},
    catalogOverflowExpanded: Boolean,
    localOverflowExpanded: Boolean = false,
    onOpenCatalogOverflow: () -> Unit,
    onCatalogOverflowAnchor: (androidx.compose.ui.unit.IntRect) -> Unit = {},
    onDismissCatalogOverflow: () -> Unit,
    onAlbumActions: () -> Unit,
) {
    val onlineMetadata = browseId.startsWith("catalog:RELEASE:") ||
        browseId.startsWith("catalog:RELEASE_GROUP:") ||
        browseId.startsWith("itunes:") || browseId.startsWith("apple_music_web:") ||
        browseId.startsWith("discogs:release:")
    val ratingTarget = remember(browseId, isReleaseDetail) {
        if (isReleaseDetail) com.music.aria.ui.screens.canonicalCatalogEntityRatingTarget(browseId)
        else null
    }
    if (songs.isNotEmpty() || onlineMetadata) {
        NativeCollectionSearchAction(
            searching = searching,
            contentDescription = stringResource(
                if (searching) R.string.close_search else R.string.search_this_list,
            ),
            onClick = onToggleSearch,
        )
    }
    if (searching) return
    if (ratingTarget != null) {
        CanonicalToolbarRatingAction(ratingTarget, if (browseId.contains(":playlist:")) "playlist" else "álbum", thumbnailUrl)
    }
    Box(Modifier.onGloballyPositioned { coords ->
        onSortAnchor(nativeMenuAnchorBounds(coords))
    }) {
        NativeCollectionSortAction(
            contentDescription = stringResource(
                if (isLocalDetail) R.string.sort_music else R.string.sort_songs,
            ),
            onClick = onSort,
        )
    }
    if (isReleaseDetail && onlineMetadata) {
        Box(Modifier.onGloballyPositioned {
            onCatalogOverflowAnchor(nativeMenuAnchorBounds(it))
        }) {
            NativeCollectionOverflowAction(
                contentDescription = stringResource(R.string.more),
                onClick = onOpenCatalogOverflow,
                expanded = catalogOverflowExpanded,
            )
        }
    } else if (isReleaseDetail && songs.isNotEmpty()) {
        Box(Modifier.onGloballyPositioned {
            onCatalogOverflowAnchor(nativeMenuAnchorBounds(it))
        }) {
            NativeCollectionOverflowAction(
                contentDescription = stringResource(R.string.more),
                onClick = onAlbumActions,
                expanded = localOverflowExpanded,
            )
        }
    }
}

@Composable
internal fun NativeLibraryTopBarSortAction(
    expanded: Boolean,
    current: LibrarySort,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    onChange: (LibrarySort) -> Unit,
) {
    Box(Modifier.testTag("native-toolbar-library-sort-anchor")) {
        NativeToolbarIconButton(
            onClick = onOpen,
            modifier = Modifier.size(40.dp).testTag("native-toolbar-library-sort-trigger"),
        ) {
            Icon(
                PlaylistEditorIcons.Sort,
                contentDescription = stringResource(R.string.sort_library),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        com.music.aria.ui.components.NativeCompactOverflowMenu(
            expanded = expanded,
            onDismissRequest = onClose,
        ) {
            LibrarySort.entries.forEach { option ->
                com.music.aria.ui.components.NativeCompactMenuItem(
                    label = option.localizedLabel(),
                    selected = option == current,
                    onClick = { onChange(option) },
                )
            }
        }
    }
}

/** Keep artist Share on the same native 40dp toolbar geometry as other actions.
 *  The system Sharesheet remains the owner of the actual share presentation. */
@Composable
internal fun NativeArtistShareTopBarButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(com.music.aria.ui.components.AppleFloatingControlMetrics.toolbarDiameter)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("native-artist-share-toolbar"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            PlaylistEditorIcons.Share,
            contentDescription = stringResource(R.string.share),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(
                com.music.aria.ui.components.AppleFloatingControlMetrics.toolbarGlyphSize,
            ),
        )
    }
}

@Composable
private fun NativeArtistShareTopBarAction(title: String) {
    val context = LocalContext.current
    NativeArtistShareTopBarButton(onClick = {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, title)
        }
        context.startActivity(Intent.createChooser(intent, title))
    })
}

@Composable
internal fun NativeUpdateTopBarAction(version: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(com.music.aria.ui.components.AppleFloatingControlMetrics.toolbarDiameter)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("native-update-topbar-action"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Rounded.Upgrade,
            contentDescription = stringResource(R.string.update_available, version),
            tint = com.music.aria.ui.theme.appleMusicKeyColor(),
            modifier = Modifier.size(com.music.aria.ui.components.AppleFloatingControlMetrics.toolbarGlyphSize),
        )
    }
}

/** Vertical alignment of Home's global Settings control with its large title. */
internal fun homeSettingsOverflowOffsetDp(
    homeVisible: Boolean,
    firstItemIndex: Int,
    scrollOffsetDp: Float,
): Float = if (homeVisible && firstItemIndex == 0) {
    (HomeFloatingActionRestOffset.value - scrollOffsetDp).coerceAtLeast(0f)
} else 0f

/** Library category transitions must not expose the retiring landing page. */
internal fun libraryCategoryRequiresImmediateExit(fromRoute: String, toRoute: String): Boolean =
    fromRoute == "unified_library" || toRoute == "unified_library"
