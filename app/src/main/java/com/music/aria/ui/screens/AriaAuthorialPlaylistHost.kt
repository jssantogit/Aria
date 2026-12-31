package com.music.aria.ui.screens

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import com.music.aria.ui.AriaAuthorialPlaylistHandle
import com.music.aria.ui.stationDecade
import com.music.aria.ui.CanonicalGenreGranularPagingEffect
import com.music.aria.ui.components.MessageState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Original playlist metadata from a signed catalog snapshot, on the same
 * detail compositor. Cover generation and streaming are separate work. */
@Composable internal fun AriaAuthorialPlaylistHost(
    handle:AriaAuthorialPlaylistHandle,
    listState:LazyListState,
    padding:PaddingValues,
    onCollection:(com.music.aria.ui.AriaAuthorialPlaybackSelection)->Unit,
    onMembershipUnavailable:()->Unit,
    onStation:()->Unit,
    onTrackHold:(CanonicalCatalogSearchRow)->Unit,
){
    if(!handle.current()){
        MessageState("Esta playlist não está disponível.")
        return
    }
    val playlist=handle.playlist
    val signed=handle.signed
    var rows by remember(handle){mutableStateOf(signed?.rows?:playlist.members)}
    var limit by remember(handle){mutableIntStateOf(20)}
    var loading by remember(handle){mutableStateOf(false)}
    var requested by remember(handle){mutableIntStateOf(0)}
    var preparingPlayback by remember(handle){mutableStateOf(false)}
    val playbackScope=rememberCoroutineScope()
    fun requestPlayback(clicked:CanonicalCatalogSearchRow?,shuffle:Boolean){
        if(preparingPlayback||!handle.current()||clicked!=null&&!handle.contains(clicked))return
        preparingPlayback=true
        playbackScope.launch {
            try{
                val selection=withContext(Dispatchers.IO){handle.playback(clicked,shuffle)}
                if(!handle.current())return@launch
                if(signed!=null)rows=signed.rows
                if(selection==null)onMembershipUnavailable()
                else onCollection(selection)
            }finally{preparingPlayback=false}
        }
    }
    LaunchedEffect(handle,requested){
        if(signed!=null&&handle.current()&&rows.size<limit&&signed.hasMore()){
            loading=true
            try{
                withContext(Dispatchers.IO){signed.load()}
                if(handle.current())rows=signed.rows
            }finally{loading=false}
        }
    }
    CanonicalGenreGranularPagingEffect(tag=playlist.key,enabled=handle.current(),
        hasMore=rows.size>limit||signed?.hasMore()==true,loading=loading,listState=listState,
        onLoadMore={limit=(limit+20).coerceAtMost(signed?.descriptor?.memberCount?:playlist.members.size);requested++})
    DetailScreen(page=playlist.page(),currentSong=null,isPlaying=false,
        onSongClick={_,_->},onSongLongPress={},onSongSwipe={},onShuffle={},
        onSectionItemClick={},onArtistClick={_,_->},onAddSuggested={},contentPadding=padding,
        listState=listState,canonicalTracks=rows.take(limit),
        onCanonicalTrackHold=onTrackHold,
        playlistStationDecade=handle.stationDecade(),
        onPlaylistStation=if(com.music.aria.ui.ariaPlaylistStationEnabled())onStation else null,
        onCanonicalTrackPlay={row->requestPlayback(row,false)},
        onCanonicalCollectionPlay={_,_,shuffle->requestPlayback(null,shuffle)})
}
