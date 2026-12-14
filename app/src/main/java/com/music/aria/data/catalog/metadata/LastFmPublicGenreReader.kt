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
    suspend fun topTracks(apiKey: String, tag: String): LastFmPublicTagResponse =
        LastFmPublicTagResponse(501, "")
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
    override suspend fun topTags(apiKey: String): LastFmPublicTagResponse =
        read(apiKey, "tag.getTopTags")

    override suspend fun topTracks(apiKey: String, tag: String): LastFmPublicTagResponse =
        read(apiKey, "tag.getTopTracks", tag)

    private suspend fun read(apiKey: String, method: String, tag: String? = null): LastFmPublicTagResponse {
        val response = client.get("https://ws.audioscrobbler.com/2.0/") {
            parameter("method", method)
            parameter("api_key", apiKey)
            parameter("format", "json")
            if (tag != null) {
                parameter("tag", tag)
                parameter("limit", 50)
                parameter("page", 1)
            }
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
    suspend fun readTopTracks(apiKey: String, tag: String, isCurrent: () -> Boolean): LastFmGenreTrackRead {
        if (!isCurrent()) return LastFmGenreTrackRead.Denied
        if (!isOfficialLastFmPublicConfiguration("", apiKey))
            return LastFmGenreTrackRead.Unavailable
        val label = nativeGenreLabelKey(tag) ?: return LastFmGenreTrackRead.Unavailable
        val response = try { transport.topTracks(apiKey, label) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return if (isCurrent()) LastFmGenreTrackRead.Unavailable else LastFmGenreTrackRead.Denied }
        if (!isCurrent()) return LastFmGenreTrackRead.Denied
        if (response.status == 429) return LastFmGenreTrackRead.RateLimited
        if (response.status != 200 || response.body.length > 1_000_000)
            return LastFmGenreTrackRead.Unavailable
        val error = (runCatching { Json.parseToJsonElement(response.body) as? JsonObject }
            .getOrNull()?.get("error") as? JsonPrimitive)?.intOrNull
        if (error == 29) return LastFmGenreTrackRead.RateLimited
        return parseLastFmGenreTrackHints(label, response.body)?.let { LastFmGenreTrackRead.Success(it) }
            ?: LastFmGenreTrackRead.Unavailable
    }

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

/** A custom scrobbling endpoint's API key must not be sent to Last.fm. */
internal fun isOfficialLastFmPublicConfiguration(endpoint: String, apiKey: String): Boolean =
    (endpoint.isBlank() || endpoint.trim().removeSuffix("/") == "https://ws.audioscrobbler.com/2.0") &&
        apiKey.isNotBlank() && apiKey.length <= 128 &&
        apiKey.none { it.isWhitespace() || it.isISOControl() }

/** Production adapter: the independent provider gate and credential must remain
 * current throughout the public read. No history or session credentials are used. */
internal class AuthorizedLastFmPublicGenreReader(
    private val reader: LastFmPublicGenreReader = LastFmPublicGenreReader(),
    private val gate: () -> com.music.aria.data.providers.ProviderPolicyGate? = {
        com.music.aria.data.providers.ProviderRuntime.gateOrNull()
    },
    private val endpoint: () -> String = { com.music.aria.data.settings.AppSettings.lastfmEndpoint.value },
    private val apiKey: () -> String = { com.music.aria.data.settings.AppSettings.lastfmApiKey.value },
    private val nowMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private val mutex = kotlinx.coroutines.sync.Mutex()
    private data class Cached(
        val gate: com.music.aria.data.providers.ProviderPolicyGate,
        val ticket: com.music.aria.data.providers.ProviderRequestTicket,
        val credentialDigest: String,
        val read: LastFmPublicGenreRead,
        val fetchedAt: Long,
        val ttl: Long,
    )
    @Volatile private var cached: Cached? = null
    private data class CachedTracks(
        val owner: com.music.aria.data.providers.ProviderPolicyGate,
        val ticket: com.music.aria.data.providers.ProviderRequestTicket,
        val digest: String,
        val read: LastFmGenreTrackRead,
        val at: Long,
        val ttl: Long,
    )
    private val trackCache = linkedMapOf<String, CachedTracks>()
    @Volatile private var publishedTrackCache: Map<String, CachedTracks> = emptyMap()
    private val trackAttempts = mutableListOf<Long>()
    private var trackBackoffUntil = 0L



    private fun credentialDigest(address: String, key: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest((address + "\u0000" + key).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    /** Nonblocking shared snapshot for editorial probes. Revalidate on every
     * access, including between requests in a batch. */
    fun currentHints(): List<LastFmCommunityGenreEvidence> {
        val prior = cached ?: return emptyList()
        val address = endpoint()
        val key = apiKey()
        if (gate() !== prior.gate || !prior.gate.accept(prior.ticket) ||
            !isOfficialLastFmPublicConfiguration(address, key) ||
            prior.credentialDigest != credentialDigest(address, key) ||
            nowMillis() - prior.fetchedAt !in 0L until prior.ttl) return emptyList()
        return (prior.read as? LastFmPublicGenreRead.Success)?.evidence.orEmpty()
    }

    /** Nonblocking proof freshness check. A reissued identical response must
     * not revive a snapshot from a revoked ticket or an old credential. */
    fun isCurrentTrackRead(tag: String, result: LastFmGenreTrackRead.Success): Boolean {
        val label = nativeGenreLabelKey(tag) ?: return false
        val prior = publishedTrackCache[label] ?: return false
        val address = endpoint()
        val key = apiKey()
        return prior.read === result && gate() === prior.owner &&
            prior.owner.accept(prior.ticket) &&
            isOfficialLastFmPublicConfiguration(address, key) &&
            prior.digest == credentialDigest(address, key) &&
            nowMillis() - prior.at in 0L until prior.ttl
    }

    /** Public community evidence with independent consent, a bounded first
     * page, shared transport and a process-wide retry budget. */
    suspend fun readTopTracks(tag: String): LastFmGenreTrackRead {
        val label = nativeGenreLabelKey(tag) ?: return LastFmGenreTrackRead.Unavailable
        mutex.lock()
        try {
            val owner = gate()
            val capability = com.music.aria.data.providers.ProviderCapability.COMMUNITY_DISCOVERY
            val provider = com.music.aria.data.providers.BuiltInProviderKeys.LASTFM
            val ticket = owner?.open(capability, provider)
            if (owner == null || ticket == null) {
                trackCache.clear()
                publishedTrackCache = emptyMap()
                return LastFmGenreTrackRead.Denied
            }
            val address = endpoint()
            val key = apiKey()
            if (!isOfficialLastFmPublicConfiguration(address, key)) {
                trackCache.clear()
                publishedTrackCache = emptyMap()
                return LastFmGenreTrackRead.Unavailable
            }
            val digest = credentialDigest(address, key)
            fun current() = gate() === owner && owner.accept(ticket) &&
                endpoint() == address && apiKey() == key
            val now = nowMillis()
            trackCache.entries.removeAll { (_, value) ->
                value.owner !== owner || !owner.accept(value.ticket) ||
                    value.digest != digest || now - value.at !in 0L until value.ttl
            }
            publishedTrackCache = trackCache.toMap()
            trackCache[label]?.let { if (current()) return it.read }
            trackAttempts.removeAll { now - it !in 0L until 6L * 60 * 60 * 1000 }
            if (now < trackBackoffUntil || trackAttempts.size >= 12)
                return LastFmGenreTrackRead.RateLimited
            if (!current()) return LastFmGenreTrackRead.Denied
            trackAttempts += now
            val result = when (val call = com.music.aria.data.providers.ProviderQueryExecutor(owner)
                .execute(capability, provider) { reader.readTopTracks(key, label, ::current) }) {
                is com.music.aria.data.providers.ProviderCallResult.Success -> call.value
                is com.music.aria.data.providers.ProviderCallResult.Failed -> LastFmGenreTrackRead.Unavailable
                else -> LastFmGenreTrackRead.Denied
            }
            if (!current()) return LastFmGenreTrackRead.Denied
            val ttl = when (result) {
                is LastFmGenreTrackRead.Success ->
                    if (result.hints.isEmpty()) 15L * 60 * 1000 else 6L * 60 * 60 * 1000
                LastFmGenreTrackRead.RateLimited -> 5L * 60 * 1000
                LastFmGenreTrackRead.Unavailable -> 15L * 60 * 1000
                LastFmGenreTrackRead.Denied -> 0L
            }
            if (result == LastFmGenreTrackRead.RateLimited) trackBackoffUntil = nowMillis() + ttl
            if (ttl > 0) {
                trackCache[label] = CachedTracks(owner, ticket, digest, result, nowMillis(), ttl)
                while (trackCache.size > 16) trackCache.remove(trackCache.keys.first())
                publishedTrackCache = trackCache.toMap()
            }
            return result
        } finally {
            mutex.unlock()
        }
    }

    suspend fun readTopTags(): LastFmPublicGenreRead {
        mutex.lock()
        try {
            val currentGate = gate()
            val ticket = currentGate?.open(
                com.music.aria.data.providers.ProviderCapability.COMMUNITY_DISCOVERY,
                com.music.aria.data.providers.BuiltInProviderKeys.LASTFM,
            )
            if (currentGate == null || ticket == null) {
                cached = null
                return LastFmPublicGenreRead.Denied
            }
            val address = endpoint()
            val key = apiKey()
            if (!isOfficialLastFmPublicConfiguration(address, key)) {
                cached = null
                return LastFmPublicGenreRead.NeedsConfiguration
            }
            val digest = credentialDigest(address, key)
            fun isCurrent() = gate() === currentGate && currentGate.accept(ticket) &&
                endpoint() == address && apiKey() == key
            cached?.let { prior ->
                if (prior.gate === currentGate && currentGate.accept(prior.ticket) &&
                    prior.credentialDigest == digest && isCurrent() &&
                    nowMillis() - prior.fetchedAt in 0L until prior.ttl
                ) return prior.read
            }
            cached = null
            val result = when (val call = com.music.aria.data.providers.ProviderQueryExecutor(currentGate).execute(
                com.music.aria.data.providers.ProviderCapability.COMMUNITY_DISCOVERY,
                com.music.aria.data.providers.BuiltInProviderKeys.LASTFM,
            ) { reader.readTopTags(key, ::isCurrent) }) {
                is com.music.aria.data.providers.ProviderCallResult.Success -> call.value
                is com.music.aria.data.providers.ProviderCallResult.Failed -> LastFmPublicGenreRead.Unavailable
                else -> LastFmPublicGenreRead.Denied
            }
            if (!isCurrent()) return LastFmPublicGenreRead.Denied
            val ttl = when (result) {
                is LastFmPublicGenreRead.Success -> if (result.evidence.isNotEmpty()) 6L * 60 * 60 * 1000 else 15L * 60 * 1000
                LastFmPublicGenreRead.RateLimited -> 5L * 60 * 1000
                LastFmPublicGenreRead.Unavailable, LastFmPublicGenreRead.Malformed,
                LastFmPublicGenreRead.NeedsConfiguration -> 15L * 60 * 1000
                LastFmPublicGenreRead.Denied -> 0L
            }
            if (ttl > 0) cached = Cached(currentGate, ticket, digest, result, nowMillis(), ttl)
            return result
        } finally {
            mutex.unlock()
        }
    }
}
