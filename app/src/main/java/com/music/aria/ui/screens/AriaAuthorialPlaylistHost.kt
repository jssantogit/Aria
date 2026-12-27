package com.music.aria.ui.screens

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import com.music.aria.ui.AriaAuthorialPlaylistHandle
import com.music.aria.ui.CanonicalGenreGranularPagingEffect
import com.music.aria.ui.components.MessageState

/** Original playlist metadata from a signed catalog snapshot, on the same
 * detail compositor. Cover generation and streaming are separate work. */
@Composable internal fun AriaAuthorialPlaylistHost(
    handle:AriaAuthorialPlaylistHandle,
    listState:LazyListState,
    padding:PaddingValues,
    onRecording:(CanonicalCatalogSearchRow)->Unit,
){
    if(!handle.current()){
        MessageState("Esta playlist não está disponível.")
        return
    }
    val playlist=handle.playlist
    var limit by remember(playlist.id,playlist.revision){mutableIntStateOf(20)}
    CanonicalGenreGranularPagingEffect(tag=playlist.key,enabled=handle.current(),
        hasMore=playlist.members.size>limit,loading=false,listState=listState,
        onLoadMore={limit=(limit+20).coerceAtMost(playlist.members.size)})
    DetailScreen(page=playlist.page(),currentSong=null,isPlaying=false,
        onSongClick={_,_->},onSongLongPress={},onSongSwipe={},onShuffle={},
        onSectionItemClick={},onArtistClick={_,_->},onAddSuggested={},contentPadding=padding,
        listState=listState,canonicalTracks=playlist.members.take(limit),
        onCanonicalTrackPlay={row->if(handle.contains(row))onRecording(row)})
}
