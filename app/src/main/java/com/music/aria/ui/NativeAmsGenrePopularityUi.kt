package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime
import kotlinx.coroutines.delay

/** Optional cache-backed metrics; no new source discovery is required for
 * the AMS page to render. Recheck original identity grants on every revision. */
@Composable
internal fun rememberNativeAmsGenrePopularity(
    viewModel: MainViewModel,
    tag: String?,
    enabled: Boolean,
    shelves: UiState<List<HomeShelf>>?,
    genreLabel: String? = null,
): NativeItunesGenrePopularityUi {
    val memo = viewModel.itunesGenreVerifiedRecordings
    val revision by memo.revision.collectAsStateWithLifecycle()
    val ownMemo = viewModel.amsGenreIdentityMemo
    val ownRevision by ownMemo.revision.collectAsStateWithLifecycle()
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val demandLease = remember(tag, enabled, policy) {
        if (!enabled || tag == null) null else genreIdentityDemandLease(BuiltInProviderKeys.APPLE_MUSIC_WEB)
    }
    val lease = remember(tag, enabled, policy) {
        if (!enabled || tag == null) null else ProviderReadLease.acquire(
            ProviderRuntime.gateOrNull(), listOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
                ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ,
            ),
        )
    }
    val readyForProbe = (shelves as? UiState.Success)?.data.orEmpty().any {
        it.catalogRole == com.music.aria.data.model.CatalogShelfRole.GENRE_STYLE_SONGS &&
            it.items.isNotEmpty()
    }
    LaunchedEffect(tag, demandLease, readyForProbe, policy) {
        if (tag == null || !readyForProbe || demandLease?.isCurrent() != true) return@LaunchedEffect
        while (demandLease.isCurrent()) {
            viewModel.probeAmsGenreIdentities(tag)
            delay(5L * 60 * 1000)
        }
    }
    var tick by remember(tag, enabled) { mutableStateOf(0L) }
    LaunchedEffect(tag, demandLease) {
        if (tag != null && demandLease?.isCurrent() == true) while (demandLease.isCurrent()) {
            delay(15_000)
            memo.purgeRevoked()
            ownMemo.purgeRevoked()
            tick++
        }
    }
    val evidence = remember(tag, shelves, demandLease, revision, ownRevision, tick, policy) {
        if (tag == null || demandLease?.isCurrent() != true) emptyList()
        else viewModel.currentAmsGenreRecordingEvidence(tag)
    }
    var snapshot by remember(tag, lease) { mutableStateOf<NativeGenrePopularitySnapshot?>(null) }
    LaunchedEffect(tag, lease, evidence) {
        if (tag == null || evidence.isEmpty() || lease?.isCurrent() != true) return@LaunchedEffect
        while (lease.isCurrent()) {
            snapshot = viewModel.measureAmsGenrePopularity(tag, evidence)?.takeIf { lease.isCurrent() }
            delay(if (snapshot != null) 6L * 60 * 60 * 1000 else 5L * 60 * 1000)
        }
    }
    val community = rememberLastFmGenreDiscovery(
        reader = viewModel.lastFmCommunityReader,
        route = tag,
        label = genreLabel,
        provider = BuiltInProviderKeys.APPLE_MUSIC_WEB,
        enabled = enabled,
        evidence = evidence,
    )
    return if (demandLease?.isCurrent() == true) NativeItunesGenrePopularityUi(snapshot.takeIf { lease?.isCurrent() == true }, evidence, community)
        else NativeItunesGenrePopularityUi(null, emptyList())
}
