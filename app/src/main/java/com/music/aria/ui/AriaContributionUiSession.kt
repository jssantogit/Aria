package com.music.aria.ui

import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.model.*
import com.music.aria.data.providers.*
import com.music.aria.data.spotify.SpotifyLibrary
import com.music.aria.ui.screens.NativeMetadataTrack
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Native metadata contributions into the existing global search and detail
 * surfaces. Never dispatch before a committed query and never synthesize a
 * playable Song. Each source keeps its own cursor, capability and identity. */
internal class AriaContributionUiSession(
    private val scope:CoroutineScope,
    private val gate:()->ProviderPolicyGate?,
    private val adapterFactory:(ProviderPolicyGate)->List<CatalogSearchAdapter> = { nativeCatalogContributionAdapters(it) },
    private val detailFactory:((ProviderPolicyGate)->List<AriaNativeDetailSource>)?=null,
) {
    private data class Lane(val provider:ProviderKey,val kind:CatalogSearchKind)
    private data class LanePage(
        val page:Int=0,val cursor:CatalogSearchContinuation?=null,val exhausted:Boolean=false,
        val loading:Boolean=false,
    )
    internal data class SearchView(
        val query:String="",val rows:List<CatalogSearchItem> = emptyList(),
        val visibleLimit:Int=20,val hasMore:Boolean=false,val loading:Boolean=false,
    )
    internal data class DetailView(
        val key:String,val title:String,val snapshot:AriaNativeDetailSnapshot?=null,
        val loading:Boolean=true,val failed:Boolean=false,val origin:String?=null,
    )
    private data class Frame(
        val key:String,val title:String,val lease:ProviderReadLease,
        val reader:AriaNativeDetailReader?,val view:DetailView,
    )

    private val _search=MutableStateFlow(SearchView())
    val search=_search.asStateFlow()
    private val _detail=MutableStateFlow<DetailView?>(null)
    val detail=_detail.asStateFlow()
    private var owner:ProviderPolicyGate?=null
    private var reader:AriaCatalogContributionReader?=null
    private var cacheOwner:ProviderPolicyGate?=null
    private var cacheKeys=emptySet<ProviderKey>()
    private var cacheAuth:SpotifyLibrary.Auth?=null
    private var cachedAdapters=emptyList<CatalogSearchAdapter>()
    private var kinds=emptySet<CatalogSearchKind>()
    private var generation=0L
    private val jobs=mutableMapOf<Lane,Job>()
    private val lanes=linkedMapOf<Lane,LanePage>()
    private val items=mutableListOf<Pair<Lane,CatalogSearchItem>>()
    private var laneTurn=0
    private var detailJob:Job?=null
    private val stack=mutableListOf<Frame>()
    private val searchKey get()=_search.value.query

    private fun admitted(lane:Lane):Boolean =
        owner!=null&&gate()===owner&&owner?.open(ProviderCapability.CATALOG_SEARCH,lane.provider)!=null

    private fun sourceKey(item:CatalogSearchItem):String? {
        val i=item.identity
        val kind=when(i.kind){CatalogSearchKind.ARTIST->"artist";CatalogSearchKind.ALBUM->"album";CatalogSearchKind.TRACK->"song"}
        return when(i.provider){
            BuiltInProviderKeys.YOUTUBE_MUSIC->i.storefront?.let{m->
                "youtube_music:$m:$kind:${i.nativeId}".takeIf{YouTubeMusicScopedId.parse(it)!=null}}
            BuiltInProviderKeys.SPOTIFY->runCatching{
                Key(when(i.kind){CatalogSearchKind.ARTIST->Kind.ARTIST;CatalogSearchKind.ALBUM->Kind.ALBUM;CatalogSearchKind.TRACK->Kind.TRACK},i.nativeId).uri
            }.getOrNull()
            else->null
        }
    }

    fun cardKey(item:CatalogSearchItem):String?=sourceKey(item)
    private fun publish(){
        val rows=items.filter{admitted(it.first)&&sourceKey(it.second)!=null}
            .map{it.second}.distinctBy{it.identity}
        _search.value=_search.value.copy(rows=rows,
            hasMore=rows.size>_search.value.visibleLimit||lanes.any{(l,p)->admitted(l)&&!p.exhausted},
            loading=lanes.any{(l,p)->admitted(l)&&p.loading})
    }
    fun clear(){
        generation++;jobs.values.forEach{it.cancel()};jobs.clear();lanes.clear();items.clear()
        owner=null;reader=null;kinds=emptySet();laneTurn=0;_search.value=SearchView()
        closeAllDetails()
    }
    fun leaveSearch(editorialSurface:String?){
        val root=stack.firstOrNull()
        if(editorialSurface==null||root?.view?.origin!=editorialSurface){clear();return}
        generation++;jobs.values.forEach{it.cancel()};jobs.clear();lanes.clear();items.clear()
        reader=null;kinds=emptySet();laneTurn=0;_search.value=SearchView()
        purgeDetails()
    }
    fun openEditorial(card:ShelfItem,surface:String,accept:(ShelfItem)->Boolean){
        if(surface!="home"&&!surface.startsWith("genre:"))return
        val g=gate()?:return
        val route=AriaNativeDetailRoute.parse(card.browseId)?:return
        if(card.videoId!=null||!accept(card))return
        val lease=ProviderReadLease.acquire(g,listOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to route.provider))?:return
        closeAllDetails();owner=g
        begin(card,lease,surface,accept)
    }
    fun closeAllDetails(){detailJob?.cancel();detailJob=null;stack.forEach{it.reader?.clear()};stack.clear();_detail.value=null}
    fun backDetail():Boolean{
        if(stack.isEmpty())return false
        detailJob?.cancel();detailJob=null
        stack.removeAt(stack.lastIndex).reader?.clear()
        purgeDetails()
        return true
    }
    private fun purgeDetails(){
        val revoked=stack.indexOfFirst{!it.lease.isCurrent()||owner!==gate()}
        if(revoked>=0){detailJob?.cancel();while(stack.size>revoked)stack.removeAt(stack.lastIndex).reader?.clear()}
        _detail.value=stack.lastOrNull()?.view
    }
    fun start(query:String,requested:Set<CatalogSearchKind>){
        val current=gate()
        val text=query.trim()
        if(text.isBlank()||requested.isEmpty()||current==null){if(searchKey.isNotEmpty())clear();return}
        if(current!==owner||text!=searchKey||requested!=kinds){
            clear();owner=current;kinds=requested
            _search.value=SearchView(query=text)
        }
        purgeDetails()
        val keys=current.ordered(ProviderCapability.CATALOG_SEARCH).map{it.key}.toSet()
            .intersect(setOf(BuiltInProviderKeys.YOUTUBE_MUSIC,BuiltInProviderKeys.SPOTIFY))
        val auth=SpotifyLibrary.auth
        if(cacheOwner!==current||cacheKeys!=keys||cacheAuth!==auth){
            cachedAdapters=adapterFactory(current)
            cacheOwner=current;cacheKeys=keys;cacheAuth=auth
        }
        val nextReader=AriaCatalogContributionReader({gate()},cachedAdapters)
        reader=nextReader
        val eligible=requested.flatMap{kind->nextReader.eligible(kind).map{Lane(it,kind)}}.toSet()
        for(lane in lanes.keys.toList())if(lane !in eligible){
            jobs.remove(lane)?.cancel();lanes.remove(lane);items.removeAll{it.first==lane}
        }
        for(lane in eligible)if(lane !in lanes){lanes[lane]=LanePage();load(lane)}
        publish()
    }
    private fun load(lane:Lane){
        val old=lanes[lane]?:return
        if(old.loading||old.exhausted||!admitted(lane))return
        val source=reader?:return
        val epoch=generation
        val request=CatalogSearchRequest(lane.kind,searchKey,"br",old.page+1,20,old.cursor)
        lanes[lane]=old.copy(loading=true);publish()
        val job=scope.launch(start=CoroutineStart.LAZY){
            val result=source.read(lane.provider,request)
            if(epoch!=generation||!admitted(lane)||lanes[lane]?.loading!=true)return@launch
            when(result){
                is ProviderCallResult.Success->{
                    val page=result.value
                    items.addAll(page.items.map{lane to it})
                    lanes[lane]=LanePage(page.page,page.continuation,!page.hasMore||page.continuation==null)
                }
                else->lanes[lane]=old.copy(loading=false)
            }
            publish()
        }
        jobs[lane]=job
        job.start()
    }
    fun more(){
        val s=_search.value
        if(s.loading)return
        if(s.rows.size>s.visibleLimit){_search.value=s.copy(visibleLimit=s.visibleLimit+20);publish();return}
        val pending=lanes.filter{(l,p)->admitted(l)&&!p.exhausted&&!p.loading}.keys.toList()
        if(pending.isEmpty())return
        _search.value=s.copy(visibleLimit=s.visibleLimit+20)
        val lane=pending[laneTurn%pending.size];laneTurn++
        load(lane)
    }
    private fun exactItem(key:String):CatalogSearchItem? =
        _search.value.rows.take(_search.value.visibleLimit).singleOrNull{sourceKey(it)==key&&
            owner?.open(ProviderCapability.CATALOG_SEARCH,it.identity.provider)!=null&&gate()===owner}
    fun open(key:String){
        val item=exactItem(key)?:return
        val g=owner?:return
        val cap=ProviderCapability.CATALOG_SEARCH
        val searchLease=ProviderReadLease.acquire(g,listOf(cap to item.identity.provider))?:return
        closeAllDetails()
        val route=AriaNativeDetailRoute.parse(key)
        val detailLease=route?.let{ProviderReadLease.acquire(g,listOf(cap to item.identity.provider,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to item.identity.provider))}
        if(route==null||detailLease==null){
            // A source with only search permission remains a metadata-only
            // result. No detail API call and no audio/web video launch.
            val type=when(item.identity.kind){CatalogSearchKind.ARTIST->BrowseType.ARTIST;CatalogSearchKind.ALBUM->BrowseType.ALBUM;CatalogSearchKind.TRACK->BrowseType.OTHER}
            val exact=route?:AriaNativeDetailRoute(item.identity.provider,type,item.identity.nativeId,item.identity.storefront,key)
            val page=DetailPage(browseId=key,title=item.title,subtitle=item.subtitle.orEmpty(),thumbnailUrl=item.artworkUrl,songs=UiState.Success(emptyList()),type=type)
            val tracks=if(type==BrowseType.OTHER)listOf(NativeMetadataTrack(key,item.title,item.subtitle,null,null,durationMs=item.durationMs))else emptyList()
            val snap=AriaNativeDetailSnapshot(exact,page,tracks)
            stack+=Frame(key,item.title,searchLease,null,DetailView(key,item.title,snap,false))
            purgeDetails()
            return
        }
        val card=ShelfItem(item.title,item.subtitle.orEmpty(),item.artworkUrl,null,key)
        begin(card,detailLease){it==card&&exactItem(key)==item}
    }
    private fun sources(g:ProviderPolicyGate):List<AriaNativeDetailSource>{
        detailFactory?.let{return it(g)}
        val out=mutableListOf<AriaNativeDetailSource>()
        if(g.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,BuiltInProviderKeys.YOUTUBE_MUSIC)!=null)
            out+=YouTubeMusicAriaDetailSource(YouTubeMusicCatalogGateway(
                YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{g}),g))
        val auth=SpotifyLibrary.auth
        if(auth!=null&&g.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,BuiltInProviderKeys.SPOTIFY)!=null){
            val active={gate()===g&&g.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,BuiltInProviderKeys.SPOTIFY)!=null&&SpotifyLibrary.auth===auth}
            out+=SpotifyAriaDetailSource(Discovery(SpotifyMetadataHttp(active,auth),active)::load)
        }
        return out
    }
    private fun begin(card:ShelfItem,lease:ProviderReadLease,origin:String?=null,accept:(ShelfItem)->Boolean){
        val g=owner?:return
        val route=AriaNativeDetailRoute.parse(card.browseId)?:return
        if(!lease.isCurrent()||!accept(card))return
        val reader=AriaNativeDetailReader({gate()},sources(g))
        detailJob?.cancel()
        val frame=Frame(route.key,card.title,lease,reader,DetailView(route.key,card.title,origin=origin))
        stack+=frame;_detail.value=frame.view
        detailJob=scope.launch {
            val result=reader.open(card,accept)
            if(stack.lastOrNull()!==frame||!lease.isCurrent()||gate()!==g)return@launch
            val view=when(result){
                is ProviderCallResult.Success->frame.view.copy(snapshot=result.value,loading=false)
                else->frame.view.copy(loading=false,failed=true)
            }
            stack[stack.lastIndex]=frame.copy(view=view);purgeDetails()
        }
    }
    fun openRelated(card:ShelfItem){
        val parent=stack.lastOrNull()?:return
        val snap=parent.view.snapshot?:return
        if(parent.reader?.visible()!==snap||!parent.lease.isCurrent()||card.videoId!=null||
            snap.page.sections.none{card in it.items}||stack.size>=32)return
        val route=AriaNativeDetailRoute.parse(card.browseId)?:return
        if(route.provider!=snap.route.provider||route.market!=snap.route.market)return
        val lease=ProviderReadLease.acquire(gate(),listOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to route.provider))?:return
        begin(card,lease,parent.view.origin){candidate->parent.lease.isCurrent()&&parent.reader?.visible()===snap&&candidate in snap.page.sections.flatMap{it.items}}
    }
    fun nextDetail(slot:String){
        val frame=stack.lastOrNull()?:return
        val snap=frame.view.snapshot?:return
        val reader=frame.reader?:return
        if(frame.view.loading||slot !in snap.continuations||!frame.lease.isCurrent())return
        val running=frame.copy(view=frame.view.copy(loading=true))
        stack[stack.lastIndex]=running;purgeDetails()
        detailJob=scope.launch{
            val result=reader.loadMore(snap,slot)
            if(stack.lastOrNull()!==running||!frame.lease.isCurrent())return@launch
            val view=if(result is ProviderCallResult.Success)running.view.copy(snapshot=result.value,loading=false)
                else running.view.copy(loading=false)
            stack[stack.lastIndex]=running.copy(view=view);purgeDetails()
        }
    }
}
