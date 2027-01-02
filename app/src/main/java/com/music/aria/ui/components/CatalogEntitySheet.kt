package com.music.aria.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val LocalCatalogSheet = androidx.compose.runtime.compositionLocalOf { false }

/** A single scroll owner keeps supplementary actions reachable in landscape. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CatalogEntitySheet(
    target: BrowseTarget,
    dismiss: () -> Unit,
    open: (() -> Unit)?,
    artwork: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit,
) {
    val surface = MaterialTheme.colorScheme.surface
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = Dp.Unspecified,
        containerColor = if (surface.luminance() < 0.5f) Color(0xFF1C1C1E) else surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
        dragHandle = null,
        modifier = Modifier.testTag("native-entity-sheet"),
    ) {
        Column(Modifier.fillMaxWidth().then(
            if (open == null) Modifier else Modifier.clickable(onClick = open)
        )) { BrowseSheetHeader(target, artwork) }
        HorizontalDivider(thickness = 0.5.dp)
        CompositionLocalProvider(LocalLeadingMenuIcons provides true, LocalCatalogSheet provides true) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("held-context-actions")) { actions() }
        }
    }
}
