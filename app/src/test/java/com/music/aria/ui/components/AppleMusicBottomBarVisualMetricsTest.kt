package com.music.aria.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.music.aria.ui.theme.ariaAccentColor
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
        assertEquals(7.dp, AppleMusicChromeMetrics.tabOffset(0.dp))
        assertEquals(2.dp, AppleMusicChromeMetrics.tabOffset(15.dp))
        assertEquals(0.dp, AppleMusicChromeMetrics.tabOffset(48.dp))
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
    fun solidFallbackChromeHasThemeAwareContrast() {
        fun contrast(a: Color,b: Color):Float {
            val x=a.luminance();val y=b.luminance()
            return (maxOf(x,y)+.05f)/(minOf(x,y)+.05f)
        }
        for(dark in listOf(true,false)) {
            val palette=appleMusicChromePalette(dark)
            assertEquals(if(dark) Color(0xFF262628) else Color(0xFFF5F5F7),palette.surface)
            assertTrue(contrast(palette.label,palette.surface)>=4.5f)
            assertTrue(contrast(palette.secondary,palette.surface)>=4.5f)
            assertTrue(contrast(ariaAccentColor(dark),palette.surface)>=4.5f)
        }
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
