package com.music.aria.ui

import androidx.compose.runtime.*
import com.music.aria.data.catalog.metadata.AriaGenrePageSession
import com.music.aria.data.catalog.metadata.AriaPagedCatalogPage
import com.music.aria.data.catalog.metadata.musicBrainzNativeGenreId
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal data class AriaHomeFocusStyle(val tag:String,val title:String)
private val homeFocusRotation=listOf(
    AriaHomeFocusStyle("rock","Rock"),AriaHomeFocusStyle("k-pop","K-pop"),
    AriaHomeFocusStyle("jazz","Jazz"),AriaHomeFocusStyle("progressive metal","Progressive Metal"),
    AriaHomeFocusStyle("electronic","Eletrônica"),AriaHomeFocusStyle("mpb","MPB"),
    AriaHomeFocusStyle("metal","Metal"),AriaHomeFocusStyle("classical","Clássica")
)
/** A single deterministic weekly style, not inferred personal taste and not
 * a background scan across all genre routes. */
internal fun ariaHomeFocusStyle(day:LocalDate):AriaHomeFocusStyle{
    val week=day.minusDays((day.dayOfWeek.value-1).toLong())
    return homeFocusRotation[Math.floorMod(Math.floorDiv(week.toEpochDay(),7L),homeFocusRotation.size.toLong()).toInt()]
}
private fun JsonObject.focusText(key:String)=(get(key) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.focusVotes(key:String)=(get(key) as? JsonPrimitive)?.intOrNull?:0
internal fun ariaHomeFocusTrackAdmitted(raw:JsonObject):Boolean =
    raw.focusText("evidence")=="direct_recording_membership"&&
        (raw.focusVotes("direct_votes")>0||raw.focusVotes("prior_confirmed")>0)&&
        (raw["identity"] as? JsonObject)?.focusText("namespace")=="musicbrainz_recording"
internal fun ariaHomeLiveAlbumAdmitted(raw:JsonObject):Boolean =
    raw.focusText("editorial_form")=="live"&&raw.focusText("format_evidence")=="exact_release_group_uuid"&&
        (raw["secondary_types"] as? JsonArray).orEmpty().any{(it as? JsonPrimitive)?.contentOrNull=="live"}

internal data class AriaHomeFocusModule(val typed:AriaPagedGenreModule,val allowed:Set<String>)
internal fun appendAriaHomeFocusModule(old:AriaHomeFocusModule?,route:String,kind:String,page:AriaPagedCatalogPage):AriaHomeFocusModule?{
    if(kind !in setOf("tracks","live")||page.next?.route?.let{it!=route}==true)return null
    val namespace=if(kind=="tracks")"musicbrainz_recording" else "musicbrainz_release_group"
    if(page.rows.any{raw->val identity=raw["identity"] as? JsonObject;val id=identity?.focusText("id");
        identity?.focusText("namespace")!=namespace||id==null||runCatching{java.util.UUID.fromString(id).toString()==id}.getOrDefault(false)==false||
            raw.focusText("title").isNullOrBlank()||raw.focusText("credit").isNullOrBlank()})return null
    val admitted=page.rows.mapNotNull{raw->
        val eligible=if(kind=="tracks")ariaHomeFocusTrackAdmitted(raw)else ariaHomeLiveAlbumAdmitted(raw)
        if(eligible)(raw["identity"] as? JsonObject)?.focusText("id")else null
    }.toSet()
    // The signed route's complete total/cursor is preserved even when the
    // editorial Home subset excludes a contextual or provisional row.
    val typed=appendAriaPagedModule(old?.typed,route,kind,page)?:return null
    return AriaHomeFocusModule(typed,old?.allowed.orEmpty()+admitted)
}
private fun AriaHomeFocusModule.eligible()=typed.copy(rows=typed.rows.filter{it.musicBrainzId in allowed})

internal class AriaHomeFocusUiState(private val owner:AriaGenrePageSession?,val style:AriaHomeFocusStyle,private val scope:CoroutineScope){
    private val alive=AtomicBoolean(true)
    private var prepared=false
    private var modules by mutableStateOf<Map<CatalogShelfRole,AriaHomeFocusModule>>(emptyMap())
    private val prefixes=mutableMapOf<CatalogShelfRole,List<String>>()
    private var busy by mutableStateOf<Set<CatalogShelfRole>>(emptySet())
    val loading get()=busy.isNotEmpty()
    fun current()=alive.get()&&owner?.isCurrent()==true
    fun close(){alive.set(false);modules=emptyMap();prefixes.clear();busy=emptySet()}
    suspend fun prepare(){
        if(prepared||!current()||owner==null)return
        prepared=true
        // The already authenticated genre reader is shared with the history
        // rail. Each of two distinct typed modules needs at most one first page.
        val kinds=listOf(CatalogShelfRole.HOME_FOCUS to "tracks")+
            (if(owner.editorialGenreV1)listOf(CatalogShelfRole.HOME_LIVE to "live")else emptyList())
        for((role,kind) in kinds){
            if(!current())return
            busy=busy+role
            try{
                val route=owner.route(musicBrainzNativeGenreId(style.tag),canonicalMusicBrainzGenreLabel(style.tag)?:style.tag,kind)?:continue
                val page=withContext(Dispatchers.IO){owner.page(route)}?:continue
                val m=appendAriaHomeFocusModule(null,route,kind,page)?:continue
                if(current())modules=modules+(role to m)
            }finally{busy=busy-role}
        }
    }
    fun shelf(role:CatalogShelfRole,existing:List<HomeShelf>):HomeShelf?{
        val m=modules[role]?.takeIf{current()}?:return null
        val prefix=prefixes[role].orEmpty()
        val visible=ariaHomeHistoryCards(m.eligible(),existing,prefix).take(m.typed.visibleLimit)
        if(visible.size<6&&prefix.isEmpty())return null
        val title=if(role==CatalogShelfRole.HOME_FOCUS)"Gênero em foco: ${style.title}" else "Ao vivo: ${style.title}"
        return visible.takeIf{it.isNotEmpty()}?.let{HomeShelf(title,it,catalogRole=role)}
    }
    private fun authorialPlaylists():List<AriaAuthorialPlaylist>{
        if(!current())return emptyList()
        val module=modules[CatalogShelfRole.HOME_FOCUS]?.typed?:return emptyList()
        return ariaGenreAuthorialPlaylists(style.title,listOf(module))
    }
    fun authorialShelf():HomeShelf?=authorialPlaylists().takeIf{it.isNotEmpty()}?.let{
        HomeShelf("Playlists",it.map{playlist->playlist.card},catalogRole=CatalogShelfRole.HOME_AUTHORIAL_PLAYLISTS)
    }
    fun openAuthorial(card:ShelfItem):AriaAuthorialPlaylistHandle?{
        val selected=authorialPlaylists().singleOrNull{it.card==card}?:return null
        return AriaAuthorialPlaylistHandle(selected){current()}
    }
    fun commitVisible(shelf:HomeShelf?){
        val role=shelf?.catalogRole?:return
        if(current()&&role in modules)prefixes[role]=shelf.items.mapNotNull{it.browseId}
    }
    fun row(role:CatalogShelfRole,card:ShelfItem):CanonicalCatalogSearchRow? =
        if(current()&&card.browseId in prefixes[role].orEmpty())modules[role]?.eligible()?.rows?.firstOrNull{ariaPagedShelfCard(it)==card}else null
    fun hasMore(role:CatalogShelfRole,existing:List<HomeShelf>):Boolean{
        val m=modules[role]?.takeIf{current()}?:return false
        return ariaHomeHistoryCards(m.eligible(),existing,prefixes[role].orEmpty()).size>m.typed.visibleLimit||m.typed.next!=null
    }
    fun loadNext(role:CatalogShelfRole,existing:List<HomeShelf>){
        if(!current()||owner==null||role in busy)return
        val old=modules[role]?:return
        val prefix=prefixes[role].orEmpty()
        val target=ariaAdvanceVisibleLimit(old.typed.visibleLimit)
        fun eligibleCount(m:AriaHomeFocusModule)=ariaHomeHistoryCards(m.eligible(),existing,prefix).size
        if(eligibleCount(old)>=target||old.typed.next==null){
            if(eligibleCount(old)>old.typed.visibleLimit)modules=modules+(role to old.copy(typed=old.typed.copy(visibleLimit=target)))
            return
        }
        busy=busy+role
        scope.launch{
            try{
                for(round in 0 until 3){
                    if(!current())return@launch
                    val m=modules[role]?:break
                    if(eligibleCount(m)>=target)break
                    val cursor=m.typed.next?:break
                    val page=withContext(Dispatchers.IO){owner.page(m.typed.route,cursor)}?:break
                    if(!current()||modules[role]!==m)return@launch
                    val next=appendAriaHomeFocusModule(m,m.typed.route,m.typed.kind,page)?:break
                    modules=modules+(role to next)
                }
                val m=modules[role]?:return@launch
                if(current()&&eligibleCount(m)>old.typed.visibleLimit)modules=modules+(role to m.copy(typed=m.typed.copy(visibleLimit=target)))
            }finally{busy=busy-role}
        }
    }
}
@Composable
internal fun rememberAriaHomeFocus(owner:AriaGenrePageSession?,visible:Boolean,day:LocalDate=LocalDate.now()):AriaHomeFocusUiState{
    val style=ariaHomeFocusStyle(day)
    val scope=rememberCoroutineScope()
    val state=remember(owner,style){AriaHomeFocusUiState(owner,style,scope)}
    DisposableEffect(state){onDispose{state.close()}}
    LaunchedEffect(state,visible){if(visible)state.prepare()}
    return state
}
