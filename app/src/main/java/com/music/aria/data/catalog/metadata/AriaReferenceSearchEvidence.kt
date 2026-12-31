package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.*
import com.music.aria.ui.*
import kotlinx.coroutines.*

/** Opt-in per coroutine scope. The live test supplies the only recorder. */
internal abstract class AriaSearchTrace : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<AriaSearchTrace>
    abstract fun record(stage:String, source:String, operation:String, key:Any?,
                        start:Long, end:Long, outcome:String)
}

internal inline fun <T> AriaSearchTrace?.timedSearch(
    stage:String, source:String="-", operation:String="-", key:Any?=null, block:()->T
):T {
    if(this==null) return block()
    val start=System.nanoTime()
    var outcome="exception"
    try {
        val result=block()
        outcome=when(result) {
            null -> "empty"
            is ProviderCallResult<*> -> if(result is ProviderCallResult.Success<*>) "returned" else "provider_failure"
            else -> "returned"
        }
        return result
    } catch(c:CancellationException) {
        outcome="cancelled"
        throw c
    } finally {
        record(stage,source,operation,key,start,System.nanoTime(),outcome)
    }
}

internal fun searchTraceSource(provider:ProviderKey)=when(provider){
    BuiltInProviderKeys.APPLE_MUSIC_WEB -> "AMS"
    BuiltInProviderKeys.SPOTIFY -> "SPOTIFY"
    BuiltInProviderKeys.YOUTUBE_MUSIC -> "YOUTUBE_MUSIC"
    else -> "OTHER"
}

/** A proof snapshot exposes only still-authorized direct pairs. It may
 * lose a source after loading; the public projection must re-evaluate it. */
internal fun interface AriaReferenceSearchProof{
    fun currentPairs():List<DirectReferenceArtistPair>
    fun deferredEditions():Boolean=false
    fun currentOfficialEditions():List<AriaVerifiedOfficialSourceEdition> = emptyList()
    fun currentRows():List<CatalogSearchItem> = emptyList()
}
internal fun interface AriaReferenceSearchEvidence{
    suspend fun verifyWindow(query:String,rows:List<CatalogSearchItem>,pagePreferred:Set<Pair<AriaReferenceCatalog,String>>,
        firstMixedPage:Boolean,onPartial:(AriaReferenceSearchProof)->Unit):AriaReferenceSearchProof=
        verify(query,rows,pagePreferred,onPartial)
    suspend fun verify(query:String,rows:List<CatalogSearchItem>):AriaReferenceSearchProof
    suspend fun verify(query:String,rows:List<CatalogSearchItem>,
        pagePreferred:Set<Pair<AriaReferenceCatalog,String>>):AriaReferenceSearchProof=verify(query,rows)
    suspend fun verify(query:String,rows:List<CatalogSearchItem>,pagePreferred:Set<Pair<AriaReferenceCatalog,String>>,
        onPartial:(AriaReferenceSearchProof)->Unit):AriaReferenceSearchProof=verify(query,rows,pagePreferred)
}
internal fun referenceArtistSeeds(rows:List<CatalogSearchItem>,query:String):List<AriaDirectReferenceReader.Seed>{
    val folded=ariaSearchFold(query)
    return rows.sortedBy{row->
        val title=ariaSearchFold(row.title);val credit=ariaSearchFold(row.subtitle.orEmpty())
        when{
            row.identity.kind==CatalogSearchKind.ARTIST&&directReferenceArtistTitle(row.title)==directReferenceArtistTitle(query)->0
            title==folded||"$title $credit"==folded||"$credit $title"==folded->1
            credit==folded->2
            row.identity.kind==CatalogSearchKind.ARTIST->3
            else->4
        }
    }.mapNotNull{row->
        val key=referenceSearchKey(row)?:return@mapNotNull null
        val id=if(key.type==AriaSearchType.ARTIST)key.id else row.artistNativeId?:return@mapNotNull null
        val name=if(key.type==AriaSearchType.ARTIST)row.title else row.subtitle?.takeIf{it.isNotBlank()}?:return@mapNotNull null
        if(id.isBlank()||name.isBlank())return@mapNotNull null
        AriaDirectReferenceReader.Seed(key.catalog,id,name)
    }.distinct()
}
private fun albumTitlePhrase(title:String,work:String)=work.isNotBlank()&&" ${ariaSearchFold(title)} ".contains(" $work ")
internal fun preferredReferenceEditions(rows:List<CatalogSearchItem>,query:String):Set<Pair<AriaReferenceCatalog,String>>{
    val q=ariaSearchFold(query)
    return rows.filter{r->
        val title=ariaSearchFold(r.title);val credit=ariaSearchFold(r.subtitle.orEmpty())
        title==q||"$title $credit"==q||"$credit $title"==q||
            r.identity.kind==CatalogSearchKind.ALBUM&&credit.isNotBlank()&&when{
                q.startsWith("$credit ")->albumTitlePhrase(r.title,q.removePrefix("$credit "))
                q.endsWith(" $credit")->albumTitlePhrase(r.title,q.removeSuffix(" $credit"))
                else->false
            }
    }.mapNotNull{r->
        val key=referenceSearchKey(r)?:return@mapNotNull null
        val id=when(key.type){AriaSearchType.ALBUM->key.id;AriaSearchType.TRACK->r.albumNativeId;else->null}
        id?.takeIf{it.isNotBlank()}?.let{key.catalog to it}
    }.toSet()
}
/** A user-requested later native page can introduce new owning editions
 * for the exact artist intent. These IDs are requests, never admission. */
internal fun referencePageEditionCandidates(all:List<CatalogSearchItem>,added:List<CatalogSearchItem>,query:String):Set<Pair<AriaReferenceCatalog,String>>{
    val artistKey=directReferenceArtistTitle(query)
    if(artistKey.isBlank())return emptySet()
    val known=all.filter{it.identity.kind==CatalogSearchKind.ARTIST&&directReferenceArtistTitle(it.title)==artistKey}
        .mapNotNull(::referenceSearchKey).groupBy{it.catalog}.mapValues{(_,rows)->rows.map{it.id}.toSet()}
    return added.mapNotNull{r->
        val key=referenceSearchKey(r)?:return@mapNotNull null
        val credit=r.artistNativeId?.let{it in known[key.catalog].orEmpty()}
            ?: (directReferenceArtistTitle(r.subtitle.orEmpty())==artistKey)
        if(!credit)return@mapNotNull null
        val id=when(key.type){AriaSearchType.ALBUM->key.id;AriaSearchType.TRACK->r.albumNativeId;else->null}
        id?.takeIf{it.isNotBlank()}?.let{key.catalog to it}
    }.distinct().groupBy{it.first}.values.flatMap{it.take(4)}.toSet()
}
internal data class ReferenceCompoundHint(val artist:String,val work:String)
private fun workBase(title:String)=ariaSearchFold(title.replace(Regex("""\s*\([^()]{1,80}\)\s*$"""),""))
/** Query decomposition only proposes source reads. No artist/name match is
 * itself identity evidence. Exact full-query artist intents need no extra
 * traffic; a compound work+credit may need separate typed source queries. */
internal fun referenceCompoundHints(query:String,rows:List<CatalogSearchItem>):List<ReferenceCompoundHint>{
    val q=ariaSearchFold(query)
    if(q.isBlank())return emptyList()
    val exactArtistSources=rows.filter{it.identity.kind==CatalogSearchKind.ARTIST&&directReferenceArtistTitle(it.title)==directReferenceArtistTitle(query)}
        .map{it.identity.provider}.distinct()
    if(exactArtistSources.size>=2)return emptyList()
    val explicit=rows.filter{it.identity.kind!=CatalogSearchKind.ARTIST}.mapNotNull{row->
        val credit=row.subtitle?.trim()?.takeIf{it.isNotBlank()}?:return@mapNotNull null
        val a=ariaSearchFold(credit)
        val t=listOf(ariaSearchFold(row.title),workBase(row.title)).distinct().firstOrNull{
            q=="$a $it"||q=="$it $a"
        }?:return@mapNotNull null
        ReferenceCompoundHint(credit,t)
    }.distinctBy{ariaSearchFold(it.artist) to ariaSearchFold(it.work)}
    if(explicit.isNotEmpty())return explicit.take(2)
    // A multiword work is not necessarily the last token. Use native
    // artist titles/credits seen in the current search to propose both
    // directions; the subsequent typed source reads still prove identity.
    val observed=rows.mapNotNull{row->
        val name=(if(row.identity.kind==CatalogSearchKind.ARTIST)row.title else row.subtitle)?.trim()?.takeIf{it.isNotBlank()}
            ?:return@mapNotNull null
        val key=ariaSearchFold(name)
        val work=when{
            q.startsWith("$key ")&&q.length>key.length+1->q.removePrefix("$key ")
            q.endsWith(" $key")&&q.length>key.length+1->q.removeSuffix(" $key")
            else->return@mapNotNull null
        }
        Triple(ReferenceCompoundHint(name,work),row.identity.provider,row.identity.kind==CatalogSearchKind.ARTIST)
    }.groupBy{ariaSearchFold(it.first.artist) to ariaSearchFold(it.first.work)}
        .values.sortedWith(compareByDescending<List<Triple<ReferenceCompoundHint,ProviderKey,Boolean>>>{it.map{v->v.second}.distinct().size}
            .thenByDescending{it.count{v->v.third}}).map{it.first().first}
    if(observed.isNotEmpty())return observed.take(2)
    val words=query.trim().split(Regex("\\s+")).filter{it.isNotBlank()}
    if(words.size !in 2..5)return emptyList()
    // Prefer a multi-word artist at either end over speculative token fanout.
    return if(words.size==2)listOf(ReferenceCompoundHint(words.first(),words.last()),ReferenceCompoundHint(words.last(),words.first()))
    else listOf(ReferenceCompoundHint(words.dropLast(1).joinToString(" "),words.last()),
        ReferenceCompoundHint(words.first(),words.drop(1).joinToString(" ")))
        .distinctBy{ariaSearchFold(it.artist) to ariaSearchFold(it.work)}.take(2)
}

internal class DirectAriaReferenceSearchEvidence(
    private val gate:ProviderPolicyGate,private val currentGate:()->ProviderPolicyGate?,
    private val index:AriaIndexEngine?=null,
):AriaReferenceSearchEvidence{
    private val reader=AriaDirectReferenceReader(gate,currentGate)
    private val native=AriaCatalogContributionReader(currentGate,nativeCatalogContributionAdapters(gate))
    private val memo=AriaReferenceCandidateMemo()
    override suspend fun verify(query:String,rows:List<CatalogSearchItem>):AriaReferenceSearchProof=verify(query,rows,emptySet())
    override suspend fun verify(query:String,rows:List<CatalogSearchItem>,pagePreferred:Set<Pair<AriaReferenceCatalog,String>>):AriaReferenceSearchProof=verify(query,rows,pagePreferred){}
    override suspend fun verify(query:String,rows:List<CatalogSearchItem>,pagePreferred:Set<Pair<AriaReferenceCatalog,String>>,
        onPartial:(AriaReferenceSearchProof)->Unit):AriaReferenceSearchProof=
        verifyWindow(query,rows,pagePreferred,false,onPartial)
    override suspend fun verifyWindow(query:String,rows:List<CatalogSearchItem>,
        pagePreferred:Set<Pair<AriaReferenceCatalog,String>>,firstMixedPage:Boolean,
        onPartial:(AriaReferenceSearchProof)->Unit):AriaReferenceSearchProof{
        val extra=mutableListOf<Pair<ProviderReadLease,CatalogSearchItem>>()
        suspend fun read(kind:CatalogSearchKind,q:String,only:Set<ProviderKey>?=null):List<Pair<ProviderReadLease,CatalogSearchItem>> = coroutineScope{
            native.eligible(kind).filter{only==null || it in only}.map{provider->async{
                if(currentGate()!==gate)return@async emptyList()
                val key=AriaReferenceCandidateMemo.Key(provider,kind,q,"br")
                memo.get(key)?.let{cached->return@async cached.rows.map{cached.lease to it}}
                val lease=ProviderReadLease.acquire(gate,listOf(ProviderCapability.CATALOG_SEARCH to provider))?:return@async emptyList()
                val response=try{coroutineContext[AriaSearchTrace].timedSearch("lookup",searchTraceSource(provider),kind.name,q){
                    withTimeoutOrNull(25_000L){native.read(provider,CatalogSearchRequest(kind,q,"br",1,20))}
                }}
                    catch(c:CancellationException){throw c}catch(_:Exception){return@async emptyList()}
                if(!lease.isCurrent()||currentGate()!==gate)return@async emptyList()
                val rows=(response as? ProviderCallResult.Success)?.value?.takeUnless{it.partial}?.items.orEmpty()
                memo.remember(key,lease,rows)
                rows.map{lease to it}
            }}.awaitAll().flatten()
        }
        for(hint in referenceCompoundHints(query,rows)){
            val artistKey=ariaSearchFold(hint.artist);val workKey=ariaSearchFold(hint.work)
            val artists=read(CatalogSearchKind.ARTIST,hint.artist).filter{directReferenceArtistTitle(it.second.title)==directReferenceArtistTitle(hint.artist)}
            if(artists.map{it.second.identity.provider}.distinct().size<2)continue
            val byProvider=artists.groupBy{it.second.identity.provider}.mapValues{(_,values)->values.map{it.second.identity.nativeId}.toSet()}
            extra+=artists
            for(kind in listOf(CatalogSearchKind.TRACK,CatalogSearchKind.ALBUM)){
                extra+=read(kind,hint.work).filter{(_,row)->
                    val ids=byProvider[row.identity.provider].orEmpty()
                    val sourceTitle=ariaSearchFold(row.title)
                    (sourceTitle==workKey||workBase(row.title)==workKey||kind==CatalogSearchKind.ALBUM&&albumTitlePhrase(row.title,workKey))&&
                        (row.artistNativeId?.let{it in ids}?: (ariaSearchFold(row.subtitle.orEmpty())==artistKey))
                }
            }
        }
        // Recover only missing native rows. The ordinary direct reader below
        // still verifies official editions, artist credits and live policy.
        val cfg=MusicBrainzIndexAndroidRuntime.current()
        val lease=if(cfg!=null)acquireMusicBrainzIndexGenreDiscoveryLease(gate) else null
        fun currentHint()=if(cfg==null)AriaTrackHints.lookup(query)
            else if(lease?.isCurrent()==true)cfg.trackHint(query) else null
        val hint=currentHint()
        if(hint!=null && currentGate()===gate){
            val enabled=native.eligible(CatalogSearchKind.TRACK).toSet().intersect(hint.refs.keys)
            val present=(rows+extra.map{it.second}).filter(hint::accepts).map{it.identity.provider}.toSet()
            val missing=enabled-present
            if(enabled.size>=2 && missing.isNotEmpty() && present.isNotEmpty()){
                val recovered=withTimeoutOrNull(3000L){
                    read(CatalogSearchKind.TRACK,hint.query,missing)
                }.orEmpty()
                extra+=recovered.filter{(lease,item)->lease.isCurrent() && currentGate()===gate && currentHint()==hint && hint.accepts(item)}
            }
        }
        val candidates=(rows+extra.map{it.second}).distinctBy{it.identity}
        val hints=referenceCompoundHints(query,rows)
        val nativeSeeds=referenceArtistSeeds(candidates,query)
        val requested=nativeSeeds+kotlin.coroutines.coroutineContext[AriaSearchTrace].timedSearch("index","-","seeds"){
            index?.seeds(query,nativeSeeds).orEmpty()
        }
        var deferred=false
        val ready:((AriaDirectReferenceReader.Resolution)->Boolean)?=if(!firstMixedPage) null else { batch ->
            val graph=buildVerifiedReferenceGraph(batch.currentPairs())
            val artist=graph.groups.singleOrNull{it.type==AriaSearchType.ARTIST && !it.singleOfficial}
            // Require every active source to corroborate this artist. Count only
            // rows surviving the actual mixed-results projection, never raw tracks.
            deferred=artist!=null && currentGate()===gate && batch.anchors.all{anchor->
                artist.keys.any{it.catalog==anchor.seed.catalog && it.id==anchor.seed.nativeId}
            } && verifiedReferenceSearchRows(query,candidates+batch.currentRows(),graph,
                topResults=true,committedPrefix=emptyList(),allowAlternateArtwork={false})
                .count{gate.open(ProviderCapability.CATALOG_SEARCH,it.row.identity.provider)!=null}>=20
            deferred
        }
        var resolution=reader.resolve(requested,query,preferredReferenceEditions(candidates,query)+pagePreferred,candidates,hints,
            stopAfter=ready,onPartial={early->
                if(currentGate()===gate)onPartial(object:AriaReferenceSearchProof{
                    override fun currentPairs()=early.currentPairs()
                    override fun currentRows()=early.currentRows().map{row->
                        val cap=if(row.identity.kind==CatalogSearchKind.ARTIST)ProviderCapability.ARTIST_ARTWORK else ProviderCapability.RELEASE_ARTWORK
                        if(gate.open(cap,row.identity.provider)==null)row.copy(artworkUrl=null)else row
                    }
                })
            })
        if(deferred){
            val at=System.nanoTime()
            kotlin.coroutines.coroutineContext[AriaSearchTrace]?.record("deferred","-","album",null,at,at,"returned")
        }
        var graph=buildVerifiedReferenceGraph(resolution.currentPairs())
        // Work search can return different official editions on different
        // catalogs. For an already-proved artist, follow the actual
        // source-observed owning album title to a counterpart. Album
        // title here schedules a read, never proves an identity.
        val recover=mutableListOf<Pair<ProviderReadLease,CatalogSearchItem>>()
        // A thin literal discography may have counterparts outside both
        // first shelves. Reuse only native album rows already returned for
        // this search and tied by ID to the same proven artist. Schedule
        // matching titles together, then require the usual detail proofs.
        val literalGroup=graph.groups.singleOrNull{g->g.type==AriaSearchType.ARTIST&&
            g.titles.isNotEmpty()&&g.titles.values.all{directReferenceArtistTitle(it)==directReferenceArtistTitle(query)}}
        if(!deferred&&literalGroup!=null&&hints.isEmpty()&&graph.groups.count{it.type==AriaSearchType.ALBUM&&literalGroup.identity in it.artists}<4){
            val albums=rows.filter{row->
                val key=referenceSearchKey(row)
                key?.type==AriaSearchType.ALBUM&&graph.find(key)==null&&
                    literalGroup.keys.any{it.catalog==key.catalog&&it.id==row.artistNativeId}
            }.distinctBy{it.identity}.groupBy{directReferenceEditionTitle(it.title)}
            val paired=albums.filter{(title,items)->
                val sources=items.mapNotNull{referenceSearchKey(it)?.catalog}
                title.isNotBlank()&&sources.distinct().size>=2&&sources.size==sources.distinct().size
            }.values.take(2).flatten()
            if(paired.isNotEmpty()){
                resolution=reader.extendTargetAlbums(resolution,paired)
                graph=buildVerifiedReferenceGraph(resolution.currentPairs())
            }
        }
        for(hint in hints){
            val work=ariaSearchFold(hint.work)
            fun workMatches(title:String):Boolean{
                val text=ariaSearchFold(title)
                return text==work||workBase(title)==work||work.length>=4&&text.startsWith("$work ")
            }
            val groups=graph.groups.filter{g->g.type==AriaSearchType.ARTIST&&
                g.titles.values.all{directReferenceArtistTitle(it)==directReferenceArtistTitle(hint.artist)}}
            val observed=resolution.currentRows()
            val ownerTitles=groups.flatMap{group->
                if(graph.groups.any{it.type==AriaSearchType.TRACK&&group.identity in it.artists&&it.titles.values.any(::workMatches)})
                    return@flatMap emptyList()
                val tracks=observed.filter{r->
                    val key=referenceSearchKey(r)
                    key?.type==AriaSearchType.TRACK&&workMatches(r.title)&&r.albumNativeId!=null&&
                        group.keys.any{it.catalog==key.catalog&&it.id==r.artistNativeId}
                }
                val owned=tracks.mapNotNull{r->referenceSearchKey(r)?.let{it.catalog to r.albumNativeId!!}}.toSet()
                observed.filter{r->val key=referenceSearchKey(r)
                    key?.type==AriaSearchType.ALBUM&&(key.catalog to key.id) in owned
                }
            }.sortedWith(compareByDescending<CatalogSearchItem>{directReferenceEditionTitle(it.title)==work}
                .thenByDescending{it.identity.provider==BuiltInProviderKeys.APPLE_MUSIC_WEB}).distinctBy{directReferenceEditionTitle(it.title)}.take(2)
            for(album in ownerTitles){
                val title=directReferenceEditionTitle(album.title)
                if(title.isBlank())continue
                recover+=read(CatalogSearchKind.ALBUM,album.title).filter{(_,r)->
                    directReferenceEditionTitle(r.title)==title&&
                        (r.artistNativeId==null||groups.any{g->g.keys.any{k->
                            k.catalog==referenceSearchKey(r)?.catalog&&k.id==r.artistNativeId
                        }})
                }
            }
        }
        if(recover.isNotEmpty()){
            resolution=reader.extendTargetAlbums(resolution,recover.map{it.second}.distinctBy{it.identity})
            extra+=recover;graph=buildVerifiedReferenceGraph(resolution.currentPairs())
        }
        val unique=mutableListOf<Pair<AriaDirectReferenceReader.Anchor,AriaVerifiedOfficialSourceEdition>>()
        val uniqueRows=mutableListOf<Pair<AriaDirectReferenceReader.Anchor,CatalogSearchItem>>()
        val singleCandidates=(candidates+resolution.currentRows().filter{it.identity.kind==CatalogSearchKind.ALBUM}).filter{row->
            val key=referenceSearchKey(row)
            key!=null&&key.type in setOf(AriaSearchType.ALBUM,AriaSearchType.TRACK)&&
                graph.find(key)==null&&officialSourceEditionLabel(key.catalog,row.title)
        }.distinctBy{it.identity}.sortedByDescending{row->hints.any{hint->
            workBase(row.title)==ariaSearchFold(hint.work)||ariaSearchFold(row.title).startsWith(ariaSearchFold(hint.work)+" ")
        }}.take(4)
        for(row in singleCandidates){
            val key=referenceSearchKey(row)?:continue
            val albumId=if(key.type==AriaSearchType.ALBUM)key.id else row.albumNativeId
            val anchor=resolution.anchors.filter{a->
                a.seed.catalog==key.catalog&&a.current()&&
                    (row.artistNativeId?.let{it==a.seed.nativeId}?: (a.refs.any{it.id==albumId}||
                        directReferenceArtistTitle(row.subtitle.orEmpty())==directReferenceArtistTitle(a.title)))&&
                    graph.find(ReferenceNativeKey(AriaSearchType.ARTIST,a.seed.catalog,a.seed.nativeId))!=null
            }.singleOrNull()?:continue
            val artist=ReferenceNativeKey(AriaSearchType.ARTIST,anchor.seed.catalog,anchor.seed.nativeId)
            val reads=if(key.type==AriaSearchType.TRACK&&albumId==null)reader.targetedSongEditions(anchor,row)
                else listOf(reader.candidateEdition(anchor,row))
            for(read in reads){
                val edition=read.edition?:continue
                officialSourceEditionEvidence(row,artist,edition)?.let{unique+=anchor to it;uniqueRows+=anchor to row}
                // A source song row may omit album identity. Only its
                // actual confirmed owning album metadata can prove the
                // explicit source-specific edition in that case.
                for(album in read.rows.filter{it.identity.kind==CatalogSearchKind.ALBUM}){
                    officialSourceEditionEvidence(album,artist,edition)?.let{unique+=anchor to it;uniqueRows+=anchor to album}
                }
            }
        }
        return object:AriaReferenceSearchProof{
            override fun deferredEditions()=deferred
            override fun currentPairs()=resolution.currentPairs()
            override fun currentOfficialEditions()=unique.filter{it.first.current()}.map{it.second}
            override fun currentRows():List<CatalogSearchItem>{
                val observed=(resolution.currentRows()+uniqueRows.filter{it.first.current()}.map{it.second}).map{row->
                    val cap=if(row.identity.kind==CatalogSearchKind.ARTIST)ProviderCapability.ARTIST_ARTWORK else ProviderCapability.RELEASE_ARTWORK
                    if(gate.open(cap,row.identity.provider)==null)row.copy(artworkUrl=null)else row
                }
                return observed+extra.filter{it.first.isCurrent()&&currentGate()===gate}.map{it.second}
            }
        }
    }
}
/** Merge only facts still backed by available pair proofs. Pagination may
 * add an edition for a known artist; it cannot overwrite contradictory
 * native metadata or manufacture an additional source. */
internal fun mergeSearchProofs(proofs:List<AriaReferenceSearchProof>):AriaVerifiedReferenceGraph{
    val pairs=proofs.flatMap{it.currentPairs()}
    val artists=pairs.flatMap{listOf(it.left,it.right)}.groupBy{it.catalog to it.nativeId}.values.mapNotNull{rows->
        val first=rows.first()
        if(rows.map{ariaSearchFold(it.title)}.distinct().size!=1)return@mapNotNull null
        val editions=rows.flatMap{it.editions}.groupBy{it.nativeId}.values.mapNotNull{values->
            values.distinct().singleOrNull()
        }
        first.copy(editions=editions)
    }
    val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(artists))
    return appendVerifiedOfficialSourceEditions(graph,proofs.flatMap{it.currentOfficialEditions()})
}
