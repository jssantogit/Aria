package com.music.aria.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogPage
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import java.util.Locale

/**
 * A genre's existing 40-item editorial snapshot remains fixed when the user
 * scrolls. Additional source-owned ReleaseGroups belong to a separate append-only
 * rail, never to a recomputed Home hero or an inferred popularity chart.
 */
internal data class CanonicalGenrePageSnapshot(
    val tag: String? = null,
    val nextOffset: Int? = null,
    val rows: List<CanonicalCatalogSearchRow> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
)

/** A page must consume a plausible raw source range; rejected/duplicate
 * parsed rows may be fewer than the upstream consumed count. */
internal fun canonicalGenreRawPageValid(
    page: MusicBrainzCatalogPage<*>,
    offset: Int,
    pageSize: Int,
): Boolean = offset >= 0 && pageSize > 0 &&
    page.offset == offset && page.total >= offset &&
    page.consumedCount in 0..pageSize &&
    page.consumedCount <= page.total - offset &&
    (page.consumedCount > 0 || page.total == offset) &&
    page.items.size <= page.consumedCount

/** Only a complete landing earns the freshness window. Partial rows can
 * remain useful to display, but must not become a reusable coherent snapshot. */
internal fun canonicalGenreSnapshotTimestamp(
    historicalComplete: Boolean,
    recentComplete: Boolean,
    now: Long,
): Long = if (historicalComplete && recentComplete) now else 0L

/** A malformed page is retryable at its *raw* offset, not proof of exhaustion. */
internal fun appendCanonicalGenrePage(
    previous: CanonicalGenrePageSnapshot,
    tag: String,
    offset: Int,
    pageSize: Int,
    page: MusicBrainzCatalogPage<MusicBrainzReleaseGroupHit>,
    todayIsoDate: String,
): CanonicalGenrePageSnapshot? {
    val trace = CatalogDecisionTrace.begin(com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ,
        CatalogEditorialSurface.GENRE, "genre_paging", tag)
    if (previous.tag != tag || previous.nextOffset != offset ||
        !canonicalGenreRawPageValid(page, offset, pageSize)
    ) {
        trace?.event("paging", "stale_or_invalid_cursor")
        return null
    }
    // Each raw page may have more valid items than the 40-item landing sample.
    // Preserve all verified, typed entries before deduplication.
    val additions = if (page.items.isEmpty()) emptyList() else
        canonicalPublicGenreRows(page.items, todayIsoDate, maxItems = page.items.size)
    val known = previous.rows.mapTo(hashSetOf()) {
        it.musicBrainzId.lowercase(Locale.ROOT)
    }
    val newRows = additions.filter {
        known.add(it.musicBrainzId.lowercase(Locale.ROOT))
    }
    trace?.event("paging", "admitted", page.consumedCount, newRows.size,
        counts = mapOf("parsedRows" to page.items.size, "selectedRows" to additions.size,
            "count_duplicateRows" to (additions.size - newRows.size), "offset" to offset))
    return previous.copy(
        nextOffset = page.nextOffset,
        rows = previous.rows + newRows,
        loading = false,
        failed = false,
    )
}

/**
 * The initial editorial shelves keep their order and bounded size. Additional
 * verified MusicBrainz records appear only after them; they never contaminate
 * an Apple or Discogs-selected genre page.
 */
internal fun canonicalGenreContinuationShelf(
    tag: String,
    selectedProviderIsMusicBrainz: Boolean,
    original: List<HomeShelf>,
    paging: CanonicalGenrePageSnapshot,
): HomeShelf? {
    if (!selectedProviderIsMusicBrainz || paging.tag != tag) return null
    val shownIds = original.flatMap { it.items }
        .mapNotNull { it.browseId }.toHashSet()
    val rows = paging.rows.asSequence()
        .map { row ->
            ShelfItem(
                title = row.title,
                subtitle = row.subtitle.orEmpty(),
                thumbnailUrl = row.artworkUri,
                videoId = null,
                browseId = canonicalNativeBrowseId(row),
            )
        }
        .filter { card ->
            card.browseId?.let { sourceId -> shownIds.add(sourceId) } == true
        }
        .toList()
    return rows.takeIf { it.isNotEmpty() }?.let {
        HomeShelf("Mais do gênero", it, catalogRole = CatalogShelfRole.GENRE_CONTINUATION)
    }
}

/** Avoid paging a supplementary MB artist rail while Apple/Discogs owns releases. */
internal fun canonicalGenreShowsMusicBrainzReleases(state: UiState<List<HomeShelf>>): Boolean =
    (state as? UiState.Success)?.data.orEmpty().any { shelf ->
        shelf.title in setOf("Lançamentos", "Álbuns", "Singles e EPs", "Mais para explorar", "Mais do gênero") &&
            shelf.items.any { it.browseId.orEmpty().startsWith("catalog:RELEASE_GROUP:") }
    }

/** Provider-selected Apple release rails, never an artist-only supplement. */
internal fun canonicalGenreShowsAppleReleases(state: UiState<List<HomeShelf>>): Boolean =
    (state as? UiState.Success)?.data.orEmpty().any { shelf ->
        shelf.title in setOf(
            "Para descobrir", "Lançamentos", "Álbuns", "Singles e EPs",
            "Outros lançamentos", "Mais para explorar", "Mais do gênero",
        ) && shelf.items.any { it.browseId.orEmpty().startsWith("itunes:") }
    }

internal fun canonicalGenreNearEnd(
    scrolling: Boolean,
    lastVisible: Int,
    totalItems: Int,
): Boolean = scrolling && totalItems > 0 &&
    lastVisible >= (totalItems - 3).coerceAtLeast(0)

/**
 * A scroll edge causes at most one load until the viewport moves away and
 * approaches the end again. No automatic request storm on empty/failed pages.
 */
@Composable
internal fun CanonicalGenreGranularPagingEffect(
    tag: String?,
    enabled: Boolean,
    hasMore: Boolean,
    loading: Boolean,
    listState: LazyListState,
    onLoadMore: (String) -> Unit,
) {
    // The same genuine viewport boundary can page either independent source.
    // Provider selection stays outside this UI observer.
    val active by rememberUpdatedState(enabled && hasMore && !loading)
    val callback by rememberUpdatedState(onLoadMore)
    LaunchedEffect(tag, listState) {
        val requestedTag = tag ?: return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            canonicalGenreNearEnd(
                listState.isScrollInProgress,
                layout.visibleItemsInfo.lastOrNull()?.index ?: -1,
                layout.totalItemsCount,
            )
        }.distinctUntilChanged().filter { it }.collect {
            if (active) callback(requestedTag)
        }
    }
}


/** A same-route refresh is not proof that previously verified rows disappeared.
 * Keep the old traversal when the fresh first page is its exact prefix.
 * Otherwise restart at the fresh cursor, retaining verified rows for display
 * and deduplicating subsequent pages against them. Never mix different tags. */
internal fun reconcileCanonicalGenreRefreshPaging(
    previous: CanonicalGenrePageSnapshot?,
    fresh: CanonicalGenrePageSnapshot,
): CanonicalGenrePageSnapshot {
    if (previous == null || previous.tag != fresh.tag || previous.rows.isEmpty()) return fresh
    if (fresh.failed) return previous.copy(loading = false, failed = true)
    val prefixMatches = fresh.rows.isNotEmpty() && previous.rows.take(fresh.rows.size) == fresh.rows
    val merged = (fresh.rows + previous.rows).distinctBy { it.musicBrainzId.lowercase(Locale.ROOT) }
    return fresh.copy(rows = merged,
        nextOffset = if (prefixMatches) previous.nextOffset else fresh.nextOffset)
}
