package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import com.music.aria.ui.theme.themeArtworkPalette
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
class NativeArtistPublicTopSectionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun metadataOnlyArtistRecordingIsNotClickableAndOffersMetadataMenu() {
        val artist = "b7ffd2af-418f-4be2-bdd1-22f8b48613da"
        val correct = CanonicalCatalogSearchRow(
            musicBrainzId = "13dd61c7-ce73-4e97-9f0c-9f0e53144411",
            kind = CanonicalSearchKind.RECORDING,
            title = "Canonical recording", subtitle = "Artist",
            artistScopeMbid = artist,
        )
        val unrelated = correct.copy(
            musicBrainzId = "22ad712e-ce73-9f0c-9f0e53144411",
            title = "Other identity",
            artistScopeMbid = "b7ffd2af-418f-4be2-bdd1-22f8b48613db",
        )
        val opened = mutableListOf<String>()
        val held = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                NativeArtistPublicTopSection(
                    // Incoming browse MBIDs may use uppercase hex. Identity
                    // normalization must not make the verified shelf disappear.
                    artistMbid = artist.uppercase(),
                    rows = listOf(correct, unrelated),
                    palette = themeArtworkPalette(),
                    onRecordingOpen = { opened += it.musicBrainzId },
                    onRecordingHold = { held += it.musicBrainzId },
                )
            }
        }
        compose.onNodeWithText("Canonical recording").assertExists()
        // Artist identity already appears in the page header; an unverified
        // edition must not fall back to repeating that same artist byline.
        compose.onNodeWithText("Artist").assertDoesNotExist()
        compose.onNodeWithText("Other identity").assertDoesNotExist()
        compose.onNodeWithText("Canonical recording").assertHasNoClickAction()
        compose.onNodeWithTag("native-track-held-more", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("artist-top-row-${correct.musicBrainzId}")
            .performTouchInput { longClick() }
        // No metadata-only playback or per-row Popup. The global host owns it.
        compose.onNodeWithText("Ver no MusicBrainz").assertDoesNotExist()
        compose.onNodeWithTag("native-compact-overflow").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(correct.musicBrainzId, correct.musicBrainzId), held)
            assertEquals(emptyList<String>(), opened)
        }
    }

    @Test fun unrankedCatalogArtistSharesTrackShelfWithoutInventingPopularityOrPlayback() {
        val artist = "b7ffd2af-418f-4be2-bdd1-22f8b48613da"
        val recording = CanonicalCatalogSearchRow(
            musicBrainzId = "13dd61c7-ce73-4e97-9f0c-9f0e53144411",
            kind = CanonicalSearchKind.RECORDING,
            title = "Verified metadata track",
            subtitle = "Artist",
            artistScopeMbid = artist,
            hasCatalogedAsset = true,
        )
        compose.setContent {
            MaterialTheme {
                NativeArtistPublicTopSection(
                    artistMbid = artist,
                    rows = listOf(recording),
                    palette = themeArtworkPalette(),
                    title = "Faixas",
                    onRecordingOpen = null,
                )
            }
        }
        compose.onNodeWithText("Faixas").assertExists()
        compose.onNodeWithText("Verified metadata track").assertExists()
        compose.onNodeWithText("Verified metadata track").assertHasNoClickAction()
        compose.onNodeWithTag("native-track-held-more", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("artist-top-row-${recording.musicBrainzId}").assertExists()
    }

    @Test fun sampledPopularityUsesTopTracksTitleWithoutTechnicalCaption() {
        val artist = "b7ffd2af-418f-4be2-bdd1-22f8b48613da"
        val row = CanonicalCatalogSearchRow(
            musicBrainzId = "13dd61c7-ce73-4e97-9f0c-9f0e53144411",
            kind = CanonicalSearchKind.RECORDING,
            title = "Sample recording",
            subtitle = "Artist",
            artistScopeMbid = artist,
        )
        compose.setContent {
            MaterialTheme {
                NativeArtistPublicTopSection(
                    artistMbid = artist,
                    rows = listOf(row),
                    palette = themeArtworkPalette(),
                    sampled = true,
                    onRecordingOpen = {},
                )
            }
        }
        compose.onNodeWithText("Populares no catálogo").assertDoesNotExist()
        compose.onNodeWithText("Amostra de gravações com contagens verificadas").assertDoesNotExist()
        compose.onNodeWithText("Sample recording").assertExists()
    }


    @Test fun exactCatalogedAssetRowStartsPlaybackCallbackWithoutOpeningMetadataScreen() {
        val artist = "b7ffd2af-418f-4be2-bdd1-22f8b48613da"
        val playable = CanonicalCatalogSearchRow(
            musicBrainzId = "13dd61c7-ce73-4e97-9f0c-9f0e53144411",
            kind = CanonicalSearchKind.RECORDING,
            title = "Playable official song", subtitle = "Artist",
            artistScopeMbid = artist,
            hasCatalogedAsset = true,
        )
        val played = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                NativeArtistPublicTopSection(
                    artistMbid = artist,
                    rows = listOf(playable),
                    palette = themeArtworkPalette(),
                    onRecordingOpen = { played += it.musicBrainzId },
                )
            }
        }
        compose.onNodeWithText("Playable official song").performClick()
        compose.runOnIdle { assertEquals(listOf(playable.musicBrainzId), played) }
    }

}
