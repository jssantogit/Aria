package com.music.aria.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.music.aria.ui.theme.ArtworkPalette
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/** Collection pages differ by supplied content and overlay, not by list geometry. */
@Composable
internal fun NativeCollectionDetailFrame(
    palette: ArtworkPalette,
    listState: LazyListState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    allowOverscroll: Boolean = true,
    testTag: String,
    heldActions: (@Composable (HazeState) -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val haze = if (heldActions != null) remember { HazeState() } else null
    val list: @Composable () -> Unit = {
        LazyColumn(
            state = listState,
            overscrollEffect = if (allowOverscroll) rememberOverscrollEffect() else null,
            modifier = modifier.fillMaxSize().background(palette.background)
                .then(if (haze != null) Modifier.hazeSource(haze) else Modifier)
                .testTag(testTag),
            contentPadding = contentPadding,
            content = content,
        )
    }
    if (haze != null && heldActions != null) {
        Box(Modifier.fillMaxSize()) {
            list()
            heldActions(haze)
        }
    } else list()
}
