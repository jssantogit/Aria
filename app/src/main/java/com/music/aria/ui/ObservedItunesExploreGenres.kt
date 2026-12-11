package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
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
    probed: List<ItunesEditorialRelease> = emptyList(),
): List<CanonicalExploreGenre> {
    if (BuiltInProviderKeys.ITUNES !in ordered) return emptyList()
    val products = itunesGenreSeedProducts(home, genres) + probed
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
    itunes: ItunesGenreDiscoverySession,
    community: AuthorizedLastFmPublicGenreReader,
): List<CanonicalExploreGenre> {
    val probed = itunes.evidence.collectAsStateWithLifecycle().value
    val policy = com.music.aria.data.providers.ProviderRuntime.state
    val policySnapshot = policy?.collectAsStateWithLifecycle()?.value
    val communityAuthorized = com.music.aria.data.providers.ProviderRuntime.gateOrNull()?.open(
        com.music.aria.data.providers.ProviderCapability.COMMUNITY_DISCOVERY,
        BuiltInProviderKeys.LASTFM,
    ) != null
    LaunchedEffect(ordered, visible, communityAuthorized) {
        if (visible && communityAuthorized && ordered.any {
                it == BuiltInProviderKeys.ITUNES || it == BuiltInProviderKeys.DISCOGS
            }) while (true) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { community.readTopTags() }
            delay(60_000)
        }
    }
    val seeds = remember(home, genres) { itunesGenreSeedProducts(home, genres) }
    LaunchedEffect(ordered, visible, seeds, communityAuthorized) {
        if (visible && BuiltInProviderKeys.ITUNES in ordered) while (true) {
            itunes.load(seeds, community::currentHints)
            delay(60_000)
        } else itunes.purgeRevoked()
    }
    val admittedProbed = if (BuiltInProviderKeys.ITUNES in ordered) itunes.currentEvidence() else emptyList()
    val mbGenres = mb.genres.collectAsStateWithLifecycle().value
    val discogsHome = discogs.homePaging.collectAsStateWithLifecycle().value
    val discogsGenre = discogs.genrePaging.collectAsStateWithLifecycle().value
    val discogsProbed = discogs.taxonomyDiscovery.evidence.collectAsStateWithLifecycle().value
    val discogsAdmitted = if (BuiltInProviderKeys.DISCOGS in ordered)
        discogs.taxonomyDiscovery.currentEvidence() else emptyList()
    val discogsSeeds = remember(discogsHome, discogsGenre) {
        discogsTaxonomySeeds(discogsHome, discogsGenre)
    }
    LaunchedEffect(ordered, visible, discogsSeeds) {
        if (visible && BuiltInProviderKeys.DISCOGS in ordered) while (true) {
            discogs.taxonomyDiscovery.load(discogsSeeds, community::currentHints)
            delay(60_000)
        } else discogs.taxonomyDiscovery.purgeRevoked()
    }
    LaunchedEffect(ordered,visible) {
        if (visible && BuiltInProviderKeys.MUSICBRAINZ in ordered) mb.load() else mb.purgeRevoked()
        if (visible && BuiltInProviderKeys.APPLE_MUSIC_WEB in ordered) session.loadTaxonomy()
        else session.purgeRevoked()
    }
    // Reset only at the authorization boundary; compute the taxonomy off the UI thread.
    val projection = remember(ordered, policySnapshot) {
        androidx.compose.runtime.mutableStateOf(emptyList<CanonicalExploreGenre>())
    }
    LaunchedEffect(projection, home, genres, ams.nativeGenres, discogsHome, discogsGenre, mbGenres,
        probed, admittedProbed, discogsProbed, discogsAdmitted) {
        projection.value = withContext(Dispatchers.Default) {
        val discovered = observedItunesExploreGenres(ordered,home,genres,admittedProbed) + observedAmsExploreGenres(ordered,ams.nativeGenres) +
            observedDiscogsExploreGenres(ordered,discogsHome,discogsGenre,discogsAdmitted) + observedMusicBrainzExploreGenres(ordered,mbGenres)
        val products = seeds + admittedProbed
        val observations = observedItunesGenres(products, "br") +
            observedAmsGenres(ams.nativeGenres, "br") +
            discogsTaxonomySeeds(discogsHome,discogsGenre,discogsAdmitted) +
            mbGenres
        projectNativeGenreRelations(discovered, interpretNativeGenres(observations, ordered))
        }
    }
    return projection.value
}

internal fun observedDiscogsExploreGenres(
    ordered: List<ProviderKey>, home: DiscogsHomePageSnapshot, genre: DiscogsGenrePageSnapshot,
    probed: List<com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialCandidate> = emptyList(),
): List<CanonicalExploreGenre> {
    if (BuiltInProviderKeys.DISCOGS !in ordered) return emptyList()
    return dynamicNativeGenres(discogsTaxonomySeeds(home,genre,probed),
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
