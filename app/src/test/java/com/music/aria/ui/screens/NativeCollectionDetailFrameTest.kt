package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.music.aria.ui.theme.rememberArtworkPalette
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeCollectionDetailFrameTest {
    @get:Rule val compose = createComposeRule()

    @Test fun personalSleeveTracksPortraitWidthAndCapsLandscapeHeight() {
        org.junit.Assert.assertEquals(676f, personalPlaylistSleeveSize(1080.dp, 2340.dp).value, 0.01f)
        org.junit.Assert.assertEquals(216f, personalPlaylistSleeveSize(800.dp, 360.dp).value, 0.01f)
    }

    @Test fun bothAdaptersKeepTheirContentAndPlaylistOverlay() {
        val playlist = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                val palette = rememberArtworkPalette(imageUrl = null)
                val state = rememberLazyListState()
                if (playlist.value) {
                    NativePlaylistDetailFrame(palette, state, 20.dp, heldActions = { Text("Held menu") }) {
                        item { Text("Playlist track") }
                    }
                } else {
                    NativeAlbumDetailFrame(palette, state, PaddingValues(bottom = 20.dp)) {
                        item { Text("Album track") }
                    }
                }
            }
        }
        compose.onNodeWithTag("native-album-detail-frame").assertExists()
        compose.onNodeWithText("Album track").assertExists()
        compose.onNodeWithText("Held menu").assertDoesNotExist()
        compose.runOnIdle { playlist.value = true }
        compose.onNodeWithTag("native-playlist-detail-frame").assertExists()
        compose.onNodeWithText("Playlist track").assertExists()
        compose.onNodeWithText("Held menu").assertExists()
    }
}
