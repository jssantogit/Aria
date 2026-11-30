package com.music.aria.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.aria.data.model.Song
import com.music.aria.data.remote.RemoteArtworkStore

/** A late metadata update can change artwork without changing the track ID.
 * Include the supplied thumbnail in the state/effect identity. */
internal fun remoteArtworkResolutionKey(song: Song?): Pair<String, String?>? =
    song?.let { it.videoId to it.thumbnailUrl?.takeIf(String::isNotBlank) }

/**
 * A drawable art URL for [song]: its own thumbnail when it has one, else the
 * embedded picture pulled out of the remote file and cached — else null.
 *
 * The extraction only ever runs for remote-library tracks with no thumbnail;
 * every other row resolves synchronously to what it already had, so this is
 * safe to call from shared components like [SongRow] that draw every library
 * in the app. Keyed on the track ID and supplied thumbnail, so a recycled
 * row re-resolves and a late thumbnail replaces an earlier miss.
 */
@Composable
fun rememberRemoteArtworkUrl(song: Song?): String? {
    val context = LocalContext.current
    val key = remoteArtworkResolutionKey(song)
    val supplied = key?.second
    var resolved by remember(key) { mutableStateOf(supplied) }
    LaunchedEffect(key) {
        if (song != null && supplied == null &&
            (song.videoId.startsWith("webdav:") || song.videoId.startsWith("smb:"))
        ) {
            resolved = RemoteArtworkStore.resolveArt(context, song)
        }
    }
    return supplied ?: resolved
}
