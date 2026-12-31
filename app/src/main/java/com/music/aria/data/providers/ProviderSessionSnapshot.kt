package com.music.aria.data.providers

/**
 * Headless status contract for provider settings and diagnostics.
 *
 * This does not render UI or hold secrets. It intentionally separates user
 * selections (what was durably configured) from currently admitted sources
 * (what is READY, enabled, operationally available and not quarantined).
 */
enum class ProviderSessionStatus {
    BOOTING,
    READY,
    PERSISTING,
    STORAGE_ERROR,
}

data class ProviderSessionSnapshot(
    val status: ProviderSessionStatus = ProviderSessionStatus.BOOTING,
    val configured: Map<ProviderCapability, List<ProviderChoice>> = emptyMap(),
    val eligible: Map<ProviderCapability, List<ProviderKey>> = emptyMap(),
    val quarantined: Set<ProviderCapability> = emptySet(),
    val quarantinedProviders: Set<Pair<ProviderCapability, ProviderKey>> = emptySet(),
    val health: Map<ProviderKey, ProviderOperationalHealth> = emptyMap(),
    val disabledMusicFeatures:Set<MusicFeature> = emptySet(),
)

enum class MusicFeature {
    AUTO, STATIONS, DISCOVERY, RELEASES, CHARTS, LISTS, PERSONAL, PORTRAITS, FETCH;
    fun blocks(cap:ProviderCapability)=when(this){
        DISCOVERY -> cap==ProviderCapability.COMMUNITY_DISCOVERY
        CHARTS -> cap==ProviderCapability.CHART_MOST_PLAYED || cap==ProviderCapability.CHART_SALES
        LISTS -> cap==ProviderCapability.PUBLIC_PLAYLISTS
        PERSONAL -> cap==ProviderCapability.PERSONAL_RECOMMENDATIONS
        PORTRAITS -> cap==ProviderCapability.ARTIST_ARTWORK
        FETCH -> cap.name.startsWith("LYRICS_")
        else -> false
    }
}

internal fun musicOrder(cap:ProviderCapability,rows:List<ProviderChoice>,disabled:Set<MusicFeature>):List<ProviderChoice>{
    if(disabled.any{it.blocks(cap)})return rows.map{it.copy(enabled=false)}
    if(MusicFeature.AUTO in disabled)return rows
    val standard=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC)
    val order=when(cap){
        ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.ARTIST_ARTWORK -> standard
        ProviderCapability.RELEASE_ARTWORK -> standard+listOf(BuiltInProviderKeys.ITUNES,BuiltInProviderKeys.COVER_ART_ARCHIVE)
        ProviderCapability.COMMUNITY_DISCOVERY -> listOf(standard[1],standard[0],standard[2],BuiltInProviderKeys.LASTFM)
        else -> return rows
    }
    return rows.sortedBy{it.order}.sortedBy{order.indexOf(it.key).takeIf{rank->rank>=0} ?: order.size}
        .mapIndexed{i,row->row.copy(order=i)}
}
