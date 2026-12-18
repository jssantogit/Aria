package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebPage
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence.PlaylistHint
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull

internal const val AMS_ARCHIVE_RELEASE_BATCH = 4
internal const val AMS_ARCHIVE_SEARCH_LIMIT = 12

internal data class AmsArchiveHydrationProgress(
    val examined: Int,
    val admitted: Int,
    val remaining: Int,
    val routeCurrent: Boolean,
)

/**
 * This method has no entry point in background work, playlist evaluation, or regular
 * restore. Invoke only after the person explicitly accepts sharing release search
 * terms with Apple Music. Input and offsets stay in memory in the explicit workflow.
 */
internal suspend fun hydrateAmsPlaylistArchiveBatch(
    hints: List<PlaylistHint>,
    offset: Int,
    market: String,
    confirmedReleaseSearch: Boolean,
    current: () -> Boolean,
    onRevoked: (kotlinx.coroutines.Job) -> (() -> Unit),
    search: suspend (query: String, limit: Int) -> AppleMusicWebPage?,
    album: suspend (id: String) -> AppleMusicWebAlbum?,
    remember: suspend (AppleMusicWebAlbum) -> Unit,
): AmsArchiveHydrationProgress {
    require(offset in 0..hints.size)
    var examined = 0
    var admitted = 0
    if (!confirmedReleaseSearch || !current())
        return AmsArchiveHydrationProgress(examined, admitted, hints.size - offset, current())
    for (index in offset until minOf(hints.size, offset + AMS_ARCHIVE_RELEASE_BATCH)) {
        if (!current()) break
        val hint = hints[index]
        val term = hint.amsReleaseSearchTerm()
        examined++
        if (term == null) continue
        // Cap each release to one first search page and up to one complete
        // first album page. An ambiguous search performs no album requests.
        val release = onRevoked(currentCoroutineContext().job)
        try {
            val proven = withTimeoutOrNull(5_000) {
                if (!current()) return@withTimeoutOrNull null
                val result = search(term, AMS_ARCHIVE_SEARCH_LIMIT) ?: return@withTimeoutOrNull null
                if (!current() || result.hasMore || result.page != 1 ||
                    result.unresolvedReferences != 0 || result.items.size > AMS_ARCHIVE_SEARCH_LIMIT)
                    return@withTimeoutOrNull null
                val candidate = result.items.filter { hint.amsReleaseCandidate(it, market) }
                    .singleOrNull() ?: return@withTimeoutOrNull null
                album(candidate.id)?.takeIf { current() && hint.provesAmsRelease(candidate, it) }
            }
            if (proven != null && current()) {
                remember(proven)
                admitted++
            }
        } finally {
            release()
        }
    }
    return AmsArchiveHydrationProgress(examined, admitted, hints.size - offset - examined, current())
}
