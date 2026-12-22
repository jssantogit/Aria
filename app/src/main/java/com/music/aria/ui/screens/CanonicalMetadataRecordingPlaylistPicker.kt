package com.music.aria.ui.screens

import androidx.compose.runtime.Composable

/** Recording adapter; metadata identification and saved-playlist UI are shared
 * with album, edition and public-playlist import. */
@Composable
internal fun CanonicalMetadataRecordingPlaylistPicker(
    recordingId: String,
    title: String,
    artist: String,
    onDismiss: () -> Unit,
) = CanonicalMetadataRecordingPlaylistPicker(recordingId, title, artist, { true }, onDismiss)

@Composable
internal fun CanonicalMetadataRecordingPlaylistPicker(
    recordingId: String,
    title: String,
    artist: String,
    isCurrent: () -> Boolean,
    onDismiss: () -> Unit,
) {
    CanonicalMetadataPlaylistPicker(
        target = CatalogSearchPlaylistTarget(CanonicalSearchKind.RECORDING, recordingId, title, artist),
        onDismiss = onDismiss,
        isCurrent = isCurrent,
    )
}
