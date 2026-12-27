package com.music.aria.data.providers

import com.music.aria.data.catalog.provider.spotify.Discovery
import com.music.aria.data.catalog.provider.spotify.SpotifyCatalogSearchAdapter
import com.music.aria.data.catalog.provider.spotify.SpotifyMetadataHttp
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicCatalogGateway
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicSearchAdapter
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicTransport
import com.music.aria.data.spotify.SpotifyLibrary

/** Runtime bindings for the catalog's next native contributors. Creation
 * respects the current capability gate and configured service session. No
 * automatic choice, no network request merely by registering an adapter. */
internal fun nativeCatalogContributionAdapters(
    gate:ProviderPolicyGate,
    other:Collection<CatalogSearchAdapter> = emptyList(),
): List<CatalogSearchAdapter> {
    val result=other.toMutableList()
    if(gate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.YOUTUBE_MUSIC)!=null&&
        result.none{it.key==BuiltInProviderKeys.YOUTUBE_MUSIC}) {
        result+=YouTubeMusicSearchAdapter(YouTubeMusicCatalogGateway(
            YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport { gate }),gate))
    }
    val auth=SpotifyLibrary.auth
    if(auth!=null&&gate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.SPOTIFY)!=null&&
        result.none{it.key==BuiltInProviderKeys.SPOTIFY}) {
        val active={gate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.SPOTIFY)!=null&&SpotifyLibrary.auth===auth}
        result+=SpotifyCatalogSearchAdapter(Discovery(SpotifyMetadataHttp(active,auth),active)::load)
    }
    return result
}
