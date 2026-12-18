package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.dp
import com.music.aria.ui.components.NativePageHeaderMetrics
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Issue #187: every old settings group must have a unique, discoverable route. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class SettingsNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pushedSettingsTitleClearsTheGlobalFloatingBackControl() {
        assertEquals(8.dp, NativePageHeaderMetrics.settingsPushedTitleTopPadding)
        assertEquals(0.dp, NativePageHeaderMetrics.pushedTitleClearance)
        assertEquals(16.dp, NativePageHeaderMetrics.pushedTitleStartInset)
        assertEquals(108.dp, NativePageHeaderMetrics.categoryTitleTopInset(100.dp))
    }

    @Test fun lyricsSummaryCountIsUnambiguousForSingularAndPlural() {
        assertEquals(null, lyricsSourcesCountValue(0))
        assertEquals("1", lyricsSourcesCountValue(1))
        assertEquals("8", lyricsSourcesCountValue(8))
    }

    @Test fun onlyCurrentDestinationsAreShownExactlyOnce() {
        val allSections = SettingsNavigation.groups.flatMap { it.sections }
        val current = SettingsSection.entries.toSet() - SettingsNavigation.hiddenSections - SettingsNavigation.nestedSections
        assertEquals(current.size, allSections.size)
        assertEquals(current, allSections.toSet())
        assertTrue(SettingsNavigation.groups.all { it.sections.isNotEmpty() })
        assertTrue(SettingsNavigation.groups.none {
            it.titleRes == com.music.aria.R.string.settings_nav_group_account
        })
    }

    @Test fun backupPagesReturnToTheirParent() {
        assertEquals(SettingsSection.BACKUP, SettingsNavigation.parent(SettingsSection.BACKUP_CREATE))
        assertEquals(SettingsSection.BACKUP, SettingsNavigation.parent(SettingsSection.BACKUP_RESTORE))
        assertEquals(SettingsSection.BACKUP, SettingsNavigation.parent(SettingsSection.BACKUP_AUTOMATIC_CONFIG))
        assertEquals(SettingsSection.YOUR_DATA, SettingsNavigation.parent(SettingsSection.BACKUP))
        assertEquals(null, SettingsNavigation.parent(SettingsSection.YOUR_DATA))
    }

    @Test fun retiredAccountQualityAndLocalShortcutsAreAbsentFromSettings() {
        compose.setContent {
            MaterialTheme {
                Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) {
                    SettingsHome(onSelect = {})
                }
            }
        }
        listOf("ACCOUNT", "AUDIO_QUALITY", "LOCAL_MUSIC", "LISTEN_TOGETHER").forEach {
            compose.onAllNodesWithTag("settings-category-$it", useUnmergedTree = true)
                .assertCountEquals(0)
        }
    }

    @Test fun destinationPagesDoNotDuplicateTheirHeadingAsGroupCaption() {
        assertEquals(null, settingsGroupCaption(isSearchResult = false, groupCaption = "LETRAS"))
        assertEquals(null, settingsGroupCaption(isSearchResult = false, groupCaption = "REPRODUÇÃO"))
        assertEquals("LETRAS", settingsGroupCaption(isSearchResult = true, groupCaption = "LETRAS"))
    }

    @Test fun playbackControlsBelongToMusicNotSystem() {
        val music = SettingsNavigation.groups.single { it.titleRes == com.music.aria.R.string.settings_nav_group_music }
        val system = SettingsNavigation.groups.single { it.titleRes == com.music.aria.R.string.settings_nav_group_system }
        assertTrue(SettingsSection.MISCELLANEOUS in music.sections)
        assertTrue(SettingsSection.MISCELLANEOUS !in system.sections)
    }

    @Test fun selectingAppearanceNavigatesWithoutChangingAPreference() {
        var opened: SettingsSection? = null
        compose.setContent {
            MaterialTheme {
                Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) {
                    SettingsHome(onSelect = { opened = it })
                }
            }
        }
        compose.onNodeWithTag("settings-category-APPEARANCE").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(SettingsSection.APPEARANCE, opened) }
    }

    @Test fun globalSearchResultKeepsOriginalSectionAndSettingLabel() {
        var destination: SettingsSection? = null
        var setting: String? = null
        compose.setContent {
            MaterialTheme {
                SettingsSearchDestination(
                    section = SettingsSection.PLAYBACK,
                    title = "Crossfade",
                    onNavigate = { section, title ->
                        destination = section
                        setting = title
                    },
                )
            }
        }
        compose.onNodeWithText("Crossfade").performClick()
        compose.runOnIdle {
            assertEquals(SettingsSection.PLAYBACK, destination)
            assertEquals("Crossfade", setting)
        }
    }

    @Test fun filteringSettingsUsesNativeShowAllActionWithoutLosingCallback() {
        var clears = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    SettingsDetailHeader(
                        section = SettingsSection.PLAYBACK,
                        filteredQuery = "equalizer",
                        onClearFilter = { clears++ },
                    )
                }
            }
        }
        compose.onNodeWithTag("settings-show-all-action")
            .assertHasClickAction()
            .performClick()
        compose.runOnIdle { assertEquals(1, clears) }
    }
}
