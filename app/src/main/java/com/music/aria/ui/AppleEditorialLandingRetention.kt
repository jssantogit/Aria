package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AppleEditorialLoad
import com.music.aria.data.catalog.metadata.AppleEditorialProbeReport
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease

internal fun AppleEditorialLoad.probeReportForRetention(): AppleEditorialProbeReport? = when (this) {
    is AppleEditorialLoad.Success -> probeReport
    is AppleEditorialLoad.Failure -> probeReport
}

/** Bounded or possibly truncated successful search is not a transport error.
 * Only actual failed requests establish an interrupted successful sample. */
internal fun appleEditorialProbeInterrupted(result: AppleEditorialLoad): Boolean =
    (result.probeReportForRetention()?.failedRequests ?: 0) > 0

/** A nonempty interrupted sample must not evict a coherent fresh landing.
 * Keep only within the original current authorization and freshness window.
 * A newly returned conflicting product is not silently reconciled to the
 * old display; defer to the new verified generation in that case. */
internal fun appleRetainInterruptedEditorialLanding(
    result: AppleEditorialLoad,
    previous: List<ItunesEditorialRelease>,
    previousAt: Long,
    now: Long,
    previousLeaseCurrent: Boolean,
): Boolean {
    if (!appleEditorialProbeInterrupted(result) ||
        result !is AppleEditorialLoad.Success ||
        !previousLeaseCurrent || previous.isEmpty() ||
        previousAt <= 0L || now - previousAt !in 0L until 6L * 60L * 60L * 1000L
    ) return false
    val old = previous.associateBy { it.appleScopedId }
    return result.releases.none { row ->
        val prior = old[row.appleScopedId] ?: return@none false
        row.storefront != prior.storefront || row.appleCollectionId != prior.appleCollectionId ||
            row.artistId != prior.artistId || row.title != prior.title ||
            row.artistName != prior.artistName || row.genre != prior.genre ||
            row.releaseDate != prior.releaseDate || row.format != prior.format
    }
}
