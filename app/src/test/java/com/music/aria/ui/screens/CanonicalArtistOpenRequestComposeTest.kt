package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.music.aria.data.catalog.ReleaseEntity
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
class CanonicalArtistOpenRequestComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun explicitlyReopeningSameArtistClosesNestedAlbumButOrdinaryRecompositionKeepsIt() {
        val request = mutableIntStateOf(0)
        val unrelated = mutableIntStateOf(0)
        lateinit var navigation: CanonicalArtistNestedNavigation
        var nestedOpen = false
        val album = ReleaseEntity("release-id", "Current album", "Artist", null)
        compose.setContent {
            MaterialTheme {
                val current = rememberCanonicalArtistNestedNavigation(
                    artistId = "artist-id",
                    artistName = "Artist",
                    nestedBackToken = 0,
                    albumMenuToken = 0,
                    albumPlaylistToken = 0,
                    onNestedDetailChanged = { nestedOpen = it },
                    onQueryChange = {},
                    onReleaseOptions = {},
                    onNestedAlbumAddToPlaylist = {},
                    artistOpenRequestToken = request.intValue,
                )
                SideEffect { navigation = current }
                Text(current.openedRelease?.title ?: "Artist root")
                Text("Unrelated: ${unrelated.intValue}")
            }
        }
        compose.onNodeWithText("Artist root").assertExists()
        compose.runOnIdle { navigation.open(album) }
        compose.onNodeWithText("Current album").assertExists()
        compose.runOnIdle {
            assertEquals(true, nestedOpen)
            unrelated.intValue++
        }
        compose.onNodeWithText("Current album").assertExists()
        compose.runOnIdle { request.intValue++ }
        compose.onNodeWithText("Artist root").assertExists()
        compose.onNodeWithText("Current album").assertDoesNotExist()
        compose.runOnIdle { assertEquals(false, nestedOpen) }

        // A real album action remains available after the artist destination.
        compose.runOnIdle { navigation.open(album) }
        compose.onNodeWithText("Current album").assertExists()
        compose.runOnIdle { request.intValue++ }
        compose.onNodeWithText("Artist root").assertExists()
    }
}
