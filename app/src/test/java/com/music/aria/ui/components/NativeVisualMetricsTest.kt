package com.music.aria.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeVisualMetricsTest {
    @Test fun settingsReferenceRolesStayIndependentOfTouchTargets() {
        assertEquals(66.dp, NativeVisualMetrics.settingsRowHeight)
        assertEquals(20.dp, NativeVisualMetrics.settingsRowHorizontalInset)
        assertEquals(15.dp, NativeVisualMetrics.settingsRowVerticalInset)
        assertEquals(48.dp, NativeVisualMetrics.minimumTouchTarget)
        assertEquals(52.dp, NativeMediaCardMetrics.detailArtwork)
        assertEquals(48.dp, NativeMediaCardMetrics.compactCollectionArtwork)
        assertEquals(90.dp, NativeMediaCardMetrics.searchDividerStart(NativeMediaCardMetrics.searchGutter, false))
        assertEquals(76.dp, NativeMediaCardMetrics.searchDividerStart(16.dp, true))
        assertEquals(NativeMediaCardMetrics.rowSeparator, NativeMediaCardMetrics.searchRowSeparator)
        assertEquals(14.dp, NativeVisualMetrics.settingsGroupRadius)
        assertEquals(0.5.dp, NativeVisualMetrics.separatorThickness)
        assertEquals(52.dp, NativeVisualMetrics.switchWidth)
        assertEquals(32.dp, NativeVisualMetrics.switchHeight)
        assertEquals(16.dp, NativeVisualMetrics.switchOffThumb)
        assertEquals(24.dp, NativeVisualMetrics.switchOnThumb)
        assertEquals(16.dp, NativeVisualMetrics.switchOffInset + NativeVisualMetrics.switchOffThumb / 2)
        assertEquals(36.dp, NativeVisualMetrics.switchWidth - NativeVisualMetrics.switchInset - NativeVisualMetrics.switchOnThumb / 2)
        assertTrue(NativeVisualMetrics.switchOnThumb + NativeVisualMetrics.switchInset * 2 <= NativeVisualMetrics.switchHeight)
    }
}
