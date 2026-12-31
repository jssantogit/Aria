package com.music.aria.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.model.*
import com.music.aria.data.providers.*
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.*

private fun nativeGenreName(value:String)=Normalizer.normalize(value,Normalizer.Form.NFKD)
    .replace(Regex("\\p{M}+"),"").lowercase(Locale.ROOT).trim().replace(Regex("[^a-z0-9]+")," ").trim()

/** Admit a category only when the provider explicitly labels it a genre,
 * with exactly one matching native params. Never infer genre from playlist
 * titles, artist search results or broader parent categories. */
internal fun ariaYtmGenreCategory(tag:String,label:String,categories:List<YouTubeMusicMoodCategory>):YouTubeMusicMoodCategory?{
    val aliases=when(tag){"hip-hop"->setOf("hip hop","hip hop rap","rap");"rnb"->setOf("r b","rnb");"k-pop"->setOf("k pop","kpop");else->emptySet()}
    val names=(setOf(tag,label)+aliases).mapTo(hashSetOf(),::nativeGenreName)
    return categories.filter{
        nativeGenreName(it.sectionTitle) in setOf("genres","generos","music genres","generos musicais")&&
        nativeGenreName(it.title) in names&&it.params.isNotBlank()&&it.params.length<=4096&&it.params.none(Char::isISOControl)
    }.distinctBy{it.params}.singleOrNull()
}

/** The endpoint is a release collection or an explicitly matched genre. The
 * item's original typed native ID is its identity; no fabricated dates,
 * playable Songs, videos, radio IDs, or inferred cross-provider joins. */
internal fun ariaYtmEditorialCards(home:Boolean,shelves:List<YouTubeMusicShelf>):List<ShelfItem>{
    val kind=if(home)YouTubeMusicKind.ALBUM else YouTubeMusicKind.PLAYLIST
    return shelves.flatMap{it.items}.filter{item->
        item.kind==kind&&item.market=="br"&&item.title.isNotBlank()&&item.title.length<=512&&
            YouTubeMusicOperationRegistry.isSafePublicBrowseId(item.id)&&
            YouTubeMusicScopedId.parse(item.scopedId)!=null&&AriaNativeDetailRoute.parse(item.scopedId)?.key==item.scopedId
    }.map{item->ShelfItem(item.title,if(home)item.artists.joinToString(", "){it.name}.ifBlank{"Lançamento"}
        else item.subtitle.orEmpty(),YouTubeMusicArtwork.sanitizeAndResize(item.artworkUrl),null,item.scopedId)}
        .distinctBy{it.browseId}.take(200)
}
private fun <T> admittedYtm(value:ProviderCallResult<YouTubeMusicCatalogResponse<T>>):T?{
    val r=(value as? ProviderCallResult.Success)?.value?:return null
    if(r.provider!=BuiltInProviderKeys.YOUTUBE_MUSIC||r.capability!=ProviderCapability.EDITORIAL_DISCOGRAPHY||r.storefront!="br")return null
    return when(val outcome=r.outcome){
        is YouTubeMusicOutcome.Complete->outcome.value
        is YouTubeMusicOutcome.Partial->outcome.value
        is YouTubeMusicOutcome.Unavailable->null
    }
}
internal fun mergeAriaNativeHomeReleases(base:List<HomeShelf>,own:List<ShelfItem>,prefix:List<String>):List<HomeShelf>{
    if(own.isEmpty())return base
    val role=CatalogShelfRole.HOME_RELEASES
    val native=base.filter{it.catalogRole==role}
    fun key(item:ShelfItem)=item.browseId?:item.videoId.orEmpty()
    val combined=AriaSectionComposer.compose("launch",listOf(
        AriaSectionContribution("primary-home",AriaContributionChannel.LIVE,native.flatMap{it.items}),
        AriaSectionContribution("ytm-editorial",AriaContributionChannel.LIVE,own)
    ),::key)
    val byKey=combined.associateBy(::key);val seen=hashSetOf<String>()
    val ordered=prefix.mapNotNull{byKey[it]}.filter{seen.add(key(it))}+combined.filter{seen.add(key(it))}
    val merged=native.firstOrNull()?.copy(title="Lançamentos",items=ordered)?:HomeShelf("Lançamentos",ordered,catalogRole=role)
    if(native.isEmpty())return base+merged
    var emitted=false
    return base.mapNotNull{if(it.catalogRole!=role)it else if(!emitted){emitted=true;merged}else null}
}
internal class AriaYtmEditorialUiState(private val surface:String?){
    @Volatile private var authority:ProviderPolicyGate?=null
    @Volatile private var lease:ProviderReadLease?=null
    @Volatile private var alive=true
    private var cards by mutableStateOf<List<ShelfItem>>(emptyList())
    private var count by mutableIntStateOf(20)
    private var homePrefix=emptyList<String>()
    fun current()=alive&&authority!=null&&ProviderRuntime.gateOrNull()===authority&&lease?.isCurrent()==true
    fun close(){alive=false;cards=emptyList();authority=null;lease=null;homePrefix=emptyList()}
    suspend fun prepare(){
        val surfaceKey=surface?:return
        val gate=ProviderRuntime.gateOrNull()?:return
        val proof=ProviderReadLease.acquire(gate,listOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.YOUTUBE_MUSIC))?:return
        authority=gate;lease=proof
        if(!current())return
        val gateway=YouTubeMusicCatalogGateway(YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{gate}),gate)
        val market=YouTubeMusicMarket("BR","pt-BR")
        val got=try{withContext(Dispatchers.IO){
            if(surfaceKey=="home"){
                admittedYtm(gateway.newReleases(market))?.let{ariaYtmEditorialCards(true,it.shelves)}
            }else{
                val tag=surfaceKey.removePrefix("genre:")
                val categories=admittedYtm(gateway.moodCategories(market))?:return@withContext null
                val category=ariaYtmGenreCategory(tag,canonicalMusicBrainzGenreLabel(tag)?:tag,categories)?:return@withContext null
                if(!current())return@withContext null
                admittedYtm(gateway.moodPlaylists(category.params,market))?.let{ariaYtmEditorialCards(false,it)}
            }
        }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
        if(current())cards=got.orEmpty()
    }
    fun home(base:List<HomeShelf>)=if(surface=="home"&&current())mergeAriaNativeHomeReleases(base,cards.take(count),homePrefix)else base
    fun commitHome(base:List<HomeShelf>){homePrefix=base.filter{it.catalogRole==CatalogShelfRole.HOME_RELEASES}.flatMap{it.items}.mapNotNull{it.browseId?:it.videoId}}
    fun homeHasMore()=surface=="home"&&current()&&cards.size>count
    fun homeNext(){if(homeHasMore())count=ariaAdvanceVisibleLimit(count)}
    fun genre(base:CatalogGenreDisplay):CatalogGenreDisplay {
        if(surface?.startsWith("genre:")!=true||!current()||cards.isEmpty())return base
        val shelves=(base.state as? UiState.Success)?.data.orEmpty()+HomeShelf("Playlists",cards,catalogRole=CatalogShelfRole.GENRE_PLAYLISTS)
        return base.copy(state=UiState.Success(shelves))
    }
    fun contains(card:ShelfItem)=current()&&card in (if(surface=="home")cards.take(count)else cards)
}
@Composable internal fun rememberAriaYtmEditorial(surface:String?):AriaYtmEditorialUiState{
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val result=remember(surface,policy){AriaYtmEditorialUiState(surface)}
    DisposableEffect(result){onDispose{result.close()}}
    LaunchedEffect(result){result.prepare()}
    return result
}
