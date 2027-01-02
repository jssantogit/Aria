package com.music.aria.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.music.aria.R
import com.music.aria.NativeArtistShareTopBarButton
import com.music.aria.ui.theme.AriaTheme
import com.music.aria.ui.screens.CircleIconButton
import com.music.aria.ui.screens.ActionPill
import com.music.aria.ui.icons.PlaylistEditorIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * Global Apple-style chrome contracts. Profile/settings access is never lost,
 * and multiple top-bar actions must have separate circular surfaces.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class GlobalAppleTopBarChromeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pushedShelfHasOneTitleAtEntryAndAfterScrollAndNoneAfterBack() {
        val active = mutableStateOf(true)
        val scrolled = mutableStateOf(false)
        compose.setContent {
            AriaTheme {
                FrostedTopBar("Lançamentos", scrolled.value, artworkPageChrome = true,
                    expandedShelfTitle = active.value, showActions = false)
            }
        }
        compose.onNodeWithText("Lançamentos").assertExists()
        compose.runOnIdle { scrolled.value = true }
        compose.onNodeWithText("Lançamentos").assertExists()
        compose.runOnIdle { active.value = false }
        compose.onNodeWithText("Lançamentos").assertDoesNotExist()
    }

    @Test fun catalogSheetKeepsHeaderAndDispatchesOneAction() {
        val active = mutableStateOf(true)
        var taps = 0
        compose.setContent {
            AriaTheme {
                if (active.value) CatalogEntitySheet(
                    BrowseTarget(null, "Jazz", "Quartet"), { active.value = false }, null,
                ) {
                    NativeCompactMenuItem("Open", { taps++; active.value = false }, Icons.Rounded.Search)
                }
            }
        }
        compose.onNodeWithText("Jazz").assertExists()
        compose.onNodeWithTag("native-compact-menu-leading-icon", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithTag("native-entity-sheet").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, taps) }
    }

    @Test fun rootAndGlobalOverflowNeverAddAnActiveWhiteOutline() {
        // The root Home and pushed-screen launchers use this same policy.
        // Their existing glass surface already has the shared neutral edge.
        assertEquals(null, appleSettingsLauncherOutline(expanded = false))
        assertEquals(null, appleSettingsLauncherOutline(expanded = true))
    }

    @Test fun toolbarBackUsesSharedNativeVectorInsteadOfGenericMaterialArrow() {
        assertEquals(PlaylistEditorIcons.Back, artworkPageBackIcon())
    }

    @Test fun globalSettingsPopupLeavesVisibleSpaceBelowTheFortyDpButton() {
        // Unlike the old 38dp offset, this cannot overlap the 40dp button.
        assertEquals(54.dp, APPLE_SETTINGS_POPUP_OFFSET)
        assertTrue(APPLE_SETTINGS_POPUP_OFFSET > AppleFloatingControlMetrics.toolbarDiameter)
    }


    @Test fun settingsPopupTracksRealLauncherBelowOrAboveInsteadOfWindowOrigin() {
        val window = IntSize(360, 640)
        val popup = IntSize(180, 104)
        assertEquals(
            IntOffset(140, 150),
            settingsPopupPosition(IntRect(280, 96, 320, 136), popup, window,
                LayoutDirection.Ltr, 14),
        )
        assertEquals(
            IntOffset(140, 392),
            settingsPopupPosition(IntRect(280, 510, 320, 550), popup, window,
                LayoutDirection.Ltr, 14),
        )
        assertEquals(
            IntOffset(30, 150),
            settingsPopupPosition(IntRect(30, 96, 70, 136), popup, window,
                LayoutDirection.Rtl, 14),
        )
    }

    @Test fun rootSettingsUsesSharedExpandableMenuInsteadOfLegacyCapsule() {
        compose.setContent {
            AriaTheme {
                TopBarAccountButton(account = null, onClick = {})
            }
        }
        val res = RuntimeEnvironment.getApplication().resources
        compose.onNodeWithContentDescription(res.getString(R.string.more)).performClick()
        compose.onNodeWithTag("native-compact-overflow", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(res.getString(R.string.settings)).assertExists()
        compose.onNodeWithTag("native-compact-menu-leading-icon", useUnmergedTree = true).assertExists()
    }

    @Test fun accountAvatarBecomesThreeDotSettingsMenu() {
        var enteredSettings = false
        compose.setContent {
            AriaTheme {
                TopBarAccountButton(account = null, onClick = { enteredSettings = true })
            }
        }
        val res = RuntimeEnvironment.getApplication().resources
        compose.onNodeWithContentDescription(res.getString(R.string.more)).performClick()
        compose.onNodeWithText(res.getString(R.string.settings)).performClick()
        compose.runOnIdle { assertTrue(enteredSettings) }
    }

    @Test fun sharedOverflowRemainsMountedDuringCloseTransitionAndThenExits() {
        var settingsOpened = 0
        compose.setContent {
            AriaTheme {
                TopBarAccountButton(account = null, onClick = { settingsOpened++ })
            }
        }
        val res = RuntimeEnvironment.getApplication().resources
        compose.onNodeWithContentDescription(res.getString(R.string.more)).performClick()
        // Popup owns an independent window: its initial composition must
        // complete with Compose's normal auto-advancing clock. We control
        // time only while checking the subsequent *exit* transition.
        compose.onNodeWithTag("native-compact-overflow", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("native-compact-menu-item", useUnmergedTree = true).assertExists()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(res.getString(R.string.settings)).performClick()
        compose.runOnIdle { assertEquals(1, settingsOpened) }
        // The popup used to disappear immediately as soon as expanded=false.
        compose.onNodeWithTag("native-compact-overflow", useUnmergedTree = true).assertExists()
        compose.mainClock.advanceTimeBy(350L)
        compose.onNodeWithTag("native-compact-overflow", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun topBarDisablesSizeSpringsForRootTabsAndReducedMotion() {
        // The host owns the control count. Its policy is deterministic even
        // when Robolectric gives a full-width parent to SubcomposeLayout.
        org.junit.Assert.assertFalse(
            shouldAnimateTopBarActionResize(hasBackButton = false, reducedMotion = false),
        )
        assertTrue(
            shouldAnimateTopBarActionResize(hasBackButton = true, reducedMotion = false),
        )
        org.junit.Assert.assertFalse(
            shouldAnimateTopBarActionResize(hasBackButton = false, reducedMotion = true),
        )
        org.junit.Assert.assertFalse(
            shouldAnimateTopBarActionResize(hasBackButton = true, reducedMotion = true),
        )
    }

    @Test fun globalTopBarActionsHaveIndependentCircleSurfaces() {
        compose.setContent {
            AriaTheme {
                ArtworkPageActions(hazeState = null) {
                    IconButton(onClick = {}) { Icon(Icons.Rounded.Search, contentDescription = "Search") }
                    // AnimatedVisibility and other absent toolbar slots must not
                    // leave an empty glass circle behind.
                    Spacer(Modifier.size(0.dp))
                    // A compact non-icon indicator is not a toolbar action.
                    Spacer(Modifier.size(20.dp))
                    IconButton(onClick = {}) { Icon(Icons.Rounded.Sort, contentDescription = "Sort") }
                }
            }
        }
        val circles = compose.onAllNodesWithTag("apple-toolbar-action-circle", useUnmergedTree = true)
        circles.assertCountEquals(2)
        circles[0].assertWidthIsEqualTo(40.dp)
        circles[1].assertWidthIsEqualTo(40.dp)
        compose.onNodeWithContentDescription("Search").assertExists()
        compose.onNodeWithContentDescription("Sort").assertExists()
    }
    @Test fun threeIconToolbarUsesFullTapTargetsAtNarrowAvailableWidth() {
        compose.setContent {
            AriaTheme {
                ArtworkPageActions(
                    hazeState = null,
                    modifier = Modifier.width(152.dp).testTag("narrow-action-toolbar"),
                ) {
                    listOf("One", "Two", "Three").forEach { label ->
                        IconButton(onClick = {}) {
                            Icon(Icons.Rounded.Sort, contentDescription = label)
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("narrow-action-toolbar", useUnmergedTree = true)
            .assertWidthIsEqualTo(152.dp)
        val circles = compose.onAllNodesWithTag("apple-toolbar-action-circle", useUnmergedTree = true)
        circles.assertCountEquals(3)
        (0..2).forEach { circles[it].assertWidthIsEqualTo(40.dp) }
    }


    @Test fun nativeToolbarTouchRippleIsLimitedToItsFortyDpCircle() {
        compose.setContent {
            AriaTheme {
                Row {
                    FloatingLibraryTopBarCircle(hazeState = null) {
                        NativeToolbarIconButton(
                            onClick = {},
                            modifier = Modifier.testTag("bounded-toolbar-touch"),
                        ) {
                            Icon(Icons.Rounded.Sort, contentDescription = "Ordenar")
                        }
                    }
                    TopBarAccountButton(
                        account = null, onClick = {},
                        hostedExpanded = false, onShowHostedMenu = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("bounded-toolbar-touch", useUnmergedTree = true)
            .assertWidthIsEqualTo(40.dp)
        compose.onNodeWithTag("apple-global-more-options", useUnmergedTree = true)
            .assertWidthIsEqualTo(40.dp)
        compose.onNodeWithTag("apple-library-floating-circle", useUnmergedTree = true)
            .assertWidthIsEqualTo(40.dp)
        compose.onNodeWithContentDescription("Ordenar").assertHasClickAction()
    }

    @Test fun libraryCategoryBackAndActionsDrawEqualFortyDpCircles() {
        var backs = 0
        compose.setContent {
            AriaTheme {
                Row {
                    ArtworkPageBackButton(
                        onClick = { backs++ },
                        hazeState = null,
                        isCategory = true,
                    )
                    FloatingLibraryTopBarCircle(hazeState = null) {
                        IconButton(onClick = {}) {
                            Icon(Icons.Rounded.Sort, contentDescription = "Library sort")
                        }
                    }
                }
            }
        }
        val circles = compose.onAllNodesWithTag("apple-library-floating-circle", useUnmergedTree = true)
        circles.assertCountEquals(2)
        circles[0].assertWidthIsEqualTo(AppleFloatingControlMetrics.libraryDiameter)
        circles[1].assertWidthIsEqualTo(AppleFloatingControlMetrics.libraryDiameter)
        val bounds = circles.fetchSemanticsNodes().map { it.boundsInRoot }
        assertEquals(bounds[0].width, bounds[1].width, 0.1f)
        assertEquals(bounds[0].height, bounds[1].height, 0.1f)
        compose.onNodeWithTag("apple-category-back-button").performClick()
        compose.runOnIdle { assertEquals(1, backs) }
    }

    @Test fun genericBackMatchesGenericActionCircleDiameter() {
        compose.setContent {
            AriaTheme {
                ArtworkPageBackButton(onClick = {}, hazeState = null)
            }
        }
        compose.onNodeWithTag("apple-toolbar-back-button", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("apple-library-floating-circle", useUnmergedTree = true)
            .assertWidthIsEqualTo(40.dp)
    }

    @Test fun pushedDetailBackAndActionsStayAlignedInsideRealFloatingHost() {
        var backClicks = 0
        var actionClicks = 0
        compose.setContent {
            AriaTheme {
                FrostedTopBar(
                    title = "Álbum, artista ou playlist",
                    scrolled = false,
                    artworkPageChrome = true,
                    transparentBackdrop = true,
                    onBack = { backClicks++ },
                    backButtonOffset = HomeFloatingActionRestOffset,
                    rootActionsOffset = HomeFloatingActionRestOffset,
                    separateActions = true,
                    actions = {
                        FloatingLibraryTopBarCircle(hazeState = null) {
                            IconButton(
                                onClick = { actionClicks++ },
                                modifier = Modifier.testTag("test-detail-toolbar-action"),
                            ) {
                                Icon(Icons.Rounded.Search, contentDescription = "Pesquisa do detalhe")
                            }
                        }
                    },
                )
            }
        }
        val host = compose.onNodeWithTag(
            "native-global-floating-chrome-host", useUnmergedTree = true,
        ).fetchSemanticsNode().boundsInRoot
        val back = compose.onNodeWithTag(
            "apple-toolbar-back-button", useUnmergedTree = true,
        ).fetchSemanticsNode().boundsInRoot
        val action = compose.onNodeWithTag(
            "test-detail-toolbar-action", useUnmergedTree = true,
        ).fetchSemanticsNode().boundsInRoot
        assertEquals(back.center.y, action.center.y, 1.5f)
        assertTrue(back.bottom <= host.bottom)
        assertTrue(action.bottom <= host.bottom)
        compose.onNodeWithTag("apple-toolbar-back-button", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("test-detail-toolbar-action", useUnmergedTree = true).performClick()
        compose.runOnIdle {
            assertEquals(1, backClicks)
            assertEquals(1, actionClicks)
        }
    }

    @Test fun reducedMotionMiniLoadingIsIndeterminateToScreenReader() {
        compose.setContent {
            AriaTheme {
                MiniPlayerLoadingIndicator(color = Color.White, size = 22.dp, reduceMotion = true)
            }
        }
        compose.onAllNodes(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo.Indeterminate,
            ),
            useUnmergedTree = true,
        ).assertCountEquals(1)
    }

    @Test fun reducedMotionRefreshPuckNeverAnnouncesInventedEightyPercentCompletion() {
        compose.setContent {
            AriaTheme {
                RefreshPuck(
                    refreshing = true,
                    pullFraction = { 1f },
                    reduceMotion = true,
                )
            }
        }
        compose.onAllNodes(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo.Indeterminate,
            ),
            useUnmergedTree = true,
        ).assertCountEquals(1)
    }

    @Test fun detailOnlyCircularActionAlsoUsesFortyDp() {
        compose.setContent {
            AriaTheme {
                CircleIconButton(
                    icon = Icons.Rounded.Search,
                    contentDescription = "Detail action",
                    onClick = {},
                )
            }
        }
        compose.onNodeWithContentDescription("Detail action")
            .assertWidthIsEqualTo(40.dp)
    }

    @Test fun completedRefreshRetainsPuckDuringExitAndRemovesItAfterFade() {
        val refreshing = mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            AriaTheme {
                RefreshPuck(
                    refreshing = refreshing.value,
                    pullFraction = { if (refreshing.value) 1f else 0f },
                    reduceMotion = false,
                )
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("apple-refresh-puck", useUnmergedTree = true).assertExists()
        compose.runOnIdle { refreshing.value = false }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("apple-refresh-puck", useUnmergedTree = true).assertExists()
        compose.mainClock.advanceTimeBy(500L)
        compose.onNodeWithTag("apple-refresh-puck", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun reducedMotionRefreshEndsWithoutFade() {
        val refreshing = mutableStateOf(true)
        compose.setContent {
            AriaTheme {
                RefreshPuck(
                    refreshing = refreshing.value,
                    pullFraction = { if (refreshing.value) 1f else 0f },
                    reduceMotion = true,
                )
            }
        }
        compose.onNodeWithTag("apple-refresh-puck", useUnmergedTree = true).assertExists()
        compose.runOnIdle { refreshing.value = false }
        compose.onNodeWithTag("apple-refresh-puck", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun unavailableSecondaryActionsRemainDisabledWithSharedSurface() {
        compose.setContent {
            AriaTheme {
                Row {
                    CircleIconButton(
                        icon = Icons.Rounded.Search,
                        contentDescription = "Unavailable circle",
                        onClick = {},
                        enabled = false,
                    )
                    ActionPill(
                        icon = Icons.Rounded.Search,
                        label = "Unavailable labeled action",
                        onClick = {},
                        filled = false,
                        enabled = false,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Unavailable circle").assertIsNotEnabled()
        compose.onNodeWithText("Unavailable labeled action").assertIsNotEnabled()
    }


    @Test fun refreshProgressUsesAppleKeyBlueInBothThemes() {
        var tint = Color.Unspecified
        val useDarkTheme = mutableStateOf(false)
        compose.setContent {
            MaterialTheme(colorScheme = if (useDarkTheme.value) darkColorScheme() else lightColorScheme()) {
                tint = refreshPuckProgressTint()
            }
        }
        compose.runOnIdle {
            assertEquals(com.music.aria.ui.theme.AppleMusicLightKey, tint)
            useDarkTheme.value = true
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(com.music.aria.ui.theme.AppleMusicDarkKey, tint)
        }
    }

    @Test fun flatToolbarBackPreservesFortyEightDpNativeTapTarget() {
        var backs = 0
        compose.setContent {
            AriaTheme {
                CompositionLocalProvider(LocalLiquidGlassEnabled provides false) {
                    FrostedTopBar(
                        title = "Album",
                        scrolled = false,
                        onBack = { backs++ },
                        showActions = false,
                    )
                }
            }
        }
        compose.onNodeWithTag("native-flat-topbar-back")
            .assertWidthIsEqualTo(48.dp)
            .assertHasClickAction()
            .performClick()
        compose.runOnIdle { assertEquals(1, backs) }
    }
    @Test fun artistShareMatchesNativeFortyDpToolbarAndCallsAction() {
        var calls = 0
        compose.setContent {
            AriaTheme {
                NativeArtistShareTopBarButton(onClick = { calls++ })
            }
        }
        compose.onNodeWithTag("native-artist-share-toolbar")
            .assertWidthIsEqualTo(AppleFloatingControlMetrics.toolbarDiameter)
            .assertHasClickAction()
            .performClick()
        compose.runOnIdle { assertEquals(1, calls) }
        compose.onNodeWithContentDescription(
            RuntimeEnvironment.getApplication().getString(R.string.share),
        ).assertExists()
    }


}
