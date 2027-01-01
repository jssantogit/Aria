package com.music.aria.ui

import com.music.aria.data.providers.MusicFeature

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.DetailPage
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.ProviderRuntime
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal const val ARIA_ARTIST_PLAYLIST_SHELF="aria-artist:collections"
internal fun ariaArtistCollectionDefinitions(p:AriaSignedArtistProfile):List<AriaArtistRecipeDefinition> =
    p.collections+listOfNotNull(p.panorama,p.collaborations,p.discovery)+p.decades.sortedByDescending{it.bucket}+p.years.sortedByDescending{it.bucket}

/** The parent artist identity and authorization outlive the opened playlist
 * overlay, but not navigation to a different artist or provider revision. */
internal class AriaArtistAuthorialUiState(private val artistId:String?,private val scope:CoroutineScope){
    private val alive=AtomicBoolean(true)
    private var owner:AriaSignedAuthorialCatalog?=null
    private var profile by mutableStateOf<AriaSignedArtistProfile?>(null)
    private var stationCards by mutableStateOf<List<ShelfItem>>(emptyList())
    private var definitions=emptyList<AriaArtistRecipeDefinition>()
    private var scanned=0
    private var cards by mutableStateOf<List<AriaSignedPlaylistDescriptor>>(emptyList())
    private var limit by mutableIntStateOf(20)
    var loading by mutableStateOf(false);private set
    private var prepared=false
    fun current()=alive.get()&&owner?.isCurrent()==true
    fun close(){alive.set(false);owner=null;profile=null;stationCards=emptyList();cards=emptyList();definitions=emptyList()}
    suspend fun prepare(){
        val id=artistId?:return
        if(prepared||!alive.get())return
        prepared=true
        val gate=ProviderRuntime.gateOrNull()?:return
        val lease=acquireMusicBrainzIndexGenreDiscoveryLease(gate)?:return
        fun permitted()=alive.get()&&lease.isCurrent()&&ProviderRuntime.gateOrNull()===gate
        val cfg=MusicBrainzIndexAndroidRuntime.current()?:return
        val data=withContext(Dispatchers.IO){
            val s=cfg.prepareStaticAuthorial(::permitted)?:return@withContext null
            val p=s.artistProfile(id)?:return@withContext null
            val related=p.relatedSoloCandidates>0 && p.stationVerifiedPool &&
                s.artistMixedStationQueue(p,requireRelated=true)!=null
            Triple(s,p,artistStationOptions(p,related))
        }?:return
        if(!permitted())return
        owner=data.first;profile=data.second;stationCards=data.third;definitions=ariaArtistCollectionDefinitions(data.second)
        load(20)
    }
    private suspend fun load(target:Int){
        val s=owner?:return;val p=profile?:return
        if(!current()||loading)return
        loading=true
        try{
            // Only fully validated signed member routes produce cards. An
            // eligibility profile alone is never shown as a working playlist.
            val start=scanned;val batch=definitions.drop(start).take(20)
            val got=withContext(Dispatchers.IO){batch.mapNotNull{if(s.isCurrent())s.artistPlaylist(p,it)else null}}
            if(!current()||owner!==s||scanned!=start)return
            scanned+=batch.size
            cards=(cards+got).distinctBy{it.id}
            if(cards.size>limit)limit=target
        }finally{loading=false}
    }
    fun augment(page:DetailPage,disabled:Set<MusicFeature> = emptySet()):DetailPage{
        if(!current()||page.browseId!="catalog:ARTIST:$artistId")return page
        val shelves=listOfNotNull(
            cards.take(limit).takeIf{it.isNotEmpty() && MusicFeature.LISTS !in disabled}?.let{HomeShelf("Playlists do artista",it.map(::ariaSignedPlaylistCard),moreBrowseId=ARIA_ARTIST_PLAYLIST_SHELF)},
            stationCards.takeIf{it.isNotEmpty() && MusicFeature.STATIONS !in disabled}?.let{HomeShelf("Estações",it)}
        )
        if(shelves.isEmpty())return page
        return page.copy(sections=page.sections.filterNot{it.moreBrowseId==ARIA_ARTIST_PLAYLIST_SHELF||
            it.items.any{card->card.browseId.orEmpty().startsWith(ARIA_STATION_PREFIX)}}+shelves)
    }
    fun canContinue(shelf:HomeShelf?)=current()&&shelf?.moreBrowseId==ARIA_ARTIST_PLAYLIST_SHELF&&
        (cards.size>limit||scanned<definitions.size)
    fun next(shelf:HomeShelf?){
        if(!canContinue(shelf)||loading)return
        val target=ariaAdvanceVisibleLimit(limit)
        if(cards.size>=target||scanned==definitions.size){limit=target;return}
        scope.launch{load(target)}
    }
    fun openStation(item:ShelfItem):AriaStationRequest?{
        val s=owner?.takeIf{current()}?:return null
        val p=profile?.takeIf{it.stationVerifiedPool && item in stationCards}?:return null
        return AriaStationRequest.Artist(p,s.revision,item.browseId==ARIA_STATION_PREFIX+p.stationId+":related")
    }
    fun open(item:ShelfItem):AriaAuthorialPlaylistHandle?{
        val s=owner?.takeIf{current()}?:return null
        val d=cards.take(limit).singleOrNull{ariaSignedPlaylistCard(it)==item}?:return null
        return AriaSignedPlaylistPresentation(s,d).handle{current()&&owner===s}
    }
}
@Composable internal fun rememberAriaArtistAuthorial(route:String?,tab:Int):AriaArtistAuthorialUiState{
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val credentialRevision=AriaIndexCredentialVault.changes.collectAsStateWithLifecycle().value
    val scope=rememberCoroutineScope()
    val id=route?.takeIf{it.startsWith("catalog:ARTIST:")}?.removePrefix("catalog:ARTIST:")?.takeIf{
        runCatching{UUID.fromString(it).toString()==it}.getOrDefault(false)
    }
    val state=remember(id,tab,policy,credentialRevision){AriaArtistAuthorialUiState(id,scope)}
    DisposableEffect(state){onDispose{state.close()}}
    LaunchedEffect(state){state.prepare()}
    return state
}
