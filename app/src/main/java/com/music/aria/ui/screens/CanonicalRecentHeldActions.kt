package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import com.music.aria.ui.components.CanonicalContextActionRows
import com.music.aria.ui.components.ContextualActionId
import com.music.aria.ui.components.contextualActions

/** Local recent additions supply only library capabilities, never acquisition. */
@Composable
internal fun CanonicalRecentHeldActions(
    isPinned: Boolean,
    onPlayNext: () -> Unit,
    onQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onEditRating: () -> Unit,
    onTogglePin: () -> Unit,
) {
    CanonicalContextActionRows(
        contextualActions(
            ContextualActionId.PLAY_NEXT to onPlayNext,
            ContextualActionId.ADD_TO_QUEUE to onQueue,
            ContextualActionId.ADD_TO_PLAYLIST to onAddToPlaylist,
            ContextualActionId.EDIT_RATING to onEditRating,
            (if (isPinned) ContextualActionId.UNPIN else ContextualActionId.PIN) to onTogglePin,
        ),
    )
}
