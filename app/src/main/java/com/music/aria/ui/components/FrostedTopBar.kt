package com.music.aria.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import com.music.aria.ui.icons.PlaylistEditorIcons
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import com.music.aria.R
import com.music.aria.ui.theme.appleMusicKeyColor
import com.music.aria.data.model.Account
import com.music.aria.data.settings.AppSettings
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials
import kotlin.math.roundToInt

/**
 * Base navigation row height, distinct from the real floating-control host.
 * Every screen uses the same measured host and content-clearance geometry;
 * an offset circle must never be drawn outside its parent hit-test bounds.
 */
val TopBarContentHeight = 52.dp

/**
 * Breathing room after the actual BOTTOM of the lowered circular controls,
 * not merely the base row of the top bar.
 */
val TopBarContentGap = 12.dp

/**
 * Home's resting Settings button is the vertical reference for top corner
 * controls throughout the app. Status bar insets stay device-dependent.
 */
internal val HomeFloatingActionRestOffset = NativePageHeaderMetrics.floatingActionsRestOffset

/**
 * Used by full-screen headers without FrostedTopBar. Position their 40dp
 * controls at the same screen Y as the resting Home circles, after the
 * caller has applied the system status bar inset exactly once.
 */
internal fun standaloneTopControlPadding(rowHeight: Dp): Dp =
    (HomeFloatingActionRestOffset.value +
        (TopBarContentHeight.value - rowHeight.value) / 2f).dp

/**
 * How much of each end of the bar is spoken for, so a long title truncates
 * instead of running under what sits there.
 *
 * Only ever consumed through the larger of the two — see the title's padding.
 * They are kept apart rather than collapsed into one number because they
 * describe two different things, and the wordmark is the one that changes when
 * the logo or the Dev badge does.
 */
private val BackInset = 54.dp
private val WordmarkInset = 96.dp
private val ActionsInset = 56.dp

/** Between a filling accessory and the actions pill. */
private val ACCESSORY_GAP = 8.dp

/** What the leading end of the bar needs: a back button, or the wordmark. */
private fun leadingInset(hasBack: Boolean): Dp = if (hasBack) BackInset else WordmarkInset

/**
 * This is the physical hit-test host height. The controls are visually
 * centred in a 52dp navigation row, then shifted toward the large title.
 * A 52dp parent clips hit testing to the old row even while children paint
 * below it. Reserve the entire last circle and the normal content gap.
 */
/**
 * This is the physical hit-test host height. The controls are visually
 * centred in a 52dp navigation row, then shifted toward the large title.
 * A 52dp parent clips hit testing to the old row even while children paint
 * below it. Reserve the entire last circle and the normal content gap.
 */
internal val FloatingTopChromeHostHeight: Dp
    get() = TopBarContentHeight / 2 +
        HomeFloatingActionRestOffset +
        AppleFloatingControlMetrics.libraryDiameter / 2 + TopBarContentGap

/**
 * The host grows downward, but the original 52dp toolbar remains the
 * positioning reference. Keep child Y exactly unchanged while allowing
 * the full circle to participate in pointer hit testing.
 */
internal fun topChromeChildOffset(requestedOffset: Dp): Dp =
    requestedOffset - (FloatingTopChromeHostHeight - TopBarContentHeight) / 2

@Composable
fun topBarHeight(): Dp =
    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + FloatingTopChromeHostHeight

/**
 * Reserve space below the ACTUAL floating controls, not the 52dp layout row
 * from which they are visually offset. Use the shared resting offset and full button bounds; the former
 * 52dp host reserved too little space for the lowered controls.
 *
 * Keep this calculation pure so JVM contracts can enforce it independently
 * of the device's variable status-bar inset.
 */
internal fun floatingTopChromeContentPadding(statusBarInset: Dp): Dp =
    statusBarInset + FloatingTopChromeHostHeight

/** The first unoccluded content Y, measured from the real status-bar inset. */
@Composable
fun topBarContentPadding(): Dp =
    floatingTopChromeContentPadding(
        WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
    )

/**
 * The top bar's content — title, back affordance, actions — over no blur of its
 * own.
 *
 * The app mounts it with [transparentBackdrop] and [artworkPageChrome] on every
 * page, in either material: no full-width pane, just floating circles over the
 * shared top gradient — liquid glass when that is on, the navbar's blur when it
 * is not. The bounded-pane path ([TopBarBlur] underneath, lower hairline, solid
 * fill under Reduce dynamic blur) is kept for previews only.
 *
 * Apple Music behaviour: the big in-list header owns the title at rest;
 * once the list scrolls, the small centered title fades in.
 */
@Composable
fun FrostedTopBar(
    title: String,
    scrolled: Boolean,
    modifier: Modifier = Modifier,
    /** Leaves the whole bar transparent so the page's own top gradient is the backdrop. */
    transparentBackdrop: Boolean = false,
    /** Circular back surface and no collapsing title, for artwork-led pages. */
    artworkPageChrome: Boolean = false,
    /** Source sampled by floating top-bar surfaces when liquid glass is off. */
    backButtonHazeState: HazeState? = null,
    trailingTitle: String? = null,
    onBack: (() -> Unit)? = null,
    refreshing: Boolean = false,
    // A lambda, not a value: the drag changes every frame, and reading it in
    // the caller would recompose the whole app on each one.
    pullFraction: () -> Float = { 0f },
    /**
     * A page control filling the bar from the leading gutter to [actions], on
     * no surface of its own — the Search tab's field, which brings its own.
     * Root tabs have no back button there for it to collide with.
     */
    accessory: (@Composable () -> Unit)? = null,
    /** No empty action capsule on the Home root when its menu lives in the header. */
    showActions: Boolean = true,
    separateActions: Boolean = false,
    /** Displacement from the base row; one resting Y for all screens, Home scrolls. */
    rootActionsOffset: Dp = 0.dp,
    categoryBackButton: Boolean = false,
    backButtonOffset: Dp = 0.dp,
    /** Only Home opts in: other pages retain their own large page headings. */
    showScrolledTitle: Boolean = false,
    /** Settings detail only: reference uses one centered compact title and Back. */
    alwaysShowCenteredTitle: Boolean = false,
    expandedShelfTitle: Boolean = false,
    actions: @Composable () -> Unit = {},
) {
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val reduceMotion by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val useFloatingChrome = artworkPageChrome ||
        (LocalLiquidGlassEnabled.current && isGlassSupported())
    val titleAlpha by animateFloatAsState(
        targetValue = if (scrolled || trailingTitle != null) 1f else 0f,
        animationSpec = tween(GlobalMotionPolicy.duration(GlobalMotionPolicy.headerChromeMillis, reduceMotion)),
        label = "topBarTitleAlpha",
    )
    // Every bounded bar uses the same hairline, whether its pane is blurred or
    // solid. A transparent artwork page has no pane edge for a line to mark.
    val dividerColor by animateColorAsState(
        targetValue = MaterialTheme.colorScheme.outline.copy(
            alpha = when {
                transparentBackdrop -> 0f
                else -> 0.6f
            },
        ),
        animationSpec = tween(GlobalMotionPolicy.duration(GlobalMotionPolicy.headerChromeMillis, reduceMotion)),
        label = "topBarDivider",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (reduceDynamicBlur && !transparentBackdrop) {
                    Modifier.background(MaterialTheme.colorScheme.surface)
                } else Modifier,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(FloatingTopChromeHostHeight)
                .testTag("native-global-floating-chrome-host"),
        ) {
            /* Temporarily hidden: keep the scrolling center-title implementation
             * intact so it can be restored without rebuilding its transitions.
             *
            // Artwork pages keep their large in-page heading and never create a
            // duplicate title in the status bar, including in accessibility.
            if (!artworkPageChrome) {
                AnimatedContent(
                    targetState = trailingTitle,
                    transitionSpec = {
                        (fadeIn(animationSpec = tween(260)) + slideInHorizontally(animationSpec = tween(260)) { it / 3 }) togetherWith
                            (fadeOut(animationSpec = tween(200)) + slideOutHorizontally(animationSpec = tween(200)) { -it / 3 })
                    },
                    label = "topBarTitleAnimation",
                    modifier = Modifier
                        .align(Alignment.Center)
                        // Reserve room for whatever flanks the title — and reserve
                        // the *same* room on both sides. Equal is the whole point:
                        // the title is centered within this padded box, so an inset
                        // that differs end to end moves it off the bar's centre by
                        // half that difference. Reserving what each side actually
                        // needs (96dp for the wordmark, 56dp for the actions) put
                        // every root tab's title 20dp right of centre, which is
                        // visible against a status bar clock that is not.
                        .padding(horizontal = max(leadingInset(onBack != null), ActionsInset))
                        .fillMaxWidth()
                        .graphicsLayer { alpha = titleAlpha },
                ) { trailing ->
                    if (trailing != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = NativeTypographyMetrics.semibold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = trailing,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = NativeTypographyMetrics.medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    } else {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
             */
            var actionsWidth by remember(showActions, expandedShelfTitle) { mutableStateOf(0) }
            if (alwaysShowCenteredTitle || expandedShelfTitle) {
                val margin = if (expandedShelfTitle) with(LocalDensity.current) {
                    max(64.dp, actionsWidth.toDp() + 6.dp)
                } else 64.dp
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center)
                        .padding(horizontal = margin)
                        .offset(y = topChromeChildOffset(backButtonOffset))
                        .testTag(if (expandedShelfTitle) "native-shelf-centered-title" else "native-settings-centered-title"),
                )
            } else if (showScrolledTitle && scrolled) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = NativeTypographyMetrics.semibold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(y = topChromeChildOffset(0.dp))
                        .padding(horizontal = max(leadingInset(false), ActionsInset))
                        .offset(y = topChromeChildOffset(0.dp))
                        .graphicsLayer { alpha = titleAlpha }
                        .testTag("home-compact-title"),
                )
            }
            // On a pushed page the back affordance is always visible, since
            // there is no large in-list header to fall back on.
            if (onBack != null) {
                if (useFloatingChrome) {
                    ArtworkPageBackButton(
                        onClick = onBack,
                        hazeState = backButtonHazeState,
                        isCategory = categoryBackButton,
                        // Navigation and all floating actions now draw the same
                        // 40dp circle; route offsets and hit targets stay intact.
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = BAR_GUTTER)
                            .offset(y = topChromeChildOffset(backButtonOffset)),
                    )
                } else {
                    // Preserve the old 48dp accessible hit target in this
                    // flat/legacy toolbar path, without a Material 3 button.
                    IconSilhouettePressButton(
                        onClick = onBack,
                        reducedMotion = reduceMotion,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .offset(y = topChromeChildOffset(0.dp))
                            .padding(start = 4.dp)
                            .offset(y = topChromeChildOffset(0.dp))
                            .size(48.dp)
                            .clip(CircleShape)
                            .testTag("native-flat-topbar-back"),
                    ) {
                        Icon(
                            artworkPageBackIcon(),
                            contentDescription = stringResource(R.string.back),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
            // No wordmark at the leading end: the root tabs carry it above
            // their large heading instead (LargePageTitle in :sharedUi).
            // The accessory takes everything from the leading gutter up to the
            // actions, which keep their own width at the trailing end.
            // The Search capsule itself has the measured 20dp page gutter.
            // Keep the other floating actions at their own existing inset.
            val edge = if (useFloatingChrome && accessory != null) NativeVisualMetrics.pageInset
                else if (useFloatingChrome) BAR_GUTTER else 4.dp
            if (showActions || accessory != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .then(if (expandedShelfTitle) Modifier.onSizeChanged { actionsWidth = it.width } else Modifier)
                        .offset(y = topChromeChildOffset(rootActionsOffset))
                        .then(if (accessory != null) Modifier.fillMaxWidth().padding(start = edge) else Modifier)
                        .padding(end = edge),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (accessory != null) {
                        Box(Modifier.weight(1f)) { accessory() }
                        if (showActions) Spacer(Modifier.width(ACCESSORY_GAP))
                    }
                    if (showActions) {
                        if (useFloatingChrome) {
                            if (separateActions) {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { actions() }
                            } else {
                                ArtworkPageActions(
                                    hazeState = backButtonHazeState,
                                    // Root tabs share this top bar while their action
                                    // counts change. Do not spring its measured width.
                                    animateResize = shouldAnimateTopBarActionResize(
                                        hasBackButton = onBack != null,
                                        reducedMotion = reduceMotion,
                                    ),
                                    content = actions,
                                )
                            }
                        } else {
                            actions()
                        }
                    }
                }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
        RefreshPuck(refreshing = refreshing, pullFraction = pullFraction, reduceMotion = reduceMotion)
    }
}

/** The same authored back glyph is used in every Android toolbar branch. */
internal fun artworkPageBackIcon() = PlaylistEditorIcons.Back

/**
 * One visually identical 40dp back surface across Library, Downloads, recent
 * additions, artist/album detail, Home and Explore. Preserve Android's
 * accessible click target and the route-specific back action.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
internal fun ArtworkPageBackButton(
    onClick: () -> Unit,
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
    isCategory: Boolean = false,
) {
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val useLiquidGlass = LocalLiquidGlassEnabled.current && isGlassSupported()
    val contentColor = if (useLiquidGlass && !reduceDynamicBlur) {
        glassContentColor()
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    FloatingLibraryTopBarCircle(hazeState = hazeState, modifier = modifier) {
        NativeToolbarIconButton(
            onClick = onClick,
            modifier = Modifier.testTag(
                if (isCategory) "apple-category-back-button" else "apple-toolbar-back-button",
            ),
        ) {
            Icon(
                artworkPageBackIcon(),
                contentDescription = stringResource(R.string.back),
                tint = contentColor,
            )
        }
    }
}

/**
 * One Library floating-circle compositor for back, sources, filters and more.
 * The am-descomp More Options chain supplies 40dp as a modifier input only;
 * rendered runtime touch bounds remain unverified.
 */
@Composable
internal fun FloatingLibraryTopBarCircle(
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(AppleFloatingControlMetrics.libraryDiameter)
            .then(artworkPageSurface(shape = CircleShape, hazeState = hazeState))
            .testTag("apple-library-floating-circle"),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * Settings opens a contextual plate, not a held-item selection. Keep the
 * original glass circle and icon but never draw an extra white ring while
 * its popup is expanded. Shared by root and pushed-screen ⋮ launchers.
 */
@Suppress("UNUSED_PARAMETER")
internal fun appleSettingsLauncherOutline(expanded: Boolean): Color? = null

/**
 * Root Explore and Library share this compact Apple-style menu.
 *
 * am-descomp/docs/components/overflow-menu.md confirms a dark rounded popup
 * anchored near the top-right, but leaves exact dimensions and placement
 * unknown. The compact 180dp width, 17dp corner radius and 38dp offset are
 * screenshot-guided Bitchord values, not recovered Apple constants.
 *
 * Only Settings is exposed: Edit Pins remains blocked by am-descomp #1 and
 * account actions are intentionally not copied.
 */
@Composable
internal fun AppleRootSettingsOverflow(
    hazeState: HazeState?,
    description: String,
    expanded: Boolean,
    onOpen: () -> Unit,
) {
    // The root launcher is deliberately only a launcher. Its menu is hosted
    // by MainActivity in the same full-screen FrostedMenuPanel as artist pages,
    // preserving the correct haze sampling, scrim and positioning.
    FloatingLibraryTopBarCircle(hazeState) {
        NativeToolbarIconButton(
            onClick = onOpen,
            modifier = Modifier.size(AppleFloatingControlMetrics.toolbarDiameter)
                .then(appleSettingsLauncherOutline(expanded)?.let {
                    Modifier.border(1.5.dp, it, CircleShape)
                } ?: Modifier)
                .testTag("apple-root-settings-launcher"),
        ) {
            Icon(
                imageVector = PlaylistEditorIcons.More,
                contentDescription = description,
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** Historic top-to-popup 54dp = a 40dp button plus 14dp of clear space. */
internal val APPLE_SETTINGS_POPUP_OFFSET = 54.dp

/** Reuse the same bounded, direction-aware positioning as native compact menus. */
internal fun settingsPopupPosition(
    anchorBounds: IntRect,
    popupSize: IntSize,
    windowSize: IntSize,
    direction: LayoutDirection,
    gapPx: Int,
): IntOffset = compactOverflowPopupPosition(
    anchorBounds, popupSize, windowSize, direction, gapPx,
)

/**
 * One shared menu across root tabs and pushed screens: the same compact
 * Settings action, not a per-screen fake account shortcut.
 * The 180dp/17dp/38dp measurements are screenshot-calibrated Bitchord
 * approximations; REA confirms popup content/placement class, not exact size.
 */
/** One-action Settings menus are narrower and shorter than multi-action plates.
 * All root/pushed-screen ⋯ launchers consume these same visual tokens. */
internal val APPLE_SETTINGS_SINGLE_ACTION_WIDTH = 200.dp
internal const val APPLE_SETTINGS_SINGLE_ACTION_USES_LARGE_ROWS = false

@Composable
private fun AppleSettingsPopup(
    expanded: Boolean,
    hazeState: HazeState?,
    onDismiss: () -> Unit,
    onSettings: () -> Unit,
) {
    // The root ⋯ has no private presentation anymore. A single compact card
    // provides the same neutral surface, geometry, anchored animation, action
    // spacing and outside/back dismissal used by other overflow launchers.
    NativeToolbarOverflowMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        NativeCompactMenuItem(
            label = stringResource(R.string.settings),
            icon = Icons.Rounded.Settings,
            onClick = onSettings,
        )
    }
}

/**
 * Independent circular surfaces for top-bar icon actions across all routes.
 *
 * All icon-only floating controls use the same 40dp Bitchord diameter as
 * Library's reference-backed More Options control. The source supports the
 * Library 40dp modifier, while app-wide parity is the user's product decision.
 *
 * Each direct action is measured on its own before a separate surface is
 * subcomposed behind it. Text badges keep their existing width and do not
 * become fake circular buttons. Menus, callbacks and content remain untouched.
 */
/**
 * Root section tabs share one persistent top bar while their controls change.
 * A measured-width spring would animate the toolbar independently from the
 * stationary content transition, producing apparent sideways wobble.
 * Pushed pages can retain their own resize effect. Reduced Motion is instant.
 */
internal fun shouldAnimateTopBarActionResize(
    hasBackButton: Boolean,
    reducedMotion: Boolean,
): Boolean = hasBackButton && !reducedMotion

@Composable
internal fun ArtworkPageActions(
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
    animateResize: Boolean = true,
    content: @Composable () -> Unit,
) {
    val circleSize = AppleFloatingControlMetrics.toolbarDiameter
    val gap = AppleFloatingControlMetrics.preferredGap
    val reduceMotion by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    SubcomposeLayout(
        modifier = modifier.then(
            if (!animateResize || reduceMotion) Modifier
            else Modifier.animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        ),
    ) { constraints ->
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val children = subcompose("actions", content).map { it.measure(childConstraints) }
        val diameter = circleSize.roundToPx()
        val gapPx = gap.roundToPx()
        val minIconBounds = AppleFloatingControlMetrics.libraryDiameter.roundToPx()
        // Material3 IconButton commonly measures 48dp for accessibility.
        // Accept its larger measured slot, but paint only a 40dp circle.
        val maxIconBounds = maxOf(
            diameter + 4.dp.roundToPx(),
            AppleFloatingControlMetrics.minimumActionTouchTarget.roundToPx(),
        )
        val surfaces = children.mapIndexed { index, child ->
            // Only genuine icon-sized slots receive a surface. Compact
            // informational badges and collapsed animations are not buttons.
            if (child.width < minIconBounds || child.height < minIconBounds ||
                child.width > maxIconBounds || child.height > maxIconBounds) null
            else subcompose("circle:$index") {
                Box(
                    Modifier.size(circleSize)
                        .then(artworkPageSurface(shape = CircleShape, hazeState = hazeState))
                        .testTag("apple-toolbar-action-circle"),
                )
            }.first().measure(Constraints.fixed(diameter, diameter))
        }
        val widths = children.indices.map { index ->
            maxOf(children[index].width, surfaces[index]?.width ?: 0)
        }
        val visibleIndices = children.indices.filter { index ->
            children[index].width > 0 && children[index].height > 0
        }
        val fittedGapPx = fittingToolbarActionGapPx(
            itemWidths = visibleIndices.map { widths[it] },
            availableWidthPx = constraints.maxWidth,
            preferredGapPx = gapPx,
        )
        val naturalWidth = visibleIndices.sumOf { widths[it] } +
            fittedGapPx * (visibleIndices.size - 1).coerceAtLeast(0)
        val naturalHeight = (visibleIndices.maxOfOrNull { index ->
            maxOf(children[index].height, surfaces[index]?.height ?: 0)
        } ?: 0)
        val width = naturalWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = naturalHeight.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            var x = 0
            visibleIndices.forEachIndexed { order, index ->
                if (order > 0) x += fittedGapPx
                val child = children[index]
                val slotWidth = widths[index]
                surfaces[index]?.let { surface ->
                    surface.placeRelative(x + (slotWidth - surface.width) / 2, (height - surface.height) / 2)
                }
                child.placeRelative(x + (slotWidth - child.width) / 2, (height - child.height) / 2)
                x += slotWidth
            }
        }
    }
}

/** The navbar's exact material choice, reusable by every floating top control. */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
private fun artworkPageSurface(
    shape: CornerBasedShape,
    hazeState: HazeState?,
): Modifier {
    val chrome = appleMusicChromePalette(MaterialTheme.colorScheme.background.luminance() < .5f)
    val container = chrome.surface
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val useLiquidGlass = LocalLiquidGlassEnabled.current && isGlassSupported()

    return Modifier
        .clip(shape)
        .then(
            when {
                useLiquidGlass -> Modifier.liquidGlass(shape)
                reduceDynamicBlur || hazeState == null -> Modifier.background(container)
                else -> Modifier.optimizedHazeEffect(
                    state = hazeState,
                    style = HazeMaterials.regular(container),
                )
            },
        )
        // Keep the same explicit hairline as FloatingBottomBar. Liquid glass
        // also has its refractive highlight, but the navbar retains this edge
        // so these surfaces do as well.
        .border(if (useLiquidGlass) GLASS_EDGE_WIDTH else 0.5.dp,
            if (useLiquidGlass) GLASS_EDGE_COLOR else chrome.stroke, shape)
}

/**
 * Shared Settings overflow on every pushed screen and root outside the special
 * Library chrome. Old account-photo entry is intentionally retired: ⋮ opens a
 * small popup and Settings remains the existing destination. Account switching
 * stays available from Settings, not by a hidden gesture on a different glyph.
 *
 * Keep the legacy parameters for callers while the toolbar routes are unified.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun TopBarAccountButton(
    account: Account?,
    onClick: () -> Unit,
    onSwipeProfile: ((forward: Boolean) -> Boolean)? = null,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    /** MainActivity provides the artist-style frosted settings overlay. */
    hostedExpanded: Boolean? = null,
    onShowHostedMenu: (() -> Unit)? = null,
) {
    var localExpanded by remember { mutableStateOf(false) }
    val expanded = hostedExpanded ?: localExpanded
    Box(modifier = modifier) {
        NativeToolbarIconButton(
            onClick = {
                if (onShowHostedMenu != null) onShowHostedMenu()
                else localExpanded = true
            },
            modifier = Modifier.size(AppleFloatingControlMetrics.toolbarDiameter)
                .then(appleSettingsLauncherOutline(expanded)?.let {
                    Modifier.border(1.5.dp, it, CircleShape)
                } ?: Modifier)
                .testTag("apple-global-more-options"),
        ) {
            Icon(
                imageVector = PlaylistEditorIcons.More,
                contentDescription = stringResource(R.string.more),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(AppleFloatingControlMetrics.toolbarGlyphSize),
            )
        }
        // Only legacy callers retain a local compact popup. App root routes
        // always use the same full-screen frosted host as the artist page.
        if (onShowHostedMenu == null) {
            AppleSettingsPopup(
                expanded = expanded,
                hazeState = hazeState,
                onDismiss = { localExpanded = false },
                onSettings = {
                    localExpanded = false
                    onClick()
                },
            )
        }
    }
}

/**
 * Shared refresh puck in Home, Explore, Library and other frosted-bar routes.
 *
 * Its drag position is still derived from pullFraction in graphicsLayer,
 * avoiding full app recomposition for each pointer frame. A *completed*
 * refresh gets a bounded, alpha-only 400ms exit. This adapts the traced
 * conditional Loader.c exit, not an assertion that Apple's pull puck
 * itself has the same animator (am-descomp docs/motion/home-and-content.md).
 *
 * No exit animation is played for a cancelled pull. Reduce animations hides
 * the puck immediately. Nothing in this layer delays loaded page content.
 */
@Composable
internal fun RefreshPuck(
    refreshing: Boolean,
    pullFraction: () -> Float,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val currentFraction by rememberUpdatedState(pullFraction)
    val pulling by remember { derivedStateOf { currentFraction() > 0f } }

    // Keep the visual composed while a real refresh's exit is running.
    // A cancelled drag never sets refreshWasRunning, so it simply retracts.
    var refreshWasRunning by remember { mutableStateOf(refreshing) }
    var exiting by remember { mutableStateOf(false) }
    val exitAlpha = remember { Animatable(1f) }
    val finishing = !refreshing && refreshWasRunning

    LaunchedEffect(refreshing, reduceMotion) {
        if (refreshing) {
            refreshWasRunning = true
            exiting = false
            exitAlpha.snapTo(1f)
        } else if (refreshWasRunning) {
            exiting = true
            if (reduceMotion) {
                exitAlpha.snapTo(0f)
            } else {
                exitAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = GlobalMotionPolicy.duration(
                            GlobalMotionPolicy.loaderExitMillis, reduced = false,
                        ),
                        // The reference uses a DecelerateInterpolator with an
                        // unverified factor; this is a controlled approximation.
                        easing = LinearOutSlowInEasing,
                    ),
                )
            }
            exiting = false
            refreshWasRunning = false
        }
    }

    val fading = finishing || exiting
    if (!GlobalMotionPolicy.keepRefreshPuckVisible(
            refreshing = refreshing,
            pulling = pulling,
            completedRefreshExit = fading,
            reduced = reduceMotion,
        )
    ) return

    val travel = with(LocalDensity.current) { (PUCK_REST + PUCK_SIZE).toPx() }
    Box(
        modifier = modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minHeight = 0))
                layout(placeable.width, 0) { placeable.place(0, 0) }
            }
            .fillMaxWidth()
            .height(PUCK_REST + PUCK_SIZE + PUCK_OVERSHOOT + 12.dp)
            .clipToBounds(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    val f = if (fading) 1f else currentFraction().coerceIn(0f, 2f)
                    // Preserve the puck's rest position during the exit, even
                    // though the pull state has already snapped back to zero.
                    val eased = if (f <= 1f) f else 1f + (f - 1f) * 0.35f
                    translationY = travel * eased - PUCK_SIZE.toPx()
                    val dragAlpha = if (fading) 1f else (f * 3f).coerceAtMost(1f)
                    alpha = dragAlpha * if (fading) exitAlpha.value else 1f
                }
                .shadow(6.dp, CircleShape)
                .size(PUCK_SIZE)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                .testTag("apple-refresh-puck"),
            contentAlignment = Alignment.Center,
        ) {
            val indicatorModifier = Modifier.size(22.dp)
            if (GlobalMotionPolicy.indeterminateRefreshEnabled(refreshing || fading, reduceMotion)) {
                CircularProgressIndicator(
                    modifier = indicatorModifier,
                    color = refreshPuckProgressTint(),
                    strokeWidth = 2.5.dp,
                    strokeCap = StrokeCap.Round,
                )
            } else {
                CircularProgressIndicator(
                    progress = {
                        if (refreshing || fading) 0.8f
                        else (currentFraction() * 0.8f).coerceIn(0f, 0.8f)
                    },
                    modifier = indicatorModifier
                        .graphicsLayer {
                            rotationZ = GlobalMotionPolicy.refreshPuckRotationDegrees(
                                currentFraction(), reduced = reduceMotion,
                            )
                        }
                        .clearAndSetSemantics {
                            // The 80% arc represents a loading/drag affordance,
                            // NOT measured progress of the network request.
                            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                        },
                    color = refreshPuckProgressTint(),
                    trackColor = Color.Transparent,
                    strokeWidth = 2.5.dp,
                    strokeCap = StrokeCap.Round,
                    gapSize = 0.dp,
                )
            }
        }
    }
}

/** Active refresh affordance follows the theme-specific Apple Music key color. */
@Composable
internal fun refreshPuckProgressTint(): Color = appleMusicKeyColor()

private val PUCK_SIZE = 40.dp

/** How far below the bar's edge the puck rests while a refresh runs. */
private val PUCK_REST = 16.dp

/** Headroom for the damped travel past the threshold. */
private val PUCK_OVERSHOOT = 20.dp

/**
 * The account photo's diameter.
 *
 * Smaller than an icon's 24dp box: a filled circle carries more weight than a
 * glyph does, and at 24 it sat heavier in the bar than the wordmark opposite it.
 */
private val AVATAR_SIZE = 28.dp
