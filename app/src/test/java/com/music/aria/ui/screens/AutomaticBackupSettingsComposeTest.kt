package com.music.aria.ui.screens

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.music.aria.R
import com.music.aria.data.stats.AutomaticBackup
import com.music.aria.data.stats.BackupComponent
import java.util.Date
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "pt-rBR")
@ConscryptMode(ConscryptMode.Mode.OFF)
class AutomaticBackupSettingsComposeTest {
    @get:Rule val compose = createComposeRule()
    private val application: Application get() = RuntimeEnvironment.getApplication()

    @Before fun resetPreferences() {
        assertTrue(AutomaticBackup.preferences(application).edit().clear().commit())
    }

    @Test fun switchDoesNotOpenConfigurationAndNameOpensItsOwnSettingsPage() {
        show()
        compose.onNodeWithText(text(R.string.backup_auto_no_success)).assertExists()
        compose.onNodeWithTag("backup-auto-frequency").assertDoesNotExist()
        val toggle = compose.onNodeWithTag("backup-auto-toggle").assertIsOff()
        toggle.performScrollTo().performTouchInput { click() }
        compose.onNodeWithText(text(R.string.backup_auto_choose_folder_first)).assertExists()
        compose.onNodeWithText(text(R.string.backup_auto_configure_title)).assertDoesNotExist()
        assertFalse(AutomaticBackup.state(application).enabled)

        openConfig()
        compose.onNodeWithText("Configurar backup automático").assertExists()
        compose.onNodeWithTag("backup-create-confirm").assertDoesNotExist()
        compose.onNodeWithTag("backup-restore-confirm").assertDoesNotExist()
        BackupComponent.all.forEach { component -> componentSwitch(component).assertIsOn() }
        assertEquals(SettingsSection.BACKUP, SettingsNavigation.parent(SettingsSection.BACKUP_AUTOMATIC_CONFIG))
    }

    @Test fun cancelAndEmptyDraftLeaveSavedSelectionAlone() {
        val original = setOf(BackupComponent.RATINGS)
        assertTrue(runBlocking { AutomaticBackup.setSelection(application, original) })
        show()
        openConfig()
        componentSwitch(BackupComponent.RATINGS).assertIsOn()
        componentSwitch(BackupComponent.DOWNLOADS).assertIsOff()
        clickComponent(BackupComponent.DOWNLOADS)
        assertEquals(original, AutomaticBackup.state(application).selected)
        compose.onNodeWithTag("backup-auto-cancel-selection").performScrollTo().performClick()
        assertEquals(original, AutomaticBackup.state(application).selected)

        openConfig()
        componentSwitch(BackupComponent.DOWNLOADS).assertIsOff()
        clickComponent(BackupComponent.RATINGS)
        compose.onNodeWithTag("backup-auto-save-selection").assertIsNotEnabled()
        assertEquals(original, AutomaticBackup.state(application).selected)
        compose.onNodeWithTag("backup-auto-cancel-selection").performScrollTo().performClick()
        assertEquals(original, AutomaticBackup.state(application).selected)
    }

    @Test fun savedAutomaticSelectionDoesNotChangeManualBackupOrNeedPermission() {
        val original = setOf(BackupComponent.RATINGS)
        assertTrue(runBlocking { AutomaticBackup.setSelection(application, original) })
        val before = AutomaticBackup.state(application)
        show()
        openConfig()
        clickComponent(BackupComponent.RATINGS)
        clickComponent(BackupComponent.DOWNLOADS)
        compose.onNodeWithTag("backup-auto-save-selection").performScrollTo().performClick()
        val expected = setOf(BackupComponent.DOWNLOADS)
        compose.waitUntil(5_000) { AutomaticBackup.state(application).selected == expected &&
            compose.onAllNodes(hasTestTag("backup-auto-configure-route")).fetchSemanticsNodes().isNotEmpty() }
        val after = AutomaticBackup.state(application)
        assertEquals(before.copy(selected = expected), after)
        assertFalse(after.grantValid)
        compose.onNodeWithTag("backup-create-route").performScrollTo().performClick()
        compose.onNodeWithTag("backup-create-confirm").assertExists()
        BackupComponent.all.forEach { component -> componentSwitch(component).assertIsOn() }
    }

    @Test fun savingActiveBackupSelectionKeepsItsFrequencyAndGeneration() {
        val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AAutoTest")
        application.contentResolver.takePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val prefs = AutomaticBackup.preferences(application)
        assertTrue(prefs.edit().putString("directory", tree.toString()).putInt("hours", 168)
            .putInt("chosen_hours", 168).putString("generation", "existing-generation").commit())
        val before = AutomaticBackup.state(application)
        assertTrue(before.enabled)
        show()
        compose.onNodeWithTag("backup-auto-frequency").assertExists()
        compose.onNodeWithText(text(R.string.backup_every_week)).assertExists()
        openConfig()
        clickComponent(BackupComponent.DOWNLOADS)
        compose.onNodeWithTag("backup-auto-save-selection").performScrollTo().performClick()
        val expected = BackupComponent.all - BackupComponent.DOWNLOADS
        compose.waitUntil(5_000) { AutomaticBackup.state(application).selected == expected }
        assertEquals(before.copy(selected = expected), AutomaticBackup.state(application))
    }

    @Test fun aFailedScheduleDoesNotHideTheLastSuccessfulAutomaticBackupDate() {
        val last = 1_760_000_000_000L
        val date = Date(last)
        assertTrue(AutomaticBackup.preferences(application).edit().putLong("last_success", last).commit())
        val rendered = text(R.string.backup_auto_last_success_at,
            DateFormat.getDateFormat(application).format(date),
            DateFormat.getTimeFormat(application).format(date))
        show()
        compose.onNodeWithText(rendered).assertExists()
        compose.onNodeWithText(text(R.string.backup_auto_no_success)).assertDoesNotExist()

        compose.runOnIdle {
            assertTrue(AutomaticBackup.preferences(application).edit().putBoolean("last_failed", true).commit())
        }
        compose.onNodeWithText(rendered).assertExists()
        assertEquals(last, AutomaticBackup.state(application).lastSuccess)
    }

    private fun show() {
        compose.setContent {
            var section by remember { mutableStateOf(SettingsSection.BACKUP) }
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SettingsDetailHeader(section, "", {})
                    BackupSettingsContent(section, navigate = { section = requireNotNull(it) })
                }
            }
        }
    }

    private fun openConfig() {
        compose.onNodeWithTag("backup-auto-configure-route").performScrollTo().performClick()
    }

    private fun componentSwitch(component: BackupComponent) = compose.onNode(
        hasAnyAncestor(hasTestTag("backup-component-${component.name}")) and hasClickAction(),
        useUnmergedTree = true,
    )

    private fun clickComponent(component: BackupComponent) {
        componentSwitch(component).performScrollTo().performClick()
    }

    private fun text(id: Int, vararg args: Any): String = application.getString(id, *args)
}
