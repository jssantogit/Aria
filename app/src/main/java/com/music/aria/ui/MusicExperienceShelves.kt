package com.music.aria.ui

import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.MusicFeature
import com.music.aria.data.providers.ProviderRuntime

internal fun musicAllowed(feature:MusicFeature)=feature !in ProviderRuntime.state?.value?.disabledMusicFeatures.orEmpty()

internal fun UiState<List<HomeShelf>>.musicShelves(disabled:Set<MusicFeature>):UiState<List<HomeShelf>> {
    if(this !is UiState.Success || disabled.isEmpty())return this
    val visible=data.filter { shelf ->
        val role=shelf.catalogRole?.name.orEmpty()
        val feature=when {
            role.endsWith("_STATIONS") -> MusicFeature.STATIONS
            role.endsWith("_DISCOVERY") -> MusicFeature.DISCOVERY
            role in setOf("HOME_RELEASES","HOME_NEW_THIS_WEEK","GENRE_RELEASES","GENRE_COMING_SOON") -> MusicFeature.RELEASES
            role.contains("PLAYLIST") || role.startsWith("HOME_AUTHORIAL_") || role.endsWith("_YEAR_REVIEW") -> MusicFeature.LISTS
            role.contains("CHART") || role.contains("TRENDING") || role.endsWith("_POPULAR_SONGS") || role.startsWith("HOME_PUBLIC_") -> MusicFeature.CHARTS
            else -> null
        }
        feature==null || feature !in disabled
    }
    return if(visible.size==data.size)this else UiState.Success(visible)
}
