package com.music.aria

import com.music.aria.data.providers.*
import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.AriaReferenceCatalog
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
        listOf(y,s).map{ProviderDescriptor(it,setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY)},
        listOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY).associateWith{
            listOf(y,s).mapIndexed{i,k->ProviderChoice(k,k in enabled,i)}})
    private fun adapter(provider:ProviderKey,count:MutableMap<ProviderKey,Int>)=object:CatalogSearchAdapter{
        override val key=provider
        override val kinds=setOf(CatalogSearchKind.TRACK)
        override suspend fun search(request:CatalogSearchRequest):ProviderCallResult<CatalogSearchPage>{
            count[provider]=(count[provider]?:0)+1
            val market=if(provider==y)"br" else null
            val id=if(provider==y)"song${request.page}" else (if(request.page==1)"a" else "b").repeat(22)
            val item=CatalogSearchItem(CatalogNativeIdentity(provider,request.kind,id,market),if(request.page==1)"Same title" else "Song two","Artist",
                artistNativeId=if(provider==y)"UCartist" else "z".repeat(22))
            return ProviderCallResult.Success(CatalogSearchPage(provider,ProviderCapability.CATALOG_SEARCH,market,
                request.kind,listOf(item),request.page,request.page==1,false,
                if(request.page==1)CatalogSearchContinuation(provider,request.kind,request.query,request.storefront,2,20,"cursor") else null))
        }
    }
    private fun proofArtist(catalog:AriaReferenceCatalog,id:String,youtube:Boolean)=DirectReferenceArtist(catalog,id,"Artist",
        listOf("First","Second").mapIndexed{index,title->
            val firstId=if(youtube)"song${index+1}" else (if(index==0)"a" else "b").repeat(22)
            DirectReferenceEdition(catalog,"$id-edition-$index",id,title,2025,true,setOf(id),listOf(
                DirectReferenceTrack(firstId,if(index==0)"Same title" else "Song two",180000,1,setOf(id)),
                DirectReferenceTrack("$id-extra-$index","Another $index",190000,2,setOf(id))))
        })
    private val evidenceFactory:(ProviderPolicyGate)->AriaReferenceSearchEvidence={
        AriaReferenceSearchEvidence{_,_->
            val pairs=matchDirectReferenceArtists(listOf(
                proofArtist(AriaReferenceCatalog.YOUTUBE_MUSIC,"UCartist",true),
                proofArtist(AriaReferenceCatalog.SPOTIFY,"z".repeat(22),false)))
            AriaReferenceSearchProof{pairs}
        }
    }
    @Test fun committedResultsCollapseVerifiedIdentitiesAndRevocationRemovesUnconfirmed()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val calls=mutableMapOf<ProviderKey,Int>()
        val ui=AriaContributionUiSession(this,{gate},{listOf(adapter(y,calls),adapter(s,calls))},
            evidenceFactory=evidenceFactory)
        assertTrue(calls.isEmpty())
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertEquals(1,ui.search.value.rows.size)
        val row=ui.search.value.rows.single()
        val key=ui.cardKey(row)!!
        ui.open(key)
        val detail=ui.detail.value!!.snapshot!!
        assertEquals(BrowseType.OTHER,detail.page.type)
        assertEquals(emptyList<Song>(),(detail.page.songs as UiState.Success).data)
        assertFalse(detail.tracks.single().hasAudioPreview)
        ui.backDetail()
        ui.more();advanceUntilIdle()
        assertEquals(2,ui.search.value.rows.size)
        assertEquals("Same title",ui.search.value.rows.first().title)
        ui.open(key);assertNotNull(ui.detail.value)
        gate.replace(policy(setOf(s)))
        // Revocation of one of two corroborating sources invalidates the
        // public row even if the representative source remains enabled.
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertTrue(ui.search.value.rows.isEmpty())
        assertNull(ui.detail.value)
        ui.open(key);assertNull(ui.detail.value)
    }
    @Test fun identicalRawRowsWithoutProofNeverAppear()=runTest{
        val gate=ProviderPolicyGate(policy(setOf(y,s)))
        val calls=mutableMapOf<ProviderKey,Int>()
        val ui=AriaContributionUiSession(this,{gate},{listOf(adapter(y,calls),adapter(s,calls))},
            evidenceFactory={AriaReferenceSearchEvidence{_,_->AriaReferenceSearchProof{emptyList()}}})
        ui.start("Artist",setOf(CatalogSearchKind.TRACK));advanceUntilIdle()
        assertEquals(2,calls.values.sum())
        assertTrue(ui.search.value.rows.isEmpty())
        assertTrue(ui.visibleVerifiedRows().isEmpty())
        ui.open("spotify:track:"+"a".repeat(22));assertNull(ui.detail.value)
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
