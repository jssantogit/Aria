package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import com.music.aria.ui.AppUi
import com.music.aria.ui.AppUiHost
import com.music.aria.data.settings.LibrarySort
import com.music.aria.data.settings.LibraryViewType
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import com.music.aria.data.model.UiState
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import com.music.aria.ui.components.FrostedTopBar
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** #196: Home is a title plus an actionable overflow, not a stack of branding. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class HomeHeaderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyNavigableHeadingsExposeOneAction() {
        var taps = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    NativeShelfHeading("Popular", MaterialTheme.colorScheme.onSurface, 16.dp) { taps++ }
                    NativeShelfHeading("Static", MaterialTheme.colorScheme.onSurface, 16.dp)
                }
            }
        }
        compose.onNodeWithText("Static").assertHasNoClickAction()
        compose.onNodeWithText("Popular").assertHasClickAction().performClick()
        compose.runOnIdle { assertEquals(1, taps) }
    }

    @Test fun homeOverflowUsesTheSame40DpVisualControlAsTheOtherHeaders() {
        compose.setContent {
            MaterialTheme {
                HomeTitle(title = "Explorar", actions = listOf(
                    HomeHeaderAction("Configurações") {},
                ))
            }
        }
        compose.onNodeWithTag("home-overflow").assertWidthIsEqualTo(40.dp)
        compose.onNodeWithTag("home-overflow").assertHeightIsEqualTo(40.dp)
    }

    @Test fun homeTitleIsStartAlignedAndOldListenNowHeadingIsAbsent() {
        compose.setContent {
            MaterialTheme {
                HomeTitle(
                    title = "Início",
                    actions = listOf(HomeHeaderAction("Configurações") {}),
                )
            }
        }
        compose.onNodeWithTag("home-title").assertIsDisplayed()
        compose.onNodeWithText("Início").assertIsDisplayed()
        compose.onNodeWithText("Ouvir agora").assertDoesNotExist()
        compose.onNodeWithTag("home-overflow").assertIsDisplayed()
    }

    @Test fun genreDetailTitleProvidesAWorkingNativeBackAction() {
        var backs = 0
        compose.setContent {
            MaterialTheme {
                HomeTitle(title = "K-pop", onBack = { backs++ })
            }
        }
        compose.onNodeWithText("K-pop").assertIsDisplayed()
        compose.onNodeWithTag("home-back").assertIsDisplayed()
        compose.onNodeWithTag("home-back").assertWidthIsEqualTo(40.dp)
        compose.onNodeWithTag("home-back").assertHeightIsEqualTo(40.dp)
        compose.onNodeWithTag("home-back").performClick()
        compose.runOnIdle { assertEquals(1, backs) }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun catalogCardKeepsTheNativeFallbackUnderAnUnresolvedArtUrl() {
        AppUi.install(object : AppUiHost {
            override val swipeToPlayNext = MutableStateFlow(false)
            override val homeRecentsViewType = MutableStateFlow(LibraryViewType.GRID)
            override fun setHomeRecentsViewType(value: LibraryViewType) {
                homeRecentsViewType.value = value
            }
            override val pinnedPlaylists = MutableStateFlow(emptyList<String>())
            override val librarySort = MutableStateFlow(LibrarySort.DEFAULT)
            @Composable override fun downloadedIds(): Set<String> = emptySet()
        })
        compose.setContent {
            MaterialTheme {
                HomeScreen(
                    state = UiState.Success(listOf(HomeShelf(
                        title = "Álbuns",
                        items = listOf(ShelfItem(
                            title = "K-pop album",
                            subtitle = "Artist",
                            thumbnailUrl = "file:///nonexistent/album-front.jpg",
                            videoId = null,
                            browseId = "catalog:RELEASE_GROUP:11111111-1111-4111-8111-111111111111",
                        )),
                    ))),
                    listState = rememberLazyListState(),
                    onItemClick = { _, _ -> },
                    onRetry = {},
                    refreshing = false,
                    onRefresh = {},
                    pullState = rememberPullToRefreshState(),
                    contentPadding = PaddingValues(),
                    title = "Explorar",
                    signedIn = true,
                    leadHero = false,
                )
            }
        }
        // Exercise sharedUi via the public native screen boundary; do not
        // access its internal ShelfCard from the app test module.
        compose.onNodeWithTag(
            "catalog-art-fallback", useUnmergedTree = true,
        ).assertExists()
    }

    @Test fun pushedGenreTitleMatchesNativeLibraryCategoryHorizontalInset() {
        compose.setContent {
            MaterialTheme {
                Column {
                    HomeTitle(title = "Início")
                    HomeTitle(title = "Rock", pushedCategory = true)
                }
            }
        }
        compose.runOnIdle {
            val lefts = compose.onAllNodesWithTag("home-title")
                .fetchSemanticsNodes().map { it.boundsInRoot.left }
            assertEquals(2, lefts.size)
            assertEquals("Pushed genre aligns with the shelf gutter", lefts[0], lefts[1], 0.5f)
        }
    }

    @Test fun profileActionRemainsVisibleBesideTheNativeHomeTitle() {
        var profileOpens = 0
        compose.setContent {
            MaterialTheme {
                HomeTitle(
                    title = "Início",
                    actions = listOf(HomeHeaderAction("Configurações") {}),
                    trailing = {
                        TextButton(onClick = { profileOpens++ }) {
                            Text("Perfil")
                        }
                    },
                )
            }
        }
        compose.onNodeWithTag("home-title").assertIsDisplayed()
        compose.onNodeWithText("Perfil").assertIsDisplayed()
        compose.onNodeWithText("Perfil").performClick()
        compose.runOnIdle { assertEquals(1, profileOpens) }
        compose.onNodeWithTag("home-overflow").assertIsDisplayed()
    }

    @Test fun overflowOpensExistingSettingsAndDownloadsActions() {
        val activated = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                HomeTitle(
                    title = "Início",
                    actions = listOf(
                        HomeHeaderAction("Configurações") { activated += "settings" },
                        HomeHeaderAction("Downloads") { activated += "downloads" },
                    ),
                )
            }
        }
        compose.onNodeWithTag("home-overflow").performClick()
        compose.onNodeWithText("Configurações").performClick()
        compose.runOnIdle { assertEquals(listOf("settings"), activated) }
        compose.onNodeWithTag("home-overflow").performClick()
        compose.onNodeWithText("Downloads").performClick()
        compose.runOnIdle { assertEquals(listOf("settings", "downloads"), activated) }
    }
    @Test fun compactTitleWaitsUntilLargeHomeHeadingIsOffscreen() {
        val scrolled = mutableStateOf(false)
        val largeHeadingOffscreen = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                FrostedTopBar(
                    title = "Início",
                    scrolled = scrolled.value,
                    showScrolledTitle = largeHeadingOffscreen.value,
                    showActions = false,
                )
            }
        }
        compose.onNodeWithTag("home-compact-title").assertDoesNotExist()
        // Crossing the generic 24px bar threshold is not enough: the big
        // Home title is still visible, so two titles would be redundant.
        compose.runOnIdle { scrolled.value = true }
        compose.onNodeWithTag("home-compact-title").assertDoesNotExist()
        compose.runOnIdle { largeHeadingOffscreen.value = true }
        compose.onNodeWithTag("home-compact-title").assertExists()
    }

    /**
     * The official Home/Explore surface is one native component. Both tabs
     * retain their own heading even when the catalogue has no loaded shelves.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun canonicalHomeAndExploreReuseNativeSurfaceWithoutLegacySignIn() {
        AppUi.install(object : AppUiHost {
            override val swipeToPlayNext = MutableStateFlow(false)
            override val homeRecentsViewType = MutableStateFlow(LibraryViewType.GRID)
            override fun setHomeRecentsViewType(value: LibraryViewType) {
                homeRecentsViewType.value = value
            }
            override val pinnedPlaylists = MutableStateFlow(emptyList<String>())
            override val librarySort = MutableStateFlow(LibrarySort.DEFAULT)
            @Composable override fun downloadedIds(): Set<String> = emptySet()
        })
        val heading = mutableStateOf("Início")
        compose.setContent {
            MaterialTheme {
                HomeScreen(
                    state = UiState.Error("Nenhum lançamento disponível"),
                    listState = rememberLazyListState(),
                    onItemClick = { _, _ -> },
                    onRetry = {},
                    refreshing = false,
                    onRefresh = {},
                    pullState = rememberPullToRefreshState(),
                    contentPadding = PaddingValues(),
                    title = heading.value,
                    signedIn = true,
                    leadHero = heading.value == "Início",
                )
            }
        }
        compose.onNodeWithText("Início").assertExists()
        compose.onNodeWithText("Nenhum lançamento disponível").assertExists()
        compose.runOnIdle { heading.value = "Explorar" }
        compose.onNodeWithText("Explorar").assertExists()
        compose.onNodeWithText("Início").assertDoesNotExist()
        compose.onNodeWithText("Nenhum lançamento disponível").assertExists()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun publicExploreShelfUsesTheSameNativeCardAndPreservesTypedRecordingNavigation() {
        AppUi.install(object : AppUiHost {
            override val swipeToPlayNext = MutableStateFlow(false)
            override val homeRecentsViewType = MutableStateFlow(LibraryViewType.GRID)
            override fun setHomeRecentsViewType(value: LibraryViewType) {
                homeRecentsViewType.value = value
            }
            override val pinnedPlaylists = MutableStateFlow(emptyList<String>())
            override val librarySort = MutableStateFlow(LibrarySort.DEFAULT)
            @Composable override fun downloadedIds(): Set<String> = emptySet()
        })
        val id = "catalog:RECORDING:13dd61c7-ce73-4e97-9f0c-9f0e53144411"
        var selectedId: String? = null
        var selectedHeading: String? = null
        compose.setContent {
            MaterialTheme {
                HomeScreen(
                    state = UiState.Success(listOf(HomeShelf(
                        title = "Popular na comunidade",
                        items = listOf(ShelfItem("Magnetic", "ILLIT", null, null, id)),
                    ))),
                    listState = rememberLazyListState(),
                    onItemClick = { item, heading ->
                        selectedId = item.browseId
                        selectedHeading = heading
                    },
                    onRetry = {},
                    refreshing = false,
                    onRefresh = {},
                    pullState = rememberPullToRefreshState(),
                    contentPadding = PaddingValues(),
                    title = "Explorar",
                    signedIn = true,
                    leadHero = false,
                )
            }
        }
        compose.onNodeWithText("Popular na comunidade").assertExists()
        compose.onNodeWithText("Magnetic").performClick()
        compose.runOnIdle {
            assertEquals(id, selectedId)
            assertEquals("Popular na comunidade", selectedHeading)
        }
    }


    @Test fun homeNavigationAndOverflowExposeNativeButtonActions() {
        var backs = 0
        var settingsOpens = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    HomeTitle(title = "K-pop", onBack = { backs++ })
                    HomeTitle(title = "Início", actions = listOf(
                        HomeHeaderAction("Configurações") { settingsOpens++ },
                    ))
                }
            }
        }
        val buttonRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        compose.onNodeWithTag("home-back")
            .assertHasClickAction()
            .assert(buttonRole)
            .assertWidthIsEqualTo(40.dp)
            .performClick()
        compose.onNodeWithTag("home-overflow")
            .assertHasClickAction()
            .assert(buttonRole)
            .assertWidthIsEqualTo(40.dp)
            .performClick()
        compose.onNodeWithText("Configurações").performClick()
        compose.runOnIdle {
            assertEquals(1, backs)
            assertEquals(1, settingsOpens)
        }
    }
}
