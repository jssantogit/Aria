package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.*
import com.music.aria.data.settings.AppSettings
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
    private val community: AuthorizedLastFmPublicGenreReader = AuthorizedLastFmPublicGenreReader(),
    private val nowMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val endpoint: () -> String = { AppSettings.lastfmEndpoint.value },
    private val apiKey: () -> String = { AppSettings.lastfmApiKey.value },
) {
    private val _evidence = MutableStateFlow<List<ItunesEditorialRelease>>(emptyList())
    val evidence = _evidence.asStateFlow()
    private var owner: ProviderPolicyGate? = null
    private var lease: ProviderReadLease? = null
    private var job: Job? = null
    private var hintJob: Job? = null
    private var completed = emptySet<String>()
    private var lastAttempt: Long? = null
    private var hints = emptyList<LastFmCommunityGenreEvidence>()
    private var hintTicket: ProviderRequestTicket? = null
    private var hintGate: ProviderPolicyGate? = null
    private var hintCredential: String? = null

    private fun credentialFingerprint(): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest((endpoint() + "\u0000" + apiKey()).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun hintsCurrent(): Boolean =
        hintGate === gate() && hintTicket?.let { hintGate?.accept(it) } == true &&
            hintCredential == credentialFingerprint()

    fun purgeRevoked() {
        if (owner !== gate() || lease?.isCurrent() != true) {
            job?.cancel()
            job = null
            owner = null
            lease = null
            completed = emptySet()
            lastAttempt = null
            _evidence.value = emptyList()
        }
        if (!hintsCurrent()) {
            hintJob?.cancel()
            hintJob = null
            hints = emptyList()
            hintTicket = null
            hintGate = null
            hintCredential = null
        }
    }

    /** Safe for the UI and route resolver, without mutating state during compose. */
    fun currentEvidence(): List<ItunesEditorialRelease> =
        if (owner === gate() && lease?.isCurrent() == true) _evidence.value else emptyList()

    fun load(seeds: List<ItunesEditorialRelease>) {
        purgeRevoked()
        val current = gate() ?: return
        val access = ProviderReadLease.acquire(current, listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
        )) ?: return
        val products = (seeds + currentEvidence()).distinct()
        if (observedItunesGenres(products, "br").none { it.key.nativeId !in completed }) return
        if (job?.isActive == true) return
        val now = nowMillis()
        if (lastAttempt?.let { now - it in 0L until 60_000L } == true) return
        owner = current
        lease = access
        lastAttempt = now

        // Never block the first native batch on a slower optional source.
        if (hintJob?.isActive != true) {
            val ticket = current.open(ProviderCapability.COMMUNITY_DISCOVERY, BuiltInProviderKeys.LASTFM)
            if (ticket != null && isOfficialLastFmPublicConfiguration(endpoint(), apiKey())) {
                val credential = credentialFingerprint()
                hintGate = current
                hintTicket = ticket
                hintCredential = credential
                hintJob = scope.launch {
                    val result = withContext(Dispatchers.IO) { community.readTopTags() }
                    if (hintsCurrent() && credential == hintCredential && gate() === current &&
                        current.accept(ticket)) {
                        hints = (result as? LastFmPublicGenreRead.Success)?.evidence.orEmpty()
                    }
                }
            }
        }
        val availableHints = if (hintsCurrent()) hints else emptyList()
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val result = withContext(Dispatchers.IO) {
                probeItunesGenreTaxonomy(source, products, completedLabels = completed,
                    communityHints = availableHints)
            }
            if (owner !== current || lease !== access || gate() !== current || !access.isCurrent()) return@launch
            // Raw rows are retained for conflict detection, never used as a
            // replacement for the existing exact-match album shelf.
            _evidence.value = result.evidence.distinct()
            completed = completed + (result.attemptedLabels - result.failedLabels)
        }
        job = task
        val unregister = access.cancelJobOnRevoke(task)
        task.invokeOnCompletion { unregister() }
        task.start()
    }
}
