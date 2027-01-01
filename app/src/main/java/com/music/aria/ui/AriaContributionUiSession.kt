package com.music.aria.ui

import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.model.*
import com.music.aria.data.providers.*
import com.music.aria.data.spotify.SpotifyLibrary
import com.music.aria.ui.screens.NativeMetadataTrack
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// Artwork is enriched independently of navigation. The caller must still
// resolve a unique live, verified row and validate the original lease.
internal fun sameVerifiedSelection(original:CatalogSearchItem,current:CatalogSearchItem?):Boolean {
    if(current==null)return false
    if(original==current)return true
    return original.identity.kind==CatalogSearchKind.ARTIST &&
        original.copy(artworkUrl=current.artworkUrl,artworkSources=current.artworkSources)==current
}

/** Native metadata contributions into the existing global search and detail
 * surfaces. Never dispatch before a committed query and never synthesize a
 * playable Song. Each source keeps its own cursor, capability and identity. */
internal class AriaContributionUiSession(
    private val scope:CoroutineScope,
    private val gate:()->ProviderPolicyGate?,
    private val adapterFactory:(ProviderPolicyGate)->List<CatalogSearchAdapter> = { nativeCatalogContributionAdapters(it) },
    private val detailFactory:((ProviderPolicyGate)->List<AriaNativeDetailSource>)?=null,
    private val evidenceFactory:((ProviderPolicyGate)->AriaReferenceSearchEvidence)?=null,
    private val openVerifiedAms:((CatalogSearchItem,()->Boolean)->Boolean)?=null,
    private val clock:()->Long={System.currentTimeMillis()},
) {
    private val trace=scope.coroutineContext[AriaSearchTrace]
    private var diskJob:Job?=null
    private fun storeArtist(query:String,proof:AriaReferenceSearchProof?){
        diskJob?.cancel();diskJob=null
        val cfg=MusicBrainzIndexAndroidRuntime.current()?:return
        val at=clock()
        if(SpotifyLibrary.auth!=null)return
        scope.launch(Dispatchers.IO){
            try{cfg.artistCache().save(query,proof,at)}
            catch(c:CancellationException){throw c}catch(_:Exception){ /* Cache misses never fail the session. */ }
        }
    }
    private fun restoreArtist(query:String,g:ProviderPolicyGate){
        val cfg=MusicBrainzIndexAndroidRuntime.current()?:return
        val epoch=generation
        if(SpotifyLibrary.auth!=null)return
        val tickets=memoTickets(g)
        diskJob=scope.launch{
            val cached=try{withContext(Dispatchers.IO){cfg.artistCache().read(query,g,clock)}}
                catch(c:CancellationException){throw c}catch(_:Exception){null}
            if(cached==null||SpotifyLibrary.auth!=null||epoch!=generation||gate()!==g||memoTickets(g)!=tickets||
                searchKey!=query||proofs.isNotEmpty()||partialProof!=null||memoProof!=null||
                MusicBrainzIndexAndroidRuntime.current()!==cfg)return@launch
            val snapshot=QueryMemo(g,clock(),tickets,cached)
            memoProof=guarded(snapshot)
            publish()
        }
    }
    private var indexJob:Job?=null
    private var index=AriaIndexEngine(now=clock)
    // Attach only complete, already loaded lookup pages. No disk/network
    // access is performed by the synchronous projection on the UI thread.
    fun attachIndex(value:AriaIndexEngine){
        if(index===value)return
        clear();queryMemo.clear();cacheOwner=null;index=value
    }
    private data class Lane(val provider:ProviderKey,val kind:CatalogSearchKind)
    private data class LanePage(
        val page:Int=0,val cursor:CatalogSearchContinuation?=null,val exhausted:Boolean=false,
        val loading:Boolean=false,val correctedQuery:String?=null,val retryPending:Boolean=false,
    )
    internal data class SearchView(
        val query:String="",val rows:List<CatalogSearchItem> = emptyList(),
        val visibleLimit:Int=20,val hasMore:Boolean=false,val loading:Boolean=false,
        val requestedKinds:Set<CatalogSearchKind> = emptySet(),
    )
    internal data class DetailView(
        val key:String,val title:String,val snapshot:AriaNativeDetailSnapshot?=null,
        val loading:Boolean=true,val failed:Boolean=false,val origin:String?=null,
    )
    private data class Frame(
        val key:String,val title:String,val lease:ProviderReadLease,
        val reader:AriaNativeDetailReader?,val view:DetailView,val proofCurrent:(()->Boolean)?=null,
    )

    private data class ArtistProofSnapshot(val owner:ProviderPolicyGate,val group:VerifiedReferenceGroup,val lease:ProviderReadLease)
    @Volatile private var publishedArtists:List<ArtistProofSnapshot> = emptyList()
    private val _search=MutableStateFlow(SearchView())
    val search=_search.asStateFlow()
    private val _detail=MutableStateFlow<DetailView?>(null)
    val detail=_detail.asStateFlow()
    private var owner:ProviderPolicyGate?=null
    private var reader:AriaCatalogContributionReader?=null
    private var cacheOwner:ProviderPolicyGate?=null
    private var cacheKeys=emptySet<ProviderKey>()
    private var cacheAuth:SpotifyLibrary.Auth?=null
    private var evidenceReader:AriaReferenceSearchEvidence?=null
    private val proofs=mutableListOf<AriaReferenceSearchProof>()
    private var partialProof:AriaReferenceSearchProof?=null
    // Short-lived in-memory exact-query facts, never a disk index or a raw
    // search cache. A previous definitive snapshot may be shown while
    // refreshing the same query/filter; it cannot be committed by a failed
    // or contradictory refresh, and all original policy tickets must match.
    private data class QueryMemoKey(val query:String,val kinds:Set<CatalogSearchKind>)
    private data class QueryMemo(val owner:ProviderPolicyGate,val at:Long,
        val tickets:List<ProviderRequestTicket?>,val proof:AriaReferenceSearchProof)
    private val queryMemo=LinkedHashMap<QueryMemoKey,QueryMemo>(16,.75f,true)
    private var memoProof:AriaReferenceSearchProof?=null
    private fun memoTickets(g:ProviderPolicyGate)=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,
        BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC).flatMap{provider->
        listOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,
            ProviderCapability.ARTIST_ARTWORK,ProviderCapability.RELEASE_ARTWORK).map{g.open(it,provider)}
    }
    private fun memoCurrent(m:QueryMemo)=owner===m.owner&&gate()===m.owner&&
        clock()-m.at in 0..300_000L&&memoTickets(m.owner)==m.tickets&&
        m.tickets.all{it==null||m.owner.accept(it)}
    private fun restoreQueryMemo(){
        val key=QueryMemoKey(searchKey,kinds.toSet())
        val m=queryMemo[key]?:return
        if(!memoCurrent(m)){queryMemo.remove(key);return}
        memoProof=guarded(m)
    }
    private fun guarded(m:QueryMemo):AriaReferenceSearchProof{
        return object:AriaReferenceSearchProof{
            override fun currentPairs()=if(memoCurrent(m))m.proof.currentPairs()else emptyList()
            override fun currentOfficialEditions()=if(memoCurrent(m))m.proof.currentOfficialEditions()else emptyList()
            override fun currentRows()=if(memoCurrent(m))m.proof.currentRows()else emptyList()
        }
    }
    private fun rememberQueryMemo(g:ProviderPolicyGate){
        if(proofs.isEmpty()||gate()!==g||owner!==g||_search.value.visibleLimit!=20)return
        val facts=proofs.toList()
        // Only rows already admitted by the current proof graph are stored
        // as display candidates; on restore the graph re-admits them anew.
        val rows=verifiedRows().take(20)
        val pairs=facts.flatMap{it.currentPairs()}
        if(rows.isEmpty()||pairs.isEmpty())return
        val snapshot=object:AriaReferenceSearchProof{
            override fun currentPairs()=facts.flatMap{it.currentPairs()}
            override fun currentOfficialEditions()=facts.flatMap{it.currentOfficialEditions()}
            override fun currentRows()=rows+facts.flatMap{it.currentRows()}
        }
        queryMemo[QueryMemoKey(searchKey,kinds.toSet())]=QueryMemo(g,clock(),memoTickets(g),snapshot)
        while(queryMemo.size>12)queryMemo.remove(queryMemo.keys.first())
    }
    private fun activeProofs()=proofs+listOfNotNull(memoProof,partialProof)
    private data class GraphMemo(val owner:ProviderPolicyGate,val pairs:List<DirectReferenceArtistPair>,
        val official:List<AriaVerifiedOfficialSourceEdition>,val graph:AriaVerifiedReferenceGraph)
    private var graphMemo:GraphMemo?=null
    private data class ProjectionMemo(val owner:ProviderPolicyGate?,val graph:AriaVerifiedReferenceGraph,val query:String,
        val kinds:Set<CatalogSearchKind>,val prefix:List<String>,val candidates:List<CatalogSearchItem>,
        val artwork:List<ProviderRequestTicket?>,val rows:List<CatalogSearchItem>)
    private var projectionMemo:ProjectionMemo?=null
    private var proofJob:Job?=null
    private var deferredEditions=false
    private var proofPending=false
    private var initialArtistProofAttempted=false
    private var proofEpoch=0L
    private var cacheEditorialKeys=emptySet<ProviderKey>()
    private var pagePreferred:Set<Pair<AriaReferenceCatalog,String>> = emptySet()
    private var lastProofInput:Triple<List<AriaDirectReferenceReader.Seed>,Set<Pair<AriaReferenceCatalog,String>>,Set<ReferenceNativeKey>>?=null
    private var cachedAdapters=emptyList<CatalogSearchAdapter>()
    private var kinds=emptySet<CatalogSearchKind>()
    private var generation=0L
    private val jobs=mutableMapOf<Lane,Job>()
    private val lanes=linkedMapOf<Lane,LanePage>()
    private val items=mutableListOf<Pair<Lane,CatalogSearchItem>>()
    private var laneTurn=0
    private var detailJob:Job?=null
    private val stack=mutableListOf<Frame>()
    internal var artistSpelling:String?=null
        private set
    private val searchKey get()=artistSpelling?:_search.value.query

    private fun admitted(lane:Lane):Boolean =
        owner!=null&&gate()===owner&&owner?.open(ProviderCapability.CATALOG_SEARCH,lane.provider)!=null

    private fun sourceKey(item:CatalogSearchItem):String? {
        val i=item.identity
        val kind=when(i.kind){CatalogSearchKind.ARTIST->"artist";CatalogSearchKind.ALBUM->"album";CatalogSearchKind.TRACK->"song"}
        return when(i.provider){
            BuiltInProviderKeys.APPLE_MUSIC_WEB->i.storefront?.let{m->
                val key="apple_music_web:$m:$kind:${i.nativeId}"
                key.takeIf{if(i.kind==CatalogSearchKind.TRACK)amsSongStorefront(it)==m else AppleMusicWebNativeRoute.parse(it)!=null}
            }
            BuiltInProviderKeys.YOUTUBE_MUSIC->i.storefront?.let{m->
                "youtube_music:$m:$kind:${i.nativeId}".takeIf{YouTubeMusicScopedId.parse(it)!=null}}
            BuiltInProviderKeys.SPOTIFY->runCatching{
                Key(when(i.kind){CatalogSearchKind.ARTIST->Kind.ARTIST;CatalogSearchKind.ALBUM->Kind.ALBUM;CatalogSearchKind.TRACK->Kind.TRACK},i.nativeId).uri
            }.getOrNull()
            else->null
        }
    }

    fun cardKey(item:CatalogSearchItem):String?=sourceKey(item)
    private fun rawRows():List<CatalogSearchItem>{
        val order=owner?.ordered(ProviderCapability.CATALOG_SEARCH).orEmpty().map{it.key}
        return items.filter{admitted(it.first)&&sourceKey(it.second)!=null}
            .sortedBy{order.indexOf(it.first.provider).let{n->if(n<0)Int.MAX_VALUE else n}}
            .map{it.second}.distinctBy{it.identity}
    }
    private fun graph():AriaVerifiedReferenceGraph{
        val current=owner?.takeIf{gate()===it}?:return AriaVerifiedReferenceGraph(emptyList())
        fun allowed(c:AriaReferenceCatalog):Boolean {
            val key=when(c){AriaReferenceCatalog.AMS->BuiltInProviderKeys.APPLE_MUSIC_WEB
                AriaReferenceCatalog.SPOTIFY->BuiltInProviderKeys.SPOTIFY
                AriaReferenceCatalog.YOUTUBE_MUSIC->BuiltInProviderKeys.YOUTUBE_MUSIC}
            return current.open(ProviderCapability.CATALOG_SEARCH,key)!=null&&
                current.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,key)!=null
        }
        val pairs=activeProofs().flatMap{it.currentPairs()}.filter{allowed(it.left.catalog)&&allowed(it.right.catalog)}
        val official=activeProofs().flatMap{it.currentOfficialEditions()}.filter{allowed(it.candidate.catalog)}
        graphMemo?.takeIf{it.owner===current&&it.pairs==pairs&&it.official==official}?.let{return it.graph}
        val compiled=mergeSearchProofs(listOf(object:AriaReferenceSearchProof{
            override fun currentPairs()=pairs
            override fun currentOfficialEditions()=official
        }))
        graphMemo=GraphMemo(current,pairs,official,compiled)
        return compiled
    }
    internal data class SearchProofDiagnostics(val rawRows:Int,val seeds:Int,val compoundHints:Int,val supplemental:Int,val graphArtists:Int,val graphTracks:Int,
        val graphTargetTracks:Int,val candidateTargetTracks:Int)
    internal fun proofDiagnostics():SearchProofDiagnostics {
        val rows=rawRows();val proof=graph()
        val hints=referenceCompoundHints(searchKey,rows)
        fun target(title:String)=hints.any{hint->
            val wanted=ariaSearchFold(hint.work);val name=ariaSearchFold(title)
            name==wanted||ariaSearchFold(title.replace(Regex("""\s*\([^()]{1,80}\)\s*$"""),""))==wanted
        }
        val targets=proof.groups.filter{g->g.type==AriaSearchType.TRACK&&g.titles.values.any(::target)&&
            proof.groups.any{artist->artist.type==AriaSearchType.ARTIST&&artist.identity in g.artists&&
                artist.titles.values.any{title->hints.any{ariaSearchFold(it.artist)==ariaSearchFold(title)}}}}
        val candidates=(rows+activeProofs().flatMap{it.currentRows()}).distinctBy{it.identity}.count{row->
            referenceSearchKey(row)?.let(proof::find) in targets&&target(row.title)
        }
        return SearchProofDiagnostics(rows.size,referenceArtistSeeds(rows,searchKey).size,referenceCompoundHints(searchKey,rows).size,
            activeProofs().sumOf{it.currentRows().size},proof.groups.count{it.type==AriaSearchType.ARTIST},proof.groups.count{it.type==AriaSearchType.TRACK},targets.size,candidates)
    }
    suspend fun indexDiscography(title:String):AriaIndexDiscography.Page?{
        val g=owner?:return null
        val uid=verifiedIndexArtistId(title)?:return null
        val result=index.discography(title,g)?.first()
        return result?.takeIf{verifiedIndexArtistId(title)==uid}
    }
    fun verifiedIndexArtistId(title:String):String?{
        val g=owner?:return null
        if(gate()!==g||sourceNameKey(title)!=sourceNameKey(searchKey)||exactVerifiedArtist(title)==null)return null
        return index.confirmedMbid(title,g)
    }
    internal fun neighborRoot(key:ReferenceNativeKey):VerifiedReferenceGroup? =
        publishedArtists.singleOrNull{snapshot->key.type==AriaSearchType.ARTIST &&
            gate()===snapshot.owner && snapshot.lease.isCurrent() &&
            key in snapshot.group.keys && snapshot.group.keys.size>=2}?.group

    internal fun cachedNeighbors(title:String):List<VerifiedReferenceGroup>{
        val g=owner?.takeIf{gate()===it}?:return emptyList()
        val pairs=index.read(title,g)?.currentPairs()?:return emptyList()
        return buildVerifiedReferenceGraph(pairs).groups.filter{it.type==AriaSearchType.ARTIST}
    }

    internal fun openNeighbor(card:ShelfItem,host:ReferenceNativeKey,root:VerifiedReferenceGroup){
        val g=owner?:return
        val route=AriaNativeDetailRoute.parse(card.browseId)?:return
        if(route.kind!=BrowseType.ARTIST || card.videoId!=null || stack.size>=32 ||
            neighborRoot(host)!=root || gate()!==g)return
        val parent=stack.lastOrNull()
        if(parent!=null && neighborKey(parent.key)!=host)return
        val lease=ProviderReadLease.acquire(g,listOf(
            ProviderCapability.CATALOG_SEARCH to route.provider,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to route.provider))?:return
        begin(card,lease){it==card && neighborRoot(host)==root && gate()===g &&
            (parent==null || parent.lease.isCurrent())}
    }

    fun exactVerifiedArtist(title:String):VerifiedReferenceGroup?{
        val key=directReferenceArtistTitle(title)
        if(key.isBlank())return null
        return publishedArtists.filter{snapshot->gate()===snapshot.owner&&snapshot.lease.isCurrent()&&
            snapshot.group.titles.values.all{title->directReferenceArtistTitle(title)==key}}.singleOrNull()?.group
    }
    internal fun diagnosticAlbumLabels():List<String> = graph().groups.filter{it.type==AriaSearchType.ALBUM}
        .flatMap{it.titles.values}.distinct()
    internal fun diagnosticArtistLabels():List<String> = publishedArtists.filter{it.lease.isCurrent()&&gate()===it.owner}
        .flatMap{it.group.titles.values}.distinct()
    fun visibleVerifiedRows():List<CatalogSearchItem> = verifiedRows()
    internal fun visibleProof(item:CatalogSearchItem):VerifiedReferenceGroup?=
        item.takeIf{it in verifiedRows()}?.let(::referenceSearchKey)?.let(graph()::find)
    private fun verifiedRows(current:AriaVerifiedReferenceGraph=graph()):List<CatalogSearchItem>{
        val prefix=_search.value.rows.take(_search.value.visibleLimit).mapNotNull{row->
            referenceSearchKey(row)?.let(current::find)?.let{"${it.type.name}|${it.identity}"}
        }
        val rows=(rawRows()+activeProofs().flatMap{it.currentRows()}.filter{row->
            owner?.open(ProviderCapability.CATALOG_SEARCH,row.identity.provider)!=null&&sourceKey(row)!=null
        })
        val gateOwner=owner?.takeIf{gate()===it}
        val artTickets=rows.map{r->
            (if(r.identity.kind==CatalogSearchKind.ARTIST)ProviderCapability.ARTIST_ARTWORK else ProviderCapability.RELEASE_ARTWORK) to r.identity.provider
        }.distinct().flatMap{(cap,key)->listOf(gateOwner?.open(cap,key),gateOwner?.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,key))}
        projectionMemo?.takeIf{it.owner===gateOwner&&it.graph===current&&it.query==searchKey&&it.kinds==kinds&&
            it.prefix==prefix&&it.candidates==rows&&it.artwork==artTickets}?.let{return it.rows}
        fun project(text:String)=verifiedReferenceSearchRows(text,rows,current,topResults=kinds.size>1,
            committedPrefix=prefix,allowAlternateArtwork={row->
                val capability=if(row.identity.kind==CatalogSearchKind.ARTIST)ProviderCapability.ARTIST_ARTWORK
                    else ProviderCapability.RELEASE_ARTWORK
                val g=owner
                g!=null&&gate()===g&&g.open(capability,row.identity.provider)!=null&&
                    g.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,row.identity.provider)!=null
            }).map{it.row}.filter{it.identity.kind in kinds}
        val projected=if(artistSpelling!=null && kinds==setOf(CatalogSearchKind.ARTIST)){
            (project(searchKey)+project(_search.value.query)).distinctBy { row->
                referenceSearchKey(row)?.let(current::find)?.identity ?: row.identity
            }
        }else project(searchKey)
        val focus=if(kinds.size>1 || artistSpelling!=null && kinds!=setOf(CatalogSearchKind.ARTIST))current.groups.singleOrNull { group->
            group.type==AriaSearchType.ARTIST && !group.singleOfficial &&
                group.titles.values.any{ariaSearchFold(it)==ariaSearchFold(searchKey)}
        } else null
        val visible=if(focus==null){
            if(correctionRetried && artistSpelling!=null && kinds.size>1)emptyList() else projected
        }else projected.filter { row->
            val group=referenceSearchKey(row)?.let(current::find)
            if(row.identity.kind==CatalogSearchKind.ARTIST)group?.identity==focus.identity
            else artistSpelling==null || (group!=null && focus.identity in group.artists)
        }.sortedBy { if(it.identity.kind==CatalogSearchKind.ARTIST)0 else 1 }
        projectionMemo=ProjectionMemo(gateOwner,current,searchKey,kinds.toSet(),prefix,rows,artTickets,visible)
        return visible
    }
    private fun publish(){
        val graph=graph()
        val gateOwner=owner
        publishedArtists=if(gateOwner==null||gate()!==gateOwner)emptyList() else graph.groups.filter{
            it.type==AriaSearchType.ARTIST&&!it.singleOfficial
        }.mapNotNull{group->
            val keys=group.keys.map{k->when(k.catalog){
                AriaReferenceCatalog.AMS->BuiltInProviderKeys.APPLE_MUSIC_WEB
                AriaReferenceCatalog.SPOTIFY->BuiltInProviderKeys.SPOTIFY
                AriaReferenceCatalog.YOUTUBE_MUSIC->BuiltInProviderKeys.YOUTUBE_MUSIC
            }}
            val required=keys.flatMap{listOf(ProviderCapability.CATALOG_SEARCH to it,ProviderCapability.EDITORIAL_DISCOGRAPHY to it)}
            ProviderReadLease.acquire(gateOwner,required)?.let{ArtistProofSnapshot(gateOwner,group,it)}
        }
        val rows=verifiedRows(graph)
        _search.value=_search.value.copy(rows=rows,
            hasMore=deferredEditions||rows.size>_search.value.visibleLimit||lanes.any{(l,p)->l.kind in kinds&&admitted(l)&&!p.exhausted},
            loading=proofPending||lanes.any{(l,p)->admitted(l)&&p.loading})
    }
    private fun scheduleProof(fillDeferredPage:Boolean=false,complement:CatalogSearchKind?=null){
        if(proofPending)return
        val current=owner?.takeIf{gate()===it}?:return
        val source=evidenceReader?:return
        val all=rawRows()
        val loading=lanes.any{(l,p)->admitted(l)&&p.loading}
        val artistLanes=lanes.filter{(l,_)->admitted(l)&&l.kind==CatalogSearchKind.ARTIST}
        val artistReady=artistLanes.size>=2 && artistLanes.values.all{!it.loading && it.page>0}
        // A literal work arriving late invalidates a speculative correction.
        if(!loading && speculativeSpelling){
            speculativeSpelling=false
            if(all.any{it.identity.kind!=CatalogSearchKind.ARTIST &&
                    ariaSearchFold(it.title)==ariaSearchFold(_search.value.query)}){
                artistSpelling=null
                partialProof=null
                projectionMemo=null
            }
        }
        // Reuse the original native results and cursors. A spelling is
        // only a hint for the usual independent cross-catalog verification.
        if((!loading || (artistReady && kinds.size>1)) && artistSpelling==null && kinds!=setOf(CatalogSearchKind.ARTIST) &&
            proofs.isEmpty() && memoProof==null && partialProof==null && lastProofInput==null &&
            _search.value.visibleLimit==20 && all.none{it.identity.kind!=CatalogSearchKind.ARTIST &&
                ariaSearchFold(it.title)==ariaSearchFold(searchKey)}){
            val candidates=all.filter{it.identity.kind==CatalogSearchKind.ARTIST}
                .groupBy{it.identity.provider}.values.map{rows->rows.map{it.title}}
            if(!loading || candidates.flatten().none{ariaSearchFold(it)==ariaSearchFold(searchKey)}){
                artistSpelling=dominantArtistSpelling(searchKey,candidates)
                speculativeSpelling=loading && artistSpelling!=null
            }
        }
        // For a literal artist in Top Results, the independently completed
        // ARTIST lanes can begin genuine verification before slower work
        // lanes finish. Never use work-credit guesses for this provisional
        // read, and never commit its proof as final. Cache positive source
        // reads in the existing evidence reader, then run the full input.
        val exact=all.filter{it.identity.kind==CatalogSearchKind.ARTIST&&
            directReferenceArtistTitle(it.title)==directReferenceArtistTitle(searchKey)}
        val provisional=loading
        if(loading && (initialArtistProofAttempted || kinds.size<=1 || proofs.isNotEmpty() || memoProof!=null ||
                !artistReady))return
        val raw=if(!loading)all else {
            val groups=exact.groupBy{it.identity.provider}
            if(groups.size<2)return
            if(groups.values.all{items->items.map{it.identity.nativeId}.distinct().size==1})exact
            else {
                val ids=index.previewIds(searchKey,referenceArtistSeeds(exact,searchKey))
                if(ids.isEmpty())return
                val subset=exact.filter{row->
                    val key=referenceSearchKey(row)
                    key!=null && ids[key.catalog]==key.id
                }
                if(subset.map{it.identity.provider}.distinct().size<2)return
                subset
            }
        }
        val special=raw.mapNotNull{row->referenceSearchKey(row)?.takeIf{officialSourceEditionLabel(it.catalog,row.title)}}.toSet()
        // An explicit Albums-tab artist query should sample exact credited
        // native album candidates as well as first shared source shelves.
        // These candidate IDs only schedule complete native edition reads.
        val albumPreferred=if(kinds==setOf(CatalogSearchKind.ALBUM)&&!provisional)
            referencePageEditionCandidates(raw,raw,searchKey) else emptySet()
        val page=pagePreferred+albumPreferred
        val input=Triple(referenceArtistSeeds(raw,searchKey),preferredReferenceEditions(raw,searchKey)+page,special)
        if(!provisional&&input==lastProofInput){
            completeShortWindow(complement)
            return
        }
        if((input.first+trace.timedSearch("index","-","seeds"){index.seeds(searchKey,input.first)}).map{it.catalog}.distinct().size<2&&referenceCompoundHints(searchKey,raw).isEmpty()){
            if(!loading && artistSpelling==null){storeArtist(searchKey,null);index.forget(searchKey);memoProof=null;queryMemo.remove(QueryMemoKey(searchKey,kinds.toSet()))}
            return
        }
        if(provisional)initialArtistProofAttempted=true else lastProofInput=input
        val firstMixedPage=kinds==CatalogSearchKind.entries.toSet() && _search.value.visibleLimit==20 && page.isEmpty()
        val epoch=generation;val proofRun=++proofEpoch;val query=searchKey;proofPending=true
        val job=scope.launch(start=CoroutineStart.LAZY){
            val proof=try{trace.timedSearch("verify","-",if(!provisional)"final" else if(raw===exact)"early" else "indexed_early"){source.verifyWindow(query,raw,page,firstMixedPage){partial->
                if(epoch==generation&&proofRun==proofEpoch&&query==searchKey&&gate()===current){memoProof=null;partialProof=partial;publish()}
            }}}catch(c:CancellationException){throw c}catch(_:Exception){null}
            if(epoch!=generation||proofRun!=proofEpoch||query!=searchKey||gate()!==current)return@launch
            val hadProvisional=partialProof!=null
            if(provisional){
                // This may show already-corroborated artist/works, but a
                // definitive result can revoke it; never archive it among
                // committed pagination proofs.
                partialProof=proof?:partialProof
            }else{
                // A failed final read cannot promote provisional or partial facts.
                val settled=proof
                deferredEditions=settled?.deferredEditions()==true
                if(deferredEditions && kinds!=CatalogSearchKind.entries.toSet())lastProofInput=null
                partialProof=null;memoProof=null
                if(artistSpelling==null)queryMemo.remove(QueryMemoKey(searchKey,kinds.toSet()))
                if(settled!=null)proofs+=settled // preserve proof across user-driven pages; cleared on query change
                if(settled!=null && artistSpelling==null && _search.value.visibleLimit==20 &&
                    proofs.size==1 && kinds!=setOf(CatalogSearchKind.ARTIST)){
                    val artists=graph().groups.filter{it.type==AriaSearchType.ARTIST && !it.singleOfficial &&
                        it.keys.map{key->key.catalog}.distinct().size>=2}
                    artistSpelling=verifiedArtistSpelling(query,artists.map{it.titles.values.toList()})
                    if(artistSpelling!=null){
                        // The typed text and provider cursors remain literal. Reuse
                        // verified evidence, never cache a correction under that text.
                        lastProofInput=null
                        projectionMemo=null
                    }
                }
                if(artistSpelling==null && _search.value.visibleLimit==20){index.commit(query,current,proof);storeArtist(query,proof)}
                if(proof!=null && artistSpelling==null)rememberQueryMemo(current)
            }
            proofPending=false
            if(!provisional && refillSparseCorrection(hadProvisional))return@launch
            // Finish deferred editions before consuming any native cursors.
            if(fillDeferredPage && proof!=null && !deferredEditions &&
                verifiedRows().size < _search.value.visibleLimit) {
                if(loadNextWindow())return@launch
            }
            if(proof!=null && completeShortWindow(complement))return@launch
            scheduleProof();publish()
        }
        proofJob=job;job.start()
    }
    // A typo may yield the right artist but almost no native work candidates.
    // Allow one correction batch per mixed first page. Only an empty result
    // can request fresh artist candidates. Keep literal artist pagination.
    private var speculativeSpelling=false
    internal var correctionRetried=false
        private set
    private fun refillSparseCorrection(hadProvisional:Boolean):Boolean {
        val corrected=artistSpelling?:return false
        if(kinds!=CatalogSearchKind.entries.toSet() || _search.value.visibleLimit!=20 ||
            correctionRetried || lanes.values.any{it.loading})return false
        val verified=graph()
        val visible=verifiedRows(verified)
        if(visible.size>=10)return false
        val needsArtist=visible.isEmpty()
        if(needsArtist){
            // The first pass may have found a spelling but no identity.
            // A fresh, unambiguous vote can authorize another lookup only.
            val names=rawRows().filter{it.identity.kind==CatalogSearchKind.ARTIST}
                .groupBy{it.identity.provider}.values.map{rows->rows.map{it.title}}
            val typed=_search.value.query
            if(names.flatten().any{ariaSearchFold(it)==ariaSearchFold(typed)})return false
            val winner=dominantArtistSpelling(typed,names)?:return false
            if(ariaSearchFold(winner)!=ariaSearchFold(corrected))return false
            if(verified.groups.any{it.type==AriaSearchType.ARTIST})return false
        }else{
            val artist=verified.groups.singleOrNull{group->
                group.type==AriaSearchType.ARTIST && !group.singleOfficial &&
                    group.keys.map{it.catalog}.distinct().size>=2 &&
                    group.titles.values.any{ariaSearchFold(it)==ariaSearchFold(corrected)}
            }?:return false
            if(visible.none{row->row.identity.kind==CatalogSearchKind.ARTIST &&
                    referenceSearchKey(row)?.let(verified::find)?.identity==artist.identity})return false
        }
        val batch=mutableListOf<Job>()
        projectionMemo=null
        for(lane in lanes.keys.toList()){
            if((lane.kind==CatalogSearchKind.ARTIST && !needsArtist) || !admitted(lane))continue
            load(lane,batch,restart=corrected)
        }
        if(batch.isEmpty())return false
        correctionRetried=true
        // Never revive withdrawn evidence by rechecking identical candidates.
        if(!needsArtist || !hadProvisional)lastProofInput=null
        batch.forEach{it.start()}
        return true
    }
    private fun resetProof(){
        speculativeSpelling=false
        correctionRetried=false
        artistSpelling=null
        diskJob?.cancel();diskJob=null;indexJob?.cancel();indexJob=null;publishedArtists=emptyList();pagePreferred=emptySet();graphMemo=null;projectionMemo=null;partialProof=null;memoProof=null
        proofEpoch++;proofJob?.cancel();proofJob=null;proofPending=false;deferredEditions=false;initialArtistProofAttempted=false;lastProofInput=null;proofs.clear()
    }
    fun clear(){
        generation++;jobs.values.forEach{it.cancel()};jobs.clear();lanes.clear();items.clear();resetProof()
        owner=null;reader=null;kinds=emptySet();laneTurn=0;_search.value=SearchView()
        closeAllDetails()
    }
    fun leaveSearch(editorialSurface:String?){
        val root=stack.firstOrNull()
        if(editorialSurface==null||root?.view?.origin!=editorialSurface){clear();return}
        generation++;jobs.values.forEach{it.cancel()};jobs.clear();lanes.clear();items.clear();resetProof()
        reader=null;kinds=emptySet();laneTurn=0;_search.value=SearchView()
        purgeDetails()
    }
    fun openLinked(card:ShelfItem,type:BrowseType):Boolean{
        val route=AriaNativeDetailRoute.parse(card.browseId)?:return false
        if(route.kind!=type || type !in setOf(BrowseType.ALBUM,BrowseType.ARTIST) ||
            card.videoId!=null || card.title.isBlank())return false
        val g=gate()?:return false
        val lease=ProviderReadLease.acquire(g,listOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to route.provider))?:return false
        closeAllDetails()
        owner=g
        begin(card,lease,"linked"){it==card && lease.isCurrent() && gate()===g}
        return _detail.value?.key==route.key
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
        val revoked=stack.indexOfFirst{!it.lease.isCurrent()||owner!==gate()||it.proofCurrent?.invoke()==false}
        if(revoked>=0){detailJob?.cancel();while(stack.size>revoked)stack.removeAt(stack.lastIndex).reader?.clear()}
        _detail.value=stack.lastOrNull()?.view
    }
    fun start(query:String,requested:Set<CatalogSearchKind>){
        val current=gate()
        val text=query.trim()
        if(text.isBlank()||requested.isEmpty()||current==null){if(searchKey.isNotEmpty())clear();return}
        val newQuery=current!==owner||text!=_search.value.query
        if(newQuery){
            clear();owner=current;kinds=requested
            _search.value=SearchView(query=text,requestedKinds=requested)
        }else if(requested!=kinds){
            if(deferredEditions)lastProofInput=null
            deferredEditions=false
            kinds=requested;_search.value=_search.value.copy(rows=emptyList(),visibleLimit=20,requestedKinds=requested)
        }
        purgeDetails()
        val keys=current.ordered(ProviderCapability.CATALOG_SEARCH).map{it.key}.toSet()
            .intersect(setOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.YOUTUBE_MUSIC,BuiltInProviderKeys.SPOTIFY))
        val editorialKeys=current.ordered(ProviderCapability.EDITORIAL_DISCOGRAPHY).map{it.key}.toSet().intersect(keys)
        val auth=SpotifyLibrary.auth
        if(cacheOwner!==current){evidenceReader=evidenceFactory?.invoke(current)?:DirectAriaReferenceSearchEvidence(current,gate,index)}
        if(cacheOwner!==current||cacheKeys!=keys||cacheEditorialKeys!=editorialKeys||cacheAuth!==auth){
            cachedAdapters=adapterFactory(current)
            cacheOwner=current;cacheKeys=keys;cacheEditorialKeys=editorialKeys;cacheAuth=auth
            diskJob?.cancel();proofEpoch++;proofJob?.cancel();proofPending=false;deferredEditions=false;initialArtistProofAttempted=false;lastProofInput=null;partialProof=null;memoProof=null
            queryMemo.clear()
        }
        if(newQuery){
            restoreQueryMemo()
            if(memoProof==null)memoProof=trace.timedSearch("index","-","memo"){index.read(text,current)}
            if(memoProof==null)restoreArtist(text,current)
            if(index.confirmedMbid(text,current)==null)indexJob=index.prefetch(scope,text,current)
        }
        val nextReader=AriaCatalogContributionReader({gate()},cachedAdapters)
        reader=nextReader
        // The hidden artist lane supplies identity evidence for title-only
        // tracks/albums. It is never shown in the wrong type filter.
        val needed=(requested+CatalogSearchKind.ARTIST).flatMap{kind->nextReader.eligible(kind).map{Lane(it,kind)}}.toSet()
        val eligible=CatalogSearchKind.entries.flatMap{kind->nextReader.eligible(kind).map{Lane(it,kind)}}.toSet()
        for(lane in lanes.keys.toList())if(lane !in eligible){
            jobs.remove(lane)?.cancel();lanes.remove(lane);items.removeAll{it.first==lane}
        }
        for(lane in needed)if(lane !in lanes){lanes[lane]=LanePage();load(lane)}
        scheduleProof();publish()
    }
    private fun load(lane:Lane,batch:MutableList<Job>?=null,complement:CatalogSearchKind?=null,restart:String?=null){
        val prior=lanes[lane]?:return
        val old=if(restart==null)prior else LanePage(correctedQuery=restart)
        if(old.loading||old.exhausted||!admitted(lane))return
        val source=reader?:return
        val epoch=generation
        val request=CatalogSearchRequest(lane.kind,old.correctedQuery?:_search.value.query,"br",old.page+1,20,old.cursor)
        lanes[lane]=old.copy(loading=true);publish()
        val job=scope.launch(start=CoroutineStart.LAZY){
            val result=try{trace.timedSearch("search",searchTraceSource(lane.provider),lane.kind.name,searchKey){
                withTimeoutOrNull(30_000L){source.read(lane.provider,request)}
            }}
                catch(c:CancellationException){throw c}catch(_:Exception){null}
            if(epoch!=generation||!admitted(lane)||lanes[lane]?.loading!=true)return@launch
            when(result){
                is ProviderCallResult.Success->{
                    val page=result.value
                    items.addAll(page.items.map{lane to it})
                    // A spelling retry starts at page one with a fresh cursor.
                    // Schedule the same bounded edition checks as pagination.
                    if(page.page>1 || restart!=null)pagePreferred=pagePreferred+referencePageEditionCandidates(rawRows(),page.items,searchKey)
                    // Additional artist candidates never replace the literal Artists cursor.
                    lanes[lane]=if(restart!=null && lane.kind==CatalogSearchKind.ARTIST)prior
                        else LanePage(page.page,page.continuation,!page.hasMore||page.continuation==null,correctedQuery=old.correctedQuery)
                }
                else->lanes[lane]=prior.copy(loading=false,retryPending=if(restart==null)!prior.retryPending else prior.retryPending)
            }
            scheduleProof(complement=complement);publish()
        }
        jobs[lane]=job
        if(batch==null)job.start() else batch+=job
    }

    // Only a mixed search can use a second type. The complementary batch
    // cannot schedule another batch or advance the user-visible limit.
    private fun completeShortWindow(kind:CatalogSearchKind?):Boolean {
        if(kind==null || kinds.size<=1 || kind !in kinds || _search.value.visibleLimit<=20 ||
            proofPending || deferredEditions || lanes.any{(l,p)->admitted(l)&&p.loading})return false
        if(verifiedRows().size>=_search.value.visibleLimit)return false
        return loadNextWindow(kind)
    }

    // Request one matching window across providers. Register all lanes
    // before any adapter can finish synchronously and start verification.
    private fun loadNextWindow(only:CatalogSearchKind?=null):Boolean {
        val pending=lanes.filter{(l,p)->l.kind in kinds&&admitted(l)&&!p.exhausted&&!p.loading}.keys
        val choices=listOf(CatalogSearchKind.ALBUM,CatalogSearchKind.TRACK,CatalogSearchKind.ARTIST)
            .filter{kind->pending.any{it.kind==kind}}
        if(choices.isEmpty())return false
        if(only!=null && only !in choices)return false
        val kind=only ?: choices[laneTurn++ % choices.size]
        val complement=if(only!=null || kinds.size<=1)null else when(kind){
            CatalogSearchKind.ALBUM -> CatalogSearchKind.TRACK
            CatalogSearchKind.TRACK -> CatalogSearchKind.ALBUM
            else -> null
        }
        val batch=mutableListOf<Job>()
        pagePreferred=emptySet()
        for(lane in pending)if(lane.kind==kind)load(lane,batch,complement)
        batch.forEach{it.start()}
        return batch.isNotEmpty()
    }
    fun more(){
        val s=_search.value
        if(s.loading || !s.hasMore)return
        // Give a failed request one priority retry before normal rotation resumes.
        // Keep the exact cursor and do not
        // advance successful providers or consume a second visible window.
        val failed=lanes.filter{(lane,page)->
            page.retryPending && !page.exhausted && !page.loading && lane.kind in kinds && admitted(lane)
        }.keys
        if(failed.isNotEmpty() && s.rows.size<=s.visibleLimit){
            val batch=mutableListOf<Job>()
            for(lane in failed)load(lane,batch)
            batch.forEach{it.start()}
            return
        }
        val target=s.visibleLimit+20
        _search.value=s.copy(visibleLimit=target)
        if(s.rows.size>=target){publish();return}
        if(deferredEditions){
            deferredEditions=false
            lastProofInput=null
            scheduleProof(fillDeferredPage=true)
            publish()
            return
        }
        if(!loadNextWindow())publish()
    }
    private fun exactItem(key:String):CatalogSearchItem? =
        verifiedRows().take(_search.value.visibleLimit).singleOrNull{sourceKey(it)==key&&
            owner?.open(ProviderCapability.CATALOG_SEARCH,it.identity.provider)!=null&&gate()===owner}
    fun open(key:String){
        val item=exactItem(key)?:return
        val g=owner?:return
        val cap=ProviderCapability.CATALOG_SEARCH
        val searchLease=ProviderReadLease.acquire(g,listOf(cap to item.identity.provider))?:return
        closeAllDetails()
        val epoch=generation
        fun stillSelected()=epoch==generation && owner===g && gate()===g &&
            searchLease.isCurrent() && sameVerifiedSelection(item,exactItem(key))
        if(item.identity.provider==BuiltInProviderKeys.APPLE_MUSIC_WEB&&openVerifiedAms?.invoke(item){stillSelected()}==true)return
        val route=AriaNativeDetailRoute.parse(key)
        val detailLease=route?.let{ProviderReadLease.acquire(g,listOf(cap to item.identity.provider,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to item.identity.provider))}
        if(route==null||detailLease==null){openVerifiedMetadataOnly(key);return}
        val card=ShelfItem(item.title,item.subtitle.orEmpty(),item.artworkUrl,null,key)
        begin(card,detailLease){it==card&&stillSelected()}
    }
    /** Metadata fallback for a currently verified native song when its
     * exact collection cannot be opened. Never invent playback. */
    fun openVerifiedMetadataOnly(key:String){
        val item=exactItem(key)?:return
        val g=owner?:return
        val searchLease=ProviderReadLease.acquire(g,listOf(ProviderCapability.CATALOG_SEARCH to item.identity.provider))?:return
        closeAllDetails()
        val type=when(item.identity.kind){CatalogSearchKind.ARTIST->BrowseType.ARTIST;CatalogSearchKind.ALBUM->BrowseType.ALBUM;CatalogSearchKind.TRACK->BrowseType.OTHER}
        val exact=AriaNativeDetailRoute.parse(key)?:AriaNativeDetailRoute(item.identity.provider,type,item.identity.nativeId,item.identity.storefront,key)
        val page=DetailPage(browseId=key,title=item.title,subtitle=item.subtitle.orEmpty(),thumbnailUrl=item.artworkUrl,songs=UiState.Success(emptyList()),type=type)
        val tracks=if(type==BrowseType.OTHER)listOf(NativeMetadataTrack(key,item.title,item.subtitle,null,null,durationMs=item.durationMs))else emptyList()
        val snap=AriaNativeDetailSnapshot(exact,page,tracks)
        stack+=Frame(key,item.title,searchLease,null,DetailView(key,item.title,snap,false),{exactItem(key)==item})
        purgeDetails()
    }
    private fun sources(g:ProviderPolicyGate):List<AriaNativeDetailSource>{
        detailFactory?.let{return it(g)}
        val out=mutableListOf<AriaNativeDetailSource>()
        if(g.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,BuiltInProviderKeys.YOUTUBE_MUSIC)!=null)
            out+=YouTubeMusicAriaDetailSource(YouTubeMusicCatalogGateway(
                YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{g}),g))
        if(g.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,BuiltInProviderKeys.SPOTIFY)!=null){
            val active={gate()===g&&g.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,BuiltInProviderKeys.SPOTIFY)!=null}
            out+=SpotifyAriaDetailSource(Discovery(SpotifyAnonymousCatalogHttp({active()}),active)::load)
        }
        return out
    }
    private fun begin(card:ShelfItem,lease:ProviderReadLease,origin:String?=null,accept:(ShelfItem)->Boolean){
        val g=owner?:return
        val route=AriaNativeDetailRoute.parse(card.browseId)?:return
        if(!lease.isCurrent()||!accept(card))return
        val reader=AriaNativeDetailReader({gate()},sources(g))
        detailJob?.cancel()
        val verifiedSearchRoot=origin==null&&stack.isEmpty()
        val rootProof=if(origin==null)stack.firstOrNull()?.proofCurrent?:({accept(card)})else null
        val frame=Frame(route.key,card.title,lease,reader,DetailView(route.key,card.title,origin=origin),rootProof)
        stack+=frame;_detail.value=frame.view
        detailJob=scope.launch {
            val result=reader.open(card,allowVerifiedCardArtwork=verifiedSearchRoot,admitted=accept)
            if(stack.lastOrNull()!==frame||!lease.isCurrent()||gate()!==g)return@launch
            val view=when(result){
                is ProviderCallResult.Success->frame.view.copy(snapshot=result.value,loading=false)
                else->frame.view.copy(loading=false,failed=true)
            }
            stack[stack.lastIndex]=frame.copy(view=view);purgeDetails()
        }
    }
    fun albumCredit(snapshot:AriaNativeDetailSnapshot):ShelfItem?{
        val parent=stack.lastOrNull{it.view.snapshot===snapshot}?:return null
        if(parent.reader?.visible()!==snapshot || !parent.lease.isCurrent() ||
            snapshot.route.kind!=BrowseType.ALBUM || parent.proofCurrent?.invoke()!=true)return null
        val album=exactItem(snapshot.route.key)?:return null
        val id=album.artistNativeId?.takeIf{it.isNotBlank()}?:return null
        val credit=album.subtitle?.trim()?.takeIf{it.isNotEmpty()}?:return null
        val artist=album.copy(identity=album.identity.copy(kind=CatalogSearchKind.ARTIST,nativeId=id))
        val key=sourceKey(artist)?:return null
        val route=AriaNativeDetailRoute.parse(key)?:return null
        if(route.provider!=snapshot.route.provider || route.market!=snapshot.route.market)return null
        return ShelfItem(credit,"",null,null,key)
    }
    fun openRelated(card:ShelfItem){
        val parent=stack.lastOrNull()?:return
        val snap=parent.view.snapshot?:return
        if(parent.reader?.visible()!==snap||!parent.lease.isCurrent()||card.videoId!=null||
            (snap.page.sections.none{card in it.items} && albumCredit(snap)!=card)||stack.size>=32)return
        val route=AriaNativeDetailRoute.parse(card.browseId)?:return
        if(route.provider!=snap.route.provider||route.market!=snap.route.market)return
        val lease=ProviderReadLease.acquire(gate(),listOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to route.provider))?:return
        begin(card,lease,parent.view.origin){candidate->parent.lease.isCurrent()&&parent.reader?.visible()===snap&&(candidate in snap.page.sections.flatMap{it.items} || albumCredit(snap)==candidate)}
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
