package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.ProviderCapability
import kotlinx.coroutines.delay
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey

/**
 * Dynamic editorial acquisition is deliberately limited to AMS and MusicBrainz.
 * Input is already admitted, ordered discography authority. Do not grant
 * permission, mutate persisted preferences, or change native detail access.
 */
internal fun dynamicCatalogEditorialOrder(admittedDiscography: List<ProviderKey>): List<ProviderKey> =
    admittedDiscography.filter {
        it == BuiltInProviderKeys.APPLE_MUSIC_WEB || it == BuiltInProviderKeys.MUSICBRAINZ
    }.distinct()

/** Decoration is independent of editorial ownership. Only visible category
 * groups are warmed; switching tabs cancels the queue, not its admitted cache. */
@Composable
internal fun rememberDynamicCatalogGenreCovers(
    ordered: List<ProviderKey>,
    ams: AppleMusicWebEditorialUiState,
    session: AppleMusicWebEditorialUiSession,
    discovered: List<CanonicalExploreGenre>,
    active: CanonicalExploreGenre?,
    exploreVisible: Boolean,
    searchQuery: String?,
): Map<String, String> {
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val enabled = BuiltInProviderKeys.APPLE_MUSIC_WEB in dynamicCatalogEditorialOrder(ordered) &&
        ProviderRuntime.gateOrNull()?.open(ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.APPLE_MUSIC_WEB) != null
    val categories = remember(discovered, active, exploreVisible, searchQuery) {
        val cards = when {
            exploreVisible && active != null -> canonicalExploreGenreRelationsShelf(active, discovered)?.items.orEmpty()
            exploreVisible -> canonicalExploreGenreShelf("", emptyMap(), discovered).items
            searchQuery != null -> canonicalExploreGenreSearchHits(searchQuery, discovered = discovered)
            else -> emptyList()
        }
        cards.mapNotNull { canonicalExploreGenreForBrowseId(it.browseId, discovered) }
    }
    LaunchedEffect(enabled, policy, categories) {
        session.purgeRevoked()
        if (enabled && categories.isNotEmpty()) {
            delay(300)
            session.loadGenreArtwork(categories)
        }
    }
    if (!enabled) return emptyMap()
    // Read observable state to recompose when any individual cover arrives.
    val searched = remember(ams.genreArtwork, policy) { session.currentGenreArtwork() }
    val landing = remember(ams.genres) { amsExploreGenreCoverMap(ams.genres) }
    return searched + landing
}
