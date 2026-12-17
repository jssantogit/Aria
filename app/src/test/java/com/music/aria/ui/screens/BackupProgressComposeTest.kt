package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.music.aria.R
import com.music.aria.data.stats.BackupCenter
import com.music.aria.data.stats.BackupComponent
import com.music.aria.data.stats.RatingsBackup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test fun partialFailureShowsACenteredFailureAndPreserves75Percent() {
        val progress = BackupProgress.selected(listOf(
            BackupComponent.PLAYLISTS, BackupComponent.RATINGS, BackupComponent.APPEARANCE, BackupComponent.DOWNLOADS,
        )).completed(BackupComponent.PLAYLISTS, true).completed(BackupComponent.RATINGS, true)
            .completed(BackupComponent.APPEARANCE, false).completed(BackupComponent.DOWNLOADS, true).finish()
        show(progress)

        assertFinalResult(75, R.string.backup_item_failure, "failure")
        assertRowStatus(BackupComponent.PLAYLISTS, R.string.done)
        assertRowStatus(BackupComponent.APPEARANCE, R.string.backup_item_failure)
        compose.onNodeWithTag("backup-status-REPEATS").assertDoesNotExist()
    }

    @Test fun totalFailureShowsACenteredFailureEvenAtZeroPercent() {
        show(BackupProgress.selected(listOf(BackupComponent.RATINGS)).completed(BackupComponent.RATINGS, false).finish())
        assertFinalResult(0, R.string.backup_item_failure, "failure")
    }

    @Test fun allSuccessfulShowsACenteredCheckAndKeeps100PercentVisible() {
        show(BackupProgress.selected(listOf(BackupComponent.RATINGS)).completed(BackupComponent.RATINGS, true).finish())
        assertFinalResult(100, R.string.done, "success")
    }

    @Test fun inProgressShowsPercentageInTheRingWithoutAResultOrDoneAction() {
        val progress = BackupProgress.selected(listOf(BackupComponent.RATINGS, BackupComponent.APPEARANCE))
            .completed(BackupComponent.RATINGS, true).started(BackupComponent.APPEARANCE)
        show(progress)

        val percent = compose.onNodeWithTag("backup-progress-percent", useUnmergedTree = true)
            .assertTextEquals(text(R.string.backup_progress_percent, 50))
        val ring = compose.onNodeWithTag("backup-progress-ring", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(ring.center.y, percent.fetchSemanticsNode().boundsInRoot.center.y, 1f)
        compose.onNodeWithTag("backup-result-success", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("backup-result-failure", useUnmergedTree = true).assertDoesNotExist()
        assertRowStatus(BackupComponent.APPEARANCE, R.string.backup_processing)
        compose.onNodeWithTag("backup-done").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "pt-rBR")
    fun restoreShowsAShortPluralCountWithoutClaimingLinks() {
        showRatingsRestore(RatingsBackup.Summary(0, 0, 0, 556, catalogPrepared = 3, catalogAlreadyPrepared = 553))
        compose.onNodeWithText("556 avaliações guardadas.").assertExists()
        compose.onNodeWithText("Nenhuma avaliação vinculada.").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "pt-rBR")
    fun restoreShowsASingularCountForOnePreviouslySavedRating() {
        showRatingsRestore(RatingsBackup.Summary(0, 0, 0, 1, catalogAlreadyPrepared = 1))
        compose.onNodeWithText("1 avaliação guardada.").assertExists()
    }

    @Test
    @Config(qualifiers = "pt-rBR")
    fun restoreWithOnlyUnmatchedRatingsShowsTheShortUnlinkedNotice() {
        showRatingsRestore(RatingsBackup.Summary(0, 0, 0, 2))
        compose.onNodeWithText("Nenhuma avaliação vinculada.").assertExists()
    }

    private fun showRatingsRestore(ratings: RatingsBackup.Summary) {
        val selected = setOf(BackupComponent.RATINGS)
        val progress = BackupProgress.selected(selected).completed(BackupComponent.RATINGS, true).finish()
        show(progress, BackupCenter.RestoreSummary(selected, emptySet(), ratings))
    }

    private fun show(progress: BackupProgress<BackupComponent>, restore: BackupCenter.RestoreSummary? = null) {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Column { BackupTransferProgress(progress, restore, onDone = {}) }
            }
        }
    }

    private fun assertFinalResult(percent: Int, stateResource: Int, result: String) {
        compose.onNodeWithTag("backup-progress-summary").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(stateResource)),
        )
        val ring = compose.onNodeWithTag("backup-progress-ring", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val icon = compose.onNodeWithTag("backup-result-$result", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val displayedPercent = compose.onNodeWithTag("backup-progress-percent", useUnmergedTree = true)
            .assertTextEquals(text(R.string.backup_progress_percent, percent)).fetchSemanticsNode().boundsInRoot
        assertEquals(ring.center.x, icon.center.x, 1f)
        assertEquals(ring.center.y, icon.center.y, 1f)
        assertTrue(displayedPercent.top >= ring.bottom)
        compose.onNodeWithTag("backup-done").assertExists()
    }

    private fun assertRowStatus(component: BackupComponent, stateResource: Int) {
        compose.onNode(
            hasText(text(stateResource)) and hasAnyAncestor(hasTestTag("backup-status-${component.name}")),
            useUnmergedTree = true,
        ).assertExists()
    }

    private fun text(resource: Int, vararg args: Any): String =
        RuntimeEnvironment.getApplication().getString(resource, *args)
}
