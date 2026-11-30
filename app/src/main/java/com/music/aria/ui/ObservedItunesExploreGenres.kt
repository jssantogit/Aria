package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    discogs: DiscogsNativeCatalogSession,
    mb: MusicBrainzGenreDirectory,
): List<CanonicalExploreGenre> {
    val mbGenres = mb.genres.collectAsStateWithLifecycle().value
    val discogsHome = discogs.homePaging.collectAsStateWithLifecycle().value
    val discogsGenre = discogs.genrePaging.collectAsStateWithLifecycle().value
    LaunchedEffect(ordered,visible) {
        if (visible && BuiltInProviderKeys.MUSICBRAINZ in ordered) mb.load() else mb.purgeRevoked()
        if (visible && BuiltInProviderKeys.APPLE_MUSIC_WEB in ordered) session.loadTaxonomy()
        else session.purgeRevoked()
    }
    return remember(ordered,home,genres,ams.nativeGenres,discogsHome,discogsGenre,mbGenres) {
        val discovered = observedItunesExploreGenres(ordered,home,genres) + observedAmsExploreGenres(ordered,ams.nativeGenres) +
            observedDiscogsExploreGenres(ordered,discogsHome,discogsGenre) + observedMusicBrainzExploreGenres(ordered,mbGenres)
        val products = (home as? UiState.Success)?.data.orEmpty() +
            genres.values.flatMap { (it as? UiState.Success)?.data.orEmpty() }
        val observations = observedItunesGenres(products, "br") +
            observedAmsGenres(ams.nativeGenres, "br") +
            discogsHome.landingGenres + observedDiscogsGenres(discogsHome.releases + discogsGenre.releases) +
            mbGenres
        projectNativeGenreRelations(discovered, interpretNativeGenres(observations, ordered))
    }
}

internal fun observedDiscogsExploreGenres(
    ordered: List<ProviderKey>, home: DiscogsHomePageSnapshot, genre: DiscogsGenrePageSnapshot,
): List<CanonicalExploreGenre> {
    if (BuiltInProviderKeys.DISCOGS !in ordered) return emptyList()
    return dynamicNativeGenres(home.landingGenres + observedDiscogsGenres(home.releases + genre.releases),
        setOf(BuiltInProviderKeys.DISCOGS)).filterNot { row ->
        canonicalAllExploreGenres.any { known ->
            discogsEditorialQueriesForTag(known.tag).any { query ->
                query.requiredGenre == null &&
                    query.isStyle == (row.key.kind == NativeGenreKind.STYLE) &&
                    nativeGenreLabelKey(query.sourceName) == row.key.nativeId
            }
        }
    }.map { CanonicalExploreGenre(discogsNativeGenreTag(it),it.title) }
}
