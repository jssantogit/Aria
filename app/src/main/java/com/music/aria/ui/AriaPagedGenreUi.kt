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
import com.music.aria.ui.screens.DiscogsNativeReleaseSearchRow
import com.music.aria.ui.screens.DiscogsNativeArtistSearchRow
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.concurrent.atomic.AtomicBoolean

internal const val ARIA_PAGED_MODULE_PREFIX="aria-paged:"
internal const val ARIA_VISIBLE_PAGE_SIZE=20
internal const val ARIA_GLOBAL_CATALOG_TAG="aria-index:global"
internal const val ARIA_GLOBAL_CATALOG_TILE="aria-index:catalog"
internal val ariaGlobalCatalogGenre=CanonicalExploreGenre(ARIA_GLOBAL_CATALOG_TAG,"Catálogo completo",rootEligible=false)
internal val ariaGlobalCatalogCard=ShelfItem("Catálogo completo","Aria Index",null,null,ARIA_GLOBAL_CATALOG_TILE)
private data class PagedGenreKind(val kind:String,val role:CatalogShelfRole,val title:String,val aliases:Set<CatalogShelfRole>,val subtitle:String="")
private val pagedKinds=listOf(
    PagedGenreKind("tracks",CatalogShelfRole.GENRE_STYLE_SONGS,"Músicas do estilo",setOf(CatalogShelfRole.GENRE_STYLE_SONGS)),
    PagedGenreKind("artists",CatalogShelfRole.GENRE_FEATURED_ARTISTS,"Artistas do gênero",setOf(CatalogShelfRole.GENRE_FEATURED_ARTISTS,CatalogShelfRole.GENRE_STYLE_ARTISTS)),
    PagedGenreKind("albums",CatalogShelfRole.GENRE_ALBUMS,"Álbuns",setOf(CatalogShelfRole.GENRE_ALBUMS,CatalogShelfRole.GENRE_STYLE_ALBUMS)),
    PagedGenreKind("singles_eps",CatalogShelfRole.GENRE_SINGLES_EPS,"Singles e EPs",setOf(CatalogShelfRole.GENRE_SINGLES_EPS)),
    PagedGenreKind("other_releases",CatalogShelfRole.GENRE_OTHER_RELEASES,"Outros lançamentos",setOf(CatalogShelfRole.GENRE_OTHER_RELEASES)),
    PagedGenreKind("related_releases",CatalogShelfRole.GENRE_INDEX_RELEASE_CONTEXT,"Faixas de álbuns relacionados",emptySet(),"Gênero indicado no lançamento, não necessariamente na faixa."),
    PagedGenreKind("related_artists",CatalogShelfRole.GENRE_INDEX_ARTIST_CONTEXT,"Faixas de artistas relacionados",emptySet(),"Discografia de artistas ligados ao estilo, sem classificação individual."),
    PagedGenreKind("discogs_releases",CatalogShelfRole.GENRE_INDEX_DISCOGS_RELEASES,"Lançamentos no Discogs",emptySet(),"Estilos e gêneros informados no catálogo Discogs."),
    PagedGenreKind("discogs_titles",CatalogShelfRole.GENRE_INDEX_DISCOGS_TITLES,"Faixas catalogadas no Discogs",emptySet(),"Títulos associados a edições; não são identificações de gravação."),
)
private val globalKinds=listOf(
    PagedGenreKind("recordings",CatalogShelfRole.GENRE_STYLE_SONGS,"Gravações",emptySet(),"MusicBrainz · metadados globais"),
    PagedGenreKind("artists",CatalogShelfRole.GENRE_FEATURED_ARTISTS,"Artistas",emptySet(),"MusicBrainz"),
    PagedGenreKind("release_groups",CatalogShelfRole.GENRE_ALBUMS,"Grupos de lançamentos",emptySet(),"MusicBrainz"),
    PagedGenreKind("official_editions",CatalogShelfRole.GENRE_OTHER_RELEASES,"Edições oficiais",emptySet(),"MusicBrainz"),
    PagedGenreKind("discogs_artists",CatalogShelfRole.GENRE_MEMBER_ARTISTS,"Artistas no Discogs",emptySet(),"Identidades nativas"),
    PagedGenreKind("discogs_releases",CatalogShelfRole.GENRE_INDEX_DISCOGS_RELEASES,"Lançamentos no Discogs",emptySet(),"Edições nativas"),
    PagedGenreKind("discogs_titles",CatalogShelfRole.GENRE_INDEX_DISCOGS_TITLES,"Faixas catalogadas no Discogs",emptySet(),"Títulos, não gravações canônicas"),
    PagedGenreKind("videos",CatalogShelfRole.GENRE_INDEX_VIDEOS,"Vídeos catalogados",emptySet(),"Metadados MusicBrainz, não áudio"),
)
private fun specFor(module:AriaPagedGenreModule)=
    (if(module.route.startsWith("catalog/"))globalKinds else pagedKinds).singleOrNull{it.kind==module.kind}
private fun JsonObject.text(k:String)=(get(k) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.long(k:String)=(get(k) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull
internal fun ariaPagedCatalogRow(kind:String,value:JsonObject):CanonicalCatalogSearchRow? {
    val identity=value["identity"] as? JsonObject
    val id=identity?.text("id")?:value.text("id")?:return null
    val title=value.text("title")?.ifBlank{"Sem título"}?:return null
    val type=when(kind){
        "tracks","recordings","videos"->CanonicalSearchKind.RECORDING
        "related_releases"->if(value.text("evidence")=="official_tagged_release_context")CanonicalSearchKind.RECORDING else return null
        "related_artists"->if(value.text("evidence")=="solo_artist_discography_context")CanonicalSearchKind.RECORDING else return null
        "artists"->CanonicalSearchKind.ARTIST
        "albums","singles_eps","other_releases","release_groups"->CanonicalSearchKind.RELEASE_GROUP
        "official_editions"->CanonicalSearchKind.RELEASE
        else->return null
    }
    if(identity!=null&&identity.text("namespace")!=when(type){
        CanonicalSearchKind.RECORDING->"musicbrainz_recording"
        CanonicalSearchKind.ARTIST->"musicbrainz_artist"
        CanonicalSearchKind.RELEASE_GROUP->"musicbrainz_release_group"
        CanonicalSearchKind.RELEASE->"musicbrainz_release"
    })return null
    val credit=value.text("credit")
    val year=value.long("first_year")?.takeIf{it in 1..9999}?.toString()?.padStart(4,'0')
    return CanonicalCatalogSearchRow(id,type,title,credit,releaseDate=year,
        releaseKind=value.text("primary_type"),durationMs=value.long("duration_ms")?.takeIf{it>0},
        artistScopeMbid=value.text("lead_artist"),coverGroupMbid=value.text("group_mbid"))
}
internal fun ariaPagedShelfCard(row:CanonicalCatalogSearchRow)=ShelfItem(
    title=row.title,subtitle=row.subtitle.orEmpty(),thumbnailUrl=null,videoId=null,
    browseId="catalog:${row.kind.name}:${row.musicBrainzId}",recordingDurationMs=row.durationMs,
)
internal const val ARIA_NATIVE_GENRE_PREFIX="aria-index-discogs:"
internal data class AriaNativeGenreItem(val identity:String,val card:ShelfItem,val release:DiscogsNativeReleaseSearchRow?,val artist:DiscogsNativeArtistSearchRow?=null)
internal fun ariaNativeGenreItem(kind:String,value:JsonObject):AriaNativeGenreItem?{
    val id=value["identity"] as? JsonObject?:return null
    val title=value.text("title")?.ifBlank{"Sem título"}?:return null
    val credit=value.text("credit").orEmpty()
    fun positive(raw:String?)=raw?.toLongOrNull()?.takeIf{it in 1..999_999_999_999L}
    val identity:String
    val release:DiscogsNativeReleaseSearchRow?
    var artist:DiscogsNativeArtistSearchRow?=null
    val subtitle:String
    when(kind){
        "discogs_artists"->{
            if(id.text("namespace")!="discogs_artist"||value.text("evidence")!="native_source_entity")return null
            val aid=positive(id.text("id"))?:return null
            identity="artist:$aid";release=null;artist=DiscogsNativeArtistSearchRow(aid,title);subtitle="Discogs"
        }
        "discogs_releases"->{
            if(id.text("namespace")!="discogs_release"||value.text("evidence") !in setOf("native_release_context","native_source_entity"))return null
            val rid=positive(id.text("id"))?:return null
            identity="release:$rid";release=DiscogsNativeReleaseSearchRow(rid,title)
            subtitle=value.text("released")?.takeIf{it.isNotBlank()}?.let{"Discogs · $it"}?:"Discogs"
        }
        "discogs_titles"->{
            if(id.text("namespace")!="discogs_artist_title_key"||value.text("evidence") !in setOf("native_title_key_context_not_recording_identity","native_title_key_not_canonical_recording"))return null
            val aid=positive(id.text("artist_id"))?:return null
            val titleKey=id.text("title_key")?.takeIf{it.isNotBlank()}?:return null
            // This is a native title candidate; even possible_mb_recording is only evidence.
            // Its exact representative release may open, not a fabricated recording.
            identity="title:$aid:$titleKey"
            release=value.long("representative_release")?.takeIf{it in 1..999_999_999_999L}?.let{DiscogsNativeReleaseSearchRow(it,title)}
            subtitle=listOfNotNull(credit.takeIf{it.isNotBlank()},if(release!=null)"Edição de referência" else "Título catalogado").joinToString(" · ")
        }
        else->return null
    }
    val hash=MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
    return AriaNativeGenreItem(identity,ShelfItem(title,subtitle,null,null,ARIA_NATIVE_GENRE_PREFIX+hash),release,artist)
}
internal data class AriaPagedGenreModule(
    val route:String,val kind:String,val rows:List<CanonicalCatalogSearchRow>,val next:AriaPagedCursor?,val total:Int,
    val visibleLimit:Int=ARIA_VISIBLE_PAGE_SIZE,val nativeRows:List<AriaNativeGenreItem> = emptyList()
){
    val bufferedCount get()=rows.size+nativeRows.size
}
internal fun appendAriaPagedModule(existing:AriaPagedGenreModule?,route:String,kind:String,page:AriaPagedCatalogPage):AriaPagedGenreModule?{
    if(existing!=null&&(existing.route!=route||existing.total!=page.total))return null
    if(kind.startsWith("discogs_")){
        val rows=page.rows.map{ariaNativeGenreItem(kind,it)?:return null}
        val merged=existing?.nativeRows.orEmpty()+rows
        if(merged.distinctBy{it.identity}.size!=merged.size||merged.size>page.total||page.next==null&&merged.size!=page.total)return null
        return AriaPagedGenreModule(route,kind,emptyList(),page.next,page.total,existing?.visibleLimit?:ARIA_VISIBLE_PAGE_SIZE,merged)
    }
    val rows=page.rows.map{ariaPagedCatalogRow(kind,it)?:return null}
    val merged=existing?.rows.orEmpty()+rows
    if(merged.distinctBy{it.musicBrainzId}.size!=merged.size||merged.size>page.total)return null
    if(page.next==null&&merged.size!=page.total)return null
    return AriaPagedGenreModule(route,kind,merged,page.next,page.total,existing?.visibleLimit?:ARIA_VISIBLE_PAGE_SIZE)
}
/** The signed block remains 50 items; a visible continuation releases 20.
 * Native provider cards are retained in the same combined buffer. */
private fun ariaMergedGenreCards(old:HomeShelf?,module:AriaPagedGenreModule):List<ShelfItem>{
    val indexCards=module.rows.map(::ariaPagedShelfCard)+module.nativeRows.map{it.card}
    val native=old?.items.orEmpty()
    return (native.take(5)+indexCards.take(5)+native.drop(5)+indexCards.drop(5))
        .distinctBy{it.browseId?:it.videoId?:it.title+"\u0000"+it.subtitle}
}
internal fun ariaPagedGenreShelves(base:List<HomeShelf>,modules:List<AriaPagedGenreModule>):List<HomeShelf>{
    val result=base.toMutableList()
    for(module in modules){
        if(module.bufferedCount==0)continue
        val spec=specFor(module)?:continue
        val existing=result.indexOfFirst{it.catalogRole in spec.aliases}
        val marker=ARIA_PAGED_MODULE_PREFIX+module.route
        val old=result.getOrNull(existing)
        val visible=ariaMergedGenreCards(old,module).take(module.visibleLimit)
        if(old==null)result+=HomeShelf(spec.title,visible,subtitle=spec.subtitle,moreBrowseId=marker,catalogRole=spec.role)
        else result[existing]=old.copy(items=visible,moreBrowseId=marker)
    }
    return result
}
internal fun ariaPagedGenreHasMore(base:List<HomeShelf>,module:AriaPagedGenreModule):Boolean{
    val spec=specFor(module)?:return false
    val old=base.firstOrNull{it.catalogRole in spec.aliases}
    return module.next!=null||ariaMergedGenreCards(old,module).size>module.visibleLimit
}
internal fun ariaAdvanceVisibleLimit(limit:Int):Int=(limit.toLong()+ARIA_VISIBLE_PAGE_SIZE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
internal class AriaPagedGenreUiState(private val tag:String?,private val scope:CoroutineScope){
    private val alive=AtomicBoolean(true)
    private var session:AriaGenrePageSession?=null
    var globalReady by mutableStateOf(false);private set
    private var globalError by mutableStateOf(false)
    private var preparing by mutableStateOf(false)
    private var modules by mutableStateOf<List<AriaPagedGenreModule>>(emptyList())
    private val busy=mutableSetOf<String>()
    fun close(){alive.set(false);session=null;modules=emptyList();busy.clear();globalReady=false}
    fun current()=alive.get()&&session?.isCurrent()==true
    suspend fun prepare(){
        if(!alive.get()||preparing)return
        preparing=true;globalError=false
        try{
            val owner=ProviderRuntime.gateOrNull()?:return
            val lease=acquireMusicBrainzIndexGenreDiscoveryLease(owner)?:return
            fun permitted()=alive.get()&&lease.isCurrent()&&ProviderRuntime.gateOrNull()===owner
            val cfg=MusicBrainzIndexAndroidRuntime.current()?:return
            val global=tag==ARIA_GLOBAL_CATALOG_TAG
            var readyStatic=false
            val candidate=withContext(Dispatchers.IO){
                if(global){
                    val index=cfg.prepareStaticMetadata(::permitted)?:return@withContext null
                    object:AriaGenrePageSession{
                        override fun isCurrent()=index.isCurrent()
                        override fun route(nativeId:String?,exactLabel:String?,kind:String)="catalog/$kind"
                        override fun page(route:String,cursor:AriaPagedCursor?):AriaPagedCatalogPage? =
                            if(route.startsWith("catalog/"))index.catalog(route.removePrefix("catalog/"),cursor)else null
                    }
                }else{
                    val static=cfg.prepareStaticGenre(::permitted)
                    readyStatic=static!=null
                    if(static!=null)static else cfg.preparePagedCandidate(::permitted)
                }
            }?:return
            if(!permitted())return
            session=candidate
            if(tag==null){
                // Only advertise the complete catalogue after authenticating
                // the independently signed static channel (not the legacy v1 pin).
                globalReady=readyStatic&&permitted()
                return
            }
            val nativeId=if(global)null else musicBrainzNativeGenreId(tag)
            for(spec in if(global)globalKinds else pagedKinds){
                if(!current())return
                val route=candidate.route(nativeId,if(global)null else canonicalMusicBrainzGenreLabel(tag)?:tag,spec.kind)?:continue
                val page=withContext(Dispatchers.IO){candidate.page(route)}?:continue
                if(!current())return
                val m=appendAriaPagedModule(null,route,spec.kind,page)?:continue
                if(m.bufferedCount>0)modules=modules.filterNot{it.route==route}+m
            }
        }finally{
            preparing=false
            if(tag==ARIA_GLOBAL_CATALOG_TAG&&modules.isEmpty())globalError=true
        }
    }
    fun retry(){
        if(preparing||!alive.get())return
        scope.launch{prepare()}
    }
    fun derive(base:CatalogGenreDisplay):CatalogGenreDisplay{
        if(tag==ARIA_GLOBAL_CATALOG_TAG){
            val state=when{
                current()&&modules.isNotEmpty()->UiState.Success(ariaPagedGenreShelves(emptyList(),modules))
                globalError->UiState.Error("Catálogo do índice indisponível.")
                else->UiState.Loading
            }
            return CatalogGenreDisplay(state,null)
        }
        if(!current()||modules.isEmpty())return base
        val shelves=(base.state as? UiState.Success)?.data.orEmpty()
        return base.copy(state=UiState.Success(ariaPagedGenreShelves(shelves,modules)))
    }
    fun pagingKeys(base:CatalogGenreDisplay):Set<String> = if(current())modules.filter{ariaPagedGenreHasMore(if(tag==ARIA_GLOBAL_CATALOG_TAG)emptyList()else (base.state as? UiState.Success)?.data.orEmpty(),it)}.mapTo(mutableSetOf()){ARIA_PAGED_MODULE_PREFIX+it.route}else emptySet()
    fun row(card:ShelfItem,visibleTag:String):CanonicalCatalogSearchRow? {
        if(visibleTag!=tag||!current())return null
        return modules.asSequence().flatMap{it.rows.asSequence()}.firstOrNull{ariaPagedShelfCard(it)==card}
    }
    fun isVideo(card:ShelfItem,visibleTag:String):Boolean = visibleTag==tag&&current()&&modules.any{it.kind=="videos"&&it.rows.any{r->ariaPagedShelfCard(r)==card}}
    fun native(card:ShelfItem,visibleTag:String):AriaNativeGenreItem? {
        if(visibleTag!=tag||!current())return null
        return modules.asSequence().flatMap{it.nativeRows.asSequence()}.firstOrNull{it.card==card}
    }
    fun contains(row:CanonicalCatalogSearchRow,visibleTag:String):Boolean=
        visibleTag==tag&&current()&&modules.any{row in it.rows}
    fun loadNext(marker:String){
        if(!current()||!marker.startsWith(ARIA_PAGED_MODULE_PREFIX))return
        val route=marker.removePrefix(ARIA_PAGED_MODULE_PREFIX)
        val old=modules.firstOrNull{it.route==route}?:return
        val limit=ariaAdvanceVisibleLimit(old.visibleLimit)
        val next=old.next
        if(next==null||old.bufferedCount>=limit){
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
