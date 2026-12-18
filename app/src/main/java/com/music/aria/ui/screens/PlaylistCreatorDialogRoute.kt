package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.diagnostics.Diagnostics
import com.music.aria.playback.CanonicalCollectionIntent

/** New opens have new identity; recreation preserves the active request. */
internal data class PlaylistCreatorInvocation(
    val generation: Long = 0,
    val visible: Boolean = false,
    val v2Id: String? = null,
    val normalId: String? = null,
    val startOnSongs: Boolean = false,
)

internal class PlaylistCreatorHostState(initial: PlaylistCreatorInvocation = PlaylistCreatorInvocation()) {
    var request by mutableStateOf(initial)
        private set

    fun open(v2Id: String? = null, normalId: String? = null, startOnSongs: Boolean = false) {
        request = PlaylistCreatorInvocation(request.generation + 1, true, v2Id, normalId, startOnSongs)
    }

    fun close(generation: Long = request.generation) {
        if (generation == request.generation) request = PlaylistCreatorInvocation(generation)
    }
}

private val playlistCreatorHostSaver = Saver<PlaylistCreatorHostState, ArrayList<Any?>>(
    save = { state -> state.request.let { arrayListOf(it.generation, it.visible, it.v2Id, it.normalId, it.startOnSongs) } },
    restore = { values ->
        PlaylistCreatorHostState(PlaylistCreatorInvocation(values[0] as Long, values[1] as Boolean,
            values[2] as String?, values[3] as String?, values[4] as Boolean))
    },
)

@Composable
internal fun rememberPlaylistCreatorHost(): PlaylistCreatorHostState =
    rememberSaveable(saver = playlistCreatorHostSaver) { PlaylistCreatorHostState() }

/**
 * The Library route remains painted behind this full-screen Android Dialog.
 * Keep the Dialog/editor's expensive Compose call out of AriaApp's huge
 * route-host method: inlining it there exceeded the JVM 64 KiB method limit.
 * All playlist editor callbacks and the native wizard remain unchanged.
 */
@Composable
internal fun PlaylistCreatorDialogRoute(
    request: PlaylistCreatorInvocation,
    onBack: () -> Unit,
    onCollectionAction: (SmartCollectionActionSource, CanonicalCollectionIntent) -> Unit,
) {
    val initialV2Id = request.v2Id
    val initialNormalId = request.normalId
    val startOnNormalSongs = request.startOnSongs
    LaunchedEffect(request.generation) {
        Diagnostics.event(
            category = DiagnosticCategory.UI,
            name = "playlist_wizard_entered",
            metadata = mapOf(
                "mode" to if (initialV2Id != null || initialNormalId != null) "edit" else "create",
            ),
        )
    }
    key(request.generation) {
        SmartPlaylistBuilderScreen(
            onBack = onBack,
            initialV2Id = initialV2Id,
            initialNormalId = initialNormalId,
            startOnNormalSongs = startOnNormalSongs,
            onSavedAction = { id, intent ->
                onCollectionAction(SmartCollectionActionSource.SavedDefinition(id), intent)
            },
            onPreviewAction = { query, intent ->
                onCollectionAction(SmartCollectionActionSource.PreviewQuery(query), intent)
            },
            onSavedV2Action = { id, intent ->
                onCollectionAction(SmartCollectionActionSource.SavedV2Definition(id), intent)
            },
            onPreviewV2Action = { query, ownerId, intent ->
                onCollectionAction(SmartCollectionActionSource.PreviewV2Query(query, ownerId), intent)
            },
        )
    }
}
