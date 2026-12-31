package com.music.aria

import com.music.aria.data.providers.*
import com.music.aria.data.catalog.metadata.AriaReferenceCandidateMemo
import org.junit.Assert.*
import org.junit.Test
class AriaReferenceCandidateMemoTest{
    @Test fun cacheIsPositiveExactAndRevocable(){
        val provider=BuiltInProviderKeys.SPOTIFY
        val cap=ProviderCapability.CATALOG_SEARCH
        fun policy(enabled:Boolean)=ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(provider,setOf(cap),ProviderReadiness.READY)),
            mapOf(cap to listOf(ProviderChoice(provider,enabled,0))))
        val gate=ProviderPolicyGate(policy(true))
        var now=10L
        val memo=AriaReferenceCandidateMemo({now},100)
        val key=AriaReferenceCandidateMemo.Key(provider,CatalogSearchKind.ARTIST,"Artist","br")
        val item=CatalogSearchItem(CatalogNativeIdentity(provider,CatalogSearchKind.ARTIST,"a".repeat(22),null),"Artist")
        val lease=ProviderReadLease.acquire(gate,listOf(cap to provider))!!
        memo.remember(key,lease,emptyList());assertNull(memo.get(key))
        memo.remember(key,lease,listOf(item.copy(identity=item.identity.copy(kind=CatalogSearchKind.TRACK))))
        assertNull(memo.get(key))
        memo.remember(key,lease,listOf(item));assertEquals(listOf(item),memo.get(key)?.rows)
        assertNull(memo.get(key.copy(query="Other")))
        assertNull(memo.get(key.copy(storefront="us")))
        now=111;assertNull(memo.get(key))
        now=120;memo.remember(key,lease,listOf(item))
        gate.replace(policy(false));gate.replace(policy(true))
        assertNull(memo.get(key))
        val replacement=ProviderReadLease.acquire(gate,listOf(cap to provider))!!
        memo.remember(key,replacement,listOf(item));assertNotNull(memo.get(key))
    }
}
