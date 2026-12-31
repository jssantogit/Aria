package com.music.aria.ui

import android.icu.lang.UCharacter
import android.icu.text.Normalizer2
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.SearchFilter
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import com.music.aria.ui.screens.IndexedCatalogSearchSupplement
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Python title_key: NFKC + full Unicode casefold, retain L/M/N/S only.
 * Android ICU handles expansions (ß, ligatures, final sigma) unlike lowercase(). */
internal fun ariaStaticNormalizedKey(value:String):String =
    ariaStaticKeyFromFolded(UCharacter.foldCase(Normalizer2.getNFKCInstance().normalize(value),true),UCharacter::getType,(1..11).toSet()+(24..27))
internal fun ariaStaticKeyFromFolded(value:String,category:(Int)->Int=Character::getType,keep:Set<Int> = (1..11).toSet()+(25..28)):String {
    val out=StringBuilder()
    var separator=false
    var i=0
    while(i<value.length){
        val cp=value.codePointAt(i);i+=Character.charCount(cp)
        if(category(cp) in keep){
            if(separator&&out.isNotEmpty())out.append(' ')
            out.appendCodePoint(cp);separator=false
        }else separator=true
    }
    return out.toString()
}
private fun JsonObject.str(k:String)=(get(k) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.num(k:String)=(get(k) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull
private fun validUuid(v:String)=try{UUID.fromString(v).toString()==v}catch(_:Exception){false}
internal fun ariaStaticSearchRow(kind:String,r:JsonObject):CanonicalCatalogSearchRow?{
    val identity=r["identity"] as? JsonObject?:return null
    val id=identity.str("id")?.takeIf(::validUuid)?:return null
    return when(kind){
        "name"->{
            if(identity.str("namespace")!="musicbrainz_artist")return null
            val name=r.str("name")?.takeIf{it.isNotBlank()}?:return null
            CanonicalCatalogSearchRow(id,CanonicalSearchKind.ARTIST,name,null)
        }
        "title"->{
            if(identity.str("namespace")!="musicbrainz_recording"||(r["is_video"] as? JsonPrimitive)?.booleanOrNull!=false)return null
            val title=r.str("title")?.takeIf{it.isNotBlank()}?:return null
            val credits=(r["credited_artist_ids"] as? JsonArray)?.mapNotNull{(it as? JsonPrimitive)?.takeIf{v->v.isString}?.content?.takeIf(::validUuid)}?:return null
            CanonicalCatalogSearchRow(id,CanonicalSearchKind.RECORDING,title,r.str("credit"),
                durationMs=r.num("duration_ms")?.takeIf{it>0},artistCreditMbids=credits)
        }
        else->null
    }
}
internal fun ariaStaticMergeSearch(native:UiState<List<CanonicalCatalogSearchRow>>?,indexed:List<CanonicalCatalogSearchRow>):UiState<List<CanonicalCatalogSearchRow>>?{
    if(indexed.isEmpty())return native
    val live=(native as? UiState.Success)?.data.orEmpty()
    // Keep authoritative live rows (artwork, local assets, playback evidence).
    // Only new distinct MB identities are supplied by the metadata index.
    val liveIds=live.mapTo(HashSet()){it.kind to it.musicBrainzId}
    val extra=indexed.filter{(it.kind to it.musicBrainzId) !in liveIds}.distinctBy{it.kind to it.musicBrainzId}
    return UiState.Success(live.take(5)+extra+live.drop(5))
}
internal class AriaStaticSearchState(private val query:String,private val kinds:List<String>,private val scope:CoroutineScope){
    private val alive=AtomicBoolean(true)
    private var session:AriaStaticMetadataSession?=null
    private var key:String=""
    private var cursors by mutableStateOf<Map<String,AriaLookupCursor>>(emptyMap())
    private var matches by mutableStateOf<List<CanonicalCatalogSearchRow>>(emptyList())
    var loading by mutableStateOf(false);private set
    val hasMore:Boolean get()=current()&&cursors.isNotEmpty()
    val rows:List<CanonicalCatalogSearchRow> get()=if(current())matches else emptyList()
    private fun current()=alive.get()&&session?.isCurrent()==true
    fun close(){alive.set(false);session=null;matches=emptyList();cursors=emptyMap()}
    suspend fun prepare(){
        if(kinds.isEmpty()||!alive.get()||query.isBlank()||query.length>1024)return
        key=ariaStaticNormalizedKey(query);if(key.isEmpty())return
        val owner=ProviderRuntime.gateOrNull()?:return
        val lease=acquireMusicBrainzIndexGenreDiscoveryLease(owner)?:return
        fun permitted()=alive.get()&&lease.isCurrent()&&ProviderRuntime.gateOrNull()===owner
        val cfg=MusicBrainzIndexAndroidRuntime.current()?:return
        loading=true
        try{
            val selected=withContext(Dispatchers.IO){cfg.prepareStaticMetadata(::permitted)}?:return
            if(!permitted())return
            session=selected
            for(kind in kinds){
                val page=withContext(Dispatchers.IO){selected.exact(kind,key)}?:continue
                if(!current())return
                matches=(matches+page.rows.mapNotNull{ariaStaticSearchRow(kind,it)}).distinctBy{it.kind to it.musicBrainzId}
                page.next?.let{cursors=cursors+(kind to it)}
            }
        }finally{loading=false}
    }
    fun next(){
        val selected=session?:return
        if(!current()||loading||cursors.isEmpty())return
        val prior=cursors
        loading=true
        scope.launch{
            try{
                for((kind,cursor) in prior){
                    val page=withContext(Dispatchers.IO){selected.exact(kind,key,cursor)}?:continue
                    if(!current()||session!==selected)return@launch
                    matches=(matches+page.rows.mapNotNull{ariaStaticSearchRow(kind,it)}).distinctBy{it.kind to it.musicBrainzId}
                    cursors=if(page.next==null)cursors-kind else cursors+(kind to page.next)
                }
            }finally{loading=false}
        }
    }
}
internal class AriaStaticSearchPresentation(
    val results:UiState<List<CanonicalCatalogSearchRow>>?,val hasMore:Boolean,val loading:Boolean,
    val loadMore:()->Unit,val supplement:IndexedCatalogSearchSupplement?=null,
)
/** Do not replace the active catalog provider, change its filter, or request during typing. */
@Composable
internal fun rememberAriaStaticSearchPresentation(viewModel:MainViewModel,query:String,filter:SearchFilter,active:Boolean):AriaStaticSearchPresentation{
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val admitted by viewModel.catalogSearchMusicBrainzVisible.collectAsStateWithLifecycle()
    val committed by viewModel.searchCommitted.collectAsStateWithLifecycle()
    val native by viewModel.canonicalResults.collectAsStateWithLifecycle()
    val nativeMore by viewModel.canonicalSearchHasMore.collectAsStateWithLifecycle()
    val nativeLoading by viewModel.canonicalSearchLoadingMore.collectAsStateWithLifecycle()
    val enabled=active&&committed&&policy!=null
    val kinds=when(filter){
        SearchFilter.ALL->listOf("name","title")
        SearchFilter.ARTISTS->listOf("name")
        SearchFilter.SONGS->listOf("title")
        else->emptyList()
    }
    val credentialRevision=com.music.aria.data.catalog.metadata.AriaIndexCredentialVault.changes.collectAsStateWithLifecycle().value
    val scope=rememberCoroutineScope()
    val state=remember(viewModel,query,filter,enabled,policy,credentialRevision){AriaStaticSearchState(query,kinds,scope)}
    DisposableEffect(state){onDispose{state.close()}}
    LaunchedEffect(state,enabled){if(enabled)state.prepare()}
    var limit by remember(state){mutableIntStateOf(ARIA_VISIBLE_PAGE_SIZE)}
    val indexRows=if(enabled)state.rows else emptyList()
    val combined=if(admitted)ariaStaticMergeSearch(native,indexRows)else native
    val rows=(combined as? UiState.Success)?.data
    val buffered=enabled&&admitted&&rows!=null&&rows.size>limit
    val display=if(enabled&&admitted&&rows!=null)UiState.Success(rows.take(limit))else combined
    val moreIndexed=enabled&&(indexRows.size>limit||state.hasMore)
    val supplement=if(enabled&&!admitted&&(indexRows.isNotEmpty()||state.hasMore))IndexedCatalogSearchSupplement(
        rows=indexRows.take(limit),hasMore=moreIndexed,loading=state.loading,
        onLoadMore={
            if(!state.loading&&moreIndexed){
                val next=ariaAdvanceVisibleLimit(limit)
                if(indexRows.size<next)state.next()
                limit=next
            }
        },
    )else null
    return AriaStaticSearchPresentation(
        display,buffered||nativeMore||(enabled&&admitted&&state.hasMore),nativeLoading||(enabled&&admitted&&state.loading),
        {
            if(enabled&&admitted){
                val next=ariaAdvanceVisibleLimit(limit)
                if(!nativeLoading&&!state.loading){
                    if((rows?.size?:0)<next){
                        if(nativeMore)viewModel.loadMoreCanonicalSearchResults()
                        state.next()
                    }
                    limit=next
                }
            }else if(nativeMore&&!nativeLoading)viewModel.loadMoreCanonicalSearchResults()
        },
        supplement,
    )
}
