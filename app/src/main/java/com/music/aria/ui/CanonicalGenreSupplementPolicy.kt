package com.music.aria.ui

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
        !appleGenreEditorialMiss(tag, appleState)

/** Any earlier editorial source can own releases while MusicBrainz supplies
 * independent genre membership. This is not a cross-provider native route
 * equivalence. A settled chain reaching MB uses the full MB load instead.
 * Inspect the same composed genre surface as fallback dispatch, not raw shelves.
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
            BuiltInProviderKeys.ITUNES -> !appleGenreEditorialMiss(tag, appleState)
            BuiltInProviderKeys.DISCOGS -> !editorialPrimaryMiss(
                composedEditorialShelfState(source, CatalogEditorialSurface.GENRE, discogsState),
            )
            BuiltInProviderKeys.APPLE_MUSIC_WEB -> appleMusicWebGenreSupported(tag) &&
                !editorialPrimaryMiss(
                    composedEditorialShelfState(source, CatalogEditorialSurface.GENRE, amsState),
                )
            else -> false
        }
    }
}

/** A failed acquisition is not a six-hour negative cache. */
internal fun canonicalGenreSupplementFresh(now: Long, started: Long, complete: Boolean): Boolean =
    now >= started && now - started < (if (complete) 6L * 60L * 60L * 1000L else 30_000L)
