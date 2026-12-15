package com.music.aria.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistDetail
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistTrack
import com.music.aria.data.model.UiState

/**
 * Thin route adapter; the original native playlist detail frame owns the
 * layout. Keep extra Compose groups OUTSIDE the 64KB AriaApp method,
 * which the Android and TV Gradle gates compile separately.
 */
@Composable
internal fun CanonicalPublicPlaylistRoute(
    routeKey: String,
    selected: ListenBrainzPublicPlaylist?,
    state: UiState<ListenBrainzPublicPlaylistDetail>,
    listState: LazyListState,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onRetry: (ListenBrainzPublicPlaylist) -> Unit,
    onRecordingPlay: (ListenBrainzPublicPlaylistTrack) -> Unit,
    onCollectionPlay: ((List<ListenBrainzPublicPlaylistTrack>, Boolean) -> Unit)? = null,
    searching: Boolean = false,
    onSearchingChange: (Boolean) -> Unit = {},
    query: String = "",
    onQueryChange: (String) -> Unit = {},
    sort: PlaylistLibrarySort = PlaylistLibrarySort.DEFAULT,
    onRecordingAction: ((ListenBrainzPublicPlaylistTrack, com.music.aria.playback.CanonicalCollectionIntent) -> Unit)? = null,
    onRecordingRowPlay: ((List<ListenBrainzPublicPlaylistTrack>, Int) -> Unit)? = null,
    currentSong: com.music.aria.data.model.Song? = null,
    isPlaying: Boolean = false,
) {
    var held by remember(routeKey) { mutableStateOf(selected) }
    if (selected != null && routeKey == "public_playlist:${selected.mbid}") {
        held = selected
    }
    held?.let { playlist ->
        CanonicalPublicPlaylistDetailScreen(
            playlist = playlist,
            state = if (selected?.mbid == playlist.mbid) state else UiState.Loading,
            listState = listState,
            contentPadding = contentPadding,
            onBack = onBack,
            onRetry = { onRetry(playlist) },
            onRecordingPlay = onRecordingPlay,
            onCollectionPlay = onCollectionPlay,
            onRecordingAction = onRecordingAction,
            onRecordingRowPlay = onRecordingRowPlay,
            currentSong = currentSong,
            isPlaying = isPlaying,
            searching = searching,
            onSearchingChange = onSearchingChange,
            query = query,
            onQueryChange = onQueryChange,
            sort = sort,
        )
    }
}
