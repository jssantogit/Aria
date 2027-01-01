package com.music.aria.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.AriaGenrePageSession
import com.music.aria.data.catalog.metadata.AriaPagedCatalogPage
import com.music.aria.data.catalog.metadata.MusicBrainzIndexAndroidRuntime
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import java.time.LocalDate
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

private fun JsonObject.historyText(key:String)=(get(key) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.historyInt(key:String)=(get(key) as? JsonPrimitive)?.takeUnless{it.isString}?.intOrNull

/** Verify original release date, anniversary operation and precise week
 * independently of the signed route label. No partial dates or edition IDs. */
internal fun ariaHomeAnniversaryRow(raw:JsonObject,week:LocalDate):CanonicalCatalogSearchRow?{
    if(week.dayOfWeek.value!=1||raw.historyText("evidence")!="exact_original_album_anniversary"||
        raw.historyText("primary_type")!="Album")return null
    val identity=raw["identity"] as? JsonObject?:return null
    if(identity.historyText("namespace")!="musicbrainz_release_group")return null
    val id=identity.historyText("id")?:return null
    if(runCatching{java.util.UUID.fromString(id).toString()==id}.getOrDefault(false)==false)return null
    val y=raw.historyInt("first_year")?.takeIf{it in 1..9999}?:return null
    val m=raw.historyInt("first_month")?:return null
    val d=raw.historyInt("first_day")?:return null
    val original=runCatching{LocalDate.of(y,m,d)}.getOrNull()?:return null
    val anniversary=runCatching{LocalDate.parse(raw.historyText("anniversary_date"))}.getOrNull()?:return null
    val years=raw.historyInt("anniversary_years")?:return null
    if(anniversary<week||anniversary>=week.plusWeeks(1)||years<5||years%5!=0||
        anniversary.year-original.year!=years||anniversary.monthDay()!=original.monthDay()||
        raw.historyText("title").isNullOrBlank()||raw.historyText("credit").isNullOrBlank())return null
    return ariaPagedCatalogRow("release_groups",raw)?.takeIf{it.kind==CanonicalSearchKind.RELEASE_GROUP}
}
private fun LocalDate.monthDay()=java.time.MonthDay.from(this)

internal fun appendAriaHomeHistoryPage(old:AriaPagedGenreModule?,route:String,week:LocalDate,page:AriaPagedCatalogPage):AriaPagedGenreModule?{
    if(route!="home/anniversary/$week"||page.rows.any{ariaHomeAnniversaryRow(it,week)==null})return null
    if(page.next?.route?.let{it!=route}==true)return null
    return appendAriaPagedModule(old,route,"release_groups",page)
}

/** Preserve already published history cards as other Home modules arrive.
 * Only exact current IDs can enter the suffix; names cannot merge sources. */
internal fun ariaHomeHistoryCards(module:AriaPagedGenreModule,existing:List<HomeShelf>,prefix:List<String>):List<ShelfItem>{
    val all=module.rows.map(::ariaPagedShelfCard)
    val byId=all.associateBy{it.browseId}
    val fixed=prefix.mapNotNull(byId::get)
    val occupied=existing.flatMap{it.items}.mapNotNull{it.browseId}.toHashSet().apply{addAll(fixed.mapNotNull{it.browseId})}
    return fixed+all.filter{it.browseId?.let(occupied::add)==true}
}

internal class AriaHomeHistoryUiState(private val week:LocalDate,private val scope:CoroutineScope){
    private val alive=java.util.concurrent.atomic.AtomicBoolean(true)
    private var session by mutableStateOf<AriaGenrePageSession?>(null)
    private var module by mutableStateOf<AriaPagedGenreModule?>(null)
    private var prefix:List<String> = emptyList()
    var loading by mutableStateOf(false);private set
    fun close(){alive.set(false);session=null;module=null;prefix=emptyList()}
    fun current()=alive.get()&&session?.isCurrent()==true
    fun currentSession()=session?.takeIf{current()}
    suspend fun prepare(){
        if(!alive.get()||loading||current())return
        loading=true
        try{
            val gate=ProviderRuntime.gateOrNull()?:return
            val lease=acquireMusicBrainzIndexGenreDiscoveryLease(gate)?:return
            fun permitted()=alive.get()&&lease.isCurrent()&&ProviderRuntime.gateOrNull()===gate
            val cfg=MusicBrainzIndexAndroidRuntime.current()?:return
            val owner=withContext(Dispatchers.IO){cfg.prepareStaticGenre(::permitted)}?:return
            if(!permitted()||!owner.isCurrent())return
            session=owner
            val route=owner.homeHistoryWindow?.route(week)?:return
            val page=withContext(Dispatchers.IO){owner.page(route)}?:return
            val admitted=appendAriaHomeHistoryPage(null,route,week,page)?:return
            if(permitted()&&owner.isCurrent()){
                session=owner;prefix=emptyList();module=admitted
            }
        }finally{loading=false}
    }
    fun shelf(existing:List<HomeShelf>):HomeShelf?{
        val currentModule=module?.takeIf{current()}?:return null
        val visible=ariaHomeHistoryCards(currentModule,existing,prefix).take(currentModule.visibleLimit)
        if(visible.size<6&&prefix.isEmpty())return null
        return visible.takeIf{it.isNotEmpty()}?.let{HomeShelf("Nesta semana, anos atrás",it,catalogRole=CatalogShelfRole.HOME_HISTORY)}
    }
    fun commitVisible(shelf:HomeShelf?){
        if(current()&&shelf?.catalogRole==CatalogShelfRole.HOME_HISTORY)
            prefix=shelf.items.mapNotNull{it.browseId}
    }
    fun row(card:ShelfItem):CanonicalCatalogSearchRow? =
        if(current()&&card.browseId in prefix)module?.rows?.firstOrNull{ariaPagedShelfCard(it)==card}else null
    fun hasMore(existing:List<HomeShelf>):Boolean{
        val m=module?.takeIf{current()}?:return false
        return ariaHomeHistoryCards(m,existing,prefix).size>m.visibleLimit||m.next!=null
    }
    fun loadNext(existing:List<HomeShelf>){
        if(!current()||loading)return
        val old=module?:return
        val owner=session?:return
        val target=ariaAdvanceVisibleLimit(old.visibleLimit)
        if(ariaHomeHistoryCards(old,existing,prefix).size>=target||old.next==null){
            if(ariaHomeHistoryCards(old,existing,prefix).size>old.visibleLimit)module=old.copy(visibleLimit=target)
            return
        }
        loading=true
        scope.launch{
            try{
                for(round in 0 until 3){
                    if(!current()||session!==owner)return@launch
                    val m=module?:break
                    if(ariaHomeHistoryCards(m,existing,prefix).size>=target)break
                    val cursor=m.next?:break
                    val p=withContext(Dispatchers.IO){owner.page(m.route,cursor)}?:break
                    if(!current()||session!==owner||module!==m)return@launch
                    val appended=appendAriaHomeHistoryPage(m,m.route,week,p)?:break
                    module=appended
                }
                val m=module?:return@launch
                if(current()&&ariaHomeHistoryCards(m,existing,prefix).size>old.visibleLimit)module=m.copy(visibleLimit=target)
            }finally{loading=false}
        }
    }
}
@Composable
internal fun rememberAriaCalendarDay():LocalDate{
    val day=produceState(initialValue=LocalDate.now()){
        while(true){
            val now=java.time.ZonedDateTime.now()
            value=now.toLocalDate()
            val tomorrow=value.plusDays(1).atStartOfDay(now.zone)
            delay(java.time.Duration.between(now,tomorrow).toMillis().coerceIn(1000L,60000L))
        }
    }
    return day.value
}
@Composable
internal fun rememberAriaHomeHistory(visible:Boolean,day:LocalDate=LocalDate.now()):AriaHomeHistoryUiState{
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val credentialRevision=com.music.aria.data.catalog.metadata.AriaIndexCredentialVault.changes.collectAsStateWithLifecycle().value
    val scope=rememberCoroutineScope()
    val week=day.minusDays((day.dayOfWeek.value-1).toLong())
    // Preserve the current signed snapshot when switching tabs; credentials,
    // provider policy or the local calendar week invalidate it immediately.
    val state=remember(week,policy,credentialRevision){AriaHomeHistoryUiState(week,scope)}
    DisposableEffect(state){onDispose{state.close()}}
    LaunchedEffect(state,visible){if(visible)state.prepare()}
    return state
}
