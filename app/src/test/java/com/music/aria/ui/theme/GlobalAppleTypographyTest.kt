package com.music.aria.ui.theme

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.TextStyle
import com.music.aria.ui.components.AppleTextRoles
import com.music.aria.ui.components.NativeTypographyMetrics
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Test

/** Cross-screen typography contract, informed by am-descomp's focused Android XML evidence. */
class GlobalAppleTypographyTest {
    @Test fun commonTextRolesFollowOneSFProBasedScale() {
        assertEquals(SFProDisplay, AriaTypography.titleMedium.fontFamily)
        assertEquals(SFProDisplay, AriaTypography.bodyLarge.fontFamily)
        assertEquals(SFProDisplay, AriaTypography.labelLarge.fontFamily)
        assertEquals(28.sp, AriaTypography.headlineLarge.fontSize)
        assertEquals(20.sp, AriaTypography.headlineMedium.fontSize)
        assertEquals(17.sp, AriaTypography.titleMedium.fontSize)
        assertEquals(17.sp, AriaTypography.bodyLarge.fontSize)
        assertEquals(FontWeight.W700, AriaTypography.headlineLarge.fontWeight)
    }

    @Test fun sizeDependentTrackingAndRelativeLeadingAreGlobal() {
        assertEquals(FontWeight(510), AriaTypography.labelSmall.fontWeight)
        assertEquals(FontWeight(590), AriaTypography.titleMedium.fontWeight)
        assertEquals(-52f/2048f,NativeTypographyMetrics.trackingEm(17f),0.000001f)
        assertEquals((-52f+2f)/2048f,NativeTypographyMetrics.trackingEm(18f),0.000001f)
        assertEquals(82f/2048f,NativeTypographyMetrics.trackingEm(1f),0.000001f)
        assertEquals(0f,NativeTypographyMetrics.trackingEm(200f),0.000001f)
        assertEquals(NativeTypographyMetrics.trackingEm(17f).em,AriaTypography.bodyLarge.letterSpacing)
        assertEquals(NativeTypographyMetrics.leading,AriaTypography.titleMedium.lineHeight)
        assertEquals(NativeTypographyMetrics.trackingEm(36f).em,
            AppleTextRoles.libraryLandingTitle(AriaTypography.headlineLarge).letterSpacing)
    }

    @Test fun sharedTextRolesReuseTheGlobalThemeWithoutHardcodedDuplicatedInputs() {
        val body = AriaTypography.bodyMedium
        val category = AriaTypography.bodyLarge
        // Ordinary fields and library category names must follow the one theme
        // scale. The root Library title remains a deliberate 36sp role.
        assertEquals(body, AppleTextRoles.formInput(body))
        assertEquals(category, AppleTextRoles.categoryLabel(category))
        assertEquals(36.sp, AppleTextRoles.libraryLandingTitle(
            AriaTypography.headlineLarge,
        ).fontSize)
        assertEquals(FontWeight.W700, AppleTextRoles.libraryLandingTitle(
            AriaTypography.headlineLarge,
        ).fontWeight)
    }
}
