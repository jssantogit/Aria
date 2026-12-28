package com.music.aria

import com.music.aria.data.providers.*
import com.music.aria.ui.AriaContributionUiSession
import com.music.aria.ui.AriaNativeDetailSource
import com.music.aria.ui.AriaNativeDetailRoute
import com.music.aria.ui.AriaNativeDetailSnapshot
import com.music.aria.ui.AriaNativeDetailCursor
import com.music.aria.ui.AriaNativeDetailChunk
import com.music.aria.data.model.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

class AriaContributionUiSessionTest {
    private val y=BuiltInProviderKeys.YOUTUBE_MUSIC
    private val s=BuiltInProviderKeys.SPOTIFY
    private fun policy(enabled:Set<ProviderKey>)=ProviderCapabilityPolicy(
        listOf(y,s).map{ProviderDescriptor(it,setOf(ProviderCapability.CATALOG_SEARCH),ProviderReadiness.READY)},
        mapOf(ProviderCapability.CATALOG_SEARCH to listOf(y,s).mapIndexed{i,k->ProviderChoice(k,k in enabled,i)}))
    private fun adapter(provider:ProviderKey,count:MutableMap<ProviderKey,Int>)=object:CatalogSearchAdapter{
        override val key=provider
        override val kinds=setOf(CatalogSearchKind.TRACK)
        override suspend fun search(request:CatalogSearchRequest):ProviderCallResult<CatalogSearchPage>{
            count[provider]=(count[provider]?:0)+1
            val market=if(provider==y)"br" else null
            val id=if(provider==y)"song${request.page}" else (if(request.page==1)"a" else "b").repeat(22)
            val item=CatalogSearchItem(CatalogNativeIdentity(provider,request.kind,id,market),"Same title","Artist")
            return ProviderCallResult.Success(CatalogSearchPage(provider,ProviderCapability.CATALOG_SEARCH,market,
                request.kind,listOf(item),request.page,request.page==1,false,
                if(request.page==1)CatalogSearchContinuation(provider,request.kind,request.query,request.storefront,2,20,"cursor") else null))
        }
    }
    @Test fun committedResultsPreserveActionsAndRevocationRemovesOnlyItsSource()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val calls=mutableMapOf<ProviderKey,Int>()
        val ui=AriaContributionUiSession(this,{gate},{listOf(adapter(y,calls),adapter(s,calls))})
        assertTrue(calls.isEmpty())
        ui.start("Example",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertEquals(2,ui.search.value.rows.size)
        val yrow=ui.search.value.rows.single{it.identity.provider==y}
        val skey=ui.cardKey(ui.search.value.rows.single{it.identity.provider==s})!!
        ui.open(ui.cardKey(yrow)!!)
        val detail=ui.detail.value!!.snapshot!!
        assertEquals(BrowseType.OTHER,detail.page.type)
        assertEquals(emptyList<Song>(),(detail.page.songs as UiState.Success).data)
        assertFalse(detail.tracks.single().hasAudioPreview)
        gate.replace(policy(setOf(s)))
        ui.start("Example",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertEquals(listOf(s),ui.search.value.rows.map{it.identity.provider})
        assertNull(ui.detail.value)
        ui.open(ui.cardKey(yrow)!!);assertNull(ui.detail.value)
        ui.open(skey);assertNotNull(ui.detail.value)
        ui.backDetail();assertNull(ui.detail.value)
        ui.more();advanceUntilIdle()
        assertEquals(2,ui.search.value.rows.size)
        assertEquals(1,calls[y]);assertEquals(2,calls[s])
    }
    @Test fun editorialDetailUsesCurrentExactCardAndSurvivesInactiveSearchOnlyOnItsOrigin()=runTest{
        fun policy(allowed:Boolean)=ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(y,setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY)),
            mapOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(ProviderChoice(y,allowed,0))))
        val gate=ProviderPolicyGate(policy(true))
        val card=ShelfItem("Album","Artist",null,null,"youtube_music:br:album:MPREb_proof")
        var calls=0
        val source=object:AriaNativeDetailSource{
            override val provider=y
            override suspend fun first(route:AriaNativeDetailRoute):ProviderCallResult<AriaNativeDetailSnapshot>{
                calls++
                return ProviderCallResult.Success(AriaNativeDetailSnapshot(route,
                    DetailPage(browseId=route.key,title="Album",subtitle="Artist",thumbnailUrl=null,
                        songs=UiState.Success(emptyList()),type=BrowseType.ALBUM),emptyList()))
            }
            override suspend fun next(cursor:AriaNativeDetailCursor):ProviderCallResult<AriaNativeDetailChunk> =
                ProviderCallResult.Denied
        }
        val ui=AriaContributionUiSession(this,{gate},{emptyList()},{listOf(source)})
        ui.openEditorial(card,"home"){false};advanceUntilIdle()
        assertNull(ui.detail.value);assertEquals(0,calls)
        ui.openEditorial(card,"home"){it==card};advanceUntilIdle()
        assertEquals("home",ui.detail.value?.origin)
        assertEquals(card.browseId,ui.detail.value?.snapshot?.route?.key)
        ui.leaveSearch("home");assertNotNull(ui.detail.value)
        ui.leaveSearch("genre:rock");assertNull(ui.detail.value)
        ui.openEditorial(card,"genre:rock"){it==card};advanceUntilIdle()
        assertEquals("genre:rock",ui.detail.value?.origin)
        gate.replace(policy(false));ui.leaveSearch("genre:rock")
        assertNull(ui.detail.value)
        assertEquals(2,calls)
    }

}
