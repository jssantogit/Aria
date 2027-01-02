package com.music.aria.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.Song
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.components.NativeMediaCardMetrics

/** Expansion identifies a current module, not an obsolete copy of its contents. */
data class CatalogShelfExpansionKey(
    val role: CatalogShelfRole,
    val title: String,
    val destination: String?,
    val params: String?,
    val subtitle: String = "",
    val recentListening: Boolean = false,
)

private fun HomeShelf.isRecentListening(): Boolean =
    homeShelfPresentation(title, 0, false) == HomeShelfPresentation.RECENT_COVERS

private fun HomeShelf.expansionIdentity(): CatalogShelfExpansionKey? {
    val recent = isRecentListening()
    val role = catalogRole ?: if (recent) CatalogShelfRole.HOME_HISTORY else return null
    return CatalogShelfExpansionKey(role, title, moreBrowseId, moreParams, subtitle, recent)
}

/** The same identity boundary used by the semantic composer: a verified
 * native destination survives a translated heading, but anonymous rooms
 * require their exact title. Distinct editorial evidence must not merge. */
private fun CatalogShelfExpansionKey.sameModule(other: CatalogShelfExpansionKey): Boolean =
    role == other.role && recentListening == other.recentListening &&
        destination == other.destination && params == other.params &&
        subtitle == other.subtitle && (!destination.isNullOrBlank() || title == other.title)

internal fun catalogShelfExpansionKey(
    shelves: List<HomeShelf>, shelf: HomeShelf, canContinue: Boolean = false,
): CatalogShelfExpansionKey? {
    val identity = shelf.expansionIdentity() ?: return null
    if (shelf.items.isEmpty() || (shelf.items.size <= 4 && !canContinue && !identity.recentListening) ||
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

internal fun catalogIndexedShelfAtEnd(total:Int,last:Int,scrolling:Boolean):Boolean = scrolling&&total>0&&last>=total-1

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
) {
    val isCurrentItem = shelf.items.playingItemMatcher(currentSong)
    val latestLoad by rememberUpdatedState(onLoadMore)
    CompositionLocalProvider(LocalEditorialShelfArtwork provides editorialArtwork) {
        val recent = shelf.isRecentListening()
        if (recent || catalogExpansionUsesList(shelf.catalogRole, shelf.items.size)) {
            val essential = !recent && catalogShelfLayout(shelf.catalogRole, shelf.items.size) == CatalogShelfLayout.ESSENTIAL_LIST
            val state = rememberLazyListState()
            LazyColumn(
                state = state,
                modifier = modifier.fillMaxSize()
                    .then(if (recent) Modifier.testTag("native-recents-expanded") else Modifier)
                    .catalogContinuationGesture(
                    enabled=onLoadMore!=null,pageKey=shelf.items.size,
                    atEnd={val info=state.layoutInfo;info.totalItemsCount>0&&(info.visibleItemsInfo.lastOrNull()?.index?:-1)>=info.totalItemsCount-1},
                    onNext={latestLoad?.invoke()},
                ).padding(horizontal = PAGE_GUTTER),
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(shelf.items) { item ->
                    val click = { onItemClick(item) }
                    val hold = onItemLongPress?.let { { it(item) } }
                    if (recent) CompactTrackRow(
                        title = item.title,
                        subtitle = item.subtitle,
                        thumbnailUrl = item.thumbnailUrl,
                        onClick = click,
                        onLongPress = hold,
                        isCurrent = isCurrentItem(item),
                        isPlaying = isCurrentItem(item) && isPlaying,
                    ) else if (essential) CatalogEssentialAlbumRow(
                        item, click, hold, isCurrentItem(item), isCurrentItem(item) && isPlaying,
                    ) else CatalogEditorialTrackRow(
                        item, click, hold, isCurrentItem(item), isCurrentItem(item) && isPlaying,
                    )
                }
            }
        } else {
            val state = rememberLazyGridState()
            BoxWithConstraints(modifier.fillMaxSize()) {
                val stations = catalogShelfLayout(shelf.catalogRole, shelf.items.size) == CatalogShelfLayout.STATION_COLUMNS
                val covers = !stations && shelf.catalogRole != CatalogShelfRole.GENRE_RELATIONS
            val columns = if (maxWidth >= 600.dp || stations) 3 else 2
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = state,
                    modifier = Modifier.fillMaxSize().catalogContinuationGesture(
                        enabled=onLoadMore!=null,pageKey=shelf.items.size,
                        atEnd={val info=state.layoutInfo;info.totalItemsCount>0&&(info.visibleItemsInfo.lastOrNull()?.index?:-1)>=info.totalItemsCount-1},
                        onNext={latestLoad?.invoke()},
                    ).padding(horizontal = if (covers) NativeMediaCardMetrics.expandedGridInset else PAGE_GUTTER),
                    contentPadding = contentPadding,
                    horizontalArrangement = Arrangement.spacedBy(if (covers) NativeMediaCardMetrics.expandedGridGap else NativeMediaCardMetrics.discoveryHorizontalGap),
                    verticalArrangement = Arrangement.spacedBy(
                        if(shelf.catalogRole==CatalogShelfRole.GENRE_RELATIONS)
                            NativeMediaCardMetrics.discoveryVerticalGap else 20.dp),
                ) {
                    if(shelf.catalogRole==CatalogShelfRole.GENRE_RELATIONS) item(span={GridItemSpan(maxLineSpan)}) {
                        Text(shelf.title,style=MaterialTheme.typography.headlineLarge,
                            modifier=Modifier.fillMaxWidth().padding(bottom=8.dp))
                    }
                    items(shelf.items) { item ->
                        if(shelf.catalogRole==CatalogShelfRole.GENRE_RELATIONS &&
                            item.browseId.orEmpty().startsWith("catalog:GENRE:")) {
                            NativeGenreNavigationCard(item,onClick={onItemClick(item)},
                                modifier=Modifier.fillMaxWidth(),
                                onLongPress=onItemLongPress?.let { { it(item) } })
                        } else EditorialShelfCardFrame(item, Modifier.fillMaxWidth()) { artworkState ->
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
                }
            }
        }
    }
}
