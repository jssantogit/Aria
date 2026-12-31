package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.*
import com.music.aria.ui.*

/** Typed native proof graph. A connected component with more than one
 * ID from the same catalog is a conflict and is never visible. */
internal data class ReferenceNativeKey(val type:AriaSearchType,val catalog:AriaReferenceCatalog,val id:String)
internal data class VerifiedReferenceGroup(
    val type:AriaSearchType,val keys:Set<ReferenceNativeKey>,val artists:Set<String> = emptySet(),
    val titles:Map<ReferenceNativeKey,String> = emptyMap(),val singleOfficial:Boolean=false,
    val isrcKeys:Set<ReferenceNativeKey> = emptySet(),
    val albumAudioKeys:Set<ReferenceNativeKey> = emptySet(),
    val recordingCode:String?=null,val recordingDuration:LongRange?=null,
) {
    val identity:String get()="reference:${type.name}:"+keys.sortedWith(compareBy({it.catalog.ordinal},{it.id}))
        .joinToString("|"){"${it.catalog.name}:${it.id}"}
    val claims:List<AriaReferenceClaim> get()=keys.map{key->
        val proof=if(singleOfficial)AriaIdentityProof.OFFICIAL_SOURCE_EDITION else when(type){
            AriaSearchType.ARTIST->AriaIdentityProof.CONCORDANT_OFFICIAL_DISCOGRAPHY
            AriaSearchType.ALBUM->if(key in albumAudioKeys)AriaIdentityProof.CONCORDANT_OFFICIAL_ALBUM_AUDIO else AriaIdentityProof.CONCORDANT_OFFICIAL_EDITION
            AriaSearchType.TRACK->if(key in isrcKeys)AriaIdentityProof.CONCORDANT_RECORDING_ISRC else AriaIdentityProof.CONCORDANT_OFFICIAL_RECORDING_OCCURRENCE
            else->error("Unsupported reference music identity")
        }
        AriaReferenceClaim(key.catalog,key.id,identity,proof,officialCreditAndEdition=singleOfficial)
    }
}
internal class AriaVerifiedReferenceGraph internal constructor(
    val groups:List<VerifiedReferenceGroup>,
) {
    private val byKey=groups.flatMap{g->g.keys.map{it to g}}.toMap()
    fun find(key:ReferenceNativeKey):VerifiedReferenceGroup?=byKey[key]
}
private data class ReferenceEdge(val x:ReferenceNativeKey,val y:ReferenceNativeKey,val xTitle:String,val yTitle:String,val artist:String?=null,
    val xCode:String?=null,val yCode:String?=null,val albumAudio:Boolean=false,
    val xDuration:Long?=null,val yDuration:Long?=null)
private fun proofTitle(type:AriaSearchType,title:String)=if(type==AriaSearchType.ALBUM)directReferenceEditionTitle(title)else ariaSearchFold(title)
private fun components(edges:List<ReferenceEdge>):List<VerifiedReferenceGroup>{
    val adj=linkedMapOf<ReferenceNativeKey,MutableSet<ReferenceNativeKey>>()
    for(e in edges){
        if(e.x.type!=e.y.type||e.x.catalog==e.y.catalog||e.x.id.isBlank()||e.y.id.isBlank())continue
        adj.getOrPut(e.x){linkedSetOf()}.add(e.y)
        adj.getOrPut(e.y){linkedSetOf()}.add(e.x)
    }
    val seen=mutableSetOf<ReferenceNativeKey>();val out=mutableListOf<VerifiedReferenceGroup>()
    for(start in adj.keys){
        if(start in seen)continue
        val queue=ArrayDeque<ReferenceNativeKey>();val group=linkedSetOf<ReferenceNativeKey>()
        queue.add(start)
        while(queue.isNotEmpty()){
            val k=queue.removeFirst()
            if(!seen.add(k))continue
            group+=k;adj[k].orEmpty().filterNot{it in seen}.forEach{queue.add(it)}
        }
        if(group.size<2||group.map{it.catalog}.distinct().size!=group.size)continue
        val related=edges.filter{it.x in group&&it.y in group}
        val names=related.flatMap{listOf(it.x to it.xTitle,it.y to it.yTitle)}.groupBy({it.first},{it.second})
        if(names.any{(key,titles)->titles.map{proofTitle(key.type,it)}.distinct().size!=1||
            titles.any{proofTitle(key.type,it).isBlank()}})continue
        val codes=related.flatMap{listOfNotNull(directReferenceIsrc(it.xCode),directReferenceIsrc(it.yCode))}.distinct()
        if(codes.size>1)continue // transitive conflicting codes cannot be merged
        val codeKeys=related.filter{directReferenceIsrc(it.xCode)!=null&&directReferenceIsrc(it.xCode)==directReferenceIsrc(it.yCode)}
            .flatMap{listOf(it.x,it.y)}.toSet()
        val audioKeys=related.filter{it.albumAudio}.flatMap{listOf(it.x,it.y)}.toSet()
        val artists=related.mapNotNull{it.artist}.toSet()
        val durations=related.flatMap{listOfNotNull(it.xDuration,it.yDuration)}
        val range=if(start.type==AriaSearchType.TRACK&&durations.size==related.size*2&&
            durations.all{it in 15_000L..7_200_000L}&&durations.maxOrNull()!!-durations.minOrNull()!!<=2_000L)
            durations.minOrNull()!!..durations.maxOrNull()!! else null
        out+=VerifiedReferenceGroup(start.type,group,artists,names.mapValues{it.value.first()},isrcKeys=codeKeys,albumAudioKeys=audioKeys,
            recordingCode=codes.singleOrNull()?.takeIf{codeKeys.map{it.catalog}.distinct().size>=2},recordingDuration=range)
    }
    return out
}
internal fun buildVerifiedReferenceGraph(provenPairs:List<DirectReferenceArtistPair>):AriaVerifiedReferenceGraph{
    // Validate again at the admission boundary; never accept an arbitrary caller-supplied pair.
    val pairs=matchDirectReferenceArtists(provenPairs.flatMap{listOf(it.left,it.right)}).filter{it in provenPairs}
    fun artist(a:DirectReferenceArtist)=ReferenceNativeKey(AriaSearchType.ARTIST,a.catalog,a.nativeId)
    fun album(a:DirectReferenceEdition)=ReferenceNativeKey(AriaSearchType.ALBUM,a.catalog,a.nativeId)
    val artists=components(pairs.map{ReferenceEdge(artist(it.left),artist(it.right),it.left.title,it.right.title)})
    val byArtist=artists.flatMap{g->g.keys.map{it to g}}.toMap()
    val editionEdges=mutableListOf<ReferenceEdge>()
    val trackEdges=mutableListOf<ReferenceEdge>()
    for(pair in pairs){
        val group=byArtist[artist(pair.left)]?:continue
        if(byArtist[artist(pair.right)]!=group)continue
        for(edition in pair.editions+pair.audioAlbumPairs){
            if(edition.left.artistNativeId!=pair.left.nativeId||edition.right.artistNativeId!=pair.right.nativeId)continue
            if(edition.left.catalog!=pair.left.catalog||edition.right.catalog!=pair.right.catalog)continue
            editionEdges+=ReferenceEdge(album(edition.left),album(edition.right),edition.left.title,edition.right.title,group.identity,
                albumAudio=edition in pair.audioAlbumPairs)
        }
    }
    val editions=components(editionEdges)
    val byAlbum=editions.flatMap{g->g.keys.map{it to g}}.toMap()
    for(pair in pairs){
        val group=byArtist[artist(pair.left)]?:continue
        if(byArtist[artist(pair.right)]!=group)continue
        // Partial source pages are never album confirmations; each
        // positively matched exact audio occurrence has its own proof.
        for(partial in pair.partialAnchors+pair.layoutOccurrences){
            for(match in partial.tracks){
                val a=match.left;val b=match.right
                trackEdges+=ReferenceEdge(ReferenceNativeKey(AriaSearchType.TRACK,partial.left.catalog,a.nativeId),
                    ReferenceNativeKey(AriaSearchType.TRACK,partial.right.catalog,b.nativeId),a.title,b.title,group.identity,a.recordingIsrc,b.recordingIsrc,
                    xDuration=a.durationMs,yDuration=b.durationMs)
            }
        }
        for(match in pair.codeRecordings){
            val a=match.left;val b=match.right
            trackEdges+=ReferenceEdge(ReferenceNativeKey(AriaSearchType.TRACK,pair.left.catalog,a.nativeId),
                ReferenceNativeKey(AriaSearchType.TRACK,pair.right.catalog,b.nativeId),a.title,b.title,group.identity,a.recordingIsrc,b.recordingIsrc,
                    xDuration=a.durationMs,yDuration=b.durationMs)
        }
        for(edition in pair.editions){
            val editionGroup=byAlbum[album(edition.left)]?:continue
            if(byAlbum[album(edition.right)]!=editionGroup||group.identity !in editionGroup.artists)continue
            for((a,b) in edition.left.tracks.zip(edition.right.tracks)){
                if(a.position!=b.position)continue
                trackEdges+=ReferenceEdge(ReferenceNativeKey(AriaSearchType.TRACK,edition.left.catalog,a.nativeId),
                    ReferenceNativeKey(AriaSearchType.TRACK,edition.right.catalog,b.nativeId),a.title,b.title,group.identity,a.recordingIsrc,b.recordingIsrc,
                    xDuration=a.durationMs,yDuration=b.durationMs)
            }
        }
    }
    val tracks=components(trackEdges)
    if(tracks.any{it.recordingCode!=null})AriaPopularityMemo.links(tracks)
    return AriaVerifiedReferenceGraph(artists+editions+tracks)
}

internal fun referenceSearchKey(item:CatalogSearchItem):ReferenceNativeKey?{
    val catalog=when(item.identity.provider){
        BuiltInProviderKeys.APPLE_MUSIC_WEB->AriaReferenceCatalog.AMS
        BuiltInProviderKeys.SPOTIFY->AriaReferenceCatalog.SPOTIFY
        BuiltInProviderKeys.YOUTUBE_MUSIC->AriaReferenceCatalog.YOUTUBE_MUSIC
        else->return null
    }
    val kind=when(item.identity.kind){
        CatalogSearchKind.ARTIST->AriaSearchType.ARTIST
        CatalogSearchKind.ALBUM->AriaSearchType.ALBUM
        CatalogSearchKind.TRACK->AriaSearchType.TRACK
    }
    return ReferenceNativeKey(kind,catalog,item.identity.nativeId)
}
internal data class VerifiedReferenceSearchRow(
    val row:CatalogSearchItem,val proof:VerifiedReferenceGroup,
)
/** Strict public projection. Native rows only, no invented media or
 * fallback to unverified source results. Exact group claims guide ranking. */
internal fun verifiedReferenceSearchRows(
    query:String,rows:List<CatalogSearchItem>,graph:AriaVerifiedReferenceGraph,topResults:Boolean=true,
    committedPrefix:List<String> = emptyList(),
    allowAlternateArtwork:(CatalogSearchItem)->Boolean={false},
):List<VerifiedReferenceSearchRow>{
    val admitted=rows.mapIndexedNotNull{index,row->
        val key=referenceSearchKey(row)?:return@mapIndexedNotNull null
        val proof=graph.find(key)?:return@mapIndexedNotNull null
        if(proofTitle(key.type,proof.titles[key].orEmpty())!=proofTitle(key.type,row.title))return@mapIndexedNotNull null
        if(key.type!=AriaSearchType.ARTIST&&row.artistNativeId!=null){
            val credited=graph.find(ReferenceNativeKey(AriaSearchType.ARTIST,key.catalog,row.artistNativeId))
            if(credited==null||credited.identity !in proof.artists)return@mapIndexedNotNull null
        }
        val item=AriaSearchCandidate(key="${key.catalog.name}:${key.type.name}:${key.id}",type=key.type,
            title=row.title,credit=row.subtitle.orEmpty(),canonicalIdentity=proof.identity,
            artistIdentities=proof.artists,official=true,verifiedArtist=key.type==AriaSearchType.ARTIST,
            sourceRank=index,precisionAnchor=key.type==AriaSearchType.ARTIST,catalogClaims=proof.claims)
        item to VerifiedReferenceSearchRow(row,proof)
    }
    // João's priority is AMS for already-confirmed conflicting discography
    // metadata, not permission to validate an uncertain identity. Choose
    // its exact admitted native row when available; other catalogs keep
    // confirmed independent works not represented in AMS.
    val representatives=admitted.groupBy{it.second.proof.identity}.values.map{rowsForIdentity->
        val chosen=rowsForIdentity.firstOrNull{it.second.row.identity.provider==BuiltInProviderKeys.APPLE_MUSIC_WEB}
            ?:rowsForIdentity.minBy{it.first.sourceRank}
        val primary=chosen.second
        // Reuse only an admitted row in the same proof group, never a
        // similar name/image search. Alternate imagery needs its own lease.
        val admittedArt=rowsForIdentity.map{it.second.row}.filter{
            it.identity==primary.row.identity || allowAlternateArtwork(it)
        }
        val sources=admittedArt.mapNotNull{row->
            // A restored proof can predate template expansion in the adapter.
            val image=if(row.identity.provider==BuiltInProviderKeys.APPLE_MUSIC_WEB &&
                row.artworkUrl?.contains('{')==true)
                com.music.aria.data.catalog.provider.applemusicweb.appleMusicWebArtworkUrl(row.artworkUrl,160)
                else row.artworkUrl
            image?.takeIf{it.startsWith("https://")}?.let{SearchArtworkSource(row.identity.provider,it)}
        }.distinctBy{it.provider}.toMutableList()
        val album=admittedArt.filter{it.identity.provider==BuiltInProviderKeys.APPLE_MUSIC_WEB &&
            it.identity.storefront=="br"}.mapNotNull{row->when(row.identity.kind){
                CatalogSearchKind.ALBUM -> row.identity.nativeId
                CatalogSearchKind.TRACK -> row.albumNativeId
                else -> null
            }?.toLongOrNull()?.takeIf{it>0}
        }.distinct().singleOrNull()
        if(album!=null)sources+=SearchArtworkSource(BuiltInProviderKeys.ITUNES,appleAlbumId=album)
        val art=sources.firstOrNull{it.provider==primary.row.identity.provider}?.url ?: sources.firstOrNull()?.url
        val representative=primary.copy(row=primary.row.copy(artworkUrl=art,artworkSources=sources))
        chosen.first.copy(sourceRank=rowsForIdentity.minOf{it.first.sourceRank}) to representative
    }
    // Seeing the literal artist name independently can restrict search
    // relevance, never grant identity. If its proof is absent, a confirmed
    // tribute/lookalike must not become the substitute artist.
    val artistIntent=directReferenceArtistTitle(query)
    val literal=artistIntent.isNotBlank()&&rows.filter{it.identity.kind==CatalogSearchKind.ARTIST&&
        directReferenceArtistTitle(it.title)==artistIntent}.mapNotNull(::referenceSearchKey).map{it.catalog}.distinct().size>=2
    val hasLiteral=representatives.any{it.first.type==AriaSearchType.ARTIST&&directReferenceArtistTitle(it.first.title)==artistIntent}
    val relevant=if(literal&&!hasLiteral)representatives.filter{it.first.type!=AriaSearchType.ARTIST&&
        ariaSearchFold(it.first.title)==ariaSearchFold(query)}else representatives
    val byKey=relevant.associate{it.first.key to it.second}
    val ranking=rankAriaSearch(query,relevant.map{it.first},topResults=topResults,
        committedPrefix=committedPrefix,requireCatalogConsensus=true)
    return collapseVerifiedRecordingOccurrences(ranking.ranked.mapNotNull{byKey[it.item.key]})
}

/** The same recording may occur in several independently verified albums.
 * Collapse only its search presentation, not the edition/track graph:
 * proof-derived equal ISRC in >=2 reference catalogs PER occurrence,
 * same title/version, exact artist group and compatible actual durations.
 * Keep distinct masters, unknown codes and conflicting metadata separate. */
internal fun collapseVerifiedRecordingOccurrences(rows:List<VerifiedReferenceSearchRow>):List<VerifiedReferenceSearchRow>{
    data class Recording(val code:String,val title:String,val artists:Set<String>)
    fun key(r:VerifiedReferenceSearchRow):Recording?{
        val p=r.proof
        val code=p.recordingCode?:return null
        if(p.type!=AriaSearchType.TRACK||p.singleOfficial||p.artists.isEmpty()||p.recordingDuration==null||
            p.isrcKeys.map{it.catalog}.distinct().size<2)return null
        val title=p.titles.values.map(::ariaSearchFold).distinct().singleOrNull()?.takeIf{it.isNotBlank()}?:return null
        return Recording(code,title,p.artists)
    }
    val groups=rows.mapNotNull{r->key(r)?.let{it to r}}.groupBy({it.first},{it.second})
        .filterValues{group->group.size>1&&
            group.maxOf{it.proof.recordingDuration!!.last}-group.minOf{it.proof.recordingDuration!!.first}<=2_000L}
    val emitted=mutableSetOf<Recording>()
    return rows.mapNotNull{r->
        val k=key(r)?:return@mapNotNull r
        val group=groups[k]?:return@mapNotNull r
        if(!emitted.add(k))return@mapNotNull null
        group.firstOrNull{it.row.identity.provider==BuiltInProviderKeys.APPLE_MUSIC_WEB}?:group.first()
    }
}
