package com.music.aria

import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AriaCatalogContributionReaderTest {
    private val ytm=BuiltInProviderKeys.YOUTUBE_MUSIC
    private val spotify=BuiltInProviderKeys.SPOTIFY
    private val kind=CatalogSearchKind.TRACK
    private val request=CatalogSearchRequest(kind,"Same title",limit=20)
    private fun policy(enabled:Set<ProviderKey>)=ProviderCapabilityPolicy(
        listOf(ytm,spotify).map{ProviderDescriptor(it,setOf(ProviderCapability.CATALOG_SEARCH),ProviderReadiness.READY)},
        mapOf(ProviderCapability.CATALOG_SEARCH to listOf(ytm,spotify).mapIndexed{i,k->ProviderChoice(k,k in enabled,i)}))
    private fun page(key:ProviderKey,r:CatalogSearchRequest)=CatalogSearchPage(
        key,ProviderCapability.CATALOG_SEARCH,"br",r.kind,
        listOf(CatalogSearchItem(CatalogNativeIdentity(key,r.kind,"same-id-${r.page}","br"),"Same title")),
        r.page,r.page==1,false, if(r.page==1) CatalogSearchContinuation(key,r.kind,r.query,r.storefront,2,r.limit,"next-${key.providerId}") else null,
    )
    private fun adapter(key:ProviderKey,read:suspend(CatalogSearchRequest)->ProviderCallResult<CatalogSearchPage>)=object:CatalogSearchAdapter{
        override val key=key
        override val kinds=setOf(kind)
        override suspend fun search(request:CatalogSearchRequest)=read(request)
    }
    @Test fun bothAdmittedSourcesContributeAndOwnTheirContinuations()=runBlocking{
        val gate=ProviderPolicyGate(policy(setOf(ytm,spotify)))
        val reader=AriaCatalogContributionReader({gate},listOf(
            adapter(ytm){ProviderCallResult.Success(page(ytm,it))},
            adapter(spotify){ProviderCallResult.Success(page(spotify,it))}
        ))
        val first=reader.first(request)
        val a=(first.getValue(ytm) as ProviderCallResult.Success).value
        val b=(first.getValue(spotify) as ProviderCallResult.Success).value
        assertEquals(2,first.size)
        assertNotEquals(a.items.single().identity,b.items.single().identity)
        assertTrue(reader.read(spotify,request.copy(page=2,continuation=a.continuation)) is ProviderCallResult.Failed)
        assertTrue(reader.read(ytm,request.copy(page=2,continuation=a.continuation)) is ProviderCallResult.Success)
        gate.replace(policy(setOf(ytm)))
        assertEquals(ProviderCallResult.Denied,reader.read(spotify,request))
    }
    @Test fun failureAndSiblingRevocationDoNotPoisonAnAdmittedContribution()=runBlocking{
        val gate=ProviderPolicyGate(policy(setOf(ytm,spotify)))
        val reader=AriaCatalogContributionReader({gate},listOf(
            adapter(ytm){gate.replace(policy(setOf(ytm)));ProviderCallResult.Success(page(ytm,it))},
            adapter(spotify){ProviderCallResult.Failed(IllegalStateException("unavailable"))}
        ))
        assertTrue(reader.read(ytm,request) is ProviderCallResult.Success)
        assertEquals(ProviderCallResult.Denied,reader.read(spotify,request))
    }
}
