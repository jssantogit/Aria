package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.*

/** Small positive-only cache for identical typed source observations.
 * A result never outlives its exact provider capability lease; no denied,
 * empty, partial or stale result is retained. */
internal class AriaReferenceCandidateMemo(
    private val now:()->Long={System.currentTimeMillis()},
    private val ttl:Long=5*60_000L,
) {
    data class Key(val provider:ProviderKey,val kind:CatalogSearchKind,val query:String,val storefront:String)
    data class Entry(val lease:ProviderReadLease,val rows:List<CatalogSearchItem>,val at:Long)
    private val entries=LinkedHashMap<Key,Entry>(64,.75f,true)
    @Synchronized fun get(key:Key):Entry?{
        val row=entries[key]?:return null
        if(!row.lease.isCurrent()||now()-row.at !in 0..ttl){entries.remove(key);return null}
        return row
    }
    @Synchronized fun remember(key:Key,lease:ProviderReadLease,rows:List<CatalogSearchItem>){
        if(!lease.isCurrent()||rows.isEmpty()||rows.any{it.identity.provider!=key.provider||it.identity.kind!=key.kind||
            it.identity.storefront?.let{market->market!=key.storefront}==true})return
        entries[key]=Entry(lease,rows.toList(),now())
        while(entries.size>96)entries.remove(entries.keys.first())
    }
}
