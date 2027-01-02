package com.music.aria.ui.screens

import com.music.aria.ui.components.NativeTypographyMetrics

import com.music.aria.ui.components.contextClick
import androidx.compose.ui.unit.Dp
import com.music.aria.sharedui.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.music.aria.ui.components.longPressMenuClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import com.music.aria.ui.theme.appleMusicKeyColor
import com.music.aria.ui.icons.AriaIcons
import com.music.aria.ui.icons.PlaylistEditorIcons
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import coil3.compose.AsyncImage
import com.music.aria.ui.components.ResilientAppleCover
import com.music.aria.data.model.BrowseItem
import com.music.aria.data.model.BrowseType
import com.music.aria.data.model.ROW_ART_PX
import com.music.aria.data.model.SearchFilter
import com.music.aria.data.model.artworkAt
import com.music.aria.data.model.SearchResult
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.Song
import com.music.aria.data.model.playingRowMatcher
import com.music.aria.data.model.UiState
import com.music.aria.data.model.SearchHistoryEntity
import com.music.aria.data.model.EntityType
import com.music.aria.ui.components.MessageState
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.components.NativeMediaCardMetrics
import androidx.compose.ui.text.font.FontWeight
import com.music.aria.ui.components.RowMoreButton
import com.music.aria.ui.components.ROW_DIVIDER_INSET
import com.music.aria.ui.components.SearchField
import com.music.aria.ui.components.SongRow
import com.music.aria.ui.player.rememberPlaybackArtworkImageModel
import com.music.aria.ui.components.SearchPlayingBars
import com.music.aria.ui.LocalReduceAnimations
import com.music.aria.ui.components.GlobalMotionPolicy
import com.music.aria.ui.components.thumbnailBorder
import com.music.aria.ui.components.songListSkeleton
import com.music.aria.ui.haptics.Haptic
import com.music.aria.ui.haptics.rememberHaptics
import java.util.Locale

/**
 * Search-only MusicBrainz identity. This model deliberately contains no Song,
 * videoId or playback URI; tapping a metadata match cannot start a YT stream.
 */
enum class CanonicalSearchKind { RECORDING, RELEASE_GROUP, RELEASE, ARTIST }

/**
 * Search artwork provenance: an inherited sleeve may be reconciled when a
 * verified group Front arrives. Null is deliberately treated as owned/unknown
 * and MUST NOT be overwritten based on a matching recording title or group.
 */
enum class CanonicalArtworkProvenance { INHERITED_RELEASE, INHERITED_GROUP }

data class CanonicalCatalogSearchRow(
    val musicBrainzId: String,
    val kind: CanonicalSearchKind,
    val title: String,
    val subtitle: String?,
    val hasCatalogedAsset: Boolean = false,
    val fromOfflineCache: Boolean = false,
    /** Edition-specific Track MBID disambiguates repeated recordings in a tracklist. */
    val trackMbid: String? = null,
    /** First release/edition date from MusicBrainz. Never synthesized from a local import. */
    val releaseDate: String? = null,
    /** Album, Single, EP, etc. Only MusicBrainz can supply this classification. */
    val releaseKind: String? = null,
    /** Cached authorized cover art; not an implied playable asset. */
    val artworkUri: String? = null,
    /** Verifiable scoped search relation returned by MusicBrainz arid, not a text match. */
    val artistScopeMbid: String? = null,
    /** Exact Release MBID explicitly listed by MusicBrainz for this recording. */
    val coverReleaseMbid: String? = null,
    /** UI decoration only: strong canonical MBID -> readable local MediaAsset. */
    val hasVerifiedLocalAsset: Boolean = false,
    /** Release -> ReleaseGroup MBID advertised by MusicBrainz; cover fallback only. */
    val coverGroupMbid: String? = null,
    /** Recording/release Track duration from MusicBrainz; never inferred from UI title. */
    val durationMs: Long? = null,
    /** Secondary MusicBrainz ReleaseGroup type evidence, never inferred from a title. */
    val secondaryTypes: String? = null,
    /** Only set on Recording art adopted from a known MusicBrainz edition or group. */
    val artworkProvenance: CanonicalArtworkProvenance? = null,
    /** Complete MusicBrainz release/group artist credit IDs; not persisted in Room. */
    val artistCreditMbids: List<String>? = null,
    /** Title of the exact verified Official audio edition on a public artist
     * Recording. Display-only; never grants audio access or creates a ReleaseId. */
    val officialReleaseTitle: String? = null,
    /** Exact-storefront artwork proof. Never infer this from names. */
    val appleStoreUrl: String? = null,
    val appleStoreBadgeUrl: String? = null,
    /** Positive MusicBrainz release-group tags from the current source response only. */
    val editorialGenreTags: List<String> = emptyList(),
    /** Source recording title without presentation-only track numbering. */
    val recordingTitle: String? = null,
    /** Exact recording identifier observed in the source response, for visual matching. */
    val recordingIsrc: String? = null,
    /** Optional exact signed source identity nomination; not an artwork match. */
    val artworkIdentityHint:com.music.aria.data.model.CatalogArtworkIdentityHint?=null,
)

/**
 * Indexed Server result. A canonical recording may have one or several server
 * assets, but the UI receives only a verified opaque mediaAssetId/providerKey,
 * not the private provider's URL, track id or authentication credentials.
 */
data class CanonicalServerSearchRow(
    val recordingId: String,
    val mediaAssetId: String,
    val providerKey: String,
    val title: String,
    val artistDisplay: String,
    /** Trusted provider artwork, never an audio stream or provider-native key. */
    val artworkUri: String? = null,
)

/** One navigable step; its rows are metadata identities, not video IDs. */
data class CanonicalCatalogDetailPage(
    val title: String,
    val summary: String?,
    val rows: List<CanonicalCatalogSearchRow>,
    val artworkUri: String? = null,
    /** Next MusicBrainz browse offset, which must use returned row count. */
    val nextOffset: Int? = null,
    val totalCount: Int? = null,
    /** Exact editions of the opened ReleaseGroup, separate from track recordings. */
    val editionRows: List<CanonicalCatalogSearchRow> = emptyList(),
    /** MusicBrainz groups from one exact artist scope, not title matches. */
    val artistRelatedRows: List<CanonicalCatalogSearchRow> = emptyList(),
)

/** A verified public playlist row is metadata, not a playable Song. */
data class CanonicalPublicPlaylistSearchRow(
    val mbid: String,
    val title: String,
    val creator: String,
    val artworkUri: String?,
)

/** Signed index results complement the selected storefront; native IDs stay separate. */
data class IndexedCatalogSearchSupplement(
    val rows:List<CanonicalCatalogSearchRow>,val hasMore:Boolean,val loading:Boolean,val onLoadMore:()->Unit,
)

/** Provider-neutral rows contributed to the same catalog result list. */
data class NativeCatalogSearchUiRow(
    val key:String,val title:String,val subtitle:String,val artworkUri:String?,val artistPortrait:Boolean,
    val cover:(@Composable (Modifier)->Unit)?=null,
)
data class NativeCatalogSearchSupplement(
    val rows:List<NativeCatalogSearchUiRow>,val hasMore:Boolean,val loading:Boolean,
    val onOpen:(String)->Unit,val onLoadMore:()->Unit,
)

@Composable
fun SearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    filter: SearchFilter,
    currentSong: Song?,
    isPlaying: Boolean,
    onFilterChange: (SearchFilter) -> Unit,
    results: UiState<List<SearchResult>>?,
    loadingMore: Boolean,
    onLoadMore: () -> Unit,
    listState: LazyListState,
    scrollResetTrigger: Int,
    focusRequested: Boolean,
    onFocusHandled: () -> Unit,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
    onTopResultPlay: (Song) -> Unit,
    onTopResultPlaylist: (Song) -> Unit,
    onBrowseClick: (BrowseItem) -> Unit,
    /**
     * Holding an album or playlist hit rather than tapping it — the same menu
     * the shelves open, so a release found by searching can go on the queue
     * without a trip through its page.
     */
    onBrowseLongPress: ((BrowseItem) -> Unit)? = null,
    history: List<SearchHistoryEntity>,
    suggestions: List<String>,
    typeaheadResults: List<SearchResult>,
    onSubmit: () -> Unit,
    onSuggestionClick: (String) -> Unit,
    onHistoryClick: (SearchHistoryEntity) -> Unit,
    onHistoryRemove: (String) -> Unit,
    onHistoryClear: () -> Unit,
    /** Long-press handler for typeahead rows — opens the song actions sheet. */
    onTypeaheadLongPress: ((Song) -> Unit)? = null,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    /**
     * Room above the search field. The phone's frosted bar floats over the top
     * of the tab, so the field has to clear it; the desktop has no such bar.
     */
    topPadding: Dp,
    /**
     * Whether the page draws its own search field. The desktop's sidebar has
     * the one search box the window needs, so the page there is results only.
     */
    showField: Boolean = true,
    /**
     * Whether the page is searching the device's Local Music folder instead of
     * YouTube. The phone's top bar flips this; the desktop never does.
     */
    searchingLibrary: Boolean = false,
    /** Whether the page is showing the enabled addons' combined results; see [addonResults]. */
    searchingAddons: Boolean = false,
    /** Public MusicBrainz discovery shows metadata-only rows with no play actions. */
    searchingCanonical: Boolean = false,
    /** Reuses the existing MusicBrainz/Apple row renderers according to source priority. */
    catalogSearchMusicBrainzVisible: Boolean = false,
    canonicalResults: UiState<List<CanonicalCatalogSearchRow>>? = null,
    canonicalPublicPlaylists: UiState<List<CanonicalPublicPlaylistSearchRow>>? = null,
    onCanonicalPlaylistOpen: (CanonicalPublicPlaylistSearchRow) -> Unit = {},
    onCanonicalPlaylistLongPress: ((CanonicalPublicPlaylistSearchRow) -> Unit)? = null,
    canonicalDetail: UiState<CanonicalCatalogDetailPage>? = null,
    onCanonicalOpen: (CanonicalCatalogSearchRow) -> Unit = {},
    onCanonicalLongPress: ((CanonicalCatalogSearchRow) -> Unit)? = null,
    onCanonicalRecordingInfo: (CanonicalCatalogSearchRow) -> Unit = {},
    onCanonicalBack: () -> Unit = {},
    onCanonicalLoadMore: () -> Unit = {},
    canonicalLoadingMore: Boolean = false,
    onCanonicalSearchLoadMore: () -> Unit = {},
    canonicalSearchHasMore: Boolean = false,
    canonicalSearchLoadingMore: Boolean = false,
    /** Only called for MBIDs that have a cataloged asset; Playback revalidates. */
    onCanonicalPlay: (String) -> Unit = {},
    onCanonicalAddToQueue: (String) -> Unit = {},
    /** Canonical remote assets, not source-owned stream URLs. */
    serverResults: UiState<List<CanonicalServerSearchRow>>? = null,
    onServerPlay: (CanonicalServerSearchRow) -> Unit = {},
    /** Verified server assets have their own long-press route in the host. */
    onServerLongPress: ((CanonicalServerSearchRow) -> Unit)? = null,
    /** The Addons source's tracks for the submitted query; null until one is submitted. */
    addonResults: UiState<List<Song>>? = null,
    /** Words searched in the Addons tab before, newest first; shown while the field is empty. */
    addonHistory: List<String> = emptyList(),
    onAddonHistoryClick: (String) -> Unit = {},
    onAddonHistoryRemove: (String) -> Unit = {},
    onAddonHistoryClear: () -> Unit = {},
    /** The Library source's tracks for [query]; null while nothing is typed. */
    libraryResults: UiState<List<Song>>? = null,
    /** Files on the device are a running order to play through, not a station seed. */
    onLibrarySongClick: (List<Song>, Int) -> Unit = onSongClick,
    /** An authorized addon song never inherits local MediaStore provenance. */
    onAddonSongClick: (List<Song>, Int) -> Unit = onLibrarySongClick,
    /**
     * The user-facing General / Server / Local switcher, full width at the head of the page. Up
     * only while the field is empty: once something is typed the page is
     * about the results, and the switcher would just push them down.
     */
    sourceSwitcher: (@Composable () -> Unit)? = null,
    /** Apple storefront-native products; never cast their IDs to MusicBrainz. */
    appleResults: UiState<List<AppleEditorialSearchRow>>? = null,
    appleArtistResults: UiState<List<AppleEditorialSearchRow>>? = null,
    appleTrackResults: UiState<List<AppleEditorialTrackSearchRow>>? = null,
    onAppleOpen: (AppleEditorialSearchRow) -> Unit = {},
    onAppleTrackOpen: (AppleEditorialTrackSearchRow) -> Unit = {},
    onAppleHold: ((AppleEditorialSearchRow) -> Unit)? = null,
    onAppleTrackHold: ((AppleEditorialTrackSearchRow) -> Unit)? = null,
    applePaging: Map<AppleSearchSection, AppleSearchPageStatus> = emptyMap(),
    onAppleLoadMore: (AppleSearchSection) -> Unit = {},
    /** Discogs Artist IDs are separate provider-native metadata identities. */
    discogsArtistResults: UiState<List<DiscogsNativeArtistSearchRow>>? = null,
    onDiscogsArtistOpen: (DiscogsNativeArtistSearchRow) -> Unit = {},
    discogsHasMore: Boolean = false,
    onDiscogsLoadMore: () -> Unit = {},
    discogsReleaseResults: UiState<List<DiscogsNativeReleaseSearchRow>>? = null,
    onDiscogsReleaseOpen: (DiscogsNativeReleaseSearchRow) -> Unit = {},
    discogsReleaseHasMore: Boolean = false,
    onDiscogsReleaseLoadMore: () -> Unit = {},
    discogsArtistLoadingMore: Boolean = false,
    discogsReleaseLoadingMore: Boolean = false,
    /** Mirrors the actual ViewModel submit state; Local remains live while typing. */
    searchCommitted: Boolean = false,
    appleResultTabs: Boolean = false,
    /** Provider-neutral genre/subgenre navigation; it is not a fake catalog hit. */
    categorySearchResults: List<ShelfItem> = emptyList(),
    onCategoryOpen: (ShelfItem) -> Unit = {},
    indexedCatalogSupplement: IndexedCatalogSearchSupplement? = null,
    nativeCatalogSupplement: NativeCatalogSearchSupplement? = null,
    /** Android unified search admits only independently confirmed rows. */
    verifiedPublicCatalog: Boolean = false,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    // Tapping the search tab from the nav bar sets focusRequested;
    // respond by focusing the field and opening the keyboard.
    LaunchedEffect(focusRequested) {
        if (focusRequested && showField) {
            focusRequester.requestFocus()
            keyboardController?.show()
            onFocusHandled()
        }
    }
    // Search keeps one list state while its contents change. Reset it for each
    // new request so choosing a recent search cannot inherit the history's
    // previous scroll position (or a previous result page's position).
    var appliedScrollReset by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(scrollResetTrigger, listState) {
        if (scrollResetTrigger > 0 && scrollResetTrigger != appliedScrollReset) {
            listState.scrollToItem(0)
        }
        appliedScrollReset = scrollResetTrigger
    }
    // A non-empty suggestion list means the field is mid-edit — see
    // MainViewModel.suggestions. Nothing below it is worth showing while it is
    // up: the results are for whatever was searched before this edit began,
    // and so are the filter tabs above them.
    val suggesting = suggestions.isNotEmpty() && !searchingLibrary && !searchingAddons && !searchingCanonical
    // Live media results arrive from the parallel typeahead pipeline; show
    // them only while the user is still typing (suggestions visible), so they
    // appear as a dropdown beneath the text completions rather than floating
    // after the search has committed.
    val showTypeahead = typeaheadResults.isNotEmpty() && suggesting
    // Compact General results first, and reveal already fetched Apple products
    // before spending a separate source-specific paging request.
    var appleGeneralVisibleRows by key(query) { rememberSaveable { mutableIntStateOf(20) } }
    var discogsGeneralVisibleRows by key(query) { rememberSaveable { mutableIntStateOf(20) } }
    val pinnedMixedMore = !verifiedPublicCatalog && searchingCanonical && searchCommitted &&
        filter == SearchFilter.ALL && canonicalDetail == null && query.isNotBlank()
    val discogsMixedMore = pinnedMixedMore && !catalogSearchMusicBrainzVisible &&
        (discogsArtistResults != null || discogsReleaseResults != null)
    val discogsArtistRows = (discogsArtistResults as? UiState.Success)?.data.orEmpty()
    val discogsReleaseRows = (discogsReleaseResults as? UiState.Success)?.data.orEmpty()
    val discogsUnshown = discogsMixedMore && discogsUnifiedSearchEntries(
        query, discogsArtistRows, discogsReleaseRows,
    ).size > discogsGeneralVisibleRows
    val discogsNext = if (discogsMixedMore) discogsUnifiedNextPage(
        query, discogsArtistRows, discogsHasMore, discogsReleaseHasMore,
    ) else null
    val discogsContinuationLoading = discogsUnifiedContinuationLoading(
        discogsUnshown, discogsNext, discogsArtistLoadingMore, discogsReleaseLoadingMore,
    )
    LaunchedEffect(listState, results, loadingMore, searchingLibrary, searchingAddons, searchingCanonical) {
        if (results !is UiState.Success || searchingLibrary || searchingAddons || searchingCanonical) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
        }.collect { (lastVisible, total) ->
            if (!loadingMore && total > 0 && lastVisible >= total - 4) onLoadMore()
        }
    }
    // Every catalog lane continues from its actual cursor on the user's forward drag.
    // Reveal buffered results before another provider request. A failed provider page may
    // be retried by another drag; no button or technical label is added to the catalog.
    val appleAr=(appleArtistResults as? UiState.Success)?.data.orEmpty()
    val appleTr=(appleTrackResults as? UiState.Success)?.data.orEmpty()
    val appleAl=(appleResults as? UiState.Success)?.data.orEmpty()
    val appleUnshown=filter==SearchFilter.ALL&&appleUnifiedSearchEntries(query,appleAr,appleTr,appleAl).size>appleGeneralVisibleRows
    val appleNext=if(filter==SearchFilter.ALL)appleUnifiedNextPage(query,appleAr,appleTr,appleAl,applePaging)else null
    val appleSection=when(filter){
        SearchFilter.ARTISTS->AppleSearchSection.ARTISTS
        SearchFilter.ALBUMS->AppleSearchSection.ALBUMS
        SearchFilter.SONGS->AppleSearchSection.TRACKS
        else->null
    }
    val appleStatus=appleSection?.let(applePaging::get)
    val indexNext:(()->Unit)?=indexedCatalogSupplement?.takeIf{it.hasMore&&!it.loading}?.onLoadMore
    val baseNext:(()->Unit)?=when{
        !searchingCanonical||!searchCommitted||query.isBlank()->null
        verifiedPublicCatalog&&canonicalDetail==null->null
        canonicalDetail!=null->if(canonicalDetail is UiState.Success&&canonicalDetail.data.nextOffset!=null&&!canonicalLoadingMore)onCanonicalLoadMore else null
        filter==SearchFilter.PLAYLISTS->null
        catalogSearchMusicBrainzVisible->if(canonicalSearchHasMore&&!canonicalSearchLoadingMore)onCanonicalSearchLoadMore else null
        discogsArtistResults!=null||discogsReleaseResults!=null->when(filter){
            SearchFilter.ALL->when{
                discogsContinuationLoading->null
                discogsUnshown->({discogsGeneralVisibleRows+=20})
                discogsNext==DiscogsUnifiedSearchNext.ARTISTS->onDiscogsLoadMore
                discogsNext==DiscogsUnifiedSearchNext.RELEASES->onDiscogsReleaseLoadMore
                else->indexNext
            }
            SearchFilter.ARTISTS->if(discogsHasMore&&!discogsArtistLoadingMore)onDiscogsLoadMore else indexNext.takeUnless{discogsArtistLoadingMore}
            SearchFilter.ALBUMS->if(discogsReleaseHasMore&&!discogsReleaseLoadingMore)onDiscogsReleaseLoadMore else indexNext.takeUnless{discogsReleaseLoadingMore}
            else->indexNext
        }
        filter==SearchFilter.ALL->when{
            applePaging.values.any{it.loadingMore}->null
            appleUnshown->({appleGeneralVisibleRows+=20})
            appleNext!=null->({onAppleLoadMore(appleNext)})
            else->indexNext
        }
        appleSection!=null&&appleStatus?.loadingMore==true->null
        appleSection!=null&&appleStatus?.let{it.hasMore||it.retryableError}==true->({onAppleLoadMore(appleSection)})
        else->indexNext
    }
    val contributedNext=nativeCatalogSupplement?.takeIf{it.hasMore&&!it.loading}?.onLoadMore
    var nextContributed by remember(query,filter){mutableStateOf(true)}
    val autoNext:(()->Unit)?=if(contributedNext!=null&&baseNext!=null){
        { if(nextContributed)contributedNext()else baseNext();nextContributed=!nextContributed }
    }else contributedNext?:baseNext
    Column(modifier = modifier.fillMaxSize()) {
        // Search field and filter tabs stay fixed at the top, outside the
        // scrolling list, so they're always reachable rather than scrolling
        // away with the results or recent searches beneath them.
        // The FrostedTopBar is visible on this tab (showing "Search"), so we
        // clear it fully — status bar inset + bar height + breathing gap — so
        // the search field sits cleanly below the bar instead of overlapping it.
        Column(modifier = Modifier.padding(top = topPadding)) {
            if (showField) {
                SearchField(
                    query = query,
                    onQueryChange = onQueryChange,
                    onSubmit = onSubmit,
                    focusRequester = focusRequester,
                    nativeCatalogChrome = appleResultTabs || searchingCanonical,
                    placeholder = if (searchingLibrary) {
                        stringResource(Res.string.search_library_hint)
                    } else if (searchingAddons) {
                        stringResource(Res.string.search_server_hint)
                    } else {
                        stringResource(Res.string.search_hint)
                    },
                    modifier = Modifier.padding(start = PAGE_GUTTER, end = PAGE_GUTTER, bottom = 4.dp),
                )
            }
            if (sourceSwitcher != null && !searchCommitted && query.isNotBlank()) {
                // Source origins remain selectable while a query is visible,
                // so changing General ↔ Server ↔ Local does not require the
                // user to clear and retype the same artist or release.
                Box(Modifier.padding(start = PAGE_GUTTER, end = PAGE_GUTTER, bottom = 4.dp)) {
                    sourceSwitcher()
                }
            }
            // The filters only mean something once there is a result set to narrow;
            // they stay up for an empty or failed search too, or picking a filter
            // that finds nothing would take away the control needed to leave it.
            // They are YouTube's categories, so the Library source has none.
            // Catalog searches have artist/album/recording types too. The
            // underlying source is metadata, not a separate user-facing tab.
            // YouTube-only video/playlist filters are never offered there.
            if ((if (appleResultTabs) searchCommitted else !suggesting) &&
                !searchingLibrary && !searchingAddons &&
                (!searchingCanonical || canonicalDetail == null) &&
                (results != null || (searchingCanonical &&
                    (verifiedPublicCatalog || categorySearchResults.isNotEmpty() || canonicalResults != null || appleResults != null ||
                        appleArtistResults != null || appleTrackResults != null ||
                        discogsArtistResults != null ||
                        discogsReleaseResults != null)))
            ) {
                SearchFilterTabs(
                    appleStyle = appleResultTabs,
                    filter = filter,
                    onFilterChange = onFilterChange,
                    available = if (searchingCanonical) listOf(
                        SearchFilter.ALL, SearchFilter.ARTISTS,
                        SearchFilter.ALBUMS, SearchFilter.SONGS,
                        SearchFilter.PLAYLISTS,
                    ) else SearchFilter.entries,
                )
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().catalogContinuationGesture(
                enabled=autoNext!=null,pageKey=Triple(query,filter,listState.layoutInfo.totalItemsCount),
                atEnd={val info=listState.layoutInfo;info.totalItemsCount>0&&(info.visibleItemsInfo.lastOrNull()?.index?:-1)>=info.totalItemsCount-1},
                onNext={autoNext?.invoke()},
            ),
            contentPadding = PaddingValues(
                bottom = contentPadding.calculateBottomPadding(),
            ),
        ) {
            when {
                searchingCanonical -> {
                    val editingCatalog = canonicalSearchEditing(
                        query, searchCommitted, canonicalDetail != null,
                    )
                    if (!editingCatalog && filter == SearchFilter.ALL &&
                        query.isNotBlank() && canonicalDetail == null
                    ) {
                        canonicalCategorySearchRows(categorySearchResults, onCategoryOpen)
                    }
                    if (editingCatalog) {
                        // Editing is typeahead, not a results grid. Category
                        // navigation uses the native magnifying-glass suggestion
                        // visual and only becomes a category tile after Submit.
                        if (filter == SearchFilter.ALL) {
                            items(
                                categorySearchResults.take(3),
                                key = { "canonical:genre-suggestion:" + it.browseId },
                            ) { category ->
                                SuggestionRow(
                                    term = category.title,
                                    isQueryAction = true,
                                    onFill = null,
                                    onClick = {
                                        // Preview is a query suggestion, not category navigation.
                                        submitCanonicalGenrePreview(category, onSuggestionClick)
                                        focusManager.clearFocus()
                                        keyboardController?.hide()
                                    },
                                )
                            }
                        }
                        // Only locally known text, not invented Apple/server completions:
                        // an explicit action for the typed query plus matching history.
                        val known = canonicalRecentSearchEntries(history)
                            .map { it.title }
                            .filter { it.startsWith(query, ignoreCase = true) &&
                                !it.equals(query, ignoreCase = true) }
                            .distinct()
                            .take(2)
                        item(key = "canonical:typed-query-suggestion") {
                            SuggestionRow(
                                term = query.trim(),
                                isQueryAction = true,
                                onFill = null,
                                onClick = {
                                    onSubmit()
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                },
                            )
                        }
                        itemsIndexed(known, key = { _, term -> "canonical:completion:$term" }) { _, term ->
                            SuggestionRow(
                                term = term,
                                isQueryAction = false,
                                onFill = { onQueryChange(term) },
                                onClick = {
                                    onSuggestionClick(term)
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                },
                            )
                        }
                        // The ViewModel already resolves cached MusicBrainz
                        // artists/recordings while typing. Reuse those real
                        // identities without any new network requests.
                        val cachedMatches = if(verifiedPublicCatalog)emptyList() else (canonicalResults as? UiState.Success)
                            ?.data.orEmpty()
                        itemsIndexed(
                            canonicalRowsForQuery(
                                cachedMatches, query, SearchFilter.ALL,
                            ).take(5),
                            key = { _, row ->
                                "canonical:cached:" + row.kind + ":" +
                                    (row.trackMbid ?: row.musicBrainzId)
                            },
                        ) { _, row ->
                            val kind = when (row.kind) {
                                CanonicalSearchKind.RECORDING -> stringResource(Res.string.canonical_recording_kind)
                                CanonicalSearchKind.RELEASE_GROUP -> stringResource(Res.string.canonical_group_kind)
                                CanonicalSearchKind.RELEASE -> stringResource(Res.string.canonical_release_kind)
                                CanonicalSearchKind.ARTIST -> stringResource(Res.string.canonical_artist_kind)
                            }
                            NativeSearchResultRow(
                                row = canonicalNativeSearchRowUi(row, kind),
                                onLongPress = onCanonicalLongPress?.let { held -> { held(row) } },
                                onClick = when {
                                    row.kind != CanonicalSearchKind.RECORDING -> ({ onCanonicalOpen(row) })
                                    row.hasCatalogedAsset -> ({ onCanonicalPlay(row.musicBrainzId) })
                                    else -> ({ onCanonicalRecordingInfo(row) })
                                },
                            )
                        }
                    }
                    if (query.isBlank() &&
                        canonicalResults == null && canonicalDetail == null
                    ) {
                        val recent = canonicalRecentSearchEntries(history)
                        if (recent.isEmpty()) {
                            item { MessageState(stringResource(Res.string.canonical_search_start)) }
                        } else {
                            recentSearches(
                                history = recent,
                                currentSong = currentSong,
                                isPlaying = isPlaying,
                                onClick = onHistoryClick,
                                onRemove = onHistoryRemove,
                                onClear = onHistoryClear,
                            )
                        }
                    } else if (canonicalSearchEditing(query, searchCommitted, canonicalDetail != null)) {
                        // Native pre-submit suggestions above own the editing state.
                    } else if (verifiedPublicCatalog && canonicalDetail == null) {
                        // The single verified projection below owns all
                        // public results. Never fall back to raw legacy or
                        // index candidates when evidence is absent.
                        if(nativeCatalogSupplement?.rows?.isNotEmpty()!=true){
                            if(nativeCatalogSupplement?.loading==true)
                                songListSkeleton(keyPrefix="reference:verified",circular=filter==SearchFilter.ARTISTS)
                            else if(categorySearchResults.isEmpty()||filter!=SearchFilter.ALL)
                                item { MessageState(stringResource(Res.string.canonical_empty_search)) }
                        }
                    } else if (filter == SearchFilter.PLAYLISTS && canonicalDetail == null) {
                        canonicalPublicPlaylistSearchResults(
                            canonicalPublicPlaylists, onCanonicalPlaylistOpen,
                            onCanonicalPlaylistLongPress,
                        )
                    } else if (nativeCatalogSupplement?.rows?.isNotEmpty()==true&&canonicalDetail==null&&
                        nativeCatalogCanOwnVisibleResults(
                            catalogSearchMusicBrainzVisible,canonicalResults,query,filter,
                            appleArtistResults,appleTrackResults,appleResults,discogsArtistResults,discogsReleaseResults,
                        )) {
                        // The independently admitted native rows render below,
                        // instead of showing an inaccurate empty-primary message.
                    } else if (catalogSearchMusicBrainzVisible && canonicalDetail == null) {
                        canonicalMusicBrainzResults(
                            query, canonicalResults, canonicalDetail, filter,
                            onCanonicalOpen, onCanonicalLongPress, onCanonicalBack,
                            onCanonicalLoadMore, canonicalLoadingMore,
                            onCanonicalSearchLoadMore, canonicalSearchHasMore,
                            canonicalSearchLoadingMore,
                            onCanonicalPlay, onCanonicalAddToQueue,
                            onCanonicalRecordingInfo, appleResultTabs,
                            showInlineSearchMore = true,
                        )
                    } else if ((discogsArtistResults != null ||
                        discogsReleaseResults != null) && canonicalDetail == null) {
                        if (filter == SearchFilter.ALL) {
                            // One list of source-owned results. Type sections
                            // exist only in the native search filter tabs.
                            discogsUnifiedSearchRows(
                                query, discogsArtistResults, discogsReleaseResults,
                                onDiscogsArtistOpen, onDiscogsReleaseOpen,
                                visibleLimit = discogsGeneralVisibleRows,
                            )
                            if (!pinnedMixedMore && (discogsUnshown || discogsNext != null)) {
                                item(key = "discogs:general:more") {
                                    NativeCatalogSearchLoadMore(
                                        label = stringResource(Res.string.canonical_more_results),
                                        onClick = {
                                            if (discogsUnshown) discogsGeneralVisibleRows += 20
                                            else when (discogsNext) {
                                                DiscogsUnifiedSearchNext.ARTISTS -> onDiscogsLoadMore()
                                                DiscogsUnifiedSearchNext.RELEASES -> onDiscogsReleaseLoadMore()
                                                null -> Unit
                                            }
                                        },
                                        enabled = !discogsContinuationLoading,
                                        loading = discogsContinuationLoading,
                                        modifier = Modifier.fillMaxWidth().padding(
                                            start = PAGE_GUTTER, end = PAGE_GUTTER,
                                            top = 12.dp, bottom = 8.dp,
                                        ),
                                    )
                                }
                            }
                        } else if (filter == SearchFilter.ARTISTS) {
                            discogsNativeArtistRows(
                                query, discogsArtistResults, onDiscogsArtistOpen,
                                discogsHasMore, onDiscogsLoadMore, discogsArtistLoadingMore,
                            )
                        } else if (filter == SearchFilter.ALBUMS) {
                            discogsNativeReleaseRows(
                                discogsReleaseResults, onDiscogsReleaseOpen,
                                discogsReleaseHasMore, onDiscogsReleaseLoadMore, discogsReleaseLoadingMore,
                            )
                        }
                        if (filter == SearchFilter.SONGS) {
                            item(key = "discogs:search:no-recording-index") {
                                MessageState("O Discogs disponibiliza lançamentos e suas listas de faixas, mas não uma busca de músicas reproduzíveis.")
                            }
                        }
                    } else if (filter == SearchFilter.ARTISTS && canonicalDetail == null) {
                        appleEditorialArtistRows(
                            appleArtistResults, onAppleOpen,
                            onHold = onAppleHold,
                            paging = applePaging[AppleSearchSection.ARTISTS],
                            onLoadMore = { onAppleLoadMore(AppleSearchSection.ARTISTS) },
                        )
                    } else if (filter == SearchFilter.ALBUMS && canonicalDetail == null) {
                        appleEditorialAlbumRows(
                            appleResults, onAppleOpen,
                            onHold = onAppleHold,
                            paging = applePaging[AppleSearchSection.ALBUMS],
                            onLoadMore = { onAppleLoadMore(AppleSearchSection.ALBUMS) },
                        )
                    } else if (filter == SearchFilter.SONGS && canonicalDetail == null) {
                        appleEditorialTrackRows(
                            appleTrackResults, onAppleTrackOpen,
                            onHold = onAppleTrackHold,
                            paging = applePaging[AppleSearchSection.TRACKS],
                            onLoadMore = { onAppleLoadMore(AppleSearchSection.TRACKS) },
                        )
                    } else if (filter == SearchFilter.ALL && canonicalDetail == null &&
                        query.isNotBlank()
                    ) {
                        // One mixed and relevancy-led Apple result list, exactly
                        // the same native row structure as MusicBrainz. Types
                        // are separated ONLY by the existing filter tabs.
                        appleUnifiedSearchRows(
                            query = query,
                            artists = appleArtistResults,
                            tracks = appleTrackResults,
                            albums = appleResults,
                            onOpen = onAppleOpen,
                            onTrackOpen = onAppleTrackOpen,
                            onHold = onAppleHold,
                            onTrackHold = onAppleTrackHold,
                            paging = applePaging,
                            onLoadMore = onAppleLoadMore,
                            visibleLimit = appleGeneralVisibleRows,
                            onRevealMore = { appleGeneralVisibleRows += 20 },
                            // The native footer is a real list item, never an overlay on results.
                            showInlineFooter = true,
                        )
                    } else {
                        canonicalMusicBrainzResults(
                            query, canonicalResults, canonicalDetail, filter,
                            onCanonicalOpen, onCanonicalLongPress, onCanonicalBack,
                            onCanonicalLoadMore, canonicalLoadingMore,
                            onCanonicalSearchLoadMore, canonicalSearchHasMore,
                            canonicalSearchLoadingMore,
                            onCanonicalPlay, onCanonicalAddToQueue,
                            onCanonicalRecordingInfo, appleResultTabs,
                            showInlineSearchMore = true,
                        )
                    }
                }
                searchingAddons && serverSearchEditing(query, searchCommitted) -> {
                    // Server search is explicit; the backend has no verified
                    // live-suggestion API. The typed action and stored terms
                    // are the only pre-submit suggestions.
                    item(key = "server:typed-query-suggestion") {
                        SuggestionRow(
                            term = query.trim(),
                            isQueryAction = true,
                            onFill = null,
                            onClick = {
                                onSubmit()
                                focusManager.clearFocus()
                                keyboardController?.hide()
                            },
                        )
                    }
                    val knownTerms = addonHistory
                        .filter { it.startsWith(query, ignoreCase = true) &&
                            !it.equals(query, ignoreCase = true) }
                        .distinct()
                        .take(2)
                    itemsIndexed(
                        knownTerms,
                        key = { _, term -> "server:known-completion:$term" },
                    ) { _, term ->
                        SuggestionRow(
                            term = term,
                            isQueryAction = false,
                            onFill = { onQueryChange(term) },
                            onClick = {
                                onAddonHistoryClick(term)
                                focusManager.clearFocus()
                                keyboardController?.hide()
                            },
                        )
                    }
                }
                searchingLibrary || searchingAddons -> {
                    val serverFailure = if (searchingAddons && query.isNotBlank()) {
                        canonicalServerSearchErrorWithoutFallback(serverResults, addonResults)
                    } else null
                    when {
                        searchingAddons && query.isNotBlank() && canonicalServerSearchPendingWithoutFallback(
                            serverResults, addonResults,
                        ) -> songListSkeleton(keyPrefix = "skeleton:search:server")
                        serverFailure != null -> item(key = "server:provider-error") {
                            MessageState(serverFailure)
                        }
                        searchingLibrary ||
                            serverResults !is UiState.Success || serverResults.data.isEmpty() ||
                            addonResults !is UiState.Success || addonResults.data.isNotEmpty() ->
                            librarySearchResults(
                                query = query.trim(),
                                results = if (searchingAddons) addonResults else libraryResults,
                                addons = searchingAddons,
                                addonHistory = addonHistory,
                                onAddonHistoryClick = onAddonHistoryClick,
                                onAddonHistoryRemove = onAddonHistoryRemove,
                                onAddonHistoryClear = onAddonHistoryClear,
                                currentSong = currentSong,
                                isPlaying = isPlaying,
                                onSongClick = if (searchingAddons) onAddonSongClick else onLibrarySongClick,
                                onSongLongPress = onSongLongPress,
                                onSongSwipe = onSongSwipe,
                                appleStyle = appleResultTabs,
                            )
                    }
                }
                suggesting -> {
                    searchSuggestions(
                        suggestions = suggestions,
                        // Picking one is done typing, so the keyboard comes down
                        // with it and the results get the whole screen.
                        onClick = { term ->
                            onSuggestionClick(term)
                            focusManager.clearFocus()
                        },
                        onFill = onQueryChange,
                    )
                    if (showTypeahead) {
                        searchTypeaheadDropdown(
                            typeaheadResults = typeaheadResults,
                            onSongClick = { song -> onTopResultPlay(song) },
                            onSongLongPress = onTypeaheadLongPress,
                            onBrowseClick = { item ->
                                onBrowseClick(item)
                            },
                            currentSong = currentSong,
                            isPlaying = isPlaying,
                        )
                    }
                }
                results == null -> if (history.isEmpty()) {
                    // Even a legacy presentation fallback must not advertise
                    // the removed YouTube Music discovery backend on Android.
                    item { MessageState(stringResource(Res.string.canonical_search_start)) }
                } else {
                    recentSearches(
                        history = history,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                        onClick = onHistoryClick,
                        onRemove = onHistoryRemove,
                        onClear = onHistoryClear,
                    )
                }
                results is UiState.Loading -> songListSkeleton(circular = filter == SearchFilter.ARTISTS)
                results is UiState.Error -> item { MessageState(results.message) }
                results is UiState.Success -> {
                    val tracks = results.data
                        .mapNotNull { row -> when (row) {
                            is SearchResult.TopTrack -> row.song
                            is SearchResult.Track -> row.song
                            is SearchResult.Browse -> null
                            else -> null
                        } }
                    val isCurrentRow = playingRowMatcher(tracks, currentSong)
                    val topResult = results.data.filterIsInstance<SearchResult.TopTrack>().firstOrNull()
                    if (filter == SearchFilter.ALL && topResult != null) {
                        item(key = "search:top-result:${topResult.song.videoId}") {
                            TopResultCard(
                                song = topResult.song,
                                onPlay = { onTopResultPlay(topResult.song) },
                                onPlaylist = { onTopResultPlaylist(topResult.song) },
                                onLongPress = { onSongLongPress(topResult.song) },
                            )
                        }
                    }
                    searchSections(results.data, filter).forEach { section ->
                        if (!appleResultTabs) section.title?.let { title ->
                            item(key = "search-section:$title") {
                                Text(
                                    text = title,
                                    modifier = Modifier.padding(
                                        start = PAGE_GUTTER,
                                        end = PAGE_GUTTER,
                                        top = 16.dp,
                                        bottom = 6.dp,
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        itemsIndexed(
                            items = section.rows,
                            key = { index, row ->
                                when (row) {
                                    is SearchResult.TopTrack -> "top_${row.song.videoId}_$index"
                                    is SearchResult.Track -> "track_${row.song.videoId}_$index"
                                    is SearchResult.Browse -> "browse_${row.item.browseId}_$index"
                                }
                            },
                        ) { index, row ->
                            when (row) {
                                is SearchResult.TopTrack -> Unit
                                is SearchResult.Track -> SongRow(
                                    song = row.song,
                                    onClick = {
                                        onSongClick(tracks, tracks.indexOf(row.song).coerceAtLeast(0))
                                    },
                                    onLongPress = { onSongLongPress(row.song) },
                                    onSwipeToQueue = { onSongSwipe(row.song) },
                                    isCurrent = isCurrentRow(row.song),
                                    isPlaying = isPlaying && isCurrentRow(row.song),
                                    searchPlayingStyle = true,
                                    showMoreButton = false,
                                    activeTint = appleMusicKeyColor(),
                                )
                                is SearchResult.Browse -> BrowseRow(
                                    item = row.item,
                                    onClick = { onBrowseClick(row.item) },
                                    onLongPress = onBrowseLongPress?.let { { it(row.item) } },
                                )
                            }
                            if (!appleResultTabs && index < section.rows.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = ROW_DIVIDER_INSET),
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outline,
                                )
                            }
                        }
                    }
                    if (loadingMore) {
                        songListSkeleton(
                            count = 3,
                            keyPrefix = "skeleton:search:more",
                            circular = filter == SearchFilter.ARTISTS,
                        )
                    }
                }
            }
            if(!verifiedPublicCatalog&&searchingCanonical&&searchCommitted&&!catalogSearchMusicBrainzVisible&&canonicalDetail==null&&query.isNotBlank()&&
                filter in setOf(SearchFilter.ALL,SearchFilter.ARTISTS,SearchFilter.SONGS)){
                indexedCatalogSupplement?.let { index ->
                    canonicalMusicBrainzResults(query,UiState.Success(index.rows),null,filter,
                        onCanonicalOpen,onCanonicalLongPress,onCanonicalBack,onCanonicalLoadMore,canonicalLoadingMore,
                        index.onLoadMore,index.hasMore,index.loading,onCanonicalPlay,onCanonicalAddToQueue,onCanonicalRecordingInfo,
                        appleStyle=true,showInlineSearchMore=true)
                }
            }
            if(searchingCanonical&&searchCommitted&&canonicalDetail==null&&query.isNotBlank()&&
                (filter in setOf(SearchFilter.ALL,SearchFilter.ARTISTS,SearchFilter.ALBUMS,SearchFilter.SONGS)||
                    verifiedPublicCatalog&&filter==SearchFilter.PLAYLISTS)){
                nativeCatalogSupplement?.let{source->
                    itemsIndexed(source.rows,key={_,row->"catalog-native:"+row.key}){_,row->
                        NativeSearchResultRow(
                            row=NativeSearchRowUi(title=row.title,subtitle=row.subtitle,artworkUri=row.artworkUri,artistPortrait=row.artistPortrait),
                            onClick={source.onOpen(row.key)},onLongPress=null,cover=row.cover,
                        )
                    }
                }
            }
            if (!appleResultTabs && !searchingLibrary && query.isNotBlank() &&
                (filter == SearchFilter.ALL || filter == SearchFilter.SONGS) &&
                (!searchingCanonical || canonicalDetail == null) &&
                (searchingCanonical || (!searchingAddons && results != null))
            ) {
                // General contains both public metadata and authorized server
                // renditions. A server result uses the same canonical queue
                // contract, never a videoId derived from an MBID.
                canonicalServerSearchRows(serverResults, onServerPlay, onServerLongPress)
            }
            if (searchingAddons && query.isNotBlank()) {
                canonicalServerSearchRows(
                    serverResults, onServerPlay, onServerLongPress,
                    appleStyle = appleResultTabs,
                )
            }
            if (!appleResultTabs && searchingCanonical && canonicalDetail == null &&
                (filter == SearchFilter.ALL || filter == SearchFilter.SONGS) &&
                (addonResults as? UiState.Success)?.data?.isNotEmpty() == true
            ) {
                librarySearchResults(
                    query = query.trim(),
                    results = addonResults,
                    addons = true,
                    addonHistory = emptyList(),
                    onAddonHistoryClick = {},
                    onAddonHistoryRemove = {},
                    onAddonHistoryClear = {},
                    currentSong = currentSong,
                    isPlaying = isPlaying,
                    onSongClick = onAddonSongClick,
                    onSongLongPress = onSongLongPress,
                    onSongSwipe = onSongSwipe,
                )
            }
        }
        if(discogsMixedMore&&discogsContinuationLoading){
            CircularProgressIndicator(
                modifier=Modifier.align(Alignment.BottomCenter)
                    .padding(bottom=contentPadding.calculateBottomPadding()+12.dp).size(20.dp),
                strokeWidth=2.dp,
            )
        }
        }
    }
}

/**
 * The MusicBrainz catalog proves that a Recording/ReleaseGroup/Artist exists,
 * not that the user owns an audio rendition. Keep the UI strictly non-playable
 * until canonical availability resolution is wired for each Recording MBID.
 */
/**
 * This Android-facing catalog surface reuses the native 52dp composition, but
 * the album's browsing action remains its own typed Apple route. Metadata
 * results are never converted into Song, added to a queue or given overflow
 * actions that assume a playable MediaAsset.
 */
/**
 * A music track from the Apple catalog remains metadata-only. Opening it may
 * navigate to its exact Apple collection; no tap or swipe starts playback.
 */
/**
 * The official public Search API lacks remote offset. More here means either
 * undisplayed Apple results already fetched or another bounded search with
 * documented attributes. We never claim total result completeness.
 */
/** Only submitted category results navigate; typing previews submit text search. */
fun submitCanonicalGenrePreview(
    category: ShelfItem,
    searchFor: (String) -> Unit,
) {
    category.title.trim().takeIf(String::isNotEmpty)?.let(searchFor)
}

/** Genre categories are first-class Search results; never Song or BrowseType.ALBUM. */
internal fun LazyListScope.canonicalCategorySearchRows(
    categories: List<ShelfItem>,
    onOpen: (ShelfItem) -> Unit,
) {
    items(categories, key = { "genre-result:" + it.browseId }) { category ->
        val artwork = nativeShelfArtworkModel("apple_music_web:", category.thumbnailUrl)
        NativeSearchResultRow(
            row = NativeSearchRowUi(
                title = category.title,
                subtitle = category.subtitle,
                artworkUri = artwork,
                artistPortrait = false,
            ),
            onClick = { onOpen(category) },
            genreCategoryArtworkTitle = category.title.takeIf { artwork == null },
        )
    }
}

/** Only show the floating continuation after real results reach the end. */
internal fun nativeCatalogPaginationAtEnd(lastVisibleIndex: Int, totalItems: Int): Boolean =
    totalItems > 0 && lastVisibleIndex >= totalItems - 2

/**
 * One native search-pagination control for every public catalog provider.
 * Search changes the fetched source, never its visual component tree.
 */
@Composable
private fun NativeCatalogSearchLoadMore(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
) {
    if(loading)Box(modifier,contentAlignment=Alignment.Center){
        CircularProgressIndicator(modifier=Modifier.size(20.dp).testTag("native-catalog-search-loading"),strokeWidth=2.dp)
    }
}

/**
 * General iTunes results are not three stacked provider sub-pages. One
 * native list mixes verified Apple artists, tracks and albums; typed tabs
 * continue to show the full source-specific result sets independently.
 */
private fun LazyListScope.appleUnifiedSearchRows(
    query: String,
    artists: UiState<List<AppleEditorialSearchRow>>?,
    tracks: UiState<List<AppleEditorialTrackSearchRow>>?,
    albums: UiState<List<AppleEditorialSearchRow>>?,
    onOpen: (AppleEditorialSearchRow) -> Unit,
    onTrackOpen: (AppleEditorialTrackSearchRow) -> Unit,
    onHold: ((AppleEditorialSearchRow) -> Unit)?,
    onTrackHold: ((AppleEditorialTrackSearchRow) -> Unit)?,
    paging: Map<AppleSearchSection, AppleSearchPageStatus>,
    onLoadMore: (AppleSearchSection) -> Unit,
    visibleLimit: Int,
    onRevealMore: () -> Unit,
    showInlineFooter: Boolean = true,
) {
    val artistRows = (artists as? UiState.Success)?.data.orEmpty()
    val trackRows = (tracks as? UiState.Success)?.data.orEmpty()
    val albumRows = (albums as? UiState.Success)?.data.orEmpty()
    val unified = appleUnifiedSearchEntries(query, artistRows, trackRows, albumRows)
    if (unified.isEmpty()) {
        when {
            artists is UiState.Loading || tracks is UiState.Loading ||
                albums is UiState.Loading ->
                songListSkeleton(keyPrefix = "apple:unified")
            artists is UiState.Error && tracks is UiState.Error &&
                albums is UiState.Error ->
                item(key = "apple:unified:error") {
                    MessageState(stringResource(Res.string.apple_catalog_unavailable))
                }
            else -> item(key = "apple:unified:empty") {
                MessageState(stringResource(Res.string.canonical_empty_search))
            }
        }
    } else {
        itemsIndexed(
            items = unified.take(visibleLimit),
            key = { _, item ->
                when (item) {
                    is AppleUnifiedSearchEntry.Artist ->
                        "apple:unified:artist:${item.row.browseId}"
                    is AppleUnifiedSearchEntry.Album ->
                        "apple:unified:album:${item.row.browseId}"
                    is AppleUnifiedSearchEntry.Track ->
                        "apple:unified:track:${item.row.key}"
                }
            },
        ) { _, result ->
            when (result) {
                is AppleUnifiedSearchEntry.Artist -> NativeSearchResultRow(
                    row = NativeSearchRowUi(
                        title = result.row.title,
                        subtitle = stringResource(Res.string.canonical_artist_kind)
                            .substringBefore('·').trim(),
                        artworkUri = result.row.artworkUri,
                        artistPortrait = true,
                    ),
                    onClick = { onOpen(result.row) },
                    onLongPress = onHold?.takeIf { result.row.browseId.startsWith("apple_music_web:") }?.let { held -> { held(result.row) } },
                )
                is AppleUnifiedSearchEntry.Track -> NativeSearchResultRow(
                    row = NativeSearchRowUi(
                        title = result.row.title,
                        subtitle = result.row.artistName,
                        artworkUri = result.row.artworkUri,
                        artistPortrait = false,
                    ),
                    recordingRatingId = result.row.key.takeIf { it.startsWith("apple_music_web:") },
                    onClick = if (result.row.albumBrowseId != null ||
                        result.row.key.startsWith("apple_music_web:"))
                        ({ onTrackOpen(result.row) }) else null,
                    onLongPress = onTrackHold?.takeIf { result.row.key.startsWith("apple_music_web:") }?.let { held -> { held(result.row) } },
                )
                is AppleUnifiedSearchEntry.Album -> NativeSearchResultRow(
                    row = NativeSearchRowUi(
                        title = result.row.title,
                        subtitle = result.row.artistName,
                        artworkUri = result.row.artworkUri,
                        artistPortrait = false,
                    ),
                    onClick = { onOpen(result.row) },
                    onLongPress = onHold?.takeIf { result.row.browseId.startsWith("apple_music_web:") }?.let { held -> { held(result.row) } },
                )
            }
        }
    }
    val hasUnshown = unified.size > visibleLimit
    val nextSource = appleUnifiedNextPage(
        query, artistRows, trackRows, albumRows, paging,
    )
    val sourceLoading = paging.values.any { it.loadingMore }
    if (showInlineFooter && (hasUnshown || nextSource != null || sourceLoading)) {
        item(key = "apple:unified:more") {
            NativeCatalogSearchLoadMore(
                label = stringResource(Res.string.canonical_more_results),
                onClick = {
                    if (hasUnshown) onRevealMore()
                    else nextSource?.let(onLoadMore)
                },
                enabled = hasUnshown || nextSource != null,
                loading = !hasUnshown && nextSource == null && sourceLoading,
                modifier = Modifier.fillMaxWidth().padding(
                    start = PAGE_GUTTER, end = PAGE_GUTTER,
                    top = 12.dp, bottom = 8.dp,
                ),
            )
        }
    }
}

private fun LazyListScope.appleSearchPagingFooter(
    section: AppleSearchSection,
    state: AppleSearchPageStatus?,
    onLoadMore: () -> Unit,
) {
    if (state == null) return
    if (state.hasMore || state.retryableError) {
        item(key = "apple:search:more:${section.name}") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(
                    horizontal = PAGE_GUTTER, vertical = 8.dp,
                ),
            ) {
                NativeCatalogSearchLoadMore(
                    label = stringResource(Res.string.canonical_more_results),
                    onClick = onLoadMore,
                    enabled = !state.loadingMore,
                    loading = state.loadingMore,
                    modifier = Modifier.fillMaxWidth(),
                )
                // The unified native button already draws its loading
                // indicator; do not stack a second spinner beneath it.
                if (state.retryableError) {
                    Text(
                        stringResource(Res.string.apple_discovery_failed),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
    if (state.coverageUncertain && !state.hasMore) {
        item(key = "apple:search:incomplete:${section.name}") {
            Text(
                stringResource(Res.string.apple_search_coverage_note),
                modifier = Modifier.padding(
                    horizontal = PAGE_GUTTER, vertical = 12.dp,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun LazyListScope.appleEditorialTrackRows(
    results: UiState<List<AppleEditorialTrackSearchRow>>?,
    onAlbumOpen: (AppleEditorialTrackSearchRow) -> Unit,
    showHeading: Boolean = false,
    onHold: ((AppleEditorialTrackSearchRow) -> Unit)? = null,
    paging: AppleSearchPageStatus? = null,
    onLoadMore: () -> Unit = {},
) {
    if (showHeading && (results as? UiState.Success)?.data?.isNotEmpty() == true) {
        item(key = "apple:tracks:heading") {
            Text(
                text = stringResource(Res.string.canonical_filter_songs),
                modifier = Modifier.padding(
                    start = PAGE_GUTTER, end = PAGE_GUTTER,
                    top = 16.dp, bottom = 6.dp,
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
    when (results) {
        null -> if (!showHeading) item(key = "apple:track:hint") {
            MessageState(stringResource(Res.string.canonical_search_hint))
        }
        UiState.Loading -> songListSkeleton(keyPrefix = "apple:tracks")
        is UiState.Error -> item(key = "apple:track:error") {
            MessageState(stringResource(Res.string.apple_catalog_unavailable))
        }
        is UiState.Success -> if (results.data.isEmpty()) {
            if (!showHeading) item(key = "apple:track:empty") {
                MessageState(stringResource(Res.string.apple_no_tracks))
            }
        } else itemsIndexed(
            items = results.data,
            key = { _, track -> "apple:track:search:${track.key}" },
        ) { index, track ->
            NativeSearchResultRow(
                row = NativeSearchRowUi(
                    title = track.title,
                    subtitle = track.artistName,
                    artworkUri = track.artworkUri,
                    artistPortrait = false,
                ),
                recordingRatingId = track.key.takeIf { it.startsWith("apple_music_web:") },
                onClick = if (track.albumBrowseId != null ||
                    track.key.startsWith("apple_music_web:")) {
                    { onAlbumOpen(track) }
                } else null,
                onLongPress = onHold?.takeIf { track.key.startsWith("apple_music_web:") }?.let { held -> { held(track) } },
            )

        }
    }
    appleSearchPagingFooter(
        AppleSearchSection.TRACKS, paging, onLoadMore,
    )
}


/**
 * Uses native Apple/BitChord search row geometry while preserving the exact
 * Discogs artist ID. No record is ever playable or converted into an MBID.
 */

/** Exact Discogs Release IDs; complete metadata is resolved when the row opens. */

/** Same single native result list as the other public catalog providers. */
private fun LazyListScope.discogsUnifiedSearchRows(
    query: String,
    artists: UiState<List<DiscogsNativeArtistSearchRow>>?,
    releases: UiState<List<DiscogsNativeReleaseSearchRow>>?,
    onArtistOpen: (DiscogsNativeArtistSearchRow) -> Unit,
    onReleaseOpen: (DiscogsNativeReleaseSearchRow) -> Unit,
    visibleLimit: Int,
) {
    val entries = discogsUnifiedSearchEntries(
        query, (artists as? UiState.Success)?.data.orEmpty(),
        (releases as? UiState.Success)?.data.orEmpty(),
    )
    when {
        entries.isNotEmpty() -> items(
            items = entries.take(visibleLimit),
            key = { entry -> when (entry) {
                is DiscogsUnifiedSearchEntry.Artist ->
                    "discogs:general:artist:${entry.row.artistId}"
                is DiscogsUnifiedSearchEntry.Release ->
                    "discogs:general:release:${entry.row.releaseId}"
            } },
        ) { entry ->
            Column {
                when (entry) {
                    is DiscogsUnifiedSearchEntry.Artist -> NativeSearchResultRow(
                        row = NativeSearchRowUi(
                            title = discogsArtistDisplayName(entry.row.name),
                            subtitle = stringResource(Res.string.canonical_artist_kind)
                                .substringBefore('·').trim(),
                            artworkUri = null,
                            artistPortrait = true,
                        ),
                        onClick = { onArtistOpen(entry.row) },
                    )
                    is DiscogsUnifiedSearchEntry.Release -> {
                        // Discogs' combined "Artist - Work" is split for display
                        // only, never used to claim an Artist ID or music format.
                        val display = discogsSearchReleaseDisplay(entry.row.title)
                        NativeSearchResultRow(
                            row = NativeSearchRowUi(
                                title = display.title,
                                subtitle = display.artistCredit
                                    ?.let(::discogsArtistDisplayName) ?: "Lançamento",
                                artworkUri = null,
                                artistPortrait = false,
                            ),
                            onClick = { onReleaseOpen(entry.row) },
                        )
                    }
            }
            val sourceId = when (entry) {
                is DiscogsUnifiedSearchEntry.Artist -> "discogs:artist:${entry.row.artistId}"
                is DiscogsUnifiedSearchEntry.Release -> "discogs:release:${entry.row.releaseId}"
            }
            DiscogsSourceAttribution(sourceId, Modifier.padding(horizontal = PAGE_GUTTER))
            }
        }
        artists == UiState.Loading || releases == UiState.Loading ->
            songListSkeleton(keyPrefix = "discogs:general")
        artists is UiState.Error && releases is UiState.Error ->
            item(key = "discogs:general:error") {
                MessageState("Não foi possível carregar os resultados.")
            }
        else -> item(key = "discogs:general:empty") {
            MessageState(stringResource(Res.string.canonical_empty_search))
        }
    }
}

private fun LazyListScope.discogsNativeReleaseRows(
    results: UiState<List<DiscogsNativeReleaseSearchRow>>?,
    onOpen: (DiscogsNativeReleaseSearchRow) -> Unit,
    hasMore: Boolean,
    onLoadMore: () -> Unit,
    loadingMore: Boolean,
) {
    when (results) {
        null -> Unit
        UiState.Loading -> songListSkeleton(keyPrefix = "discogs:releases")
        is UiState.Error -> item(key = "discogs:releases:error") {
            MessageState(
                if (results.message == "discogs_token_required")
                    "Conecte seu token em Provedores → Conexões para pesquisar lançamentos."
                else "Não foi possível carregar os lançamentos.",
            )
        }
        is UiState.Success -> {
            if (results.data.isEmpty()) item(key = "discogs:releases:empty") {
                MessageState(stringResource(Res.string.canonical_empty_search))
            } else items(
                items = results.data,
                key = { "discogs:release:search:${it.releaseId}" },
            ) { release ->
                Column {
                    val display = discogsSearchReleaseDisplay(release.title)
                    NativeSearchResultRow(
                        row = NativeSearchRowUi(
                            title = display.title,
                            subtitle = display.artistCredit
                                    ?.let(::discogsArtistDisplayName) ?: "Lançamento",
                            artworkUri = null, artistPortrait = false,
                        ),
                        onClick = { onOpen(release) },
                    )
                    DiscogsSourceAttribution("discogs:release:${release.releaseId}",
                        Modifier.padding(horizontal = PAGE_GUTTER))
                }
            }
            if (hasMore) item(key = "discogs:releases:more") {
                NativeCatalogSearchLoadMore(
                    label = stringResource(Res.string.canonical_more_results),
                    onClick = onLoadMore,
                    enabled = !loadingMore,
                    loading = loadingMore,
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = PAGE_GUTTER, vertical = 12.dp,
                    ),
                )
            }
        }
    }
}

private fun LazyListScope.discogsNativeArtistRows(
    query: String,
    results: UiState<List<DiscogsNativeArtistSearchRow>>?,
    onOpen: (DiscogsNativeArtistSearchRow) -> Unit,
    hasMore: Boolean,
    onLoadMore: () -> Unit,
    loadingMore: Boolean,
) {
    when (results) {
        null -> Unit
        UiState.Loading -> songListSkeleton(keyPrefix = "discogs:artists")
        is UiState.Error -> item(key = "discogs:artists:error") {
            MessageState(
                if (results.message == "discogs_token_required")
                    "Conecte seu token em Provedores → Conexões para pesquisar artistas."
                else "Não foi possível carregar os artistas.",
            )
        }
        is UiState.Success -> {
            val visible = discogsSearchDistinctArtists(query, results.data)
            if (visible.isEmpty()) item(key = "discogs:artists:empty") {
                MessageState(stringResource(Res.string.canonical_empty_search))
            } else items(
                items = visible,
                key = { "discogs:artist:search:${it.artistId}" },
            ) { artist ->
                Column {
                    NativeSearchResultRow(
                        row = NativeSearchRowUi(
                            title = discogsArtistDisplayName(artist.name),
                            subtitle = stringResource(Res.string.canonical_artist_kind)
                                .substringBefore('·').trim(),
                            artworkUri = null, artistPortrait = true,
                        ),
                        onClick = { onOpen(artist) },
                    )
                    DiscogsSourceAttribution("discogs:artist:${artist.artistId}",
                        Modifier.padding(horizontal = PAGE_GUTTER))
                }
            }
            if (hasMore) item(key = "discogs:artists:more") {
                NativeCatalogSearchLoadMore(
                    label = stringResource(Res.string.canonical_more_results),
                    onClick = onLoadMore,
                    enabled = !loadingMore,
                    loading = loadingMore,
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = PAGE_GUTTER, vertical = 12.dp,
                    ),
                )
            }
        }
    }
}

private fun LazyListScope.appleEditorialArtistRows(
    results: UiState<List<AppleEditorialSearchRow>>?,
    onOpen: (AppleEditorialSearchRow) -> Unit,
    showHeading: Boolean = false,
    onHold: ((AppleEditorialSearchRow) -> Unit)? = null,
    paging: AppleSearchPageStatus? = null,
    onLoadMore: () -> Unit = {},
) {
    if (showHeading && (results as? UiState.Success)?.data?.isNotEmpty() == true) {
        item(key = "apple:artists:heading") {
            Text(
                text = stringResource(Res.string.artists),
                modifier = Modifier.padding(
                    start = PAGE_GUTTER, end = PAGE_GUTTER,
                    top = 16.dp, bottom = 6.dp,
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
    when (results) {
        null -> if (!showHeading) item(key = "apple:artist:hint") {
            MessageState(stringResource(Res.string.canonical_search_hint))
        }
        UiState.Loading -> songListSkeleton(keyPrefix = "apple:artists")
        is UiState.Error -> item(key = "apple:artist:error") {
            MessageState(stringResource(Res.string.apple_catalog_unavailable))
        }
        is UiState.Success -> if (results.data.isEmpty()) {
            if (!showHeading) item(key = "apple:artist:empty") {
                MessageState(stringResource(Res.string.apple_no_artists))
            }
        } else itemsIndexed(
            items = results.data,
            key = { _, row -> "apple:artist:search:${row.browseId}" },
        ) { index, artist ->
            NativeSearchResultRow(
                row = NativeSearchRowUi(
                    title = artist.title,
                    subtitle = stringResource(Res.string.canonical_artist_kind)
                        .substringBefore('·').trim(),
                    artworkUri = artist.artworkUri,
                    artistPortrait = true,
                ),
                onClick = { onOpen(artist) },
                onLongPress = onHold?.takeIf { artist.browseId.startsWith("apple_music_web:") }?.let { held -> { held(artist) } },
            )

        }
    }
    appleSearchPagingFooter(
        AppleSearchSection.ARTISTS, paging, onLoadMore,
    )
}

/** Apple artists and albums have independently typed browse routes. */
private fun LazyListScope.appleEditorialAlbumRows(
    results: UiState<List<AppleEditorialSearchRow>>?,
    onOpen: (AppleEditorialSearchRow) -> Unit,
    showHeading: Boolean = false,
    onHold: ((AppleEditorialSearchRow) -> Unit)? = null,
    paging: AppleSearchPageStatus? = null,
    onLoadMore: () -> Unit = {},
) {
    if (showHeading && (results as? UiState.Success)?.data?.isNotEmpty() == true) {
        item(key = "apple:albums:heading") {
            Text(
                text = stringResource(Res.string.albums),
                modifier = Modifier.padding(
                    start = PAGE_GUTTER, end = PAGE_GUTTER,
                    top = 16.dp, bottom = 6.dp,
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
    when (results) {
        null -> if (!showHeading) item(key = "apple:album:hint") {
            MessageState(stringResource(Res.string.canonical_search_hint))
        }
        UiState.Loading -> songListSkeleton(keyPrefix = "apple:albums")
        is UiState.Error -> item(key = "apple:album:error") {
            MessageState(stringResource(Res.string.apple_catalog_unavailable))
        }
        is UiState.Success -> if (results.data.isEmpty()) {
            if (!showHeading) item(key = "apple:album:empty") {
                MessageState(stringResource(Res.string.apple_no_albums))
            }
        } else itemsIndexed(
            items = results.data,
            key = { _, row -> "apple:search:${row.browseId}" },
        ) { index, album ->
            NativeSearchResultRow(
                row = NativeSearchRowUi(
                    title = album.title,
                    subtitle = album.artistName,
                    artworkUri = album.artworkUri,
                    artistPortrait = false,
                ),
                onClick = { onOpen(album) },
                onLongPress = onHold?.takeIf { album.browseId.startsWith("apple_music_web:") }?.let { held -> { held(album) } },
            )

        }
    }
    appleSearchPagingFooter(
        AppleSearchSection.ALBUMS, paging, onLoadMore,
    )
}

private fun LazyListScope.canonicalPublicPlaylistSearchResults(
    results: UiState<List<CanonicalPublicPlaylistSearchRow>>?,
    onOpen: (CanonicalPublicPlaylistSearchRow) -> Unit,
    onLongPress: ((CanonicalPublicPlaylistSearchRow) -> Unit)?,
) {
    when (results) {
        null -> item(key = "public-playlists:hint") {
            MessageState("Pesquise playlists públicas por nome.")
        }
        UiState.Loading -> songListSkeleton(keyPrefix = "public-playlists:search")
        is UiState.Error -> item(key = "public-playlists:error") { MessageState(results.message) }
        is UiState.Success -> if (results.data.isEmpty()) {
            item(key = "public-playlists:empty") { MessageState("Nenhuma playlist pública encontrada.") }
        } else items(
            items = results.data,
            key = { "public-playlist:${it.mbid}" },
        ) { playlist ->
            NativeSearchResultRow(
                row = NativeSearchRowUi(
                    title = playlist.title,
                    subtitle = playlist.creator,
                    artworkUri = playlist.artworkUri,
                    artistPortrait = false,
                ),
                onClick = { onOpen(playlist) },
                onLongPress = onLongPress?.let { held -> { held(playlist) } },
            )
        }
    }
}

private fun LazyListScope.canonicalMusicBrainzResults(
    query: String,
    results: UiState<List<CanonicalCatalogSearchRow>>?,
    detail: UiState<CanonicalCatalogDetailPage>?,
    filter: SearchFilter,
    onOpen: (CanonicalCatalogSearchRow) -> Unit,
    onLongPress: ((CanonicalCatalogSearchRow) -> Unit)?,
    onBack: () -> Unit,
    onLoadMore: () -> Unit,
    loadingMore: Boolean,
    onSearchLoadMore: () -> Unit,
    searchHasMore: Boolean,
    searchLoadingMore: Boolean,
    onPlay: (String) -> Unit,
    onAddToQueue: (String) -> Unit,
    onRecordingInfo: (CanonicalCatalogSearchRow) -> Unit,
    appleStyle: Boolean,
    showInlineSearchMore: Boolean = true,
) {
    if (detail != null) {
        item(key = "musicbrainz:navigation") {
            Column(Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 12.dp)) {
                NativeSearchSecondaryAction(
                    label = stringResource(Res.string.canonical_back),
                    onClick = onBack,
                    icon = PlaylistEditorIcons.Back,
                )
                if (detail is UiState.Success) {
                    detail.data.artworkUri?.let { art ->
                        AsyncImage(
                            model = art,
                            contentDescription = stringResource(Res.string.canonical_cover_art),
                            modifier = Modifier.size(112.dp).clip(RoundedCornerShape(10.dp)),
                        )
                    }
                    Text(detail.data.title, style = MaterialTheme.typography.titleLarge)
                    detail.data.summary?.let {
                        Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    // Filters narrow public search results, never an opened release's
    // tracklist. In an album drill-down the tracklist must stay complete.
    val rows = when (detail) {
        is UiState.Success -> UiState.Success(detail.data.rows)
        is UiState.Error -> UiState.Error(detail.message)
        UiState.Loading -> UiState.Loading
        null -> when (results) {
            is UiState.Success -> UiState.Success(canonicalRowsForQuery(results.data, query, filter))
            else -> results
        }
    }
    when (rows) {
        null -> item(key = "musicbrainz:hint") {
            MessageState(stringResource(Res.string.canonical_search_hint))
        }
        UiState.Loading -> songListSkeleton(keyPrefix = "musicbrainz:search")
        is UiState.Error -> item(key = "musicbrainz:error") {
            MessageState(rows.message)
        }
        is UiState.Success -> if (rows.data.isEmpty()) {
            item(key = "musicbrainz:empty") { MessageState(stringResource(Res.string.canonical_empty_search)) }
        } else {
            // Exactly the same native category grouping as legacy Search:
            // Artists lead General, then Songs, then Albums. Switching a
            // filter removes the headers rather than duplicating that UI.
            canonicalSearchDisplaySections(rows.data, filter).forEach { section ->
                if (!appleStyle) section.first?.let { type ->
                    item(key = "musicbrainz:section:${type.name}") {
                        Text(
                            text = stringResource(when (type) {
                                SearchFilter.ARTISTS -> Res.string.artists
                                SearchFilter.SONGS -> Res.string.canonical_filter_songs
                                else -> Res.string.albums
                            }),
                            modifier = Modifier.padding(
                                start = PAGE_GUTTER, end = PAGE_GUTTER,
                                top = 16.dp, bottom = 6.dp,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                itemsIndexed(
                items = section.second,
                key = { _, row -> "mb:${row.kind}:${row.trackMbid ?: row.musicBrainzId}" },
            ) { index, row ->
                val kind = when (row.kind) {
                    CanonicalSearchKind.RECORDING -> stringResource(Res.string.canonical_recording_kind)
                    CanonicalSearchKind.RELEASE_GROUP -> stringResource(Res.string.canonical_group_kind)
                    CanonicalSearchKind.RELEASE -> stringResource(Res.string.canonical_release_kind)
                    CanonicalSearchKind.ARTIST -> stringResource(Res.string.canonical_artist_kind)
                }
                // No BrowseItem or synthetic browseId is created merely to
                // display a canonical MusicBrainz row. The native layout takes
                // presentation data, and playback stays evidence-gated.
                NativeSearchResultRow(
                    row = canonicalNativeSearchRowUi(row, kind),
                    onLongPress = onLongPress?.let { held -> { held(row) } },
                    onClick = when {
                        row.kind != CanonicalSearchKind.RECORDING -> ({ onOpen(row) })
                        row.hasCatalogedAsset -> ({ onPlay(row.musicBrainzId) })
                        else -> ({ onRecordingInfo(row) })
                    },
                )

                }
            }
            if (detail is UiState.Success && detail.data.nextOffset != null) {
                item(key = "musicbrainz:load-more") {
                    NativeCatalogSearchLoadMore(
                        label = stringResource(Res.string.canonical_more_editions),
                        onClick = onLoadMore,
                        enabled = !loadingMore,
                        loading = loadingMore,
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = PAGE_GUTTER, vertical = 12.dp),
                    )
                }
            }
        }
    }
    if (showInlineSearchMore && detail == null && results is UiState.Success &&
        searchHasMore
    ) {
        item(key = "musicbrainz:search:load-more") {
            NativeCatalogSearchLoadMore(
                label = stringResource(Res.string.canonical_more_results),
                onClick = onSearchLoadMore,
                enabled = !searchLoadingMore,
                loading = searchLoadingMore,
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = PAGE_GUTTER, vertical = 12.dp),
            )
        }
    }
}

/** Pre-submit suggestions must not share space with a submitted result or its empty hint. */
fun canonicalSearchEditing(
    query: String,
    searchCommitted: Boolean,
    detailOpen: Boolean,
): Boolean = query.isNotBlank() && !searchCommitted && !detailOpen

/** No server lookup occurs until the user explicitly submits the query. */
fun serverSearchEditing(query: String, searchCommitted: Boolean): Boolean =
    query.isNotBlank() && !searchCommitted

/**
 * A verified empty legacy addon response is not proof that the configured
 * remote provider returned no matches. Preserve its loading/error state until
 * the server query itself settles. Real legacy results remain visible.
 */
internal fun canonicalServerSearchPendingWithoutFallback(
    server: UiState<List<CanonicalServerSearchRow>>?,
    legacy: UiState<List<Song>>?,
): Boolean = server is UiState.Loading &&
    legacy is UiState.Success && legacy.data.isEmpty()

internal fun canonicalServerSearchErrorWithoutFallback(
    server: UiState<List<CanonicalServerSearchRow>>?,
    legacy: UiState<List<Song>>?,
): String? = (server as? UiState.Error)?.message?.takeIf {
    legacy is UiState.Success && legacy.data.isEmpty()
}


/** Show only terms, not YouTube media IDs, in the canonical empty-query surface. */
fun canonicalRecentSearchEntries(history: List<SearchHistoryEntity>): List<SearchHistoryEntity> =
    history.filter { it.id.startsWith("q:") }

/**
 * Canonical metadata is adapted straight into the existing native search row.
 * This is presentation, not a claim of a playable asset or a YT browse route.
 */
internal fun canonicalNativeSearchRowUi(
    row: CanonicalCatalogSearchRow,
    kindLabel: String,
): NativeSearchRowUi {
    val subtitle = canonicalDisplaySubtitle(row, kindLabel).ifBlank {
        // A recording without credits is still a recording. Use the supplied
        // localized kind, not the old BrowseType.ALBUM fallback used by the
        // legacy search adapter.
        kindLabel.substringBefore('·').trim()
    }
    return NativeSearchRowUi(
        title = row.title,
        subtitle = subtitle,
        artworkUri = row.artworkUri.takeUnless {
            row.kind == CanonicalSearchKind.RELEASE_GROUP &&
                !canonicalVerifiedGroupType(row)
        },
        artistPortrait = row.kind == CanonicalSearchKind.ARTIST,
        downloadBadge = row.kind == CanonicalSearchKind.RECORDING &&
            row.hasVerifiedLocalAsset,
    )
}

/**
 * Server result is already a source-scoped asset; its private URI stays in
 * the provider executor. No synthetic BrowseItem is needed for presentation.
 */
internal fun canonicalServerNativeSearchRowUi(
    row: CanonicalServerSearchRow,
): NativeSearchRowUi = NativeSearchRowUi(
    title = row.title,
    subtitle = row.artistDisplay.ifBlank { BrowseType.OTHER.name.lowercase(Locale.ROOT)
        .replaceFirstChar { it.uppercase(Locale.ROOT) } },
    artworkUri = row.artworkUri,
    artistPortrait = false,
)

/** Only positive, independently supplied release classification may create an album tile. */
private fun canonicalVerifiedGroupType(row: CanonicalCatalogSearchRow): Boolean =
    row.releaseKind?.trim()?.lowercase(Locale.ROOT) in setOf("album", "ep", "single")

/** Presentation-only grouping; never changes the underlying indexed identities. */
fun canonicalSearchDisplaySections(
    rows: List<CanonicalCatalogSearchRow>,
    filter: SearchFilter,
): List<Pair<SearchFilter?, List<CanonicalCatalogSearchRow>>> {
    if (filter != SearchFilter.ALL) return listOf(null to rows)
    return listOf(
        SearchFilter.ARTISTS to rows.filter { it.kind == CanonicalSearchKind.ARTIST },
        SearchFilter.SONGS to rows.filter { it.kind == CanonicalSearchKind.RECORDING },
        SearchFilter.ALBUMS to canonicalRowsForFilter(rows, SearchFilter.ALBUMS),
    ).filter { it.second.isNotEmpty() }
}

fun canonicalRowsForFilter(
    rows: List<CanonicalCatalogSearchRow>,
    filter: SearchFilter,
): List<CanonicalCatalogSearchRow> {
    val knownGroupIds = rows.filter { it.kind == CanonicalSearchKind.RELEASE_GROUP }
        .mapTo(HashSet()) { it.musicBrainzId }
    return rows.filter { row ->
    when (filter) {
        SearchFilter.ALL -> true
        SearchFilter.SONGS -> row.kind == CanonicalSearchKind.RECORDING
        SearchFilter.ALBUMS -> canonicalVerifiedGroupType(row) && when (row.kind) {
            CanonicalSearchKind.RELEASE_GROUP -> true
            CanonicalSearchKind.RELEASE -> row.coverGroupMbid !in knownGroupIds
            else -> false
        }
        SearchFilter.ARTISTS -> row.kind == CanonicalSearchKind.ARTIST
        SearchFilter.VIDEOS, SearchFilter.PLAYLISTS -> false
    }
    }
}

/**
 * Search relevance is a presentation policy, not an identity migration.
 * When an exact artist match exists, the General page leads with that artist
 * and with works actually credited to that artist, rather than unrelated
 * recordings containing the same word in their titles. Other MBIDs remain
 * distinct; no artist is merged or rewritten by name.
 */
fun canonicalRowsForQuery(
    rows: List<CanonicalCatalogSearchRow>,
    query: String,
    filter: SearchFilter,
): List<CanonicalCatalogSearchRow> {
    val normalized = query.trim().replace(Regex("\\s+"), " ")
    val candidates = canonicalRowsForFilter(rows, filter)
        .distinctBy { it.kind to it.musicBrainzId }
    if (normalized.isBlank()) return candidates
    fun exactArtistName(name: String): Boolean {
        fun fold(value: String) = java.text.Normalizer.normalize(value,
            java.text.Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "")
            .lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), " ").trim().removePrefix("the ")
        return fold(name) == fold(normalized)
    }
    val exactArtists = candidates.filter {
        it.kind == CanonicalSearchKind.ARTIST && exactArtistName(it.title)
    }
    val identityScoped = if (filter == SearchFilter.ALL && exactArtists.isNotEmpty()) {
        // Explicit source credits take precedence over names and scoped
        // search hints. A name alone cannot select one of several homonyms.
        val primaryArtist = exactArtists.first()
        candidates.filter { row ->
            if (row.kind == CanonicalSearchKind.ARTIST)
                row.musicBrainzId == primaryArtist.musicBrainzId
            else when {
                row.artistCreditMbids != null -> primaryArtist.musicBrainzId in row.artistCreditMbids
                row.artistScopeMbid != null -> row.artistScopeMbid == primaryArtist.musicBrainzId
                else -> exactArtists.size == 1 &&
                    canonicalCreditsMentionArtist(row.subtitle, primaryArtist.title)
            }
        }
    } else candidates
    return identityScoped.sortedWith(
        compareBy<CanonicalCatalogSearchRow> { row ->
            when {
                row.kind == CanonicalSearchKind.ARTIST &&
                    exactArtistName(row.title) -> 0
                row.title.equals(normalized, ignoreCase = true) -> 1
                row.kind == CanonicalSearchKind.ARTIST -> 2
                row.title.startsWith(normalized, ignoreCase = true) -> 3
                canonicalCreditsMentionArtist(row.subtitle, normalized) -> 4
                else -> 5
            }
        }.thenBy { row ->
            when (row.kind) {
                CanonicalSearchKind.ARTIST -> 0
                CanonicalSearchKind.RELEASE_GROUP -> 1
                CanonicalSearchKind.RELEASE -> 2
                CanonicalSearchKind.RECORDING -> 3
            }
        },
    )
}

/** Credited-name boundary check; a text match is never an MBID equivalence. */
private fun canonicalCreditsMentionArtist(credit: String?, query: String): Boolean {
    if (credit.isNullOrBlank()) return false
    return credit.equals(query, ignoreCase = true) ||
        credit.startsWith("$query ·", ignoreCase = true) ||
        credit.startsWith("$query,", ignoreCase = true) ||
        credit.startsWith("$query &", ignoreCase = true) ||
        credit.startsWith("$query feat.", ignoreCase = true) ||
        credit.contains(" · $query", ignoreCase = true) ||
        credit.contains(", $query", ignoreCase = true) ||
        credit.contains(" & $query", ignoreCase = true)
}

/** User-facing text only; never advertise DB availability or metadata plumbing. */
fun canonicalDisplaySubtitle(row: CanonicalCatalogSearchRow, kindLabel: String): String =
    when (row.kind) {
        // Never expose "Recording", "metadata-only" or an internal fallback
        // when the artist credit is missing.
        CanonicalSearchKind.RECORDING -> row.subtitle.orEmpty()
        // Native label already exists in every locale; trim its explanatory
        // suffix rather than introducing a second, untranslated label.
        CanonicalSearchKind.ARTIST -> kindLabel.substringBefore('·').trim()
        CanonicalSearchKind.RELEASE_GROUP, CanonicalSearchKind.RELEASE ->
            row.releaseKind?.takeIf {
                it.isNotBlank() && !it.equals("Other", ignoreCase = true)
            } ?: row.subtitle?.substringBefore('·')?.trim()
                ?.takeUnless { it.equals("Other", ignoreCase = true) }.orEmpty()
    }

/** Searchable files provided by configured servers, with live access checked at play. */
private fun LazyListScope.canonicalServerSearchRows(
    rows: UiState<List<CanonicalServerSearchRow>>?,
    onPlay: (CanonicalServerSearchRow) -> Unit,
    onHold: ((CanonicalServerSearchRow) -> Unit)? = null,
    appleStyle: Boolean = false,
) {
    val results = (rows as? UiState.Success)?.data.orEmpty()
    if (results.isEmpty()) return
    if (!appleStyle) item(key = "server:heading") {
        Text(
            text = stringResource(Res.string.canonical_server_heading),
            modifier = Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 14.dp),
            style = MaterialTheme.typography.titleMedium,
        )
    }
    itemsIndexed(
        items = results,
        key = { _, row -> "server:${row.mediaAssetId}" },
    ) { _, row ->
        NativeSearchResultRow(
            row = canonicalServerNativeSearchRowUi(row),
            onClick = { onPlay(row) },
            onLongPress = onHold?.let { held -> { held(row) } },
        )

    }
}

private data class SearchSection(val title: String?, val rows: List<SearchResult>)

/** The unfiltered page is useful only when its mixed result types are readable at a glance. */
private fun searchSections(rows: List<SearchResult>, filter: SearchFilter): List<SearchSection> {
    if (filter != SearchFilter.ALL) return listOf(SearchSection(null, rows))
    return listOf(
        SearchSection("Songs", rows.filterIsInstance<SearchResult.Track>()),
        SearchSection("Artists", rows.filterIsInstance<SearchResult.Browse>().filter { it.item.type == BrowseType.ARTIST }),
        SearchSection("Albums", rows.filterIsInstance<SearchResult.Browse>().filter { it.item.type == BrowseType.ALBUM }),
        SearchSection("Playlists", rows.filterIsInstance<SearchResult.Browse>().filter { it.item.type == BrowseType.PLAYLIST }),
        SearchSection("More", rows.filterIsInstance<SearchResult.Browse>().filter { it.item.type == BrowseType.OTHER }),
    ).filter { it.rows.isNotEmpty() }
}

/**
 * The Library source's page: the Local Music folder's tracks that match, as
 * plain song rows. An artist or album hit needs no row of its own — every
 * track under that name matches too, so they are already here.
 */
private fun LazyListScope.librarySearchResults(
    query: String,
    results: UiState<List<Song>>?,
    addons: Boolean,
    addonHistory: List<String>,
    onAddonHistoryClick: (String) -> Unit,
    onAddonHistoryRemove: (String) -> Unit,
    onAddonHistoryClear: () -> Unit,
    currentSong: Song?,
    isPlaying: Boolean,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
    appleStyle: Boolean = false,
) {
    when (results) {
        null -> if (addons && query.isEmpty() && addonHistory.isNotEmpty()) {
            recentAddonSearches(addonHistory, onAddonHistoryClick, onAddonHistoryRemove, onAddonHistoryClear)
        } else item(key = "library:empty") {
            MessageState(
                stringResource(if (addons) Res.string.search_server_empty else Res.string.search_library_empty),
            )
        }
        UiState.Loading -> songListSkeleton(keyPrefix = "skeleton:search:library")
        is UiState.Error -> item(key = "library:error") { MessageState(results.message) }
        is UiState.Success -> if (results.data.isEmpty()) {
            item(key = "library:no-match") {
                MessageState(
                    if (addons) {
                        stringResource(Res.string.search_server_no_results, query)
                    } else {
                        stringResource(Res.string.search_library_no_results, query)
                    },
                )
            }
        } else {
            val tracks = results.data
            val isCurrentRow = playingRowMatcher(tracks, currentSong)
            itemsIndexed(tracks, key = { index, song -> "${if (addons) "addon" else "library"}_${song.videoId}_$index" }) { index, song ->
                SongRow(
                    song = song,
                    onClick = { onSongClick(tracks, index) },
                    onLongPress = { onSongLongPress(song) },
                    onSwipeToQueue = { onSongSwipe(song) },
                    isCurrent = isCurrentRow(song),
                    isPlaying = isPlaying && isCurrentRow(song),
                    searchPlayingStyle = true,
                    showMoreButton = false,
                    activeTint = appleMusicKeyColor(),
                    showSourceQuality = addons,
                    nativeSearchResultGeometry = appleStyle,
                )
                if (appleStyle) {
                    HorizontalDivider(
                        modifier = Modifier.padding(
                            start = NativeMediaCardMetrics.searchDividerStart(NativeMediaCardMetrics.searchGutter, false),
                            end = NativeMediaCardMetrics.searchGutter,
                        ).testTag("native-local-search-row-divider"),
                        thickness = NativeMediaCardMetrics.searchRowSeparator,
                        color = MaterialTheme.colorScheme.outline,
                    )
                } else if (index < tracks.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = ROW_DIVIDER_INSET),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
        }
    }
}

/** The All response carries its highest-confidence music hit as a promoted card. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopResultCard(
    song: Song,
    onPlay: () -> Unit,
    onPlaylist: () -> Unit,
    onLongPress: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PAGE_GUTTER, end = PAGE_GUTTER, top = 18.dp, bottom = 8.dp)
            .longPressMenuClickable(onClick = onPlay, onLongClick = onLongPress)
            .contextClick(onLongPress),
    ) {
        Text(
            text = "Top result",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = rememberPlaybackArtworkImageModel(song, ROW_ART_PX),
                contentDescription = null,
                modifier = Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Top-result context is exclusively the card's long press.
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NativeSearchSecondaryAction(
                label = stringResource(Res.string.play),
                onClick = onPlay,
                icon = AriaIcons.Play,
            )
            NativeSearchSecondaryAction(
                label = stringResource(Res.string.playlist_action),
                onClick = onPlaylist,
                icon = PlaylistEditorIcons.Add,
            )
        }
    }
}

/**
 * What YouTube would complete the half-typed query to, in place of the results
 * while it is being typed.
 *
 * The first row is the text as typed, put there by the view model rather than
 * taken from YouTube's answer, so running exactly what was asked for is always
 * the nearest row to the keyboard rather than something the thumb has to aim
 * past.
 */
private fun LazyListScope.searchSuggestions(
    suggestions: List<String>,
    onClick: (String) -> Unit,
    onFill: (String) -> Unit,
) {
    // This is a list-level inset rather than padding hidden inside the first
    // row. It keeps the gap under the field stable even when that row changes
    // its text or icon treatment.
    item(key = "suggestions:top-inset") { Spacer(Modifier.height(8.dp)) }
    // Skip the echo of the typed text (element 0) — it's already visible in
    // the search field itself — and cap at N so the list stays compact above
    // the playable-media cards.
    itemsIndexed(suggestions.drop(1).take(3), key = { _, term -> "suggest:$term" }) { _, term ->
        SuggestionRow(
            term = term,
            isQueryAction = false,
            onFill = { onFill(term) },
            onClick = { onClick(term) },
        )
    }
}

/**
 * One typeahead row: tap the text to search it, or the arrow to put it in the
 * field and carry on typing — the pair YouTube, Google and every mobile
 * keyboard's own suggestion strip use, and the reason a longer completion
 * isn't a dead end when it's only nearly right.
 */
@Composable
private fun SuggestionRow(
    term: String,
    isQueryAction: Boolean,
    onFill: (() -> Unit)?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(
                start = NativeMediaCardMetrics.searchGutter,
                end = 8.dp,
                top = 4.dp,
                bottom = 4.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(16.dp))
        Text(
            // The first row is the deliberate action to search the exact text
            // in the field, not a server-provided completion. Naming it makes
            // the otherwise duplicated wording read as intentional.
            text = term,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onFill != null) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.NorthWest,
                    contentDescription = stringResource(Res.string.recent_search_edit, term),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            // Match the arrow button's full touch target, not only its width.
            // A width-only spacer made the first row shorter than the ones
            // below, so its vertical rhythm looked visibly uneven.
            Spacer(Modifier.size(40.dp))
        }
    }
}

/**
 * Hybrid dropdown shown beneath text suggestions while typing: a horizontal
 * divider, then live media rows (cover art + title + subtitle) that play on
 * tap and open the song menu on long-press.
 */
private fun LazyListScope.searchTypeaheadDropdown(
    typeaheadResults: List<SearchResult>,
    onSongClick: (Song) -> Unit,
    onSongLongPress: ((Song) -> Unit)?,
    onBrowseClick: (BrowseItem) -> Unit,
    currentSong: Song?,
    isPlaying: Boolean,
) {
    val isCurrentRow = playingRowMatcher(
        typeaheadResults.mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song },
        currentSong,
    )
    item(key = "typeahead:divider") {
        HorizontalDivider(
            modifier = Modifier.padding(start = PAGE_GUTTER, end = PAGE_GUTTER),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
        )
    }
    items(typeaheadResults, key = { result ->
        when (result) {
            is SearchResult.Track -> "ta:track:${result.song.videoId}"
            is SearchResult.Browse -> "ta:browse:${result.item.browseId}"
            is SearchResult.TopTrack -> "ta:top:${result.song.videoId}"
        }
    }) { result ->
        when (result) {
            is SearchResult.Track -> TypeaheadSongRow(
                song = result.song,
                onClick = { onSongClick(result.song) },
                onLongPress = onSongLongPress?.let { { it(result.song) } },
                isCurrent = isCurrentRow(result.song),
                isPlaying = isPlaying && isCurrentRow(result.song),
            )
            is SearchResult.Browse -> BrowseRow(
                item = result.item,
                onClick = { onBrowseClick(result.item) },
                onLongPress = onSongLongPress?.let { { /* browse long-press not applicable */ } },
            )
            is SearchResult.TopTrack -> TypeaheadSongRow(
                song = result.song,
                onClick = { onSongClick(result.song) },
                onLongPress = onSongLongPress?.let { { it(result.song) } },
                isCurrent = isCurrentRow(result.song),
                isPlaying = isPlaying && isCurrentRow(result.song),
            )
        }
    }
}

/**
 * A single media row inside the typeahead dropdown: 52dp cover art, title,
 * and artist/album subtitle. Tap plays the track; long-press opens the menu.
 */
@Composable
private fun TypeaheadSongRow(
    song: Song,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress)
            .padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(52.dp)) {
            AsyncImage(
                model = rememberPlaybackArtworkImageModel(song, ROW_ART_PX),
                contentDescription = null,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .thumbnailBorder(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) appleMusicKeyColor() else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = listOfNotNull(song.artist).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * What was searched for before, shown in place of the results while the field
 * is empty — the same spot Spotify and Apple Music put it, and the reason the
 * blank search page isn't just a sentence any more.
 */
private fun LazyListScope.recentSearches(
    history: List<SearchHistoryEntity>,
    currentSong: Song?,
    isPlaying: Boolean,
    onClick: (SearchHistoryEntity) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
    item(key = "recent:header") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.recent_searches),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(Res.string.clear),
                style = MaterialTheme.typography.titleMedium,
                color = appleMusicKeyColor(),
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .clickable(onClick = onClear)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
    itemsIndexed(history, key = { _, entity -> "recent:${entity.id}" }) { index, entity ->
        RecentSearchEntityRow(
            entity = entity,
            isCurrent = entity.entityType == EntityType.TRACK && entity.id == currentSong?.videoId,
            isPlaying = isPlaying,
            onClick = { onClick(entity) },
            onRemove = { onRemove(entity.id) },
        )
        if (index < history.lastIndex) HorizontalDivider(
            modifier = Modifier.padding(start = NativeMediaCardMetrics.searchDividerStart(NativeMediaCardMetrics.searchGutter, false)),
            thickness = NativeMediaCardMetrics.searchRowSeparator,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

/** The Addons tab's recents: just the words that were searched, no song behind them. */
private fun LazyListScope.recentAddonSearches(
    history: List<String>,
    onClick: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
    item(key = "addon-recent:header") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.recent_searches),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(Res.string.clear),
                style = MaterialTheme.typography.titleMedium,
                color = appleMusicKeyColor(),
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .clickable(onClick = onClear)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
    items(history, key = { "addon-recent:$it" }) { term ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onClick(term) }
                .padding(start = PAGE_GUTTER, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = term,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable { onRemove(term) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.recent_search_remove, term),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Recent entity row with a portrait for artists, a type subtitle,
 * and a removal button. Tapping navigates to the entity or plays it directly.
 */
@Composable
private fun RecentSearchEntityRow(
    entity: SearchHistoryEntity,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val shape = if (entity.entityType == EntityType.ARTIST) CircleShape else NativeMediaCardMetrics.squareCoverShape
    val inset = NativeMediaCardMetrics.searchRowVerticalInset
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = NativeMediaCardMetrics.searchGutter, end = 8.dp, top = inset, bottom = inset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(NativeMediaCardMetrics.searchArtwork), contentAlignment = Alignment.Center) {
            if (entity.id.startsWith("q:")) {
                // Reuse the native search glyph for search terms, never a fake
                // missing track artwork or playback indicator.
                Icon(
                    Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            } else {
                AsyncImage(
                    model = entity.artworkUrl,
                    contentDescription = null,
                    modifier = Modifier
                        .size(NativeMediaCardMetrics.searchArtwork)
                        .clip(shape)
                        .thumbnailBorder(shape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
                if (isCurrent && isPlaying) {
                    SearchPlayingBars(Modifier.align(Alignment.Center))
                }
            }
        }
        Spacer(Modifier.width(NativeMediaCardMetrics.searchTitleGap))
        Column(Modifier.weight(1f)) {
            Text(
                text = entity.title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (isCurrent) appleMusicKeyColor() else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // A query is not a TRACK; do not display the bogus "Track" label.
            if (!entity.id.startsWith("q:")) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = entity.subtitle.ifBlank { entity.entityType.name.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase(Locale.ROOT) } },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = stringResource(Res.string.recent_search_remove, entity.title),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * Legacy BrowseItem is an adapter at the edge of old search sources.
 * Shared native result layout never receives browse IDs or source models.
 */
@Composable
private fun BrowseRow(
    item: BrowseItem,
    onClick: (() -> Unit)?,
    onLongPress: (() -> Unit)? = null,
    localDownloaded: Boolean = false,
) {
    NativeSearchResultRow(
        row = NativeSearchRowUi(
            title = item.title,
            subtitle = item.subtitle.ifBlank {
                item.type.name.lowercase(Locale.ROOT)
                    .replaceFirstChar { it.uppercase(Locale.ROOT) }
            },
            artworkUri = item.thumbnailUrl,
            artistPortrait = item.type == BrowseType.ARTIST,
            downloadBadge = localDownloaded,
        ),
        onClick = onClick,
        onLongPress = onLongPress,
    )
}

/** Format verified metadata durations when explicitly needed outside song/search rows. */
fun canonicalDurationLabel(durationMs: Long?): String? {
    if (durationMs == null || durationMs < 1000L) return null
    val totalSeconds = durationMs / 1000L
    val hours = totalSeconds / 3600L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes % 60L, seconds)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}

/**
 * Filter pills rather than a tab row: squarish rounded rectangles, the selected
 * one inverted. They scroll horizontally so a long label set never squeezes the
 * text, and the gutter padding sits inside the scroll so it scrolls with them.
 */
@Composable
private fun SearchFilterTabs(
    appleStyle: Boolean = false,
    filter: SearchFilter,
    onFilterChange: (SearchFilter) -> Unit,
    available: List<SearchFilter> = SearchFilter.entries,
) {
    val haptics = rememberHaptics()
    val reduceMotion = LocalReduceAnimations.current
    val selectionDuration = GlobalMotionPolicy.duration(GlobalMotionPolicy.selectionTintMillis, reduceMotion)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(
                horizontal = if (appleStyle) 0.dp else PAGE_GUTTER,
                vertical = if (appleStyle) 4.dp else 6.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        available.forEach { entry ->
            val selected = entry == filter
            if (appleStyle) {
                // Bitchord-only tint feedback. AM-DECOMP verifies selection
                // colors but does not establish a timing for the indicator.
                val textTint by animateColorAsState(
                    targetValue = if (selected) appleMusicKeyColor() else MaterialTheme.colorScheme.onSurfaceVariant,
                    animationSpec = tween(durationMillis = selectionDuration),
                    label = "appleResultTabTextTint",
                )
                val lineTint by animateColorAsState(
                    targetValue = if (selected) appleMusicKeyColor() else Color.Transparent,
                    animationSpec = tween(durationMillis = selectionDuration),
                    label = "appleResultTabUnderlineTint",
                )
                Column(
                    // Horizontal scrolling supplies unbounded width; use intrinsic
                    // label width so the fillMaxWidth bar cannot collapse.
                    modifier = Modifier.width(IntrinsicSize.Max).clickable {
                        if (!selected) haptics.play(Haptic.Select)
                        onFilterChange(entry)
                    }.semantics { this.selected = selected }
                        .testTag("native-search-filter-${entry.name}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = when (entry) {
                            SearchFilter.ALL -> stringResource(Res.string.apple_search_top_results)
                            SearchFilter.SONGS -> stringResource(Res.string.canonical_filter_songs)
                            SearchFilter.ALBUMS -> stringResource(Res.string.albums)
                            SearchFilter.ARTISTS -> stringResource(Res.string.artists)
                            SearchFilter.VIDEOS -> stringResource(Res.string.canonical_filter_videos)
                            SearchFilter.PLAYLISTS -> stringResource(Res.string.playlists)
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) NativeTypographyMetrics.semibold else NativeTypographyMetrics.medium,
                        color = textTint,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                    Box(
                        Modifier.fillMaxWidth()
                            .height(NativeMediaCardMetrics.resultTabIndicatorHeight)
                            .testTag(if (selected) "apple-selected-result-indicator" else "apple-result-indicator")
                            .background(lineTint),
                    )
                }
            } else Box(
                modifier = Modifier
                    .clip(FILTER_PILL_SHAPE)
                    .background(
                        if (selected) MaterialTheme.colorScheme.onBackground
                        else MaterialTheme.colorScheme.surfaceVariant,
                    )
                    // Only the pill that isn't already selected has anything to
                    // report — re-tapping the current filter changes nothing, so
                    // buzzing for it would be feedback for a no-op.
                    .clickable {
                        if (!selected) haptics.play(Haptic.Select)
                        onFilterChange(entry)
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = when (entry) {
                        SearchFilter.ALL -> stringResource(Res.string.canonical_filter_all)
                        SearchFilter.SONGS -> stringResource(Res.string.canonical_filter_songs)
                        SearchFilter.ALBUMS -> stringResource(Res.string.albums)
                        SearchFilter.ARTISTS -> stringResource(Res.string.artists)
                        SearchFilter.VIDEOS -> stringResource(Res.string.canonical_filter_videos)
                        SearchFilter.PLAYLISTS -> stringResource(Res.string.playlists)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) MaterialTheme.colorScheme.background
                    else MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Root-search origins are a pre-submit step, just as Apple shows its catalog
 * selector before the category tabs. Bitchord must keep its third Server
 * source rather than mislabel MusicBrainz as an Apple Music subscription.
 */
@Composable
fun AppleSearchOriginTabs(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val reduceMotion = LocalReduceAnimations.current
    val selectionDuration = GlobalMotionPolicy.duration(GlobalMotionPolicy.selectionTintMillis, reduceMotion)
    Row(
        modifier = Modifier.fillMaxWidth().then(
            if (options.size <= 2) Modifier else Modifier.horizontalScroll(rememberScrollState()),
        ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val textTint by animateColorAsState(
                targetValue = if (selected) appleMusicKeyColor() else MaterialTheme.colorScheme.onSurfaceVariant,
                animationSpec = tween(durationMillis = selectionDuration),
                label = "appleOriginTabTextTint",
            )
            val lineTint by animateColorAsState(
                targetValue = if (selected) appleMusicKeyColor() else Color.Transparent,
                animationSpec = tween(durationMillis = selectionDuration),
                label = "appleOriginTabUnderlineTint",
            )
            Column(
                modifier = Modifier
                    .then(if (options.size <= 2) Modifier.weight(1f) else Modifier.width(IntrinsicSize.Max))
                    .clickable { if (!selected) onSelect(index) }
                    .semantics { this.selected = selected }
                    .testTag("native-search-origin-$index"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = label.uppercase(Locale.getDefault()),
                    style = MaterialTheme.typography.titleSmall,
                    color = textTint,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 13.dp),
                )
                Box(
                    Modifier.fillMaxWidth()
                        .height(3.dp)
                        .testTag(if (selected) "apple-selected-origin-indicator" else "apple-origin-indicator")
                        .background(lineTint),
                )
            }
        }
    }
}

/** Rounded, but well short of a capsule — the corner reads as a cut, not a curve. */
/** Apple-style selected tabs are blue independently of the dynamic artwork theme. */

private val FILTER_PILL_SHAPE = RoundedCornerShape(12.dp)

private fun nativeCatalogCanOwnVisibleResults(
    mb:Boolean,canonical:UiState<List<CanonicalCatalogSearchRow>>?,query:String,filter:SearchFilter,
    artists:UiState<List<AppleEditorialSearchRow>>?,tracks:UiState<List<AppleEditorialTrackSearchRow>>?,
    albums:UiState<List<AppleEditorialSearchRow>>?,discogsArtists:UiState<List<DiscogsNativeArtistSearchRow>>?,
    discogsAlbums:UiState<List<DiscogsNativeReleaseSearchRow>>?,
):Boolean {
    if(mb)return canonicalRowsForQuery((canonical as? UiState.Success)?.data.orEmpty(),query,filter).isEmpty()
    val hasArtists=(artists as? UiState.Success)?.data.orEmpty().isNotEmpty()||
        (discogsArtists as? UiState.Success)?.data.orEmpty().isNotEmpty()
    val hasAlbums=(albums as? UiState.Success)?.data.orEmpty().isNotEmpty()||
        (discogsAlbums as? UiState.Success)?.data.orEmpty().isNotEmpty()
    val hasTracks=(tracks as? UiState.Success)?.data.orEmpty().isNotEmpty()
    return when(filter){
        SearchFilter.ARTISTS->!hasArtists
        SearchFilter.ALBUMS->!hasAlbums
        SearchFilter.SONGS->!hasTracks
        else->!hasArtists&&!hasAlbums&&!hasTracks
    }
}
