package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun itunesGenreSeedProducts(
    home: UiState<List<ItunesEditorialRelease>>,
    genres: Map<String, UiState<List<ItunesEditorialRelease>>>,
): List<ItunesEditorialRelease> =
    (home as? UiState.Success)?.data.orEmpty() +
        genres.values.flatMap { (it as? UiState.Success)?.data.orEmpty() }

/** Main-scope session. Independent Last.fm hints never authorize iTunes
 * membership. A bounded batch on a visible surface resumes the frontier on
 * subsequent visits, rather than scanning continuously in the background. */
internal class ItunesGenreDiscoverySession(
    private val scope: CoroutineScope,
    private val gate: () -> ProviderPolicyGate? = { ProviderRuntime.gateOrNull() },
    private val source: AppleNativeGenreSearchSource = ItunesNativeGenreSearchSource(),
    private val nowMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private val _evidence = MutableStateFlow<List<ItunesEditorialRelease>>(emptyList())
    val evidence = _evidence.asStateFlow()
    private var owner: ProviderPolicyGate? = null
    private var lease: ProviderReadLease? = null
    private var job: Job? = null
    private var completed = emptySet<String>()
    private var lastAttempt: Long? = null
    private var startedAt: Long? = null
    private var expiry: Job? = null
    private val lifetime = 5L * 60 * 60 * 1000

    private fun isCurrent(): Boolean =
        owner === gate() && lease?.isCurrent() == true &&
            startedAt?.let { nowMillis() - it in 0L until lifetime } == true

    fun purgeRevoked() {
        if (!isCurrent()) {
            job?.cancel()
            expiry?.cancel()
            job = null
            expiry = null
            owner = null
            lease = null
            completed = emptySet()
            lastAttempt = null
            startedAt = null
            _evidence.value = emptyList()
        }
    }

    /** Safe for the UI and route resolver, without mutating state during compose. */
    fun currentEvidence(): List<ItunesEditorialRelease> =
        if (isCurrent()) _evidence.value else emptyList()

    fun load(seeds: List<ItunesEditorialRelease>,
             communityHintsNow: () -> List<LastFmCommunityGenreEvidence> = { emptyList() }) {
        purgeRevoked()
        val current = gate() ?: return
        val access = ProviderReadLease.acquire(current, listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
        )) ?: return
        if (job?.isActive == true) return
        val now = nowMillis()
        if (lastAttempt?.let { now - it in 0L until 60_000L } == true) return
        val previousEvidence = currentEvidence()
        if (seeds.isEmpty() && previousEvidence.isEmpty()) return
        val completedSnapshot = completed
        owner = current
        lease = access
        lastAttempt = now
        if (startedAt == null) {
            startedAt = now
            expiry = scope.launch {
                delay(lifetime)
                if (!isCurrent()) purgeRevoked()
            }
        }

        val task = scope.launch(start = CoroutineStart.LAZY) {
            val result = withContext(Dispatchers.IO + ItunesSpeculativeRequest) {
                // Merging, identity grouping and taxonomy interpretation can
                // traverse thousands of rows. Never do this on the UI scope.
                val products = (seeds + previousEvidence).distinct()
                if (!access.isCurrent() || current !== gate() ||
                    observedItunesGenres(products, "br").none { it.key.nativeId !in completedSnapshot }
                ) return@withContext null
                val batch = probeItunesGenreTaxonomy(source, products, completedLabels = completedSnapshot,
                    communityHintsNow = communityHintsNow)
                batch.copy(evidence = batch.evidence.distinct())
            } ?: return@launch
            if (owner !== current || lease !== access || !isCurrent()) return@launch
            // Raw rows are retained for conflict detection, never used as a
            // replacement for the existing exact-match album shelf.
            completed = completedSnapshot + (result.attemptedLabels - result.failedLabels)
            _evidence.value = result.evidence
        }
        job = task
        val unregister = access.cancelJobOnRevoke(task)
        task.invokeOnCompletion { unregister() }
        task.start()
    }
}
