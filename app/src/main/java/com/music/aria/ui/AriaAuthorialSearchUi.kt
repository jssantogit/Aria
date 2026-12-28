package com.music.aria.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.SearchFilter
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.ui.screens.NativeCatalogSearchSupplement
import com.music.aria.ui.screens.NativeCatalogSearchUiRow
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

internal data class AriaOwnSearchGenre(val tag:String,val title:String)
private fun ownSearchWords(s:String):List<String>{
    val folded=ariaSearchFold(s).replace(Regex("""\banos\s+(\d{2})\b""")){m->
        val d=m.groupValues[1].toInt();"anos "+(if(d>=30)1900+d else 2000+d)
    }
    return folded.split(' ').filter{it.isNotBlank()&&it !in setOf("de","da","do","dos","das","em","playlist","playlists")}
}
/** Strip only the own editorial format/period tokens, not arbitrary
 * words in an artist name. These strings are lookup hints, not identity. */
internal fun ariaOwnArtistIntent(query:String):String?{
    val raw=query.trim()
    if(raw.isEmpty()||raw.length>160)return null
    val recipe=Regex("""(?i)^(?:panorama|colaborações|colaboracoes|descobertas|estação|estacao|playlists?)\s*[:\-]?\s*(?:de\s+)?""")
    val suffix=Regex("""(?i)\s*[:\-]?\s+(?:panorama|colaborações|colaboracoes|descobertas|playlists?)$""")
    val period=Regex("""(?i)\s*[:\-]?\s+(?:(?:dos\s+)?anos\s+\d{2,4}|em\s+(?:19|20)\d{2})$""")
    val name=raw.replace(recipe,"").replace(suffix,"").replace(period,"").trim().trim(':','-').trim()
    if(name.isBlank()||ownSearchWords(name).isEmpty()||name.all{it.isDigit()})return null
    return name
}
internal fun ariaOwnCollectionTitleMatches(query:String,title:String):Boolean{
    val q=ownSearchWords(query);val t=ownSearchWords(title).toSet()
    return q.isEmpty()||q.all{it in t}
}
internal fun ariaOwnSearchGenres(query:String,genres:List<AriaOwnSearchGenre>):List<AriaOwnSearchGenre>{
    val key=" "+ariaSearchFold(query)+" "
    val matches=genres.mapNotNull{genre->
        val names=listOf(genre.tag,genre.title).map(::ariaSearchFold).filter{it.isNotBlank()&&" $it " in key}
        names.maxByOrNull{it.length}?.let{genre to it.length}
    }
    val strongest=matches.maxOfOrNull{it.second}?:return emptyList()
    return matches.filter{it.second==strongest}.map{it.first}.distinctBy{it.tag}.take(2)
}

/** Own editorial identity comes from the current authenticated Aria index,
 * not a raw external playlist search. Bounded route-based reads, no global
 * scan of millions of artist profiles, no activation or manufactured cards. */
internal class AriaOwnCollectionSearchState(
    private val query:String,private val genres:List<AriaOwnSearchGenre>,private val filter:SearchFilter,
    private val scope:CoroutineScope,
){
    private sealed interface Hit{
        val card:ShelfItem
        data class Playlist(val descriptor:AriaSignedPlaylistDescriptor):Hit{
            override val card get()=ariaSignedPlaylistCard(descriptor)
        }
        data class Station(val descriptor:AriaSignedStationDescriptor,val segment:String):Hit{
            override val card get()=ariaSignedStationCard(descriptor)
        }
    }
    private enum class Kind{GLOBAL,GENRE,CATALOG,STATIONS}
    private data class Lane(val kind:Kind,val segment:String?=null,val cursor:AriaPagedCursor?=null,val exhausted:Boolean=false)
    private val alive=AtomicBoolean(true)
    private var owner:AriaSignedAuthorialCatalog?=null
    private var lanes by mutableStateOf<List<Lane>>(emptyList())
    private var hits by mutableStateOf<List<Hit>>(emptyList())
    private var limit by mutableIntStateOf(20)
    var loading by mutableStateOf(false);private set
    private var turn=0
    fun current()=alive.get()&&owner?.isCurrent()==true
    fun close(){alive.set(false);owner=null;hits=emptyList();lanes=emptyList()}
    private fun matches()=if(current())hits.sortedWith(compareByDescending<Hit>{ariaSearchFold(it.card.title)==ariaSearchFold(query)}
        .thenBy{it.card.title.length})else emptyList()
    val rows:List<NativeCatalogSearchUiRow> get()=matches().take(limit).map{
        NativeCatalogSearchUiRow(requireNotNull(it.card.browseId),it.card.title,it.card.subtitle,it.card.thumbnailUrl,false)
    }
    val hasMore:Boolean get()=current()&&(hits.size>limit||lanes.any{!it.exhausted})
    fun contains(key:String)=current()&&matches().take(limit).any{it.card.browseId==key}
    fun openPlaylist(key:String):AriaAuthorialPlaylistHandle?{
        val s=owner?.takeIf{current()}?:return null
        val hit=matches().take(limit).filterIsInstance<Hit.Playlist>().singleOrNull{it.card.browseId==key}?:return null
        return AriaSignedPlaylistPresentation(s,hit.descriptor).handle{current()&&owner===s}
    }
    fun openStation(key:String):AriaStationRequest?{
        val hit=matches().take(limit).filterIsInstance<Hit.Station>().singleOrNull{it.card.browseId==key}?:return null
        return AriaStationRequest.Genre(hit.segment,hit.descriptor)
    }
    private fun accept(all:List<Hit>){
        if(!current())return
        hits=(hits+all.filter{ariaOwnCollectionTitleMatches(query,it.card.title)}).distinctBy{it.card.browseId}
    }
    suspend fun prepare(){
        if(!alive.get()||query.isBlank()||query.length>160)return
        val selected=ariaOwnSearchGenres(query,genres)
        val words=ownSearchWords(query)
        val global=selected.isEmpty()&&(words.any{it.matches(Regex("(19|20)[0-9]{2}"))}||words.any{it in setOf("musica","anos")})
        val general=selected.isEmpty()&&!global&&words.isEmpty()
        val stationOnly=filter==SearchFilter.ALL&&selected.isEmpty()&&words.any{it in setOf("estacao","estacoes")}
        if(selected.isEmpty()&&!global&&!general&&!stationOnly)return
        val gate=ProviderRuntime.gateOrNull()?:return
        val lease=acquireMusicBrainzIndexGenreDiscoveryLease(gate)?:return
        val cfg=MusicBrainzIndexAndroidRuntime.current()?:return
        fun permitted()=alive.get()&&lease.isCurrent()&&ProviderRuntime.gateOrNull()===gate&&MusicBrainzIndexAndroidRuntime.current()===cfg
        loading=true
        try{
            val prepared=withContext(Dispatchers.IO){
                if(selected.isEmpty()){
                    val s=cfg.prepareStaticAuthorial(::permitted)?:return@withContext null
                    s to emptyList<String>()
                }else{
                    val signed=cfg.prepareStaticGenre(::permitted) as? AriaAuthorialGenreSession?:return@withContext null
                    val s=signed.authorial()?:return@withContext null
                    val segments=selected.mapNotNull{g->signed.route(musicBrainzNativeGenreId(g.tag),canonicalMusicBrainzGenreLabel(g.tag)?:g.tag,"tracks")
                        ?.takeIf{it.startsWith("genre/")}?.removePrefix("genre/")?.substringBefore("/")}
                    s to segments.distinct()
                }
            }?:return
            if(!permitted())return
            owner=prepared.first
            lanes=buildList{
                if(global)add(Lane(Kind.GLOBAL))
                if(general)add(Lane(Kind.CATALOG))
                prepared.second.forEach{segment->
                    add(Lane(Kind.GENRE,segment))
                    if(filter==SearchFilter.ALL)add(Lane(Kind.STATIONS,segment))
                }
                if(stationOnly)add(Lane(Kind.STATIONS))
            }
            // At most six signed page reads on a committed query. Further
            // pages remain user-driven, not a catalogue-wide bulk scan.
            repeat(6){
                if(!current()||hits.size>=20)return@repeat
                val pending=lanes.indices.filter{!lanes[it].exhausted}
                if(pending.isEmpty())return@repeat
                read(pending[turn++%pending.size])
            }
        }finally{loading=false}
    }
    private suspend fun read(index:Int){
        val s=owner?:return;val lane=lanes.getOrNull(index)?:return
        if(!current()||lane.exhausted)return
        val result=withContext(Dispatchers.IO){
            when(lane.kind){
                Kind.GLOBAL->s.globalPlaylists(lane.cursor)?.let{it.rows.map{d->Hit.Playlist(d)} to it.next}
                Kind.GENRE,Kind.CATALOG->s.playlists(lane.segment,lane.cursor)?.let{it.rows.map{d->Hit.Playlist(d)} to it.next}
                Kind.STATIONS->s.stations(lane.segment,lane.cursor)?.let{p->
                    p.rows.mapNotNull{d->
                        val segment=d.scope.takeIf{it.startsWith("genre/")&&it.endsWith("/tracks")}
                            ?.removePrefix("genre/")?.substringBefore("/")?:return@mapNotNull null
                        if(lane.segment!=null&&segment!=lane.segment)null else Hit.Station(d,segment)
                    } to p.next
                }
            }
        }
        if(!current()||owner!==s||lanes.getOrNull(index)!=lane)return
        if(result!=null)accept(result.first)
        lanes=lanes.toMutableList().also{it[index]=lane.copy(cursor=result?.second,exhausted=result?.second==null)}
    }
    fun more(){
        if(!current()||loading)return
        if(hits.size>limit){limit+=20;return}
        val pending=lanes.indices.filter{!lanes[it].exhausted}
        if(pending.isEmpty())return
        limit+=20;loading=true
        scope.launch{try{read(pending[turn++%pending.size])}finally{loading=false}}
    }
}

@Composable internal fun rememberAriaOwnCollectionSearch(query:String,filter:SearchFilter,
    enabled:Boolean,genres:List<AriaOwnSearchGenre>):AriaOwnCollectionSearchState{
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val credentialRevision=AriaIndexCredentialVault.changes.collectAsStateWithLifecycle().value
    val scope=rememberCoroutineScope()
    val state=remember(query,filter,enabled,genres,policy,credentialRevision){
        AriaOwnCollectionSearchState(query,genres,filter,scope)
    }
    DisposableEffect(state){onDispose{state.close()}}
    LaunchedEffect(state,enabled){if(enabled&&filter in setOf(SearchFilter.ALL,SearchFilter.PLAYLISTS))state.prepare()}
    return state
}

@Composable internal fun rememberVerifiedSearchWithOwnCollections(
    native:NativeCatalogSearchSupplement?,own:AriaOwnCollectionSearchState,
    query:String,filter:SearchFilter,onPlaylist:(AriaAuthorialPlaylistHandle)->Unit,
    onStation:(AriaStationRequest,String)->Unit,
):NativeCatalogSearchSupplement?{
    if(filter !in setOf(SearchFilter.ALL,SearchFilter.PLAYLISTS))return native
    val ownRows=own.rows
    if(native==null&&!own.current()&&!own.loading)return null
    val rows=(ownRows.filter{ariaSearchFold(it.title)==ariaSearchFold(query)}+
        native?.rows.orEmpty()+ownRows).distinctBy{it.key}
    var limit by remember(query,filter){mutableIntStateOf(20)}
    var nextOwn by remember(query,filter){mutableStateOf(false)}
    return NativeCatalogSearchSupplement(rows.take(limit),rows.size>limit||native?.hasMore==true||own.hasMore,
        native?.loading==true||own.loading,
        onOpen={key->
            if(own.contains(key)){
                own.openPlaylist(key)?.let(onPlaylist)?:own.openStation(key)?.let{onStation(it,key)}
            }else native?.onOpen?.invoke(key)
        },onLoadMore={
            if(rows.size>limit)limit+=20
            else {
                limit+=20
                if(native?.hasMore==true&&own.hasMore){if(nextOwn)own.more()else native.onLoadMore();nextOwn=!nextOwn}
                else if(native?.hasMore==true)native.onLoadMore()
                else if(own.hasMore)own.more()
            }
        })
}
