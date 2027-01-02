package com.music.aria.ui.screens

import com.music.aria.ui.components.NativeTypographyMetrics

import com.music.aria.sharedui.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.MoodGenre
import com.music.aria.data.model.MoodGenreSection
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.ui.components.MessageState
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.components.longPressMenuClickable
import com.music.aria.ui.components.NativeMediaCardMetrics
import com.music.aria.ui.components.PullToRefresh
import com.music.aria.ui.components.ShimmerBox
import com.music.aria.ui.components.feedSkeleton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    state: UiState<List<MoodGenreSection>>,
    listState: LazyListState,
    onCategoryClick: (MoodGenre) -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    /** The big "Explore" heading; the desktop's pages carry none. */
    showTitle: Boolean = true,
    /** Canonical MusicBrainz genres use the ORIGINAL native Explore grid. */
    canonicalGenres: List<ShelfItem>? = null,
    onCanonicalGenreClick: (ShelfItem) -> Unit = {},
) {
    PullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = moodColumns(maxWidth)
            LazyColumn(
                state = listState,
                // This title is level with the Home-resting top actions. Since the
                // shared inset now clears their full circles, lift only the
                // ROOT heading; detail categories keep their own Back clearance.
                contentPadding = PaddingValues(
                    start = contentPadding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
                    end = contentPadding.calculateRightPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
                    top = if (showTitle) rootLandingTitleListTopInset(
                        contentPadding.calculateTopPadding(),
                        titleInnerTop = 8.dp,
                    ) else contentPadding.calculateTopPadding(),
                    bottom = contentPadding.calculateBottomPadding(),
                ),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (showTitle) {
                    item {
                        Text(
                            text = stringResource(Res.string.explore),
                            style = MaterialTheme.typography.displayLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            // 14dp under the title, the same gap Library leaves
                            // above its first card (8dp title + 6dp Replay row).
                            modifier = Modifier.padding(
                                start = PAGE_GUTTER,
                                end = rootLandingTitleTrailingInset(contentPadding.calculateTopPadding(), PAGE_GUTTER, 1),
                                top = 8.dp,
                                bottom = 14.dp,
                            ),
                        )
                    }
                }
                if (canonicalGenres != null) {
                    // Unlike a Home shelf, Explore shows only native genre tiles
                    // in a two-column (or responsive multi-column) grid.
                    val rows = canonicalGenres.distinctBy { it.browseId }.chunked(columns)
                    items(rows, key = { "catalog-genre:" + it.first().browseId }) { row ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(NativeMediaCardMetrics.discoveryHorizontalGap),
                            modifier = Modifier.padding(horizontal = PAGE_GUTTER)
                                .padding(bottom = NativeMediaCardMetrics.discoveryVerticalGap),
                        ) {
                            row.forEach { category ->
                                NativeGenreNavigationCard(
                                    item=category,onClick={onCanonicalGenreClick(category)},
                                    modifier=Modifier.weight(1f),
                                )
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                } else when (state) {
                    UiState.Loading -> item { ExploreSkeletonRows(columns) }
                    is UiState.Error -> item {
                        MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
                    }
                    is UiState.Success -> {
                        // Moods and genres read as one grid; the server's
                        // grouping only decides the order.
                        val rows = state.data.flatMap(MoodGenreSection::items)
                            .distinctBy { it.browseId to it.params }
                            .chunked(columns)
                        items(rows, key = { row -> row.first().let { "${it.browseId}|${it.params}" } }) { row ->
                            MoodGenreRow(row = row, columns = columns, onCategoryClick = onCategoryClick)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoodGenreRow(
    row: List<MoodGenre>,
    columns: Int,
    onCategoryClick: (MoodGenre) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
        modifier = Modifier
            .padding(horizontal = PAGE_GUTTER)
            .padding(bottom = MOOD_SPACING),
    ) {
        row.forEach { item ->
            MoodGenreCard(
                item = item,
                onClick = { onCategoryClick(item) },
                modifier = Modifier.weight(1f),
            )
        }
        // Short rows keep their cards the size of a full row's.
        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun MoodGenreCard(
    item: MoodGenre,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MoodGenreSleeve(
        item = item,
        modifier = modifier
            .aspectRatio(MOOD_CARD_ASPECT)
            .clip(MOOD_CARD_SHAPE)
            .clickable(onClick = onClick),
    )
}

/**
 * Genre-first Apple-style Explore cards, reusing Bitchord's existing data
 * and navigation. The full card is tinted artwork, with the title at its
 * lower-left. No Apple editorial images or extra Search UI are introduced.
 *
 * The source REA documents a two-column landing tile, overlaid bottom title
 * and rounded artwork, but not a verified per-device corner radius or font
 * measurement; these are Bitchord-owned visual choices.
 */
@Composable
fun MoodGenreSleeve(
    item: MoodGenre,
    modifier: Modifier = Modifier,
    titleStyle: TextStyle = MaterialTheme.typography.titleMedium,
) {
    val tone = remember(item.stripeColor, item.title) { moodTone(item) }
    NativeExploreCategorySleeve(item.title, item.thumbnailUrl, tone, modifier, titleStyle)
}

/** A small version of the existing genre tile for Search's category results. */
@Composable
internal fun NativeGenreSearchArtwork(
    title: String,
    modifier: Modifier = Modifier,
) {
    val tone = remember(title) { moodToneFor(title, null) }
    Box(
        modifier = modifier.background(tone.stripe).testTag("genre-search-artwork"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            // Only the row's title is spoken; the decorative thumbnail
            // must not announce the same category a second time.
            modifier = Modifier.padding(5.dp).clearAndSetSemantics {},
        )
    }
}

/** Catalog genres reuse the same native sleeve, not a parallel Search screen. */
/** One category card for the real Explore grid, relations shelf and expanded grid.
 * The title is painted once, and navigation/long-press still belong to the caller. */
@Composable
internal fun NativeGenreNavigationCard(
    item:ShelfItem,
    onClick:()->Unit,
    modifier:Modifier=Modifier,
    onLongPress:(()->Unit)?=null,
) {
    CanonicalGenreSleeve(item,modifier.aspectRatio(NativeMediaCardMetrics.discoveryAspect)
        .clip(NativeMediaCardMetrics.discoveryShape)
        .then(if(onLongPress==null) Modifier.clickable(onClick=onClick)
            else Modifier.longPressMenuClickable(onClick=onClick,onLongClick=onLongPress)))
}

@Composable
private fun CanonicalGenreSleeve(
    item: ShelfItem,
    modifier: Modifier = Modifier,
) {
    val tone = remember(item.title) { moodToneFor(item.title, null) }
    NativeExploreCategorySleeve(
        item.title, nativeShelfArtworkModel("apple_music_web:", item.thumbnailUrl), tone, modifier,
        MaterialTheme.typography.titleMedium,
    )
}

/** Shared card renderer for existing genre routes. */
@Composable
private fun NativeExploreCategorySleeve(
    title: String,
    thumbnailUrl: String?,
    tone: MoodTone,
    modifier: Modifier,
    titleStyle: TextStyle,
) {
    Box(modifier = modifier.background(tone.stripe)
        .border(0.5.dp, Color.White.copy(alpha = 0.20f), NativeMediaCardMetrics.discoveryShape)
        .testTag("native-explore-genre-card")) {
        thumbnailUrl?.let { artwork ->
            AsyncImage(
                model = artwork,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = tone.duotone,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // Contrast under the title without inserting a separate stripe.
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    .54f to Color.Transparent,
                    .84f to Color.Black.copy(alpha = NativeMediaCardMetrics.discoveryScrimAlpha * .75f),
                    1f to Color.Black.copy(alpha = NativeMediaCardMetrics.discoveryScrimAlpha),
                ),
            ),
        )
        Text(
            text = title,
            style = titleStyle.copy(
                shadow = Shadow(
                    Color.Black.copy(alpha = NativeMediaCardMetrics.discoveryTitleShadowAlpha),
                    offset = Offset(0f, 1f), blurRadius = 4f,
                ),
            ),
            fontWeight = NativeTypographyMetrics.semibold,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart)
                .padding(horizontal = NativeMediaCardMetrics.discoveryTitleInset, vertical = 10.dp),
        )
    }
}

private class MoodTone(val stripe: Color, val placeholder: Color, val duotone: ColorFilter)

private fun moodTone(item: MoodGenre): MoodTone =
    moodToneFor(item.title, item.stripeColor?.let { Color(it.toInt()) })

private fun moodToneFor(title: String, stripeColor: Color?): MoodTone {
    val base = stripeColor ?: fallbackMoodColor(title)
    // YouTube's palette is already pastel; a touch of black keeps it from
    // glowing against the black page.
    val stripe = lerp(base, Color.Black, .08f)
    val shadow = lerp(base, Color.Black, .68f)
    val highlight = lerp(base, Color.White, .32f)
    return MoodTone(
        stripe = stripe,
        placeholder = lerp(shadow, highlight, .45f),
        duotone = duotone(shadow, highlight),
    )
}

/**
 * Maps each pixel's luminance onto the ramp [shadow] to [highlight]. Offsets
 * are in 0..255, which Compose honours on Skia too (it rescales them).
 */
private fun duotone(shadow: Color, highlight: Color): ColorFilter {
    fun channel(from: Float, to: Float): FloatArray {
        val span = to - from
        return floatArrayOf(span * .299f, span * .587f, span * .114f, 0f, from * 255f)
    }
    return ColorFilter.colorMatrix(
        ColorMatrix(
            channel(shadow.red, highlight.red) +
                channel(shadow.green, highlight.green) +
                channel(shadow.blue, highlight.blue) +
                floatArrayOf(0f, 0f, 0f, 1f, 0f),
        ),
    )
}

/** For a button that came without YouTube's colour: muted, never neon. */
private fun fallbackMoodColor(title: String): Color = when ((title.hashCode() and Int.MAX_VALUE) % 8) {
    0 -> Color(0xFFCC6A55)
    1 -> Color(0xFFC07A92)
    2 -> Color(0xFF9C8AC0)
    3 -> Color(0xFF8090C8)
    4 -> Color(0xFFD0A060)
    5 -> Color(0xFF6A88B0)
    6 -> Color(0xFF7AAED0)
    else -> Color(0xFF86B890)
}

/** Gap between mood cards, in both directions. */
private val MOOD_SPACING = NativeMediaCardMetrics.discoveryHorizontalGap

private val MOOD_CARD_SHAPE = NativeMediaCardMetrics.discoveryShape

/**
 * A card geometry role adapted from the Apple search landing tile's
 * declared 1.777 ratio. Layout selection in the original capture is not
 * verified; this is not an app-wide album cover aspect ratio.
 */
const val MOOD_CARD_ASPECT = NativeMediaCardMetrics.discoveryAspect

/**
 * The narrowest a mood card is let get before the row drops a column.
 *
 * Pitched so every phone still gets its two (the widest, 448dp, has room for
 * 1.8 of these), while a tablet or a window lays out as many as fit rather
 * than two cards each half a screen wide.
 */
private val MOOD_MIN_CARD_WIDTH = 220.dp

private const val MOOD_MAX_COLUMNS = 6

private fun moodColumns(available: Dp): Int {
    val row = available - PAGE_GUTTER * 2
    return ((row + MOOD_SPACING) / (MOOD_MIN_CARD_WIDTH + MOOD_SPACING)).toInt().coerceIn(2, MOOD_MAX_COLUMNS)
}

@Composable
private fun ExploreSkeletonRows(columns: Int) {
    Column(Modifier.padding(horizontal = PAGE_GUTTER)) {
        repeat(6) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
                modifier = Modifier.padding(bottom = MOOD_SPACING),
            ) {
                repeat(columns) {
                    ShimmerBox(Modifier.weight(1f).aspectRatio(MOOD_CARD_ASPECT), MOOD_CARD_SHAPE)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoodGenrePlaylistsScreen(
    title: String,
    state: UiState<List<HomeShelf>>,
    listState: LazyListState,
    onItemClick: (ShelfItem) -> Unit,
    onRetry: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        modifier = modifier.fillMaxSize(),
    ) {
        item {
            Text(
                text = title,
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
            )
        }
        when (state) {
            UiState.Loading -> feedSkeleton()
            is UiState.Error -> item {
                MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
            }
            is UiState.Success -> items(state.data, key = { it.title }) { shelf ->
                Shelf(shelf = shelf, onItemClick = onItemClick)
            }
        }
    }
}
