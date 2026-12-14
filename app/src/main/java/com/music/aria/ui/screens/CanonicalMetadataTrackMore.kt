package com.music.aria.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.QueueMusic
import com.music.aria.playback.CanonicalCollectionIntent
import androidx.compose.ui.platform.LocalContext

/** Actions for a verified catalog RecordingId. May be hosted in the shared
 * frosted HeldContextMenu, including metadata-only tracks without MediaAsset.
 * No provider availability or playback is inferred from the MBID. */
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
    if (onPlayback != null) {
        com.music.aria.ui.components.NativeCompactMenuItem(
            label = "Reproduzir", icon = Icons.Rounded.PlayArrow,
            onClick = { onDismiss(); onPlayback(CanonicalCollectionIntent.PLAY_NOW) },
        )
        com.music.aria.ui.components.NativeCompactMenuItem(
            label = "Reproduzir a seguir", icon = Icons.Rounded.PlaylistPlay,
            onClick = { onDismiss(); onPlayback(CanonicalCollectionIntent.ADD_NEXT) },
        )
        com.music.aria.ui.components.NativeCompactMenuItem(
            label = "Adicionar à fila", icon = Icons.Rounded.QueueMusic,
            onClick = { onDismiss(); onPlayback(CanonicalCollectionIntent.ADD_TO_QUEUE) },
        )
    }
    com.music.aria.ui.components.NativeCompactMenuItem(
        label = "Avaliar faixa",
        icon = com.music.aria.ui.icons.PlaylistEditorIcons.RatingPlain,
        onClick = {
                    onDismiss()
                    onRate(recordingId)
                },
            )
    com.music.aria.ui.components.NativeCompactMenuItem(
        label = "Adicionar à playlist",
        icon = com.music.aria.ui.icons.PlaylistEditorIcons.Add,
        onClick = {
                    onDismiss()
                    onAddToPlaylist(recordingId, title, artist)
                },
            )
    com.music.aria.ui.components.NativeCompactMenuItem(
        label = "Ver no MusicBrainz",
        icon = com.music.aria.ui.icons.PlaylistEditorIcons.Link,
        onClick = {
                    onDismiss()
                    val url = "https://musicbrainz.org/recording/$recordingId"
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
            )

}
