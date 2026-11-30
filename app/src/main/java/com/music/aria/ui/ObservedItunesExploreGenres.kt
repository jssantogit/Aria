package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebGenre
import com.music.aria.data.catalog.provider.applemusicweb.appleMusicWebGenreNameMatches
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey

/** Reuse admitted observations, not speculative network calls. Known aliases
 * retain their existing routes; new labels stay scoped to the source. */
internal fun observedItunesExploreGenres(
    ordered: List<ProviderKey>,
    home: UiState<List<ItunesEditorialRelease>>,
    genres: Map<String, UiState<List<ItunesEditorialRelease>>>,
): List<CanonicalExploreGenre> {
    if (BuiltInProviderKeys.ITUNES !in ordered) return emptyList()
    val products = (home as? UiState.Success)?.data.orEmpty() +
        genres.values.flatMap { (it as? UiState.Success)?.data.orEmpty() }
    return observedItunesGenres(products, "br").filterNot { row ->
        canonicalAllExploreGenres.any { known ->
            AppleExploreGenrePolicy.matches(known.tag, row.title)
        }
    }.map { row -> CanonicalExploreGenre(itunesNativeGenreTag(row), row.title) }
}

@Composable
internal fun rememberObservedItunesExploreGenres(
    ordered: List<ProviderKey>,
    home: UiState<List<ItunesEditorialRelease>>,
    genres: Map<String, UiState<List<ItunesEditorialRelease>>>,
): List<CanonicalExploreGenre> = remember(ordered, home, genres) {
    observedItunesExploreGenres(ordered, home, genres)
}

internal fun observedAmsExploreGenres(
    ordered: List<ProviderKey>, rows: List<AppleMusicWebGenre>,
): List<CanonicalExploreGenre> {
    if (BuiltInProviderKeys.APPLE_MUSIC_WEB !in ordered) return emptyList()
    return observedAmsGenres(rows,"br").filterNot { row ->
        canonicalAllExploreGenres.any { known ->
            appleMusicWebGenreSupported(known.tag) && appleMusicWebGenreNameMatches(row.title,known.tag)
        }
    }.map { CanonicalExploreGenre(AMS_NATIVE_GENRE_PREFIX + it.key.nativeId,it.title) }
}

@Composable
internal fun rememberDynamicExploreGenres(
    ordered: List<ProviderKey>,
    home: UiState<List<ItunesEditorialRelease>>,
    genres: Map<String, UiState<List<ItunesEditorialRelease>>>,
    ams: AppleMusicWebEditorialUiState,
    session: AppleMusicWebEditorialUiSession,
    visible: Boolean,
): List<CanonicalExploreGenre> {
    LaunchedEffect(ordered,visible) {
        if (visible && BuiltInProviderKeys.APPLE_MUSIC_WEB in ordered) session.loadTaxonomy()
        else session.purgeRevoked()
    }
    return remember(ordered,home,genres,ams.nativeGenres) {
        observedItunesExploreGenres(ordered,home,genres) + observedAmsExploreGenres(ordered,ams.nativeGenres)
    }
}
