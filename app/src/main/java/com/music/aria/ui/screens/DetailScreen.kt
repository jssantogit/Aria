package com.music.aria.ui.screens

import android.os.Build
import com.music.aria.R

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import com.music.aria.ui.components.artistShelfContentTransform
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import com.music.aria.ui.components.liquidGlassRim
import com.music.aria.ui.components.longPressMenuClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import com.music.aria.data.model.LibraryState
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.aria.ui.components.ResilientAppleCover
import coil3.compose.LocalPlatformContext
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.transformations
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.delay
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import com.music.aria.data.LocalGroups
import com.music.aria.data.matchesSearch
import com.music.aria.data.sortedForLibrary
import com.music.aria.data.useTrackTags
import com.music.aria.ui.components.CoverPlaceholder
import com.music.aria.ui.components.CanonicalRatingStars
import com.music.aria.ui.components.SourceQuality
import com.music.aria.ui.components.SourceQualityBadge
import com.music.aria.ui.components.RatingDisplay
import com.music.aria.data.catalog.metadata.isCoverArchiveImageHost
import com.music.aria.data.canvas.AppleArtistArt
import com.music.aria.data.DebugLog as Log
import com.music.aria.data.canvas.AppleArtistArtRepository
import com.music.aria.data.canvas.ArtistSignature
import com.music.aria.data.canvas.ArtistSignatureRepository
import com.music.aria.data.canvas.SignatureInkTransformation
import com.music.aria.data.canvas.keyColors
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials
import com.music.aria.data.canvas.CanvasArtwork
import com.music.aria.data.canvas.CanvasRepository
import com.music.aria.data.canvas.VisualStillMedia
import com.music.aria.data.canvas.VisualSurface
import com.music.aria.data.canvas.isSafeVisualMediaUrl
import com.music.aria.data.canvas.VisualArtworkCandidate
import com.music.aria.data.canvas.VisualArtworkPriority
import com.music.aria.data.canvas.VisualArtworkPrefetch
import com.music.aria.data.canvas.VisualRetentionMode
import com.music.aria.data.model.BrowseType
import com.music.aria.data.model.DetailPage
import com.music.aria.data.model.CARD_ART_PX
import com.music.aria.data.model.HEADER_ART_PX
import com.music.aria.data.model.ROW_ART_PX
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.settings.SongSort
import com.music.aria.data.model.Song
import com.music.aria.data.model.SubscriptionState
import com.music.aria.data.model.UiState
import com.music.aria.data.model.artworkAt
import com.music.aria.data.model.durationMillis
import com.music.aria.data.model.playingRowMatcher
import com.music.aria.data.settings.AppSettings
import com.music.aria.ui.components.DownloadedBadge
import com.music.aria.ui.components.ExplicitSongTitle
import com.music.aria.ui.components.LIBRARY_GRID_SPACING
import com.music.aria.ui.components.MessageState
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.components.NUMBERED_ROW_DIVIDER_INSET
import com.music.aria.ui.components.RowMoreButton
import com.music.aria.ui.components.NativeMediaCardMetrics
import com.music.aria.ui.components.ROW_DIVIDER_INSET
import com.music.aria.ui.components.SHELF_CARD_WIDTH
import com.music.aria.ui.components.SongRow
import com.music.aria.ui.components.NativeDetailTrackRowLayout
import com.music.aria.ui.components.NativeDetailTrackArtwork
import com.music.aria.ui.components.NativeDetailTrackNumber
import com.music.aria.ui.components.CanonicalSongRatingStars
import com.music.aria.ui.components.SearchPlayingBars
import com.music.aria.ui.components.libraryGrid
import com.music.aria.ui.components.lightweightLiquidGlass
import com.music.aria.ui.components.thumbnailBorder
import com.music.aria.ui.components.detailSkeleton
import com.music.aria.ui.components.topBarContentPadding
import com.music.aria.ui.components.trackColumnWidth
import com.music.aria.ui.haptics.Haptic
import com.music.aria.ui.haptics.rememberHaptics
import com.music.aria.ui.icons.AriaIcons
import com.music.aria.ui.player.CanvasArtworkPlayer
import com.music.aria.ui.theme.ArtworkPalette
import com.music.aria.ui.theme.rememberArtworkPalette
import kotlin.math.roundToInt
import java.util.Locale

/** Exact source-owned artist identities must not acquire an unrelated
 * portrait or signature by matching the display name. */
internal fun nativeArtistAllowsNameBasedAuxiliaryVisuals(browseId: String): Boolean =
    !browseId.startsWith("discogs:") && !browseId.startsWith("apple_music_web:")

internal fun nativeShelfCardIsArtist(browseId: String?): Boolean =
    com.music.aria.ui.AppleMusicWebNativeRoute.parse(browseId)?.kind ==
        com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ARTIST

private const val MAX_ARTIST_SONGS = 20
private const val SONGS_PER_COLUMN = 4
private const val ARTIST_ROW_MAX_ITEMS = 5

/** The artist photo, very slightly taller than it is wide. */
private const val ARTIST_PHOTO_RATIO = 0.95f

/** The framed sleeve on a release page, as a fraction of the page width. */
private const val SLEEVE_FRACTION = 0.76f

/** ...and of its height, so a landscape window still shows the title under it. */
private const val SLEEVE_MAX_HEIGHT = 0.5f

/**
 * Downloads is a device FOLDER (BrowseType.OTHER), but its hero presents
 * playable songs and the same release-style artwork/actions as album pages.
 * Downloaded albums/playlists each have a typed page; grouping by album tags
 * also resolves to BrowseType.ALBUM. Keep Local Music, Cache and other folders
 * unchanged rather than globally treating every local: path as a release.
 */
internal fun nativeReleaseUsesAlbumGeometry(browseId: String, type: BrowseType): Boolean =
    type == BrowseType.ALBUM ||
        type == BrowseType.PLAYLIST ||
        browseId == "local:downloads" ||
        browseId.startsWith(com.music.aria.download.Downloads.PLAYLIST_PREFIX) ||
        com.music.aria.data.LocalGroups.typeOf(browseId) == BrowseType.ALBUM

/** Shuffle and Add to Library either side of the release page's Play pill. */

/** Past this the Play pill stops growing, so a tablet doesn't get a bar. */

/**
 * Where the search field sits once it is open — directly under the header,
 * which is item zero. The one place that has to know, so that opening the
 * search can carry the page up to it.
 */
private const val SEARCH_ITEM_INDEX = 1

/** The inset the header text and the action pills share. */

/** Extra breathing room for the editorial copy on album and artist pages. */

/** The artist bio and everything below it: the page edge every page shares. */
private val ARTIST_CONTENT_GUTTER = PAGE_GUTTER

/**
 * How far past the foot of the artist photo the name is allowed to hang.
 *
 * Sat flush to the bottom of the picture it lands wherever the picture happens
 * to be busy, and on a photo with anything going on down there the name reads
 * as part of it rather than as a caption to it. Dropped clear, it sits on the
 * blurred colour instead, which has nothing in it to compete.
 */

/** How far the artist name/logo and everything under it sit above the usual [HEADER_DROP]. */

/** The artist action row: a large Play flanked by two smaller glass circles. */

/** A larger share of a smaller circle than the release headers' 0.44. */

/** The title logo's widest share of the page, and tallest share of the photo. */

/** The signature closing the About section. */

/** A signature is drawn at this share of a title logo's size. */


/** Vector signatures decode at this width so small files stay crisp laid out large. */

private val CREDIT_SEPARATOR = Regex(""",\s|\s&\s|\s(?:x|and|feat\.?|ft\.?|with)\s""", RegexOption.IGNORE_CASE)

/** Whether this reads as several artists credited together rather than one name. */
private fun String.looksLikeCredit() = CREDIT_SEPARATOR.containsMatchIn(this)

/**
 * Album / artist / playlist page. Rendered inside the main content area
 * rather than as a sheet, so the tab bar and mini player stay visible.
 *
 * The page paints itself in the artwork's own colours — one solid tint behind
 * everything, secondary text in a lighter shade of the same hue, and an accent
 * taken off the sleeve for whatever is playing. See [rememberArtworkPalette]
 * for how those are derived and kept legible.
 *
 * A release is one layer: the list, sleeve and all, on a flat colour. An
 * artist page adds [PageBackground] under it — the photograph, dissolving into
 * the tint — since that picture runs edge to edge up under the bar. Nothing in
 * either is re-blurred while the page scrolls.
 */
/**
 * Source-neutral, non-playable track metadata. Apple/iTunes and other catalogs
 * must not invent a Song, RecordingId or a MusicBrainz identity to render the
 * very same numbered rows used by the existing complete DetailScreen.
 */
internal fun appleArtistNativeMetadataTrack(track: AppleEditorialTrackSearchRow): NativeMetadataTrack =
    NativeMetadataTrack(
        key = track.key, title = track.title, credit = track.artistName,
        trackNumber = track.trackNumber, discNumber = null, durationMs = track.durationMs,
        artworkUri = track.artworkUri, recordingIsrc = track.recordingIsrc,
        albumTitle = track.albumTitle, hasAudioPreview = track.hasAudioPreview,
    )

data class NativeMetadataTrack(
    val key: String,
    val title: String,
    val credit: String?,
    val trackNumber: Int?,
    val discNumber: Int?,
    /** Preserve exact source positions such as A1 or CD2-3. */
    val sourcePosition: String? = null,
    val durationMs: Long? = null,
    val workTitle: String? = null,
    val artworkUri: String? = null,
    val releaseCaption: String? = null,
    /** Source-owned URL, never a playable media identifier. */
    val sourceStoreUrl: String? = null,
    /** Source evidence only; playback still requires current admission and resolution. */
    val hasAudioPreview: Boolean = false,
    val recordingIsrc: String? = null,
    val albumTitle: String? = null,
)

internal data class NativeDetailAttribution(
    val text: String,
    val url: String?,
    val disclaimer: String?,
)

@Composable
internal fun DetailScreen(
    page: DetailPage,
    currentSong: Song?,
    isPlaying: Boolean,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
    onShuffle: (List<Song>) -> Unit,
    onSectionItemClick: (ShelfItem) -> Unit,
    onArtistClick: (String, String) -> Unit,
    onAddSuggested: (Song) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    activeShelf: HomeShelf? = null,
    onActiveShelfChange: (HomeShelf?) -> Unit = {},
    /**
     * Holding one of the album cards on an artist page — the same menu the
     * shelves on every other tab open, so a release can be queued from
     * wherever it is seen rather than only from its own page.
     */
    onSectionItemLongPress: ((ShelfItem) -> Unit)? = null,
    /** Artist cards only: Group MBID -> exact promotional artwork and store URL. */
    appleGroupCardPromotions: Map<String, Pair<String, String>> = emptyMap(),
    /**
     * Whether the filter box is open under the header. Owned by the caller
     * because the control that opens it sits in the top bar, beside the sort
     * and overflow buttons, not on this page.
     */
    searching: Boolean = false,
    onSearchingChange: (Boolean) -> Unit = {},
    /**
     * Saves this release to the account's library, or takes it out —
     * [DetailPage.library] says which way round. Null hides the control
     * entirely, which is the answer for a guest and for the pages YouTube never
     * offers to save; there is nothing to show a signed-out user here that
     * wouldn't just be refused.
     */
    onToggleLibrary: (() -> Unit)? = null,
    /**
     * Subscribes to this artist's channel, or unsubscribes —
     * [DetailPage.subscription] says which way round. The artist page's answer
     * to [onToggleLibrary], and null in the same circumstances: a guest, or a
     * page whose header never offered the button.
     */
    onToggleSubscription: (() -> Unit)? = null,
    /** Library state of releases shown as cards on this page, by browse id. */
    releaseLibrary: Map<String, LibraryState> = emptyMap(),
    onLoadReleaseLibrary: ((String) -> Unit)? = null,
    /** Null where saving isn't offered — a guest. */
    onToggleReleaseLibrary: ((String) -> Unit)? = null,
    /**
     * How the track list is ordered — the release's own running order by
     * default, or alphabetical. Owned by the caller rather than this page
     * because the control for it lives in the top bar, alongside the account
     * photo, not in this header.
     */
    songSort: SongSort = SongSort.DEFAULT,
    /**
     * Set when this page is a device folder — Downloads, Local Music and the
     * like. The header is the same as any playlist's; under it, instead of one
     * running order, come the folder's Songs / Artists / Albums tabs. See
     * [LocalFolder].
     */
    folder: LocalFolder? = null,
    /** Public tracklist metadata; never manufactured as a playable Song. */
    canonicalTracks: List<CanonicalCatalogSearchRow> = emptyList(),
    /** Generic non-playable tracks rendered through the original numbered list. */
    metadataTracks: List<NativeMetadataTrack> = emptyList(),
    /** Indexed playable subset; keeps the full tracklist and repeated entries. */
    metadataPlayableSongs: Map<Int, Song> = emptyMap(),
    /** Apple artist ID-confirmed recordings, metadata only and never a top chart. */
    appleArtistTracks: List<AppleEditorialTrackSearchRow> = emptyList(),
    onAppleArtistTrackPlay: ((AppleEditorialTrackSearchRow) -> Unit)? = null,
    sourceArtistTracksRanked: Boolean = false,
    onMetadataTrackHold: ((NativeMetadataTrack) -> Unit)? = null,
    onMetadataTrackOpenAlbum: ((NativeMetadataTrack) -> Unit)? = null,
    /** Explicit provider-owned track action; the host resolves audio at invocation. */
    onMetadataLibraryPlay: ((List<NativeMetadataTrack>, Int?, Boolean) -> Unit)? = null,
    sourceAlbumMetadata: CanonicalAlbumFooterMetadata? = null,
    sourceDeclaredTrackCount: Int? = null,
    /** Explicit Apple Music URL → MusicBrainz artist relation; never inferred. */
    verifiedAppleArtistMbid: String? = null,
    /** Exact artist photo if the source has an independently proven identity. */
    artistHeroOverride: String? = null,
    sourceArtistStoreUrl: String? = null,
    releaseHeroOverride: String? = null,
    releaseMotionOverride: CanvasArtwork? = null,
    /** Do not run a covered detail's video decoder under the expanded player. */
    detailMotionVisible: Boolean = true,
    /** Source-owned album credit ID, supplied only after provider verification. */
    sourceAlbumArtistBrowseId: String? = null,
    sourceAlbumArtistDisplayName: String? = null,
    /** Source-specific supplemental content inside this single native list. */
    footerContent: LazyListScope.(ArtworkPalette) -> Unit = {},
    onCanonicalTrackPlay: ((CanonicalCatalogSearchRow) -> Unit)? = null,
    /** Local-only play/shuffle for a verified MusicBrainz album tracklist. */
    onCanonicalCollectionPlay: ((List<CanonicalCatalogSearchRow>, Int?, Boolean) -> Unit)? = null,
    /** Full-screen lifted metadata menu owned by the root, not an M3 dropdown. */
    onCanonicalTrackHold: ((CanonicalCatalogSearchRow) -> Unit)? = null,
    /** Verified ListenBrainz order plus independent MusicBrainz recording credits. */
    canonicalPublicTopTracks: List<CanonicalCatalogSearchRow> = emptyList(),
    canonicalPublicTopSampled: Boolean = false,
    onCanonicalPublicTopOpen: ((CanonicalCatalogSearchRow) -> Unit)? = null,
    /** Verified current MusicBrainz ReleaseGroup, never an inferred local Song. */
    canonicalFeaturedRelease: CanonicalCatalogSearchRow? = null,
    onCanonicalFeaturedReleaseOpen: ((CanonicalCatalogSearchRow) -> Unit)? = null,
    /** Lift public artist cards using the same canonical actions as search results. */
    onCanonicalArtistEntityHold: ((CanonicalCatalogSearchRow) -> Unit)? = null,
    /** MBID, title, creator and description only: no internal DTO in public API. */
    onCanonicalArtistPlaylistOpen: ((String, String, String, String?) -> Unit)? = null,
    onCanonicalArtistPlaylistHold: ((String, String, String, String?) -> Unit)? = null,
    /** The source's exact dated recent release, rendered as the same native card. */
    sourceFeaturedRelease: ShelfItem? = null,
    /** Optional explicit submit for source-owned discography beyond cached pages. */
    onArtistReleaseSearch: ((String) -> Unit)? = null,
    /** Same Apple discography pager from the native "Ver tudo" grid. */
    onArtistReleaseLoadMore: (() -> Unit)? = null,
    onArtistSourceTracksLoadMore: (() -> Unit)? = null,
    artistShelfCanContinue: (HomeShelf) -> Boolean = { false },
    /** Exact product link accompanying a verified external promotional cover. */
    sourceArtworkStoreUrl: String? = null,
    onPlaylistStation: (() -> Unit)? = null,
    playlistStationDecade: Int? = null,
) {
    val rawSongs = (page.songs as? UiState.Success)?.data.orEmpty()
    // A folder keeps its own sort — the one its top bar menu sets — rather
    // than the per-page one a release takes.
    val folderSort = folder?.sort
    val songs = remember(rawSongs, songSort, folderSort) {
        if (folderSort != null) rawSongs.sortedForLibrary(folderSort) else rawSongs.sortedForDetail(songSort)
    }
    // What a numbered row shows regardless of [songSort] — an album's track
    // numbers are the sleeve's own and must not relabel themselves to match
    // wherever a sort put the row. An album grouped off a device's files
    // numbers from its tags where they say, since a release with a track
    // missing must not renumber the rest.
    val originalTrackNumbers = remember(rawSongs) {
        val byTag = rawSongs.useTrackTags()
        rawSongs.withIndex().associate { (i, s) -> s.videoId to ((if (byTag) s.trackNumber else null) ?: (i + 1)) }
    }
    val isArtist = page.type == BrowseType.ARTIST
    val isLocalArtist = isArtist && LocalGroups.isArtist(page.browseId)
    // Only the explicitly legacy artist browse feed carries provider-ranked
    // tracks today. MusicBrainz catalog results do not provide popularity;
    // locally available recordings never constitute ranking evidence.
    val legacyRankedArtistFeed = isArtist &&
        nativeArtistLegacyRankedFeed(page.browseId)
    val appleIdentityAuthorized = if (isArtist && page.browseId.startsWith("itunes:")) {
        // A disabled identity provider cannot keep publishing a previously
        // resolved Apple→MB crosswalk or its related-artist shelves.
        val identitySnapshot = com.music.aria.data.providers.ProviderRuntime.state
            ?.collectAsStateWithLifecycle()?.value
        identitySnapshot != null &&
            com.music.aria.data.providers.ProviderRuntime.gateOrNull()?.open(
            com.music.aria.data.providers.ProviderCapability.IDENTITY,
            com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ,
        ) != null
    } else false
    val publicArtistMbid = page.browseId.takeIf {
        isArtist && it.startsWith("catalog:ARTIST:")
    }?.removePrefix("catalog:ARTIST:") ?: verifiedAppleArtistMbid?.takeIf {
        appleIdentityAuthorized &&
            Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$").matches(it)
    }
    val publicTopRows = if (publicArtistMbid != null &&
        onCanonicalPublicTopOpen != null
    ) canonicalPublicTopTracks.filter {
        it.kind == CanonicalSearchKind.RECORDING &&
            it.artistScopeMbid?.equals(publicArtistMbid, ignoreCase = true) == true
    } else emptyList()
    // Only exact, proven artist MBIDs may enter a canonical artist shelf.
    // Other canonicalTracks are album rows and must never be silently
    // converted into a second, numbered artist tracklist.
    val scopedCanonicalArtistTracks = if (publicArtistMbid != null) canonicalTracks.filter {
        it.kind == CanonicalSearchKind.RECORDING &&
            it.artistScopeMbid?.equals(publicArtistMbid, ignoreCase = true) == true
    } else emptyList()
    val artistTrackOrigin = nativeArtistTrackOrigin(
        hasAppleMetadata = isArtist && appleArtistTracks.isNotEmpty(),
        hasVerifiedCatalog = isArtist && publicTopRows.isNotEmpty() &&
            onCanonicalPublicTopOpen != null,
        hasScopedCatalog = isArtist && scopedCanonicalArtistTracks.isNotEmpty(),
        hasOwnedAudio = isArtist && songs.isNotEmpty(),
        hasSourceMetadata = isArtist && metadataTracks.isNotEmpty(),
    )
    val artistVisibleSections = nativeArtistVisibleSections(
        NativeArtistSectionEvidence(
            context = if (isLocalArtist) NativeArtistContext.LIBRARY
                else NativeArtistContext.ONLINE_CATALOG,
            hasTracks = isArtist && (songs.isNotEmpty() || publicTopRows.isNotEmpty() ||
                scopedCanonicalArtistTracks.isNotEmpty()),
            hasVerifiedPopularity = legacyRankedArtistFeed || publicTopRows.isNotEmpty(),
        ),
    )
    val catalogRatingTarget = remember(page.browseId) {
        canonicalCatalogEntityRatingTarget(page.browseId)
    }
    val catalogRating by rememberCanonicalCatalogEntityRating(catalogRatingTarget)
    var editingCatalogRating by remember(page.browseId) { mutableStateOf(false) }
    var artistRatingAnchor by remember(page.browseId) {
        mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    }
    if (editingCatalogRating && catalogRatingTarget != null) {
        CanonicalCatalogEntityRatingDialog(
            target = catalogRatingTarget,
            title = canonicalCatalogRatingLabel(catalogRatingTarget),
            onDismiss = { editingCatalogRating = false },
            anchorBounds = if (isArtist) artistRatingAnchor else null,
            artworkUrl = page.thumbnailUrl,
        )
    }
    val localArtistContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val catalogPinRepo = remember(localArtistContext) {
        CatalogMetadataPinRepository.get(localArtistContext)
    }
    val catalogPins by catalogPinRepo.pins.collectAsStateWithLifecycle()
    val catalogPin = remember(page.browseId, page.title, page.subtitle, page.thumbnailUrl) {
        CatalogMetadataPin(
            browseId = page.browseId,
            title = page.title.trim().take(240),
            subtitle = page.subtitle.orEmpty().take(240),
            artworkUrl = trustedCatalogMetadataPinArtwork(page.thumbnailUrl),
        )
    }
    val canPinCatalogRelease = page.browseId.startsWith("catalog:") &&
        catalogRatingTarget?.entityType in setOf("ALBUM", "RELEASE_GROUP") &&
        validCatalogMetadataPin(catalogPin)
    val canPinAmsPlaylist = page.type == BrowseType.PLAYLIST && page.browseId.startsWith("apple_music_web:") && validCatalogMetadataPin(catalogPin)
    // Prefetch one hero and the first visible cards from any metadata
    // provider. The same Coil memory/disk cache serves their eventual native
    // AsyncImage nodes, so this never creates another image pipeline.
    val warmupTargets = remember(page.browseId, page.thumbnailUrl,
        publicTopRows, canonicalTracks, page.sections,
    ) {
        buildList {
            add(VisualArtworkCandidate(page.thumbnailUrl,
                VisualArtworkPriority.HERO, HEADER_ART_PX))
            publicTopRows.take(4).forEach { row ->
                add(VisualArtworkCandidate(row.artworkUri,
                    VisualArtworkPriority.VISIBLE, ROW_ART_PX))
            }
            canonicalTracks.take(5).forEach { row ->
                add(VisualArtworkCandidate(row.artworkUri,
                    VisualArtworkPriority.VISIBLE, ROW_ART_PX))
            }
            page.sections.take(3).forEach { section ->
                section.items.take(3).forEach { item ->
                    add(VisualArtworkCandidate(item.thumbnailUrl,
                        VisualArtworkPriority.NEARBY, CARD_ART_PX))
                }
            }
        }
    }
    LaunchedEffect(warmupTargets) {
        VisualArtworkPrefetch.warm(localArtistContext, warmupTargets)
    }

    var localArtistRecent by remember(page.browseId) { mutableStateOf<ShelfItem?>(null) }
    LaunchedEffect(page.browseId, rawSongs, page.sections) {
        localArtistRecent = if (isLocalArtist && page.sections.isNotEmpty()) {
            try {
                mostRecentVerifiedLocalArtistAlbum(
                    localArtistContext, rawSongs, page.sections,
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } else null
    }
    // Whether the top release card's album is already saved isn't on the shelf
    // item; it is read off the album once, as soon as the card is known.
    val topReleaseId = if (isArtist && !isLocalArtist)
        page.sections.topRelease()?.browseId else null
    LaunchedEffect(topReleaseId) { topReleaseId?.let { onLoadReleaseLibrary?.invoke(it) } }
    // Apple Music's hero photo and title logo for this artist, found by name.
    // Null until (and unless) it arrives; the YouTube header stands in meanwhile.
    val exactAmsArtist = isArtist && page.browseId.startsWith("apple_music_web:")
    val exactAppleArtist = isArtist && (page.browseId.startsWith("itunes:") || exactAmsArtist)
    // A Discogs Artist ID proves neither an Apple portrait nor a
    // name-matched handwritten signature. Homonyms must not leak visuals
    // from another artist into this source-native catalog page.
    val allowAuxiliaryNameVisuals = nativeArtistAllowsNameBasedAuxiliaryVisuals(
        page.browseId,
    )
    val artistArtPolicy = com.music.aria.data.providers.ProviderRuntime.state
        ?.collectAsStateWithLifecycle()?.value
    val exactAmsArtAllowed = exactAmsArtist && artistArtPolicy != null &&
        com.music.aria.data.providers.ProviderRuntime.gateOrNull()?.open(
            com.music.aria.data.providers.ProviderCapability.ARTIST_ARTWORK,
            com.music.aria.data.providers.BuiltInProviderKeys.APPLE_ARTIST_ART,
        ) != null
    var loadedAppleArt by remember(page.browseId) {
        mutableStateOf(
            if (isArtist && !exactAppleArtist && allowAuxiliaryNameVisuals)
                AppleArtistArtRepository.cached(page.title)
            else null
        )
    }
    val appleArt = loadedAppleArt.takeUnless { exactAmsArtist && !exactAmsArtAllowed }
    // Secondary provider: handwritten signature from the user's own
    // artist-signature API. Drawn only when Apple has no title logo.
    val signatureEnabled by AppSettings.signatureApiEnabled.collectAsStateWithLifecycle()
    val signatureBaseUrl by AppSettings.signatureApiUrl.collectAsStateWithLifecycle()
    val signatureUpdates by ArtistSignatureRepository.updates.collectAsStateWithLifecycle()
    var signature by remember(page.browseId) { mutableStateOf<ArtistSignature?>(null) }
    // Opened from a track, the title is the whole credit ("A, B & C") until the
    // page loads and swaps in the one artist's name. Searching a credit finds
    // nobody, so a title that reads as several artists waits for that swap; any
    // other name starts the moment the page opens.
    val nameSettled = !page.title.looksLikeCredit() || page.songs !is UiState.Loading
    LaunchedEffect(page.browseId, page.title, nameSettled, sourceArtistStoreUrl, exactAmsArtAllowed) {
        if (exactAmsArtist)
            loadedAppleArt = if (exactAmsArtAllowed)
                AppleArtistArtRepository.artForExactStoreArtist(page.browseId, sourceArtistStoreUrl) else null
        else if (isArtist && !exactAppleArtist && allowAuxiliaryNameVisuals && nameSettled)
            loadedAppleArt = AppleArtistArtRepository.artFor(page.title) ?: loadedAppleArt
    }
    LaunchedEffect(page.browseId, page.title, nameSettled, signatureEnabled, signatureBaseUrl, signatureUpdates) {
        if (!isArtist || !nameSettled || !allowAuxiliaryNameVisuals) {
            signature = null
            return@LaunchedEffect
        }
        val base = ArtistSignatureRepository.effectiveBaseUrl(signatureEnabled, signatureBaseUrl)
        if (base == null) {
            signature = null
            return@LaunchedEffect
        }
        // Bounded retries with backoff: a sleeping self-hosted API needs
        // ~30-60s to wake (Render free tier), and a single miss here would
        // otherwise stand until the page is reopened. Genuine misses aren't
        // cached, so retrying is cheap. Covers roughly a full wake cycle.
        val backoff = listOf(0L, 5_000L, 15_000L, 30_000L)
        for (wait in backoff) {
            if (wait > 0) delay(wait)
            signature = ArtistSignatureRepository.cached(page.title, base)
                ?: ArtistSignatureRepository.signatureFor(page.title, base)
                ?: signature
            if (signature != null) return@LaunchedEffect
        }
    }
    val catalogArtwork = com.music.aria.ui.rememberCatalogShelfArtwork(
        active = page.browseId.startsWith("catalog:") && detailMotionVisible,
    )
    val resolvedCatalogArtwork = catalogArtwork(page.browseId, page.thumbnailUrl)
    val palette = rememberArtworkPalette(
        imageUrl = appleArt?.heroUrl ?: artistHeroOverride ?: releaseHeroOverride ?: resolvedCatalogArtwork ?: page.thumbnailUrl,
        keyColors = appleArt?.keyColors(),
    )

    // Narrowing the running order in place — the release equivalent of the
    // filter box on the Local Music tab, and the one thing a long track list
    // needs that scrolling can't give it. [searching] says whether it is open;
    // the text itself is the page's, and goes when the box does: a filter left
    // on an album that was closed and reopened would be a page that appears to
    // have lost most of its tracks.
    var query by rememberSaveable(page.browseId) { mutableStateOf("") }
    val canonicalVisibleTrackIndices = remember(canonicalTracks, query, songSort) {
        canonicalMetadataAlbumVisibleIndices(
            canonicalTracks.map { it.title to it.subtitle }, query, songSort,
        )
    }
    // Whether the field still owes the keyboard an appearance. Held here rather
    // than in the field, which is a row in a lazy list: scrolled out of sight it
    // is disposed, and a field that asks for focus every time it is composed
    // would throw the keyboard back up each time it scrolled into view.
    var focusSearch by remember(page.browseId) { mutableStateOf(false) }
    val closeSearch = { onSearchingChange(false) }
    // Back closes the search first — this handler is registered after the one
    // that pops the page, so it is the one that answers while it's enabled.
    BackHandler(enabled = searching) { closeSearch() }

    // Each surviving row still knows where it sat in the full running order, so
    // an album's track numbers stay the album's rather than becoming positions
    // in the filtered list.
    val matches = remember(songs, query) { songs.matching(query) }
    val metadataVisibleTrackIndices = remember(metadataTracks, query, songSort) {
        canonicalMetadataAlbumVisibleIndices(
            metadataTracks.map { it.title to it.credit }, query, songSort,
        )
    }
    val metadataHeaderQueue = remember(metadataTracks, metadataPlayableSongs) {
        metadataTracks.indices.mapNotNull(metadataPlayableSongs::get)
    }
    val metadataFilteredQueue = remember(metadataVisibleTrackIndices, metadataPlayableSongs) {
        metadataVisibleTrackIndices.filter { it in metadataPlayableSongs }
    }
    val canPlaySourceMetadata = metadataHeaderQueue.isNotEmpty() ||
        (onMetadataLibraryPlay != null && metadataTracks.isNotEmpty())
    fun playMetadataRow(originalIndex: Int) {
        val action = onMetadataLibraryPlay
        if (action != null) {
            // Membership is the complete loaded release, independent of the tapped row or search filter.
            if (originalIndex in metadataVisibleTrackIndices && originalIndex in metadataTracks.indices)
                action(metadataTracks, originalIndex, false)
            return
        }
        val selected = metadataFilteredQueue.indexOf(originalIndex)
        if (selected >= 0) onSongClick(metadataFilteredQueue.mapNotNull(metadataPlayableSongs::get),selected)
    }
    fun playMetadataCollection(shuffle: Boolean) {
        val action = onMetadataLibraryPlay
        if (action != null && metadataTracks.isNotEmpty()) action(metadataTracks, null, shuffle)
        else if (metadataHeaderQueue.isNotEmpty()) {
            if (shuffle) onShuffle(metadataHeaderQueue) else onSongClick(metadataHeaderQueue,0)
        }
    }
    // What a tap plays: the filtered set of tracks currently standing in the
    // list. When no filter is active, matches contains the full running order
    // and plays the complete release/playlist from the tapped position.
    val queue = remember(matches) { matches.map { it.value } }
    // headerLines/playtime are @Composable. Resolve album credit before
    // entering LazyListScope; that builder is not a composition context.
    // Keep one credit source for both canonical and Song-backed rows.
    val albumRowCredit = if (page.type == BrowseType.ALBUM) {
        val sourceCount = when {
            songs.isNotEmpty() -> songs.size
            canonicalTracks.isNotEmpty() -> canonicalTracks.size
            else -> metadataTracks.size
        }
        val sourceDuration = if (songs.isNotEmpty()) songs.playtime() else null
        page.headerLines(sourceCount, sourceDuration).first
    } else null
    val suggested = remember(page.suggestedSongs, query) {
        page.suggestedSongs.matching(query).map { it.value }
    }

    // A device folder's tab and Downloads selection. The selection answers
    // Back before the search does: it is registered after it, so it is asked
    // first while it is on.
    val folderState = folder?.state
    val folderGroups = if (folder != null && folderState != null) {
        rememberLocalFolderGroups(page.browseId, folder, folderState.tab, rawSongs, query)
    } else {
        emptyList()
    }
    // Folder category pages describe the category, not the 570 underlying tracks.
    val folderCategoryMeta = if (folder != null && page.browseId == "local:all") {
        when (folderState?.tab) {
            LocalFolderTab.ARTISTS -> "${folderGroups.size} artistas"
            LocalFolderTab.ALBUMS -> "${folderGroups.size} álbuns"
            else -> null
        }
    } else null
    BackHandler(enabled = folderState?.selecting == true) { folderState?.clear() }

    // What marks a row as already downloaded, tinted from the sleeve like the
    // rest of the page. Null on any page that is itself a reading of this
    // device — the Downloads folder, one downloaded playlist — where every row
    // qualifies and the badge would be decoration rather than information.
    val downloadedTint = palette.accent.takeUnless { page.browseId.startsWith("local:") }

    // Animated cover art on the header, the same feature the player has.
    // Albums only: a playlist's artwork is a collage and an artist page's is a
    // photograph, and neither is something a label publishes a canvas for.
    val saveVisualStills by AppSettings.saveVisualStillImages.collectAsStateWithLifecycle()
    var offlineAlbumPoster by remember(page.browseId) {
        mutableStateOf(VisualStillMedia.cached(
            VisualSurface.ALBUM, page.browseId,
        )?.toURI()?.toString())
    }
    LaunchedEffect(page.browseId, page.thumbnailUrl, saveVisualStills) {
        if (isArtist || page.type != BrowseType.ALBUM || !saveVisualStills) {
            return@LaunchedEffect
        }
        val url = page.thumbnailUrl?.takeIf(::isSafeVisualMediaUrl) ?: return@LaunchedEffect
        VisualStillMedia.save(VisualSurface.ALBUM, page.browseId,
            url.artworkAt(900) ?: url,
        )?.let { offlineAlbumPoster = it.toURI().toString() }
    }
    val animatedCanvasPreference by AppSettings.animatedCanvas.collectAsStateWithLifecycle()
    val visualMode by AppSettings.visualRetentionMode.collectAsStateWithLifecycle()
    val canvasEnabled = animatedCanvasPreference &&
        visualMode != VisualRetentionMode.STILL_ONLY
    val prioritizeSpotifyCanvas by AppSettings.prioritizeSpotifyCanvas.collectAsStateWithLifecycle()
    // The credit line the header shows is the artist as far as the catalogue
    // services are concerned. A browse card's subtitle sometimes omits it, in
    // which case the tracks themselves know who it is.
    val credit = page.headerLines(songs.size).first.ifBlank { songs.firstOrNull()?.artist.orEmpty() }
    var canvas by remember(page.browseId) { mutableStateOf<CanvasArtwork?>(null) }
    LaunchedEffect(page.browseId, page.title, credit, canvasEnabled, prioritizeSpotifyCanvas, releaseMotionOverride) {
        // An artist's clip is set below, by the lookup that finds it.
        if (isArtist) return@LaunchedEffect
        if (!canvasEnabled) {
            canvas = null
            return@LaunchedEffect
        }
        if (page.browseId.startsWith("apple_music_web:")) {
            canvas = releaseMotionOverride.takeIf {
                page.type == BrowseType.ALBUM || page.type == BrowseType.PLAYLIST
            }
            return@LaunchedEffect
        }
        if (page.type != BrowseType.ALBUM) {
            canvas = null
            return@LaunchedEffect
        }
        // As on the player: the credit fills in once the tracks load, so this
        // can run twice. Keep a clip that is already playing if the second
        // pass comes back empty.
        canvas = CanvasRepository.canvasForAlbum(page.title, credit) ?: canvas
    }
    // An artist's clip comes with the same Apple lookup as its photograph.
    val artistVideo = appleArt?.videoUrl
    LaunchedEffect(artistVideo, canvasEnabled) {
        if (isArtist) canvas = artistVideo?.takeIf { canvasEnabled }?.let { CanvasArtwork(url = it, surface = com.music.aria.data.canvas.CanvasSurface.ARTIST) }
    }

    // Opening the search carries the page up to it, so the field lands just
    // clear of the frosted bar with the tracks under it rather than at the foot
    // of a screen still filled with artwork. Done as an effect rather than in
    // the tap, so the row it scrolls to is already in the list by the time it
    // runs.
    val searchStop = with(LocalDensity.current) { nativeCollectionTopChromeInset().roundToPx() }
    LaunchedEffect(searching) {
        if (searching) {
            focusSearch = true
            listState.animateScrollToItem(SEARCH_ITEM_INDEX, -searchStop)
        } else {
            query = ""
        }
    }

    val reduceDetailMotion by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    AnimatedContent(
        targetState = activeShelf,
        transitionSpec = { artistShelfContentTransform(reduceDetailMotion) },
        label = "artist_shelf_transition",
        modifier = modifier.fillMaxSize(),
    ) { targetShelf ->
        // AnimatedContent can compose the retired slot even with a zero-ms
        // exit. Never draw it using the currently selected shelf or palette.
        if (targetShelf != activeShelf) {
            // Retired composition: deliberately no visible content.
        } else if (targetShelf == null) {
            // An artist's photograph dissolves into [ArtworkPalette.wash]; a
            // release's sleeve sits framed on one flat colour with nothing to
            // dissolve, so it takes the same [ArtworkPalette.background] the
            // bars at either end of the screen are already fading into.
            val pageColor = if (isArtist) palette.wash else palette.background
            BoxWithConstraints(Modifier.fillMaxSize().background(pageColor)) {
                // Measured rather than read off the window. The player runs
                // full-screen at every window size, so this page's own width in
                // landscape is the *whole* window. Straight off that width, the ratio hands back
                // a picture taller than the window itself — the artwork and track list
                // end up scrolled out of sight beneath what reads as a blank page.
                // Capping against the window's own height is what keeps the ratio's
                // math honest once the width it's fed is no longer guaranteed to be
                // the narrow one it was written for.
                val artHeight = nativeArtistHeroHeight(
                    hasStill = !artistHeroOverride.isNullOrBlank() ||
                        !appleArt?.heroUrl.isNullOrBlank() ||
                        !page.thumbnailUrl.isNullOrBlank(),
                    hasCanvas = canvas != null,
                    expandedHeight = (maxWidth / ARTIST_PHOTO_RATIO)
                        .coerceAtMost(maxHeight * 0.6f),
                )
                val sleeveSize = if (nativeReleaseUsesAlbumGeometry(page.browseId, page.type))
                    nativeReleaseSleeveSize(maxWidth, maxHeight)
                else (maxWidth * SLEEVE_FRACTION)
                    .coerceAtMost(maxHeight * SLEEVE_MAX_HEIGHT)
                // A folder's grid view: the same column count the Library's
                // "Show all" grids reach at this width.
                val gridColumns = libraryGrid(maxWidth - PAGE_GUTTER * 2).columns

                // The artist photo is drawn behind the list rather than in it, so
                // both need to agree on its height without being able to ask each
                // other — see [artHeight]. A release has no such layer: its sleeve
                // is an ordinary item at the top of the list.
                // One native list of detail sections, independent from where
                // the artist or release metadata came from.
                val detailListItems: LazyListScope.() -> Unit = {
            item(key = "header") {
                Column {
                    if (isArtist) {
                        ArtistHeader(artistName = page.title, palette = palette, artHeight = artHeight, appleArt = appleArt, signature = signature)
                    } else if (folder != null && page.browseId == "local:downloads") {
                        // Downloads is a Library collection, not a release with a made-up sleeve.
                        NativeUnifiedLibraryCategoryHeader(
                            title=page.title,
                            context=com.music.aria.data.listening.CanonicalSmartFilterContext.SONGS,
                            query=query,onQueryChange={query=it},searching=searching,
                            palette=palette,hasPlayableTracks=songs.isNotEmpty(),
                            onPlayAll={shuffle->
                                if(songs.isNotEmpty()) {
                                    if(shuffle) onShuffle(songs) else onSongClick(songs,0)
                                }
                            },
                        )
                    } else {
                        ReleaseHeader(
                            page = page,
                            palette = palette,
                            sleeveSize = sleeveSize,
                            canvas = canvas.takeIf { detailMotionVisible },
                            offlinePoster = offlineAlbumPoster,
                            songs = songs,
                            canonicalTracks = canonicalTracks,
                            metadataTracks = metadataTracks,
                            canPlayMetadata = canPlaySourceMetadata ||
                                (canonicalTracks.isNotEmpty() && onCanonicalCollectionPlay != null),
                            sourceAlbumArtistBrowseId = sourceAlbumArtistBrowseId,
                            sourceAlbumArtistDisplayName = sourceAlbumArtistDisplayName,
                            sourceAlbumMetadata = sourceAlbumMetadata,
                            onPlay = {
                                if (songs.isNotEmpty()) onSongClick(songs, 0)
                                else if (canPlaySourceMetadata) playMetadataCollection(false)
                                else if (canonicalTracks.isNotEmpty() && onCanonicalCollectionPlay != null)
                                    onCanonicalCollectionPlay(canonicalTracks, null, false)
                                else canonicalTracks.firstOrNull { it.hasCatalogedAsset }
                                    ?.let { onCanonicalTrackPlay?.invoke(it) }
                            },
                            onShuffle = { if (songs.isNotEmpty()) onShuffle(songs)
                                else if (canPlaySourceMetadata) playMetadataCollection(true)
                                else if (canonicalTracks.isNotEmpty() && onCanonicalCollectionPlay != null)
                                    onCanonicalCollectionPlay(canonicalTracks, null, true) },
                            // A folder's credit says where its tracks live, not who made them.
                            onArtistClick = onArtistClick.takeIf { folder == null },
                            onToggleLibrary = onToggleLibrary,
                            rating = catalogRating,
                            onRate = if (catalogRatingTarget != null && !isArtist)
                                ({ editingCatalogRating = true }) else null,
                            isCatalogPinned = catalogPins.any { it.browseId == page.browseId },
                            onToggleCatalogPin = if (canPinCatalogRelease || canPinAmsPlaylist)
                                ({ catalogPinRepo.toggle(catalogPin); Unit }) else null,
                            metaOverride = folderCategoryMeta,
                            releaseHeroOverride = releaseHeroOverride,
                            sourceArtworkStoreUrl = sourceArtworkStoreUrl,
                            resolvedCatalogArtwork = resolvedCatalogArtwork,
                        )
                    }
                    DiscogsSourceAttribution(
                        page.browseId,
                        modifier = Modifier.padding(horizontal = PAGE_GUTTER),
                        color = palette.onBackgroundVariant,
                    )
                }
            }

            if ((searching || (folder != null && page.browseId == "local:all")) &&
                !(folder != null && page.browseId == "local:downloads")) {
                item(key = "search") {
                    DetailSearchField(
                        query = query,
                        onQueryChange = { query = it },
                        onClose = if (folder != null && page.browseId == "local:all") {
                            { query = "" }
                        } else closeSearch,
                        autoFocus = focusSearch,
                        onFocused = { focusSearch = false },
                        palette = palette,
                        onSubmit = onArtistReleaseSearch?.let { search ->
                            { query.trim().takeIf { it.length >= 2 }?.let(search) }
                        },
                    )
                }
            }

            val description = page.description

            if (isArtist && (songs.isNotEmpty() || publicTopRows.isNotEmpty() ||
                appleArtistTracks.isNotEmpty() || scopedCanonicalArtistTracks.isNotEmpty() ||
                metadataTracks.isNotEmpty() || page.sections.isNotEmpty() ||
                catalogRatingTarget?.entityType == "ARTIST")) {
                item(key = "actions") {
                    // The native artist action row does not disappear merely
                    // because MusicBrainz has rankings but no MediaAsset.
                    ActionRow(
                        onPlay = { if (songs.isNotEmpty()) onSongClick(songs, 0)
                            else if (canPlaySourceMetadata) playMetadataCollection(false) },
                        onShuffle = { if (songs.isNotEmpty()) onShuffle(songs)
                            else if (canPlaySourceMetadata) playMetadataCollection(true) },
                        canPlay = songs.isNotEmpty() || canPlaySourceMetadata,
                        canShuffle = songs.isNotEmpty() || canPlaySourceMetadata,
                        isSubscribed = if (catalogRatingTarget?.entityType == "ARTIST") null else
                            page.subscription?.takeIf { onToggleSubscription != null }?.subscribed,
                        onToggleSubscription = onToggleSubscription,
                        onRateArtist = if (catalogRatingTarget?.entityType == "ARTIST")
                            ({ editingCatalogRating = true }) else null,
                        onRateArtistAnchorChange = { artistRatingAnchor = it },
                        artistRated = catalogRating != null,
                        artistRating = catalogRating,
                        bottomSpace = 22.dp,
                        playColor = appleArt?.keyColor?.let { Color(it) },
                    )
                }
            }

            // The first release on the shelves below, pulled out as a card of its own.
            val topRelease = if (isLocalArtist) localArtistRecent
                // Verified Apple/MusicBrainz relation supplements the Apple
                // storefront page; it must never hide Apple's own top album.
                else if (isArtist && (page.browseId.startsWith("itunes:") ||
                    page.browseId.startsWith("apple_music_web:")))
                    sourceFeaturedRelease
                else if (isArtist && publicArtistMbid == null) page.sections.topRelease()
                else null
            if (isArtist && publicArtistMbid != null && canonicalFeaturedRelease != null &&
                onCanonicalFeaturedReleaseOpen != null
            ) {
                item(key = "canonical-public-artist-recent-release") {
                    NativeArtistPublicFeaturedRelease(
                        release = canonicalFeaturedRelease,
                        palette = palette,
                        onOpen = onCanonicalFeaturedReleaseOpen,
                        onLongPress = onCanonicalArtistEntityHold,
                    )
                }
            }
            if (topRelease != null) {
                item(key = "top-release") {
                    TopReleaseCard(
                        item = topRelease,
                        palette = palette,
                        onClick = { onSectionItemClick(topRelease) },
                        onLongPress = onSectionItemLongPress?.let { { it(topRelease) } },
                        saved = topRelease.browseId?.let { releaseLibrary[it]?.saved },
                        applePromotion = appleGroupCardBadgeFor(
                            topRelease.browseId, topRelease.thumbnailUrl,
                            appleGroupCardPromotions,
                        ),
                        onToggleSaved = onToggleReleaseLibrary?.let { toggle ->
                            topRelease.browseId?.let { id -> { toggle(id) } }
                        },
                    )
                }
            }

            // YouTube's own editorial blurb — an album or an artist only, per
            // [DetailPage.description]. A playlist never carries one, and the
            // section is skipped for it even on the rare response that does.
            //
            // On an artist page it closes the page, after the shelves, rather
            // than sitting between the action row and the songs.
            // The artist's counts close it, under the text, so a page whose blurb is
            // empty still gets the section for them.
            val hasStats = isArtist &&
                (page.subscriberCountText != null || page.monthlyListenerCount != null)
            // The header holds Apple's logo here, so the ink goes at the foot of the page instead.
            val aboutSignature = if (isArtist && appleArt?.logoUrl != null) signature else null
            val showAbout = (!description.isNullOrBlank() &&
                (page.type == BrowseType.ALBUM || isArtist)) || hasStats || aboutSignature != null
            fun LazyListScope.aboutItem() {
                if (!showAbout) return
                item(key = "about") {
                    // Clear of the last shelf above it.
                    Box(Modifier.padding(top = if (isArtist) 28.dp else 0.dp)) {
                    AboutSection(
                        title = stringResource(
                            if (isArtist) R.string.about_artist else R.string.about_album,
                        ),
                        text = description?.takeIf { it.isNotBlank() },
                        palette = palette,
                        horizontalPadding = if (isArtist) ARTIST_CONTENT_GUTTER else ABOUT_GUTTER,
                        stats = if (hasStats) {
                            {
                                ArtistStatsRow(
                                    subscriberCountText = page.subscriberCountText,
                                    monthlyListenerCount = page.monthlyListenerCount,
                                    palette = palette,
                                )
                            }
                        } else {
                            null
                        },
                        footer = aboutSignature?.let { sig ->
                            {
                                AboutSignature(
                                    signature = sig,
                                    name = page.title,
                                    palette = palette,
                                    horizontalPadding = ARTIST_CONTENT_GUTTER,
                                )
                            }
                        },
                    )
                    }
                }
            }
            if (!isArtist) aboutItem()
            if (isArtist && artistTrackOrigin == NativeArtistTrackOrigin.APPLE_METADATA) {
                item(key = "apple-artist-tracks") {
                    AppleArtistMetadataTracksSection(
                        tracks = appleArtistTracks,
                        palette = palette,
                        onTrackClick = onAppleArtistTrackPlay,
                        onTrackHold = onMetadataTrackHold?.let { hold -> { track ->
                            hold(appleArtistNativeMetadataTrack(track))
                        } },
                    )
                }
            }

            if (isArtist && artistTrackOrigin == NativeArtistTrackOrigin.SOURCE_METADATA) {
                item(key = "source-artist-tracks") {
                    NativeArtistSourceMetadataTracksSection(metadataTracks, query, palette,
                        ranked = sourceArtistTracksRanked, onTrackHold = onMetadataTrackHold,
                        routeKey=page.browseId,onLoadMore=onArtistSourceTracksLoadMore,
                        onTrackClick = if (metadataPlayableSongs.isEmpty() && onMetadataLibraryPlay == null) onMetadataTrackOpenAlbum else ({ track ->
                            val index = metadataTracks.indexOf(track)
                            if (index in metadataPlayableSongs || onMetadataLibraryPlay != null) playMetadataRow(index)
                            else onMetadataTrackOpenAlbum?.invoke(track)
                            Unit
                        }))
                }
            }

            // An already verified catalog shelf is not hidden while an
            // unrelated legacy Song feed is loading or failed. Both online
            // and Library artists use the native track shelf geometry.
            if (isArtist && artistTrackOrigin == NativeArtistTrackOrigin.VERIFIED_CATALOG &&
                publicArtistMbid != null && onCanonicalPublicTopOpen != null
            ) {
                item(key = "canonical-artist-public-top") {
                    NativeArtistPublicTopSection(
                        artistMbid = publicArtistMbid,
                        rows = publicTopRows,
                        palette = palette,
                        sampled = canonicalPublicTopSampled,
                        onRecordingOpen = onCanonicalPublicTopOpen,
                        onRecordingHold = onCanonicalTrackHold,
                    )
                }
            } else if (isArtist && artistTrackOrigin == NativeArtistTrackOrigin.SCOPED_CATALOG &&
                publicArtistMbid != null
            ) {
                item(key = "canonical-artist-recordings") {
                    NativeArtistPublicTopSection(
                        artistMbid = publicArtistMbid,
                        rows = scopedCanonicalArtistTracks,
                        palette = palette,
                        title = "Faixas",
                        onRecordingOpen = onCanonicalTrackPlay,
                        onRecordingHold = onCanonicalTrackHold,
                    )
                }
            } else if (isArtist && (artistTrackOrigin == NativeArtistTrackOrigin.APPLE_METADATA ||
                artistTrackOrigin == NativeArtistTrackOrigin.SOURCE_METADATA)) {
                // The source track shelf was painted above; never draw a
                // second MusicBrainz or Song rail by enrichment fallback.
            } else when (val state = page.songs) {
                is UiState.Loading -> detailSkeleton(
                    isArtist = isArtist,
                    showActions = isArtist || !(
                        songs.isNotEmpty() || canonicalTracks.isNotEmpty() ||
                            canPinCatalogRelease || (catalogRatingTarget != null && !isArtist)
                    ),
                )
                is UiState.Error -> item { MessageState(state.message) }
                is UiState.Success -> if (folder != null && folderState != null) {
                    localFolderItems(
                        folder = folder,
                        state = folderState,
                        songs = queue,
                        groups = folderGroups,
                        query = query,
                        columns = gridColumns,
                        hideTabPicker = page.browseId == "local:all",
                        palette = palette,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                        onSongClick = onSongClick,
                        onSongLongPress = onSongLongPress,
                        onSongSwipe = onSongSwipe,
                    )
                } else if (!isArtist && canonicalTracks.isNotEmpty()) {
                    if (onPlaylistStation != null && page.type == BrowseType.PLAYLIST) {
                        item(key = "aria:playlist-station") {
                            androidx.compose.material3.TextButton(
                                onClick = onPlaylistStation,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(playlistStationDecade?.let { "Iniciar estação dos anos $it" } ?: "Iniciar estação da playlist", color = palette.onBackground) }
                        }
                    }
                    val albumCreditForRows = albumRowCredit.orEmpty()
                    // Keep the original release-page typography and numbered
                    // tracklist. A metadata-only row is simply non-playable;
                    // no synthetic video IDs or technical warning labels.
                    itemsIndexed(
                        items = canonicalVisibleTrackIndices,
                        key = { _, original -> "canonical:track:$original" },
                    ) { index, originalIndex ->
                        val row = canonicalTracks[originalIndex]
                        val canPlay = isVerifiedCatalogRecordingId(row.musicBrainzId) &&
                            onCanonicalTrackPlay != null
                        val hasMetadataActions = isVerifiedCatalogRecordingId(row.musicBrainzId)
                        NativeDetailTrackRowLayout(
                            onClick = if (canPlay) ({
                                if (page.type == BrowseType.ALBUM && onCanonicalCollectionPlay != null)
                                    onCanonicalCollectionPlay(canonicalTracks, originalIndex, false)
                                else onCanonicalTrackPlay?.invoke(row)
                            }) else null,
                            onLongPress = if (hasMetadataActions)
                                onCanonicalTrackHold?.let { hold -> { hold(row) } } else null,
                            onMore = null,
                            showHeldMenuButton = true,
                            textGap = PAGE_GUTTER,
                            leading = {
                                NativeDetailTrackNumber(
                                    number = originalIndex + 1,
                                    color = palette.onBackgroundVariant,
                                )
                            },
                            title = {
                                Text(
                                    text = row.title.replace(Regex("^\\d+\\.\\d+\\s+"), ""),
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                                    color = palette.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            subtitle = {
                                row.subtitle?.takeIf { it.isNotBlank() }?.let { artist ->
                                    if (page.type == BrowseType.ALBUM)
                                        nativeAlbumTrackSecondaryLine(artist, albumCreditForRows)
                                    else artist
                                }?.let { artist ->
                                    Text(
                                        text = artist,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.onBackgroundVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                            rating = {},
                            showRatingSlot = false,
                            actions = {},

                        )
                        if (index < canonicalVisibleTrackIndices.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = NUMBERED_ROW_DIVIDER_INSET),
                                thickness = 0.5.dp,
                                color = palette.divider,
                            )
                        }
                    }
                } else if (!isArtist && metadataTracks.isNotEmpty()) {
                    // iTunes and Discogs have a real source tracklist without a
                    // RecordingId or playable asset. This is the SAME native
                    // numbered album list used for MusicBrainz, not another
                    // screen, Song queue, or pretend playback affordance.
                    if (metadataVisibleTrackIndices.isEmpty()) {
                        item(key = "metadata:track:no-matches") {
                            MessageState(stringResource(R.string.nothing_matches, query))
                        }
                    }
                    itemsIndexed(
                        items = metadataVisibleTrackIndices,
                        key = { _, original ->
                            "metadata:track:${metadataTracks[original].key}:$original"
                        },
                    ) { visibleIndex, originalIndex ->
                        val track = metadataTracks[originalIndex]
                        val trackRating = com.music.aria.ui.components.LocalCanonicalRatingDisplay.current
                            .byRecordingId[track.key.takeIf { it.startsWith("apple_music_web:") }]
                        val playlist = page.type == BrowseType.PLAYLIST
                        val subtitle = if (playlist) track.credit?.takeIf { it.isNotBlank() }
                            else nativeMetadataAlbumTrackSubtitle(track, albumRowCredit.orEmpty())
                        NativeDetailTrackRowLayout(
                            onClick = if (originalIndex in metadataPlayableSongs || onMetadataLibraryPlay != null) ({ playMetadataRow(originalIndex) })
                                else if (playlist) onMetadataTrackOpenAlbum?.let { open -> { open(track) } } else null,
                            onLongPress = if (track.sourceStoreUrl != null ||
                                onMetadataLibraryPlay != null ||
                                (playlist && onMetadataTrackOpenAlbum != null))
                                onMetadataTrackHold?.let { hold -> { hold(track) } } else null,
                            onMore = null,
                            showHeldMenuButton = true,
                            modifier = if (playlist) Modifier.heightIn(min = 68.dp) else Modifier,
                            textGap = if (playlist) 14.dp else PAGE_GUTTER,
                            leading = {
                                if (playlist) NativeDetailTrackArtwork(showPlayingBars=isPlaying &&
                                    currentSong?.videoId == metadataPlayableSongs[originalIndex]?.videoId &&
                                    metadataPlayableSongs.containsKey(originalIndex)) {
                                    Box(Modifier.fillMaxSize().clip(publicPlaylistTrackCoverShape())) {
                                        CoverPlaceholder(page.placeholderIcon(), modifier=Modifier.matchParentSize())
                                        AsyncImage(model=track.artworkUri.artworkAt(ROW_ART_PX),
                                            contentDescription=null,contentScale=ContentScale.Crop,
                                            modifier=Modifier.matchParentSize())
                                    }
                                } else NativeMetadataAlbumTrackPosition(track, originalIndex, palette)
                            },
                            title = {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                                    color = palette.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            subtitle = {
                                if (subtitle != null) {
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.onBackgroundVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                            rating = { CanonicalRatingStars(trackRating, color = palette.onBackground) },
                            showRatingSlot = trackRating != null,
                            actions = {},
                        )
                        if (visibleIndex < metadataVisibleTrackIndices.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = if (playlist) ROW_DIVIDER_INSET else NUMBERED_ROW_DIVIDER_INSET),
                                thickness = 0.5.dp,
                                color = palette.divider,
                            )
                        }
                    }
                } else if (isArtist && (
                    NativeArtistSection.TRACKS in artistVisibleSections ||
                        NativeArtistSection.TOP_TRACKS in artistVisibleSections
                )) {
                    // Exactly one track shelf. An online page can claim "Mais
                    // tocadas" only with ranking evidence; Library always shows
                    // "Faixas", never a fabricated popularity chart.
                    item {
                        val top = state.data.take(MAX_ARTIST_SONGS)
                        val isCurrentRow = playingRowMatcher(top, currentSong)
                        NativeArtistTracksShelf(
                            title = if (NativeArtistSection.TOP_TRACKS in artistVisibleSections)
                                stringResource(R.string.top_songs) else "Faixas",
                            tracks = top,
                            palette = palette,
                            horizontalPadding = ARTIST_CONTENT_GUTTER,
                        ) { song ->
                            CompactSongRow(
                                song = song,
                                palette = palette,
                                onClick = { onSongClick(top, top.indexOf(song)) },
                                onLongPress = { onSongLongPress(song) },
                                downloadedTint = downloadedTint,
                                isCurrent = isCurrentRow(song),
                                isPlaying = isCurrentRow(song) && isPlaying,
                            )
                        }
                    }
                } else {
                    // Every row on an album carries the same sleeve, which is
                    // already the largest thing on the page — Apple Music
                    // numbers those rows instead, and so does this.
                    val numbered = page.type == BrowseType.ALBUM
                    val albumCreditForRows = if (numbered) albumRowCredit else null
                    val isCurrentRow = playingRowMatcher(matches.map { it.value }, currentSong)
                    if (matches.isEmpty() && state.data.isNotEmpty()) {
                        item(key = "no-matches") {
                            MessageState(stringResource(R.string.nothing_matches, query))
                        }
                    }
                    itemsIndexed(
                        items = matches,
                        key = { _, entry -> "${entry.index}_${entry.value.videoId}" },
                    ) { position, entry ->
                        val song = entry.value
                        val isCurrent = isCurrentRow(song)
                        SongRow(
                            song = if (numbered) {
                                song
                            } else {
                                song.copy(thumbnailUrl = song.thumbnailUrl ?: page.thumbnailUrl)
                            },
                            onClick = {
                                onSongClick(queue, position)
                            },
                            onLongPress = { onSongLongPress(song) },
                            showMoreButton = true,
                                showDetailMenu = true,
                            onSwipeToQueue = { onSongSwipe(song) },
                            rowBackground = Color.Transparent,
                            // The track's place on the release, not its place in
                            // what the filter — or a sort — left standing.
                            trackNumber = originalTrackNumbers[song.videoId].takeIf { numbered },
                            albumCredit = albumCreditForRows,
                            subtitleColor = palette.onBackgroundVariant,
                            downloadedTint = downloadedTint,
                            isCurrent = isCurrent,
                            isPlaying = isCurrent && isPlaying,
                            activeTint = palette.accent,
                            searchPlayingStyle = true,
                        )
                        if (position < matches.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(
                                    start = if (numbered) NUMBERED_ROW_DIVIDER_INSET else ROW_DIVIDER_INSET,
                                ),
                                thickness = 0.5.dp,
                                color = palette.divider,
                            )
                        }
                    }
                }
            }

            if (page.type == BrowseType.ALBUM) {
                item(key = "album-metadata-footer") {
                    val year = page.subtitle.split("•", "·")
                        .map(String::trim).firstOrNull {
                            it.length == 4 && it.all(Char::isDigit)
                        }
                    val total = if (songs.isNotEmpty() && songs.all {
                        it.durationMillis() > 0L
                    }) songs.sumOf { it.durationMillis() }
                    else if (canonicalTracks.isNotEmpty() && canonicalTracks.all {
                        (it.durationMs ?: 0L) > 0L
                    }) canonicalTracks.sumOf { it.durationMs ?: 0L }
                    else null
                    val minutes = total?.let { ((it + 30_000L) / 60_000L).coerceAtLeast(1L) }
                    val count = when {
                        songs.isNotEmpty() -> songs.size
                        metadataTracks.isNotEmpty() -> metadataTracks.size
                        else -> canonicalTracks.size
                    }
                    val summary = count.takeIf { it > 0 }?.let {
                        "$it ${if (it == 1) "música" else "músicas"}" +
                            (minutes?.let { min ->
                                ", $min ${if (min == 1L) "minuto" else "minutos"}"
                            } ?: "")
                    }
                    NativeAlbumMetadataFooter(
                        metadata = sourceAlbumMetadata ?: CanonicalAlbumFooterMetadata(year, summary),
                        palette = palette,
                    )
                }
            }

            if (page.type == BrowseType.PLAYLIST && page.browseId.startsWith("apple_music_web:") &&
                metadataTracks.isNotEmpty() && query.isBlank()) {
                item(key="ams-playlist-member-summary") {
                    NativePlaylistDetailFooter(
                        publicPlaylistLoadedSummary(metadataTracks.size, sourceDeclaredTrackCount),
                        palette,
                    )
                }
            }

            // Tracks YouTube offers to round the playlist out, never folded
            // into the list above — see [DetailPage.suggestedSongs].
            if (suggested.isNotEmpty()) {
                item(key = "suggested-heading") {
                    SectionHeading(stringResource(R.string.suggested), palette)
                }
                val isSuggestedCurrent = playingRowMatcher(suggested, currentSong)
                itemsIndexed(
                    suggested,
                    key = { _, song -> "suggested-${song.videoId}" },
                ) { index, song ->
                    SuggestedSongRow(
                        song = song,
                        palette = palette,
                        onClick = { onSongClick(suggested, index) },
                        onLongPress = { onSongLongPress(song) },
                        onAdd = { onAddSuggested(song) },
                        downloadedTint = downloadedTint,
                        isCurrent = isSuggestedCurrent(song),
                        isPlaying = isSuggestedCurrent(song) && isPlaying,
                    )
                    if (index < suggested.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = ROW_DIVIDER_INSET),
                            thickness = 0.5.dp,
                            color = palette.divider,
                        )
                    }
                }
            }

            // Albums / Singles & EPs carousels (artist pages).
            val visibleReleaseSections = if (isArtist && searching && query.isNotBlank()) {
                page.sections.mapNotNull { section ->
                    section.copy(items = section.items.filter { item ->
                        item.title.contains(query.trim(), ignoreCase = true)
                    }).takeIf { it.items.isNotEmpty() }
                }
            } else page.sections
            items(visibleReleaseSections) { shelf ->
                val canShowAll = shelf.items.size > ARTIST_ROW_MAX_ITEMS || artistShelfCanContinue(shelf)
                val displayItems = remember(shelf.items) {
                    if (canShowAll) shelf.items.take(ARTIST_ROW_MAX_ITEMS) else shelf.items
                }
                NativeArtistReleaseShelf(
                    title = shelf.title,
                    releases = displayItems,
                    palette = palette,
                    horizontalPadding = ARTIST_CONTENT_GUTTER,
                    topPadding = NATIVE_ARTIST_RELEASE_TOP_SPACING,
                    itemSpacing = NATIVE_ARTIST_RELEASE_ITEM_SPACING,
                    onShowAll = if (canShowAll) { { onActiveShelfChange(shelf) } } else null,
                ) { item ->
                        SectionCard(
                            item = item,
                            palette = palette,
                            onClick = { onSectionItemClick(item) },
                            onLongPress = onSectionItemLongPress?.let { { it(item) } },
                            applePromotion = appleGroupCardBadgeFor(
                                item.browseId, item.thumbnailUrl, appleGroupCardPromotions,
                            ),
                        )
                }
            }
            if (isArtist && publicArtistMbid != null &&
                onCanonicalFeaturedReleaseOpen != null
            ) {
                item(key = "artist-included-in") {
                    NativeArtistIncludedInShelf(
                        artistMbid = publicArtistMbid,
                        title = if (page.browseId.startsWith("itunes:"))
                            "Com participação em" else "Incluído em",
                        palette = palette,
                        onOpen = onCanonicalFeaturedReleaseOpen,
                        onLongPress = onCanonicalArtistEntityHold,
                    )
                }
                if (publicTopRows.isNotEmpty() && onCanonicalArtistPlaylistOpen != null) {
                    item(key = "artist-public-playlists") {
                        NativeArtistPublicPlaylistsShelf(
                            artistMbid = publicArtistMbid,
                            artistName = page.title,
                            verifiedRecordingMbids = publicTopRows
                                .map { it.musicBrainzId }.toSet(),
                            palette = palette,
                            onOpen = onCanonicalArtistPlaylistOpen,
                            onLongPress = onCanonicalArtistPlaylistHold,
                        )
                    }
                }
                item(key = "artist-similar") {
                    NativeArtistSimilarShelf(
                        artistMbid = publicArtistMbid,
                        palette = palette,
                        onOpen = onCanonicalFeaturedReleaseOpen,
                        onLongPress = onCanonicalArtistEntityHold,
                        onExpand=onActiveShelfChange,
                    )
                }
            }
            if (isArtist) aboutItem()
            footerContent(palette)
        }

                // An immersive hero reaches the window edge. Translating the
                // whole list on edge pulls exposes an empty strip above it.
                // Keep normal scrolling and nested horizontal shelves intact.
                val allowReleaseOverscroll = !amsReleaseUsesImmersiveLayout(releaseHeroOverride)
                if (isArtist) {
                    NativeArtistDetailFrame(
                        palette = palette,
                        artHeight = artHeight,
                        listState = listState,
                        contentPadding = PaddingValues(
                            bottom = contentPadding.calculateBottomPadding(),
                        ),
                        canvas = canvas.takeIf { detailMotionVisible }
                            .takeUnless { exactAmsArtist && !exactAmsArtAllowed },
                        // Preserve the legacy cover fallback at this adapter
                        // boundary; the shared native frame only sees artwork.
                        heroUrl = appleArt?.heroUrl ?: artistHeroOverride
                            ?: page.thumbnailUrl?.artworkAt(HEADER_ART_PX),
                        content = detailListItems,
                    )
                } else if (page.type == BrowseType.PLAYLIST) {
                    NativePlaylistDetailFrame(
                        palette = palette,
                        listState = listState,
                        bottomPadding = contentPadding.calculateBottomPadding(),
                        allowOverscroll = allowReleaseOverscroll,
                        content = detailListItems,
                    )
                } else {
                    // Metadata-only catalog albums and playable releases use
                    // the same native viewport as Library and Navidrome. Only
                    // identity-backed rows and actions differ by provider.
                    NativeAlbumDetailFrame(
                        palette = palette,
                        listState = listState,
                        allowOverscroll = allowReleaseOverscroll,
                        contentPadding = PaddingValues(
                            bottom = contentPadding.calculateBottomPadding(),
                        ),
                        content = detailListItems,
                    )
                }

                if (folder != null && folderState != null && folderState.selecting) {
                    LocalFolderSelectionBar(
                        folder = folder,
                        state = folderState,
                        songs = songs,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = topBarContentPadding(), start = PAGE_GUTTER, end = PAGE_GUTTER),
                    )
                }

    }
} else {
    val similar=targetShelf.moreBrowseId=="aria-similar:"+publicArtistMbid&&publicArtistMbid!=null
    fun similarRow(item:ShelfItem):CanonicalCatalogSearchRow?{
        val id=item.browseId?.removePrefix("catalog:ARTIST:")?:return null
        if(!item.browseId.orEmpty().startsWith("catalog:ARTIST:")||!Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$").matches(id))return null
        return CanonicalCatalogSearchRow(id,CanonicalSearchKind.ARTIST,item.title,"")
    }
    ArtistShelfGridPage(
        shelf = if(similar)targetShelf else nativeLiveArtistShelf(targetShelf,page.sections),
        palette = palette,
        onItemClick = if (similar) ({ item ->
            similarRow(item)?.let { onCanonicalFeaturedReleaseOpen?.invoke(it) }
            Unit
        }) else onSectionItemClick,
        onItemLongPress = if (similar) ({ item ->
            similarRow(item)?.let { onCanonicalArtistEntityHold?.invoke(it) }
            Unit
        }) else onSectionItemLongPress,
        contentPadding = contentPadding,
        appleGroupCardPromotions = appleGroupCardPromotions,
        onNearEnd = if(similar)null else onArtistReleaseLoadMore,
    )
}
}
}

/**
 * A public MusicBrainz album needs the real release-to-artist credit, not
 * matching display names. Never infer the artist of a release group from a
 * similarly named release, and never turn multiple credited leads into one.
 */
internal fun verifiedCatalogReleaseLeadArtistRoute(
    albumBrowseId: String,
    credits: List<com.music.aria.data.catalog.MusicBrainzReleaseArtistCreditEntity>,
): String? {
    if (!albumBrowseId.startsWith("catalog:RELEASE:")) return null
    val releaseId = albumBrowseId.removePrefix("catalog:RELEASE:")
    val uuid = Regex("^[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$")
    if (!uuid.matches(releaseId)) return null
    return credits.filter { it.releaseId.equals(releaseId, ignoreCase = true) &&
        it.position == 0 && uuid.matches(it.musicBrainzArtistId) }
        .distinctBy { it.musicBrainzArtistId.lowercase() }
        .singleOrNull()?.musicBrainzArtistId?.let { "catalog:ARTIST:$it" }
}

/** Source-bound credit navigation is not inferred from display names of public releases. */
internal fun detailAlbumArtistBrowseId(
    albumBrowseId: String,
    artistId: String?,
    artistName: String,
): String? = artistId?.takeIf(String::isNotBlank)
    ?: com.music.aria.data.LocalGroups.folderOf(albumBrowseId)
        ?.takeIf { artistName.isNotBlank() }
        ?.let { folder -> com.music.aria.data.LocalGroups.artistPageId(folder, artistName) }

/**
 * An album or playlist, laid out as Apple Music does: the sleeve framed in the
 * middle of the page, the title, credit and meta under it, then Shuffle, a
 * labelled Play pill and Add to Library across one row.
 *
 * One flat page colour behind all of it — the sleeve is a picture *on* the
 * page, not the page's top edge, so there is nothing to blend into and no
 * layer drawn behind the list. Search, sort and the overflow menu are the top
 * bar's, not this header's.
 */
@Composable
private fun ReleaseHeader(
    page: DetailPage,
    palette: ArtworkPalette,
    sleeveSize: Dp,
    canvas: CanvasArtwork?,
    offlinePoster: String?,
    songs: List<Song>,
    canonicalTracks: List<CanonicalCatalogSearchRow>,
    metadataTracks: List<NativeMetadataTrack> = emptyList(),
    canPlayMetadata: Boolean = false,
    sourceAlbumArtistBrowseId: String? = null,
    sourceAlbumArtistDisplayName: String? = null,
    sourceAlbumMetadata: CanonicalAlbumFooterMetadata? = null,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onArtistClick: ((String, String) -> Unit)?,
    onToggleLibrary: (() -> Unit)?,
    rating: Double? = null,
    onRate: (() -> Unit)? = null,
    isCatalogPinned: Boolean = false,
    onToggleCatalogPin: (() -> Unit)? = null,
    metaOverride: String? = null,
    releaseHeroOverride: String? = null,
    sourceArtworkStoreUrl: String? = null,
    resolvedCatalogArtwork: String? = null,
) {
    // Do not display a partial sum as if the album's total were complete.
    val allCanonicalDurationsKnown = canonicalTracks.isNotEmpty() &&
        canonicalTracks.all { (it.durationMs ?: 0L) > 0L }
    val canonicalMinutes = if (allCanonicalDurationsKnown) {
        canonicalTracks.sumOf { it.durationMs ?: 0L } / 60_000
    } else 0L
    val canonicalTime = when {
        canonicalMinutes <= 0L -> null
        canonicalMinutes < 60L -> stringResource(R.string.minutes_short, canonicalMinutes.toInt())
        else -> stringResource(
            R.string.hours_minutes_short,
            (canonicalMinutes / 60L).toInt(), (canonicalMinutes % 60L).toInt(),
        )
    }
    val (credit, originalMeta) = page.headerLines(
        when {
            songs.isNotEmpty() -> songs.size
            metadataTracks.isNotEmpty() -> metadataTracks.size
            else -> canonicalTracks.size
        },
        if (songs.isNotEmpty()) songs.playtime() else canonicalTime,
    )
    val amsPlaylist = page.type == BrowseType.PLAYLIST && page.browseId.startsWith("apple_music_web:")
    val meta = if (amsPlaylist) listOf("Playlist",credit).filter { it.isNotBlank() }.joinToString(" · ")
        else if (page.type == BrowseType.ALBUM) nativeAlbumHeaderCaption(sourceAlbumMetadata)
        else metaOverride ?: originalMeta
    // Every row on a release carries the same credit — see [pageCredit] — so
    // the first one speaks for the whole page, the same source the rows'
    // own long-press "Open artist" already reads from.
    val artist = songs.firstOrNull()

    // Source-owned local album groups have an equally source-owned artist
    // page even without a YouTube artistId. Do not turn arbitrary album
    // credits into public YouTube browse IDs or do a fuzzy name lookup.
    val albumArtistContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val albumArtistRoute by androidx.compose.runtime.produceState<String?>(
        initialValue = null, key1 = page.browseId,
    ) {
        if (!page.browseId.startsWith("catalog:RELEASE:")) return@produceState
        val releaseId = page.browseId.removePrefix("catalog:RELEASE:")
        value = try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val credits = com.music.aria.data.catalog.CanonicalCatalogDatabase
                    .get(albumArtistContext).catalogDao()
                    .musicBrainzReleaseArtistCredits(releaseId)
                verifiedCatalogReleaseLeadArtistRoute(page.browseId, credits)
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Exception) {
            null
        }
    }
    val creditArtistId = sourceAlbumArtistBrowseId ?: albumArtistRoute ?: artist?.let { song ->
        detailAlbumArtistBrowseId(page.browseId, song.artistId, song.artist)
    }
    val creditName = (if (sourceAlbumArtistBrowseId != null)
        sourceAlbumArtistDisplayName?.takeIf(String::isNotBlank) else null)
        ?: artist?.artist?.takeIf(String::isNotBlank) ?: credit
    val onCreditClick: (() -> Unit)? =
        if (creditArtistId != null && creditName.isNotBlank() && onArtistClick != null) {
            { onArtistClick(creditArtistId, creditName) }
        } else null

    // Use the same approved native release compositor as unified Library
    // albums, nested artist albums and normal/smart playlists. This adapter
    // retains legacy artwork, Canvas, user library actions and credit links;
    // no provider-specific detail DTO enters the visual composition.
    val immersive = amsReleaseUsesImmersiveLayout(releaseHeroOverride)
    var editorialFailed by remember(page.browseId, releaseHeroOverride) { mutableStateOf(false) }
    val editorialHero = releaseHeroOverride.takeUnless { editorialFailed }
    val displayArtwork = resolvedCatalogArtwork ?: page.thumbnailUrl
    val promotionalArtwork = page.thumbnailUrl.takeIf {
        resolvedCatalogArtwork == null && sourceArtworkStoreUrl != null && offlinePoster == null && canvas == null
    }
    var promotionLoaded by remember(page.browseId, promotionalArtwork, sourceArtworkStoreUrl) {
        mutableStateOf(false)
    }
    NativeReleaseHeaderLayout(
        title = page.title,
        immersiveArtwork = immersive,
        credit = if (amsPlaylist && !immersive) "" else credit,
        meta = if (amsPlaylist && immersive) "" else meta,
        inlineAlbumMetadata = page.type == BrowseType.ALBUM,
        palette = palette,
        sleeveSize = sleeveSize,
        rating = rating,
        onRate = onRate,
        onCreditClick = onCreditClick,
        artwork = {
            if (immersive) {
                // The image/decoder may load, fail or be recreated while scrolling.
                // Keep the same hero slot; show the exact release cover underneath.
                CoverPlaceholder(icon=page.placeholderIcon(),base=palette.elevated,
                    tint=palette.onBackgroundVariant,modifier=Modifier.matchParentSize())
                ResilientAppleCover(
                    model=(offlinePoster ?: page.thumbnailUrl).artworkAt(HEADER_ART_PX),
                    contentDescription=null,contentScale=ContentScale.Crop,
                    modifier=Modifier.matchParentSize())
                if (editorialHero != null) {
                    ResilientAppleCover(model = editorialHero, contentDescription = null,
                        contentScale = ContentScale.Crop,
                        onState = { if (it is AsyncImagePainter.State.Error) editorialFailed = true },
                        modifier = Modifier.matchParentSize())
                }
                canvas?.let { clip -> CanvasArtworkPlayer(canvas=clip,isPlaying=true,modifier=Modifier.matchParentSize()) }
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    0f to Color.Transparent, 0.60f to Color.Transparent, 1f to palette.background)))
            } else {
            var artFailed by remember(displayArtwork) { mutableStateOf(false) }
            if (displayArtwork == null || artFailed) {
                CoverPlaceholder(
                    icon = page.placeholderIcon(),
                    base = palette.elevated,
                    tint = palette.onBackgroundVariant,
                    modifier = Modifier.matchParentSize(),
                )
            }
            ResilientAppleCover(
                model = resolvedCatalogArtwork ?: promotionalArtwork ?: (offlinePoster ?: displayArtwork).artworkAt(HEADER_ART_PX),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onState = { state ->
                    artFailed = state is AsyncImagePainter.State.Error
                    promotionLoaded = state is AsyncImagePainter.State.Success &&
                        com.music.aria.ui.components.appleVerifiedAssetLoadMatches(
                            promotionalArtwork, state.result.request.data,
                        )
                },
                modifier = Modifier.matchParentSize(),
            )
            canvas?.let { clip ->
                CanvasArtworkPlayer(
                    canvas = clip,
                    isPlaying = true,
                    modifier = Modifier.matchParentSize(),
                )
            }
            }
        },
        actions = {
            // Cross-provider promotional artwork is paired with the exact
            // Apple product, without changing the native release controls.
            val promotionBadge = com.music.aria.data.catalog.metadata
                .appleApprovedBadgeForStoreUrl(sourceArtworkStoreUrl)
            if (promotionLoaded && promotionalArtwork != null &&
                sourceArtworkStoreUrl != null && promotionBadge != null
            ) {
                val uriHandler = LocalUriHandler.current
                Spacer(Modifier.height(8.dp))
                AsyncImage(
                    model = promotionBadge,
                    contentDescription = "Abrir no Apple Music",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.width(112.dp).height(32.dp)
                        .clickable { runCatching { uriHandler.openUri(sourceArtworkStoreUrl) } },
                )
            }
            if (amsPlaylist && onToggleCatalogPin != null) {
                NativePlaylistHeroActions(canPlay = songs.isNotEmpty() || canPlayMetadata,isPinned = isCatalogPinned,
                    onTogglePin = onToggleCatalogPin,onPlay = onPlay,onShuffle = onShuffle)
            } else if (page.type == BrowseType.ALBUM ||
                songs.isNotEmpty() || canonicalTracks.isNotEmpty() ||
                metadataTracks.isNotEmpty() ||
                onToggleCatalogPin != null || onRate != null) {
                val library = page.library?.takeIf { onToggleLibrary != null }
                val canPlay = songs.isNotEmpty() || canPlayMetadata ||
                    (canonicalTracks.any { it.hasCatalogedAsset } &&
                        page.browseId.startsWith("catalog:"))
                Spacer(Modifier.height(18.dp))
                NativeReleaseActionRow(
                    onPlay = onPlay,
                    onShuffle = onShuffle,
                    canPlay = canPlay,
                    // Playlists keep identical header controls across sources.
                    isLocal = page.type != BrowseType.PLAYLIST &&
                        page.browseId.startsWith("local:"),
                    compactForAlbum = nativeReleaseUsesAlbumGeometry(
                        page.browseId, page.type,
                    ),
                    pinTargetLabel = if (page.type == BrowseType.PLAYLIST)
                        "playlist" else "álbum",
                    canShuffle = songs.isNotEmpty() || canPlayMetadata,
                    isSaved = library?.saved,
                    onToggleLibrary = if (library == null) null else onToggleLibrary,
                    reservePinAction = onToggleCatalogPin != null,
                    isPinnedInLibrary = isCatalogPinned,
                    onTogglePin = onToggleCatalogPin,
                )
            }
        },
    )
}

/**
 * Shared release-page controls: a small Shuffle circle, dominant white Play
 * pill, and the contextual library circle. Kept here beside DetailScreen so
 * the canonical unified Album detail cannot drift into two Library action
 * pills or silently change the reference release visual hierarchy.
 */
/** Compatibility alias for pre-canonical detail callers. New pages use NativeDetailSearchField. */
@Composable
internal fun DetailSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    autoFocus: Boolean,
    onFocused: () -> Unit,
    palette: ArtworkPalette,
    placeholder: String? = null,
    horizontalInset: Dp = HEADER_GUTTER,
    onSubmit: (() -> Unit)? = null,
) = NativeDetailSearchField(
    query = query,
    onQueryChange = onQueryChange,
    onClose = onClose,
    autoFocus = autoFocus,
    onFocused = onFocused,
    palette = palette,
    placeholder = placeholder,
    horizontalInset = horizontalInset,
    onSubmit = onSubmit,
)

internal fun List<Song>.sortedForDetail(sort: SongSort): List<Song> = when (sort) {
    SongSort.DEFAULT -> this
    SongSort.TITLE_ASC -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    SongSort.TITLE_DESC -> sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.title })
    // A catalogue row carries no added date, so its place in the running
    // order stands in for one: a playlist is appended to as songs are added,
    // and reversed that puts the most recent addition on top. Rows that do
    // carry a MediaStore timestamp — device tracks, downloads — are dated
    // properly, with the position order left to break the ties.
    SongSort.DATE_ADDED_ASC -> withIndex()
        .sortedWith(
            compareBy<IndexedValue<Song>> { (_, song) ->
                song.localDateAddedSeconds ?: Long.MAX_VALUE
            }.thenBy { (position, _) -> position },
        )
        .map { it.value }
    SongSort.DATE_ADDED_DESC -> withIndex()
        .sortedWith(
            compareByDescending<IndexedValue<Song>> { (_, song) ->
                song.localDateAddedSeconds ?: Long.MIN_VALUE
            }.thenByDescending { (position, _) -> position },
        )
        .map { it.value }
}

/**
 * The rows a typed query leaves standing, each still carrying its place in the
 * full list — see the track numbers on an album, which are the release's own
 * and not positions in whatever the filter left.
 */
internal fun List<Song>.matching(query: String): List<IndexedValue<Song>> {
    val all = withIndex().toList()
    if (query.isBlank()) return all
    return all.filter { (_, song) -> song.matchesSearch(query) }
}

/** "1.2M subscribers" and "3.4M monthly listeners", off the artist header. */
@Composable
private fun ArtistStatsRow(
    subscriberCountText: String?,
    monthlyListenerCount: String?,
    palette: ArtworkPalette,
) {
    // Stacked and left-aligned with the text under it, since this now sits in
    // the About section rather than across the header.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = ARTIST_CONTENT_GUTTER, end = ARTIST_CONTENT_GUTTER, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        // YouTube's own count text already reads "1.2M subscribers" in full,
        // so only the number is kept and the label re-said in the app's own
        // words — the one way to fit both stats on one line on a narrow
        // screen without either wrapping into two.
        subscriberCountText?.let {
            StatChip(
                icon = Icons.Rounded.Person,
                text = stringResource(R.string.subscribers, it.substringBefore(' ')),
                palette = palette,
            )
        }
        monthlyListenerCount?.let {
            StatChip(
                icon = Icons.Rounded.GraphicEq,
                text = stringResource(R.string.monthly_listeners, it.substringBefore(' ')),
                palette = palette,
            )
        }
    }
}

@Composable
private fun StatChip(icon: ImageVector, text: String, palette: ArtworkPalette) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .lightweightLiquidGlass(
                shape = CircleShape,
                fallbackColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.onBackgroundVariant,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = palette.onBackgroundVariant,
        )
    }
}

/**
 * YouTube's own editorial note for a release or an artist, collapsed to a
 * few lines with a tap to read the rest — the same "About" block Apple
 * Music and YouTube Music itself show under the header.
 *
 * Whether there's anything to expand is only knowable once the text has
 * been laid out at the collapsed line count, so the "More" toggle is held
 * back until that measurement says the clipped text actually lost
 * something — otherwise a two-line bio would show a toggle with nothing
 * behind it to reveal.
 */
/** "Signed by **Name**" — the artist's name in bold, whatever order the language puts it in. */
/** Compact row used inside the artist song grid; no swipe, to keep the
 *  horizontal pager's gestures unambiguous. */
/** All artist track rows use the same native layout, with source-owned actions. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactSongRow(
    song: Song,
    palette: ArtworkPalette,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    downloadedTint: Color? = null,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
) {
    NativeDetailTrackRowLayout(
        onClick = onClick,
        onLongPress = onLongPress,
        onMore = null,
        showHeldMenuButton = true,
        horizontalInset = 0.dp,
        textGap = 12.dp,
        leading = {
            Box(Modifier.size(NATIVE_ARTIST_TRACK_COVER_SIZE)) {
                AsyncImage(
                    model = com.music.aria.ui.player.rememberPlaybackArtworkImageModel(
                        song, ROW_ART_PX,
                    ),
                    contentDescription = null,
                    modifier = Modifier.size(NATIVE_ARTIST_TRACK_COVER_SIZE)
                        .clip(RoundedCornerShape(7.dp))
                        .thumbnailBorder(RoundedCornerShape(7.dp))
                        .background(palette.elevated),
                )
                if (isCurrent && isPlaying)
                    SearchPlayingBars(Modifier.align(Alignment.Center))
            }
        },
        title = {
            ExplicitSongTitle(
                song = song,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                color = if (isCurrent) palette.accent else palette.onBackground,
            )
        },
        subtitle = {
            song.albumName?.trim()?.takeIf(String::isNotBlank)?.let { album ->
                Text(
                    text = album, style = MaterialTheme.typography.bodyMedium,
                    color = palette.onBackgroundVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        },
        rating = {
            CanonicalSongRatingStars(
                song = song,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        showRatingSlot = true,
        actions = {
            if (downloadedTint != null) DownloadedBadge(song.videoId, downloadedTint)
        },
    )
}

/**
 * A row under "Suggested" — a track YouTube offers to round the playlist
 * out but that was never added. [onAdd] is the point of the row, so it gets
 * the trailing spot a track already on the playlist spends on "more"; the
 * long-press sheet is still one gesture away for anything else.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SuggestedSongRow(
    song: Song,
    palette: ArtworkPalette,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    onAdd: () -> Unit,
    downloadedTint: Color? = null,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(52.dp)) {
            AsyncImage(
                model = com.music.aria.ui.player.rememberPlaybackArtworkImageModel(song, ROW_ART_PX),
                contentDescription = null,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .thumbnailBorder(RoundedCornerShape(8.dp))
                    .background(palette.elevated),
            )
            if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            ExplicitSongTitle(
                song = song,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                color = if (isCurrent) palette.accent else palette.onBackground,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.onBackgroundVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // The weighted title/artist block truncates before trailing stars.
        CanonicalSongRatingStars(
            song = song,
            modifier = Modifier.padding(start = 8.dp),
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (downloadedTint != null) {
            DownloadedBadge(song.videoId, downloadedTint)
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(palette.accent.copy(alpha = 0.16f))
                .clickable(onClick = onAdd),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Add,
                contentDescription = stringResource(R.string.add_to_playlist),
                tint = palette.accent,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * The newest release on an artist's shelves — an album, or a single or EP that
 * came out after it. Playlists, videos and related artists share these shelves
 * and are skipped: only an `MPRE…` browse id is a release.
 *
 * Newest by the year in the card's subtitle, which is all a shelf item says
 * about when. Ties and releases with no year keep YouTube's own order, which
 * lists albums first.
 */
private fun List<HomeShelf>.topRelease(): ShelfItem? =
    asSequence()
        .flatMap { it.items.asSequence() }
        .filter { item ->
            item.browseId?.startsWith("MPRE") == true ||
                item.browseId?.startsWith("discogs:release:") == true
        }
        .withIndex()
        .maxWithOrNull(
            compareBy<IndexedValue<ShelfItem>> { it.value.releaseYear() ?: 0 }
                .thenByDescending { it.index },
        )?.value

private val RELEASE_YEAR = Regex("""\b(19|20)\d{2}\b""")

private fun ShelfItem.releaseYear(): Int? =
    RELEASE_YEAR.find(subtitle)?.value?.toIntOrNull()

/**
 * Apple storefront classification may be explicitly unknown. A valid dated
 * product is still a recent release, but "Álbum recente" would invent its
 * format. This changes only its label, not the shared top-release card.
 */
internal fun appleSourceRecentReleaseNeedsGenericLabel(item: ShelfItem): Boolean =
    (item.browseId?.startsWith("itunes:") == true ||
        item.browseId?.startsWith("apple_music_web:") == true) &&
        (item.subtitle.isBlank() || Regex("""^(19|20)\d{2}$""").matches(item.subtitle.trim()))

/** "Recent Single" and "Recent EP" where the card says so, otherwise "Recent Album". */
@androidx.annotation.StringRes
private fun ShelfItem.recentLabel(): Int {
    val kind = subtitle.lowercase()
    return when {
        kind.contains("single") -> R.string.recent_single
        Regex("""\bep\b""").containsMatchIn(kind) -> R.string.recent_ep
        else -> R.string.recent_album
    }
}

/**
 * The artist page's top-release card: sleeve, what it is and when, and its
 * title, in a rounded glass panel the width of the page.
 */
/**
 * Legacy ShelfItem is adapted here, never inside the canonical native card.
 * CAA timing and signed-in save/unsave behavior remain unchanged.
 */
@Composable
private fun TopReleaseCard(
    item: ShelfItem,
    palette: ArtworkPalette,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    saved: Boolean?,
    onToggleSaved: (() -> Unit)?,
    applePromotion: AppleGroupCardBadge? = null,
) {
    val haptics = rememberHaptics()
    NativeArtistTopReleaseCard(
        title = item.title,
        subtitle = item.subtitle,
        label = if (appleSourceRecentReleaseNeedsGenericLabel(item))
            "Lançamento recente" else stringResource(item.recentLabel()),
        palette = palette,
        onClick = onClick,
        onLongPress = onLongPress,
        artwork = { ArtistCardArtwork(item, applePromotion) },
        trailing = if (onToggleSaved != null && saved != null) {
            {
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = LIGHT_FILL_ALPHA), CircleShape)
                        .border(1.dp, Color.White.copy(alpha = TOP_RELEASE_EDGE_ALPHA), CircleShape)
                        .clickable {
                            haptics.play(if (saved) Haptic.ToggleOff else Haptic.ToggleOn)
                            onToggleSaved.invoke()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (saved) Icons.Rounded.Check else Icons.Rounded.Add,
                        contentDescription = stringResource(
                            if (saved) R.string.remove_from_library else R.string.add_to_library,
                        ),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        } else null,
    )
}

/**
 * Anonymous timing of the actual Coil CAA image consumer. Duration begins at
 * first composition of that URL and ends once Coil signals Success or Error.
 * Distinct URLs record once each per composed card; never store their URL,
 * album name, MBID or user/device identity in the diagnostics report.
 */
@Composable
private fun rememberCaaCoverLoadObserver(
    url: String?,
): (AsyncImagePainter.State) -> Unit {
    val beganAt = remember(url) { android.os.SystemClock.elapsedRealtime() }
    val seen = remember(url) { java.util.concurrent.atomic.AtomicBoolean(false) }
    val isCaa = remember(url) { isCoverArchiveImageHost(url) }
    return remember(url, beganAt) {
        { state: AsyncImagePainter.State ->
            val done = state is AsyncImagePainter.State.Success ||
                state is AsyncImagePainter.State.Error
            if (isCaa && done && seen.compareAndSet(false, true)) {
                com.music.aria.data.catalog.metadata.CatalogCoverTelemetry.process
                    .recordImageResult(
                        state is AsyncImagePainter.State.Success,
                        android.os.SystemClock.elapsedRealtime() - beganAt,
                        source = (state as? AsyncImagePainter.State.Success)
                            ?.result?.dataSource?.name,
                    )
            }
        }
    }
}

/**
 * The existing native release card is the single artist-shelf card.
 * Canonical Library releases provide artwork and real selection/More actions
 * through slots, without manufacturing a ShelfItem or provider browseId.
 * No layout fork: native catalog and Library both paint these same elements.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NativeArtistReleaseCard(
    title: String,
    subtitle: String,
    palette: ArtworkPalette,
    onClick: () -> Unit,
    artwork: @Composable () -> Unit,
    modifier: Modifier = Modifier.width(SHELF_CARD_WIDTH),
    onLongPress: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelection: (() -> Unit)? = null,
    artworkShape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(10.dp),
    centeredPortraitCaption: Boolean = false,
) {
    val shape = artworkShape
    Column(
        modifier = modifier.longPressMenuClickable(
            onClick = onClick, onLongClick = onLongPress,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(shape)
                .thumbnailBorder(shape)
                .background(palette.elevated),
        ) {
            artwork()
            if (selectionMode && onToggleSelection != null) {
                IconButton(
                    onClick = onToggleSelection,
                    modifier = Modifier.align(Alignment.TopEnd),
                ) {
                    Icon(
                        if (selected) Icons.Rounded.CheckCircle
                        else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = "Selecionar $title",
                    )
                }
            } else if (onMore != null) {
                RowMoreButton(
                    onClick = onMore,
                    modifier = Modifier.align(Alignment.TopEnd),
                    contentDescription = "Opções de $title",
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = palette.onBackground,
            modifier = if (centeredPortraitCaption) Modifier.fillMaxWidth() else Modifier,
            textAlign = if (centeredPortraitCaption) TextAlign.Center else TextAlign.Start,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // Unknown chronology is not an excuse to repeat the artist name.
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.onBackgroundVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Legacy shelf metadata adapts to the native card; no provider IDs in UI. */
@Composable
private fun SectionCard(
    item: ShelfItem,
    palette: ArtworkPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.width(SHELF_CARD_WIDTH),
    onLongPress: (() -> Unit)? = null,
    applePromotion: AppleGroupCardBadge? = null,
) {
    Column(modifier) {
        val portrait = nativeShelfCardIsArtist(item.browseId)
        NativeArtistReleaseCard(
            title = item.title,
            // Artist identity cards retain the same circular portrait and label
            // as the canonical similar-artist shelf, including its show-all grid.
            // Release cards still show only a validated year.
            subtitle = if (portrait) "" else canonicalArtistShelfYearFromSubtitle(item.subtitle).orEmpty(),
            centeredPortraitCaption = portrait,
            palette = palette,
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            onLongPress = onLongPress,
            artworkShape = if (portrait) nativeArtistSimilarArtworkShape else RoundedCornerShape(10.dp),
            artwork = {
                if (portrait) NativeArtistPortraitArtwork(item.thumbnailUrl)
                else ArtistCardArtwork(item, applePromotion)
            },
        )
        DiscogsSourceAttribution(item.browseId, color = palette.onBackgroundVariant)
    }
}

/** Only album artwork is rendered, with verified Apple provenance kept internal. */
@Composable
private fun ArtistCardArtwork(
    item: ShelfItem,
    applePromotion: AppleGroupCardBadge?,
) {
    val resolve = com.music.aria.ui.rememberCatalogShelfArtwork(active = item.browseId?.startsWith("catalog:") == true)
    val archive = resolve(item.browseId, item.thumbnailUrl)
    val observer = rememberCaaCoverLoadObserver(archive ?: item.thumbnailUrl)
    ResilientAppleCover(
        // A CAA result is presentation-only; never changes the original route.
        model = archive ?: if (applePromotion != null) item.thumbnailUrl
            else item.thumbnailUrl.artworkAt(CARD_ART_PX),
        contentDescription = null,
        onState = observer,
        modifier = Modifier.fillMaxSize(),
    )
}

/** Never drain a short grid on first paint; request more only after scroll. */
internal fun nativeArtistShelfShouldPage(
    scrolling: Boolean,
    lastVisibleIndex: Int,
    totalItems: Int,
): Boolean = scrolling && totalItems > 0 &&
    lastVisibleIndex >= totalItems - 4

@Composable
private fun ArtistShelfGridPage(
    shelf: HomeShelf,
    palette: ArtworkPalette,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    appleGroupCardPromotions: Map<String, Pair<String, String>> = emptyMap(),
    onNearEnd: (() -> Unit)? = null,
) {
    val gridState = rememberLazyGridState()
    var visibleLimit by remember(shelf.moreBrowseId,shelf.title){mutableIntStateOf(com.music.aria.ui.ARIA_VISIBLE_PAGE_SIZE)}
    val visible=shelf.items.take(visibleLimit)
    val hasMore=shelf.items.size>visibleLimit||onNearEnd!=null
    val advance:()->Unit={
        val next=com.music.aria.ui.ariaAdvanceVisibleLimit(visibleLimit)
        visibleLimit=next
        if(shelf.items.size<next)onNearEnd?.invoke()
    }
    BoxWithConstraints(modifier.fillMaxSize().background(palette.background)) {
        val artists = shelf.moreBrowseId?.startsWith("aria-similar:") == true ||
            (visible.isNotEmpty() && visible.all { nativeShelfCardIsArtist(it.browseId) })
        val gridInset = NativeMediaCardMetrics.expandedGridInset
        val columns = when {
            artists -> 1
            maxWidth < 600.dp -> 2
            else -> libraryGrid(maxWidth - gridInset * 2).columns
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            contentPadding = PaddingValues(
                top = topBarContentPadding(),
                bottom = contentPadding.calculateBottomPadding() + 16.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(NativeMediaCardMetrics.expandedGridGap),
            verticalArrangement = Arrangement.spacedBy(if (artists) 0.dp else 20.dp),
            modifier = Modifier
                .fillMaxSize()
                .catalogContinuationGesture(enabled=hasMore,pageKey=visible.size,
                    atEnd={val info=gridState.layoutInfo;info.totalItemsCount>0&&(info.visibleItemsInfo.lastOrNull()?.index?:-1)>=info.totalItemsCount-1},
                    onNext=advance)
                .padding(horizontal = gridInset),
        ) {
            items(visible, key = { it.browseId ?: it.title }) { item ->
                if (artists) NativeSearchResultRow(
                    row = NativeSearchRowUi(item.title, item.subtitle.orEmpty(), item.thumbnailUrl, true),
                    onClick = { onItemClick(item) },
                    onLongPress = onItemLongPress?.let { hold -> { hold(item) } },
                    horizontalPadding = 0.dp,
                    compactCollection = true,
                    cover = { frame -> Box(frame) { NativeArtistPortraitArtwork(item.thumbnailUrl) } },
                ) else SectionCard(
                    item = item,
                    palette = palette,
                    onClick = { onItemClick(item) },
                    onLongPress = onItemLongPress?.let { { it(item) } },
                    modifier = Modifier.fillMaxWidth(),
                    applePromotion = appleGroupCardBadgeFor(
                        item.browseId, item.thumbnailUrl, appleGroupCardPromotions,
                    ),
                )
            }
        }
    }
}

/**
 * Splits the one subtitle a browse row hands over — "Album • Travis Scott •
 * 2023", or sometimes just "Travis Scott" — into the credit line and the
 * metadata line the header shows separately.
 *
 * Everything is optional, because every caller supplies a different amount of
 * it: the player knows an album's artist but not its year, search knows both,
 * and a home card frequently knows neither.
 */
@Composable
private fun DetailPage.headerLines(trackCount: Int, playtime: String? = null): Pair<String, String> {
    val parts = subtitle.split("•", "·").map { it.trim() }.filter { it.isNotEmpty() }
    val year = parts.lastOrNull { it.length == 4 && it.all(Char::isDigit) }
    val kind = parts.firstOrNull { it.lowercase(Locale.ROOT) in KIND_WORDS }
    val credit = parts.filter { it != year && it != kind }.joinToString(", ")
    // Title case, "Playlist · 2022 · 10 Tracks · 38 min" — except the
    // playtime, whose "min" and "1h 25m" are units, not words.
    // An artist grouped out of a device folder is a plain track list, not an
    // artist page, but it is still billed as the artist it is.
    val localKind = if (LocalGroups.isArtist(browseId)) stringResource(R.string.artist) else null
    val meta = listOfNotNull(
        (kind ?: type.localizedLabel()?.takeIf {
            com.music.aria.ui.canonicalMayUseAlbumFallbackLabel(browseId)
        } ?: localKind)?.capitalizeWords(),
        year,
        trackCount.takeIf { it > 0 }?.let {
            pluralStringResource(R.plurals.track_count_plural, it, it).capitalizeWords()
        },
        playtime,
    ).joinToString(" · ")
    return credit to meta
}

/** The glyph on a release page's placeholder sleeve: what kind of thing has no cover. */
private fun DetailPage.placeholderIcon(): ImageVector = deviceFolderIcon(browseId) ?: when {
    LocalGroups.isArtist(browseId) -> Icons.Rounded.Person
    type == BrowseType.ALBUM -> Icons.Rounded.Album
    type == BrowseType.PLAYLIST -> Icons.AutoMirrored.Rounded.QueueMusic
    else -> AriaIcons.MusicNote
}

/** "10 tracks" → "10 Tracks", "playlist" → "Playlist". */
private fun String.capitalizeWords(): String =
    split(' ').joinToString(" ") { word ->
        word.replaceFirstChar { it.titlecase(Locale.getDefault()) }
    }

/** Subtitle words that name what a page *is* rather than who made it. */
private val KIND_WORDS = setOf(
    "album", "single", "ep", "playlist", "artist", "podcast", "episode", "song", "video",
)

@Composable
private fun BrowseType.localizedLabel(): String? = when (this) {
        BrowseType.ALBUM -> stringResource(R.string.album)
        BrowseType.PLAYLIST -> stringResource(R.string.playlist)
        BrowseType.ARTIST -> stringResource(R.string.artist)
        BrowseType.OTHER -> null
    }

/**
 * How long the page plays for — "41 min", "1h 25m" — summed over the rows
 * on it, or null when none of them carry a duration. A playlist still filling
 * in counts up with it, so the figure is never ahead of the list it sits over.
 */
@Composable
private fun List<Song>.playtime(): String? {
    val minutes = sumOf { it.durationMillis() } / 60_000
    return when {
        minutes <= 0 -> null
        minutes < 60 -> stringResource(R.string.minutes_short, minutes.toInt())
        else -> stringResource(R.string.hours_minutes_short, (minutes / 60).toInt(), (minutes % 60).toInt())
    }
}

/** Only source-proven hero geometry, not image load/decoder readiness. */
internal fun amsReleaseUsesImmersiveLayout(sourceHero: String?): Boolean =
    !sourceHero.isNullOrBlank()

/** Do not render provisional square geometry before the exact AMS release arrives. */
internal fun amsReleaseAwaitingHeader(page: DetailPage): Boolean =
    page.browseId.startsWith("apple_music_web:") &&
        page.type in setOf(BrowseType.ALBUM,BrowseType.PLAYLIST) && page.songs is UiState.Loading
