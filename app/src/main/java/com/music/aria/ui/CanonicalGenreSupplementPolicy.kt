package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey

/**
 * Artist membership and recording popularity have different authorities from
 * Apple's genre-specific album releases. For Apple-primary genres only, load
 * MusicBrainz's independent tag membership *while* Apple is loading/valid.
 * If Apple actually misses, the existing full MusicBrainz fallback owns the
 * request instead, never two overlapping MusicBrainz scans.
 */
internal fun shouldSupplementAppleGenre(
    tag: String,
    ordered: List<ProviderKey>,
    appleState: UiState<List<ItunesEditorialRelease>>?,
): Boolean =
    ordered.firstOrNull() == BuiltInProviderKeys.ITUNES &&
        BuiltInProviderKeys.MUSICBRAINZ in ordered &&
        AppleExploreGenrePolicy.supports(tag) &&
        !editorialPrimaryMiss(appleState)

/** Any earlier editorial source can own releases while MusicBrainz supplies
 * independent genre membership. This is not a cross-provider native route
 * equivalence. A settled chain reaching MB uses the full MB load instead.
 */
internal fun shouldSupplementCanonicalGenre(
    tag: String,
    ordered: List<ProviderKey>,
    mbResultTag: String?,
    appleState: UiState<List<ItunesEditorialRelease>>?,
    discogsState: UiState<List<com.music.aria.data.model.HomeShelf>>?,
    amsState: UiState<List<com.music.aria.data.model.HomeShelf>>?,
): Boolean {
    if (canonicalAllExploreGenres.none { it.tag == tag } || mbResultTag == tag) return false
    val mb = BuiltInProviderKeys.MUSICBRAINZ
    if (mb !in ordered) return false
    return ordered.takeWhile { it != mb }.any { source ->
        when (source) {
            BuiltInProviderKeys.ITUNES -> AppleExploreGenrePolicy.supports(tag) &&
                !editorialPrimaryMiss(appleState)
            BuiltInProviderKeys.DISCOGS -> !editorialPrimaryMiss(discogsState)
            BuiltInProviderKeys.APPLE_MUSIC_WEB -> appleMusicWebGenreSupported(tag) &&
                !editorialPrimaryMiss(amsState)
            else -> false
        }
    }
}
