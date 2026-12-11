package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.metadata.discogs.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun discogsTaxonomySeeds(
    home: DiscogsHomePageSnapshot,
    genre: DiscogsGenrePageSnapshot,
    probed: List<DiscogsEditorialCandidate> = emptyList(),
): List<NativeGenreObservation> = dynamicNativeGenres(
    home.landingGenres + observedDiscogsGenres(home.releases + genre.releases + probed),
    setOf(BuiltInProviderKeys.DISCOGS),
)

/** Separate discovery frontier, never mutates editorial shelves or their cursors.
 * All calls reuse the session's existing source reader and shared rate budget.
 * No automatic background scan. Evidence expires before the provider deadline.
 */
internal class DiscogsGenreDiscoverySession(
    private val scope: CoroutineScope,
    private val source: DiscogsTaxonomyProbeSource,
    private val gate: () -> ProviderPolicyGate? = { ProviderRuntime.gateOrNull() },
    private val nowMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private val _evidence = MutableStateFlow<List<DiscogsEditorialCandidate>>(emptyList())
    val evidence = _evidence.asStateFlow()
    private var owner: ProviderPolicyGate? = null
    private var lease: ProviderReadLease? = null
    private var job: Job? = null
    private var expiry: Job? = null
    private var startedAt: Long? = null
    private var retryAt: Long? = null
    private var frontier = DiscogsTaxonomyProbeBatch()

    private val lifetime = 5L * 60 * 60 * 1000

    private fun isCurrent(): Boolean =
        owner === gate() && lease?.isCurrent() == true &&
            startedAt?.let { nowMillis() - it in 0L until lifetime } == true

    private fun clear() {
        job?.cancel()
        expiry?.cancel()
        job = null
        expiry = null
        owner = null
        lease = null
        startedAt = null
        retryAt = null
        frontier = DiscogsTaxonomyProbeBatch()
        _evidence.value = emptyList()
    }

    fun purgeRevoked() {
        if (!isCurrent()) clear()
    }

    fun currentEvidence(): List<DiscogsEditorialCandidate> =
        if (isCurrent()) _evidence.value else emptyList()

    fun load(seeds: List<NativeGenreObservation>,
             communityHintsNow: () -> List<LastFmCommunityGenreEvidence> = { emptyList() }) {
        purgeRevoked()
        val current = gate() ?: return
        val access = ProviderReadLease.acquire(current, listOf(
            ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.DISCOGS,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.DISCOGS,
        )) ?: return
        val now = nowMillis()
        if (job?.isActive == true || retryAt?.let { now < it } == true) return
        val observed = dynamicNativeGenres(seeds + observedDiscogsGenres(frontier.evidence),
            setOf(BuiltInProviderKeys.DISCOGS))
        if (observed.none { it.key !in frontier.sampled || it.key in frontier.continuations }) return
        owner = current
        lease = access
        if (startedAt == null) {
            startedAt = now
            expiry = scope.launch {
                delay(lifetime)
                if (!isCurrent()) clear()
            }
        }
        retryAt = now + 60_000L
        val initial = frontier
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val result = withContext(Dispatchers.IO) {
                probeDiscogsGenreTaxonomy(source, seeds, initial, communityHintsNow = communityHintsNow)
            }
            if (lease !== access || !isCurrent()) return@launch
            frontier = result
            _evidence.value = result.evidence
            val waitMs = (result.interruption as? DiscogsEditorialResult.Throttled)
                ?.retryAfterSeconds?.coerceIn(0, 86_400)?.times(1000L) ?: 0L
            retryAt = nowMillis() + maxOf(60_000L, waitMs)
        }
        job = task
        val unregister = access.cancelJobOnRevoke(task)
        task.invokeOnCompletion { unregister() }
        task.start()
    }
}
