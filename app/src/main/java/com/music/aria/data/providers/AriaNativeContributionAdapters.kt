package com.music.aria.data.providers

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.catalog.provider.spotify.Discovery
import com.music.aria.data.catalog.provider.spotify.SpotifyCatalogSearchAdapter
import com.music.aria.data.catalog.provider.spotify.SpotifyAnonymousCatalogHttp
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicCatalogGateway
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicSearchAdapter
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicTransport

/** Runtime bindings for the catalog's next native contributors. Creation
 * respects the current capability gate and public catalog boundary. No
 * automatic choice, no network request merely by registering an adapter. */
internal fun nativeCatalogContributionAdapters(
    gate:ProviderPolicyGate,
    other:Collection<CatalogSearchAdapter> = emptyList(),
): List<CatalogSearchAdapter> {
    val result=other.toMutableList()
    if(gate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.APPLE_MUSIC_WEB)!=null&&
        result.none{it.key==BuiltInProviderKeys.APPLE_MUSIC_WEB}) {
        val catalog=AppleMusicWebCatalog(AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{gate}))
        result+=AppleMusicWebSearchAdapter(AppleMusicWebEditorialGateway(catalog,gate))
    }
    if(gate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.YOUTUBE_MUSIC)!=null&&
        result.none{it.key==BuiltInProviderKeys.YOUTUBE_MUSIC}) {
        result+=YouTubeMusicSearchAdapter(YouTubeMusicCatalogGateway(
            YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport { gate }),gate))
    }
    if(gate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.SPOTIFY)!=null&&
        result.none{it.key==BuiltInProviderKeys.SPOTIFY}) {
        val active={gate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.SPOTIFY)!=null}
        result+=SpotifyCatalogSearchAdapter(Discovery(SpotifyAnonymousCatalogHttp({active()}),active)::load)
    }
    return result
}
