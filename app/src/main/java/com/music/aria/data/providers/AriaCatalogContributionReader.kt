package com.music.aria.data.providers

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** One catalog request, independently scoped native contributions. No global
 * winner, no unverified cross-provider merge, and no borrowing of cursors.
 * Reuse the existing strict native reader per source so unrelated revocation
 * does not invalidate a sibling's in-flight read. */
internal class AriaCatalogContributionReader(
    private val currentGate:()->ProviderPolicyGate?,
    adapters:Collection<CatalogSearchAdapter>,
) {
    private val registered=adapters.associateBy{it.key}.also {
        require(it.size==adapters.size)
    }
    fun eligible(kind:CatalogSearchKind):List<ProviderKey> =
        orderedCatalogSearchAdapters(currentGate(),kind,registered.values).map{it.key}

    suspend fun read(provider:ProviderKey,request:CatalogSearchRequest):ProviderCallResult<CatalogSearchPage> {
        val gate=currentGate() ?: return ProviderCallResult.Denied
        val source=registered[provider] ?: return ProviderCallResult.Denied
        val result=CatalogSearchAdapterReader(gate,listOf(source)).read(provider,request)
        if(currentGate()!==gate)return ProviderCallResult.Stale
        return result
    }

    /** First page only; each successful page advertises its own continuation.
     * Failures are returned separately and never suppress a valid sibling. */
    suspend fun first(request:CatalogSearchRequest):Map<ProviderKey,ProviderCallResult<CatalogSearchPage>> = coroutineScope {
        require(request.page==1&&request.continuation==null)
        eligible(request.kind).map { provider ->
            async { provider to read(provider,request) }
        }.awaitAll().toMap()
    }
}
