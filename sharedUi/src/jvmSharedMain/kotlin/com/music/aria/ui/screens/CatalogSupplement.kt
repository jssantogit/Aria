package com.music.aria.ui.screens

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.music.aria.data.model.*

enum class CatalogArea { HOME, EXPLORE, GENRE, SEARCH, ARTIST, ALBUM, RECOMMENDATIONS }

typealias CatalogSupplement = @Composable (CatalogArea, String, String, Long) -> Unit
val LocalCatalogSupplement = staticCompositionLocalOf<CatalogSupplement?> { null }

@Composable
fun SupplementalShelf(shelf: HomeShelf, open: (ShelfItem) -> Unit, expand: (() -> Unit)?) {
    Shelf(shelf = shelf, onItemClick = open, onExpand = expand)
}

/** Shared native grid/list presentation for provider-owned exact modules.
 * The source is responsible for its continuation and current lease. */
@Composable
fun SupplementalExpandedShelf(shelf: HomeShelf, open: (ShelfItem) -> Unit,
    next: (() -> Unit)?, modifier: Modifier = Modifier,
    listState: LazyListState? = null, gridState: LazyGridState? = null) {
    CatalogExpandedShelfPage(shelf, PaddingValues(0.dp), emptyMap(), null, false,
        open, null, next, modifier, showLoadMoreButton = false,listState = listState,gridState = gridState,singleGesturePaging = true)
}

/** One admitted continuation per scroll gesture, regardless of a source append,
 * recomposition, request completion or temporary disabled continuation. */
class SupplementalPagingGesture {
    private var consumed = false
    fun admit(scrolling: Boolean, nearEnd: Boolean, enabled: Boolean): Boolean {
        if (!scrolling) { consumed = false; return false }
        if (!nearEnd || !enabled || consumed) return false
        consumed = true
        return true
    }
}
