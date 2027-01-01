package com.music.aria.data.catalog.metadata

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.providers.*
import com.music.aria.ui.AriaReferenceCatalog
import com.music.aria.ui.ariaSearchFold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll

/** The source-native evidence reader used by public search, not an offline
 * title matcher. All metadata reads require the ORIGINAL provider's search
 * and editorial lease. Spotify uses its public visitor catalog, never the account. No audio. */
internal class AriaDirectReferenceReader(
    private val gate:ProviderPolicyGate,
    private val currentGate:()->ProviderPolicyGate?,
    private val apple:AppleMusicWebEditorialGateway=AppleMusicWebEditorialGateway(
        AppleMusicWebCatalog(AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{gate})),gate),
    private val youtube:YouTubeMusicCatalogGateway=YouTubeMusicCatalogGateway(
        YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{gate}),gate),
    private val clock:()->Long={System.currentTimeMillis()},
) {
    internal data class Seed(val catalog:AriaReferenceCatalog,val nativeId:String,val title:String)
    internal data class EditionRef(val id:String,val title:String,val year:Int?=null,val youtubeType:YouTubeMusicReleaseType?=null)
    internal data class Anchor internal constructor(
        val seed:Seed,val title:String,val refs:List<EditionRef>,internal val current:()->Boolean,
        val topSongs:List<CatalogSearchItem> = emptyList(),
        val artistRow:CatalogSearchItem?=null,
    )
    internal enum class Failure { UNAVAILABLE, MISSING_HEADER, MISSING_TRACKLIST, STALE }
    internal data class EditionRead(val edition:DirectReferenceEdition?=null,val failure:Failure?=null,
        val explicitAudioRows:Int=0,val durationRows:Int=0,val exactCredit:Boolean=false,val reasons:Set<String> = emptySet(),
        val rows:List<CatalogSearchItem> = emptyList())
    private data class Memo<T>(val value:T,val at:Long)
    private val artistCache=LinkedHashMap<Seed,Memo<Anchor>>(64,.75f,true)
    private val editionCache=LinkedHashMap<Pair<Seed,EditionRef>,Memo<Pair<Anchor,EditionRead>>>(128,.75f,true)
    private val ttl=5*60_000L
    private fun <K,V> remembered(cache:LinkedHashMap<K,Memo<V>>,key:K):V? = synchronized(cache){
        val row=cache[key]?:return@synchronized null
        row.value.takeIf{clock()-row.at in 0..ttl}?:run{cache.remove(key);null}
    }
    private fun <K,V> remember(cache:LinkedHashMap<K,Memo<V>>,key:K,value:V,max:Int)=synchronized(cache){
        cache[key]=Memo(value,clock())
        while(cache.size>max)cache.remove(cache.keys.first())
    }
    private val spotify by lazy {
        val active={isCurrent(AriaReferenceCatalog.SPOTIFY)}
        Discovery(SpotifyAnonymousCatalogHttp({isCurrent(AriaReferenceCatalog.SPOTIFY)}),active)
    }
    private fun provider(catalog:AriaReferenceCatalog)=when(catalog){
        AriaReferenceCatalog.AMS->BuiltInProviderKeys.APPLE_MUSIC_WEB
        AriaReferenceCatalog.SPOTIFY->BuiltInProviderKeys.SPOTIFY
        AriaReferenceCatalog.YOUTUBE_MUSIC->BuiltInProviderKeys.YOUTUBE_MUSIC
    }
    private fun isCurrent(catalog:AriaReferenceCatalog):Boolean =
        currentGate()===gate&&gate.open(ProviderCapability.CATALOG_SEARCH,provider(catalog))!=null&&
            gate.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,provider(catalog))!=null
    private fun lease(catalog:AriaReferenceCatalog):ProviderReadLease?=ProviderReadLease.acquire(gate,listOf(
        ProviderCapability.CATALOG_SEARCH to provider(catalog),ProviderCapability.EDITORIAL_DISCOGRAPHY to provider(catalog)))
    private suspend fun <T> bounded(catalog:AriaReferenceCatalog,operation:String,id:String,block:suspend()->T):T?=
        kotlin.coroutines.coroutineContext[AriaSearchTrace].timedSearch("detail",catalog.name,operation,id){
        withTimeoutOrNull(35_000L){
        try{block()}catch(c:CancellationException){throw c}catch(_:Exception){null}
        }
    }
    private fun <T> appleValue(r:ProviderCallResult<AppleMusicWebEditorialResult<T>>?):T?=when(val o=(r as? ProviderCallResult.Success)?.value?.outcome){
        is AppleMusicWebOutcome.Complete->o.value;is AppleMusicWebOutcome.Partial->o.value;else->null}
    private fun <T> ytValue(r:ProviderCallResult<YouTubeMusicCatalogResponse<T>>?):T?=when(val o=(r as? ProviderCallResult.Success)?.value?.outcome){
        is YouTubeMusicOutcome.Complete->o.value;is YouTubeMusicOutcome.Partial->o.value;else->null}
    /** Same anonymous clients and market as the artist proof. A relation is
     * evidence of a recommendation only; identity is checked separately. */
    suspend fun neighbors(seed:Seed):List<com.music.aria.data.model.ShelfItem>{
        val ticket=lease(seed.catalog)?:return emptyList()
        if(!isCurrent(seed.catalog))return emptyList()
        fun card(title:String,art:String?,route:String)=
            com.music.aria.data.model.ShelfItem(title,"Artista",art,null,route)
        val rows=bounded<List<com.music.aria.data.model.ShelfItem>>(seed.catalog,"neighbors",seed.nativeId){
            when(seed.catalog){
                AriaReferenceCatalog.AMS->{
                    val page=appleValue(apple.artist(seed.nativeId,"br"))?:return@bounded emptyList()
                    if(page.identity.id!=seed.nativeId || page.identity.storefront!="br" ||
                        page.identity.kind!=AppleMusicWebKind.ARTIST)return@bounded emptyList()
                    page.similarArtists.filter{it.kind==AppleMusicWebKind.ARTIST && it.storefront=="br"}
                        .map{card(it.title,appleMusicWebArtworkUrl(it.artworkUrl,320),it.scopedId)}
                }
                AriaReferenceCatalog.SPOTIFY->{
                    val key=Key(Kind.ARTIST,seed.nativeId)
                    val page=(spotify.load(Query.forKey(key)) as? Outcome.Ready)?.page?:return@bounded emptyList()
                    if(page.subject?.key!=key)return@bounded emptyList()
                    page.groups[Section.RELATED].orEmpty().filter{it.key.kind==Kind.ARTIST}
                        .map{card(it.title,it.image,it.key.uri)}
                }
                AriaReferenceCatalog.YOUTUBE_MUSIC->{
                    val page=ytValue(youtube.artist(seed.nativeId))?:return@bounded emptyList()
                    if(page.id!=seed.nativeId || page.market!="br")return@bounded emptyList()
                    page.relatedArtists.filter{it.kind==YouTubeMusicKind.ARTIST && it.market=="br"}
                        .map{card(it.title,YouTubeMusicArtwork.sanitizeAndResize(it.artworkUrl),it.scopedId)}
                }
            }
        }.orEmpty()
        return if(ticket.isCurrent()&&isCurrent(seed.catalog))rows else emptyList()
    }

    suspend fun artist(seed:Seed):Anchor?{
        val ticket=lease(seed.catalog)?:return null
        fun current()=ticket.isCurrent()&&isCurrent(seed.catalog)
        if(!current()||seed.title.isBlank()||seed.nativeId.isBlank())return null
        remembered(artistCache,seed)?.takeIf{it.current()}?.let{return it}
        var topSongs:List<CatalogSearchItem> = emptyList()
        var artistArt:String?=null
        fun candidate(id:String,title:String,credit:String?,art:String?,artistId:String?,album:String?,duration:Long?,isrc:String?=null)=
            CatalogSearchItem(CatalogNativeIdentity(provider(seed.catalog),CatalogSearchKind.TRACK,id,
                if(seed.catalog==AriaReferenceCatalog.SPOTIFY)null else "br"),title,credit,artworkUrl=art,
                artistNativeId=artistId,albumNativeId=album,durationMs=duration,recordingIsrc=isrc)
        val info:Pair<String,List<EditionRef>> = when(seed.catalog){
            AriaReferenceCatalog.AMS->{
                val r=appleValue(bounded(seed.catalog,"artist",seed.nativeId){apple.artist(seed.nativeId,"br")})?:return null
                if(r.identity.id!=seed.nativeId||r.identity.storefront!="br"||r.identity.kind!=AppleMusicWebKind.ARTIST)return null
                artistArt=appleMusicWebArtworkUrl(r.identity.artworkUrl,160)
                topSongs=r.topSongs.filter{it.kind==AppleMusicWebKind.SONG&&
                    (it.artistId?.let{id->id==seed.nativeId}?: (ariaSearchFold(it.artistName.orEmpty())==ariaSearchFold(seed.title)))}
                    .map{candidate(it.id,it.title,it.artistName,appleMusicWebArtworkUrl(it.artworkUrl,160),it.artistId,it.albumId,it.durationMillis,it.isrc)}
                r.identity.title to (r.albums+r.singlesAndEps).filter{it.kind==AppleMusicWebKind.ALBUM}.map{EditionRef(it.id,it.title,it.releaseDate?.take(4)?.toIntOrNull())}
            }
            AriaReferenceCatalog.YOUTUBE_MUSIC->{
                val r=ytValue(bounded(seed.catalog,"artist",seed.nativeId){youtube.artist(seed.nativeId)})?:return null
                if(r.id!=seed.nativeId||r.market!="br")return null
                artistArt=r.artworkUrl
                topSongs=r.topSongs.filter{it.kind==YouTubeMusicKind.SONG&&YouTubeMusicVideoFilter.isAllowedAudioTrack(it.musicVideoType)&&
                    (it.artists.any{a->a.browseId==seed.nativeId}||it.artists.all{a->a.browseId==null&&ariaSearchFold(a.name)==ariaSearchFold(seed.title)}&&it.artists.isNotEmpty())}
                    .map{candidate(it.id,it.title,it.artists.joinToString(", "){a->a.name},it.artworkUrl,
                        it.artists.singleOrNull()?.browseId,it.album?.browseId,it.durationMs)}
                r.name to (r.albums+r.singlesAndEps).filter{it.kind==YouTubeMusicKind.ALBUM}.map{EditionRef(it.id,it.title,it.releaseYear,it.releaseType)}
            }
            AriaReferenceCatalog.SPOTIFY->{
                val key=runCatching{Key(Kind.ARTIST,seed.nativeId)}.getOrNull()?:return null
                val r=(bounded(seed.catalog,"artist",seed.nativeId){spotify.load(Query.forKey(key))} as? Outcome.Ready)?.page?:return null
                val subject=r.subject?.takeIf{it.key==key}?:return null
                val disc=(bounded(seed.catalog,"discography",seed.nativeId){spotify.load(Query(Operation.ARTIST_DISCOGRAPHY,seed.nativeId,limit=20))} as? Outcome.Ready)?.page
                artistArt=subject.image
                topSongs=(r.groups[Section.TOP].orEmpty()+r.groups[Section.TRACKS].orEmpty()+r.groups[Section.POPULAR].orEmpty())
                    .filter{it.key.kind==Kind.TRACK&&(it.artistNativeId?.let{id->id==seed.nativeId}?:
                        (it.credit.isNullOrBlank()||ariaSearchFold(it.credit)==ariaSearchFold(seed.title)))}
                    .map{candidate(it.key.id,it.title,it.credit?:seed.title,it.image,it.artistNativeId,it.albumNativeId,it.durationMs,it.recordingIsrc)}
                subject.title to (r.groups[Section.ALBUMS].orEmpty()+r.groups[Section.SINGLES].orEmpty()+
                    r.groups[Section.LATEST].orEmpty()+r.groups[Section.POPULAR].orEmpty()+disc?.groups?.get(Section.DISCOGRAPHY).orEmpty())
                    .filter{it.key.kind==Kind.ALBUM&&it.albumType?.uppercase()!="COMPILATION"}
                    .map{EditionRef(it.key.id,it.title,it.date?.take(4)?.toIntOrNull())}
            }
        }
        if(!current()||directReferenceArtistTitle(info.first)!=directReferenceArtistTitle(seed.title))return null
        val refs=info.second.groupBy{it.id}.values.mapNotNull{rows->
            val first=rows.first();val years=rows.mapNotNull{it.year}.distinct()
            val types=rows.mapNotNull{it.youtubeType?.takeUnless{t->t==YouTubeMusicReleaseType.UNKNOWN}}.distinct()
            if(rows.map{directReferenceEditionTitle(it.title)}.distinct().size!=1||years.size>1||types.size>1)null
            else first.copy(year=years.singleOrNull(),youtubeType=types.singleOrNull())
        }
        val row=CatalogSearchItem(CatalogNativeIdentity(provider(seed.catalog),CatalogSearchKind.ARTIST,seed.nativeId,
            if(seed.catalog==AriaReferenceCatalog.SPOTIFY)null else "br"),info.first,artworkUrl=artistArt)
        return Anchor(seed,info.first,refs,::current,topSongs.distinctBy{it.identity},row).also{remember(artistCache,seed,it,96)}
    }

    suspend fun edition(anchor:Anchor,ref:EditionRef):EditionRead{
        if(!anchor.current()||ref !in anchor.refs)return EditionRead(failure=Failure.STALE)
        return readExactEdition(anchor,ref)
    }
    /** Exact native artist credit and same-source album relationship supplied
     * by a current candidate, never a title search. For a missing candidate
     * artist ID, require the artist's own exact album reference. */
    suspend fun candidateEdition(anchor:Anchor,row:CatalogSearchItem,verifiedAlbumHint:Boolean=false):EditionRead{
        val key=referenceSearchKey(row)?:return EditionRead(failure=Failure.UNAVAILABLE)
        if(!anchor.current()||key.catalog!=anchor.seed.catalog||
            (row.artistNativeId!=null&&row.artistNativeId!=anchor.seed.nativeId))return EditionRead(failure=Failure.STALE)
        val albumId=when(key.type){
            com.music.aria.ui.AriaSearchType.ALBUM->key.id
            com.music.aria.ui.AriaSearchType.TRACK->row.albumNativeId
            else->null
        }?.takeIf{it.isNotBlank()}?:return EditionRead(failure=Failure.UNAVAILABLE)
        val ref=anchor.refs.singleOrNull{it.id==albumId}
        if(ref==null&&row.artistNativeId!=anchor.seed.nativeId&&ariaSearchFold(row.subtitle.orEmpty())!=ariaSearchFold(anchor.title)&&
            !(verifiedAlbumHint&&key.type==com.music.aria.ui.AriaSearchType.ALBUM))
            return EditionRead(failure=Failure.UNAVAILABLE)
        // Native detail must verify its own album ID and credit. A track
        // row's title is never mistaken for an album title.
        val candidate=ref?:EditionRef(albumId,if(key.type==com.music.aria.ui.AriaSearchType.ALBUM)row.title else "")
        val read=readExactEdition(anchor,candidate)
        val ed=read.edition?:return read
        if(!ed.officialArtistAlbumContext)return EditionRead(failure=Failure.UNAVAILABLE)
        if(key.type==com.music.aria.ui.AriaSearchType.TRACK&&ed.tracks.none{t->
            t.nativeId==key.id&&t.explicitAudio&&anchor.seed.nativeId in t.artistNativeIds&&
                ariaSearchFold(t.title)==ariaSearchFold(row.title)&&
                (row.durationMs?.let{kotlin.math.abs(it-t.durationMs)<=2_000L}?:true)
        })return EditionRead(failure=Failure.UNAVAILABLE)
        return read
    }
    /** Exact requested song -> owning album relationship. A search result
     * alone is never enough; the source's native song and owning album
     * must corroborate its actual membership, audio, credit and title. */
    internal suspend fun targetedSongEditions(anchor:Anchor,row:CatalogSearchItem):List<EditionRead>{
        val key=referenceSearchKey(row)?:return emptyList()
        if(key.catalog!=anchor.seed.catalog||key.type!=com.music.aria.ui.AriaSearchType.TRACK||!anchor.current()||
            (row.artistNativeId?.let{it!=anchor.seed.nativeId}?: (ariaSearchFold(row.subtitle.orEmpty())!=ariaSearchFold(anchor.title))))return emptyList()
        val referenced=when(anchor.seed.catalog){
            AriaReferenceCatalog.AMS->{
                val detail=appleValue(bounded(anchor.seed.catalog,"song",key.id){apple.songCollections(key.id,"br")})
                val song=detail?.song
                if(song!=null&&song.id==key.id&&song.kind==AppleMusicWebKind.SONG&&
                    ariaSearchFold(song.title)==ariaSearchFold(row.title)&&
                    (song.artistId?.let{it==anchor.seed.nativeId}?: (ariaSearchFold(song.artistName.orEmpty())==ariaSearchFold(anchor.title))))
                    detail?.albumIds.orEmpty() else emptyList()
            }
            AriaReferenceCatalog.SPOTIFY->{
                val id=runCatching{Key(Kind.TRACK,key.id)}.getOrNull()?:return emptyList()
                val detail=(bounded(anchor.seed.catalog,"song",key.id){spotify.load(Query.forKey(id))} as? Outcome.Ready)?.page?.subject
                if(detail!=null&&detail.key==id&&ariaSearchFold(detail.title)==ariaSearchFold(row.title)&&
                    (detail.artistNativeId?.let{it==anchor.seed.nativeId}?: (ariaSearchFold(detail.credit.orEmpty())==ariaSearchFold(anchor.title))))
                    listOfNotNull(detail.albumNativeId) else emptyList()
            }
            AriaReferenceCatalog.YOUTUBE_MUSIC->emptyList()
        }
        if(!anchor.current())return emptyList()
        val ids=(listOfNotNull(row.albumNativeId)+referenced).distinct().take(2)
        return ids.mapNotNull{id->
            val ref=anchor.refs.singleOrNull{it.id==id}?:EditionRef(id,"")
            val read=readExactEdition(anchor,ref);val ed=read.edition?:return@mapNotNull null
            if(!ed.officialArtistAlbumContext||!ed.tracks.any{t->t.nativeId==key.id&&t.explicitAudio&&
                anchor.seed.nativeId in t.artistNativeIds&&ariaSearchFold(t.title)==ariaSearchFold(row.title)&&
                (row.durationMs?.let{kotlin.math.abs(it-t.durationMs)<=2_000L}?:true)})return@mapNotNull null
            read
        }
    }
    private suspend fun readExactEdition(anchor:Anchor,ref:EditionRef):EditionRead{
        if(!anchor.current())return EditionRead(failure=Failure.STALE)
        val cacheKey=anchor.seed to ref
        remembered(editionCache,cacheKey)?.takeIf{it.first.current()}?.let{return it.second}
        val result=when(anchor.seed.catalog){
            AriaReferenceCatalog.AMS->appleEdition(anchor,ref)
            AriaReferenceCatalog.YOUTUBE_MUSIC->ytEdition(anchor,ref)
            AriaReferenceCatalog.SPOTIFY->spotifyEdition(anchor,ref)
        }
        if(!anchor.current())return EditionRead(failure=Failure.STALE)
        if(result.edition!=null)remember(editionCache,cacheKey,anchor to result,256)
        return result
    }
    private fun nativeRow(anchor:Anchor,kind:CatalogSearchKind,id:String,title:String,credit:String?,
        art:String?,artistId:String?,albumId:String?=null,date:String?=null,duration:Long?=null,
        isrc:String?=null,position:Int?=null)=CatalogSearchItem(
        CatalogNativeIdentity(provider(anchor.seed.catalog),kind,id,if(anchor.seed.catalog==AriaReferenceCatalog.SPOTIFY)null else "br"),
        title,credit,artworkUrl=art,sourcePosition=position,artistNativeId=artistId,albumNativeId=albumId,
        releaseDate=date,durationMs=duration,recordingIsrc=isrc)
    private suspend fun appleEdition(anchor:Anchor,ref:EditionRef):EditionRead{
        val id=anchor.seed.nativeId;val title=anchor.title
        val result=bounded(anchor.seed.catalog,"album",ref.id){apple.album(ref.id,"br")}
        val response=appleValue(result)?:return EditionRead(failure=Failure.UNAVAILABLE)
        val album=response.identity
        if(album.id!=ref.id||album.storefront!="br"||(ref.title.isNotBlank()&&directReferenceEditionTitle(album.title)!=directReferenceEditionTitle(ref.title)))
            return EditionRead(failure=Failure.UNAVAILABLE)
        val credits=response.artists.filter{it.kind==AppleMusicWebKind.ARTIST}.map{it.id}.toSet()
        val official=(result as? ProviderCallResult.Success)?.value?.outcome is AppleMusicWebOutcome.Complete&&
            !response.possiblyTruncated&&album.isCompilation!=true&&album.trackCount==response.tracks.size&&
            response.tracks.isNotEmpty()&&response.tracks.all{it.kind==AppleMusicWebKind.SONG}
        val physical=referencePhysicalPositions(response.tracks.map{it.discNumber to it.trackNumber},official)
        val tracks=response.tracks.mapIndexed{index,t->
            val contextual=t.artistId==null&&credits==setOf(id)&&ariaSearchFold(t.artistName.orEmpty())==ariaSearchFold(title)
            val ids=t.artistId?.let{setOf(it)}?:if(contextual)setOf(id)else emptySet()
            val position=physical?.get(index)?:if((t.discNumber?:1)==1)t.trackNumber?:-1 else -1
            DirectReferenceTrack(t.id,t.title,t.durationMillis?:-1,position,ids,contextual,t.kind==AppleMusicWebKind.SONG,recordingIsrc=t.isrc)
        }
        val year=album.releaseDate?.take(4)?.toIntOrNull()
        val exactContext=album.kind==AppleMusicWebKind.ALBUM&&album.isCompilation!=true&&id in credits&&year!=null
        val display=if(!exactContext)emptyList() else listOf(nativeRow(anchor,CatalogSearchKind.ALBUM,album.id,album.title,
            album.artistName?:title.takeIf{credits==setOf(id)},appleMusicWebArtworkUrl(album.artworkUrl,160),id.takeIf{credits==setOf(id)},date=album.releaseDate))+
            response.tracks.zip(tracks).filter{(_,proof)->proof.explicitAudio&&id in proof.artistNativeIds}.map{(t,proof)->
                nativeRow(anchor,CatalogSearchKind.TRACK,t.id,t.title,t.artistName?:title.takeIf{proof.artistNativeIds==setOf(id)},
                    appleMusicWebArtworkUrl(t.artworkUrl,160)?:appleMusicWebArtworkUrl(album.artworkUrl,160),id.takeIf{proof.artistNativeIds==setOf(id)},album.id,album.releaseDate,t.durationMillis,t.isrc,proof.position)
            }
        return EditionRead(DirectReferenceEdition(anchor.seed.catalog,album.id,id,album.title,year,
            official&&physical!=null,credits,tracks,exactContext),
            explicitAudioRows=response.tracks.count{it.kind==AppleMusicWebKind.SONG},durationRows=response.tracks.count{it.durationMillis!=null},exactCredit=id in credits,rows=display)
    }
    private suspend fun ytEdition(anchor:Anchor,ref:EditionRef):EditionRead{
        val result=bounded(anchor.seed.catalog,"album",ref.id){youtube.album(ref.id)}
        val response=ytValue(result)?:run{
            val cause=(result as? ProviderCallResult.Failed)?.cause
            val reason=when{
                cause is YouTubeMusicProtocolException&&cause.message=="Missing YouTube Music collection title"->Failure.MISSING_HEADER
                cause is YouTubeMusicProtocolException&&cause.message?.contains("tracklist")==true->Failure.MISSING_TRACKLIST
                else->Failure.UNAVAILABLE
            }
            return EditionRead(failure=reason)
        }
        val id=anchor.seed.nativeId
        if(response.id!=ref.id||response.market!="br"||(ref.title.isNotBlank()&&directReferenceEditionTitle(response.title)!=directReferenceEditionTitle(ref.title)))
            return EditionRead(failure=Failure.UNAVAILABLE)
        val credits=response.artists.mapNotNull{it.browseId}.toSet()
        val supported=setOf(YouTubeMusicReleaseType.ALBUM,YouTubeMusicReleaseType.EP,YouTubeMusicReleaseType.SINGLE)
        // Album headers can omit the format/year that the same official
        // artist's exact album-ID row stated. Reuse that explicit fact only
        // for this exact ID/title; contradictory positive facts never merge.
        val detailType=response.releaseType
        val refType=ref.youtubeType?.takeUnless{it==YouTubeMusicReleaseType.UNKNOWN}
        val effectiveType=if(detailType==YouTubeMusicReleaseType.UNKNOWN)refType else detailType
        val yearConflict=response.releaseYear!=null&&ref.year!=null&&response.releaseYear!=ref.year
        val typeConflict=detailType!=YouTubeMusicReleaseType.UNKNOWN&&refType!=null&&detailType!=refType
        val year=response.releaseYear?:ref.year
        val reasons=linkedSetOf<String>()
        if((result as? ProviderCallResult.Success)?.value?.outcome !is YouTubeMusicOutcome.Complete)reasons+="partial"
        if(response.kind!=YouTubeMusicKind.ALBUM)reasons+="kind"
        if(effectiveType==null||effectiveType !in supported)reasons+="format"
        if(typeConflict)reasons+="format_conflict"
        if(yearConflict)reasons+="year_conflict"
        if(response.continuation!=null)reasons+="continuation"
        if(response.filteredVideoCount!=0)reasons+="video"
        if(response.rawPositionCount!=response.tracks.size)reasons+="row_count"
        if(response.tracks.isEmpty())reasons+="empty"
        if(response.tracks.any{it.kind!=YouTubeMusicKind.SONG||!YouTubeMusicVideoFilter.isAllowedAudioTrack(it.musicVideoType)})reasons+="audio"
        val official=reasons.isEmpty()
        if(year==null)reasons+="year_missing"
        if(id !in credits)reasons+="album_credit"
        val exactContext=response.kind==YouTubeMusicKind.ALBUM&&effectiveType!=null&&effectiveType in supported&&
            !typeConflict&&!yearConflict&&year!=null&&id in credits
        val tracks=response.tracks.map{t->
            val explicit=t.artists.mapNotNull{it.browseId}.toSet()
            // In an exact sole-artist album the collection relationship can
            // provide CONTEXTUAL credit when a row omits the artist. Never
            // treat that as an explicit native track credit, or override a
            // contrary artist/album. A second catalog must have direct credit.
            val noForeignSubtitle=t.subtitle.orEmpty().split('•').map{it.trim()}
                .filter{it.isNotBlank()&&!it.matches(Regex("""\d+:\d{2}(?::\d{2})?"""))}
                .all{ariaSearchFold(it)==ariaSearchFold(anchor.title)}
            val contextual=explicit.isEmpty()&&exactContext&&credits==setOf(id)&&t.album?.browseId==response.id&&
                t.artists.all{ariaSearchFold(it.name)==ariaSearchFold(anchor.title)}&&noForeignSubtitle
            val ids=if(contextual)setOf(id)else explicit
            DirectReferenceTrack(t.id,t.title,t.durationMs?:-1,t.sourcePosition?:-1,ids,contextual,
                t.kind==YouTubeMusicKind.SONG&&YouTubeMusicVideoFilter.isAllowedAudioTrack(t.musicVideoType))
        }
        if(tracks.any{id !in it.artistNativeIds})reasons+="track_credit"
        if(tracks.any{it.durationMs<=0})reasons+="duration"
        if(tracks.map{it.position}!=(1..tracks.size).toList())reasons+="position"
        val display=if(!exactContext)emptyList() else listOf(nativeRow(anchor,CatalogSearchKind.ALBUM,response.id,response.title,
            response.artists.joinToString(", "){it.name},response.artworkUrl,id.takeIf{credits==setOf(id)},date=year?.toString()))+
            response.tracks.zip(tracks).filter{(_,proof)->proof.explicitAudio&&id in proof.artistNativeIds}.map{(t,proof)->
                nativeRow(anchor,CatalogSearchKind.TRACK,t.id,t.title,t.artists.joinToString(", "){it.name}.takeIf{it.isNotBlank()}
                    ?:anchor.title.takeIf{proof.artistNativeIds==setOf(id)},t.artworkUrl?:response.artworkUrl,
                    id.takeIf{proof.artistNativeIds==setOf(id)},response.id,year?.toString(),t.durationMs,position=proof.position)
            }
        return EditionRead(DirectReferenceEdition(anchor.seed.catalog,response.id,id,response.title,year,official,credits,tracks,exactContext),
            explicitAudioRows=response.tracks.count{YouTubeMusicVideoFilter.isAllowedAudioTrack(it.musicVideoType)},
            durationRows=response.tracks.count{it.durationMs!=null},exactCredit=id in credits,reasons=reasons,rows=display)
    }
    private suspend fun spotifyEdition(anchor:Anchor,ref:EditionRef):EditionRead{
        val key=runCatching{Key(Kind.ALBUM,ref.id)}.getOrNull()?:return EditionRead(failure=Failure.UNAVAILABLE)
        val first=(bounded(anchor.seed.catalog,"album",ref.id){spotify.load(Query(Operation.ALBUM,ref.id,limit=50))} as? Outcome.Ready)?.page?:return EditionRead(failure=Failure.UNAVAILABLE)
        val album=first.subject?.takeIf{it.key==key}?:return EditionRead(failure=Failure.UNAVAILABLE)
        if(ref.title.isNotBlank()&&directReferenceEditionTitle(album.title)!=directReferenceEditionTitle(ref.title))return EditionRead(failure=Failure.UNAVAILABLE)
        val credits=first.groups[Section.ARTISTS].orEmpty().filter{it.key.kind==Kind.ARTIST}.map{it.key.id}.toSet()
        // Positive complete-edition proof only; at most 100 tracks and
        // two exact source pages, no inference from truncated membership.
        val total=first.total
        var full=first
        val next=first.next
        if(!first.partial&&next!=null&&total!=null&&total<=100&&anchor.current()){
            val second=(bounded(anchor.seed.catalog,"album_page2",ref.id){spotify.load(next)} as? Outcome.Ready)?.page
            if(second!=null&&!second.partial)full=runCatching{first.append(next,second)}.getOrDefault(first)
        }
        val members=full.groups[Section.MEMBERS].orEmpty()
        val detailYear=album.date?.take(4)?.toIntOrNull()
        val yearConflict=detailYear!=null&&ref.year!=null&&detailYear!=ref.year
        val complete=!first.partial&&!full.partial&&full.next==null&&total==members.size&&full.raw==members.size&&
            members.isNotEmpty()&&members.size<=100&&!yearConflict&&album.albumType?.uppercase()?.let{type->type in setOf("ALBUM","SINGLE","EP")}==true
        val id=anchor.seed.nativeId
        val year=detailYear?:ref.year
        val exactContext=album.key==key&&id in credits&&year!=null&&!yearConflict&&
            album.albumType?.uppercase()?.let{type->type in setOf("ALBUM","SINGLE","EP")}==true
        val tracks=members.map{t->
            val contextual=t.artistNativeId==null&&exactContext&&credits==setOf(id)&&
                (t.albumNativeId==null||t.albumNativeId==ref.id)&&
                (t.credit.isNullOrBlank()||ariaSearchFold(t.credit)==ariaSearchFold(anchor.title))
            val ids=t.artistNativeId?.let{setOf(it)}?:if(contextual)setOf(id)else emptySet()
            DirectReferenceTrack(t.key.id,t.title,t.durationMs?:-1,t.position?:-1,ids,contextual,t.key.kind==Kind.TRACK,recordingIsrc=t.recordingIsrc)
        }
        val display=if(!exactContext)emptyList() else listOf(nativeRow(anchor,CatalogSearchKind.ALBUM,album.key.id,album.title,
            album.credit?:anchor.title.takeIf{credits==setOf(id)},album.image,id.takeIf{credits==setOf(id)},date=album.date))+
            members.zip(tracks).filter{(_,proof)->proof.explicitAudio&&id in proof.artistNativeIds}.map{(t,proof)->
                nativeRow(anchor,CatalogSearchKind.TRACK,t.key.id,t.title,t.credit?:anchor.title.takeIf{proof.artistNativeIds==setOf(id)},
                    t.image?:album.image,id.takeIf{proof.artistNativeIds==setOf(id)},album.key.id,album.date,t.durationMs,t.recordingIsrc,proof.position)
            }
        return EditionRead(DirectReferenceEdition(anchor.seed.catalog,album.key.id,id,album.title,year,
            complete&&members.all{it.key.kind==Kind.TRACK},credits,tracks,exactContext),explicitAudioRows=members.size,
            durationRows=members.count{it.durationMs!=null},exactCredit=id in credits,rows=display)
    }
    internal data class Resolution(val pairs:List<DirectReferenceArtistPair>,val anchors:List<Anchor>,
        private val rows:List<Pair<Anchor,CatalogSearchItem>> = emptyList(),
        internal val evidence:List<DirectReferenceArtist> = emptyList()){
        fun currentObserved()=rows.filter{it.first.current()}
        fun currentRows()=currentObserved().map{it.second}.distinctBy{it.identity}
        fun currentPairs():List<DirectReferenceArtistPair>{
            val active=anchors.filter{it.current()}.map{it.seed.catalog to it.seed.nativeId}.toSet()
            return pairs.filter{(it.left.catalog to it.left.nativeId) in active&&(it.right.catalog to it.right.nativeId) in active}
        }
    }
    /** A current independently confirmed artist supplies the exact source
     * credit anchor. An album title observed from a real owning-track
     * relationship can request a counterpart, but only its exact native
     * album detail and credit enter the proof. */
    suspend fun extendTargetAlbums(before:Resolution,candidates:List<CatalogSearchItem>):Resolution{
        val graph=buildVerifiedReferenceGraph(before.currentPairs())
        val prior=before.evidence.associateBy{it.catalog to it.nativeId}
        val anchors=before.anchors.filter{a->a.current()&&
            graph.find(ReferenceNativeKey(com.music.aria.ui.AriaSearchType.ARTIST,a.seed.catalog,a.seed.nativeId))!=null}
        val additions=coroutineScope{anchors.groupBy{it.seed.catalog}.values.map{source->async{
            source.mapNotNull{anchor->
                val old=prior[anchor.seed.catalog to anchor.seed.nativeId]?:return@mapNotNull null
                val known=old.editions.map{it.nativeId}.toSet()
                val rows=candidates.filter{row->
                    val key=referenceSearchKey(row)
                    key?.type==com.music.aria.ui.AriaSearchType.ALBUM&&key.catalog==anchor.seed.catalog&&
                        key.id !in known&&(row.artistNativeId==null||row.artistNativeId==anchor.seed.nativeId)
                }.distinctBy{it.identity}.take(2)
                val reads=rows.map{candidateEdition(anchor,it,verifiedAlbumHint=true)}
                val confirmed=reads.mapNotNull{it.edition}
                if(!anchor.current()||confirmed.isEmpty())null else
                    old.copy(editions=(old.editions+confirmed).distinctBy{it.nativeId}) to reads.flatMap{it.rows}.map{anchor to it}
            }
        }}.awaitAll().flatten()}
        if(additions.isEmpty())return before
        val replaced=additions.associateBy{it.first.catalog to it.first.nativeId}
        val evidence=before.evidence.map{e->replaced[e.catalog to e.nativeId]?.first?:e}
        return Resolution(matchDirectReferenceArtists(evidence),before.anchors,before.currentObserved()+additions.flatMap{it.second},evidence)
    }
    /** Only committed, bounded candidate seeds enter this work. Read at most
     * two plausible artist-name groups, three native candidates per catalog
     * and eight common edition names; never fetch a whole artist catalog. */
    suspend fun resolve(seeds:List<Seed>,query:String,preferred:Set<Pair<AriaReferenceCatalog,String>> = emptySet(),
        candidateRows:List<CatalogSearchItem> = emptyList(),
        compoundHints:List<ReferenceCompoundHint> = emptyList(),
        stopAfter:((Resolution)->Boolean)?=null,onPartial:((Resolution)->Unit)?=null):Resolution{
        val groups=seeds.filter{it.title.isNotBlank()&&it.nativeId.isNotBlank()&&isCurrent(it.catalog)}
            .distinct().groupBy{directReferenceArtistTitle(it.title)}.values
            .filter{rows->rows.map{it.catalog}.distinct().size>=2}
            .sortedWith(compareByDescending<List<Seed>>{rows->directReferenceArtistTitle(rows.first().title)==directReferenceArtistTitle(query)||
                    compoundHints.any{directReferenceArtistTitle(it.artist)==directReferenceArtistTitle(rows.first().title)}}
                .thenByDescending{it.map{seed->seed.catalog}.distinct().size}).take(2)
        val allAnchors=mutableListOf<Anchor>();val evidence=mutableListOf<DirectReferenceArtist>()
        val display=mutableListOf<Pair<Anchor,CatalogSearchItem>>()
        for(group in groups){
            // Different providers can progress independently. Keep each
            // provider sequential under its existing transport policy.
            val anchors=coroutineScope{group.groupBy{it.catalog}.values.map{source->async{
                source.distinctBy{it.nativeId}.take(3).mapNotNull{artist(it)}
            }}.awaitAll().flatten()}
            allAnchors+=anchors
            val preferredTitles=(anchors.flatMap{a->a.refs.filter{(a.seed.catalog to it.id) in preferred}.map{directReferenceEditionTitle(it.title)}}+
                candidateRows.mapNotNull{row->val key=referenceSearchKey(row)
                    if(key?.type==com.music.aria.ui.AriaSearchType.ALBUM&&(key.catalog to key.id) in preferred)
                        directReferenceEditionTitle(row.title) else null}).toSet()
            val workKeys=compoundHints.map{ariaSearchFold(it.work)}.toSet()
            val shared=anchors.flatMap{a->a.refs.map{directReferenceEditionTitle(it.title) to a.seed.catalog}}
                .groupBy({it.first},{it.second}).filterValues{it.distinct().size>=2}.keys.filter{it.isNotBlank()}
                .sortedByDescending{it in preferredTitles||it==ariaSearchFold(query)||it in workKeys||
                    workKeys.any{work->work.isNotBlank()&&" $it ".contains(" $work ")}}.take(8).toSet()
            val literalArtist=directReferenceArtistTitle(group.first().title)==directReferenceArtistTitle(query)&&
                compoundHints.isEmpty()&&uniqueArtistSeeds(group)
            val aligned=if(literalArtist)alignedArtistReads(anchors,preferredTitles,preferred) else emptyMap()
            fun sharedRefs(anchor:Anchor)=aligned[anchor.seed]?:anchor.refs.filter{directReferenceEditionTitle(it.title) in shared}
                .sortedByDescending{(anchor.seed.catalog to it.id) in preferred||workKeys.any{work->
                    work.isNotBlank()&&" ${directReferenceEditionTitle(it.title)} ".contains(" $work ")}}.take(8)
            // Publish a first verified artist batch only when the literal
            // intent has no competing native artist IDs in any source.
            // Every early row already passes the same independent full
            // proof; the complete round can add or revoke it. Reuse reads
            // in this round instead of fetching the initial editions twice.
            val early=mutableMapOf<Seed,MutableMap<EditionRef,EditionRead>>()
            if(onPartial!=null && preferred.isEmpty() && literalArtist &&
                anchors.map{it.seed.catalog}.distinct().size>=2){
                val refs=anchors.associate{it.seed to sharedRefs(it)}
                val canDefer=stopAfter!=null && evidence.isEmpty() &&
                    anchors.size==group.distinctBy{it.catalog}.size &&
                    candidateRows.none{it.identity.kind!=CatalogSearchKind.ARTIST &&
                        ariaSearchFold(it.title)==ariaSearchFold(query)}
                // Publish corroborated work after two reads even when a full
                // pass is required. The second batch reuses the first reads.
                for(limit in listOf(2,4)){
                    val batches=coroutineScope{anchors.map{anchor->async{
                        val prior=early[anchor.seed].orEmpty()
                        anchor.seed to refs.getValue(anchor.seed).take(limit)
                            .filterNot{it in prior}.associateWith{edition(anchor,it)}
                    }}.awaitAll()}
                    if(batches.all{it.second.isEmpty()})break
                    for((seed,batch) in batches)early.getOrPut(seed){linkedMapOf()}.putAll(batch)
                    val active=anchors.filter{it.current()}
                    val facts=active.map{a->DirectReferenceArtist(a.seed.catalog,a.seed.nativeId,a.title,
                        early[a.seed].orEmpty().values.mapNotNull{it.edition})}
                    val pairs=matchDirectReferenceArtists(facts)
                    if(pairs.isEmpty())continue
                    val rows=active.flatMap{a->(listOfNotNull(a.artistRow)+early[a.seed].orEmpty().values.flatMap{it.rows}).map{a to it}}
                    val batch=Resolution(pairs,active,rows,facts)
                    onPartial(batch)
                    if(canDefer && active.size==anchors.size && refs.values.any{it.size>limit} &&
                        stopAfter?.invoke(batch)==true)return batch
                }
            }
            var observed=coroutineScope{anchors.groupBy{it.seed.catalog}.values.map{source->async{
                source.mapNotNull{anchor->
                    val reads=sharedRefs(anchor).map{ref->early[anchor.seed]?.get(ref)?:edition(anchor,ref)}.toMutableList()
                    val editions=reads.mapNotNull{it.edition}.toMutableList()
                    // A requested exact track/album can be absent from the
                    // artist's first discography shelf. Its native owning
                    // album is a targeted extra read, not proof by title.
                    val targeted=candidateRows.filter{row->
                        val key=referenceSearchKey(row)
                        val id=if(key?.type==com.music.aria.ui.AriaSearchType.ALBUM)key.id else row.albumNativeId
                        key?.catalog==anchor.seed.catalog&&id!=null&&
                            ((anchor.seed.catalog to id) in preferred||key.type==com.music.aria.ui.AriaSearchType.ALBUM&&directReferenceEditionTitle(row.title) in preferredTitles)&&
                            editions.none{it.nativeId==id}&&
                            (row.artistNativeId==anchor.seed.nativeId||anchor.refs.any{it.id==id}||
                                row.artistNativeId==null&&ariaSearchFold(row.subtitle.orEmpty())==ariaSearchFold(anchor.title))
                    }.distinctBy{row->row.albumNativeId?:row.identity.nativeId}.take(if(literalArtist&&preferredTitles.isNotEmpty())4 else 2)
                    for(row in targeted){
                        val read=candidateEdition(anchor,row);val ed=read.edition
                        if(ed!=null&&editions.none{old->old.nativeId==ed.nativeId}){editions+=ed;reads+=read}
                    }
                    val workHints=compoundHints.filter{ariaSearchFold(it.artist)==ariaSearchFold(anchor.title)}
                        .map{ariaSearchFold(it.work)}.toSet()
                    if(workHints.isNotEmpty()){
                        val songs=(candidateRows+anchor.topSongs).filter{row->
                            val key=referenceSearchKey(row)
                            key?.catalog==anchor.seed.catalog&&key.type==com.music.aria.ui.AriaSearchType.TRACK&&
                                (ariaSearchFold(row.title) in workHints||
                                    ariaSearchFold(row.title.replace(Regex("""\s*\([^()]{1,80}\)\s*$"""),"")) in workHints)&&
                                (row.artistNativeId?.let{it==anchor.seed.nativeId}?: (ariaSearchFold(row.subtitle.orEmpty())==ariaSearchFold(anchor.title)))
                        }.distinctBy{it.identity}.sortedByDescending{ariaSearchFold(it.title) in workHints}.take(2)
                        for(row in songs)for(read in targetedSongEditions(anchor,row)){
                            val ed=read.edition?:continue
                            if(editions.none{it.nativeId==ed.nativeId}){editions+=ed;reads+=read}
                        }
                    }
                    if(anchor.current())DirectReferenceArtist(anchor.seed.catalog,anchor.seed.nativeId,anchor.title,editions) to
                        (listOfNotNull(anchor.artistRow)+reads.flatMap{it.rows}).map{anchor to it}else null
                }
            }}.awaitAll().flatten()}
            // Exact edition layouts can differ by storefront and reissue.
            // Only when the current candidate group is still unproven,
            // read a bounded set of actual source-owned album-work
            // contexts; these extra contexts do not themselves merge works.
            if(matchDirectReferenceArtists(observed.map{it.first}).isEmpty()){
                val byKey=observed.associateBy{it.first.catalog to it.first.nativeId}
                val contextNames=anchors.flatMap{a->a.refs.map{referenceArtistAlbumContextTitle(it.title) to a.seed.catalog}}
                    .groupBy({it.first},{it.second}).filter{(name,sources)->name.isNotBlank()&&sources.distinct().size>=2}
                    .entries.sortedWith(compareByDescending<Map.Entry<String,List<AriaReferenceCatalog>>>{
                        AriaReferenceCatalog.AMS in it.value&&AriaReferenceCatalog.SPOTIFY in it.value
                    }.thenByDescending{it.value.distinct().size}).map{it.key}.take(8).toSet()
                observed=coroutineScope{anchors.groupBy{it.seed.catalog}.values.map{source->async{
                    source.mapNotNull{anchor->
                        val prior=byKey[anchor.seed.catalog to anchor.seed.nativeId]?:return@mapNotNull null
                        val known=prior.first.editions.map{it.nativeId}.toSet()
                        val refs=anchor.refs.filter{it.id !in known&&referenceArtistAlbumContextTitle(it.title) in contextNames}
                            .distinctBy{referenceArtistAlbumContextTitle(it.title)}.take(4)
                        val reads=refs.map{edition(anchor,it)}
                        if(!anchor.current())return@mapNotNull null
                        prior.first.copy(editions=(prior.first.editions+reads.mapNotNull{it.edition}).distinctBy{it.nativeId}) to
                            (prior.second+reads.flatMap{it.rows}.map{anchor to it})
                    }
                }}.awaitAll().flatten()}
            }
            val groupEvidence=observed.map{it.first}
            evidence+=groupEvidence;display+=observed.flatMap{it.second}
            // Do not prove an unrelated second artist merely because both
            // native searches returned it. An unambiguous literal artist
            // or compound artist intent with an established identity is
            // sufficient. Keep exact work-title alternatives and all
            // same-name native candidates within the selected group.
            val groupKey=directReferenceArtistTitle(group.first().title)
            val confirmed=matchDirectReferenceArtists(groupEvidence).isNotEmpty()
            val literal=groupKey==directReferenceArtistTitle(query)
            val literalWorkAlternative=candidateRows.any{row->
                row.identity.kind!=CatalogSearchKind.ARTIST&&ariaSearchFold(row.title)==ariaSearchFold(query)&&
                    directReferenceArtistTitle(row.subtitle.orEmpty())!=groupKey
            }
            val compoundKeys=compoundHints.map{directReferenceArtistTitle(it.artist)}.distinct()
            if(confirmed&&(literal&&!literalWorkAlternative||compoundKeys.size==1&&compoundKeys.single()==groupKey))break
        }
        return Resolution(matchDirectReferenceArtists(evidence),allAnchors,display,evidence)
    }
}

internal fun uniqueArtistSeeds(group:List<AriaDirectReferenceReader.Seed>):Boolean =
    group.groupBy{it.catalog}.let{sources->sources.size>=2&&sources.values.all{rows->rows.map{it.nativeId}.distinct().size==1}}

// Coordinate the limited read budget across opposite shelf orders. A year
// only ranks a request. Admission still requires full native evidence.
internal fun alignedArtistReads(
    anchors:List<AriaDirectReferenceReader.Anchor>,
    titles:Set<String>,
    preferred:Set<Pair<AriaReferenceCatalog,String>>,
):Map<AriaDirectReferenceReader.Seed,List<AriaDirectReferenceReader.EditionRef>> {
    val byTitle=anchors.flatMap{a->a.refs.map{a.seed.catalog to it}}
        .groupBy{directReferenceEditionTitle(it.second.title)}
        .filter{(name,refs)->name.isNotBlank()&&refs.map{it.first}.distinct().size>=2}
    val years=byTitle.mapValues{(_,refs)->refs.filter{it.second.year!=null}
        .groupBy{it.second.year}.filterValues{same->same.map{it.first}.distinct().size>=2}.keys}
    val order=byTitle.keys.sortedWith(compareByDescending<String>{it in titles}
        .thenByDescending{years[it].orEmpty().isNotEmpty()}
        .thenByDescending{byTitle.getValue(it).map{r->r.first}.distinct().size})
    return anchors.associate{a->
        val refs=a.refs.distinctBy{it.id}.groupBy{directReferenceEditionTitle(it.title)}
        val ranked=order.map{name->refs[name].orEmpty().sortedWith(
            compareByDescending<AriaDirectReferenceReader.EditionRef>{(a.seed.catalog to it.id) in preferred}
                .thenByDescending{it.year in years[name].orEmpty()})}
        a.seed to (ranked.mapNotNull{it.firstOrNull()}+ranked.flatMap{it.drop(1)}).take(8)
    }
}
