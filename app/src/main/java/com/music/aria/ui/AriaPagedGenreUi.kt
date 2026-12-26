package com.music.aria.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.AriaGenrePageSession
import com.music.aria.data.catalog.metadata.AriaPagedCatalogPage
import com.music.aria.data.catalog.metadata.AriaPagedCursor
import com.music.aria.data.catalog.metadata.MusicBrainzIndexAndroidRuntime
import com.music.aria.data.catalog.metadata.musicBrainzNativeGenreId
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.concurrent.atomic.AtomicBoolean

internal const val ARIA_PAGED_MODULE_PREFIX="aria-paged:"
internal const val ARIA_VISIBLE_PAGE_SIZE=20
private data class PagedGenreKind(val kind:String,val role:CatalogShelfRole,val title:String,val aliases:Set<CatalogShelfRole>)
private val pagedKinds=listOf(
    PagedGenreKind("tracks",CatalogShelfRole.GENRE_STYLE_SONGS,"Músicas do estilo",setOf(CatalogShelfRole.GENRE_STYLE_SONGS)),
    PagedGenreKind("artists",CatalogShelfRole.GENRE_FEATURED_ARTISTS,"Artistas do gênero",setOf(CatalogShelfRole.GENRE_FEATURED_ARTISTS,CatalogShelfRole.GENRE_STYLE_ARTISTS)),
    PagedGenreKind("albums",CatalogShelfRole.GENRE_ALBUMS,"Álbuns",setOf(CatalogShelfRole.GENRE_ALBUMS,CatalogShelfRole.GENRE_STYLE_ALBUMS)),
    PagedGenreKind("singles_eps",CatalogShelfRole.GENRE_SINGLES_EPS,"Singles e EPs",setOf(CatalogShelfRole.GENRE_SINGLES_EPS)),
    PagedGenreKind("other_releases",CatalogShelfRole.GENRE_OTHER_RELEASES,"Outros lançamentos",setOf(CatalogShelfRole.GENRE_OTHER_RELEASES)),
)
private fun JsonObject.text(k:String)=(get(k) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.long(k:String)=(get(k) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull
internal fun ariaPagedCatalogRow(kind:String,value:JsonObject):CanonicalCatalogSearchRow? {
    val identity=value["identity"] as? JsonObject
    val id=identity?.text("id")?:value.text("id")?:return null
    val title=value.text("title")?.takeIf{it.isNotBlank()}?:return null
    val type=when(kind){
        "tracks"->CanonicalSearchKind.RECORDING
        "artists"->CanonicalSearchKind.ARTIST
        "albums","singles_eps","other_releases"->CanonicalSearchKind.RELEASE_GROUP
        else->return null
    }
    if(identity!=null&&identity.text("namespace")!=when(type){
        CanonicalSearchKind.RECORDING->"musicbrainz_recording"
        CanonicalSearchKind.ARTIST->"musicbrainz_artist"
        CanonicalSearchKind.RELEASE_GROUP->"musicbrainz_release_group"
        else->return null
    })return null
    val credit=value.text("credit")
    val year=value.long("first_year")?.takeIf{it in 1..9999}?.toString()?.padStart(4,'0')
    return CanonicalCatalogSearchRow(id,type,title,credit,releaseDate=year,
        releaseKind=value.text("primary_type"),durationMs=value.long("duration_ms")?.takeIf{it>0},
        artistScopeMbid=value.text("lead_artist"))
}
internal fun ariaPagedShelfCard(row:CanonicalCatalogSearchRow)=ShelfItem(
    title=row.title,subtitle=row.subtitle.orEmpty(),thumbnailUrl=null,videoId=null,
    browseId="catalog:${row.kind.name}:${row.musicBrainzId}",recordingDurationMs=row.durationMs,
)
internal data class AriaPagedGenreModule(
    val route:String,val kind:String,val rows:List<CanonicalCatalogSearchRow>,val next:AriaPagedCursor?,val total:Int,
    val visibleLimit:Int=ARIA_VISIBLE_PAGE_SIZE
)
internal fun appendAriaPagedModule(existing:AriaPagedGenreModule?,route:String,kind:String,page:AriaPagedCatalogPage):AriaPagedGenreModule?{
    if(existing!=null&&(existing.route!=route||existing.total!=page.total))return null
    val rows=page.rows.map{ariaPagedCatalogRow(kind,it)?:return null}
    val merged=existing?.rows.orEmpty()+rows
    if(merged.distinctBy{it.musicBrainzId}.size!=merged.size||merged.size>page.total)return null
    if(page.next==null&&merged.size!=page.total)return null
    return AriaPagedGenreModule(route,kind,merged,page.next,page.total,existing?.visibleLimit?:ARIA_VISIBLE_PAGE_SIZE)
}
/** The signed block remains 50 items; a visible continuation releases 20.
 * Native provider cards are retained in the same combined buffer. */
private fun ariaMergedGenreCards(old:HomeShelf?,module:AriaPagedGenreModule):List<ShelfItem>{
    val indexCards=module.rows.map(::ariaPagedShelfCard)
    val native=old?.items.orEmpty()
    return (native.take(5)+indexCards.take(5)+native.drop(5)+indexCards.drop(5))
        .distinctBy{it.browseId?:it.videoId?:it.title+"\u0000"+it.subtitle}
}
internal fun ariaPagedGenreShelves(base:List<HomeShelf>,modules:List<AriaPagedGenreModule>):List<HomeShelf>{
    val result=base.toMutableList()
    for(module in modules){
        if(module.rows.isEmpty())continue
        val spec=pagedKinds.singleOrNull{it.kind==module.kind}?:continue
        val existing=result.indexOfFirst{it.catalogRole in spec.aliases}
        val marker=ARIA_PAGED_MODULE_PREFIX+module.route
        val old=result.getOrNull(existing)
        val visible=ariaMergedGenreCards(old,module).take(module.visibleLimit)
        if(old==null)result+=HomeShelf(spec.title,visible,moreBrowseId=marker,catalogRole=spec.role)
        else result[existing]=old.copy(items=visible,moreBrowseId=marker)
    }
    return result
}
internal fun ariaPagedGenreHasMore(base:List<HomeShelf>,module:AriaPagedGenreModule):Boolean{
    val spec=pagedKinds.singleOrNull{it.kind==module.kind}?:return false
    val old=base.firstOrNull{it.catalogRole in spec.aliases}
    return module.next!=null||ariaMergedGenreCards(old,module).size>module.visibleLimit
}
internal fun ariaAdvanceVisibleLimit(limit:Int):Int=(limit.toLong()+ARIA_VISIBLE_PAGE_SIZE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
internal class AriaPagedGenreUiState(private val tag:String?,private val scope:CoroutineScope){
    private val alive=AtomicBoolean(true)
    private var session:AriaGenrePageSession?=null
    private var modules by mutableStateOf<List<AriaPagedGenreModule>>(emptyList())
    private val busy=mutableSetOf<String>()
    fun close(){alive.set(false);session=null;modules=emptyList();busy.clear()}
    fun current()=alive.get()&&session?.isCurrent()==true
    suspend fun prepare(){
        if(!alive.get())return
        val owner=ProviderRuntime.gateOrNull()?:return
        val lease=acquireMusicBrainzIndexGenreDiscoveryLease(owner)?:return
        fun permitted()=alive.get()&&lease.isCurrent()&&ProviderRuntime.gateOrNull()===owner
        val cfg=MusicBrainzIndexAndroidRuntime.current()?:return
        val candidate=withContext(Dispatchers.IO){cfg.prepareStaticGenre(::permitted)?:cfg.preparePagedCandidate(::permitted)}?:return
        if(!permitted())return
        session=candidate
        if(tag==null)return
        val nativeId=musicBrainzNativeGenreId(tag)
        for(spec in pagedKinds){
            if(!current())return
            val route=candidate.route(nativeId,canonicalMusicBrainzGenreLabel(tag)?:tag,spec.kind)?:continue
            val page=withContext(Dispatchers.IO){candidate.page(route)}?:continue
            if(!current())return
            val m=appendAriaPagedModule(null,route,spec.kind,page)?:continue
            if(m.rows.isNotEmpty())modules=modules+m
        }
    }
    fun derive(base:CatalogGenreDisplay):CatalogGenreDisplay{
        if(!current()||modules.isEmpty())return base
        val shelves=(base.state as? UiState.Success)?.data.orEmpty()
        return base.copy(state=UiState.Success(ariaPagedGenreShelves(shelves,modules)))
    }
    fun pagingKeys(base:CatalogGenreDisplay):Set<String> = if(current())modules.filter{ariaPagedGenreHasMore((base.state as? UiState.Success)?.data.orEmpty(),it)}.mapTo(mutableSetOf()){ARIA_PAGED_MODULE_PREFIX+it.route}else emptySet()
    fun row(card:ShelfItem,visibleTag:String):CanonicalCatalogSearchRow? {
        if(visibleTag!=tag||!current())return null
        return modules.asSequence().flatMap{it.rows.asSequence()}.firstOrNull{ariaPagedShelfCard(it)==card}
    }
    fun contains(row:CanonicalCatalogSearchRow,visibleTag:String):Boolean=
        visibleTag==tag&&current()&&modules.any{row in it.rows}
    fun loadNext(marker:String){
        if(!current()||!marker.startsWith(ARIA_PAGED_MODULE_PREFIX))return
        val route=marker.removePrefix(ARIA_PAGED_MODULE_PREFIX)
        val old=modules.firstOrNull{it.route==route}?:return
        val limit=ariaAdvanceVisibleLimit(old.visibleLimit)
        val next=old.next
        if(next==null||old.rows.size>=limit){
            modules=modules.map{if(it.route==route)old.copy(visibleLimit=limit)else it}
            return
        }
        if(!busy.add(route))return
        val owner=session?:run{busy.remove(route);return}
        scope.launch{
            try{
                val page=withContext(Dispatchers.IO){owner.page(route,next)}?:return@launch
                if(!current()||session!==owner||modules.firstOrNull{it.route==route}!=old)return@launch
                val m=appendAriaPagedModule(old,route,old.kind,page)?:return@launch
                modules=modules.map{if(it.route==route)m.copy(visibleLimit=limit) else it}
            }finally{busy.remove(route)}
        }
    }
}
@Composable
internal fun rememberAriaPagedGenreUiState(tag:String?,visible:Boolean):AriaPagedGenreUiState{
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val scope=rememberCoroutineScope()
    val state=remember(tag,visible,policy){AriaPagedGenreUiState(tag?.takeIf{visible},scope)}
    DisposableEffect(state){onDispose{state.close()}}
    LaunchedEffect(state,visible){if(visible)state.prepare()}
    return state
}
