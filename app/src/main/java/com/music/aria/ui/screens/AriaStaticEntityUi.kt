package com.music.aria.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Text
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.*
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.ui.ARIA_VISIBLE_PAGE_SIZE
import com.music.aria.ui.ariaAdvanceVisibleLimit
import com.music.aria.ui.ariaPagedShelfCard
import com.music.aria.ui.acquireMusicBrainzIndexGenreDiscoveryLease
import com.music.aria.ui.components.CoverPlaceholder
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.theme.ArtworkPalette
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal const val ARIA_ENTITY_DISCOGRAPHY="aria-entity:discography"
private val ariaTypedReleaseShelves=linkedMapOf("aria-entity:albums" to "Álbuns","aria-entity:singles" to "Singles e EPs","aria-entity:other" to "Outros lançamentos")
internal fun ariaEntityTypedMarker(kind:String?)=when(kind?.trim()?.lowercase(java.util.Locale.ROOT)){
    "album"->"aria-entity:albums"
    "single","ep"->"aria-entity:singles"
    else->"aria-entity:other"
}
private fun JsonObject.text(k:String)=(get(k) as? JsonPrimitive)?.takeIf{it.isString}?.content
private fun JsonObject.num(k:String)=(get(k) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull
private fun validUuid(v:String)=try{UUID.fromString(v).toString()==v}catch(_:Exception){false}
internal data class AriaEntitySubject(val namespace:String,val id:String,val sections:List<String>)
internal fun ariaEntitySubject(route:String):AriaEntitySubject?{
    val p=route.split(':');if(p.size!=3||p[0]!="catalog"||!validUuid(p[2]))return null
    val (ns,sections)=when(p[1]){
        "ARTIST"->"musicbrainz_artist" to listOf("artist_release_groups","artist_recordings")
        "RELEASE_GROUP"->"musicbrainz_release_group" to listOf("group_editions")
        "RELEASE"->"musicbrainz_release" to listOf("edition_tracks")
        else->return null
    }
    return AriaEntitySubject(ns,p[2],sections)
}
internal data class AriaEntityItem(val key:String,val title:String,val credit:String?,val row:CanonicalCatalogSearchRow?)
internal fun ariaEntityItem(subject:AriaEntitySubject,section:String,r:JsonObject):AriaEntityItem?{
    val id=r["identity"] as? JsonObject?:return null
    val title=r.text("title")?.takeIf{it.isNotBlank()}?:return null
    val credit=r.text("credit")
    val duration=r.num("duration_ms")?.takeIf{it>0}
    if(section=="edition_tracks"){
        if(id.text("namespace")!="musicbrainz_edition_track_occurrence"||id.text("edition_id")!=subject.id)return null
        val trackId=id.text("track_id")?.takeIf{it.isNotBlank()}?:return null
        val snapshot=id.text("source_snapshot")?.takeIf{it.isNotBlank()}?:return null
        // An edition-local numeric Track ID is not a Recording or Track MBID.
        // Preserve each occurrence and never grant playback to an unlinked row.
        val mbid=r.text("base_recording_mbid")?.takeIf(::validUuid)
        val row=mbid?.let{CanonicalCatalogSearchRow(it,CanonicalSearchKind.RECORDING,title,credit,durationMs=duration,recordingTitle=title)}
        return AriaEntityItem("$snapshot:$trackId",title,credit,row)
    }
    val (ns,kind)=when(section){
        "artist_release_groups"->"musicbrainz_release_group" to CanonicalSearchKind.RELEASE_GROUP
        "artist_recordings"->"musicbrainz_recording" to CanonicalSearchKind.RECORDING
        "group_editions"->"musicbrainz_release" to CanonicalSearchKind.RELEASE
        else->return null
    }
    if(id.text("namespace")!=ns)return null
    val mbid=id.text("id")?.takeIf(::validUuid)?:return null
    val year=r.num("first_year")?.takeIf{it in 1..9999}?.toString()?.padStart(4,'0')
    val row=CanonicalCatalogSearchRow(mbid,kind,title,credit,releaseDate=year,releaseKind=r.text("primary_type"),durationMs=duration,
        artistScopeMbid=subject.id.takeIf{subject.namespace=="musicbrainz_artist"},
        coverGroupMbid=subject.id.takeIf{section=="group_editions"})
    return AriaEntityItem(mbid,title,credit,row)
}
internal data class AriaEntityBuffer(val section:String,val items:List<AriaEntityItem>,val cursor:AriaPagedCursor?,val total:Int,val limit:Int=ARIA_VISIBLE_PAGE_SIZE){
    val visible get()=items.take(limit)
    val hasMore get()=items.size>limit||cursor!=null
}
internal fun ariaEntityAppend(old:AriaEntityBuffer?,section:String,subject:AriaEntitySubject,page:AriaPagedCatalogPage):AriaEntityBuffer?{
    if(old!=null&&(old.section!=section||old.total!=page.total))return null
    val parsed=page.rows.map{ariaEntityItem(subject,section,it)?:return null}
    val combined=old?.items.orEmpty()+parsed
    if(combined.distinctBy{it.key}.size!=combined.size||combined.size>page.total||page.next==null&&combined.size!=page.total)return null
    return AriaEntityBuffer(section,combined,page.next,page.total,old?.limit?:ARIA_VISIBLE_PAGE_SIZE)
}
internal class AriaStaticEntityState(private val subject:AriaEntitySubject?,private val scope:CoroutineScope){
    private val alive=AtomicBoolean(true)
    private var session:AriaStaticMetadataSession?=null
    private var modules by mutableStateOf<Map<String,AriaEntityBuffer>>(emptyMap())
    private var busy by mutableStateOf<Set<String>>(emptySet())
    private var typedLimits by mutableStateOf<Map<String,Int>>(emptyMap())
    private fun current()=alive.get()&&session?.isCurrent()==true
    fun close(){alive.set(false);session=null;modules=emptyMap();busy=emptySet();typedLimits=emptyMap()}
    fun module(section:String)=modules[section]?.takeIf{current()}
    fun loading(section:String)=section in busy
    suspend fun prepare(){
        val s=subject?:return
        val owner=ProviderRuntime.gateOrNull()?:return
        val lease=acquireMusicBrainzIndexGenreDiscoveryLease(owner)?:return
        fun permitted()=alive.get()&&lease.isCurrent()&&ProviderRuntime.gateOrNull()===owner
        val cfg=MusicBrainzIndexAndroidRuntime.current()?:return
        val selected=withContext(Dispatchers.IO){cfg.prepareStaticMetadata(::permitted)}?:return
        if(!permitted())return;session=selected
        for(section in s.sections){
            val p=withContext(Dispatchers.IO){selected.entity(s.namespace,s.id,section)}?:continue
            if(!current())return
            val m=ariaEntityAppend(null,section,s,p)?:continue
            if(m.items.isNotEmpty())modules=modules+(section to m)
        }
    }
    fun next(section:String){
        val s=subject?:return;val selected=session?:return;val old=module(section)?:return
        if(!old.hasMore||section in busy)return
        val limit=ariaAdvanceVisibleLimit(old.limit)
        val cursor=old.cursor
        if(cursor==null||old.items.size>=limit){modules=modules+(section to old.copy(limit=limit));return}
        fetch(section,old,limit,cursor,selected,s)
    }
    private fun fetch(section:String,old:AriaEntityBuffer,limit:Int,cursor:AriaPagedCursor,selected:AriaStaticMetadataSession,s:AriaEntitySubject){
        if(section in busy)return
        busy=busy+section
        scope.launch{
            try{
                val p=withContext(Dispatchers.IO){selected.entity(s.namespace,s.id,section,cursor)}?:return@launch
                if(!current()||session!==selected||modules[section]!=old)return@launch
                val m=ariaEntityAppend(old,section,s,p)?:return@launch
                modules=modules+(section to m.copy(limit=limit))
            }finally{busy=busy-section}
        }
    }
    private fun typedCards(page:DetailPage,marker:String,m:AriaEntityBuffer):List<ShelfItem>{
        val title=ariaTypedReleaseShelves[marker]?:return emptyList()
        val native=page.sections.firstOrNull{it.title==title}?.items.orEmpty()
        val indexed=m.items.mapNotNull{it.row?.takeIf{r->ariaEntityTypedMarker(r.releaseKind)==marker}?.let(::ariaPagedShelfCard)}
        return (native+indexed).distinctBy{it.browseId?:it.title+"\u0000"+it.subtitle}
    }
    private fun typedLimit(marker:String)=typedLimits[marker]?:ARIA_VISIBLE_PAGE_SIZE
    fun augment(page:DetailPage):DetailPage{
        val m=module("artist_release_groups")?:return page
        val releases=m.visible.mapNotNull{it.row?.let(::ariaPagedShelfCard)}
        if(releases.isEmpty())return page
        val base=page.sections.toMutableList()
        for((marker,title) in ariaTypedReleaseShelves){
            val cards=typedCards(page,marker,m)
            if(cards.isEmpty())continue
            val i=base.indexOfFirst{it.title==title}
            val shelf=if(i>=0)base[i].copy(items=cards.take(typedLimit(marker)),moreBrowseId=marker)
                else HomeShelf(title,cards.take(typedLimit(marker)),moreBrowseId=marker)
            if(i>=0)base[i]=shelf else base+=shelf
        }
        val shelf=HomeShelf("Discografia completa",releases,moreBrowseId=ARIA_ENTITY_DISCOGRAPHY)
        return page.copy(sections=base.filterNot{it.moreBrowseId==ARIA_ENTITY_DISCOGRAPHY}+shelf)
    }
    fun selectedRelease(browseId:String):CanonicalCatalogSearchRow?=
        module("artist_release_groups")?.items?.mapNotNull{it.row}?.firstOrNull{ariaPagedShelfCard(it).browseId==browseId}
    fun canContinueShelf(shelf:HomeShelf?,page:DetailPage):Boolean{
        val m=module("artist_release_groups")?:return false
        val marker=shelf?.moreBrowseId?:return false
        return if(marker==ARIA_ENTITY_DISCOGRAPHY)m.hasMore else marker in ariaTypedReleaseShelves&&
            (typedCards(page,marker,m).size>typedLimit(marker)||m.cursor!=null)
    }
    fun nextReleaseShelf(shelf:HomeShelf?,page:DetailPage){
        val marker=shelf?.moreBrowseId?:return
        if(marker==ARIA_ENTITY_DISCOGRAPHY){next("artist_release_groups");return}
        if(!canContinueShelf(shelf,page)||loading("artist_release_groups"))return
        val m=module("artist_release_groups")?:return
        val nextLimit=ariaAdvanceVisibleLimit(typedLimit(marker))
        typedLimits=typedLimits+(marker to nextLimit)
        val cursor=m.cursor?:return
        if(typedCards(page,marker,m).size>=nextLimit)return
        val s=subject?:return;val selected=session?:return
        fetch("artist_release_groups",m,m.limit,cursor,selected,s)
    }
    fun footerSection(hasLiveTracks:Boolean):String?=when(subject?.namespace){
        "musicbrainz_artist"->"artist_recordings"
        "musicbrainz_release_group"->"group_editions"
        "musicbrainz_release"->"edition_tracks".takeUnless{hasLiveTracks}
        else->null
    }?.takeIf{module(it)?.items?.isNotEmpty()==true}
}
@Composable
internal fun rememberAriaStaticEntityUi(route:String,visible:Boolean,listState:LazyListState,shelf:HomeShelf?,hasLiveTracks:Boolean,searching:Boolean):AriaStaticEntityState{
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val credentialRevision=AriaIndexCredentialVault.changes.collectAsStateWithLifecycle().value
    val scope=rememberCoroutineScope()
    val state=remember(route,visible,policy,credentialRevision){AriaStaticEntityState(ariaEntitySubject(route)?.takeIf{visible},scope)}
    DisposableEffect(state){onDispose{state.close()}}
    LaunchedEffect(state,visible){if(visible)state.prepare()}
    val section=state.footerSection(hasLiveTracks)
    val buffer=section?.let(state::module)
    val loading=section?.let(state::loading)==true
    LaunchedEffect(state,section,buffer?.visible?.size,buffer?.hasMore,loading,shelf,searching){
        if(section!=null&&buffer?.hasMore==true&&!loading&&shelf==null&&!searching){
            snapshotFlow{val info=listState.layoutInfo;listState.isScrollInProgress&&info.totalItemsCount>0&&(info.visibleItemsInfo.lastOrNull()?.index?:-1)>=info.totalItemsCount-1}.first{it}
            state.next(section)
        }
    }
    return state
}
/** The native detail list owns its scroll/typography; these are source-index
 * metadata rows, distinct from public popularity ranking and never fake Songs. */
internal fun LazyListScope.ariaStaticEntityFooter(state:AriaStaticEntityState,hasLiveTracks:Boolean,palette:ArtworkPalette,
    onOpen:(CanonicalCatalogSearchRow)->Unit,onHold:(CanonicalCatalogSearchRow)->Unit){
    val section=state.footerSection(hasLiveTracks)?:return
    val m=state.module(section)?:return
    val heading=when(section){"artist_recordings"->"Faixas do catálogo";"group_editions"->"Edições oficiais";else->"Faixas desta edição"}
    item(key="aria-entity-heading:$section"){Text(heading,modifier=Modifier.padding(horizontal=PAGE_GUTTER,vertical=12.dp),color=palette.onBackground,style=androidx.compose.material3.MaterialTheme.typography.titleLarge)}
    items(m.visible,key={"aria-entity:$section:"+it.key}){item->
        NativeArtistInformationalTrackRow(
            title=item.title,subtitle=item.credit,palette=palette,
            onClick=item.row?.let{r->{onOpen(r)}},
            onLongPress=item.row?.let{r->{onHold(r)}},
            modifier=Modifier.padding(horizontal=PAGE_GUTTER),
            leading={Box(Modifier.size(52.dp).clip(RoundedCornerShape(7.dp)).background(palette.onBackground.copy(alpha=.08f))){CoverPlaceholder(Icons.Rounded.MusicNote,Modifier.fillMaxSize())}},
        )
    }
    if(state.loading(section))item(key="aria-entity-more:$section"){
        Box(Modifier.fillMaxWidth().padding(12.dp),contentAlignment=androidx.compose.ui.Alignment.Center){
            CircularProgressIndicator(modifier=Modifier.size(20.dp),strokeWidth=2.dp)
        }
    }
}
