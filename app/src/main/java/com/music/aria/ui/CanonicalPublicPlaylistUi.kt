package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import com.music.aria.ui.screens.CanonicalPublicPlaylistSearchRow
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistDetail
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState

/** Small state adapter: expensive Compose flows and effects live outside
 * AriaApp, whose JVM method has a hard 64KB bytecode limit. */
internal data class CanonicalPublicPlaylistUi(
    val playlists: Map<String, List<ListenBrainzPublicPlaylist>>,
    val detail: UiState<ListenBrainzPublicPlaylistDetail>,
    val homeShelf: HomeShelf?,
)

@Composable
internal fun rememberCanonicalPublicPlaylistUi(
    viewModel: MainViewModel,
    @Suppress("UNUSED_PARAMETER") homeSelected: Boolean,
    exploreSelected: Boolean,
    genreTag: String?,
    genreQuery: String? = null,
): CanonicalPublicPlaylistUi {
    val playlists by viewModel.canonicalPublicPlaylists.collectAsStateWithLifecycle()
    val detail by viewModel.canonicalPublicPlaylistDetail.collectAsStateWithLifecycle()
    val policy = com.music.aria.data.providers.ProviderRuntime.state
    policy?.collectAsStateWithLifecycle()
    val authorized = com.music.aria.data.providers.ProviderRuntime.gateOrNull()?.open(
        com.music.aria.data.providers.ProviderCapability.PUBLIC_PLAYLISTS,
        com.music.aria.data.providers.BuiltInProviderKeys.LISTENBRAINZ,
    ) != null

    // Home no longer promotes unverified user-created playlist searches.
    // Do not spend ListenBrainz requests on a hidden, uncurated shelf.
    // Search and contextual genre playlists remain available independently.
    LaunchedEffect(exploreSelected, genreTag, genreQuery, authorized) {
        when {
            !authorized -> viewModel.clearContextualPublicPlaylists()
            exploreSelected && genreTag == null -> viewModel.loadCanonicalExploreGenreCovers()
            exploreSelected && genreQuery != null ->
                viewModel.loadCanonicalPublicPlaylists(genreTag, genreQuery)
        }
    }

    val homeShelf: HomeShelf? = null
    // No cached rows for a withdrawn or no-longer-discovered category.
    val visible = if (authorized && genreTag != null && genreQuery != null)
        playlists.filterKeys { it == genreTag } else emptyMap()
    return CanonicalPublicPlaylistUi(visible, detail, homeShelf)
}


/** Keep the public playlist search boundary outside the large main Compose method. */
@Composable
internal fun rememberCanonicalPublicPlaylistSearchUi(
    viewModel: MainViewModel,
    query: String,
    active: Boolean,
): UiState<List<CanonicalPublicPlaylistSearchRow>>? {
    val state by viewModel.canonicalPublicPlaylistQuery.collectAsStateWithLifecycle()
    val typed = query.trim()
    LaunchedEffect(active, typed) {
        if (active && typed.length in 2..80) {
            delay(650L)
            viewModel.searchCanonicalPublicPlaylists(typed)
        }
    }
    if (!active || typed.isEmpty()) return null
    if (typed.length < 2) return UiState.Success(emptyList())
    val queryState = state?.takeIf { it.first == typed }?.second ?: return UiState.Loading
    return when (queryState) {
        UiState.Loading -> UiState.Loading
        is UiState.Error -> UiState.Error(queryState.message)
        is UiState.Success -> UiState.Success(queryState.data.map { item ->
            CanonicalPublicPlaylistSearchRow(
                mbid = item.mbid,
                title = item.title,
                creator = item.creator,
                artworkUri = item.artworkUrl,
            )
        })
    }
}
