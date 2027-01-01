package com.music.aria.ui

import androidx.compose.runtime.*
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.BrowseType
import com.music.aria.data.model.DetailPage
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderRuntime
import kotlinx.coroutines.*

private const val RELATED = "Artistas semelhantes"

internal fun neighborKey(route:String?):ReferenceNativeKey? {
    if(route==null)return null
    val apple="apple_music_web:br:artist:"
    if(route.startsWith(apple) && AppleMusicWebNativeRoute.parse(route)!=null)
        return ReferenceNativeKey(AriaSearchType.ARTIST,AriaReferenceCatalog.AMS,route.removePrefix(apple))
    val native=AriaNativeDetailRoute.parse(route)?:return null
    if(native.kind!=BrowseType.ARTIST)return null
    val source=when(native.provider){
        BuiltInProviderKeys.SPOTIFY->AriaReferenceCatalog.SPOTIFY
        BuiltInProviderKeys.YOUTUBE_MUSIC->if(native.market=="br")AriaReferenceCatalog.YOUTUBE_MUSIC else return null
        else->return null
    }
    return ReferenceNativeKey(AriaSearchType.ARTIST,source,native.nativeId)
}

internal data class NeighborVote(val key:ReferenceNativeKey,val card:ShelfItem,val position:Int)
internal data class NeighborMatch(val proof:VerifiedReferenceGroup,val votes:List<NeighborVote>){
    val score=votes.sumOf{1.0/it.position}
    fun card(host:AriaReferenceCatalog)=votes.firstOrNull{it.key.catalog==host}?.card
        ?:votes.first{it.key.catalog!=AriaReferenceCatalog.AMS}.card
}

internal fun neighborVotes(root:VerifiedReferenceGroup,lists:Map<AriaReferenceCatalog,List<ShelfItem>>):List<NeighborVote> =
    lists.flatMap{(source,items)->
        if(root.keys.none{it.catalog==source})return@flatMap emptyList()
        items.mapIndexedNotNull{i,item->
            val key=neighborKey(item.browseId)?:return@mapIndexedNotNull null
            if(key.catalog!=source || key in root.keys || item.videoId!=null || item.title.isBlank())null
            else NeighborVote(key,item,i+1)
        }
    }.groupBy{it.key}.values.mapNotNull{rows->
        rows.first().takeIf{rows.map{directReferenceArtistTitle(it.card.title)}.distinct().size==1}
    }

internal fun rankNeighbors(root:VerifiedReferenceGroup,votes:List<NeighborVote>,
    groups:List<VerifiedReferenceGroup>):List<NeighborMatch>{
    val candidates=groups.distinct().filter{g->g.type==AriaSearchType.ARTIST && !g.singleOfficial &&
        g.keys.size>=2 && g.keys.none{it in root.keys || it.type!=AriaSearchType.ARTIST} &&
        g.keys.distinctBy{it.catalog}.size==g.keys.size}
    val counts=candidates.flatMap{it.keys}.groupingBy{it}.eachCount()
    return candidates.mapNotNull{g->
        if(g.keys.any{counts[it]!=1})return@mapNotNull null
        val rows=votes.filter{it.key in g.keys && it.position>0 &&
            directReferenceArtistTitle(it.card.title)==directReferenceArtistTitle(g.titles[it.key].orEmpty())}
            .sortedBy{it.position}.distinctBy{it.key.catalog}
        if(rows.size>=2)NeighborMatch(g,rows) else null
    }.sortedWith(compareByDescending<NeighborMatch>{it.votes.size}.thenByDescending{it.score}.thenBy{it.proof.identity})
}

private suspend fun verifyNeighbors(reader:AriaDirectReferenceReader,rows:List<NeighborVote>):List<VerifiedReferenceGroup> =
    coroutineScope {
        val anchors=rows.map{v->async{
            reader.artist(AriaDirectReferenceReader.Seed(v.key.catalog,v.key.id,v.card.title))
        }}.awaitAll().filterNotNull()
        val refs=alignedArtistReads(anchors,emptySet(),emptySet())
        val evidence=anchors.map{a->async{
            val editions=refs[a.seed].orEmpty().take(2).mapNotNull{reader.edition(a,it).edition}
            DirectReferenceArtist(a.seed.catalog,a.seed.nativeId,a.title,editions)
        }}.awaitAll()
        if(anchors.any{!it.current()})emptyList() else
            buildVerifiedReferenceGraph(matchDirectReferenceArtists(evidence)).groups.filter{it.type==AriaSearchType.ARTIST}
    }

internal class NeighborShelf(val page:DetailPage,private val matches:List<NeighborMatch>,
    private val host:ReferenceNativeKey?,private val session:AriaContributionUiSession,
    private val root:VerifiedReferenceGroup?){
    fun openExtra(item:ShelfItem):Boolean{
        val key=host?:return false
        val hit=matches.firstOrNull{it.card(key.catalog)===item}?:return false
        if(session.neighborRoot(key)!=root)return true
        if(hit.votes.any{it.key.catalog==key.catalog})return false
        session.openNeighbor(item,key,checkNotNull(root))
        return true
    }
}

@Composable internal fun rememberNeighborShelf(page:DetailPage,session:AriaContributionUiSession):NeighborShelf{
    val host=if(page.type==BrowseType.ARTIST)neighborKey(page.browseId)else null
    if(host==null)return NeighborShelf(page,emptyList(),null,session,null)
    val search by session.search.collectAsState()
    val root=remember(host,search,session){session.neighborRoot(host)}
    val local=page.sections.firstOrNull{it.title==RELATED}?.items.orEmpty()
    val gate=ProviderRuntime.gateOrNull()
    var results by remember(session,gate,host,root,local){mutableStateOf<List<NeighborMatch>>(emptyList())}
    LaunchedEffect(session,gate,host,root,local){
        if(root==null || gate==null)return@LaunchedEffect
        fun current()=ProviderRuntime.gateOrNull()===gate && session.neighborRoot(host)==root
        val reader=AriaDirectReferenceReader(gate,{ProviderRuntime.gateOrNull()})
        val lists=withContext(Dispatchers.IO){
            root.keys.map{key->async{
                key.catalog to if(key==host)local else
                    reader.neighbors(AriaDirectReferenceReader.Seed(key.catalog,key.id,root.titles[key].orEmpty()))
            }}.awaitAll().toMap()
        }
        if(!current())return@LaunchedEffect
        val votes=neighborVotes(root,lists)
        // Names only shortlist reads. Reject ambiguous native IDs before spending the read budget.
        val batches=votes.groupBy{directReferenceArtistTitle(it.card.title)}.filterKeys{it.isNotBlank()}.values
            .filter{it.size>=2 && it.distinctBy{v->v.key.catalog}.size==it.size}
            .sortedWith(compareByDescending<List<NeighborVote>>{it.size}.thenBy{it.sumOf{v->v.position}})
        val confirmed=batches.flatMap{session.cachedNeighbors(it.first().card.title)}
            .filter{group->votes.count{it.key in group.keys}>=2}.distinct().toMutableList()
        val known=confirmed.flatMap{it.keys}.toSet()
        withTimeoutOrNull(30_000L){
            for(batch in batches.filterNot{b->b.any{it.key in known}}.take(8)){
                if(!current())break
                val found=try{withContext(Dispatchers.IO){verifyNeighbors(reader,batch)}}
                    catch(c:CancellationException){throw c}catch(_:Exception){emptyList()}
                if(!current())break
                confirmed.addAll(found)
            }
        }
        if(current())results=rankNeighbors(root,votes,confirmed)
    }
    val hits=results.takeIf{root!=null && session.neighborRoot(host)==root}.orEmpty()
    if(hits.isEmpty())return NeighborShelf(page,emptyList(),host,session,root)
    val cards=hits.map{it.card(host.catalog)}
    val shelves=if(page.sections.none{it.title==RELATED})page.sections+HomeShelf(RELATED,cards)
        else page.sections.map{if(it.title==RELATED)it.copy(items=cards)else it}
    return NeighborShelf(page.copy(sections=shelves),hits,host,session,root)
}
