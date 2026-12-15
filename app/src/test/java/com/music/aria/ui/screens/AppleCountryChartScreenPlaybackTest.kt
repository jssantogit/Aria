package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.music.aria.data.catalog.metadata.AppleChartSong
import com.music.aria.data.catalog.metadata.AppleCountryChart
import com.music.aria.data.catalog.metadata.knownAppleChartTerritory
import com.music.aria.data.model.UiState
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
class AppleCountryChartScreenPlaybackTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rowDelegatesToLocalFirstActionEvenWhenNoPreviewExists() {
        val row = AppleChartSong(
            position = 1,
            songId = 44,
            country = "br",
            title = "Magnetic",
            artistName = "ILLIT",
            artworkUrl = null,
            officialUrl = "https://music.apple.com/br/album/magnetic/1?i=44",
            nativeBrowseId = "apple_music_web:br:song:44",
            hasAudioPreview = false,
        )
        var clicked: AppleChartSong? = null
        compose.setContent {
            MaterialTheme {
                AppleCountryChartScreen(
                    territory = knownAppleChartTerritory("br")!!,
                    state = UiState.Success(AppleCountryChart(
                        territory = knownAppleChartTerritory("br")!!,
                        songs = listOf(row),
                        fetchedAtMs = 123L,
                        sourceRowCount = 1,
                    )),
                    onBack = {},
                    onRetry = {},
                    contentPadding = PaddingValues(0.dp),
                    onSongClick = { clicked = it },
                )
            }
        }
        compose.onNodeWithText("1. Magnetic").performClick()
        compose.runOnIdle { assertEquals(row, clicked) }
    }
}
