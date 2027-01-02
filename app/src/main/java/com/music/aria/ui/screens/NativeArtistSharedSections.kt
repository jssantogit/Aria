package com.music.aria.ui.screens

import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.ui.draw.clip
import com.music.aria.ui.components.CoverPlaceholder
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.style.TextOverflow
import com.music.aria.ui.components.NativeDetailTrackRowLayout
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.components.trackColumnWidth
import com.music.aria.data.canvas.CanvasArtwork
import com.music.aria.ui.theme.ArtworkPalette

/**
 * Presentation context is not provider identity: both MediaStore and
 * Navidrome are Library contexts; MusicBrainz and future metadata providers
 * are online catalog contexts. A source can have some capabilities absent.
 */
/** All artist-context tracks, whether playable or not, use one compact cover size. */
internal val NATIVE_ARTIST_TRACK_COVER_SIZE = 48.dp
internal val NATIVE_ARTIST_RELEASE_ITEM_SPACING = 14.dp
internal val NATIVE_ARTIST_RELEASE_TOP_SPACING = 22.dp

/** Exactly one leading track rail is eligible on the shared artist detail. */
internal enum class NativeArtistTrackOrigin {
    APPLE_METADATA, VERIFIED_CATALOG, SCOPED_CATALOG, SOURCE_METADATA, OWNED_AUDIO, NONE,
}

internal fun nativeArtistTrackOrigin(
    hasAppleMetadata: Boolean,
    hasVerifiedCatalog: Boolean,
    hasScopedCatalog: Boolean,
    hasOwnedAudio: Boolean,
    hasSourceMetadata: Boolean = false,
): NativeArtistTrackOrigin = when {
    hasAppleMetadata -> NativeArtistTrackOrigin.APPLE_METADATA
    hasVerifiedCatalog -> NativeArtistTrackOrigin.VERIFIED_CATALOG
    hasScopedCatalog -> NativeArtistTrackOrigin.SCOPED_CATALOG
    hasSourceMetadata -> NativeArtistTrackOrigin.SOURCE_METADATA
    hasOwnedAudio -> NativeArtistTrackOrigin.OWNED_AUDIO
    else -> NativeArtistTrackOrigin.NONE
}

internal enum class NativeArtistContext { LIBRARY, ONLINE_CATALOG }

/**
 * Exactly one track section may be visible. `TOP_TRACKS` means an upstream
 * provider supplied an actual ordered popularity/ranking feed; a MusicBrainz
 * discography or a set of locally available assets is not popularity evidence.
 */
internal enum class NativeArtistSection {
    TRACKS,
    TOP_TRACKS,
    RECENT_ALBUM,
    ALBUMS,
    SINGLES_EPS,
    RELEASES,
}

internal data class NativeArtistSectionEvidence(
    val context: NativeArtistContext,
    val hasTracks: Boolean,
    val hasVerifiedPopularity: Boolean = false,
    val hasRecentAlbum: Boolean = false,
    val hasAlbums: Boolean = false,
    val hasSinglesAndEps: Boolean = false,
    val hasUnclassifiedReleases: Boolean = false,
)

/**
 * One evidence-gated section policy for every artist detail entry point.
 * No headline appears unless its own content exists, and library artists
 * never display a 'Mais tocadas' heading without a provider ranking source.
 *
 * The online catalog can use "Faixas" for actual non-ranked recordings,
 * but must not relabel those recordings as "Mais tocadas" by inference.
 */
internal fun nativeArtistVisibleSections(
    evidence: NativeArtistSectionEvidence,
): Set<NativeArtistSection> = buildSet {
    if (evidence.hasTracks) {
        add(
            if (evidence.context == NativeArtistContext.ONLINE_CATALOG &&
                evidence.hasVerifiedPopularity
            ) NativeArtistSection.TOP_TRACKS else NativeArtistSection.TRACKS,
        )
    }
    if (evidence.hasRecentAlbum) add(NativeArtistSection.RECENT_ALBUM)
    if (evidence.hasAlbums) add(NativeArtistSection.ALBUMS)
    if (evidence.hasSinglesAndEps) add(NativeArtistSection.SINGLES_EPS)
    if (evidence.hasUnclassifiedReleases) add(NativeArtistSection.RELEASES)
}

/**
 * Foreground stops being visible below the floating top bar, while the separate
 * artist photograph stays edge-to-edge. Preserve the existing scroll geometry;
 * the old hard clipRect generated a conspicuous straight 'invisible ceiling'
 * through artist name/logo glyphs as they scrolled behind the toolbar.
 */
internal fun nativeArtistListMaskTopPx(topBarBottomPx: Float, viewportHeightPx: Float): Float =
    topBarBottomPx.coerceIn(0f, viewportHeightPx.coerceAtLeast(0f))

internal data class NativeArtistListFadeRange(
    val transparentUntilPx: Float,
    val fullyVisibleFromPx: Float,
)

/**
 * Fade the entire moving foreground over a short strip *below* toolbar chrome.
 * A viewport shorter than the toolbar must stay hidden rather than reappear.
 */
internal fun nativeArtistListFadeRangePx(
    topBarBottomPx: Float,
    viewportHeightPx: Float,
    fadeHeightPx: Float,
): NativeArtistListFadeRange {
    val start = nativeArtistListMaskTopPx(topBarBottomPx, viewportHeightPx)
    val feather = fadeHeightPx.takeIf { it.isFinite() && it > 0f } ?: 1f
    return NativeArtistListFadeRange(start, start + feather)
}

/** Mirrors the linear alpha ramp supplied to the GPU brush; useful for tests. */
internal fun nativeArtistListFadeAlphaAtPx(yPx: Float, range: NativeArtistListFadeRange): Float =
    ((yPx - range.transparentUntilPx) /
        (range.fullyVisibleFromPx - range.transparentUntilPx)).coerceIn(0f, 1f)

/**
 * Exact native artist screen structure extracted from DetailScreen:
 * one photo wash beneath one scrolling list. The artist header, actions,
 * ratings, filters, albums and menus remain caller-provided native sections.
 *
 * Provider identity and playback do not belong in this frame. The original
 * DetailScreen and the unified Library both use it with their existing
 * section lists, making future migration additive rather than a redesign.
 */
@Composable
internal fun NativeArtistDetailFrame(
    palette: ArtworkPalette,
    artHeight: Dp,
    listState: LazyListState,
    contentPadding: PaddingValues,
    canvas: CanvasArtwork? = null,
    heroUrl: String? = null,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) {
    // The top bar floats over the artist photo. The moving text/buttons fade
    // smoothly beneath it instead of meeting a visible clip boundary.
    val topBarClearancePx = with(LocalDensity.current) { nativeCollectionTopChromeInset().toPx() }
    Box(modifier.fillMaxSize().background(palette.wash)) {
        PageBackground(
            palette = palette,
            canvas = canvas,
            artHeight = artHeight,
            listState = listState,
            heroUrl = heroUrl,
            modifier = Modifier.matchParentSize(),
        )
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize()
                // DstIn must operate on the list's own layer, or it will erase
                // the independently rendered photo wash behind the foreground.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val fade = nativeArtistListFadeRangePx(
                        topBarBottomPx = topBarClearancePx,
                        viewportHeightPx = size.height,
                        fadeHeightPx = 64.dp.toPx(),
                    )
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black),
                            startY = fade.transparentUntilPx,
                            endY = fade.fullyVisibleFromPx,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                },
            contentPadding = contentPadding,
            content = content,
        )
    }
}

/**
 * Shared visual artist track shelf. Canonical RecordingIds remain typed and
 * playback/rating/menu callbacks stay in the owning source adapter.
 */
@Composable
internal fun <T> NativeArtistTracksShelf(
    title: String,
    tracks: List<T>,
    palette: ArtworkPalette,
    horizontalPadding: Dp = PAGE_GUTTER,
    itemKey: ((T) -> Any)? = null,
    supportingText: String? = null,
    visibleLimit:Int=20,
    onNearEnd:(()->Unit)?=null,
    row: @Composable (T) -> Unit,
) {
    if (tracks.isEmpty()) return
    SectionHeading(title, palette, horizontalPadding = horizontalPadding)
    if (!supportingText.isNullOrBlank()) {
        Text(
            text = supportingText,
            style = MaterialTheme.typography.labelSmall,
            color = palette.onBackgroundVariant,
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 4.dp),
        )
    }
    NativeArtistTracksCarousel(
        tracks = tracks,
        horizontalPadding = horizontalPadding,
        itemKey = itemKey,
        visibleLimit=visibleLimit,
        onNearEnd=onNearEnd,
        row = row,
    )
}

/**
 * All provider-only artist rows share the same native row as Library's
 * CanonicalTrackRow and the existing DetailScreen. Only data and actions differ.
 */
@Composable
internal fun NativeArtistInformationalTrackRow(
    title: String,
    subtitle: String?,
    palette: ArtworkPalette,
    leading: @Composable () -> Unit,
    onClick: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    recordingRatingId: String? = null,
) {
    val rating = recordingRatingId?.let {
        com.music.aria.ui.components.LocalCanonicalRatingDisplay.current.byRecordingId[it]
    }
    NativeDetailTrackRowLayout(
        onClick = onClick,
        onLongPress = onLongPress,
        onMore = null,
        showHeldMenuButton = true,
        modifier = modifier,
        horizontalInset = 0.dp,
        leading = { leading() },
        title = {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                color = palette.onBackground, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        },
        subtitle = {
            if (!subtitle.isNullOrBlank()) Text(
                subtitle, style = MaterialTheme.typography.bodyMedium,
                color = palette.onBackgroundVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        },
        rating = { com.music.aria.ui.components.CanonicalRatingStars(rating, color = palette.onBackground) },
        showRatingSlot = rating != null,
        actions = {},
    )
}

/** Non-ranked, non-playable release track metadata in the same native rail. */
@Composable
internal fun NativeArtistSourceMetadataTracksSection(
    tracks: List<NativeMetadataTrack>,
    query: String,
    palette: ArtworkPalette,
    ranked: Boolean = false,
    onTrackHold: ((NativeMetadataTrack) -> Unit)? = null,
    onTrackClick: ((NativeMetadataTrack) -> Unit)? = null,
    routeKey:String="",onLoadMore:(()->Unit)?=null,
) {
    var visibleLimit by androidx.compose.runtime.remember(routeKey,query){androidx.compose.runtime.mutableIntStateOf(20)}
    val eligible = tracks.filter { track ->
        query.isBlank() || track.title.contains(query, ignoreCase = true) ||
            track.credit?.contains(query, ignoreCase = true) == true
    }
    val shown=eligible.take(visibleLimit)
    val advance:()->Unit={
        val next=(visibleLimit.toLong()+20).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        visibleLimit=next
        if(eligible.size<next)onLoadMore?.invoke()
    }
    NativeArtistTracksShelf(
        title = if (ranked) androidx.compose.ui.res.stringResource(com.music.aria.R.string.top_songs) else "Faixas",
        tracks = shown,
        palette = palette,
        itemKey = { it.key },
        visibleLimit=visibleLimit,
        onNearEnd=advance.takeIf{eligible.size>visibleLimit||onLoadMore!=null},
    ) { track ->
        NativeArtistInformationalTrackRow(
            title = track.title,
            recordingRatingId = track.key.takeIf { it.startsWith("apple_music_web:") },
            subtitle = if (ranked) track.releaseCaption else track.credit,
            palette = palette,
            onClick = onTrackClick?.let { open -> { open(track) } },
            onLongPress = if (track.sourceStoreUrl != null || onTrackClick != null)
                onTrackHold?.let { hold -> { hold(track) } } else null,
            leading = {
                Box(Modifier.size(NATIVE_ARTIST_TRACK_COVER_SIZE)
                    .clip(RoundedCornerShape(7.dp))
                    .background(palette.onBackground.copy(alpha = 0.08f))) {
                    CoverPlaceholder(Icons.Rounded.MusicNote, Modifier.fillMaxSize())
                    track.artworkUri?.let { art ->
                        coil3.compose.AsyncImage(model = art, contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxSize())
                    }
                }
            },
        )
    }
}

private const val ARTIST_TRACK_LIMIT = 20
private const val ARTIST_TRACK_ROWS_PER_COLUMN = 5

/**
 * Artist carousel geometry comes from the existing DetailScreen, not a
 * separate, source-specific implementation. Filtering and playback identity
 * remain the caller's responsibility.
 */
internal fun <T> nativeArtistTrackColumns(tracks: List<T>,visibleLimit:Int=ARTIST_TRACK_LIMIT): List<List<T>> =
    tracks.take(visibleLimit).chunked(ARTIST_TRACK_ROWS_PER_COLUMN)

/**
 * One visual track strip shared by DetailScreen and the unified Library.
 * Callers provide their own row, so canonical RecordingIds need never be
 * converted into fake Song.videoIds to preserve ratings, menus or selection.
 */
@Composable
internal fun <T> NativeArtistTracksCarousel(
    tracks: List<T>,
    horizontalPadding: Dp = PAGE_GUTTER,
    itemKey: ((T) -> Any)? = null,
    visibleLimit:Int=ARTIST_TRACK_LIMIT,
    onNearEnd:(()->Unit)?=null,
    row: @Composable (T) -> Unit,
) {
    if (tracks.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columnWidth = trackColumnWidth(maxWidth)
        val scrollState = rememberLazyListState()
        // Bounded to 20 tracks; do not compare a potentially huge Library list
        // on each recomposition just to render its first four columns.
        val columns = nativeArtistTrackColumns(tracks,visibleLimit)
        val columnKey: ((List<T>) -> Any)? = itemKey?.let { key ->
            { column: List<T> -> key(column.first()) }
        }
        LazyRow(
            state = scrollState,
            modifier=Modifier.catalogContinuationGesture(enabled=onNearEnd!=null,pageKey=tracks.size,horizontal=true,
                atEnd={val info=scrollState.layoutInfo;info.totalItemsCount>0&&(info.visibleItemsInfo.lastOrNull()?.index?:-1)>=info.totalItemsCount-1},
                onNext={onNearEnd?.invoke()}),
            contentPadding = PaddingValues(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            flingBehavior = rememberSnapFlingBehavior(lazyListState = scrollState),
        ) {
            items(columns, key = columnKey) { column ->
                Column(Modifier.width(columnWidth)) {
                    column.forEach { track -> row(track) }
                }
            }
        }
    }
}

/**
 * Album/single shelves use one native horizontal layout. The caller still
 * owns individual cards and their menus, pin, rating and selection actions.
 * Library can show every verified release; online shelves retain their own
 * existing 'Show all' presentation limit.
 */
@Composable
internal fun <T> NativeArtistReleaseCarousel(
    releases: List<T>,
    horizontalPadding: Dp = PAGE_GUTTER,
    itemSpacing: Dp = NATIVE_ARTIST_RELEASE_ITEM_SPACING,
    itemKey: ((T) -> Any)? = null,
    card: @Composable (T) -> Unit,
) {
    if (releases.isEmpty()) return
    val scrollState = rememberLazyListState()
    LazyRow(
        state = scrollState,
        contentPadding = PaddingValues(horizontal = horizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(itemSpacing),
        flingBehavior = rememberSnapFlingBehavior(lazyListState = scrollState),
    ) {
        items(releases, key = itemKey) { release -> card(release) }
    }
}

/**
 * Native release shelf for both online "Ver todos" and verified Library
 * releases. Artwork, selection, rating, pin and options remain caller-owned.
 */
@Composable
internal fun <T> NativeArtistReleaseShelf(
    title: String,
    releases: List<T>,
    palette: ArtworkPalette,
    horizontalPadding: Dp = PAGE_GUTTER,
    topPadding: Dp = 0.dp,
    itemSpacing: Dp = NATIVE_ARTIST_RELEASE_ITEM_SPACING,
    onShowAll: (() -> Unit)? = null,
    itemKey: ((T) -> Any)? = null,
    card: @Composable (T) -> Unit,
) {
    if (releases.isEmpty()) return
    Column(Modifier.padding(top = topPadding)) {
        SectionHeading(
            title = title,
            palette = palette,
            onShowAll = onShowAll,
            horizontalPadding = horizontalPadding,
        )
        NativeArtistReleaseCarousel(
            releases = releases,
            horizontalPadding = horizontalPadding,
            itemSpacing = itemSpacing,
            itemKey = itemKey,
            card = card,
        )
    }
}
