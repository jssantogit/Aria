package com.music.aria.ui.screens

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Root page title glyphs share the same screen Y as the top-floating
 * Home/Library/Explore actions. The Android host passes a safe content inset
 * that already clears those circles; the root title intentionally rises
 * 52dp into their band. Each screen subtracts its own Text's inner top padding
 * (Home 8dp, Library 4dp, Explore 8dp) exactly once.
 *
 * No device-specific status-bar guess and no independent landing-page lifts.
 */
internal fun rootLandingTitleListTopInset(
    safeContentTop: Dp,
    titleInnerTop: Dp,
): Dp = (safeContentTop - 52.dp - titleInnerTop).coerceAtLeast(0.dp)

/** Root titles deliberately share the Y of floating actions. Reserve their
 * actual 40dp circles, 12dp inter-circle gap and an 8dp text clearance.
 * This is an Aria collision guard, not a claim of recovered Apple padding.
 * A standalone/desktop heading consumes only its ordinary page gutter. */
internal fun rootLandingTitleTrailingInset(
    safeContentTop: Dp, pageGutter: Dp, floatingActions: Int,
): Dp {
    if (safeContentTop <= 0.dp || floatingActions <= 0) return pageGutter
    return pageGutter + 40.dp * floatingActions + 12.dp * (floatingActions - 1) + 8.dp
}
