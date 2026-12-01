package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey
import com.music.aria.ui.screens.CanonicalCatalogSearchRow

/** Selection and dispatch must agree on the same projected content.
 * A successful transport containing only empty shelves is a settled miss. */
internal fun genreEditorialShelfState(state: UiState<List<HomeShelf>>?): UiState<List<HomeShelf>> =
    when (state) {
        is UiState.Success -> UiState.Success(state.data.filter { it.items.isNotEmpty() })
        is UiState.Error -> state
        else -> UiState.Loading
    }

internal fun appleGenreEditorialMiss(
    tag: String, state: UiState<List<ItunesEditorialRelease>>?,
): Boolean = !AppleExploreGenrePolicy.supports(tag) || when (state) {
    is UiState.Success -> appleSourceGenreCandidates(tag, state.data).isEmpty()
    is UiState.Error -> true
    else -> false
}

internal fun projectedMusicBrainzGenreShelves(
    tag: String, rows: List<CanonicalCatalogSearchRow>, releasesHeading: String,
    todayIsoDate: String = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString(),
): List<HomeShelf> =
    (canonicalExploreGenreForBrowseId("catalog:GENRE:$tag")?.let { genre ->
        canonicalGenreEditorialShelves(genre, rows, todayIsoDate)
    } ?: musicBrainzGenreEditorialShelves(rows, releasesHeading))
        .filter { it.items.isNotEmpty() }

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
    com.music.aria.data.catalog.metadata.nativeGenreRouteProvider(tag)?.let { return target == it }
    val preceding = ordered.takeWhile { it != target }
    return preceding.all { source ->
        when (source) {
            BuiltInProviderKeys.MUSICBRAINZ -> {
                if (mbResultTag != tag) false
                else when (mbState) {
                    is UiState.Error -> true
                    is UiState.Success -> projectedMusicBrainzGenreShelves(
                        tag, mbState.data, releasesHeading = "Lançamentos",
                    ).isEmpty()
                    UiState.Loading -> false
                }
            }
            BuiltInProviderKeys.ITUNES ->
                appleGenreEditorialMiss(tag, appleByTag[tag])
            BuiltInProviderKeys.DISCOGS -> editorialPrimaryMiss(genreEditorialShelfState(discogsByTag[tag]))
            BuiltInProviderKeys.APPLE_MUSIC_WEB ->
                !appleMusicWebGenreSupported(tag) || editorialPrimaryMiss(genreEditorialShelfState(amsByTag[tag]))
            else -> false
        }
    }
}
