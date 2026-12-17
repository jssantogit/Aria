package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.music.aria.R
import com.music.aria.data.stats.BackupComponent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class BackupProgressComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun finalResultWithThreeOfFourPersistsAt75AndDoesNotShowUnselectedRows() {
        val progress = BackupProgress.selected(listOf(
            BackupComponent.PLAYLISTS, BackupComponent.RATINGS, BackupComponent.APPEARANCE, BackupComponent.DOWNLOADS,
        )).completed(BackupComponent.PLAYLISTS, true).completed(BackupComponent.RATINGS, true)
            .completed(BackupComponent.APPEARANCE, false).completed(BackupComponent.DOWNLOADS, true).finish()
        compose.setContent {
            MaterialTheme {
                Column { BackupTransferProgress(progress, onDone = {}) }
            }
        }
        val percent = RuntimeEnvironment.getApplication().getString(R.string.backup_progress_percent, 75)
        compose.onNodeWithTag("backup-progress-percent").assertTextEquals(percent)
        compose.onNodeWithTag("backup-status-APPEARANCE").assertExists()
        compose.onNodeWithTag("backup-status-REPEATS").assertDoesNotExist()
        compose.onNodeWithTag("backup-done").assertExists()
    }

    @Test fun operationInProgressDoesNotOfferDone() {
        val progress = BackupProgress.selected(listOf(BackupComponent.RATINGS)).started(BackupComponent.RATINGS)
        compose.setContent {
            MaterialTheme {
                Column { BackupTransferProgress(progress, onDone = {}) }
            }
        }
        compose.onNodeWithTag("backup-status-RATINGS").assertExists()
        compose.onNodeWithTag("backup-done").assertDoesNotExist()
    }
}
