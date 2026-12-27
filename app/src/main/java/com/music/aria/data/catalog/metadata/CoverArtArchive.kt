package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.PolicyGuardedCoverArtArchiveTransport
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.catalog.CanonicalCatalogDao
import com.music.aria.data.catalog.MusicBrainzCoverArtCacheEntity
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import com.music.aria.ui.CatalogDecisionTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.util.Locale

internal data class CoverArtArchiveResponse(val status: Int, val body: String?)

internal interface CoverArtArchiveTransport {
    suspend fun get(path: String): CoverArtArchiveResponse
}

/** CAA JSON is looked up first; 307 redirects to binary artwork are left to Coil. */
internal class KtorCoverArtArchiveTransport(
    private val baseUrl: String = "https://coverartarchive.org",
    private val client: HttpClient = HttpClient(OkHttp) { expectSuccess = false },
) : CoverArtArchiveTransport {
    override suspend fun get(path: String): CoverArtArchiveResponse = measureMetadataHttp(
        provider = "coverartarchive",
        endpoint = metadataEndpointLabel(path),
        status = { response: CoverArtArchiveResponse -> response.status },
    ) {
        val response = client.get("${baseUrl.trimEnd('/')}/$path") {
            header(HttpHeaders.UserAgent, defaultMusicBrainzUserAgent())
        }
        CoverArtArchiveResponse(
            status = response.status.value,
            body = if (response.status.value == 200) response.bodyAsText() else null,
        )
    }
}

internal data class MusicBrainzCoverArtCacheEntry(
    val entityType: String,
    val mbid: String,
    val artworkUri: String?,
    val fetchedAtEpochMs: Long,
    val thumbnailUri: String? = null,
)

internal enum class CoverArtSize { THUMBNAIL, HERO }

/**
 * Single Front-v5 eligibility rule for both Room-indexed artist shelves and
 * CAA's cover resolver. A populated URL is not sufficient proof: old cached
 * sleeves expire, and only trusted HTTPS archive hosts may be displayed.
 */
internal fun eligibleVerifiedGroupFrontUrl(
    record: MusicBrainzCoverArtCacheEntry,
    nowEpochMs: Long,
    size: CoverArtSize = CoverArtSize.THUMBNAIL,
): String? {
    if (record.entityType != "verified-artist-group") return null
    val ageMs = nowEpochMs - record.fetchedAtEpochMs
    if (ageMs < 0 || ageMs >= 30L * 24 * 60 * 60 * 1_000) return null
    val url = if (size == CoverArtSize.THUMBNAIL)
        record.thumbnailUri ?: record.artworkUri else record.artworkUri
    return url?.takeIf(::isTrustedArchiveImageUrl)
}

/** Do not rely on a host substring or scheme rewrite for cached URLs. */
internal fun isTrustedArchiveImageUrl(raw: String): Boolean = try {
    val uri = URI(raw)
    val host = uri.host?.lowercase(Locale.ROOT)
    uri.scheme.equals("https", ignoreCase = true) &&
        (host == "coverartarchive.org" || host == "archive.org" ||
            host?.endsWith(".archive.org") == true) &&
        uri.userInfo == null
} catch (_: Exception) {
    false
}

internal interface MusicBrainzCoverArtStore {
    suspend fun read(type: String, mbid: String): MusicBrainzCoverArtCacheEntry?
    suspend fun write(value: MusicBrainzCoverArtCacheEntry)

    /** Production Room implementation reads all official group fronts in one SQL query. */
    suspend fun readVerifiedGroupFronts(mbids: List<String>): List<MusicBrainzCoverArtCacheEntry> =
        mbids.mapNotNull { read("verified-artist-group", it) }
}

/**
 * The strict Front/Poster/approval and 2026-10-27 edition-title policy use versioned Room keys.
 * Pre-policy artwork may have been cached at 1200px yet depict a music video.
 * Keep legacy rows intact for migration safety, but never read them again.
 */
internal fun verifiedFrontCacheType(type: String): String =
    when (type) {
        "release" -> "release:front-v3"
        // A generic group fallback has no Official-edition provenance and
        // must NEVER poison the verified artist shelf's v4 namespace.
        "release-group" -> "release-group:front-v2"
        // Fresh public, group-scoped Front evidence. Do not resurrect old
        // edition-specific or less strictly validated image cache entries.
        "public-release-group" -> "release-group:public-front-v1"
        "public-release" -> "release:public-front-v1"
        // Only the MainViewModel path proving a title-vetted MBID-linked Official Release
        // inside this group's MBID can write this positive v4 evidence.
        "verified-artist-group" -> "release-group:front-v5"
        else -> error("Unsupported cover cache entity type")
    }

internal class RoomMusicBrainzCoverArtStore(
    private val dao: CanonicalCatalogDao,
) : MusicBrainzCoverArtStore {
    override suspend fun read(type: String, mbid: String): MusicBrainzCoverArtCacheEntry? =
        dao.musicBrainzCoverArtCache(verifiedFrontCacheType(type), mbid)?.let {
            MusicBrainzCoverArtCacheEntry(
                type, it.mbid, it.artworkUri, it.fetchedAtEpochMs, it.thumbnailUri,
            )
        }

    override suspend fun readVerifiedGroupFronts(
        mbids: List<String>,
    ): List<MusicBrainzCoverArtCacheEntry> = if (mbids.isEmpty()) emptyList()
    else dao.verifiedGroupFronts(mbids).map {
        MusicBrainzCoverArtCacheEntry(
            "verified-artist-group", it.mbid, it.artworkUri,
            it.fetchedAtEpochMs, it.thumbnailUri,
        )
    }

    override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
        dao.upsertMusicBrainzCoverArtCache(MusicBrainzCoverArtCacheEntity(
            verifiedFrontCacheType(value.entityType), value.mbid,
            value.artworkUri, value.fetchedAtEpochMs, value.thumbnailUri,
        ))
    }
}

/** Development-safe default; Android injects RoomMusicBrainzCoverArtStore. */
private class MemoryCoverArtStore : MusicBrainzCoverArtStore {
    private val cache = mutableMapOf<Pair<String, String>, MusicBrainzCoverArtCacheEntry>()
    override suspend fun read(type: String, mbid: String): MusicBrainzCoverArtCacheEntry? =
        synchronized(cache) { cache[type to mbid] }

    override suspend fun write(value: MusicBrainzCoverArtCacheEntry) {
        synchronized(cache) { cache[value.entityType to value.mbid] = value }
    }
}

/** Differentiates confirmed absence from temporary failures before fallback. */
private sealed interface CoverLookup {
    data class Found(val uri: String, val thumbnailUri: String? = null) : CoverLookup
    data object Missing : CoverLookup
    data object Unavailable : CoverLookup
}

/**
 * Prefer the actual release's front cover. Fall back exclusively to its known
 * ReleaseGroup; never substitute art based only on same title or artist.
 * Cache 404s briefly to avoid re-probing unavailable images on every visit.
 * Transient network/503 responses are not treated as permanent missing art.
 */
internal class CoverArtArchive(
    private val transport: CoverArtArchiveTransport =
        PolicyGuardedCoverArtArchiveTransport(KtorCoverArtArchiveTransport()),
    private val store: MusicBrainzCoverArtStore = MemoryCoverArtStore(),
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
    private val requestTimeoutMs: Long = 6_000L,
    private val telemetry: CatalogCoverTelemetry = CatalogCoverTelemetry.process,
    private val networkPermits: Semaphore? = null,
    private val recordingRequestTimeoutMs: Long = 10_000L,
) {
    private fun cachePermitted(): Boolean {
        // Custom transports are used by legacy unit tests; production's
        // default guarded transport enforces the same gate on Room cache hits.
        val guarded = transport as? PolicyGuardedCoverArtArchiveTransport ?: return true
        return guarded.currentGate()?.open(
            ProviderCapability.RELEASE_ARTWORK,
            BuiltInProviderKeys.COVER_ART_ARCHIVE,
        ) != null
    }

    private val json = Json { ignoreUnknownKeys = true }

    // Different Home/search cards often resolve the same Release concurrently.
    // Share only simultaneous lookups; do not convert transient failures into
    // a long-lived negative cache. Other MBIDs proceed independently.
    private val inFlight = ConcurrentHashMap<Pair<String, String>, CompletableDeferred<CoverLookup>>()

    suspend fun findCover(
        releaseMbid: String?, groupMbid: String?,
        size: CoverArtSize = CoverArtSize.HERO,
    ): String? {
        // Invalid supplied IDs fail closed, including before attempting group art.
        if (!cachePermitted()) return null
        if (releaseMbid != null && !validMbid(releaseMbid)) return null
        if (groupMbid != null && !validMbid(groupMbid)) return null
        if (releaseMbid == null && groupMbid == null) return null

        releaseMbid?.let { mbid ->
            when (val primary = fetch("release", mbid.lowercase(Locale.ROOT))) {
                is CoverLookup.Found -> return primary.urlFor(size).takeIf { cachePermitted() }
                CoverLookup.Unavailable -> return null // Never replace an unknown edition cover.
                CoverLookup.Missing -> Unit // Only a confirmed absence permits group fallback.
            }
        }
        groupMbid?.let { mbid ->
            return when (val fallback = fetch("release-group", mbid.lowercase(Locale.ROOT))) {
                is CoverLookup.Found -> fallback.urlFor(size).takeIf { cachePermitted() }
                CoverLookup.Missing, CoverLookup.Unavailable -> null
            }
        }
        return null
    }

    /**
     * Cached v5 group artwork has already been sourced from an Official
     * exact-title edition. Never make an unverified group CAA request here.
     */
    suspend fun cachedVerifiedGroupCover(
        groupMbid: String, size: CoverArtSize = CoverArtSize.THUMBNAIL,
        requestAllowed: () -> Boolean = { true },
    ): String? {
        if (!validMbid(groupMbid) || !cachePermitted() || !requestAllowed()) return null
        val cached = try { store.read("verified-artist-group", groupMbid.lowercase(Locale.ROOT)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } ?: return null
        if (!cachePermitted() || !requestAllowed()) return null
        val url = eligibleVerifiedGroupFrontUrl(cached, nowEpochMs(), size)
            ?: return null
        if (!cachePermitted() || !requestAllowed()) return null
        telemetry.recordCacheHit()
        return url
    }

    /**
     * Restore already verified album shelves without waiting for another
     * artist-edition HTTP browse. One indexed Room query, distinct MBIDs,
     * identical positive TTL and URL allowlist to the single cover resolver.
     * Offline/malformed/expired cache entries are not published as artwork.
     */
    suspend fun cachedVerifiedGroupCovers(
        groupMbids: List<String>,
        size: CoverArtSize = CoverArtSize.THUMBNAIL,
        requestAllowed: () -> Boolean = { true },
    ): Map<String, String> {
        val ids = groupMbids.asSequence()
            .map { it.lowercase(Locale.ROOT) }
            .filter(::validMbid).distinct().toList()
        if (ids.isEmpty() || !cachePermitted() || !requestAllowed()) return emptyMap()
        val records = try {
            store.readVerifiedGroupFronts(ids)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return emptyMap()
        }
        if (!cachePermitted() || !requestAllowed()) return emptyMap()
        val eligible = ids.toSet()
        val now = nowEpochMs()
        val verified = buildMap<String, String> {
            for (record in records) {
                val id = record.mbid.lowercase(Locale.ROOT)
                if (id !in eligible || id in this) continue
                val url = eligibleVerifiedGroupFrontUrl(record, now, size) ?: continue
                put(id, url)
                telemetry.recordCacheHit()
            }
        }
        if (!cachePermitted() || !requestAllowed()) return emptyMap()
        telemetry.recordVerifiedGroupCachedBatch(verified.size)
        return verified
    }

    /**
     * The archive's exact ReleaseGroup endpoint is a representative sleeve,
     * not evidence for any particular edition or recording. Only approved,
     * explicitly Front-typed art can enter this independent cache namespace.
     */
    suspend fun findPublicGroupFront(
        groupMbid: String, size: CoverArtSize = CoverArtSize.HERO,
        requestAllowed: () -> Boolean = { true },
    ): String? {
        if (!validMbid(groupMbid) || !cachePermitted() || !requestAllowed()) return null
        return (fetch("public-release-group", groupMbid.lowercase(Locale.ROOT), requestAllowed) as? CoverLookup.Found)
            ?.urlFor(size)?.takeIf { cachePermitted() && requestAllowed() }
    }

    /** Strict Front from the exact, independently proven Official edition. */
    suspend fun findPublicReleaseFront(
        releaseMbid: String, requestAllowed: () -> Boolean = { true },
    ): String? {
        if (!validMbid(releaseMbid) || !cachePermitted() || !requestAllowed()) return null
        return (fetch("public-release", releaseMbid.lowercase(Locale.ROOT), requestAllowed) as? CoverLookup.Found)
            ?.urlFor(CoverArtSize.THUMBNAIL)?.takeIf { cachePermitted() && requestAllowed() }
    }

    /** The signed recording-to-edition route supplies an independently proven
     * sleeve candidate. A real exact metadata response exceeded six seconds;
     * give this visible-card route a bounded ten-second budget, without
     * broadening the authority, worker count, cache or Front eligibility. */
    suspend fun findPublicRecordingReleaseFront(
        releaseMbid: String, requestAllowed: () -> Boolean,
    ): String? {
        if (!validMbid(releaseMbid) || !cachePermitted() || !requestAllowed()) return null
        return (fetch("public-release", releaseMbid.lowercase(Locale.ROOT), requestAllowed,
            recordingRequestTimeoutMs) as? CoverLookup.Found)
            ?.urlFor(CoverArtSize.THUMBNAIL)?.takeIf { cachePermitted() && requestAllowed() }
    }

    private fun CoverLookup.Found.urlFor(size: CoverArtSize): String =
        if (size == CoverArtSize.THUMBNAIL) thumbnailUri ?: uri else uri

    private suspend fun fetch(
        type: String, mbid: String, requestAllowed: () -> Boolean = { true },
        timeoutMs: Long = requestTimeoutMs,
    ): CoverLookup {
        val key = type to mbid
        while (true) {
            if (!requestAllowed() || !cachePermitted()) {
                CatalogDecisionTrace.currentDecision("cover_lookup", "not_authorized")
                return CoverLookup.Unavailable
            }
            val proposed = CompletableDeferred<CoverLookup>()
            val existing = inFlight.putIfAbsent(key, proposed)
            if (existing != null) {
                telemetry.recordJoinedRequest()
                try {
                    val result = existing.await()
                    observeLookupResult(result, "joined")
                    return result
                } catch (cancelled: CancellationException) {
                    // A prior screen may own this fetch and be closed while
                    // the next screen is waiting. Retry only when our own
                    // navigation scope is alive; never poison unrelated cards.
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    telemetry.recordRecoveredCoalescedOwnerCancellation()
                    inFlight.remove(key, existing)
                    continue
                }
            }
            try {
                val result = fetchUnshared(type, mbid, requestAllowed, timeoutMs)
                proposed.complete(result)
                observeLookupResult(result, "owner")
                return result
            } catch (cancelled: CancellationException) {
                proposed.cancel(cancelled)
                throw cancelled
            } catch (_: Exception) {
                proposed.complete(CoverLookup.Unavailable)
                observeLookupResult(CoverLookup.Unavailable, "owner")
                return CoverLookup.Unavailable
            } finally {
                inFlight.remove(key, proposed)
            }
        }
    }

    private fun observeLookupResult(result: CoverLookup, source: String) {
        CatalogDecisionTrace.observeCurrent("cover_lookup_result", when (result) {
            is CoverLookup.Found -> "found"
            CoverLookup.Missing -> "missing"
            CoverLookup.Unavailable -> "unavailable"
        }, mapOf("dataSource" to source))
    }

    private suspend fun fetchUnshared(
        type: String, mbid: String, requestAllowed: () -> Boolean, timeoutMs: Long,
    ): CoverLookup {
        val now = nowEpochMs()
        val cached = try {
            store.read(type, mbid)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // A damaged/unavailable cache must not break discovery.
        }
        if (cached != null &&
            (!type.startsWith("public-") || cached.entityType == type) &&
            now >= cached.fetchedAtEpochMs &&
            now - cached.fetchedAtEpochMs < if (cached.artworkUri == null) NEGATIVE_TTL_MS else POSITIVE_TTL_MS
        ) {
            // Room cache is a persistence boundary: never trust old or tampered
            // artwork URLs without the same allowlist used for fresh responses.
            if (cached.artworkUri == null) {
                telemetry.recordNegativeCacheHit()
                CatalogDecisionTrace.currentDecision("cover_lookup", "negative_cache_hit")
                return CoverLookup.Missing
            }
            // A 250px image can be the ONLY artwork the archive publishes.
            // Re-probe it periodically, not on every card composition/visit.
            val smallArtwork = cached.artworkUri.substringBefore('?').let {
                it.endsWith("-250.jpg") || it.endsWith("-250")
            }
            if (safeImageUrl(cached.artworkUri) &&
                (!smallArtwork || now - cached.fetchedAtEpochMs < SMALL_ART_RECHECK_MS)
            ) {
                telemetry.recordCacheHit()
                CatalogDecisionTrace.currentDecision("cover_lookup", "positive_cache_hit")
                return CoverLookup.Found(
                    cached.artworkUri, cached.thumbnailUri?.takeIf(::safeImageUrl),
                )
            }
            // Old small covers get a chance to upgrade; a suspicious cached URL
            // must be revalidated rather than rendered or treated as a 404.
        }

        val started = System.nanoTime()
        fun elapsedMs(): Long = ((System.nanoTime() - started) / 1_000_000L)
            .coerceAtLeast(0L)
        suspend fun request(): CoverArtArchiveResponse? {
            if (!requestAllowed() || !cachePermitted()) return null
            if (CatalogDecisionTrace.hasActiveFlow()) {
                CatalogDecisionTrace.observeCurrent("cover_lookup", "network_admitted",
                    mapOf("count_queue_wait_ms" to elapsedMs().toString()))
            }
            return withTimeoutOrNull(timeoutMs) {
                val endpoint = type.removePrefix("public-")
                transport.get("$endpoint/$mbid")
            }
        }
        val answer = try {
            // Only actual network misses occupy a worker. Cache reads and
            // joined lookups must not queue behind slow independent requests.
            // The timeout starts after admission to the network worker.
            val permits = networkPermits
            if (permits == null) request() else permits.withPermit { request() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (answer == null) {
            telemetry.recordNetwork(-1, elapsedMs())
            CatalogDecisionTrace.currentDecision("cover_lookup", "request_unavailable")
            return CoverLookup.Unavailable
        }
        telemetry.recordNetwork(answer.status, elapsedMs())
        // Revocation/navigation may have happened while the HTTP call was
        // running. Neither positive nor negative cache evidence should be
        // written by an obsolete request.
        if (!requestAllowed() || !cachePermitted()) return CoverLookup.Unavailable
        val art: CoverLookup.Found? = when (answer.status) {
            200 -> try {
                val root = json.parseToJsonElement(answer.body.orEmpty()) as? JsonObject
                val pictures = root?.get("images") as? JsonArray
                if (pictures == null) {
                    CatalogDecisionTrace.currentDecision("cover_parse", "malformed_response")
                    return CoverLookup.Unavailable
                }
                val frontImages = pictures.mapNotNull { it as? JsonObject }
                    .filter { entry ->
                        if (entry["front"]?.jsonPrimitive?.booleanOrNull != true ||
                            entry["approved"]?.jsonPrimitive?.booleanOrNull == false
                        ) return@filter false
                        // MusicBrainz CAA has separate Track, Poster and Front types.
                        // A poster marked front is not evidence of an audio sleeve.
                        val types = entry["types"] as? JsonArray
                        val labels = types?.mapNotNull {
                            runCatching { it.jsonPrimitive.contentOrNull?.lowercase(Locale.ROOT) }
                                .getOrNull()
                        }.orEmpty()
                        val eligible = if (type.startsWith("public-"))
                            entry["approved"]?.jsonPrimitive?.booleanOrNull == true && "front" in labels
                        else labels.isEmpty() || "front" in labels
                        eligible && "poster" !in labels && "track" !in labels
                    }
                // On ambiguous archives the first `front=true` entry may
                // be an unreviewed video still. Prefer explicitly approved
                // Front-labelled art before falling back to untyped entries.
                val rankedFrontImages = frontImages.sortedWith(
                    compareByDescending<JsonObject> {
                        it["approved"]?.jsonPrimitive?.booleanOrNull == true
                    }.thenByDescending { candidate ->
                        (candidate["types"] as? JsonArray)?.any { type ->
                            runCatching {
                                type.jsonPrimitive.contentOrNull.equals("Front", ignoreCase = true)
                            }.getOrDefault(false)
                        } == true
                    },
                )
                val front = rankedFrontImages.firstNotNullOfOrNull { entry ->
                    val thumbs = entry["thumbnails"] as? JsonObject
                    fun thumb(key: String): String? =
                        thumbs?.get(key)?.jsonPrimitive?.contentOrNull?.let(::trustedImageUrl)
                    // Both URLs are retrieved from the SAME verified CAA
                    // Front entry. Never synthesize a thumbnail by changing an
                    // unrelated image URL, especially for video-poster releases.
                    val hero = thumb("1200") ?: thumb("500") ?:
                        entry["image"]?.jsonPrimitive?.contentOrNull?.let(::trustedImageUrl) ?:
                        thumb("250")
                    hero?.let { verified ->
                        CoverLookup.Found(verified,
                            thumb("500") ?: thumb("250") ?: verified)
                    }
                }
                if (front == null && frontImages.isNotEmpty()) {
                    CatalogDecisionTrace.currentDecision("cover_parse", "front_url_unavailable")
                    return CoverLookup.Unavailable
                }
                // A partial malformed array cannot establish a negative cache
                // entry. Preserve any independently verified Front, though.
                if (front == null && pictures.any { it !is JsonObject }) {
                    CatalogDecisionTrace.currentDecision("cover_parse", "malformed_response")
                    return CoverLookup.Unavailable
                }
                CatalogDecisionTrace.currentDecision("cover_parse",
                    if (front == null) "no_eligible_front" else "verified_front")
                front
            } catch (_: Exception) {
                CatalogDecisionTrace.currentDecision("cover_parse", "malformed_response")
                return CoverLookup.Unavailable
            }
            404 -> {
                CatalogDecisionTrace.currentDecision("cover_parse", "not_found")
                null
            }
            else -> return CoverLookup.Unavailable
        }
        if (!requestAllowed() || !cachePermitted()) return CoverLookup.Unavailable
        try {
            store.write(MusicBrainzCoverArtCacheEntry(
                type, mbid, art?.uri, nowEpochMs(), art?.thumbnailUri,
            ))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Cache failure never changes the art already fetched from CAA.
        }
        return art ?: CoverLookup.Missing
    }

    /**
     * CAA metadata sometimes advertises http:// links to its own archive
     * even though the API is fetched over HTTPS. HTTPS-upgrade only a strict
     * allowlist of CAA/archive domains. Never rewrite or admit third-party URLs.
     */
    private fun trustedImageUrl(raw: String): String? {
        val secure = if (raw.startsWith("http://", ignoreCase = true)) {
            "https://" + raw.substring(7)
        } else raw
        return secure.takeIf(::safeImageUrl)
    }

    private fun safeImageUrl(raw: String): Boolean = isTrustedArchiveImageUrl(raw)

    private fun validMbid(value: String): Boolean = MBID.matches(value.lowercase(Locale.ROOT))

    private companion object {
        const val SMALL_ART_RECHECK_MS = 6L * 60 * 60 * 1_000
        const val POSITIVE_TTL_MS = 30L * 24 * 60 * 60 * 1_000
        const val NEGATIVE_TTL_MS = 24L * 60 * 60 * 1_000
        val MBID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
