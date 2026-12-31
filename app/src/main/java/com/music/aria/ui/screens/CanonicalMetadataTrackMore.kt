package com.music.aria.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.music.aria.playback.CanonicalCollectionIntent
import com.music.aria.ui.components.CanonicalTrackContextMenu
import com.music.aria.ui.components.ContextualActionId
import com.music.aria.ui.components.TrackMenuEntry
import com.music.aria.ui.icons.PlaylistEditorIcons
import com.music.aria.ui.components.trackMenuEntries

/** Adapter for verified metadata-only recordings. Never infer playback capability. */
@Composable
internal fun CanonicalMetadataRecordingHeldActions(
    recordingId: String,
    title: String,
    artist: String,
    onDismiss: () -> Unit,
    onRate: (String) -> Unit,
    onAddToPlaylist: (String, String, String) -> Unit,
    onPlayback: ((CanonicalCollectionIntent) -> Unit)? = null,
) {
    if (!isVerifiedCatalogRecordingId(recordingId)) return
    val context = LocalContext.current.applicationContext
    fun play(intent: CanonicalCollectionIntent): (() -> Unit)? =
        onPlayback?.let { execute -> { onDismiss(); execute(intent) } }
    CanonicalTrackContextMenu(
        trackMenuEntries(
            ContextualActionId.PLAY to play(CanonicalCollectionIntent.PLAY_NOW),
            ContextualActionId.PLAY_NEXT to play(CanonicalCollectionIntent.ADD_NEXT),
            ContextualActionId.ADD_TO_QUEUE to play(CanonicalCollectionIntent.ADD_TO_QUEUE),
        ) + TrackMenuEntry.Action(
            ContextualActionId.EDIT_RATING,
            execute = { onDismiss(); onRate(recordingId) },
            label = "Avaliar faixa",
            icon = PlaylistEditorIcons.RatingPlain,
        ) + trackMenuEntries(
            ContextualActionId.ADD_TO_PLAYLIST to { onDismiss(); onAddToPlaylist(recordingId, title, artist) },
            ContextualActionId.VIEW_MUSICBRAINZ to catalogSourceViewAction(
                "https://musicbrainz.org/recording/$recordingId",
                isCurrent = { true }, onDismiss = onDismiss,
            ) { source ->
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(source))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
        ),
    )
}
