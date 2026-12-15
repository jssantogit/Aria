package com.music.aria.ui.components

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import com.music.aria.ui.screens.rememberCanonicalNativeEditionRouteCurrent
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.music.aria.R
import com.music.aria.data.model.BrowseType
import com.music.aria.download.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** A canonical pinned shelf cannot expose queue buttons without real queue callbacks. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class BrowseActionsSheetOptionalQueueActionsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pinnedCanonicalEntityOmitsUnsupportedQueueActions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var pinTaps = 0
        var playlistTaps = 0
        compose.setContent {
            MaterialTheme {
                BrowseActionsSheet(
                    target = BrowseTarget(
                        browseId = null,
                        title = "Album",
                        subtitle = "Artist",
                        type = BrowseType.ALBUM,
                    ),
                    isPinned = true,
                    onTogglePin = { pinTaps++ },
                    onAddToPlaylist = { playlistTaps++ },
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.play_next)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.add_to_queue)).assertDoesNotExist()
        compose.onNodeWithText("Adicionar à playlist").assertExists().performClick()
        compose.onNodeWithText(context.getString(R.string.unpin)).assertExists().performClick()
        assertEquals(1, playlistTaps)
        assertEquals(1, pinTaps)
    }

    @Test fun artistAlbumAndPlaylistAllShareTheExactShortPinLabel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val displayedType = androidx.compose.runtime.mutableStateOf(BrowseType.ARTIST)
        compose.setContent {
            MaterialTheme {
                BrowseActionsSheet(
                    target = BrowseTarget(
                        browseId = null, title = "Example", subtitle = "",
                        type = displayedType.value,
                    ),
                    onTogglePin = {},
                )
            }
        }
        for (type in listOf(BrowseType.ARTIST, BrowseType.ALBUM, BrowseType.PLAYLIST)) {
            compose.runOnIdle { displayedType.value = type }
            compose.onNodeWithText(context.getString(R.string.pin)).assertExists()
            compose.onNodeWithText("Fixar na Biblioteca").assertDoesNotExist()
        }
    }

    @Test fun albumActionsReuseThePlayerHeaderGeometryButKeepTheirOwnCommands() {
        var playlistTaps = 0
        var ratingTaps = 0
        compose.setContent {
            MaterialTheme {
                BrowseActionsSheet(
                    target = BrowseTarget(
                        browseId = "verified-album",
                        title = "ARIRANG",
                        subtitle = "BTS",
                        type = BrowseType.ALBUM,
                    ),
                    onAddToPlaylist = { playlistTaps++ },
                    onEditRating = { ratingTaps++ },
                )
            }
        }
        compose.onNodeWithTag("native-solid-browse-header")
            .assertHeightIsEqualTo(112.dp)
        compose.onNodeWithText("Adicionar à playlist").performClick()
        compose.onNodeWithText("Editar avaliação").performClick()
        assertEquals(1, playlistTaps)
        assertEquals(1, ratingTaps)
    }

    @Test fun nativeBatchWaitingIsScopedToTheExactBrowseRouteNotItsSyntheticQueueId() {
        val route="itunes:br:album:123"
        val synthetic="soulseek-auto:fixture"
        assertTrue(browseActionsDownloadWaiting(route,setOf(route),emptyMap(),
            mapOf(synthetic to DownloadState.Queued)))
        assertFalse(browseActionsDownloadWaiting("itunes:br:album:456",setOf(route),emptyMap(),
            mapOf(synthetic to DownloadState.Running(0.5f))))
        assertFalse(browseActionsDownloadWaiting(route,emptySet(),emptyMap(),
            mapOf(synthetic to DownloadState.Queued)))
    }

    @Test fun explicitNativeEditionShowsPreparationStateAndQueuesOnlyOnTap() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        var taps=0
        compose.setContent {
            MaterialTheme {
                BrowseActionsSheet(
                    target=BrowseTarget(
                        browseId="itunes:br:album:123",
                        title="Album",subtitle="Artist",type=BrowseType.ALBUM,
                    ),
                    onDownloadAll={taps++},
                    downloadAllValue="Preparando…",
                )
            }
        }
        compose.onNodeWithText("Preparando…").assertExists()
        compose.onNodeWithText(context.getString(R.string.download_all)).assertExists().performClick()
        assertEquals(1,taps)
    }

    @Test fun nativeRouteFenceCannotSurviveTargetReplacementOrDisposal() {
        val route=mutableStateOf("itunes:br:album:123")
        val shown=mutableStateOf(true)
        val hostAllowed=mutableStateOf(true)
        var captured:(()->Boolean)?=null
        compose.setContent {
            if(shown.value) {
                val allowed=hostAllowed.value
                val guard=rememberCanonicalNativeEditionRouteCurrent(route.value) { allowed }
                SideEffect { captured=guard }
            }
        }
        lateinit var first:()->Boolean
        lateinit var second:()->Boolean
        lateinit var restored:()->Boolean
        compose.runOnIdle {
            first=checkNotNull(captured)
            assertTrue(first())
            hostAllowed.value=false
        }
        compose.runOnIdle {
            assertFalse(first())
            hostAllowed.value=true
        }
        compose.runOnIdle {
            assertTrue(first())
            route.value="itunes:br:album:456"
        }
        compose.runOnIdle {
            second=checkNotNull(captured)
            assertFalse(first())
            assertTrue(second())
            route.value="itunes:br:album:123"
        }
        compose.runOnIdle {
            restored=checkNotNull(captured)
            assertFalse(first())
            assertFalse(second())
            assertTrue(restored())
            shown.value=false
        }
        compose.runOnIdle { assertFalse(restored()) }
    }

    @Test fun realQueueCallbacksKeepBothExistingActions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var nextTaps = 0
        var queueTaps = 0
        compose.setContent {
            MaterialTheme {
                BrowseActionsSheet(
                    target = BrowseTarget(
                        browseId = "verified-album",
                        title = "Album",
                        subtitle = "Artist",
                        type = BrowseType.ALBUM,
                    ),
                    onPlayNext = { nextTaps++ },
                    onAddToQueue = { queueTaps++ },
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.play_next)).assertExists().performClick()
        compose.onNodeWithText(context.getString(R.string.add_to_queue)).assertExists().performClick()
        assertEquals(1, nextTaps)
        assertEquals(1, queueTaps)
    }
}
