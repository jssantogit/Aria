package com.music.aria.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.Song
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.sharedui.resources.Res
import com.music.aria.sharedui.resources.more
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

/** Expansion identifies a current module, not an obsolete copy of its contents. */
data class CatalogShelfExpansionKey(
    val role: CatalogShelfRole,
    val title: String,
    val destination: String?,
    val params: String?,
    val subtitle: String = "",
)

private fun HomeShelf.expansionIdentity(): CatalogShelfExpansionKey? =
    catalogRole?.let { CatalogShelfExpansionKey(it, title, moreBrowseId, moreParams, subtitle) }

/** The same identity boundary used by the semantic composer: a verified
 * native destination survives a translated heading, but anonymous rooms
 * require their exact title. Distinct editorial evidence must not merge. */
private fun CatalogShelfExpansionKey.sameModule(other: CatalogShelfExpansionKey): Boolean =
    role == other.role && destination == other.destination && params == other.params &&
        subtitle == other.subtitle && (!destination.isNullOrBlank() || title == other.title)

internal fun catalogShelfExpansionKey(
    shelves: List<HomeShelf>, shelf: HomeShelf, canContinue: Boolean = false,
): CatalogShelfExpansionKey? {
    val identity = shelf.expansionIdentity() ?: return null
    if (shelf.items.isEmpty() || (shelf.items.size <= 4 && !canContinue) ||
        shelves.count { it.expansionIdentity()?.sameModule(identity) == true } != 1
    ) return null
    return identity
}

internal fun resolveCatalogShelfExpansion(
    shelves: List<HomeShelf>, key: CatalogShelfExpansionKey,
): HomeShelf? = shelves.singleOrNull {
    it.expansionIdentity()?.sameModule(key) == true && it.items.isNotEmpty()
}

/** Preserve the editorial distinction between track lists, essential albums and grids. */
internal fun catalogExpansionUsesList(role: CatalogShelfRole?, size: Int): Boolean =
    when (catalogShelfLayout(role, size)) {
        CatalogShelfLayout.TRACK_COLUMNS, CatalogShelfLayout.ESSENTIAL_LIST -> true
        else -> false
    }

@Composable
internal fun CatalogExpandedShelfPage(
    shelf: HomeShelf,
    contentPadding: PaddingValues,
    editorialArtwork: Map<String, EditorialShelfArtwork>,
    currentSong: Song?,
    isPlaying: Boolean,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    onLoadMore: (() -> Unit)?,
    modifier: Modifier = Modifier,
    showLoadMoreButton: Boolean = true,
    listState: LazyListState? = null,
    gridState: LazyGridState? = null,
    singleGesturePaging: Boolean = false,
) {
    val isCurrentItem = shelf.items.playingItemMatcher(currentSong)
    val latestLoad by rememberUpdatedState(onLoadMore)
    CompositionLocalProvider(LocalEditorialShelfArtwork provides editorialArtwork) {
        if (catalogExpansionUsesList(shelf.catalogRole, shelf.items.size)) {
            val essential = catalogShelfLayout(shelf.catalogRole, shelf.items.size) == CatalogShelfLayout.ESSENTIAL_LIST
            val state = listState ?: rememberLazyListState()
            if(singleGesturePaging) LaunchedEffect(state) {
                val gesture = SupplementalPagingGesture()
                snapshotFlow {
                    val info=state.layoutInfo
                    val scrolling=state.isScrollInProgress
                    scrolling to catalogShelfNearEnd(info.totalItemsCount,
                        info.visibleItemsInfo.lastOrNull()?.index ?: -1,scrolling)
                }.distinctUntilChanged().collect { (scrolling,nearEnd) ->
                    val load=latestLoad
                    if(gesture.admit(scrolling,nearEnd,load!=null))load?.invoke()
                }
            } else LaunchedEffect(state, shelf.items.size, onLoadMore != null) {
                if (onLoadMore == null) return@LaunchedEffect
                snapshotFlow {
                    val info = state.layoutInfo
                    catalogShelfNearEnd(info.totalItemsCount,
                        info.visibleItemsInfo.lastOrNull()?.index ?: -1, state.isScrollInProgress)
                }.distinctUntilChanged().filter { it }.collect { latestLoad?.invoke() }
            }
            LazyColumn(
                state = state,
                modifier = modifier.fillMaxSize().padding(horizontal = PAGE_GUTTER),
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(shelf.items) { item ->
                    val click = { onItemClick(item) }
                    val hold = onItemLongPress?.let { { it(item) } }
                    if (essential) CatalogEssentialAlbumRow(
                        item, click, hold, isCurrentItem(item), isCurrentItem(item) && isPlaying,
                    ) else CatalogEditorialTrackRow(
                        item, click, hold, isCurrentItem(item), isCurrentItem(item) && isPlaying,
                    )
                }
                if (showLoadMoreButton && onLoadMore != null) item {
                    TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.more))
                    }
                }
            }
        } else {
            val state = gridState ?: rememberLazyGridState()
            if(singleGesturePaging) LaunchedEffect(state) {
                val gesture = SupplementalPagingGesture()
                snapshotFlow {
                    val info=state.layoutInfo
                    val scrolling=state.isScrollInProgress
                    scrolling to catalogShelfNearEnd(info.totalItemsCount,
                        info.visibleItemsInfo.lastOrNull()?.index ?: -1,scrolling)
                }.distinctUntilChanged().collect { (scrolling,nearEnd) ->
                    val load=latestLoad
                    if(gesture.admit(scrolling,nearEnd,load!=null))load?.invoke()
                }
            } else LaunchedEffect(state, shelf.items.size, onLoadMore != null) {
                if (onLoadMore == null) return@LaunchedEffect
                snapshotFlow {
                    val info = state.layoutInfo
                    catalogShelfNearEnd(info.totalItemsCount,
                        info.visibleItemsInfo.lastOrNull()?.index ?: -1, state.isScrollInProgress)
                }.distinctUntilChanged().filter { it }.collect { latestLoad?.invoke() }
            }
            BoxWithConstraints(modifier.fillMaxSize()) {
                val columns = if (maxWidth >= 600.dp) 3 else 2
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = state,
                    modifier = Modifier.fillMaxSize().padding(horizontal = PAGE_GUTTER),
                    contentPadding = contentPadding,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    items(shelf.items) { item ->
                        EditorialShelfCardFrame(item, Modifier.fillMaxWidth()) { artworkState ->
                            ShelfCard(
                                item = item,
                                onClick = { onItemClick(item) },
                                onLongPress = onItemLongPress?.let { { it(item) } },
                                modifier = Modifier.fillMaxWidth(),
                                isCurrent = isCurrentItem(item),
                                isPlaying = isCurrentItem(item) && isPlaying,
                                onArtworkState = artworkState,
                            )
                        }
                    }
                    if (showLoadMoreButton && onLoadMore != null) item(span = { GridItemSpan(maxLineSpan) }) {
                        TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(Res.string.more))
                        }
                    }
                }
            }
        }
    }
}
