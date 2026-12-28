package com.music.aria.ui

import androidx.compose.runtime.*
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

internal class AriaHomePeriodUiState(private val origin:AriaGenrePageSession?){
    private val alive=AtomicBoolean(true)
    private var source:AriaSignedAuthorialCatalog?=null
    private var descriptors by mutableStateOf<List<AriaSignedPlaylistDescriptor>>(emptyList())
    private var yearsVisible by mutableIntStateOf(20)
    private var decadesVisible by mutableIntStateOf(20)
    var loading by mutableStateOf(false);private set
    fun current()=alive.get()&&origin?.isCurrent()==true&&source?.isCurrent()==true
    fun close(){alive.set(false);source=null;descriptors=emptyList()}
    suspend fun prepare(){
        if(!alive.get()||loading||current()||origin !is AriaAuthorialGenreSession)return
        loading=true
        try{
            val result=withContext(Dispatchers.IO){
                val s=origin.authorial()?:return@withContext null
                var cursor:AriaPagedCursor?=null
                var total:Int?=null
                val rows=mutableListOf<AriaSignedPlaylistDescriptor>()
                // All period descriptors are bounded by 127 calendar years
                // and 13 decades. Members remain strictly on demand.
                for(i in 0 until 3){
                    val p=s.globalPlaylists(cursor)?:return@withContext null
                    if(p.total !in 1..140||total!=null&&p.total!=total)return@withContext null
                    total=p.total;rows+=p.rows
                    if(rows.size>p.total||rows.map{it.id}.distinct().size!=rows.size)return@withContext null
                    cursor=p.next
                    if(cursor==null)break
                }
                if(cursor!=null||rows.size!=total||!s.isCurrent())null else s to rows.toList()
            }?:return
            if(!alive.get()||!result.first.isCurrent())return
            source=result.first;descriptors=result.second
        }finally{loading=false}
    }
    private fun rows(role:CatalogShelfRole)=if(!current())emptyList()else descriptors.filter{
        when(role){
            CatalogShelfRole.HOME_AUTHORIAL_YEARS->it.recipe=="global_year"
            CatalogShelfRole.HOME_AUTHORIAL_DECADES->it.recipe=="global_decade"
            else->false
        }
    }.sortedByDescending{it.scope.substringAfterLast(':').toIntOrNull()}
    private fun limit(role:CatalogShelfRole)=if(role==CatalogShelfRole.HOME_AUTHORIAL_YEARS)yearsVisible else decadesVisible
    fun shelf(role:CatalogShelfRole):HomeShelf?{
        val rows=rows(role).take(limit(role))
        if(rows.isEmpty())return null
        val title=if(role==CatalogShelfRole.HOME_AUTHORIAL_YEARS)"Ano a ano" else "Por décadas"
        return HomeShelf(title,rows.map(::ariaSignedPlaylistCard),catalogRole=role)
    }
    fun hasMore(role:CatalogShelfRole)=rows(role).size>limit(role)
    fun next(role:CatalogShelfRole){
        if(!hasMore(role))return
        when(role){
            CatalogShelfRole.HOME_AUTHORIAL_YEARS->yearsVisible=ariaAdvanceVisibleLimit(yearsVisible)
            CatalogShelfRole.HOME_AUTHORIAL_DECADES->decadesVisible=ariaAdvanceVisibleLimit(decadesVisible)
            else->Unit
        }
    }
    fun open(item:ShelfItem):AriaAuthorialPlaylistHandle?{
        val s=source?.takeIf{current()}?:return null
        val visible=rows(CatalogShelfRole.HOME_AUTHORIAL_YEARS).take(yearsVisible)+rows(CatalogShelfRole.HOME_AUTHORIAL_DECADES).take(decadesVisible)
        val d=visible.singleOrNull{ariaSignedPlaylistCard(it)==item}?:return null
        return AriaSignedPlaylistPresentation(s,d).handle{current()&&source===s}
    }
}
@Composable internal fun rememberAriaHomePeriods(origin:AriaGenrePageSession?,visible:Boolean):AriaHomePeriodUiState{
    val state=remember(origin){AriaHomePeriodUiState(origin)}
    DisposableEffect(state){onDispose{state.close()}}
    LaunchedEffect(state,visible){if(visible)state.prepare()}
    return state
}
