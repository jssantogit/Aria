package com.music.aria.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.AuthorizedLastFmPublicGenreReader
import com.music.aria.data.providers.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Own community lease and lifecycle, independent of the chart request.
 * A refresh or policy change cancels the old effect; an empty batch does not
 * spend the remote request budget. The consumer still revalidates every proof. */
@Composable
internal fun <T> rememberLastFmGenreDiscovery(
    reader: AuthorizedLastFmPublicGenreReader,
    route: String?,
    label: String?,
    provider: ProviderKey,
    enabled: Boolean,
    evidence: List<T>,
    generation: Long = 0L,
): LastFmGenreDiscoverySnapshot<T>? {
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val lease = remember(route, label, provider, enabled, policy) {
        if (!enabled || route.isNullOrBlank() || label.isNullOrBlank()) null
        else ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),
            lastFmGenreDiscoveryCapabilities(provider))
    }
    val live by rememberUpdatedState(evidence)
    var snapshot by remember(route, label, provider, lease, generation) {
        mutableStateOf<LastFmGenreDiscoverySnapshot<T>?>(null)
    }
    LaunchedEffect(route, label, provider, lease, evidence, generation) {
        if (route == null || label == null || evidence.isEmpty() ||
            lease?.isCurrent() != true) {
            snapshot = null
            return@LaunchedEffect
        }
        while (lease.isCurrent()) {
            val result = try {
                readLastFmGenreDiscovery(reader, route, label, provider) {
                    if (lease.isCurrent()) live else emptyList()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            coroutineContext.ensureActive()
            snapshot = result?.takeIf { lease.isCurrent() }
            // Recheck the actual cached response rather than sleeping for six
            // hours after a credential change. Valid cache hits spend no quota.
            if (result != null && result.hints.isNotEmpty()) {
                while (lease.isCurrent() && result.isCurrent()) delay(15_000)
            } else delay(15L * 60 * 1000)
        }
    }
    // Periodic check also covers credential rotation/TTL when no other UI state changes.
    var freshnessTick by remember(route, label, provider, lease) { mutableStateOf(0L) }
    LaunchedEffect(route, label, provider, lease) {
        if (lease?.isCurrent() == true) while (lease.isCurrent()) {
            delay(15_000)
            freshnessTick++
        }
    }
    return remember(snapshot, lease, evidence, freshnessTick) {
        snapshot?.takeIf { lease?.isCurrent() == true && evidence.isNotEmpty() && it.isCurrent() }
    }
}

/** Observe both permission changes and MB discovery publication. */
@Composable
internal fun rememberGenreCommunityAccess(): Set<ProviderKey> {
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    return remember(policy) {
        listOf(BuiltInProviderKeys.ITUNES, BuiltInProviderKeys.APPLE_MUSIC_WEB,
            BuiltInProviderKeys.DISCOGS, BuiltInProviderKeys.MUSICBRAINZ)
            .filter { provider ->
                ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),
                    lastFmGenreDiscoveryCapabilities(provider))?.isCurrent() == true
            }.toSet()
    }
}

@Composable
internal fun rememberMusicBrainzCommunityRows(
    viewModel: MainViewModel, tag: String?,
): List<com.music.aria.ui.screens.CanonicalCatalogSearchRow> {
    val session by viewModel.musicBrainzGenreDiscovery.collectAsStateWithLifecycle()
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    var freshnessTick by remember(tag, session) { mutableStateOf(0L) }
    LaunchedEffect(tag, session, policy) {
        if (tag == null) return@LaunchedEffect
        val provider = BuiltInProviderKeys.MUSICBRAINZ
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),
            lastFmGenreDiscoveryCapabilities(provider)) ?: return@LaunchedEffect
        while (lease.isCurrent()) {
            freshnessTick++
            val refreshed = try {
                viewModel.refreshMusicBrainzGenreDiscovery(tag)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            delay(if (refreshed) 15_000L else 60_000L)
        }
    }
    return remember(session, policy, tag, freshnessTick) {
        tag?.let(viewModel::currentMusicBrainzGenreDiscovery).orEmpty()
    }
}
