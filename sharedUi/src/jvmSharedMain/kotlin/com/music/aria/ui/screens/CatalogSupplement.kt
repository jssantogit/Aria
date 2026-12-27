package com.music.aria.ui.screens

import androidx.compose.runtime.*
import com.music.aria.data.model.*

enum class CatalogArea { HOME, EXPLORE, GENRE, SEARCH, ARTIST, ALBUM, RECOMMENDATIONS }

typealias CatalogSupplement = @Composable (CatalogArea, String, String, Long) -> Unit
val LocalCatalogSupplement = staticCompositionLocalOf<CatalogSupplement?> { null }

@Composable
fun SupplementalShelf(shelf: HomeShelf, open: (ShelfItem) -> Unit, expand: () -> Unit) {
    Shelf(shelf = shelf, onItemClick = open, onExpand = expand)
}
