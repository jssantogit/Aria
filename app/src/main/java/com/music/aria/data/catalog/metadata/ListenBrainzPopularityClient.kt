package com.music.aria.data.catalog.metadata

import com.music.aria.BuildConfig
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCachedReadAccess
import com.music.aria.data.providers.RateLimitedProviderTransport
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import com.music.aria.ui.CatalogDecisionTrace
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

internal const val LISTENBRAINZ_PUBLIC_TTL_MS = 6L * 60 * 60 * 1_000
private const val LISTENBRAINZ_INCOMPLETE_TTL_MS = 15L * 60 * 1_000

/** Read-only popularity: public batch and sitewide reads; protected artist ranking requires independent opt-in. */
internal interface ListenBrainzPopularityTransport {
    /** Null means the protected artist route must not be contacted. */
    fun artistTopAccessVersion(): Long? = 0L
    suspend fun recordingPopularity(recordingMbids: List<String>): ListenBrainzPopularityHttpResponse
    suspend fun topRecordingsForArtist(artistMbid: String): ListenBrainzPopularityHttpResponse
    suspend fun sitewideRecordings(
        range: ListenBrainzSitewideRange, count: Int,
    ): ListenBrainzPopularityHttpResponse = ListenBrainzPopularityHttpResponse(503, "")
    suspend fun sitewideArtists(
        range: ListenBrainzSitewideRange, count: Int,
    ): ListenBrainzPopularityHttpResponse = ListenBrainzPopularityHttpResponse(503, "")
}

internal data class ListenBrainzPopularityHttpResponse(
    val status: Int,
    val body: String,
    val retryAfterSeconds: Long? = null,
    val rateLimitRemaining: Long? = null,
    val rateLimitResetInSeconds: Long? = null,
)

internal class KtorListenBrainzPopularityTransport(
    private val client: HttpClient = HttpClient(OkHttp) {
        install(HttpTimeout) {
            requestTimeoutMillis = 15_000L
            connectTimeoutMillis = 10_000L
            socketTimeoutMillis = 15_000L
        }
    },
    private val admission: RateLimitedProviderTransport = RateLimitedProviderTransport(),
    private val artistToken: () -> String? = {
        AppSettings.listenBrainzToken.value.takeIf { AppSettings.listenBrainzAuthenticatedArtistCharts.value }
    },
    private val artistRevision: () -> Long = { AppSettings.listenBrainzArtistChartRevision.get() },
) : ListenBrainzPopularityTransport {
    private fun approvedArtistToken(): String? = artistToken()?.takeIf {
        it.length in 16..256 && it.none { ch -> ch.isWhitespace() || ch.isISOControl() }
    }

    override fun artistTopAccessVersion(): Long? = artistRevision().takeIf { approvedArtistToken() != null }
    private suspend fun <T> authorized(block: suspend () -> T): T =
        admission.execute(
            capability = ProviderCapability.CHART_MOST_PLAYED,
            provider = BuiltInProviderKeys.LISTENBRAINZ,
            scheduleLimited = { task -> task() },
            networkCall = block,
        )

    override suspend fun recordingPopularity(recordingMbids: List<String>): ListenBrainzPopularityHttpResponse =
        authorized { recordingPopularityUnchecked(recordingMbids) }

    private suspend fun recordingPopularityUnchecked(recordingMbids: List<String>): ListenBrainzPopularityHttpResponse = measureMetadataHttp(
        provider = "listenbrainz",
        endpoint = "recording_popularity",
        status = { http: ListenBrainzPopularityHttpResponse -> http.status },
    ) {
        val response = client.post("https://api.listenbrainz.org/1/popularity/recording") {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.UserAgent,
                "Aria/${BuildConfig.VERSION_NAME} (https://github.com/jssantogit/Aria)")
            setBody(Json.encodeToString(mapOf("recording_mbids" to recordingMbids)))
        }
        ListenBrainzPopularityHttpResponse(
            status = response.status.value,
            body = if (response.status.value == 200) response.bodyAsText() else "",
            retryAfterSeconds = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull(),
            rateLimitRemaining = response.headers["X-RateLimit-Remaining"]?.toLongOrNull(),
            rateLimitResetInSeconds = response.headers["X-RateLimit-Reset-In"]?.toLongOrNull(),
        )
    }

    override suspend fun topRecordingsForArtist(artistMbid: String): ListenBrainzPopularityHttpResponse {
        val version = artistTopAccessVersion() ?: return ListenBrainzPopularityHttpResponse(401, "")
        val token = approvedArtistToken() ?: return ListenBrainzPopularityHttpResponse(401, "")
        return authorized {
            if (artistTopAccessVersion() != version || approvedArtistToken() != token)
                ListenBrainzPopularityHttpResponse(401, "")
            else topRecordingsForArtistUnchecked(artistMbid, token).takeIf {
                artistTopAccessVersion() == version && approvedArtistToken() == token
            } ?: ListenBrainzPopularityHttpResponse(401, "")
        }
    }

    private suspend fun topRecordingsForArtistUnchecked(artistMbid: String, token: String): ListenBrainzPopularityHttpResponse = measureMetadataHttp(
        provider = "listenbrainz",
        endpoint = "artist_top",
        status = { http: ListenBrainzPopularityHttpResponse -> http.status },
    ) {
        val response = client.get("https://api.listenbrainz.org/1/popularity/top-recordings-for-artist/$artistMbid") {
            header(HttpHeaders.Authorization, "Token $token")
            header(HttpHeaders.UserAgent,
                "Aria/${BuildConfig.VERSION_NAME} (https://github.com/jssantogit/Aria)")
        }
        ListenBrainzPopularityHttpResponse(
            status = response.status.value,
            body = if (response.status.value == 200) response.bodyAsText() else "",
            retryAfterSeconds = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull(),
            rateLimitRemaining = response.headers["X-RateLimit-Remaining"]?.toLongOrNull(),
            rateLimitResetInSeconds = response.headers["X-RateLimit-Reset-In"]?.toLongOrNull(),
        )
    }
    override suspend fun sitewideRecordings(
        range: ListenBrainzSitewideRange, count: Int,
    ): ListenBrainzPopularityHttpResponse = authorized { sitewideRecordingsUnchecked(range, count) }

    override suspend fun sitewideArtists(
        range: ListenBrainzSitewideRange, count: Int,
    ): ListenBrainzPopularityHttpResponse = authorized { sitewideRecordingsUnchecked(range, count, artists = true) }

    private suspend fun sitewideRecordingsUnchecked(
        range: ListenBrainzSitewideRange, count: Int, artists: Boolean = false,
    ): ListenBrainzPopularityHttpResponse = measureMetadataHttp(
        provider = "listenbrainz",
        endpoint = if (artists) "sitewide_artists" else "sitewide_recordings",
        status = { http: ListenBrainzPopularityHttpResponse -> http.status },
    ) {
        val entity = if (artists) "artists" else "recordings"
        val response = client.get("https://api.listenbrainz.org/1/stats/sitewide/$entity") {
            header(HttpHeaders.UserAgent,
                "Aria/${BuildConfig.VERSION_NAME} (https://github.com/jssantogit/Aria)")
            parameter("range", range.apiValue)
            parameter("count", count)
            parameter("offset", 0)
        }
        ListenBrainzPopularityHttpResponse(
            status = response.status.value,
            body = if (response.status.value == 200) response.bodyAsText() else "",
            retryAfterSeconds = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull(),
            rateLimitRemaining = response.headers["X-RateLimit-Remaining"]?.toLongOrNull(),
            rateLimitResetInSeconds = response.headers["X-RateLimit-Reset-In"]?.toLongOrNull(),
        )
    }
}

/** Shared per-process one-request-per-second budget for public calls and scrobbles. */
internal class ListenBrainzRateLimiter(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val waitMillis: suspend (Long) -> Unit = { delay(it) },
) {
    private val mutex = Mutex()
    private var lastStart: Long? = null
    private var serverResetNotBeforeMs: Long? = null

    suspend fun <T> run(block: suspend () -> T): T {
        // Serialize request START times, not response latency. The global
        // playlist search can take 30-90 seconds: holding this mutex for the
        // whole HTTP call would stall sitewide charts, scrobbles and Home.
        mutex.lock()
        try {
            val now = nowMillis()
            val spacing = lastStart?.let { 1_000L - (now - it) } ?: 0L
            val reset = serverResetNotBeforeMs?.let { it - now } ?: 0L
            val wait = maxOf(spacing, reset)
            if (wait > 0L) waitMillis(wait)
            lastStart = nowMillis()
        } finally {
            mutex.unlock()
        }
        return block()
    }

    /** Follow the server's reset budget for both public reads and scrobbles. */
    suspend fun observeRateLimit(remaining: Long?, resetInSeconds: Long?) {
        if (remaining != 0L || resetInSeconds == null || resetInSeconds <= 0L) return
        mutex.lock()
        try {
            val until = nowMillis() + resetInSeconds.coerceAtMost(300L) * 1_000L
            serverResetNotBeforeMs = maxOf(serverResetNotBeforeMs ?: until, until)
        } finally {
            mutex.unlock()
        }
    }
}

internal object ListenBrainzRequestBudget {
    val limiter = ListenBrainzRateLimiter()
}

internal sealed interface ListenBrainzPopularityFetchResult {
    data class Success(
        val observations: List<ListenBrainzPopularityEvidence>,
        val fetchedAtMs: Long,
        val fromCache: Boolean,
    ) : ListenBrainzPopularityFetchResult
    data object InvalidRequest : ListenBrainzPopularityFetchResult
    data object Unavailable : ListenBrainzPopularityFetchResult
    data object Malformed : ListenBrainzPopularityFetchResult
}

internal sealed interface ListenBrainzArtistTopFetchResult {
    data class Success(
        val recordings: List<ListenBrainzArtistTopRecording>,
        val fetchedAtMs: Long,
        val fromCache: Boolean,
    ) : ListenBrainzArtistTopFetchResult
    data object InvalidRequest : ListenBrainzArtistTopFetchResult
    data object Unavailable : ListenBrainzArtistTopFetchResult
    data object Malformed : ListenBrainzArtistTopFetchResult
}

internal sealed interface ListenBrainzSitewideFetchResult {
    data class Success(
        val recordings: List<ListenBrainzSitewideRecording>,
        val range: ListenBrainzSitewideRange,
        val lastUpdatedSeconds: Long?,
        val fetchedAtMs: Long,
        val fromCache: Boolean,
    ) : ListenBrainzSitewideFetchResult
    data class HttpFailure(val status: Int) : ListenBrainzSitewideFetchResult
    data object InvalidRequest : ListenBrainzSitewideFetchResult
    data object Unavailable : ListenBrainzSitewideFetchResult
    data object Malformed : ListenBrainzSitewideFetchResult
}

/**
 * A small in-memory TTL avoids repeated public requests when switching tabs.
 * Only verified responses are cached. This does not persist personal data.
 * Network failure never converts missing data to zero or claims a live chart.
 */
internal class ListenBrainzPopularityClient(
    private val transport: ListenBrainzPopularityTransport = KtorListenBrainzPopularityTransport(),
    private val limiter: ListenBrainzRateLimiter = ListenBrainzRequestBudget.limiter,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val retryDelay: suspend (Long) -> Unit = { delay(it) },
    private val cacheRead: ProviderCachedReadAccess = ProviderCachedReadAccess(),
) {
    private suspend fun <T> observeRanking(operation: String, block: suspend () -> T, describe: (CatalogDecisionTrace.Flow, T) -> Unit): T {
        val flow = CatalogDecisionTrace.begin(BuiltInProviderKeys.LISTENBRAINZ, null, operation)
        if (flow == null) return block()
        flow.event("ranking", "requested")
        try {
            val result = CatalogDecisionTrace.within(flow) { block() }
            describe(flow, result)
            return result
        } catch (cancelled: CancellationException) {
            flow.event("ranking", "cancelled")
            throw cancelled
        }
    }

    private fun observeSitewide(flow: CatalogDecisionTrace.Flow, result: ListenBrainzSitewideFetchResult) {
        when (result) {
            is ListenBrainzSitewideFetchResult.Success -> flow.attributes("ranking",
                if (result.recordings.isEmpty()) "empty" else if (!listenBrainzSitewideSnapshotIsCurrent(
                    result.range, result.lastUpdatedSeconds, nowMillis())) "stale_snapshot" else "available",
                mapOf("range" to result.range.name, "outputCount" to result.recordings.size.toString(),
                    "fromCache" to result.fromCache.toString()))
            is ListenBrainzSitewideFetchResult.HttpFailure -> flow.attributes("ranking", "http_failure",
                mapOf("httpStatus" to result.status.toString()))
            ListenBrainzSitewideFetchResult.InvalidRequest -> flow.event("ranking", "invalid_request")
            ListenBrainzSitewideFetchResult.Unavailable -> flow.event("ranking", "unavailable_or_denied")
            ListenBrainzSitewideFetchResult.Malformed -> flow.event("ranking", "malformed")
        }
    }

    private data class CacheValue(
        val evidence: List<ListenBrainzPopularityEvidence>,
        val atMs: Long,
    )

    private val cacheMutex = Mutex()
    // Serialize same-category fetches and recheck TTL after waiting. The shared
    // rate limiter alone prevents bursts, not redundant simultaneous lookups.
    private val recordingFetchMutex = Mutex()
    private val artistFetchMutex = Mutex()
    private val sitewideFetchMutex = Mutex()
    private data class SitewideCacheValue(
        val recordings: List<ListenBrainzSitewideRecording>,
        val atMs: Long,
        val lastUpdatedSeconds: Long?,
    )
    private val sitewideCache = mutableMapOf<Triple<ListenBrainzSitewideRange, Int, Boolean>, SitewideCacheValue>()
    private val cache = mutableMapOf<List<String>, CacheValue>()
    private data class ArtistCacheValue(
        val recordings: List<ListenBrainzArtistTopRecording>,
        val atMs: Long,
    )
    private val artistCache = mutableMapOf<String, ArtistCacheValue>()
    // Avoid hammering an unavailable /popularity/top-recordings endpoint
    // while a user reopens or scrolls around the same artist.
    private val unavailableArtistAt = mutableMapOf<String, Long>()
    private val artistUnavailableCooldownMs = 90_000L
    // A public unauthenticated endpoint rejecting credentials is not an
    // artist-specific miss. Avoid repeating that request for every artist.
    // Other public endpoints and already verified chart cache stay independent.
    private var artistEndpointUnauthorizedAt: Long? = null
    private var artistAccessVersion: Long? = null

    // Only accessed under artistFetchMutex. Bound negative entries like successful charts.
    private fun rememberArtistUnavailable(id: String) {
        val now = nowMillis()
        unavailableArtistAt.entries.removeAll { (_, at) ->
            now < at || now - at >= artistUnavailableCooldownMs
        }
        if (id !in unavailableArtistAt && unavailableArtistAt.size >= MAX_CACHED_BATCHES) {
            unavailableArtistAt.remove(unavailableArtistAt.keys.first())
        }
        unavailableArtistAt[id] = now
    }

    /**
     * Negative, undated or already-outdated charts may recover upstream long
     * before six hours. Keep a short negative TTL rather than pinning absent
     * weekly discovery behind a successful HTTP 204/stale 200 response.
     */
    private fun sitewideCacheLifetimeMs(
        range: ListenBrainzSitewideRange,
        value: SitewideCacheValue,
        nowMs: Long,
    ): Long =
        if (value.recordings.isNotEmpty() &&
            listenBrainzSitewideSnapshotIsCurrent(range, value.lastUpdatedSeconds, nowMs)
        ) LISTENBRAINZ_PUBLIC_TTL_MS else LISTENBRAINZ_INCOMPLETE_TTL_MS

    /**
     * Explicit sitewide time-window discovery. Rankings are independent from
     * personal listening and do not provide Recording metadata or a stream.
     */
    suspend fun sitewideRecordings(
        range: ListenBrainzSitewideRange = ListenBrainzSitewideRange.WEEK,
        count: Int = 25,
    ): ListenBrainzSitewideFetchResult =
        observeRanking("sitewide_recordings", {
            cacheRead.read(ProviderCapability.CHART_MOST_PLAYED,
                BuiltInProviderKeys.LISTENBRAINZ, ListenBrainzSitewideFetchResult.Unavailable) {
                sitewideRecordingsUnchecked(range, count)
            }
        }, ::observeSitewide)

    /** Weekly may not be computed upstream. Preserve the actual period of
     * an independently read cumulative fallback, never relabel its counts. */
    suspend fun homeSitewideRecordings(count: Int = 25): ListenBrainzHomeChartRead {
        val week = sitewideRecordings(ListenBrainzSitewideRange.WEEK, count)
        if (week is ListenBrainzSitewideFetchResult.Success && week.recordings.isNotEmpty() &&
            listenBrainzSitewideSnapshotIsCurrent(week.range, week.lastUpdatedSeconds, nowMillis()))
            return ListenBrainzHomeChartRead(week, null)
        if (week == ListenBrainzSitewideFetchResult.InvalidRequest ||
            week is ListenBrainzSitewideFetchResult.HttpFailure && week.status in setOf(401,403,429))
            return ListenBrainzHomeChartRead(week,null)
        CatalogDecisionTrace.begin(BuiltInProviderKeys.LISTENBRAINZ, null, "home_chart")
            ?.event("ranking_fallback", "weekly_unavailable_empty_or_stale")
        return ListenBrainzHomeChartRead(week,sitewideRecordings(ListenBrainzSitewideRange.ALL_TIME,count))
    }

    /** Typed artist endpoint: never pass artist IDs into a Recording lookup. */
    suspend fun weeklySitewideArtists(count: Int = 25): ListenBrainzWeeklyArtistChart? =
        cacheRead.read(ProviderCapability.CHART_MOST_PLAYED,
            BuiltInProviderKeys.LISTENBRAINZ, null as ListenBrainzWeeklyArtistChart?) {
            val read = observeRanking("sitewide_artists", {
                sitewideRecordingsUnchecked(ListenBrainzSitewideRange.WEEK, count, artists = true)
            }, ::observeSitewide)
            (read as? ListenBrainzSitewideFetchResult.Success)?.let {
                ListenBrainzWeeklyArtistChart(it.recordings.map { row ->
                    ListenBrainzSitewideArtist(row.recordingMbid, row.listenCount)
                }, it.fetchedAtMs, it.lastUpdatedSeconds)
            }
        }

    private suspend fun sitewideRecordingsUnchecked(
        range: ListenBrainzSitewideRange,
        count: Int,
        artists: Boolean = false,
    ): ListenBrainzSitewideFetchResult {
        if (count !in 1..100) return ListenBrainzSitewideFetchResult.InvalidRequest
        val key = Triple(range, count, artists)
        sitewideFetchMutex.lock()
        try {
            cacheMutex.lock()
            try {
                val cached = sitewideCache[key]
                val now = nowMillis()
                if (cached != null && now >= cached.atMs &&
                    now - cached.atMs < sitewideCacheLifetimeMs(range, cached, now)
                ) return ListenBrainzSitewideFetchResult.Success(
                    cached.recordings, range, cached.lastUpdatedSeconds,
                    cached.atMs, fromCache = true,
                )
            } finally {
                cacheMutex.unlock()
            }
            for (attempt in 0..1) {
                val response = try {
                    limiter.run {
                        if (artists) transport.sitewideArtists(range, count)
                        else transport.sitewideRecordings(range, count)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return ListenBrainzSitewideFetchResult.Unavailable
                }
                limiter.observeRateLimit(response.rateLimitRemaining, response.rateLimitResetInSeconds)
                if (response.status == 200 || response.status == 204) {
                    val parsed = if (response.status == 204) {
                        ListenBrainzSitewideParseResult.Success(emptyList(), range.apiValue, null)
                    } else if (artists) parseListenBrainzSitewideArtistsForCache(response.body, range)
                    else parseListenBrainzSitewideRecordings(response.body, range)
                    if (parsed !is ListenBrainzSitewideParseResult.Success) {
                        return ListenBrainzSitewideFetchResult.Malformed
                    }
                    val at = nowMillis()
                    cacheMutex.lock()
                    try {
                        if (sitewideCache.size >= MAX_CACHED_BATCHES) sitewideCache.clear()
                        sitewideCache[key] = SitewideCacheValue(
                            parsed.recordings, at, parsed.lastUpdatedSeconds,
                        )
                    } finally {
                        cacheMutex.unlock()
                    }
                    return ListenBrainzSitewideFetchResult.Success(
                        parsed.recordings, range, parsed.lastUpdatedSeconds,
                        at, fromCache = false,
                    )
                }
                if (attempt == 0 && response.status in setOf(429, 503)) {
                    retryDelay((response.retryAfterSeconds ?: 1L).coerceIn(1L, 30L) * 1_000L)
                    continue
                }
                return ListenBrainzSitewideFetchResult.HttpFailure(response.status)
            }
            return ListenBrainzSitewideFetchResult.Unavailable
        } finally {
            sitewideFetchMutex.unlock()
        }
    }

    suspend fun topRecordingsForArtist(artistMbid: String): ListenBrainzArtistTopFetchResult =
        observeRanking("artist_top_recordings", {
            cacheRead.read(ProviderCapability.CHART_MOST_PLAYED,
                BuiltInProviderKeys.LISTENBRAINZ, ListenBrainzArtistTopFetchResult.Unavailable) {
                topRecordingsForArtistUnchecked(artistMbid)
            }
        }) { flow, result ->
            when (result) {
                is ListenBrainzArtistTopFetchResult.Success -> flow.attributes("ranking",
                    if (result.recordings.isEmpty()) "empty" else "available",
                    mapOf("outputCount" to result.recordings.size.toString(), "fromCache" to result.fromCache.toString()))
                ListenBrainzArtistTopFetchResult.InvalidRequest -> flow.event("ranking", "invalid_request")
                ListenBrainzArtistTopFetchResult.Unavailable -> flow.event("ranking", "unavailable_or_denied")
                ListenBrainzArtistTopFetchResult.Malformed -> flow.event("ranking", "malformed")
            }
        }

    private suspend fun topRecordingsForArtistUnchecked(artistMbid: String): ListenBrainzArtistTopFetchResult {
        fun unavailable(reason: String): ListenBrainzArtistTopFetchResult {
            CatalogDecisionTrace.currentDecision("artist_top_access", reason)
            return ListenBrainzArtistTopFetchResult.Unavailable
        }
        val id = artistMbid.lowercase(Locale.ROOT)
        if (!MBID.matches(id)) return ListenBrainzArtistTopFetchResult.InvalidRequest
        artistFetchMutex.lock()
        try {
        val version = transport.artistTopAccessVersion()
        if (artistAccessVersion != version) {
            artistCache.clear()
            unavailableArtistAt.clear()
            artistEndpointUnauthorizedAt = null
            artistAccessVersion = version
        }
        if (version == null) return unavailable("authenticated_artist_access_not_configured")
        cacheMutex.lock()
        try {
            val saved = artistCache[id]
            val now = nowMillis()
            val lifetime = if (saved?.recordings?.isNotEmpty() == true)
                LISTENBRAINZ_PUBLIC_TTL_MS else LISTENBRAINZ_INCOMPLETE_TTL_MS
            if (saved != null && now >= saved.atMs && now - saved.atMs < lifetime) {
                return if (transport.artistTopAccessVersion() == version)
                    ListenBrainzArtistTopFetchResult.Success(saved.recordings, saved.atMs, fromCache = true)
                else unavailable("access_epoch_changed")
            }
        } finally {
            cacheMutex.unlock()
        }

        artistEndpointUnauthorizedAt?.let { at ->
            val now = nowMillis()
            if (now >= at && now - at < artistUnavailableCooldownMs)
                return unavailable("endpoint_authorization_cooldown")
        }
        unavailableArtistAt[id]?.let { at ->
            if (nowMillis() >= at && nowMillis() - at < artistUnavailableCooldownMs) {
                return unavailable("artist_failure_cooldown")
            }
        }
        for (attempt in 0..1) {
            val response = try {
                limiter.run {
                    // The shared budget may suspend after the access epoch was captured.
                    if (transport.artistTopAccessVersion() != version) null
                    else transport.topRecordingsForArtist(id)
                } ?: return unavailable("access_epoch_changed")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                rememberArtistUnavailable(id)
                return unavailable("transport_exception")
            }
            limiter.observeRateLimit(response.rateLimitRemaining, response.rateLimitResetInSeconds)
            if (transport.artistTopAccessVersion() != version)
                return unavailable("access_epoch_changed")
            if (response.status in setOf(401, 403)) {
                artistEndpointUnauthorizedAt = nowMillis()
                return unavailable(if (response.status == 401) "http_unauthorized" else "http_forbidden")
            }
            if (response.status == 200) {
                artistEndpointUnauthorizedAt = null
                val parsed = parseListenBrainzArtistTopRecordings(response.body, id)
                if (parsed !is ListenBrainzArtistTopParseResult.Success) {
                    return ListenBrainzArtistTopFetchResult.Malformed
                }
                val time = nowMillis()
                unavailableArtistAt.remove(id)
                cacheMutex.lock()
                try {
                    if (transport.artistTopAccessVersion() != version)
                        return unavailable("access_epoch_changed")
                    if (artistCache.size >= MAX_CACHED_BATCHES) artistCache.clear()
                    artistCache[id] = ArtistCacheValue(parsed.recordings, time)
                } finally {
                    cacheMutex.unlock()
                }
                return if (transport.artistTopAccessVersion() == version)
                    ListenBrainzArtistTopFetchResult.Success(parsed.recordings, time, fromCache = false)
                else unavailable("access_epoch_changed")
            }
            if (attempt == 0 && response.status in setOf(429, 503)) {
                CatalogDecisionTrace.currentDecision("artist_top_access", if (response.status == 429) "rate_limited_retry" else "service_unavailable_retry")
                retryDelay((response.retryAfterSeconds ?: 1L).coerceIn(1L, 30L) * 1_000L)
                continue
            }
            rememberArtistUnavailable(id)
            CatalogDecisionTrace.observeCurrent("artist_top_access", "http_failure",
                mapOf("httpStatus" to metadataHttpStatusLabel(response.status)))
            return ListenBrainzArtistTopFetchResult.Unavailable
        }
        rememberArtistUnavailable(id)
        return ListenBrainzArtistTopFetchResult.Unavailable
        } finally {
            artistFetchMutex.unlock()
        }
    }

    suspend fun recordingPopularity(ids: List<String>): ListenBrainzPopularityFetchResult =
        observeRanking("recording_popularity", {
            cacheRead.read(ProviderCapability.CHART_MOST_PLAYED,
                BuiltInProviderKeys.LISTENBRAINZ, ListenBrainzPopularityFetchResult.Unavailable) {
                recordingPopularityUnchecked(ids)
            }
        }) { flow, result ->
            when (result) {
                is ListenBrainzPopularityFetchResult.Success -> flow.attributes("ranking",
                    if (result.observations.any { it is ListenBrainzPopularityEvidence.Unknown })
                        "partial_evidence" else "available", mapOf(
                    "inputCount" to ids.size.toString(), "outputCount" to result.observations.size.toString(),
                    "evidenceKnown" to result.observations.count { it is ListenBrainzPopularityEvidence.Known }.toString(),
                    "evidenceUnknown" to result.observations.count { it is ListenBrainzPopularityEvidence.Unknown }.toString(),
                    "fromCache" to result.fromCache.toString()))
                ListenBrainzPopularityFetchResult.InvalidRequest -> flow.event("ranking", "invalid_request", input = ids.size)
                ListenBrainzPopularityFetchResult.Unavailable -> flow.event("ranking", "unavailable_or_denied", input = ids.size)
                ListenBrainzPopularityFetchResult.Malformed -> flow.event("ranking", "malformed", input = ids.size)
            }
        }

    private suspend fun recordingPopularityUnchecked(ids: List<String>): ListenBrainzPopularityFetchResult {
        // Conservative batch size. No title or artist-name matching allowed.
        val normalized = ids.map { it.lowercase(Locale.ROOT) }
        if (normalized.isEmpty() || normalized.size > 100 ||
            normalized.any { !MBID.matches(it) } ||
            normalized.distinct().size != normalized.size
        ) return ListenBrainzPopularityFetchResult.InvalidRequest

        // Canonicalize the batch for cache and upstream deduplication, but
        // preserve the requested order in every public response.
        val batch = normalized.sorted()
        recordingFetchMutex.lock()
        try {
        cacheMutex.lock()
        try {
            val saved = cache[batch]
            val now = nowMillis()
            // Unknown is not a zero count or a complete popularity snapshot.
            // Revisit incomplete batches sooner, without hammering the service.
            val lifetime = if (saved?.evidence?.all { it is ListenBrainzPopularityEvidence.Known } == true)
                LISTENBRAINZ_PUBLIC_TTL_MS else LISTENBRAINZ_INCOMPLETE_TTL_MS
            if (saved != null && now >= saved.atMs && now - saved.atMs < lifetime) {
                return ListenBrainzPopularityFetchResult.Success(
                    orderObservations(saved.evidence, normalized), saved.atMs, fromCache = true)
            }
        } finally {
            cacheMutex.unlock()
        }

        for (attempt in 0..1) {
            val response = try {
                limiter.run { transport.recordingPopularity(batch) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return ListenBrainzPopularityFetchResult.Unavailable
            }
            limiter.observeRateLimit(response.rateLimitRemaining, response.rateLimitResetInSeconds)
            if (response.status == 200) {
                val parsed = parseListenBrainzRecordingPopularity(response.body, batch)
                if (parsed !is ListenBrainzPopularityParseResult.Success) {
                    return ListenBrainzPopularityFetchResult.Malformed
                }
                val time = nowMillis()
                cacheMutex.lock()
                try {
                    if (cache.size >= MAX_CACHED_BATCHES) cache.clear()
                    cache[batch] = CacheValue(parsed.observations, time)
                } finally {
                    cacheMutex.unlock()
                }
                return ListenBrainzPopularityFetchResult.Success(
                    orderObservations(parsed.observations, normalized), time, fromCache = false)
            }
            if (attempt == 0 && response.status in setOf(429, 503)) {
                // Clamp Retry-After; never trust unbounded server delays.
                retryDelay((response.retryAfterSeconds ?: 1L).coerceIn(1L, 30L) * 1_000L)
                continue
            }
            return ListenBrainzPopularityFetchResult.Unavailable
        }
        return ListenBrainzPopularityFetchResult.Unavailable
        } finally {
            recordingFetchMutex.unlock()
        }
    }

    private fun orderObservations(
        evidence: List<ListenBrainzPopularityEvidence>, requested: List<String>,
    ): List<ListenBrainzPopularityEvidence> {
        val byMbid = evidence.associateBy {
            when (it) {
                is ListenBrainzPopularityEvidence.Known -> it.recordingMbid
                is ListenBrainzPopularityEvidence.Unknown -> it.recordingMbid
            }
        }
        return requested.map(byMbid::getValue)
    }

    private companion object {
        val MBID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        const val MAX_CACHED_BATCHES = 32
    }
}

/** Both attempts remain observable; the selected result retains its true range. */
internal data class ListenBrainzHomeChartRead(
    val weekly: ListenBrainzSitewideFetchResult,
    val cumulative: ListenBrainzSitewideFetchResult?,
) {
    val selected: ListenBrainzSitewideFetchResult get() = cumulative ?: weekly
}
internal fun ListenBrainzSitewideFetchResult.auditStatus(): String = when(this) {
    is ListenBrainzSitewideFetchResult.Success -> if (recordings.isEmpty()) "empty" else "received"
    is ListenBrainzSitewideFetchResult.HttpFailure -> "http_$status"
    ListenBrainzSitewideFetchResult.InvalidRequest -> "invalid_request"
    ListenBrainzSitewideFetchResult.Malformed -> "malformed"
    ListenBrainzSitewideFetchResult.Unavailable -> "unavailable"
}
