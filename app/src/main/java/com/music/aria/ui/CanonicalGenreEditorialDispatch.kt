package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey
import com.music.aria.ui.screens.CanonicalCatalogSearchRow

/**
 * The genre dispatcher follows the SAME ordered provider chain as Home.
 * In particular, first -> second -> third is valid for every permutation;
 * a loading predecessor, or an MB result from an older tag, is never a miss.
 */
internal fun shouldDispatchCanonicalGenreSource(
    tag: String,
    target: ProviderKey,
    ordered: List<ProviderKey>,
    mbResultTag: String?,
    mbState: UiState<List<CanonicalCatalogSearchRow>>,
    appleByTag: Map<String, UiState<List<ItunesEditorialRelease>>>,
    discogsByTag: Map<String, UiState<List<HomeShelf>>>,
    amsByTag: Map<String, UiState<List<HomeShelf>>> = emptyMap(),
): Boolean {
    if (target !in ordered) return false
    if (com.music.aria.data.catalog.metadata.itunesNativeGenreLabel(tag) != null)
        return target == BuiltInProviderKeys.ITUNES
    val preceding = ordered.takeWhile { it != target }
    return preceding.all { source ->
        when (source) {
            BuiltInProviderKeys.MUSICBRAINZ -> {
                if (mbResultTag != tag) false
                else when (mbState) {
                    is UiState.Error -> true
                    is UiState.Success -> musicBrainzGenreEditorialShelves(
                        mbState.data, releasesHeading = "Lançamentos",
                    ).isEmpty()
                    UiState.Loading -> false
                }
            }
            BuiltInProviderKeys.ITUNES ->
                !AppleExploreGenrePolicy.supports(tag) ||
                    editorialPrimaryMiss(appleByTag[tag])
            BuiltInProviderKeys.DISCOGS -> editorialPrimaryMiss(discogsByTag[tag])
            BuiltInProviderKeys.APPLE_MUSIC_WEB ->
                !appleMusicWebGenreSupported(tag) || editorialPrimaryMiss(amsByTag[tag])
            else -> false
        }
    }
}
