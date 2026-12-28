package com.music.aria.data.catalog.provider.spotify

import com.music.aria.data.providers.*

/** Metadata search only. Each kind consumes its own physical offset, never
 * the mixed search cursor. An account market is not inferred from a request. */
internal class SpotifyCatalogSearchAdapter(
    private val load: suspend (Query) -> Outcome,
) : CatalogSearchAdapter {
    override val key=BuiltInProviderKeys.SPOTIFY
    override val kinds=CatalogSearchKind.entries.toSet()

    override suspend fun search(request:CatalogSearchRequest):ProviderCallResult<CatalogSearchPage> {
        if(request.query.isBlank()||request.query.length>200||request.limit !in 1..50||request.page<1||
            request.continuation?.matches(key,request)==false||
            (request.page>1&&request.continuation==null)||(request.page==1&&request.continuation!=null))
            return ProviderCallResult.Failed(IllegalArgumentException("Invalid catalog search request"))
        val section=when(request.kind) {
            CatalogSearchKind.ARTIST->Section.ARTISTS
            CatalogSearchKind.ALBUM->Section.ALBUMS
            CatalogSearchKind.TRACK->Section.TRACKS
        }
        val kind=when(request.kind) {
            CatalogSearchKind.ARTIST->Kind.ARTIST
            CatalogSearchKind.ALBUM->Kind.ALBUM
            CatalogSearchKind.TRACK->Kind.TRACK
        }
        val prior=request.continuation
        var offset=if(prior==null)0 else prior.token.toIntOrNull()?.takeIf{it in 1..1_000_000}
            ?:return ProviderCallResult.Failed(IllegalArgumentException("Invalid source cursor"))
        val seen=prior?.seenNativeIds.orEmpty().toMutableSet()
        val visited=prior?.visitedTokens.orEmpty().toMutableSet()
        var overlaps=0
        repeat(3) {
            if(offset>0&&!visited.add(offset.toString()))
                return ProviderCallResult.Failed(IllegalStateException("Repeated source cursor"))
            val query=Query(Operation.SEARCH,request.query,offset,request.limit)
            val response=when(val answer=load(query)) {
                is Outcome.Ready->answer.page
                is Outcome.Failed->return ProviderCallResult.Failed(Failure(answer.problem,answer.waitSeconds))
            }
            val slice=response.searchSlices[section]
                ?:return ProviderCallResult.Failed(IllegalStateException("Requested kind was not returned"))
            if(response.request!=query||slice.incomplete||slice.rawCount<0)
                return ProviderCallResult.Failed(IllegalStateException("Untrusted search page"))
            val rows=response.groups[section].orEmpty()
            if(rows.any{it.key.kind!=kind})
                return ProviderCallResult.Failed(IllegalStateException("Wrong catalog kind"))
            val items=rows.filter { seen.add(it.key.id) }.map {
                CatalogSearchItem(
                    identity=CatalogNativeIdentity(key,request.kind,it.key.id,null),
                    title=it.title,subtitle=it.credit,artworkUrl=it.image,storeUrl=it.key.url,
                    releaseDate=it.date,durationMs=it.durationMs,hasAudioPreview=false,
                    artistNativeId=it.artistNativeId,albumNativeId=it.albumNativeId,recordingIsrc=it.recordingIsrc,
                )
            }
            overlaps+=rows.size-items.size
            val next=slice.nextOffset
            if(next!=null&&(next<=offset||next>1_000_000||next.toString() in visited))
                return ProviderCallResult.Failed(IllegalStateException("Invalid next source cursor"))
            if(items.isNotEmpty()||next==null)
                return ProviderCallResult.Success(CatalogSearchPage(
                    provider=key,capability=ProviderCapability.CATALOG_SEARCH,storefront=null,
                    kind=request.kind,items=items,page=request.page,hasMore=next!=null,partial=false,
                    continuation=next?.let{CatalogSearchContinuation(key,request.kind,request.query,
                        request.storefront,request.page+1,request.limit,it.toString(),seen.toSet(),visited.toSet())},
                    sourceOverlapCount=overlaps,
                ))
            offset=next
        }
        return ProviderCallResult.Failed(IllegalStateException("No unique search progress"))
    }
}
