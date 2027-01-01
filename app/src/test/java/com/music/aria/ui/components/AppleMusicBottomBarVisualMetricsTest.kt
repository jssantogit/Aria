package com.music.aria.ui.components

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Native chrome visual contract, revised from the Android 7.1 study.
 *
 * 62dp navigation / 30dp tab icons / 48dp mini player are XML tokens
 * documented in am-descomp (docs/components and design/spacing.json).
 * Navigation label and artwork now use the documented default roles. The miniplayer's base text\n * sizes follow the linked FootnoteEmphasized/Caption1 XML declarations; actual\n * selection and rendering on a device remain unverified.
 */
class AppleMusicBottomBarVisualMetricsTest {
    @Test
    fun navigationKeepsDocumentedChromeAndEnlargedIcons() {
        assertEquals(62.dp, AppleMusicChromeMetrics.navigationHeight)
        assertEquals(30.dp, AppleMusicChromeMetrics.navigationIconSize)
        assertEquals(11.sp, AppleMusicChromeMetrics.navigationLabelSize)
    }

    @Test
    fun bothCapsulesKeepReferenceSideMargins() {
        // The original 10dp margin occupied about half the reference gap.
        assertEquals(20.dp, AppleMusicChromeMetrics.pillHorizontalInset)
    }

    @Test
    fun miniPlayerControlsGrowInsideDocumentedPill() {
        assertEquals(48.dp, AppleMusicChromeMetrics.miniPlayerHeight)
        assertEquals(30.dp, AppleMusicChromeMetrics.artworkSize)
        assertEquals(40.dp, AppleMusicChromeMetrics.controlTouchSize)
        assertEquals(32.dp, AppleMusicChromeMetrics.playGlyphSize)
        assertEquals(32.dp, AppleMusicChromeMetrics.nextGlyphSize)
        assertTrue(AppleMusicChromeMetrics.controlTouchSize <= AppleMusicChromeMetrics.miniPlayerHeight)
    }

    @Test
    fun miniPlayerBaseVariantUsesTracedAppleFootnoteAndCaptionSizes() {
        assertEquals(13.sp, AppleMusicChromeMetrics.titleSize)
        assertEquals(12.sp, AppleMusicChromeMetrics.artistSize)
    }
}
