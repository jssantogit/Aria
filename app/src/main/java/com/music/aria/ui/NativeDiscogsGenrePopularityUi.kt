package com.music.aria.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.*
import kotlinx.coroutines.delay

internal data class NativeDiscogsGenrePopularityUi(
    val snapshot: DiscogsGenrePopularitySnapshot?,
    val evidence: List<DiscogsGenreRecordingProof>,
    val community: LastFmGenreDiscoverySnapshot<DiscogsGenreRecordingProof>? = null,
)

@Composable
internal fun rememberNativeDiscogsGenrePopularity(
    viewModel: MainViewModel,
    tag: String?,
    enabled: Boolean,
    shelves: UiState<List<HomeShelf>>?,
    paging: DiscogsGenrePageSnapshot,
    genreLabel: String? = null,
): NativeDiscogsGenrePopularityUi {
    val session = viewModel.discogsNativeCatalog
    val memo = session.genreRecordingMemo
    val revision by memo.revision.collectAsStateWithLifecycle()
    val generation by session.genreEditorialGeneration.collectAsStateWithLifecycle()
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val demandLease = remember(tag, enabled, policy) {
        if (!enabled || tag == null) null else genreIdentityDemandLease(BuiltInProviderKeys.DISCOGS)
    }
    val lease = remember(tag, enabled, policy) {
        if (!enabled || tag == null) null else ProviderReadLease.acquire(
            ProviderRuntime.gateOrNull(), listOf(
                ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.DISCOGS,
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.DISCOGS,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ,
            ),
        )
    }
    val ready = paging.tag == tag && paging.releases.isNotEmpty() && shelves is UiState.Success
    LaunchedEffect(tag, demandLease, ready, generation) {
        if (tag == null || !ready || demandLease?.isCurrent() != true) return@LaunchedEffect
        while (demandLease.isCurrent()) {
            session.probeGenreRecordingProof(tag)
            delay(5L * 60 * 1000)
        }
    }
    var tick by remember(tag, demandLease) { mutableStateOf(0L) }
    LaunchedEffect(tag, demandLease) {
        if (tag != null && demandLease?.isCurrent() == true) while (demandLease.isCurrent()) {
            delay(15_000)
            memo.purgeRevoked()
            tick++
        }
    }
    val evidence = remember(tag, demandLease, shelves, paging, revision, generation, tick) {
        if (tag == null || demandLease?.isCurrent() != true) emptyList()
        else session.currentGenreRecordingProof(tag)
    }
    var snapshot by remember(tag, lease, generation) {
        mutableStateOf<DiscogsGenrePopularitySnapshot?>(null)
    }
    LaunchedEffect(tag, lease, evidence, generation) {
        if (tag == null || evidence.isEmpty() || lease?.isCurrent() != true) return@LaunchedEffect
        while (lease.isCurrent()) {
            snapshot = viewModel.measureDiscogsGenrePopularity(tag, evidence)?.takeIf { lease.isCurrent() }
            delay(if (snapshot != null) 6L * 60 * 60 * 1000 else 5L * 60 * 1000)
        }
    }
    val community = rememberLastFmGenreDiscovery(
        reader = viewModel.lastFmCommunityReader,
        route = tag,
        label = genreLabel,
        provider = BuiltInProviderKeys.DISCOGS,
        enabled = enabled,
        evidence = evidence,
        generation = generation,
    )
    return if (demandLease?.isCurrent() == true) NativeDiscogsGenrePopularityUi(snapshot.takeIf { lease?.isCurrent() == true }, evidence, community)
        else NativeDiscogsGenrePopularityUi(null, emptyList())
}
