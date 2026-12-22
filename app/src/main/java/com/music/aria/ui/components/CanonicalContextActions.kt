package com.music.aria.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.music.aria.R
import com.music.aria.ui.icons.AriaIcons
import com.music.aria.ui.icons.PlaylistEditorIcons

/** Stable semantic actions, independent of the requesting screen and provider. */
internal enum class ContextualActionId {
    PLAY, PLAY_FROM_HERE, SHUFFLE, PLAY_NEXT, ADD_TO_QUEUE,
    ADD_TO_PLAYLIST, EDIT_RATING, SELECT, OPEN_ALBUM,
    REMOVE_TRACK, REMOVE_ALBUM, PIN, UNPIN, VIEW_MUSICBRAINZ,
}

internal data class ContextualAction(
    val id: ContextualActionId,
    val execute: () -> Unit,
)

/** Callers supply only capabilities actually admitted by their entity/context.
 * The common order is independent of the order in which capabilities arrive. */
internal fun contextualActions(
    vararg capabilities: Pair<ContextualActionId, (() -> Unit)?>,
): List<ContextualAction> {
    require(capabilities.map { it.first }.distinct().size == capabilities.size)
    return capabilities.mapNotNull { (id, callback) ->
        callback?.let { ContextualAction(id, it) }
    }.sortedBy { it.id.ordinal }
}

/** Render one action vocabulary in either existing host geometry.
 * Host-specific interaction gates, dismissals and execution remain intact. */
@Composable
internal fun CanonicalContextActionRows(
    actions: List<ContextualAction>,
    compact: Boolean = true,
) {
    for (action in actions) {
        val label = when (action.id) {
            ContextualActionId.PLAY -> stringResource(R.string.play)
            ContextualActionId.PLAY_FROM_HERE -> "Reproduzir daqui"
            ContextualActionId.SHUFFLE -> stringResource(R.string.shuffle)
            ContextualActionId.PLAY_NEXT -> stringResource(R.string.play_next)
            ContextualActionId.ADD_TO_QUEUE -> stringResource(R.string.add_to_queue)
            ContextualActionId.ADD_TO_PLAYLIST -> stringResource(R.string.add_to_playlist)
            ContextualActionId.EDIT_RATING -> "Editar avaliação"
            ContextualActionId.SELECT -> "Selecionar"
            ContextualActionId.OPEN_ALBUM -> stringResource(R.string.open_album)
            ContextualActionId.REMOVE_TRACK -> "Remover faixa"
            ContextualActionId.REMOVE_ALBUM -> "Remover álbum"
            ContextualActionId.PIN -> stringResource(R.string.pin)
            ContextualActionId.UNPIN -> stringResource(R.string.unpin)
            ContextualActionId.VIEW_MUSICBRAINZ -> "Ver no MusicBrainz"
        }
        val icon = when (action.id) {
            ContextualActionId.PLAY, ContextualActionId.PLAY_FROM_HERE -> Icons.Rounded.PlayArrow
            ContextualActionId.SHUFFLE -> AriaIcons.Shuffle
            ContextualActionId.PLAY_NEXT -> Icons.AutoMirrored.Rounded.PlaylistPlay
            ContextualActionId.ADD_TO_QUEUE -> Icons.AutoMirrored.Rounded.QueueMusic
            ContextualActionId.ADD_TO_PLAYLIST -> PlaylistEditorIcons.Add
            ContextualActionId.EDIT_RATING -> browseRatingActionIcon()
            ContextualActionId.SELECT -> Icons.Rounded.CheckCircle
            ContextualActionId.OPEN_ALBUM, ContextualActionId.REMOVE_ALBUM -> Icons.Rounded.Album
            ContextualActionId.REMOVE_TRACK -> Icons.Rounded.DeleteOutline
            ContextualActionId.PIN, ContextualActionId.UNPIN -> AriaIcons.Pin
            ContextualActionId.VIEW_MUSICBRAINZ -> PlaylistEditorIcons.Link
        }
        if (compact) {
            NativeCompactMenuItem(label = label, icon = icon, onClick = action.execute)
        } else {
            ActionRow(icon = icon, label = label, onClick = action.execute)
        }
    }
}
