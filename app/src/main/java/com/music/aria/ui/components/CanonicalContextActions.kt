package com.music.aria.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlaylistRemove
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.music.aria.ui.theme.appleMusicKeyColor
import com.music.aria.R
import com.music.aria.ui.icons.AriaIcons
import com.music.aria.ui.icons.PlaylistEditorIcons

/** Stable semantic actions, independent of the requesting screen and provider. */
internal enum class ContextualActionId {
    PLAY, PLAY_FROM_HERE, SHUFFLE, PLAY_NEXT, ADD_TO_QUEUE,
    ADD_TO_PLAYLIST, EDIT_RATING, SELECT, OPEN_ALBUM,
    REMOVE_TRACK, REMOVE_ALBUM, PIN, UNPIN, VIEW_MUSICBRAINZ,
    OPEN_ARTIST, FIND_ARTIST, SHARE, SHARE_LYRICS, ADD_TO_LIBRARY,
    REMOVE_FROM_LIBRARY, REMOVE_FROM_PLAYLIST, START_RADIO, OPEN_DETAILS,
    DOWNLOAD, DOWNLOAD_ALL, RENAME_PLAYLIST, EDIT_PLAYLIST, REORDER_PLAYLIST,
    DELETE_PLAYLIST, DELETE_DOWNLOAD,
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
        CanonicalContextActionRow(action.id, compact = compact, onClick = action.execute)
    }
}

/** Shared semantic row; hosts may retain deliberately distinct presentation. */
@Composable
internal fun CanonicalContextActionRow(
    id: ContextualActionId,
    compact: Boolean = false,
    accent: Color = appleMusicKeyColor(),
    enabled: Boolean = true,
    labelOverride: String? = null,
    iconOverride: ImageVector? = null,
    value: String? = null,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val label = labelOverride ?: when (id) {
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
        ContextualActionId.OPEN_ARTIST -> stringResource(R.string.open_artist)
        ContextualActionId.FIND_ARTIST -> "Buscar artista"
        ContextualActionId.SHARE -> stringResource(R.string.share)
        ContextualActionId.SHARE_LYRICS -> stringResource(R.string.apple_player_share_lyrics)
        ContextualActionId.ADD_TO_LIBRARY -> stringResource(R.string.add_to_library)
        ContextualActionId.REMOVE_FROM_LIBRARY -> stringResource(R.string.remove_from_library)
        ContextualActionId.REMOVE_FROM_PLAYLIST -> stringResource(R.string.remove_from_playlist)
        ContextualActionId.START_RADIO -> stringResource(R.string.start_radio)
        ContextualActionId.OPEN_DETAILS -> stringResource(R.string.open)
        ContextualActionId.DOWNLOAD -> stringResource(R.string.download)
        ContextualActionId.DOWNLOAD_ALL -> stringResource(R.string.download_all)
        ContextualActionId.RENAME_PLAYLIST -> stringResource(R.string.rename)
        ContextualActionId.EDIT_PLAYLIST -> "Editar playlist"
        ContextualActionId.REORDER_PLAYLIST -> stringResource(R.string.reorder_songs)
        ContextualActionId.DELETE_PLAYLIST -> stringResource(R.string.delete_playlist)
        ContextualActionId.DELETE_DOWNLOAD -> stringResource(R.string.delete_download)
    }
    val icon = iconOverride ?: when (id) {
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
        ContextualActionId.OPEN_ARTIST, ContextualActionId.FIND_ARTIST -> Icons.Rounded.Person
        ContextualActionId.SHARE -> Icons.Rounded.Share
        ContextualActionId.SHARE_LYRICS -> Icons.Rounded.ChatBubbleOutline
        ContextualActionId.ADD_TO_LIBRARY, ContextualActionId.REMOVE_FROM_LIBRARY -> Icons.Rounded.Add
        ContextualActionId.REMOVE_FROM_PLAYLIST -> Icons.Rounded.PlaylistRemove
        ContextualActionId.START_RADIO -> Icons.Rounded.Radio
        ContextualActionId.OPEN_DETAILS -> AriaIcons.ChevronRight
        ContextualActionId.DOWNLOAD, ContextualActionId.DOWNLOAD_ALL -> AriaIcons.Download
        ContextualActionId.RENAME_PLAYLIST, ContextualActionId.EDIT_PLAYLIST -> PlaylistEditorIcons.Edit
        ContextualActionId.REORDER_PLAYLIST -> Icons.Rounded.SwapVert
        ContextualActionId.DELETE_PLAYLIST, ContextualActionId.DELETE_DOWNLOAD -> browsePlaylistDeleteIcon()
    }
    if (compact) {
        NativeCompactMenuItem(label = label, icon = icon, enabled = enabled, onClick = onClick)
    } else {
        ActionRow(icon = icon, label = label, value = value, tint = tint, accent = accent, enabled = enabled, onClick = onClick)
    }
}

/** A route is a capability only when its handler is available. */
internal fun resolveTrackAlbumAction(
    player: (() -> Unit)?,
    sourceOwned: (() -> Unit)?,
    canonicalRoute: String?,
    openCanonical: ((String) -> Unit)?,
    legacyAlbumId: String?,
    openLegacy: (String) -> Unit,
): (() -> Unit)? = player ?: sourceOwned
    ?: canonicalRoute?.let { route -> openCanonical?.let { open -> { open(route) } } }
    ?: legacyAlbumId?.let { id -> { openLegacy(id) } }

