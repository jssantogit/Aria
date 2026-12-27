package com.music.aria.data.catalog.provider.youtubemusic

import com.music.aria.data.catalog.metadata.measureMetadataHttp
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.RateLimitedProviderTransport
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal const val YOUTUBE_MUSIC_BASE_URL = "https://music.youtube.com"
internal const val YOUTUBE_MUSIC_WEB_REMIX_CLIENT_VERSION = "1.20261201.01.00"

/** Allowlisted endpoint labels for diagnostics; never emit payloads or cursors. */
internal fun youTubeMusicHttpEndpoint(path: String): String = when (path) {
    YouTubeMusicOperationRegistry.SEARCH_PATH -> "search"
    YouTubeMusicOperationRegistry.SEARCH_SUGGESTIONS_PATH -> "search_suggestions"
    YouTubeMusicOperationRegistry.BROWSE_PATH -> "browse"
    YouTubeMusicOperationRegistry.NEXT_PATH -> "next"
    else -> "other"
}

internal data class YouTubeMusicHttpResponse(
    val status: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
)

/** Injected HTTP exchange so unit tests run offline with deterministic fixtures. */
internal fun interface YouTubeMusicExchange {
    suspend fun post(
        path: String,
        body: String,
        headers: Map<String, String>,
        maxBytes: Int,
    ): YouTubeMusicHttpResponse
}

internal class YouTubeMusicHttpException(val status: Int) :
    IOException("YouTube Music HTTP $status")

internal class KtorYouTubeMusicExchange(
    private val client: HttpClient = HttpClient(OkHttp) {
        expectSuccess = false
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            requestTimeoutMillis = 25_000
            socketTimeoutMillis = 25_000
        }
    },
) : YouTubeMusicExchange {
    override suspend fun post(
        path: String,
        body: String,
        headers: Map<String, String>,
        maxBytes: Int,
    ): YouTubeMusicHttpResponse = measureMetadataHttp(
        provider = "ytm",
        endpoint = youTubeMusicHttpEndpoint(path),
        status = { response: YouTubeMusicHttpResponse -> response.status },
    ) {
        require(
            path.startsWith("/") && !path.startsWith("//") &&
                !path.contains("..") && !path.contains("?") && !path.contains("#") &&
                path.length <= 256,
        )
        require(maxBytes in 1..8_000_000)
        val response = client.post("$YOUTUBE_MUSIC_BASE_URL$path") {
            contentType(ContentType.Application.Json)
            headers.forEach { (name, value) -> header(name, value) }
            setBody(body)
        }
        val channel = response.bodyAsChannel()
        val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (contentLength != null && contentLength > maxBytes) {
            channel.cancel(IOException("Oversized YouTube Music response"))
            throw IOException("Oversized YouTube Music response")
        }
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val count = channel.readAvailable(chunk, 0, minOf(chunk.size, maxBytes - out.size() + 1))
            if (count == -1) break
            if (count == 0) continue
            if (out.size() + count > maxBytes) {
                channel.cancel(IOException("Oversized YouTube Music response"))
                throw IOException("Oversized YouTube Music response")
            }
            out.write(chunk, 0, count)
        }
        YouTubeMusicHttpResponse(
            status = response.status.value,
            body = out.toString(Charsets.UTF_8.name()),
            headers = response.headers[HttpHeaders.RetryAfter]?.let {
                mapOf("Retry-After" to it.take(64))
            }.orEmpty(),
        )
    }
}

/**
 * Policy-guarded, rate-limited public InnerTube transport.
 * Sends unauthenticated `WEB_REMIX` catalog requests only — no cookies,
 * SAPISID, PO tokens, or user session credentials are attached.
 */
internal class YouTubeMusicTransport(
    private val exchange: YouTubeMusicExchange = KtorYouTubeMusicExchange(),
    private val guardedTransport: RateLimitedProviderTransport = RateLimitedProviderTransport(),
    private val minSpacingMs: Long = 250L,
    private val maxBytes: Int = 4_000_000,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val rateMutex = Mutex()
    private var nextAllowedMs = 0L
    private var cooldownUntilMs = 0L

    fun permitted(capability: ProviderCapability): Boolean =
        guardedTransport.permitted(capability, BuiltInProviderKeys.YOUTUBE_MUSIC)

    suspend fun post(
        capability: ProviderCapability,
        path: String,
        market: YouTubeMusicMarket,
        payload: JsonObject,
        browseId: String? = null,
    ): String {
        if (!YouTubeMusicOperationRegistry.allows(capability, path, browseId)) {
            throw IllegalArgumentException("Disallowed YouTube Music operation: $capability $path")
        }
        val body = buildJsonObject {
            put("context", buildInnerTubeContext(market))
            payload.forEach { (key, value) -> put(key, value) }
        }.toString()
        val headers = mapOf(
            "Origin" to YOUTUBE_MUSIC_BASE_URL,
            "Referer" to "$YOUTUBE_MUSIC_BASE_URL/",
            "Accept-Language" to market.normalizedLanguage,
            "X-YouTube-Client-Name" to "67",
            "X-YouTube-Client-Version" to YOUTUBE_MUSIC_WEB_REMIX_CLIENT_VERSION,
        )
        return guardedTransport.execute(
            capability = capability,
            provider = BuiltInProviderKeys.YOUTUBE_MUSIC,
            scheduleLimited = { block ->
                rateMutex.withLock {
                    val now = clockMs()
                    if (now < cooldownUntilMs) {
                        throw YouTubeMusicHttpException(429)
                    }
                    val waitMs = nextAllowedMs - now
                    if (waitMs > 0) sleeper(waitMs)
                    nextAllowedMs = clockMs() + minSpacingMs
                    block()
                }
            },
            networkCall = {
                val response = exchange.post(path, body, headers, maxBytes)
                if (response.status == 429) {
                    val retryAfterSeconds = response.headers["Retry-After"]?.toLongOrNull() ?: 30L
                    cooldownUntilMs = clockMs() + (retryAfterSeconds.coerceIn(5L, 300L) * 1_000L)
                    throw YouTubeMusicHttpException(429)
                }
                if (response.status !in 200..299) {
                    throw YouTubeMusicHttpException(response.status)
                }
                response.body
            },
        )
    }

    internal companion object {
        fun buildInnerTubeContext(market: YouTubeMusicMarket): JsonObject = buildJsonObject {
            putJsonObject("client") {
                put("clientName", "WEB_REMIX")
                put("clientVersion", YOUTUBE_MUSIC_WEB_REMIX_CLIENT_VERSION)
                put("gl", market.normalizedCountry)
                put("hl", market.normalizedLanguage)
            }
        }
    }
}
