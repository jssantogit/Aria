package com.music.aria.data.catalog.metadata

import kotlinx.coroutines.CancellationException

/** A search probe is not a complete directory or proof of a parent edge.
 * Preserve source rows separately from the visible genre's exact-match pool.
 */
internal data class ItunesGenreProbeBatch(
    val observations: List<NativeGenreObservation>,
    val evidence: List<ItunesEditorialRelease>,
    val attemptedLabels: Set<String>,
    val failedLabels: Set<String>,
)

/**
 * Expand from labels actually observed in the iTunes storefront, not another
 * provider or a fixed dictionary. Each label is probed at most once per
 * successful traversal; callers can retry failed labels in a subsequent batch.
 * The budget applies to requests, never the total number of categories.
 */
internal suspend fun probeItunesGenreTaxonomy(
    source: AppleNativeGenreSearchSource,
    evidence: List<ItunesEditorialRelease>,
    completedLabels: Set<String> = emptySet(),
    storefront: String = "br",
    requestBudget: Int = 3,
    communityHints: List<LastFmCommunityGenreEvidence> = emptyList(),
    communityHintsNow: () -> List<LastFmCommunityGenreEvidence> = { communityHints },
): ItunesGenreProbeBatch {
    if (!storefront.matches(Regex("[a-z]{2}")) || requestBudget !in 1..3)
        return ItunesGenreProbeBatch(emptyList(), emptyList(), emptySet(), emptySet())
    val rows = evidence.toMutableList()
    val attempted = linkedSetOf<String>()
    val failed = linkedSetOf<String>()
    repeat(requestBudget) {
        val observed = observedItunesGenres(rows, storefront)
        val hints = lastFmCommunityHintsForNativeGenres(observed, communityHintsNow())
        // Unobserved community tags are not queries or route identities here.
        // Stable native ordering breaks ties and remains the complete fallback.
        val candidate = observed.filter {
            it.key.nativeId !in completedLabels && it.key.nativeId !in attempted
        }.sortedByDescending { hints[it.key] ?: 0L }.firstOrNull() ?: return@repeat
        val label = candidate.key.nativeId
        attempted += label
        val read = try {
            source.search(candidate.title, storefront)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            AppleEditorialLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
        }
        when (read) {
            is AppleEditorialLoad.Failure -> {
                failed += label
                // Do not fan out during provider failures or throttling.
                return ItunesGenreProbeBatch(observedItunesGenres(rows, storefront),
                    rows.toList(), attempted.toSet(), failed.toSet())
            }
            is AppleEditorialLoad.Success -> rows += read.releases
        }
    }
    return ItunesGenreProbeBatch(observedItunesGenres(rows, storefront),
        rows.toList(), attempted.toSet(), failed.toSet())
}
