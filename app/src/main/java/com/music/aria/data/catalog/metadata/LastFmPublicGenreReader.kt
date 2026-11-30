package com.music.aria.data.catalog.metadata

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

internal data class LastFmPublicTagResponse(val status: Int, val body: String)

internal fun interface LastFmPublicTagTransport {
    suspend fun topTags(apiKey: String): LastFmPublicTagResponse
}

/** Anonymous read; no session key, user name, secret, signature or writes.
 * The caller must acquire independent community discovery authorization.
 * Never log request URLs, credentials or response bodies.
 */
internal class KtorLastFmPublicTagTransport(
    private val client: HttpClient = HttpClient(OkHttp) {
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = 15_000L
            connectTimeoutMillis = 8_000L
            socketTimeoutMillis = 15_000L
        }
    },
) : LastFmPublicTagTransport {
    override suspend fun topTags(apiKey: String): LastFmPublicTagResponse {
        val response = client.get("https://ws.audioscrobbler.com/2.0/") {
            parameter("method", "tag.getTopTags")
            parameter("api_key", apiKey)
            parameter("format", "json")
        }
        val channel = response.bodyAsChannel()
        try {
            if (response.status.value != 200)
                return LastFmPublicTagResponse(response.status.value, "")
            val limit = 1_000_000
            if ((response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L) > limit)
                return LastFmPublicTagResponse(413, "")
            val bytes = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read < 0) break
                if (bytes.size() + read > limit) return LastFmPublicTagResponse(413, "")
                bytes.write(buffer, 0, read)
            }
            return LastFmPublicTagResponse(200, bytes.toString("UTF-8"))
        } finally {
            channel.cancel()
        }
    }
}

internal sealed interface LastFmPublicGenreRead {
    data class Success(val evidence: List<LastFmCommunityGenreEvidence>) : LastFmPublicGenreRead
    data object Denied : LastFmPublicGenreRead
    data object NeedsConfiguration : LastFmPublicGenreRead
    data object RateLimited : LastFmPublicGenreRead
    data object Unavailable : LastFmPublicGenreRead
    data object Malformed : LastFmPublicGenreRead
}

/** No automatic retries; a revoked read never publishes even a valid response.
 * Not wired to runtime until a dedicated provider capability is available.
 */
internal class LastFmPublicGenreReader(
    private val transport: LastFmPublicTagTransport = KtorLastFmPublicTagTransport(),
) {
    suspend fun readTopTags(apiKey: String, isCurrent: () -> Boolean): LastFmPublicGenreRead {
        if (!isCurrent()) return LastFmPublicGenreRead.Denied
        if (apiKey.isBlank() || apiKey.length > 128 || apiKey.any { it.isWhitespace() || it.isISOControl() })
            return LastFmPublicGenreRead.NeedsConfiguration
        val response = try {
            transport.topTags(apiKey)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return if (isCurrent()) LastFmPublicGenreRead.Unavailable else LastFmPublicGenreRead.Denied
        }
        if (!isCurrent()) return LastFmPublicGenreRead.Denied
        if (response.status == 429) return LastFmPublicGenreRead.RateLimited
        if (response.status in setOf(401, 403)) return LastFmPublicGenreRead.NeedsConfiguration
        if (response.status != 200) return LastFmPublicGenreRead.Unavailable
        if (response.body.length > 1_000_000) return LastFmPublicGenreRead.Malformed
        val error = (runCatching { Json.parseToJsonElement(response.body) as? JsonObject }
            .getOrNull()?.get("error") as? JsonPrimitive)?.intOrNull
        return when (error) {
            29 -> LastFmPublicGenreRead.RateLimited
            4, 10, 26 -> LastFmPublicGenreRead.NeedsConfiguration
            null -> parseLastFmCommunityGenreEvidence(response.body)?.let { LastFmPublicGenreRead.Success(it) }
                ?: LastFmPublicGenreRead.Malformed
            else -> LastFmPublicGenreRead.Unavailable
        }
    }
}
