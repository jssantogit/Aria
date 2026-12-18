package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.aria.R
import com.music.aria.data.stats.AmsRestoreSearchProgress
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
import org.robolectric.annotation.GraphicsMode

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
    fun componentNameAndStatusShareARowAndAreReadTogetherWithoutClickAction() {
        val progress = BackupProgress.selected(listOf(
            BackupComponent.RATINGS, BackupComponent.APPEARANCE, BackupComponent.PLAYBACK, BackupComponent.DOWNLOADS,
        )).completed(BackupComponent.RATINGS, true).completed(BackupComponent.APPEARANCE, false)
            .started(BackupComponent.PLAYBACK)
        show(progress, contentWidth = 340.dp)

        for ((component, title, status) in listOf(
            Triple(BackupComponent.RATINGS, R.string.backup_component_ratings, R.string.done),
            Triple(BackupComponent.APPEARANCE, R.string.appearance, R.string.backup_item_failure),
            Triple(BackupComponent.PLAYBACK, R.string.playback, R.string.backup_processing),
            Triple(BackupComponent.DOWNLOADS, R.string.downloads, R.string.backup_item_waiting),
        )) {
            val row = compose.onNodeWithTag("backup-status-${component.name}").assertHasNoClickAction()
                .assertTextContains(text(title)).assertTextContains(text(status)).fetchSemanticsNode().boundsInRoot
            val left = rowText(component, title).fetchSemanticsNode().boundsInRoot
            val right = rowText(component, status).fetchSemanticsNode().boundsInRoot
            assertEquals(left.center.y, right.center.y, 1f)
            assertTrue(left.right < right.left)
            assertEquals(left.left - row.left, row.right - right.right, 1f)
        }
    }

    // Legacy Robolectric LineBreaker always returns one line; these tests need
    // Android's text shaping and line breaking to assert visual overflow.
    @Test
    @Config(qualifiers = "pt-rBR")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextStacksWithoutClippingEitherLabel() {
        show(
            BackupProgress.selected(listOf(BackupComponent.PLAYBACK)).started(BackupComponent.PLAYBACK),
            contentWidth = 240.dp,
            fontScale = 2f,
        )
        assertStackedPlaybackStatus(expectedFontScale = 2f)
    }

    @Test
    @Config(qualifiers = "pt-rBR")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowContentStacksWithoutClippingEitherLabel() {
        show(
            BackupProgress.selected(listOf(BackupComponent.PLAYBACK)).started(BackupComponent.PLAYBACK),
            contentWidth = 194.dp,
            fontScale = 1f,
        )
        assertStackedPlaybackStatus(expectedFontScale = 1f)
    }

    private fun assertStackedPlaybackStatus(expectedFontScale: Float) {
        val title = rowText(BackupComponent.PLAYBACK, R.string.playback)
        val status = rowText(BackupComponent.PLAYBACK, R.string.backup_processing)
        val titleBounds = title.fetchSemanticsNode().boundsInRoot
        val statusBounds = status.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected the status below the label, but label=$titleBounds and status=$statusBounds",
            titleBounds.bottom < statusBounds.top,
        )
        assertEquals(titleBounds.left, statusBounds.left, 1f)
        for (label in listOf(title, status)) {
            val layouts = mutableListOf<TextLayoutResult>()
            label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals(expectedFontScale, layout.layoutInput.density.fontScale, 0f)
            val bounds = label.fetchSemanticsNode().boundsInRoot
            val width = minOf(bounds.width, layout.size.width.toFloat())
            val height = minOf(bounds.height, layout.size.height.toFloat())
            val text = layout.layoutInput.text.text
            val details = "[$text] node=$bounds, measured=${layout.size}, constraints=${layout.layoutInput.constraints}"
            // String Text semantics rebuilds a MultiParagraph at the incoming max width.
            // Its canvas can be wider than the measured label even when every line fits.
            assertTrue("No visible lines: $details", layout.lineCount > 0)
            assertEquals(
                "Not all text is visible: $details",
                text.trimEnd().length,
                layout.getLineEnd(layout.lineCount - 1, visibleEnd = true),
            )
            for (line in 0 until layout.lineCount) {
                assertTrue("Ellipsized line $line: $details", !layout.isLineEllipsized(line))
                val left = layout.getLineLeft(line)
                val top = layout.getLineTop(line)
                val right = layout.getLineRight(line)
                val bottom = layout.getLineBottom(line)
                assertTrue(
                    "Clipped line $line ($left, $top, $right, $bottom) in ${width}×$height: $details",
                    left >= -1f && top >= -1f && right <= width + 1f && bottom <= height + 1f,
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "pt-rBR")
    fun restoreShowsActualLinkedAndPendingCounts() {
        showRatingsRestore(RatingsBackup.Summary(0, 0, 0, 556, catalogPrepared = 3,
            catalogAlreadyPrepared = 553, catalogPending = 545, catalogLinked = 11))
        compose.onNodeWithText("Catálogo: 11 vinculadas agora · 545 pendentes").assertExists()
        compose.onNodeWithText("Nenhuma avaliação vinculada.").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "pt-rBR")
    fun restoreReplayCountsOnlyPendingAndNewLinksWithoutClaimingOldReceipts() {
        showRatingsRestore(RatingsBackup.Summary(0, 0, 0, 1, catalogAlreadyPrepared = 1,
            catalogPreviouslyResolved = 1))
        compose.onNodeWithText("Catálogo: 0 vinculadas agora · 0 pendentes").assertExists()
    }

    @Test
    @Config(qualifiers = "pt-rBR")
    fun restoreWithOnlyUnmatchedRatingsShowsTheShortUnlinkedNotice() {
        showRatingsRestore(RatingsBackup.Summary(0, 0, 0, 2))
        compose.onNodeWithText("Nenhuma avaliação vinculada.").assertExists()
    }

    @Test fun appleMusicCountShowsWhileTheRatingsComponentRuns() {
        val progress = BackupProgress.selected(listOf(BackupComponent.RATINGS)).started(BackupComponent.RATINGS)
        var stopped = false
        show(progress, amsRestoreProgress = AmsRestoreSearchProgress(2, 7), onStopAmsSearch = { stopped = true })
        compose.onNodeWithTag("backup-restore-ams-progress")
            .assertTextEquals(text(R.string.backup_restore_ams_progress, 2, 7))
        compose.onNodeWithTag("backup-stop-ams-search").performClick()
        compose.runOnIdle { assertTrue(stopped) }
    }

    @Test fun appleMusicCountDoesNotReplaceTheFinishedSummary() {
        val progress = BackupProgress.selected(listOf(BackupComponent.RATINGS))
            .completed(BackupComponent.RATINGS, true).finish()
        show(progress, amsRestoreProgress = AmsRestoreSearchProgress(7, 7), onStopAmsSearch = {})
        compose.onNodeWithTag("backup-restore-ams-progress").assertDoesNotExist()
        compose.onNodeWithTag("backup-stop-ams-search").assertDoesNotExist()
        compose.onNodeWithTag("backup-done").assertExists()
    }

    private fun showRatingsRestore(ratings: RatingsBackup.Summary) {
        val selected = setOf(BackupComponent.RATINGS)
        val progress = BackupProgress.selected(selected).completed(BackupComponent.RATINGS, true).finish()
        show(progress, BackupCenter.RestoreSummary(selected, emptySet(), ratings))
    }

    private fun show(
        progress: BackupProgress<BackupComponent>,
        restore: BackupCenter.RestoreSummary? = null,
        contentWidth: Dp? = null,
        fontScale: Float? = null,
        amsRestoreProgress: AmsRestoreSearchProgress? = null,
        onStopAmsSearch: (() -> Unit)? = null,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Column(if (contentWidth != null) Modifier.width(contentWidth) else Modifier) {
                        BackupTransferProgress(progress, restore, amsRestoreProgress, onStopAmsSearch, onDone = {})
                    }
                }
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
        rowText(component, stateResource).assertExists()
    }

    private fun rowText(component: BackupComponent, resource: Int) = compose.onNode(
        hasText(text(resource)) and hasAnyAncestor(hasTestTag("backup-status-${component.name}")),
        useUnmergedTree = true,
    )

    private fun text(resource: Int, vararg args: Any): String =
        RuntimeEnvironment.getApplication().getString(resource, *args)
}
