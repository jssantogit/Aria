package com.music.aria.data.catalog.provider.applemusicweb

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRequestDeniedException
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.RateLimitedProviderTransport
import com.music.aria.ui.screens.appleMusicWebVerifiedStoreUrl
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext

private const val RESTORE_MARKET = "br"
private const val SEARCH_LIMIT = 12
private const val MAX_RESTORE_EXCHANGES = 280
private val nativeId = Regex("[1-9][0-9]{0,11}")
private val requirements = listOf(
    ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.APPLE_MUSIC_WEB,
    ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
)

internal enum class AmsRestoreCatalogStopReason { REVOKED, REQUEST_LIMIT, OFFLINE, RATE_LIMITED, UNAVAILABLE }

/** Finite status only. Never surface a request exception, source term, cursor or body. */
internal class AmsRestoreCatalogStopped(val reason: AmsRestoreCatalogStopReason) :
    Exception("Apple Music restore catalog stopped: ${reason.name}")

private fun requireCurrent(current: () -> Boolean) {
    if (!current()) throw AmsRestoreCatalogStopped(AmsRestoreCatalogStopReason.REVOKED)
}

private fun transportStop(status: Int): AmsRestoreCatalogStopped =
    AmsRestoreCatalogStopped(
        if (status == 429) AmsRestoreCatalogStopReason.RATE_LIMITED else AmsRestoreCatalogStopReason.UNAVAILABLE,
    )

/** Public BR album-only reader; callers own exact matching, restore persistence and disclosure. */
internal class AmsRestoreCatalogReader(
    private val catalog: AppleMusicWebCatalog,
    private val current: () -> Boolean,
) {
    private val terminal = AtomicReference<AmsRestoreCatalogStopReason?>()

    suspend fun search(term: String): AppleMusicWebPage? = request {
        if (term.isBlank() || term.length > 120 || term.any(Char::isISOControl)) return@request null
        val result = catalog.search(AppleMusicWebKind.ALBUM, term, RESTORE_MARKET, limit = SEARCH_LIMIT)
        if (result.items.size > SEARCH_LIMIT || result.items.any { !it.validIdentity(AppleMusicWebKind.ALBUM) } ||
            result.items.distinctBy { it.scopedId }.size != result.items.size) return@request null
        // A continuation signals incomplete evidence to the matcher, but can
        // contain the original search term and has no consumer in this flow.
        result.copy(nextCursor = null)
    }

    suspend fun album(id: String): AppleMusicWebAlbum? = request {
        if (!id.matches(nativeId)) return@request null
        val result = (catalog.albumOutcome(id, RESTORE_MARKET, followTrackPages = false)
            as? AppleMusicWebOutcome.Complete)?.value ?: return@request null
        val identity = result.identity
        if (identity.id != id || !identity.validIdentity(AppleMusicWebKind.ALBUM) || result.possiblyTruncated ||
            identity.trackCount != result.tracks.size || result.tracks.size !in 1..500 ||
            result.tracks.distinctBy { it.scopedId }.size != result.tracks.size ||
            result.tracks.any { row ->
                row.storefront != RESTORE_MARKET || !row.id.matches(nativeId) ||
                    row.kind !in setOf(AppleMusicWebKind.SONG, AppleMusicWebKind.MUSIC_VIDEO) ||
                    (row.kind == AppleMusicWebKind.SONG && !row.validIdentity(AppleMusicWebKind.SONG))
            } || result.artists.any { !it.validIdentity(AppleMusicWebKind.ARTIST) }) return@request null
        result
    }

    private fun AppleMusicWebItem.validIdentity(expected: AppleMusicWebKind): Boolean =
        kind == expected && storefront == RESTORE_MARKET && id.matches(nativeId) && title.isNotBlank() &&
            (storeUrl == null || appleMusicWebVerifiedStoreUrl(this) != null)

    private suspend fun <T> request(block: suspend () -> T?): T? = withContext(Dispatchers.IO) {
        requireUsable()
        try {
            query(block).also { requireUsable() }
        } catch (stopped: AmsRestoreCatalogStopped) {
            terminal.compareAndSet(null, stopped.reason)
            throw stopped
        }
    }

    private fun requireUsable() {
        requireCurrent(current)
        terminal.get()?.let { throw AmsRestoreCatalogStopped(it) }
    }

    private suspend fun <T> query(block: suspend () -> T?): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (stopped: AmsRestoreCatalogStopped) {
            throw stopped
        } catch (_: ProviderRequestDeniedException) {
            throw AmsRestoreCatalogStopped(AmsRestoreCatalogStopReason.REVOKED)
        } catch (http: AppleMusicWebHttpException) {
            if (http.status !in setOf(400, 404, 422)) throw transportStop(http.status)
            null
        } catch (_: AppleMusicWebProtocolException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IOException) {
            throw AmsRestoreCatalogStopped(AmsRestoreCatalogStopReason.OFFLINE)
        } catch (_: Exception) {
            throw AmsRestoreCatalogStopped(AmsRestoreCatalogStopReason.UNAVAILABLE)
        }
}

private val restoreHttp: AppleMusicWebExchange by lazy { KtorAppleMusicWebExchange() }

/** One scoped lease, token source and transport for all serialized restore
 * groups. No persistent cache is written and no per-track calls are made. */
internal suspend fun <T> withAmsRestoreCatalogReader(
    current: () -> Boolean,
    maxExchanges: Int = MAX_RESTORE_EXCHANGES,
    block: suspend (AmsRestoreCatalogReader) -> T,
): T? = withAmsRestoreCatalogReader(
    current, ProviderRuntime::gateOrNull, AppleMusicWebExchange { host, path, params, headers, maxBytes ->
        restoreHttp.get(host, path, params, headers, maxBytes)
    }, AppleMusicWebRequestBudget.limiter, maxExchanges, block,
)

internal suspend fun <T> withAmsRestoreCatalogReader(
    current: () -> Boolean,
    currentGate: () -> ProviderPolicyGate?,
    exchange: AppleMusicWebExchange,
    limiter: AppleMusicWebRateLimiter,
    maxExchanges: Int,
    block: suspend (AmsRestoreCatalogReader) -> T,
): T? {
    require(maxExchanges in 1..MAX_RESTORE_EXCHANGES)
    if (!current()) return null
    val owner = currentGate() ?: return null
    val lease = ProviderReadLease.acquire(owner, requirements) ?: return null
    val active = AtomicBoolean(true)
    fun valid() = active.get() && current() && currentGate() === owner && lease.isCurrent()

    val calls = AtomicInteger()
    val bounded = AppleMusicWebExchange { host, path, params, headers, maxBytes ->
        requireCurrent(::valid)
        if (calls.incrementAndGet() > maxExchanges)
            throw AmsRestoreCatalogStopped(AmsRestoreCatalogStopReason.REQUEST_LIMIT)
        // AppleMusicWebPolicyTransport already applies the shared global
        // limiter to API exchanges. Token page/bundle exchanges use that
        // same clock here so bootstrap cannot burst ahead of catalog calls.
        suspend fun send(): AppleMusicWebHttpResponse {
            requireCurrent(::valid)
            return exchange.get(host, path, params, headers, maxBytes)
        }
        (if (host == AppleMusicWebHost.MUSIC) limiter.run { send() } else send()).also {
            requireCurrent(::valid)
            // The normal bootstrap deliberately allows HTML from a 404 page,
            // but authentication/rate-limit responses are never token pages.
            if (host == AppleMusicWebHost.MUSIC && it.status in setOf(401, 403, 429)) throw transportStop(it.status)
        }
    }
    val tokens = AppleMusicWebBundleTokenSource(bounded)
    val transport = AppleMusicWebPolicyTransport(
        exchange = bounded,
        // Bootstrap errors affect the whole catalog, not the current album.
        tokens = AppleMusicWebTokenSource { forceRefresh ->
            try {
                tokens.token(forceRefresh)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (stopped: AmsRestoreCatalogStopped) {
                throw stopped
            } catch (http: AppleMusicWebHttpException) {
                throw transportStop(http.status)
            } catch (_: IOException) {
                throw AmsRestoreCatalogStopped(AmsRestoreCatalogStopReason.OFFLINE)
            } catch (_: Exception) {
                throw AmsRestoreCatalogStopped(AmsRestoreCatalogStopReason.UNAVAILABLE)
            }
        },
        admission = RateLimitedProviderTransport { owner.takeIf { valid() } },
        limiter = limiter,
        retryPolicy = AppleMusicWebRetryPolicy(maxAttempts = 2),
    )
    return supervisorScope {
        val child = async {
            requireCurrent(::valid)
            block(AmsRestoreCatalogReader(AppleMusicWebCatalog(transport), ::valid)).also { requireCurrent(::valid) }
        }
        val unregister = lease.cancelJobOnRevoke(child)
        try {
            child.await().also { requireCurrent(::valid) }
        } catch (cancelled: CancellationException) {
            // A provider revoked one of the required capabilities. Preserve
            // actual caller cancellation, including the caller's deadline.
            currentCoroutineContext().ensureActive()
            requireCurrent(::valid)
            throw cancelled
        } finally {
            active.set(false)
            unregister()
        }
    }
}
