package com.music.aria.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.music.aria.ui.icons.PlaylistEditorIcons
import com.music.aria.ui.theme.appleMusicKeyColor

/** The track menu consumes capabilities, never provider IDs or page routes. */
internal sealed interface TrackMenuEntry {
    data class Action(
        val id: ContextualActionId,
        val execute: () -> Unit,
        val enabled: Boolean = true,
        val label: String? = null,
        val icon: ImageVector? = null,
    ) : TrackMenuEntry

    /** Existing stateful actions (download progress, verified rating, loading). */
    class Content(val render: @Composable () -> Unit) : TrackMenuEntry
}

internal fun trackMenuEntries(
    vararg capabilities: Pair<ContextualActionId, (() -> Unit)?>,
): List<TrackMenuEntry> = contextualActions(*capabilities).map {
    TrackMenuEntry.Action(it.id, it.execute)
}

/** Catalogue rows share this capability mapping, not their provider or admission logic. */
internal fun catalogTrackMenuEntries(
    onPlay: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onEditRating: (() -> Unit)? = null,
    onOpen: (() -> Unit)? = null,
    openAlbum: Boolean = false,
    openLabel: String? = null,
    onShare: (() -> Unit)? = null,
    isPinned: Boolean = false,
    onTogglePin: (() -> Unit)? = null,
    onViewSource: (() -> Unit)? = null,
    sourceLabel: String? = null,
    onGenreStation: (() -> Unit)? = null,
): List<TrackMenuEntry> = buildList {
    addAll(trackMenuEntries(
        ContextualActionId.PLAY to onPlay,
        ContextualActionId.PLAY_NEXT to onPlayNext,
        ContextualActionId.ADD_TO_QUEUE to onAddToQueue,
        ContextualActionId.ADD_TO_PLAYLIST to onAddToPlaylist,
        ContextualActionId.EDIT_RATING to onEditRating,
    ))
    onGenreStation?.let {
        add(TrackMenuEntry.Action(ContextualActionId.START_RADIO, it, label = "Estação pelo gênero da faixa"))
    }
    onOpen?.let {
        add(TrackMenuEntry.Action(
            if (openAlbum) ContextualActionId.OPEN_ALBUM else ContextualActionId.OPEN_DETAILS,
            it, label = openLabel,
        ))
    }
    onShare?.let { add(TrackMenuEntry.Action(ContextualActionId.SHARE, it)) }
    onTogglePin?.let {
        add(TrackMenuEntry.Action(if (isPinned) ContextualActionId.UNPIN else ContextualActionId.PIN, it))
    }
    onViewSource?.let {
        add(TrackMenuEntry.Action(ContextualActionId.VIEW_MUSICBRAINZ, it,
            label = sourceLabel, icon = PlaylistEditorIcons.Globe))
    }
}

/** One body for track actions; a held-card host may choose its existing plate geometry. */
@Composable
internal fun CanonicalTrackContextMenu(
    entries: List<TrackMenuEntry>,
    compact: Boolean = true,
    scrollableMenu: Boolean = false,
    accent: Color = appleMusicKeyColor(),
) {
    val rows: @Composable () -> Unit = {
        for ((index,entry) in entries.withIndex()) {
            if(scrollableMenu && index>0 && entry is TrackMenuEntry.Action && entry.id in setOf(
                ContextualActionId.ADD_TO_PLAYLIST,ContextualActionId.OPEN_ALBUM,ContextualActionId.OPEN_DETAILS,ContextualActionId.SHARE)) {
                NativeCompactMenuDivider()
            }
            when (entry) {
                is TrackMenuEntry.Action -> CanonicalContextActionRow(
                    entry.id, compact = compact, accent = accent, enabled = entry.enabled,
                    labelOverride = entry.label, iconOverride = entry.icon ?: if(scrollableMenu) when(entry.id) {
                        ContextualActionId.SHARE -> PlaylistEditorIcons.Share
                        ContextualActionId.ADD_TO_QUEUE -> com.music.aria.ui.icons.AriaIcons.Queue
                        else -> null
                    } else null, onClick = entry.execute,
                )
                is TrackMenuEntry.Content -> entry.render()
            }
        }
    }
    if (scrollableMenu) {
        CompositionLocalProvider(LocalActionRowStyle provides ActionRowStyle.Menu) {
            Column(
                Modifier.fillMaxWidth()
                    .then(if (LocalCatalogSheet.current) Modifier else Modifier
                    .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.85f)
                    .verticalScroll(rememberScrollState())),
            ) { NativeCompactHeldRows { rows() } }
        }
    } else rows()
}
