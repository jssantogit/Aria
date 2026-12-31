package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.robolectric.RuntimeEnvironment
import com.music.aria.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CanonicalRecentHeldActionsComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun recentLocalTrackOffersLibraryActionsBeyondQueue() {
        val invoked = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                // Production places action rows in the held menu's Column.
                // Without this parent all five top-level test nodes overlap.
                Column {
                CanonicalRecentHeldActions(
                    isPinned = false,
                    onPlayNext = { invoked += "next" },
                    onQueue = { invoked += "queue" },
                    onAddToPlaylist = { invoked += "playlist" },
                    onEditRating = { invoked += "rating" },
                    onTogglePin = { invoked += "pin" },
                )
                }
            }
        }
        listOf(RuntimeEnvironment.getApplication().getString(R.string.play_next),
            RuntimeEnvironment.getApplication().getString(R.string.add_to_queue),
            RuntimeEnvironment.getApplication().getString(R.string.add_to_playlist),
            "Editar avaliação", RuntimeEnvironment.getApplication().getString(R.string.pin)).forEach {
            compose.onNodeWithText(it).assertExists()
        }
        compose.onNodeWithText("Fixar na Biblioteca").assertDoesNotExist()
        // A real contextual menu closes after one action, not three in succession.
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.add_to_playlist)).performClick()
        compose.runOnIdle { assertEquals(listOf("playlist"), invoked) }
    }

    @Test fun pinnedRecordingShowsUnpinWithoutRemovingItsOtherActions() {
        compose.setContent {
            MaterialTheme {
                Column {
                CanonicalRecentHeldActions(
                    isPinned = true, onPlayNext = {}, onQueue = {},
                    onAddToPlaylist = {}, onEditRating = {}, onTogglePin = {},
                )
                }
            }
        }
        compose.onNodeWithText(RuntimeEnvironment.getApplication()
            .getString(R.string.unpin)).assertExists()
        compose.onNodeWithText("Desafixar da Biblioteca").assertDoesNotExist()
        compose.onNodeWithText("Fixar na Biblioteca").assertDoesNotExist()
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.add_to_playlist)).assertExists()
    }
}
