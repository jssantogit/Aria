package com.music.aria.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.aria.ui.theme.ariaAccentColor

/**
 * Visual roles for Aria's native redesign. Values are documentary 7.1 Android
 * reference tokens when linked, not a claim of runtime equality. Retain
 * Aria's own accent, original assets, routes and service behavior.
 */
internal object NativeVisualMetrics {
    val pageInset = 20.dp
    val settingsContentInset = 15.dp
    val settingsRowHorizontalInset = 20.dp
    val settingsRowVerticalInset = settingsContentInset
    val minimumTouchTarget = 48.dp
    val settingsGroupRadius = 14.dp
    val settingsRowHeight = 66.dp
    val settingsControlRowVerticalInset = (settingsRowHeight - minimumTouchTarget) / 2
    // Compact heading is a design choice for this new Aria-only page.
    val settingsHeaderHeight = 56.dp
    val separatorThickness = 0.5.dp
    val switchWidth = 52.dp
    val switchHeight = 32.dp
    val switchInset = 4.dp
    // 1635 observed OFF center ≈16dp from the leading edge; ON center ≈36dp.
    val switchOffInset = 8.dp
    val switchOffThumb = 16.dp
    val switchOnThumb = 24.dp
    val switchBorder = 2.dp
    // Compose selector (1635 I4h/P2h/M2h), distinct from a checkmark.
    val settingsRadioDiameter = 20.dp
    val settingsRadioStroke = 2.dp
    val settingsRadioDot = 10.dp
    val navigationHeight = 62.dp
    val navigationIcon = 30.dp
    val navigationLabel = 11.sp
    val miniPlayerHeight = 48.dp
    val miniPlayerArtwork = 30.dp
}

/**
 * Pure painted indicator; its containing SettingsRow owns the only
 * interactive semantics, checked state and action. No duplicate toggle.
 * Start/End respect the active layout direction.
 */
@Composable
internal fun NativeSettingsSwitchIndicator(checked: Boolean, modifier: Modifier = Modifier) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val accent = ariaAccentColor()
    // 7.1 observed dark OFF uses a white 16dp thumb and secondaryFill
    // over the current surface, not a disabled-looking grey thumb.
    val offTrack = Color(0x29787880)
    val offBorder = if (dark) Color.Transparent else Color(0xFFC8C8CC)
    val thumb = Color.White
    Box(
        modifier.size(NativeVisualMetrics.switchWidth, NativeVisualMetrics.switchHeight)
            .background(if (checked) accent else offTrack, CircleShape)
            .border(if (checked) NativeVisualMetrics.switchBorder else 0.5.dp,
                if (checked) accent else offBorder, CircleShape)
            .padding(horizontal = if (checked) NativeVisualMetrics.switchInset else NativeVisualMetrics.switchOffInset),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(if (checked) NativeVisualMetrics.switchOnThumb else NativeVisualMetrics.switchOffThumb)
            .background(thumb, CircleShape)
            .then(if (!dark && !checked) Modifier.border(0.5.dp,Color(0xFFB8B8BD),CircleShape) else Modifier))
    }
}

/** Interactive native toggle; the painted geometry has a full 48dp touch target.
 * Existing settings may also allow tapping the surrounding row. Keep the same
 * callback for both targets, and preserve checked/disabled accessibility. */
@Composable
internal fun NativeSettingsToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier.size(NativeVisualMetrics.switchWidth,NativeVisualMetrics.minimumTouchTarget)
            .toggleable(value=checked,enabled=enabled,role=Role.Switch,onValueChange=onCheckedChange)
            .alpha(if(enabled) 1f else 0.45f),
        contentAlignment=Alignment.Center,
    ) {
        NativeSettingsSwitchIndicator(checked=checked)
    }
}


/** Visual only: the enclosing selectable row owns RadioButton semantics and touch. */
@Composable
internal fun NativeSettingsRadioIndicator(selected: Boolean, modifier: Modifier = Modifier) {
    val tint = if (selected) ariaAccentColor() else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .65f)
    Box(modifier.size(NativeVisualMetrics.settingsRadioDiameter)
        .border(NativeVisualMetrics.settingsRadioStroke, tint, CircleShape),
        contentAlignment = Alignment.Center) {
        if (selected) {
            Box(Modifier.size(NativeVisualMetrics.settingsRadioDot).background(tint, CircleShape))
        }
    }
}
