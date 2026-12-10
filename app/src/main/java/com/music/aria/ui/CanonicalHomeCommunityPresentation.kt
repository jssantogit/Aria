package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRange
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.ui.screens.CanonicalCatalogSearchRow

/** Explicitly different from a weekly trend or a sampled community ranking. */
internal const val CANONICAL_CUMULATIVE_CHART_HEADING = "Mais ouvidas de todos os tempos · ListenBrainz"

/** Distinct provider-owned signals; no duplication of all-time and WEEK charts. */
internal data class CanonicalHomeCommunityShelves(
    val community: HomeShelf?,
    val weeklyArtists: HomeShelf?,
    val weeklyTrending: HomeShelf?,
)

@Composable
internal fun rememberCanonicalHomeCommunityShelves(
    cachedRows: List<CanonicalCatalogSearchRow>,
    publicPopularity: List<ListenBrainzPopularityEvidence>,
    sitewide: CanonicalSitewideDiscoveryState,
    nowMs: Long,
    authorized: Boolean,
    communityHeading: String,
    trendingHeading: String,
): CanonicalHomeCommunityShelves = remember(
    cachedRows, publicPopularity, sitewide, nowMs, authorized, communityHeading,
    trendingHeading,
) {
    projectCanonicalHomeCommunityShelves(cachedRows, publicPopularity, sitewide,
        nowMs, authorized, communityHeading, trendingHeading)
}

/** Pure projection used by the UI and the authorized cold-Home audit. */
internal fun projectCanonicalHomeCommunityShelves(
    cachedRows: List<CanonicalCatalogSearchRow>,
    publicPopularity: List<ListenBrainzPopularityEvidence>,
    sitewide: CanonicalSitewideDiscoveryState,
    nowMs: Long,
    authorized: Boolean,
    communityHeading: String,
    trendingHeading: String,
): CanonicalHomeCommunityShelves {
    if (!authorized) return CanonicalHomeCommunityShelves(null, null, null)
    val fresh = canonicalSitewideDiscoveryIsFresh(sitewide, nowMs)
    val weeklyRange = sitewide.range == ListenBrainzSitewideRange.WEEK
    val chart = if (fresh) canonicalSitewideCommunityShelf(
        // Fresh exact Recording evidence wins over a duplicate local projection.
        rows = sitewide.verifiedRows + cachedRows,
        rankings = sitewide.recordings,
        heading = if (weeklyRange) trendingHeading else CANONICAL_CUMULATIVE_CHART_HEADING,
    )?.copy(catalogRole = if (weeklyRange) CatalogShelfRole.HOME_PUBLIC_WEEKLY_SONGS
        else CatalogShelfRole.HOME_PUBLIC_CUMULATIVE_SONGS) else null
    val community = chart ?: canonicalPublicPopularityShelf(
        rows = cachedRows, evidence = publicPopularity, heading = communityHeading,
    )?.copy(catalogRole = CatalogShelfRole.HOME_PUBLIC_SAMPLE_SONGS)
    val artists = canonicalHomeChartArtistsShelf(sitewide,cachedRows,nowMs)
    return CanonicalHomeCommunityShelves(community, artists, chart.takeIf { weeklyRange })
}

/**
 * Home section order and gating live outside the 64 KiB AriaApp method.
 * Preserves independent editorial, chart, community, personal and local data.
 */
@Composable
internal fun rememberCanonicalHomeDisplayShelves(
    local: List<HomeShelf>,
    selected: CatalogEditorialSelection,
    playlists: HomeShelf?,
    territories: HomeShelf?,
    community: HomeShelf?,
    personal: HomeShelf?,
    weeklyArtists: HomeShelf?,
    musicBrainzPaging: CanonicalHomePageSnapshot = CanonicalHomePageSnapshot(),
    appleHomePool: List<ItunesEditorialRelease> = emptyList(),
    appleRevealedCount: Int = 0,
    discogsPaging: DiscogsHomePageSnapshot = DiscogsHomePageSnapshot(),
    amsPaging: AmsEditorialPaging? = null,
    todayIsoDate: String = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString(),
): List<HomeShelf> = remember(
    local, selected, playlists, territories, community, personal, weeklyArtists,
    musicBrainzPaging, appleHomePool, appleRevealedCount, discogsPaging, amsPaging, todayIsoDate,
) {
    projectCanonicalHomeDisplay(
        canonicalHomeShelves = local,
        selection = selected,
        publicPlaylistShelf = playlists,
        countryChartShelf = territories,
        communityShelf = community,
        personalRecommendationShelf = personal,
        chartArtistsShelf = weeklyArtists,
        musicBrainzPaging = musicBrainzPaging,
        appleHomePool = appleHomePool,
        appleRevealedCount = appleRevealedCount,
        discogsPaging = discogsPaging,
        amsPaging = amsPaging,
        todayIsoDate = todayIsoDate,
    )
}
