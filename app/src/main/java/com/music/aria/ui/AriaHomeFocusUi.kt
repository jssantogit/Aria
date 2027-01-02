package com.music.aria.ui

import com.music.aria.data.providers.MusicFeature

import androidx.compose.runtime.*
import com.music.aria.data.catalog.metadata.AriaGenrePageSession
import com.music.aria.data.catalog.metadata.AriaAuthorialGenreSession
import com.music.aria.data.catalog.metadata.AriaSignedAuthorialCatalog
import com.music.aria.data.catalog.metadata.AriaSignedPlaylistDescriptor
import com.music.aria.data.catalog.metadata.AriaSignedStationDescriptor
import com.music.aria.data.catalog.metadata.AriaPagedCursor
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

/** Home excludes Apple radio cards, including cached pages. Keep other providers and genres. */
internal fun homeWithoutAppleRadio(shelves: List<HomeShelf>): List<HomeShelf> =
    shelves.mapNotNull { shelf ->
        if (shelf.catalogRole != CatalogShelfRole.HOME_STATIONS) return@mapNotNull shelf
        val kept = shelf.items.filterNot {
            val id = it.browseId.orEmpty()
            id.startsWith("apple_music_web:") && id.substringAfter("apple_music_web:").substringAfter(':').startsWith("station:")
        }
        when {
            kept.isEmpty() -> null
            kept.size == shelf.items.size -> shelf
            else -> shelf.copy(items = kept)
        }
    }

/** Merge the existing native radio lane and the signed Aria station lane
 * without changing either card's action/identity, or reordering committed
 * visible station IDs on an independent provider continuation. */
internal fun ariaHomeStationKey(card:ShelfItem):String = card.browseId?:card.videoId.orEmpty()
internal fun mergeAriaHomeStations(base:List<HomeShelf>,own:List<ShelfItem>,prefix:List<String>):List<HomeShelf>{
    if(own.isEmpty())return base
    val role=CatalogShelfRole.HOME_STATIONS
    val native=base.filter{it.catalogRole==role}
    val combined=AriaSectionComposer.compose("stations",listOf(
        AriaSectionContribution("native-home",AriaContributionChannel.LIVE,native.flatMap{it.items}),
        AriaSectionContribution("signed-aria",AriaContributionChannel.INDEX,own)
    ),::ariaHomeStationKey)
    val keys=combined.associateBy(::ariaHomeStationKey)
    val seen=hashSetOf<String>()
    val ordered=prefix.mapNotNull{keys[it]}.filter{seen.add(ariaHomeStationKey(it))}+
        combined.filter{seen.add(ariaHomeStationKey(it))}
    val shelf=native.firstOrNull()?.copy(title="Estações",items=ordered)
        ?:HomeShelf("Estações",ordered,catalogRole=role)
    if(native.isEmpty())return base+shelf
    var emitted=false
    return base.mapNotNull{item->
        if(item.catalogRole!=role)item
        else if(!emitted){emitted=true;shelf}else null
    }
}

internal class AriaHomeFocusUiState(private val owner:AriaGenrePageSession?,val style:AriaHomeFocusStyle,private val scope:CoroutineScope){
    private val alive=AtomicBoolean(true)
    private var prepared=false
    private var signedOwner:AriaSignedAuthorialCatalog?=null
    private var signedSegment:String?=null
    private var signedDescriptors by mutableStateOf<List<AriaSignedPlaylistDescriptor>>(emptyList())
    private var signedCursor by mutableStateOf<AriaPagedCursor?>(null)
    private var signedTotal=0
    private var signedLimit by mutableIntStateOf(20)
    private var stationDescriptors by mutableStateOf<List<AriaSignedStationDescriptor>>(emptyList())
    private var stationCursor by mutableStateOf<AriaPagedCursor?>(null)
    private var stationTotal=0
    private var stationLimit by mutableIntStateOf(20)
    private var stationPrefix=emptyList<String>()
    private var modules by mutableStateOf<Map<CatalogShelfRole,AriaHomeFocusModule>>(emptyMap())
    private val prefixes=mutableMapOf<CatalogShelfRole,List<String>>()
    private var busy by mutableStateOf<Set<CatalogShelfRole>>(emptySet())
    val loading get()=busy.isNotEmpty()
    fun current()=alive.get()&&owner?.isCurrent()==true
    fun close(){alive.set(false);modules=emptyMap();prefixes.clear();busy=emptySet();signedOwner=null;signedDescriptors=emptyList();signedCursor=null;stationDescriptors=emptyList();stationCursor=null;stationPrefix=emptyList()}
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
        if(current()&&owner is AriaAuthorialGenreSession){
            val segment=owner.route(musicBrainzNativeGenreId(style.tag),canonicalMusicBrainzGenreLabel(style.tag)?:style.tag,"tracks")
                ?.removePrefix("genre/")?.substringBefore("/")
            val result=withContext(Dispatchers.IO){
                val source=owner.authorial()?:return@withContext null
                val page=segment?.let{source.playlists(it)}
                val stations=if(musicAllowed(MusicFeature.STATIONS))source.stations() else null
                Triple(source,page,stations)
            }
            if(current()&&result!=null){
                signedOwner=result.first;signedSegment=segment;signedDescriptors=result.second?.rows.orEmpty()
                signedCursor=result.second?.next;signedTotal=result.second?.total?:0
                stationDescriptors=result.third?.rows.orEmpty();stationCursor=result.third?.next
                stationTotal=result.third?.total?:0
            }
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
    fun authorialShelf():HomeShelf?{
        if(!current())return null
        val cards=if(signedOwner?.isCurrent()==true)signedDescriptors.take(signedLimit).map(::ariaSignedPlaylistCard)
            else authorialPlaylists().map{it.card}
        return cards.takeIf{it.isNotEmpty()}?.let{HomeShelf("Playlists",it,catalogRole=CatalogShelfRole.HOME_AUTHORIAL_PLAYLISTS)}
    }
    fun openAuthorial(card:ShelfItem):AriaAuthorialPlaylistHandle?{
        if(signedOwner?.isCurrent()==true){
            val source=signedOwner?:return null
            val d=signedDescriptors.take(signedLimit).singleOrNull{ariaSignedPlaylistCard(it)==card}?:return null
            return AriaSignedPlaylistPresentation(source,d).handle{current()&&signedOwner===source}
        }
        val selected=authorialPlaylists().singleOrNull{it.card==card}?:return null
        return AriaAuthorialPlaylistHandle(selected){current()}
    }
    fun stations(base:List<HomeShelf>):List<HomeShelf>{
        val cards=stationDescriptors.take(stationLimit).map(::ariaSignedStationCard)
            .takeIf{current()&&signedOwner?.isCurrent()==true}.orEmpty()
        return mergeAriaHomeStations(base,cards,stationPrefix)
    }
    fun commitStations(shelves:List<HomeShelf>){
        stationPrefix=shelves.filter{it.catalogRole==CatalogShelfRole.HOME_STATIONS}.flatMap{it.items}.map(::ariaHomeStationKey)
    }
    fun openStation(card:ShelfItem):AriaStationRequest?{
        if(!current()||signedOwner?.isCurrent()!=true)return null
        val d=stationDescriptors.take(stationLimit).singleOrNull{ariaSignedStationCard(it)==card}?:return null
        val segment=Regex("genre/([A-Za-z0-9_-]{1,512})/tracks").matchEntire(d.scope)?.groupValues?.get(1)?:return null
        return AriaStationRequest.Genre(segment,d)
    }
    fun hasMoreStations()=current()&&signedOwner?.isCurrent()==true&&
        (stationDescriptors.size>stationLimit||stationCursor!=null)
    fun nextStations(){
        val source=signedOwner?.takeIf{hasMoreStations()}?:return
        val role=CatalogShelfRole.HOME_STATIONS
        if(role in busy)return
        val target=ariaAdvanceVisibleLimit(stationLimit)
        busy=busy+role
        scope.launch{
            try{
                for(round in 0 until 3){
                    if(stationDescriptors.size>=target)break
                    val cursor=stationCursor?:break
                    val page=withContext(Dispatchers.IO){source.stations(cursor=cursor)}?:break
                    if(!current()||signedOwner!==source||stationCursor!=cursor)return@launch
                    val merged=stationDescriptors+page.rows
                    if(page.total!=stationTotal||merged.size>stationTotal||merged.map{it.id}.distinct().size!=merged.size||
                        ((page.next==null)!=(merged.size==stationTotal)))break
                    stationDescriptors=merged;stationCursor=page.next
                }
                if(current()&&signedOwner===source&&stationDescriptors.size>stationLimit)stationLimit=target
            }finally{busy=busy-role}
        }
    }
    fun commitVisible(shelf:HomeShelf?){
        val role=shelf?.catalogRole?:return
        if(current()&&role in modules)prefixes[role]=shelf.items.mapNotNull{it.browseId}
    }
    fun row(role:CatalogShelfRole,card:ShelfItem):CanonicalCatalogSearchRow? =
        if(current()&&card.browseId in prefixes[role].orEmpty())modules[role]?.eligible()?.rows?.firstOrNull{ariaPagedShelfCard(it)==card}else null
    fun hasMore(role:CatalogShelfRole,existing:List<HomeShelf>):Boolean{
        if(role==CatalogShelfRole.HOME_AUTHORIAL_PLAYLISTS)return current()&&signedOwner?.isCurrent()==true&&
            (signedDescriptors.size>signedLimit||signedCursor!=null)
        val m=modules[role]?.takeIf{current()}?:return false
        return ariaHomeHistoryCards(m.eligible(),existing,prefixes[role].orEmpty()).size>m.typed.visibleLimit||m.typed.next!=null
    }
    fun loadNext(role:CatalogShelfRole,existing:List<HomeShelf>){
        if(!current()||owner==null||role in busy)return
        if(role==CatalogShelfRole.HOME_AUTHORIAL_PLAYLISTS){
            val source=signedOwner?.takeIf{it.isCurrent()}?:return
            val segment=signedSegment?:return
            val target=ariaAdvanceVisibleLimit(signedLimit)
            busy=busy+role
            scope.launch{
                try{
                    for(round in 0 until 3){
                        if(signedDescriptors.size>=target)break
                        val cursor=signedCursor?:break
                        val page=withContext(Dispatchers.IO){source.playlists(segment,cursor)}?:break
                        if(!current()||signedOwner!==source||signedCursor!=cursor)return@launch
                        val merged=signedDescriptors+page.rows
                        if(page.total!=signedTotal||merged.map{it.id}.distinct().size!=merged.size||merged.size>signedTotal||
                            ((page.next==null)!=(merged.size==signedTotal)))break
                        signedDescriptors=merged;signedCursor=page.next
                    }
                    if(current()&&signedOwner===source&&signedDescriptors.size>signedLimit)signedLimit=target
                }finally{busy=busy-role}
            }
            return
        }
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
    val stations=com.music.aria.data.providers.ProviderRuntime.state?.collectAsState()?.value?.disabledMusicFeatures?.contains(MusicFeature.STATIONS)
    val state=remember(owner,style,stations){AriaHomeFocusUiState(owner,style,scope)}
    DisposableEffect(state){onDispose{state.close()}}
    LaunchedEffect(state,visible){if(visible)state.prepare()}
    return state
}
