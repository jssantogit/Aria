package com.music.aria.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import dev.chrisbanes.haze.HazeState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import com.music.aria.ui.icons.PlaylistEditorIcons
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.PopupPositionProvider
import com.music.aria.ui.LocalReduceAnimations

/** Popups must not cover the control that opened them.
 *
 * Prefer directly below with the configured gap; if that would clip the
 * content, prefer above. The fallback for menus taller than either side
 * pins content to the top, keeping all possible options within the window.
 * End alignment mirrors in RTL and is clamped at both horizontal edges.
 */
fun compactOverflowPopupPosition(
    anchorBounds: IntRect,
    popupSize: IntSize,
    windowSize: IntSize,
    layoutDirection: LayoutDirection,
    gapPx: Int,
): IntOffset {
    val gap = gapPx.coerceAtLeast(0)
    val x = when (layoutDirection) {
        LayoutDirection.Ltr -> anchorBounds.right - popupSize.width
        LayoutDirection.Rtl -> anchorBounds.left
    }.coerceIn(0, (windowSize.width - popupSize.width).coerceAtLeast(0))
    val below = anchorBounds.bottom + gap
    val above = anchorBounds.top - popupSize.height - gap
    val y = when {
        below + popupSize.height <= windowSize.height -> below
        above >= 0 -> above
        else -> 0
    }.coerceIn(0, (windowSize.height - popupSize.height).coerceAtLeast(0))
    return IntOffset(x, y)
}

/** Keep exiting menu rows visible for the fade, but no longer actionable. */
private val LocalNativeCompactMenuActionsEnabled = compositionLocalOf { true }

/** One tap consumes the whole popup's action gate before its dismiss animation. */
private class NativeCompactMenuActionGate {
    var consumed by mutableStateOf(false)
        private set

    fun consumeOnce(): Boolean {
        if (consumed) return false
        consumed = true
        return true
    }

    fun close() { consumed = true }
    fun reset() { consumed = false }
}

private val LocalNativeCompactMenuActionGate =
    compositionLocalOf<NativeCompactMenuActionGate?> { null }

private val LocalNativeCompactHomePlateStyle = compositionLocalOf { false }
/** Opt in only for navigation popovers and catalog sheets. */
val LocalLeadingMenuIcons = compositionLocalOf { false }
private val LocalNativeCompactRows = compositionLocalOf { false }

/** Shared Android page capture; Dialog/Popup subcompositions inherit the live source. */
val LocalNeutralOverlayHazeState = compositionLocalOf<HazeState?> { null }
/** Separate from reduced motion: accessibility may request fully solid cards. */
val LocalNeutralOverlayReducedBlur = compositionLocalOf { true }

internal fun nativeNeutralOverlayCanBlur(hazeAvailable: Boolean, reduceBlur: Boolean): Boolean =
    hazeAvailable && !reduceBlur

/** Keep the familiar compact button menu unless the creator opts into the held plate. */
internal fun nativeCompactMenuRowHeightDp(homePlateStyle: Boolean, compactRows: Boolean = false): Int =
    if (compactRows) 46 else if (homePlateStyle) 62 else 54

internal fun nativeCompactMenuCornerRadiusDp(homePlateStyle: Boolean): Int =
    if (homePlateStyle) 16 else 18

/**
 * The Library's native filter is the canonical plate for compact popups,
 * including ⋯ actions and selection. Artwork colors may influence the PAGE,
 * never the command plate: one neutral opaque material prevents legibility
 * failures on green/purple/blue artwork washes.
 *
 * ArtworkElevation remains an accepted argument to preserve callers while
 * deliberately removing palette-specific menu surfaces.
 */
@Suppress("UNUSED_PARAMETER")
fun nativeCompactPlateColor(isDark: Boolean, artworkElevation: Color?): Color =
    if (isDark) Color(0xFF29292D) else Color(0xFFF5F5F7)

/** Show enough of the actual page to preserve context while the plate lifts. */
fun nativeCompactMenuScrimAlpha(isDark: Boolean): Float =
    if (isDark) 0.28f else 0.22f

/**
 * A soft neutral ambient halo, not a white outline. Shared by source filters,
 * sort filters and the root/row ⋯ popups. No extra outline is introduced.
 */
fun Modifier.nativeCompactMenuLiftShadow(isDark: Boolean, shape: Shape): Modifier =
    shadow(
        elevation = 24.dp,
        shape = shape,
        clip = false,
        ambientColor = if (isDark) Color(0xFF51505B).copy(alpha = 0.27f)
            else Color.Black.copy(alpha = 0.15f),
        spotColor = Color.Black.copy(alpha = if (isDark) 0.75f else 0.25f),
    )

/**
 * One compact popup surface for Home/Explore and the playlist editor.
 *
 * The am-descomp reference confirms a dark rounded popup near the upper-right
 * controls, but does NOT establish its placement, dimensions or interpolator.
 * This is an explicit BitChord adaptation: a 12dp anchor gap, readable rows
 * and a restrained top-right fade/scale (disabled for reduced motion).
 *
 * Keep the Popup composed through the exit transition so it can actually
 * animate when the caller dismisses it (unlike removing a DropdownMenu in one
 * frame). Outside tap and Back remain owned by the Popup.
 */
@Composable
fun NativeCompactOverflowMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    maxContentHeight: Dp? = null,
    /** Narrow launcher menus should match the top-bar Settings plate. */
    minMenuWidth: Dp = 208.dp,
    maxMenuWidth: Dp = 320.dp,
    /** All overflow menus use the same solid, native catalog-source plate. */
    homePlateStyle: Boolean = true,
    /** Only two-option toolbar menus opt into the tighter native plate. */
    compactRows: Boolean = false,
    /** Color from ArtworkPalette.elevated for pages with dynamic cover washes. */
    plateTint: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val visible = remember { MutableTransitionState(false) }
    // Keep the same gate through the exit fade: recreating it at dismiss
    // re-enabled rows held by the old Popup subcomposition.
    val actionGate = remember { NativeCompactMenuActionGate() }
    LaunchedEffect(expanded) {
        if (expanded) actionGate.reset() else actionGate.close()
        visible.targetState = expanded
    }
    val reduceMotion = LocalReduceAnimations.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val plate = nativeCompactPlateColor(isDark, plateTint)
    val hazeState = LocalNeutralOverlayHazeState.current
    val reduceBlur = LocalNeutralOverlayReducedBlur.current
    val duration = if (reduceMotion) 0 else 170
    val exitDuration = if (reduceMotion) 0 else 130
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    val popupPositionProvider = remember(gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset = compactOverflowPopupPosition(
                anchorBounds, popupContentSize, windowSize, layoutDirection, gap,
            )
        }
    }
    if (expanded || visible.currentState || visible.targetState) {
        Popup(
            popupPositionProvider = popupPositionProvider,
            onDismissRequest = {
                actionGate.close()
                onDismissRequest()
            },
            properties = PopupProperties(focusable = true, dismissOnBackPress = true,
                dismissOnClickOutside = true, clippingEnabled = true),
        ) {
            AnimatedVisibility(
                visibleState = visible,
                enter = fadeIn(tween(duration)) + scaleIn(
                    initialScale = 0.95f,
                    transformOrigin = TransformOrigin(1f, 0f),
                    animationSpec = tween(duration, easing = FastOutSlowInEasing),
                ),
                exit = fadeOut(tween(exitDuration)) + scaleOut(
                    targetScale = 0.97f,
                    transformOrigin = TransformOrigin(1f, 0f),
                    animationSpec = tween(exitDuration, easing = FastOutSlowInEasing),
                ),
            ) {
                val plateShape =
                    RoundedCornerShape(nativeCompactMenuCornerRadiusDp(homePlateStyle).dp)
                Surface(
                    modifier = modifier.widthIn(min = minMenuWidth, max = maxMenuWidth)
                        .nativeCompactMenuLiftShadow(isDark, plateShape)
                        .testTag("native-compact-overflow"),
                    shape = plateShape,
                    color = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shadowElevation = 0.dp,
                    // A single solid plate, no Material3 outlined fallback.
                    border = null,
                ) {
                    Box(Modifier.neutralFrostedMaterial(
                        shape = plateShape,
                        neutralColor = plate,
                        hazeState = hazeState,
                        reduceBlur = reduceBlur,
                    ).testTag("native-compact-neutral-material")) {
                    CompositionLocalProvider(
                        LocalNativeCompactMenuActionsEnabled provides expanded,
                        LocalNativeCompactMenuActionGate provides actionGate,
                        LocalNativeCompactHomePlateStyle provides homePlateStyle,
                        LocalNativeCompactRows provides compactRows,
                    ) {
                        // Long lists (e.g. saved remote filters) scroll inside
                        // their bounded popup; short menus keep natural height.
                        val scrollState = rememberScrollState()
                        val scrollModifier = if (maxContentHeight == null) Modifier else
                            Modifier.heightIn(max = maxContentHeight)
                                .verticalScroll(scrollState)
                        Column(
                            modifier = scrollModifier.padding(vertical = if (compactRows) 2.dp else 5.dp),
                            content = content,
                        )
                    }
                    }
                }
            }
        }
    }
}

/**
 * Context menus must respond to a finger without drawing a wide pale
 * rectangle or changing the row's shape/position. A subtle foreground dim is
 * shared with the artist/root frosted menu and native contextual action rows.
 */
fun nativeMenuPressInkAlpha(enabled: Boolean, pressed: Boolean): Float = when {
    !enabled -> 0.4f
    pressed -> 0.72f
    else -> 1f
}

@Composable
fun NativeCompactMenuItem(
    label: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    selected: Boolean? = null,
) {
    val actionGate = LocalNativeCompactMenuActionGate.current
    val actionEnabled = enabled && LocalNativeCompactMenuActionsEnabled.current &&
        (actionGate?.consumed != true)
    val color = if (destructive) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurface
    val pressSource = remember { MutableInteractionSource() }
    val pressed by pressSource.collectIsPressedAsState()
    val ink = color.copy(alpha = nativeMenuPressInkAlpha(enabled, pressed))
    val activate = { if (actionGate?.consumeOnce() != false) onClick() }
    val actionModifier = if (selected != null) {
        Modifier.selectable(
            selected = selected, enabled = actionEnabled,
            role = Role.RadioButton,
            interactionSource = pressSource, indication = null,
            onClick = activate,
        )
    } else {
        Modifier.clickable(
            enabled = actionEnabled, interactionSource = pressSource,
            indication = null, onClick = activate,
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth()
            .then(actionModifier)
            .semantics {
                testTag = "native-compact-menu-item"
                // The gate is read at semantics evaluation time, not only at
                // recomposition: an exiting Popup may retain its old lambda.
                if (!actionEnabled || actionGate?.consumed == true) disabled()
                if (selected != null) this.selected = selected
            }
            .heightIn(min = nativeCompactMenuRowHeightDp(
                LocalNativeCompactHomePlateStyle.current,
                LocalNativeCompactRows.current,
            ).dp)
            .padding(
                horizontal = if (LocalNativeCompactRows.current) 16.dp else if (LocalNativeCompactHomePlateStyle.current) 20.dp else 16.dp,
                vertical = if (LocalNativeCompactRows.current) 5.dp else 10.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val leading = LocalLeadingMenuIcons.current
        if (leading && icon != null) {
            Icon(icon, contentDescription = null, tint = ink,
                modifier = Modifier.size(22.dp).testTag("native-compact-menu-leading-icon"))
        }
        Text(label, modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge, color = ink)
        if (!leading && icon != null) {
            Icon(icon, contentDescription = null, tint = ink,
                modifier = Modifier.size(22.dp).testTag("native-compact-menu-trailing-icon"))
        }
        if (selected == true) {
            Icon(PlaylistEditorIcons.Check, contentDescription = null,
                tint = ink, modifier = Modifier.size(18.dp)
                    .testTag("native-compact-menu-selected-check"))
        }
    }
}

@Composable
fun NativeCompactMenuDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = if (LocalNativeCompactRows.current) 1.dp else 3.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

/** Reuse the documented compact popup rhythm for an anchored held menu. */
@Composable
fun NativeCompactHeldRows(content:@Composable ()->Unit) {
    CompositionLocalProvider(LocalNativeCompactRows provides true) { content() }
}
