package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime
import kotlinx.coroutines.delay

internal data class NativeItunesGenrePopularityUi(
    val snapshot: NativeGenrePopularitySnapshot?,
    val evidence: List<NativeGenreRecordingEvidence>,
    val community: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>? = null,
)

/** Route-scoped, optional public metrics. Never wait for this request before
 * rendering releases. Memo expiry is checked even without user interaction. */
@Composable
internal fun rememberNativeItunesGenrePopularity(
    viewModel: MainViewModel,
    tag: String?,
    enabled: Boolean,
    releases: UiState<List<ItunesEditorialRelease>>?,
    genreLabel: String? = null,
): NativeItunesGenrePopularityUi {
    val memo = viewModel.itunesGenreVerifiedRecordings
    val revision by memo.revision.collectAsStateWithLifecycle()
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val demandLease = remember(tag, enabled, policy) {
        if (!enabled || tag == null) null else genreIdentityDemandLease(BuiltInProviderKeys.ITUNES)
    }
    val lease = remember(tag, enabled, policy) {
        if (!enabled || tag == null) null else ProviderReadLease.acquire(
            ProviderRuntime.gateOrNull(), listOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
                ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ,
            ),
        )
    }
    val readyForProbe = (releases as? UiState.Success)?.data?.isNotEmpty() == true
    LaunchedEffect(tag, demandLease, readyForProbe) {
        if (tag == null || !readyForProbe || demandLease?.isCurrent() != true) return@LaunchedEffect
        while (demandLease.isCurrent()) {
            viewModel.probeNativeItunesGenreIdentities(tag)
            // The ViewModel budget persists across navigation; an empty or
            // ambiguous batch must not trigger immediate repeat requests.
            delay(5L * 60 * 1000)
        }
    }
    var tick by remember(tag, enabled) { mutableStateOf(0L) }
    LaunchedEffect(tag, enabled) {
        if (enabled && tag != null) while (true) {
            delay(15_000)
            memo.purgeRevoked()
            tick++
        }
    }
    val evidence = remember(tag, enabled, releases, revision, tick, policy, demandLease) {
        if (tag == null || demandLease?.isCurrent() != true) emptyList()
        else memo.evidenceFor(tag, "br", (releases as? UiState.Success)?.data.orEmpty())
            .filter { nativeItunesGenreAlbumRoute(it) != null }
    }
    var snapshot by remember(tag, lease) {
        mutableStateOf<NativeGenrePopularitySnapshot?>(null)
    }
    LaunchedEffect(tag, lease, evidence) {
        if (tag == null || evidence.isEmpty() || lease?.isCurrent() != true) return@LaunchedEffect
        while (lease.isCurrent()) {
            snapshot = viewModel.measureNativeItunesGenrePopularity(tag, evidence)
                ?.takeIf { lease.isCurrent() }
            // Success uses the existing client cache; failures do not cause
            // a rapid retry loop or block the underlying genre page.
            delay(if (snapshot != null) 6L * 60 * 60 * 1000 else 5L * 60 * 1000)
        }
    }
    val community = rememberLastFmGenreDiscovery(
        reader = viewModel.lastFmCommunityReader,
        route = tag,
        label = genreLabel,
        provider = BuiltInProviderKeys.ITUNES,
        enabled = enabled,
        evidence = evidence,
    )
    return if (demandLease?.isCurrent() == true)
        NativeItunesGenrePopularityUi(snapshot.takeIf { lease?.isCurrent() == true }, evidence, community)
    else NativeItunesGenrePopularityUi(null, emptyList())
}
