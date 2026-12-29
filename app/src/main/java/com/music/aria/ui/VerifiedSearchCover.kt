package com.music.aria.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.ROW_ART_PX
import com.music.aria.data.model.artworkAt
import com.music.aria.data.providers.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Recheck admission after suspend points, including memory-cache hits.
internal suspend fun <T:Any> firstDecodedCover(
    sources:List<SearchArtworkSource>, order:List<ProviderKey>,
    admitted:(SearchArtworkSource)->Boolean,
    resolve:suspend (SearchArtworkSource)->String?,
    decode:suspend (String)->T?,
):T? {
    val seen=mutableSetOf<String>()
    for(provider in order.distinct()){
        val candidate=sources.firstOrNull{it.provider==provider}?:continue
        if(!admitted(candidate))continue
        try {
            val url=candidate.url ?: resolve(candidate) ?: continue
            if(!url.startsWith("https://") || !seen.add(url) || !admitted(candidate))continue
            val image=decode(url)?:continue
            if(admitted(candidate))return image
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){continue}
    }
    return null
}

private val coverLocks=Array(64){Mutex()}

internal suspend fun loadRowImage(context:android.content.Context,loader:ImageLoader,url:String):BitmapImage? {
    val model=url.artworkAt(ROW_ART_PX)?:return null
    return coverLocks[model.hashCode() and 63].withLock {
        // Queue time does not consume the per-attempt network/decode budget.
        withTimeoutOrNull(4500L){
            val request=ImageRequest.Builder(context).data(model).size(ROW_ART_PX).build()
            (loader.execute(request) as? SuccessResult)?.image as? BitmapImage
        }
    }
}

private val lookup by lazy { ItunesCatalogClient() }
private suspend fun exactAppleAlbum(source:SearchArtworkSource):String? {
    val id=source.appleAlbumId?:return null
    if(source.provider!=BuiltInProviderKeys.ITUNES || id<=0)return null
    return withContext(Dispatchers.IO){
        withTimeoutOrNull(3500L){
            val result=lookup.lookupAlbumForArtwork(id,"br") as? ItunesCatalogResult.Success
            result?.items?.singleOrNull{it.id==id && it.type==ItunesCatalogItemType.ALBUM &&
                it.storefront=="br"}?.artworkUrl
        }
    }
}

@Composable
internal fun VerifiedSearchCover(row:CatalogSearchItem,modifier:Modifier){
    val context=LocalContext.current.applicationContext
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val gate=ProviderRuntime.gateOrNull()?:return
    val cap=if(row.identity.kind==CatalogSearchKind.ARTIST)ProviderCapability.ARTIST_ARTWORK
        else ProviderCapability.RELEASE_ARTWORK
    val sources=row.artworkSources
    val order=remember(gate,policy,cap){gate.ordered(cap).map{it.key}}
    key(row.identity,sources,gate,order,policy){
        val image by produceState<BitmapImage?>(null){
            val leases=order.associateWith{provider->
                val required=mutableListOf(cap to provider)
                if(provider!=BuiltInProviderKeys.ITUNES){
                    required+=ProviderCapability.CATALOG_SEARCH to provider
                    required+=ProviderCapability.EDITORIAL_DISCOGRAPHY to provider
                }
                ProviderReadLease.acquire(gate,required)
            }
            value=firstDecodedCover(sources,order,
                {ProviderRuntime.gateOrNull()===gate && leases[it.provider]?.isCurrent()==true},
                ::exactAppleAlbum,{loadRowImage(context,context.imageLoader,it)})
        }
        image?.let{Image(it.bitmap.asImageBitmap(),null,modifier,contentScale=ContentScale.Crop)}
    }
}
