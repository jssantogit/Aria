package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.ProviderKey

/**
 * Observes the state passed to the visible HomeScreen after provider selection,
 * supplements and paging, not pixels, and never logs personal/local identity.
 * Effect keys prevent duplicate snapshots on unrelated recompositions.
 */
@Composable
internal fun CatalogPublicationObservation(
    active: Boolean,
    provider: ProviderKey?,
    surface: CatalogEditorialSurface,
    scope: String?,
    state: UiState<List<HomeShelf>>,
    expanded: Boolean,
    loadingMore: Boolean,
) {
    LaunchedEffect(active, provider, surface, scope, state, expanded, loadingMore) {
        if (!active || !CatalogDecisionTrace.enabled()) return@LaunchedEffect
        val trace = CatalogDecisionTrace.begin(provider, surface, "screen_state", scope) ?: return@LaunchedEffect
        val shelves = (state as? UiState.Success)?.data.orEmpty()
        trace.event("publication", when (state) {
            is UiState.Success -> "success"
            is UiState.Error -> "error"
            else -> "loading"
        }, output = shelves.size, counts = mapOf(
            "cardOccurrences" to shelves.sumOf { it.items.size },
            "expanded" to if (expanded) 1 else 0,
            "loadingMore" to if (loadingMore) 1 else 0,
        ))
        trace.snapshot("screen_snapshot", "submitted_to_screen", shelves)
        shelves.forEachIndexed { index, shelf ->
            trace.event("published_module", "submitted_to_screen", shelf = shelf, position = index)
            if (trace.detailed && shelf.catalogRole != null) {
                shelf.items.forEachIndexed { cardIndex, item ->
                    trace.card("published_card", "submitted_to_screen", item, shelf, cardIndex)
                }
            }
        }
    }
}
