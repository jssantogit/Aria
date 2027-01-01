package com.music.aria.ui.screens

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import com.music.aria.data.model.*
import com.music.aria.ui.AriaContributionUiSession
import com.music.aria.ui.CanonicalGenreGranularPagingEffect
import com.music.aria.ui.components.MessageState

/** Uses the existing DetailScreen. This is a data/action adapter, not a
 * separate vendor screen or a new visual layout. */
@Composable internal fun AriaContributionDetailHost(
    state:AriaContributionUiSession.DetailView,
    session:AriaContributionUiSession,
    listState:LazyListState,
    padding:PaddingValues,
    activeShelf:HomeShelf?,
    onActiveShelfChange:(HomeShelf?)->Unit,
){
    val raw=state.snapshot
    if(raw==null){
        if(state.failed)MessageState("Não foi possível carregar os detalhes.")
        else NativeLoadingSpinner()
        return
    }
    val neighbors=com.music.aria.ui.rememberNeighborShelf(raw.page,session)
    var trackLimit by remember(state.key){mutableIntStateOf(20)}
    var limits by remember(state.key){mutableStateOf<Map<String,Int>>(emptyMap())}
    fun limit(title:String)=limits[title]?:20
    fun slot(title:String)=when(title){
        "Álbuns"->if("albums" in raw.continuations)"albums" else "discography"
        "Singles e EPs"->if("singles" in raw.continuations)"singles" else "discography"
        "Discografia","Coletâneas"->"discography"
        else->null
    }
    fun canMore(shelf:HomeShelf):Boolean =
        (neighbors.page.sections.firstOrNull{it.title==shelf.title}?.items?.size?:0)>limit(shelf.title)||
            (slot(shelf.title)?.let{it in raw.continuations}==true)
    fun moreShelf(shelf:HomeShelf){
        if(state.loading||!canMore(shelf))return
        val n=limit(shelf.title)+20;limits=limits+(shelf.title to n)
        val count=neighbors.page.sections.firstOrNull{it.title==shelf.title}?.items?.size?:0
        if(count<n)slot(shelf.title)?.let(session::nextDetail)
    }
    val hasTracks=raw.tracks.size>trackLimit||"tracks" in raw.continuations
    CanonicalGenreGranularPagingEffect(tag=state.key,enabled=activeShelf==null,
        hasMore=hasTracks,loading=state.loading,listState=listState,onLoadMore={
            trackLimit+=20
            if(raw.tracks.size<trackLimit)session.nextDetail("tracks")
        })
    val page=neighbors.page.copy(sections=neighbors.page.sections.map{it.copy(items=it.items.take(limit(it.title)))})
    val credit=session.albumCredit(raw)
    DetailScreen(page=page,currentSong=null,isPlaying=false,listState=listState,
        onSongClick={_,_->},onSongLongPress={},onSongSwipe={},onShuffle={},
        onSectionItemClick={card->onActiveShelfChange(null);if(!neighbors.openExtra(card))session.openRelated(card)},onArtistClick={id,_->
            if(credit!=null&&id==credit.browseId){onActiveShelfChange(null);session.openRelated(credit)}
        },onAddSuggested={},
        sourceAlbumArtistBrowseId=credit?.browseId,sourceAlbumArtistDisplayName=credit?.title,
        contentPadding=padding,activeShelf=activeShelf,onActiveShelfChange=onActiveShelfChange,
        metadataTracks=raw.visibleTracks(trackLimit),sourceArtistTracksRanked=page.type==BrowseType.ARTIST,
        artistShelfCanContinue=::canMore,
        onArtistReleaseLoadMore={activeShelf?.let(::moreShelf)})
}
