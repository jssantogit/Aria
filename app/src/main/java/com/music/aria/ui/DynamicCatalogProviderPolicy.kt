package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

/** No iTunes sample is built for genre decoration. Drop cached visual
 * evidence immediately when AMS is not part of the admitted dynamic order. */
@Composable
internal fun rememberDynamicCatalogGenreCovers(
    ordered: List<ProviderKey>,
    amsGenres: Map<String, UiState<List<HomeShelf>>>,
): Map<String, String> {
    if (BuiltInProviderKeys.APPLE_MUSIC_WEB !in dynamicCatalogEditorialOrder(ordered))
        return emptyMap()
    return key(ordered, amsGenres) {
        val covers by produceState<Map<String, String>>(emptyMap()) {
            value = withContext(Dispatchers.Default) { amsExploreGenreCoverMap(amsGenres) }
        }
        covers
    }
}
