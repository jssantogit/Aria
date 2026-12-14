package com.music.aria.data.catalog.metadata.discogs

import com.music.aria.BuildConfig
import com.music.aria.data.catalog.metadata.discogsNativeLabelKey
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderRequestDeniedException
import com.music.aria.data.providers.RateLimitedProviderTransport
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Discogs tags are typed, verified source predicates. Genre and Style are NOT
 * interchangeable and neither is a music asset or a MusicBrainz identity.
 */
internal data class DiscogsEditorialQuery(
    val sourceName: String,
    val isStyle: Boolean,
    /** Optional exact Discogs Genre required in addition to a Style. */
    val requiredGenre: String? = null,
    /** Optional source search predicate, not proof of a recent edition. */
    val releaseYear: Int? = null,
) {
    fun isValid(): Boolean = discogsNativeLabelKey(sourceName) != null &&
        (requiredGenre == null || (isStyle && discogsNativeLabelKey(requiredGenre) != null)) &&
        (releaseYear == null || releaseYear in 1000..9999)
}

/** Per-gesture verified output target; raw positions remain capped at twelve. */
internal const val DISCOGS_SCROLL_VERIFIED_TARGET = 8
internal const val DISCOGS_GENRE_LANDING_TARGET = 12

internal data class DiscogsEditorialCandidate(
    val masterId: Long,
    val releaseId: Long,
    val title: String,
    val artist: String,
    val year: Int?,
    val formats: List<String>,
    /** Exact artist IDs from the same verified release, never a name match. */
    val creditedArtists: List<Pair<Long, String>> = emptyList(),
    val nativeGenres: List<String> = emptyList(),
    val nativeStyles: List<String> = emptyList(),
    /** Date of a verified main edition, with corroborated Master year. */
    val mainEditionDate: String? = null,
) {
    val browseId: String get() = "discogs:release:$releaseId"
}

/**
 * Source index position, independent of the number of releases that passed
 * verification. The signature prevents a changing Discogs index page from
 * silently shifting already-consumed candidates between scroll requests.
 */
internal data class DiscogsEditorialCursor(
    val page: Int = 1,
    val candidatePosition: Int = 0,
    val pageSignature: Int? = null,
    /** Only landing checkpoints may safely restart a predicate on drift. */
    val landingCheckpoint: Boolean = false,
) {
    fun isValid(): Boolean = page in 1..1000 &&
        candidatePosition in 0..12 &&
        (candidatePosition == 0 || pageSignature != null) &&
        (!landingCheckpoint || pageSignature != null)
}

internal sealed interface DiscogsGranularRead {
    data class Page(
        val releases: List<DiscogsEditorialCandidate>,
        val nextCursor: DiscogsEditorialCursor?,
        val consumedCandidates: Int,
        val hydratedCandidates: Int,
        /** A safety ceiling is not proof of source exhaustion. */
        val stoppedByPageLimit: Boolean = false,
    ) : DiscogsGranularRead

    data class Interrupted(
        val releases: List<DiscogsEditorialCandidate>,
        val retryCursor: DiscogsEditorialCursor,
        val failure: DiscogsEditorialResult,
    ) : DiscogsGranularRead
}

/** Shared logical acquisition budget for one sequential landing, not an HTTP
 * quota. A position may hydrate at most one Master and one main Release;
 * transport retries and the process-wide rate limiter remain independent. */
internal class DiscogsLandingBudget(
    private val maxPositions: Int = 36,
    private val maxIndexReads: Int = 18,
) {
    init { require(maxPositions > 0 && maxIndexReads > 0) }
    var consumedPositions: Int = 0
        private set
    var indexReads: Int = 0
        private set

    fun canStart(laterPredicates: Int = 0): Boolean =
        consumedPositions < maxPositions - laterPredicates.coerceAtLeast(0) &&
            indexReads < maxIndexReads - laterPredicates.coerceAtLeast(0)

    fun takeIndex(laterPredicates: Int): Boolean {
        if (!canStart(laterPredicates)) return false
        indexReads++
        return true
    }

    /** Reserve one extra index page and a bounded position allowance inside
     * the SAME landing budget; unused reserved positions are not reclaimed. */
    fun reserveRecentProbe(maxProbePositions: Int = 8): Int {
        if (!canStart() || maxProbePositions <= 0) return 0
        val positions = minOf(maxProbePositions, maxPositions - consumedPositions)
        if (!takeIndex(0)) return 0
        consumedPositions += positions
        return positions
    }

    fun takePosition(laterPredicates: Int): Boolean {
        if (consumedPositions >= maxPositions - laterPredicates.coerceAtLeast(0))
            return false
        consumedPositions++
        return true
    }
}

internal sealed interface DiscogsEditorialResult {
    data class Verified(
        val releases: List<DiscogsEditorialCandidate>,
        /** A partial landing is not a successful, uninterrupted scan. */
        val interruption: DiscogsEditorialResult? = null,
        /** Landing budget ended, not source exhaustion or transport failure. */
        val budgetLimited: Boolean = false,
    ) : DiscogsEditorialResult
    data object Unauthorized : DiscogsEditorialResult
    data object Disabled : DiscogsEditorialResult
    data object Unavailable : DiscogsEditorialResult
    data object InvalidQuery : DiscogsEditorialResult
    data class Throttled(val retryAfterSeconds: Long?) : DiscogsEditorialResult
}

internal interface DiscogsGenreSearchTransport {
    suspend fun search(
        query: DiscogsEditorialQuery,
        token: String,
        userAgent: String,
        page: Int,
    ): DiscogsHttpResponse
}

/** No redirects: a Discogs token is sent only to the fixed API endpoint. */
internal class KtorDiscogsGenreSearchTransport(
    private val client: HttpClient = HttpClient(OkHttp) {
        expectSuccess = false
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = 12_000L
            connectTimeoutMillis = 7_000L
            socketTimeoutMillis = 12_000L
        }
    },
) : DiscogsGenreSearchTransport {
    override suspend fun search(
        query: DiscogsEditorialQuery,
        token: String,
        userAgent: String,
        page: Int,
    ): DiscogsHttpResponse {
        require(query.isValid() && page in 1..1000)
        val response = client.get("https://api.discogs.com/database/search") {
            header(HttpHeaders.UserAgent, userAgent)
            header(HttpHeaders.Accept, "application/vnd.discogs.v2.discogs+json")
            header(HttpHeaders.Authorization, "Discogs token=$token")
            parameter("type", "master")
            parameter(if (query.isStyle) "style" else "genre", query.sourceName)
            query.requiredGenre?.let { parameter("genre", it) }
            query.releaseYear?.let { parameter("year", it) }
            parameter("per_page", 12)
            parameter("page", page)
        }
        if ((response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L) > 131_072L) {
            response.bodyAsChannel().cancel()
            return DiscogsHttpResponse(413, "")
        }
        val bytes = java.io.ByteArrayOutputStream()
        val channel = response.bodyAsChannel()
        val buffer = ByteArray(8_192)
        while (true) {
            val n = channel.readAvailable(buffer)
            if (n < 0) break
            if (n == 0) continue
            if (bytes.size() + n > 131_072) {
                channel.cancel()
                return DiscogsHttpResponse(413, "")
            }
            bytes.write(buffer, 0, n)
        }
        return DiscogsHttpResponse(
            response.status.value,
            bytes.toByteArray().toString(Charsets.UTF_8),
            response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
                ?.takeIf { it in 0..86_400L },
        )
    }
}

/** A structured search row is only a candidate until the Master and its
 * main Release independently corroborate its tag and source-owned linkage. */
/**
 * Source search hints are OBSERVATIONS, not identity/admission evidence.
 * A Master/Release still needs independent detail verification before it
 * enters canonical Home/genre/artist shelves.
 */
internal data class DiscogsEditorialMasterIndexHint(
    val mainReleaseId: Long?,
    val genres: List<String>?,
    val styles: List<String>?,
)

internal data class DiscogsEditorialIndexPage(
    val masterIds: List<Long>,
    val hasNext: Boolean,
    val hints: Map<Long, DiscogsEditorialMasterIndexHint> = emptyMap(),
)

internal object DiscogsEditorialMasterParsing {
    private val json = Json { ignoreUnknownKeys = true }

    fun page(body: String, expectedPage: Int): DiscogsEditorialIndexPage? {
        if (expectedPage !in 1..1000 || body.length > 131_072) return null
        val root = try { json.parseToJsonElement(body) as? JsonObject }
            catch (_: Exception) { null } ?: return null
        val paging = root["pagination"] as? JsonObject ?: return null
        if ((paging["page"] as? JsonPrimitive)?.intOrNull != expectedPage)
            return null
        val pages = (paging["pages"] as? JsonPrimitive)?.intOrNull
            ?: return null
        if (pages !in expectedPage..100_000) return null
        // The fixed transport always asks for 12; reject a larger surprise
        // page before accepting a truncated list as the whole candidate set.
        val perPage = (paging["per_page"] as? JsonPrimitive)?.intOrNull
        if (perPage != null && perPage !in 1..12) return null
        val rows = root["results"] as? JsonArray ?: return null
        if (rows.size > 12) return null
        fun tags(obj: JsonObject, key: String): List<String>? {
            val field = obj[key] as? JsonArray ?: return null
            if (field.size > 64) return null
            return field.map { (it as? JsonPrimitive)?.contentOrNull
                ?.takeIf { name -> name.length in 2..80 &&
                    name.none(Character::isISOControl) } ?: return null
            }
        }
        val hints = linkedMapOf<Long, DiscogsEditorialMasterIndexHint>()
        val ids = rows.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            if ((obj["type"] as? JsonPrimitive)?.contentOrNull != "master") {
                return@mapNotNull null
            }
            val id = (obj["id"] as? JsonPrimitive)?.longOrNull
                ?.takeIf { it in 1..999_999_999_999L } ?: return@mapNotNull null
            hints.putIfAbsent(id, DiscogsEditorialMasterIndexHint(
                mainReleaseId = (obj["main_release"] as? JsonPrimitive)?.longOrNull
                    ?.takeIf { it in 1..999_999_999_999L },
                genres = tags(obj, "genre"),
                styles = tags(obj, "style"),
            ))
            id
        }.distinct()
        return DiscogsEditorialIndexPage(ids, expectedPage < pages, hints)
    }

    /** Kept for the original first-page contract and callers. */
    fun candidates(body: String): List<Long>? = page(body, 1)?.masterIds
}

/** A recent pressing of an older work is not a recent original edition.
 * Require the actual main edition and exact release date, consistent with
 * both source years, and an explicit non-compilation audio format. */
internal fun discogsEditorialMainEditionDate(master: DiscogsMasterRecord, release: DiscogsRecord): String? {
    if (master.link.kind != DiscogsKind.MASTER || release.link.kind != DiscogsKind.RELEASE ||
        master.mainReleaseId != release.link.id || release.masterId != master.link.id || release.unofficial)
        return null
    val date=release.releasedDate?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() } ?: return null
    if (master.year != date.year || release.year != date.year) return null
    val formats=release.formats.map { it.trim().lowercase(java.util.Locale.ROOT) }.toSet()
    if (formats.none { it in setOf("album","single","ep") } ||
        formats.none { it in setOf("cd","vinyl","file","cassette","digital media","sacd","flac","mp3","wav") } ||
        formats.any { it in setOf("reissue","repress","remastered","compilation","unofficial release","partially unofficial") })
        return null
    return date.toString()
}

internal fun discogsEditorialMasterMatches(
    master: DiscogsMasterRecord,
    query: DiscogsEditorialQuery,
): Boolean {
    if (!query.isValid() || (query.releaseYear != null && master.year != query.releaseYear)) return false
    val entries = if (query.isStyle) master.styles else master.genres
    return entries.any { it.trim().equals(query.sourceName, ignoreCase = true) } &&
        (query.requiredGenre == null || master.genres.any {
            it.trim().equals(query.requiredGenre, ignoreCase = true)
        })
}

/** Independent of MusicBrainz and iTunes. Never uses image/search snippets as
 * identity evidence and never interprets result order as popularity. */
internal class DiscogsNativeGenreEditorial(
    private val transport: DiscogsGenreSearchTransport = KtorDiscogsGenreSearchTransport(),
    private val editions: DiscogsNativeEditionReader = DiscogsNativeEditionClient(),
    private val tokenProvider: () -> String? = { null },
    private val enabled: Boolean = false,
    private val limiter: DiscogsRateLimiter = DiscogsRequestBudget.limiter,
    private val admission: RateLimitedProviderTransport = RateLimitedProviderTransport(),
    private val userAgent: String =
        "BitChord/${BuildConfig.VERSION_NAME} (https://github.com/jssantogit/BitChord)",
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    // One source-owned, bounded, in-memory index snapshot per recent predicate.
    // Only a new cursor (position=0, no signature) can use it. Partial
    // cursors MUST reread the index to detect shifted source positions.
    // Every call still checks capability and token before cache access, and
    // every candidate still requires independently verified Master + Release.
    private data class IndexKey(val query: DiscogsEditorialQuery, val page: Int)
    private data class IndexedAt(
        val page: DiscogsEditorialIndexPage,
        val instantMs: Long,
        /** One-way in-memory binding; the access token is never cached. */
        val tokenDigest: ByteArray,
    )
    private val recentIndexes = linkedMapOf<IndexKey, IndexedAt>()
    private val indexTtlMs = 120_000L
    private val maxCachedIndexes = 20
    private val indexReadLocks = Array(32) { Mutex() }

    private fun digestForCache(token: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))

    private fun cachedIndex(query: DiscogsEditorialQuery, page: Int,
                            tokenDigest: ByteArray): DiscogsEditorialIndexPage? =
        synchronized(recentIndexes) {
            val key = IndexKey(query, page)
            val value = recentIndexes[key] ?: return@synchronized null
            if (clockMs() - value.instantMs !in 0L..indexTtlMs ||
                !value.tokenDigest.contentEquals(tokenDigest)
            ) {
                recentIndexes.remove(key)
                null
            } else value.page
        }

    private fun recordIndex(query: DiscogsEditorialQuery, page: Int,
                            parsed: DiscogsEditorialIndexPage, tokenDigest: ByteArray) {
        synchronized(recentIndexes) {
            val key = IndexKey(query, page)
            recentIndexes.remove(key)
            recentIndexes[key] = IndexedAt(parsed, clockMs(), tokenDigest)
            if (recentIndexes.size > maxCachedIndexes) {
                recentIndexes.remove(recentIndexes.keys.first())
            }
        }
    }

    private sealed interface IndexRead {
        data class Ready(val page: DiscogsEditorialIndexPage) : IndexRead
        data class Failed(val reason: DiscogsEditorialResult) : IndexRead
    }

    /** Coordinate fresh-page reads without sharing stale signed cursors.
     * Recheck both permissions and the credential after waiting for a peer.
     * Errors never enter the positive index cache. */
    private suspend fun readIndex(
        query: DiscogsEditorialQuery, page: Int, token: String,
        tokenDigest: ByteArray, forceFresh: Boolean,
    ): IndexRead {
        val stripe = (IndexKey(query, page).hashCode() and Int.MAX_VALUE) %
            indexReadLocks.size
        return indexReadLocks[stripe].withLock {
            if (!enabled || !admission.permitted(
                    ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.DISCOGS,
                ) || !admission.permitted(
                    ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.DISCOGS,
                )) return@withLock IndexRead.Failed(DiscogsEditorialResult.Disabled)
            if (tokenProvider()?.trim() != token)
                return@withLock IndexRead.Failed(DiscogsEditorialResult.Unauthorized)
            if (!forceFresh) cachedIndex(query, page, tokenDigest)?.let {
                return@withLock IndexRead.Ready(it)
            }
            val response = try {
                admission.execute(
                    capability = ProviderCapability.CATALOG_SEARCH,
                    provider = BuiltInProviderKeys.DISCOGS,
                    scheduleLimited = { block ->
                        limiter.runHttpLimited(authenticated = true) { block() }
                    },
                    networkCall = { transport.search(query, token, userAgent, page) },
                )
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: ProviderRequestDeniedException) {
                  return@withLock IndexRead.Failed(DiscogsEditorialResult.Disabled)
              } catch (_: Exception) {
                  return@withLock IndexRead.Failed(DiscogsEditorialResult.Unavailable)
              }
            when (response.status) {
                200 -> {
                    val parsed = DiscogsEditorialMasterParsing.page(response.body, page)
                        ?: return@withLock IndexRead.Failed(DiscogsEditorialResult.Unavailable)
                    recordIndex(query, page, parsed, tokenDigest)
                    IndexRead.Ready(parsed)
                }
                401, 403 -> IndexRead.Failed(DiscogsEditorialResult.Unauthorized)
                429 -> IndexRead.Failed(
                    DiscogsEditorialResult.Throttled(response.retryAfterSeconds),
                )
                else -> IndexRead.Failed(DiscogsEditorialResult.Unavailable)
            }
        }
    }

    // Master evidence can be reused even if its Genre/Style did not match the
    // first query. It is a positive, exact source identity, not a negative
    // result or an assertion that an unrelated Release has been checked.
    private data class MasterEvidence(
        val master: DiscogsMasterRecord,
        val instantMs: Long,
        val tokenDigest: ByteArray,
    )
    private val verifiedMasters = linkedMapOf<Long, MasterEvidence>()
    private val maxVerifiedMasters = 80

    private fun cachedMaster(masterId: Long, tokenDigest: ByteArray):
        DiscogsMasterRecord? = synchronized(verifiedMasters) {
        val evidence = verifiedMasters[masterId] ?: return@synchronized null
        if (clockMs() - evidence.instantMs !in 0L..indexTtlMs ||
            !evidence.tokenDigest.contentEquals(tokenDigest)
        ) {
            verifiedMasters.remove(masterId)
            null
        } else evidence.master
    }

    private fun rememberMaster(master: DiscogsMasterRecord, tokenDigest: ByteArray) {
        if (master.link.kind != DiscogsKind.MASTER ||
            master.link.id !in 1..999_999_999_999L
        ) return
        synchronized(verifiedMasters) {
            verifiedMasters.remove(master.link.id)
            verifiedMasters[master.link.id] =
                MasterEvidence(master, clockMs(), tokenDigest)
            if (verifiedMasters.size > maxVerifiedMasters)
                verifiedMasters.remove(verifiedMasters.keys.first())
        }
    }

    // Reusing positive evidence avoids repeated Master/Release HTTP reads
    // when the same source Master appears in another Genre/Style index.
    // No negative result, token, search thumbnail or unverified row is cached.
    private data class VerifiedPair(
        val master: DiscogsMasterRecord,
        val release: DiscogsRecord,
        val instantMs: Long,
        val tokenDigest: ByteArray,
    )
    private val verifiedPairs = linkedMapOf<Long, VerifiedPair>()
    private val maxVerifiedPairs = 80

    private fun cachedPair(masterId: Long, tokenDigest: ByteArray): VerifiedPair? =
        synchronized(verifiedPairs) {
            val pair = verifiedPairs[masterId] ?: return@synchronized null
            if (clockMs() - pair.instantMs !in 0L..indexTtlMs ||
                !pair.tokenDigest.contentEquals(tokenDigest)
            ) {
                verifiedPairs.remove(masterId)
                null
            } else pair
        }

    /** Reuse only current Master/Release evidence already hydrated for a shelf.
     * No additional Discogs requests, no search by title and no stale/token-
     * mismatched cache reuse. Artwork admission is checked by the resolver. */
    internal fun cachedArtworkEvidenceForRelease(
        releaseId: Long,
        onRejected: (DiscogsArtworkOutcome) -> Unit = {},
    ): DiscogsRecord? {
        val evidence = cachedMasterReleaseEvidence(releaseId, onRejected) ?: return null
        if (com.music.aria.data.catalog.metadata.discogsDigitalArtworkUpc(evidence) == null) {
            onRejected(DiscogsArtworkOutcome.INELIGIBLE_EDITION)
            return null
        }
        return evidence
    }

    /** Source-only observation of the current verified main release.
     * No claim of digital eligibility or permission to publish Apple art. */
    internal fun cachedMasterReleaseEvidence(
        releaseId: Long,
        onRejected: (DiscogsArtworkOutcome) -> Unit = {},
    ): DiscogsRecord? {
        fun reject(reason: DiscogsArtworkOutcome): DiscogsRecord? {
            onRejected(reason)
            return null
        }
        if (releaseId !in 1..999_999_999_999L)
            return reject(DiscogsArtworkOutcome.NO_CURRENT_EVIDENCE)
        if (!enabled ||
            !admission.permitted(ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.DISCOGS) ||
            !admission.permitted(ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.DISCOGS)
        ) return reject(DiscogsArtworkOutcome.POLICY_DENIED)
        val token = tokenProvider()?.trim()?.takeIf(String::isNotBlank)
            ?: return reject(DiscogsArtworkOutcome.POLICY_DENIED)
        val digest = digestForCache(token)
        val now = clockMs()
        val (current, expired) = synchronized(verifiedPairs) {
            val matching = verifiedPairs.values.filter {
                it.tokenDigest.contentEquals(digest) &&
                    it.release.link.kind == DiscogsKind.RELEASE &&
                    it.release.link.id == releaseId &&
                    it.master.mainReleaseId == releaseId &&
                    it.release.masterId == it.master.link.id
            }
            matching.filter { now - it.instantMs in 0L..indexTtlMs }
                .map { it.release }.distinct() to
                matching.any { now - it.instantMs !in 0L..indexTtlMs }
        }
        val evidence = current.singleOrNull() ?: return reject(when {
            current.size > 1 -> DiscogsArtworkOutcome.AMBIGUOUS_EVIDENCE
            expired -> DiscogsArtworkOutcome.EXPIRED_EVIDENCE
            else -> DiscogsArtworkOutcome.NO_CURRENT_EVIDENCE
        })
        if (tokenProvider()?.trim() != token ||
            !admission.permitted(ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.DISCOGS) ||
            !admission.permitted(ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.DISCOGS)
        ) return reject(DiscogsArtworkOutcome.POLICY_DENIED)
        return evidence
    }

    private fun rememberVerifiedPair(
        masterId: Long, master: DiscogsMasterRecord,
        release: DiscogsRecord, tokenDigest: ByteArray,
    ) {
        synchronized(verifiedPairs) {
            verifiedPairs.remove(masterId)
            verifiedPairs[masterId] =
                VerifiedPair(master, release, clockMs(), tokenDigest)
            if (verifiedPairs.size > maxVerifiedPairs)
                verifiedPairs.remove(verifiedPairs.keys.first())
        }
    }

    private fun verifiedCandidate(
        masterId: Long, master: DiscogsMasterRecord,
        release: DiscogsRecord, query: DiscogsEditorialQuery,
    ): DiscogsEditorialCandidate? {
        if (master.link.kind != DiscogsKind.MASTER || master.link.id != masterId ||
            !discogsEditorialMasterMatches(master, query)
        ) return null
        val releaseId = master.mainReleaseId ?: return null
        if (release.link.kind != DiscogsKind.RELEASE ||
            release.link.id != releaseId || release.masterId != masterId ||
            release.unofficial || release.title.isBlank() ||
            release.artistNames.isEmpty()
        ) return null
        return DiscogsEditorialCandidate(
            masterId = masterId, releaseId = releaseId,
            title = release.title, artist = release.artistNames.joinToString(", "),
            year = release.year ?: master.year, formats = release.formats,
            creditedArtists = if (release.artistIds.size == release.artistNames.size)
                release.artistIds.zip(release.artistNames) else emptyList(),
            nativeGenres = master.genres,
            nativeStyles = master.styles,
            mainEditionDate = discogsEditorialMainEditionDate(master,release),
        )
    }

    private fun cachedCandidate(
        masterId: Long, query: DiscogsEditorialQuery, tokenDigest: ByteArray,
    ): DiscogsEditorialCandidate? = cachedPair(masterId, tokenDigest)?.let {
        verifiedCandidate(masterId, it.master, it.release, query)
    }

    /**
     * One bounded scroll gesture examines at most [maxCandidates] index
     * positions, regardless of how many verified releases those positions
     * yield. No candidate after the visual target is discarded.
     *
     * Existing discover() remains the compatible, bounded landing sampler;
     * this cursor API is independently testable before wiring UI continuation.
     */
    suspend fun discoverGranular(
        query: DiscogsEditorialQuery,
        cursor: DiscogsEditorialCursor = DiscogsEditorialCursor(),
        knownMasterIds: Set<Long> = emptySet(),
        maxCandidates: Int = 4,
        /** Optional in-gesture boundary: finish a four-position chunk once
         * verified records appear, without repeating the same source index.
         * A new gesture still rechecks signed partial cursor pages. */
        stopAfterVerifiedChunk: Int? = null,
        /** Stop at a verified output target without consuming a later row. */
        maxVerifiedReleases: Int = maxCandidates,
        /** Optional editorial predicate over already verified identities.
         * Nonmatching candidates still consume raw positions and are cached
         * only as ordinary source evidence. The predicate grants no identity. */
        includeCandidate: (DiscogsEditorialCandidate) -> Boolean = { true },
        /** Fully verified source identity, emitted before the bounded batch ends. */
        onVerified: suspend (DiscogsEditorialCandidate) -> Unit = {},
    ): DiscogsGranularRead {
        fun interrupted(reason: DiscogsEditorialResult,
                        retry: DiscogsEditorialCursor = cursor,
                        releases: List<DiscogsEditorialCandidate> = emptyList()) =
            DiscogsGranularRead.Interrupted(releases, retry, reason)
        if (!query.isValid() || !cursor.isValid() || maxCandidates !in 1..12 ||
            maxVerifiedReleases !in 1..maxCandidates ||
            (stopAfterVerifiedChunk != null &&
                (stopAfterVerifiedChunk !in 1..4 ||
                    maxCandidates < stopAfterVerifiedChunk))
        ) return interrupted(DiscogsEditorialResult.InvalidQuery)
        if (!enabled || !admission.permitted(
                ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.DISCOGS,
            ) || !admission.permitted(
                ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.DISCOGS,
            )) return interrupted(DiscogsEditorialResult.Disabled)
        val token = tokenProvider()?.trim()?.takeIf(::isValidDiscogsSearchToken)
            ?: return interrupted(DiscogsEditorialResult.Unauthorized)
        val tokenDigest = digestForCache(token)
        val index = when (val read = readIndex(
            query, cursor.page, token, tokenDigest,
            forceFresh = cursor.pageSignature != null || cursor.candidatePosition != 0,
        )) {
            is IndexRead.Ready -> read.page
            is IndexRead.Failed -> return interrupted(read.reason)
        }
        val signature = 31 * index.masterIds.hashCode() +
            if (index.hasNext) 1 else 0
        if (cursor.candidatePosition > index.masterIds.size ||
            (cursor.pageSignature != null && cursor.pageSignature != signature)
        ) {
            // A landing checkpoint is an optimization, not an entitlement
            // to skip source rows after drift. Restart with known IDs intact.
            if (cursor.landingCheckpoint) return DiscogsGranularRead.Page(
                emptyList(), DiscogsEditorialCursor(), 0, 0,
            )
            return interrupted(DiscogsEditorialResult.Unavailable)
        }
        var position = cursor.candidatePosition
        var hydrated = 0
        val releases = mutableListOf<DiscogsEditorialCandidate>()
        fun retryAtCurrent() = DiscogsEditorialCursor(cursor.page, position, signature)

        while (position < index.masterIds.size &&
            position - cursor.candidatePosition < maxCandidates &&
            releases.size < maxVerifiedReleases
        ) {
            // Only this single network snapshot is reused within one gesture.
            // On the NEXT gesture, a partial cursor must still fetch/compare
            // its index signature; no unbounded or stale cache fast-path.
            val consumed = position - cursor.candidatePosition
            if (stopAfterVerifiedChunk != null && releases.isNotEmpty() &&
                consumed > 0 && consumed % stopAfterVerifiedChunk == 0
            ) break
            val masterId = index.masterIds[position]
            if (masterId in knownMasterIds) {
                position++
                continue
            }
            val previouslyVerified = cachedCandidate(masterId, query, tokenDigest)
            if (previouslyVerified != null) {
                if (includeCandidate(previouslyVerified)) {
                    releases += previouslyVerified
                    onVerified(previouslyVerified)
                }
                position++
                continue
            }
            val cached = cachedMaster(masterId, tokenDigest)
            val masterResult = if (cached != null) {
                DiscogsLookupResult.FoundMaster(cached)
            } else try { editions.master(masterId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { DiscogsLookupResult.Unavailable }
            if (cached == null) hydrated++
            when (masterResult) {
                is DiscogsLookupResult.Throttled ->
                    return interrupted(
                        DiscogsEditorialResult.Throttled(masterResult.retryAfterSeconds),
                        retryAtCurrent(), releases)
                DiscogsLookupResult.Unauthorized ->
                    return interrupted(DiscogsEditorialResult.Unauthorized, retryAtCurrent(), releases)
                DiscogsLookupResult.Disabled ->
                    return interrupted(DiscogsEditorialResult.Disabled, retryAtCurrent(), releases)
                DiscogsLookupResult.Unavailable, DiscogsLookupResult.Malformed ->
                    return interrupted(DiscogsEditorialResult.Unavailable, retryAtCurrent(), releases)
                else -> Unit
            }
            val master = (masterResult as? DiscogsLookupResult.FoundMaster)?.record
            if (master != null && master.link.kind == DiscogsKind.MASTER &&
                master.link.id == masterId
            ) rememberMaster(master, tokenDigest)
            if (master == null || master.link.id != masterId ||
                master.link.kind != DiscogsKind.MASTER ||
                !discogsEditorialMasterMatches(master, query)
            ) {
                position++
                continue
            }
            val releaseId = master.mainReleaseId
            if (releaseId == null) {
                position++
                continue
            }
            val releaseResult = try { editions.release(releaseId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { DiscogsLookupResult.Unavailable }
            when (releaseResult) {
                is DiscogsLookupResult.Throttled ->
                    return interrupted(
                        DiscogsEditorialResult.Throttled(releaseResult.retryAfterSeconds),
                        retryAtCurrent(), releases)
                DiscogsLookupResult.Unauthorized ->
                    return interrupted(DiscogsEditorialResult.Unauthorized, retryAtCurrent(), releases)
                DiscogsLookupResult.Disabled ->
                    return interrupted(DiscogsEditorialResult.Disabled, retryAtCurrent(), releases)
                DiscogsLookupResult.Unavailable, DiscogsLookupResult.Malformed ->
                    return interrupted(DiscogsEditorialResult.Unavailable, retryAtCurrent(), releases)
                else -> Unit
            }
            val release = (releaseResult as? DiscogsLookupResult.Found)?.record
            val verified = release?.let { verifiedCandidate(masterId, master, it, query) }
            if (verified != null && release != null) {
                rememberVerifiedPair(masterId, master, release, tokenDigest)
                if (includeCandidate(verified)) {
                    releases += verified
                    // In-place streaming changes presentation latency, not source
                    // authorization, cursor advancement or HTTP request budget.
                    onVerified(verified)
                }
            }
            position++
        }
        val next = if (position < index.masterIds.size)
            DiscogsEditorialCursor(cursor.page, position, signature)
        else if (index.hasNext && cursor.page < 1000)
            DiscogsEditorialCursor(cursor.page + 1)
        else null
        return DiscogsGranularRead.Page(
            releases, next, position - cursor.candidatePosition, hydrated,
            stoppedByPageLimit = index.hasNext && cursor.page == 1000 &&
                position == index.masterIds.size,
        )
    }

    suspend fun discover(
        query: DiscogsEditorialQuery,
        maxReleases: Int = 4,
        /** Publish each fully verified source Release before the sample ends. */
        onVerified: suspend (DiscogsEditorialCandidate) -> Unit = {},
    ): DiscogsEditorialResult = discoverDistinct(
        query, maxReleases, emptySet(), onVerified = onVerified,
    )

    /** Fill the sample with new identities across overlapping predicates.
     * Already-published Masters belong to this caller's current snapshot;
     * they cannot consume another predicate's verified-release slots. */
    suspend fun discoverDistinct(
        query: DiscogsEditorialQuery,
        maxReleases: Int,
        knownMasterIds: Set<Long>,
        /** Called only for a safely settled prefix of the landing scan. */
        onCheckpoint: (DiscogsEditorialCursor) -> Unit = {},
        onVerified: suspend (DiscogsEditorialCandidate) -> Unit = {},
        landingBudget: DiscogsLandingBudget? = null,
        laterPredicates: Int = 0,
    ): DiscogsEditorialResult {
        if (!query.isValid() || maxReleases !in 1..DISCOGS_GENRE_LANDING_TARGET)
            return DiscogsEditorialResult.InvalidQuery
        if (!enabled || !admission.permitted(
            ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.DISCOGS,
        ) || !admission.permitted(
            ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.DISCOGS,
        )) return DiscogsEditorialResult.Disabled
        val token = tokenProvider()?.trim()?.takeIf(::isValidDiscogsSearchToken)
            ?: return DiscogsEditorialResult.Unauthorized
        val tokenDigest = digestForCache(token)
        val verified = mutableListOf<DiscogsEditorialCandidate>()
        val hydratedMasterIds = HashSet<Long>()
        // Transport failures are not negative evidence. Overlapping Discogs
        // index pages can legitimately repeat a Master; allow the next page
        // to retry an unresolved Master instead of permanently blacklisting it.
        val unresolvedMasterIds = HashSet<Long>()
        var firstUnresolved: DiscogsEditorialCursor? = null
        var checkpoint: DiscogsEditorialCursor? = null
        fun interrupted(reason: DiscogsEditorialResult): DiscogsEditorialResult {
            (firstUnresolved ?: checkpoint)?.let(onCheckpoint)
            return if (verified.isEmpty()) reason else DiscogsEditorialResult.Verified(
                verified.distinctBy { it.masterId }, interruption = reason,
            )
        }
        fun limited(): DiscogsEditorialResult.Verified {
            (firstUnresolved ?: checkpoint)?.let(onCheckpoint)
            return DiscogsEditorialResult.Verified(
                verified.distinctBy { it.masterId },
                interruption = DiscogsEditorialResult.Unavailable.takeIf {
                    unresolvedMasterIds.isNotEmpty()
                },
                budgetLimited = true,
            )
        }
        // Fill the caller's bounded sample with verified releases, not just
        // the first non-empty index page. Check all 12 advertised candidates
        // within each source page: an arbitrary first-five cut hides valid
        // releases in positions 6-12 even when no other page exists. Stop
        // once maxReleases is met; every hydration remains rate-limited and
        // only the existing two index pages may be requested.
        for (pageNumber in 1..2) {
            if (landingBudget?.takeIndex(laterPredicates) == false) return limited()
            // Initial Home/genre discovery may reuse a recent, source-verified
            // index page from another canonical view. Permissions and the
            // credential are validated above on every entry, while partial
            // granular cursors still always re-read for signature drift.
            val index = when (val read = readIndex(
                query, pageNumber, token, tokenDigest, forceFresh = false,
            )) {
                is IndexRead.Ready -> read.page
                is IndexRead.Failed -> return interrupted(read.reason)
            }
            val signature = 31 * index.masterIds.hashCode() +
                if (index.hasNext) 1 else 0
            var nextPosition = 0
            for ((position, masterId) in index.masterIds.withIndex()) {
                if (verified.size >= maxReleases) break
                if (landingBudget?.takePosition(laterPredicates) == false) {
                    checkpoint = DiscogsEditorialCursor(pageNumber, position, signature, true)
                    return limited()
                }
                nextPosition = position + 1
                // The earliest unresolved position stays retryable even if
                // later rows fill the sample. Replaying verified IDs is safe.
                fun markUnresolved() {
                    if (firstUnresolved == null) firstUnresolved =
                        DiscogsEditorialCursor(pageNumber, position, signature, true)
                }
                // A successfully checked Master is deduplicated across pages.
                // An unavailable/malformed transport response is NOT a check.
                if (masterId in knownMasterIds || !hydratedMasterIds.add(masterId)) continue
                val previouslyVerified = cachedCandidate(masterId, query, tokenDigest)
                if (previouslyVerified != null) {
                    verified += previouslyVerified
                    onVerified(previouslyVerified)
                    continue
                }
                val cached = cachedMaster(masterId, tokenDigest)
                val masterResult = if (cached != null) {
                    DiscogsLookupResult.FoundMaster(cached)
                } else try { editions.master(masterId) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { DiscogsLookupResult.Unavailable }
                val masterResultInterruption = when (masterResult) {
                    is DiscogsLookupResult.Throttled ->
                        DiscogsEditorialResult.Throttled(masterResult.retryAfterSeconds)
                    DiscogsLookupResult.Unauthorized -> DiscogsEditorialResult.Unauthorized
                    DiscogsLookupResult.Disabled -> DiscogsEditorialResult.Disabled
                    else -> null
                }
                if (masterResultInterruption != null) {
                    markUnresolved()
                    return interrupted(masterResultInterruption)
                }
                if (masterResult is DiscogsLookupResult.Unavailable ||
                    masterResult is DiscogsLookupResult.Malformed
                ) {
                    hydratedMasterIds.remove(masterId)
                    unresolvedMasterIds.add(masterId)
                    markUnresolved()
                    continue
                }
                // A definitive Master response (even Missing or a mismatched
                // source ID) settles this index candidate without guessing.
                unresolvedMasterIds.remove(masterId)
                val master = (masterResult as? DiscogsLookupResult.FoundMaster)?.record
                    ?: continue
                if (master.link.id != masterId ||
                    master.link.kind != DiscogsKind.MASTER) continue
                rememberMaster(master, tokenDigest)
                if (!discogsEditorialMasterMatches(master, query)) continue
                val releaseId = master.mainReleaseId ?: continue
                val releaseResult = try { editions.release(releaseId) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { DiscogsLookupResult.Unavailable }
                val releaseResultInterruption = when (releaseResult) {
                    is DiscogsLookupResult.Throttled ->
                        DiscogsEditorialResult.Throttled(releaseResult.retryAfterSeconds)
                    DiscogsLookupResult.Unauthorized -> DiscogsEditorialResult.Unauthorized
                    DiscogsLookupResult.Disabled -> DiscogsEditorialResult.Disabled
                    else -> null
                }
                if (releaseResultInterruption != null) {
                    markUnresolved()
                    return interrupted(releaseResultInterruption)
                }
                if (releaseResult is DiscogsLookupResult.Unavailable ||
                    releaseResult is DiscogsLookupResult.Malformed
                ) {
                    // A second index page can safely retry this source-owned
                    // Master and its main Release. Never cache a failed read.
                    hydratedMasterIds.remove(masterId)
                    unresolvedMasterIds.add(masterId)
                    markUnresolved()
                    continue
                }
                unresolvedMasterIds.remove(masterId)
                val release = (releaseResult as? DiscogsLookupResult.Found)?.record
                    ?: continue
                // Never admit an unverified edition or a source ID that changed.
                val candidate = verifiedCandidate(masterId, master, release, query)
                    ?: continue
                rememberVerifiedPair(masterId, master, release, tokenDigest)
                verified += candidate
                onVerified(candidate)
            }
            // Even a completely consumed page is signed and rechecked
            // before the continuation crosses its boundary.
            checkpoint = DiscogsEditorialCursor(pageNumber, nextPosition, signature, true)
            if (!index.hasNext || verified.size >= maxReleases) break
        }
        (firstUnresolved ?: checkpoint)?.let(onCheckpoint)
        return if (verified.isEmpty() && unresolvedMasterIds.isNotEmpty())
            DiscogsEditorialResult.Unavailable
        else DiscogsEditorialResult.Verified(
            verified.distinctBy { it.masterId },
            interruption = DiscogsEditorialResult.Unavailable.takeIf {
                unresolvedMasterIds.isNotEmpty()
            },
        )
    }
}
