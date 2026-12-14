package com.music.aria.data.catalog.metadata

import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.canvas.exactAppleArtistPageUrl
import com.music.aria.data.providers.ProviderPolicyGate

/** MB's artist↔Apple Music URL relationship, not a name/UPC/ISRC guess. */
internal fun interface MusicBrainzArtistUrlLookup {
    suspend fun lookup(url: String): String
}

/**
 * A precise Apple artist URL is already present in the public iTunes Search row.
 * URL lookup checks MusicBrainz's explicit "apple music" artist relationship.
 * Missing/ambiguous links are not verified artist identities.
 */
internal class MusicBrainzAppleArtistUrlResolver(
    private val source: MusicBrainzArtistUrlLookup = MusicBrainzArtistUrlLookup { url ->
        MusicBrainzClient().get(
            "url", mapOf("fmt" to "json", "inc" to "artist-rels", "resource" to url),
        )
    },
) {
    suspend fun resolve(artistId: Long, storefront: String, appleArtistUrl: String?): String? {
        if (artistId <= 0L || appleArtistUrl == null ||
            !AppleArtistUrlIdentity.sameArtist(appleArtistUrl, artistId, storefront)
        ) return null
        // Store links often include Apple tracking parameters (?uo=4).
        // MusicBrainz relations may reference the same official artist path
        // without them. Probe both exact official URL forms, never by name.
        val candidates = AppleArtistUrlIdentity.lookupForms(appleArtistUrl)
        val linkedArtists = mutableSetOf<String>()
        candidates.forEach { candidate ->
            val response = try {
                source.lookup(candidate)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (response != null) {
                linkedArtists += AppleArtistUrlIdentity.linkedMusicBrainzArtists(
                    response, artistId, storefront,
                )
                if (linkedArtists.size > 1) return null
            }
        }
        return linkedArtists.singleOrNull()
    }
}

private object AppleArtistUrlIdentity {
    private const val APPLE_MUSIC_RELATION = "64785d6c-2eeb-4f86-9418-b6c2d6c53c13"
    private val mbid = Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
    private val storefrontPattern = Regex("^[a-z]{2}$")
    private val json = Json { ignoreUnknownKeys = true }

    fun sameArtist(url: String, artistId: Long, storefront: String): Boolean {
        if (!storefrontPattern.matches(storefront) || artistId <= 0L ||
            url.length > 600 || url.any(Char::isISOControl)
        ) return false
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return false
        }
        if (uri.scheme != "https" || uri.host !in setOf("music.apple.com", "itunes.apple.com") ||
            uri.port != -1 || uri.rawUserInfo != null || uri.fragment != null
        ) return false
        val segments = uri.path?.split('/')?.filter(String::isNotBlank).orEmpty()
        val prefix = if (segments.firstOrNull() == storefront) 1 else 0
        if (prefix == 0 && segments.firstOrNull() != "artist") return false
        if (segments.getOrNull(prefix) != "artist" || segments.size !in
            (prefix + 2)..(prefix + 3)
        ) return false
        val numeric = segments.last().removePrefix("id")
        return numeric.isNotBlank() && numeric.all(Char::isDigit) &&
            numeric.toLongOrNull() == artistId
    }

    fun lookupForms(url: String): List<String> {
        val uri = URI(url)
        val withoutTracking = "https://${uri.host}${uri.rawPath}"
        return listOf(withoutTracking, url).distinct()
    }

    fun linkedMusicBrainzArtists(
        response: String, artistId: Long, storefront: String,
    ): Set<String> =
        try {
            val root = json.parseToJsonElement(response) as? JsonObject
                ?: return emptySet()
            val resource = (root["resource"] as? JsonPrimitive)?.contentOrNull
                ?: return emptySet()
            if (!sameArtist(resource, artistId, storefront)) return emptySet()
            val urlMbid = (root["id"] as? JsonPrimitive)?.contentOrNull
                ?.lowercase(Locale.ROOT) ?: return emptySet()
            if (!mbid.matches(urlMbid)) return emptySet()
            val relations = root["relations"] as? JsonArray ?: return emptySet()
            val artists = relations.mapNotNull { relation ->
                val row = relation as? JsonObject ?: return@mapNotNull null
                if ((row["target-type"] as? JsonPrimitive)?.contentOrNull != "artist" ||
                    (row["type-id"] as? JsonPrimitive)?.contentOrNull != APPLE_MUSIC_RELATION
                ) return@mapNotNull null
                val id = ((row["artist"] as? JsonObject)?.get("id") as? JsonPrimitive)
                    ?.contentOrNull?.lowercase(Locale.ROOT)
                id?.takeIf(mbid::matches)
            }.distinct()
            artists.toSet()
        } catch (_: Exception) {
            emptySet()
        }
}

/**
 * Only the already-open Apple artist's verified external URL can authorize an
 * MBID for artist-scoped MusicBrainz and cached Discogs title discovery.
 * Without proof, fall back to ordinary MB title *suggestions*, not Discogs.
 * The pager invokes this source lazily after the Apple query reaches its cap.
 */
internal class VerifiedAppleArtistTitleHintSource(
    private val artistId: Long,
    private val storefront: String,
    private val appleArtistUrl: String?,
    private val resolver: MusicBrainzAppleArtistUrlResolver =
        MusicBrainzAppleArtistUrlResolver(),
    private val delegate: AppleArtistTitleHintSource =
        MusicBrainzDiscogsAppleTitleHintSource(),
) : AppleArtistTitleHintSource {
    override suspend fun suggest(
        artistName: String, verifiedMbArtistId: String?,
    ): List<String> {
        val linked = resolver.resolve(artistId, storefront, appleArtistUrl)
        val verified = linked?.takeIf { verifiedMbArtistId == null || it == verifiedMbArtistId }
        return delegate.suggest(artistName, verified)
    }
}


internal data class VerifiedMusicBrainzAppleArtist(val browseId: String, val pageUrl: String)

internal fun interface MusicBrainzArtistRelationsLookup {
    suspend fun lookup(mbid: String): String
}

/** The reverse direction of the existing exact Apple→MB relation. Never
 * search by artist name, infer from album credits or accept a foreign MBID. */
internal enum class MusicBrainzArtistPortraitReason {
    VERIFIED,
    NO_EXACT_RELATION,
    AMBIGUOUS_RELATIONS,
    UNAVAILABLE,
    MALFORMED_RESPONSE,
    NOT_AUTHORIZED,
    INVALID_IDENTITY,
}

internal data class MusicBrainzArtistPortraitResolution(
    val reason: MusicBrainzArtistPortraitReason,
    val link: VerifiedMusicBrainzAppleArtist? = null,
    val fromCache: Boolean = false,
)

internal class MusicBrainzArtistApplePortraitResolver(
    private val source: MusicBrainzArtistRelationsLookup = MusicBrainzArtistRelationsLookup { mbid ->
        MusicBrainzClient().get("artist/$mbid", mapOf("fmt" to "json", "inc" to "url-rels"),
            capability = ProviderCapability.IDENTITY)
    },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class Cached(
        val gate: ProviderPolicyGate, val revision: Long, val at: Long,
        val evidence: MusicBrainzArtistPortraitEvidence,
    )
    private val cache = LinkedHashMap<String, Cached>(128, 0.75f, true)

    suspend fun resolve(
        mbid: String, gate: ProviderPolicyGate, revision: Long,
        authorized: () -> Boolean,
    ): VerifiedMusicBrainzAppleArtist? =
        resolveDetailed(mbid, gate, revision, authorized).link

    /** Distinguishes a valid no-link result from malformed, failed and revoked reads.
     * Valid negative evidence is cached; transport and malformed failures are not. */
    suspend fun resolveDetailed(
        mbid: String, gate: ProviderPolicyGate, revision: Long,
        authorized: () -> Boolean,
    ): MusicBrainzArtistPortraitResolution {
        val id = mbid.lowercase(Locale.ROOT)
        if (!portraitMbidPattern.matches(id))
            return MusicBrainzArtistPortraitResolution(MusicBrainzArtistPortraitReason.INVALID_IDENTITY)
        if (!authorized())
            return MusicBrainzArtistPortraitResolution(MusicBrainzArtistPortraitReason.NOT_AUTHORIZED)
        val cached = synchronized(cache) { cache[id] }?.takeIf {
            it.gate === gate && it.revision == revision &&
                clock() - it.at in 0L until 6L * 60 * 60 * 1000
        }
        if (cached != null) {
            if (!authorized())
                return MusicBrainzArtistPortraitResolution(MusicBrainzArtistPortraitReason.NOT_AUTHORIZED)
            return MusicBrainzArtistPortraitResolution(
                cached.evidence.reason, cached.evidence.link, fromCache = true,
            )
        }
        val response = try { source.lookup(id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                return MusicBrainzArtistPortraitResolution(
                    if (authorized()) MusicBrainzArtistPortraitReason.UNAVAILABLE
                    else MusicBrainzArtistPortraitReason.NOT_AUTHORIZED,
                )
            }
        if (!authorized())
            return MusicBrainzArtistPortraitResolution(MusicBrainzArtistPortraitReason.NOT_AUTHORIZED)
        val evidence = parseMusicBrainzArtistApplePortrait(id, response)
            ?: return MusicBrainzArtistPortraitResolution(MusicBrainzArtistPortraitReason.MALFORMED_RESPONSE)
        if (!authorized())
            return MusicBrainzArtistPortraitResolution(MusicBrainzArtistPortraitReason.NOT_AUTHORIZED)
        synchronized(cache) {
            cache[id] = Cached(gate, revision, clock(), evidence)
            while (cache.size > 128) cache.remove(cache.keys.first())
        }
        return MusicBrainzArtistPortraitResolution(evidence.reason, evidence.link)
    }
}

private val portraitMbidPattern = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
internal data class MusicBrainzArtistPortraitEvidence(
    val link: VerifiedMusicBrainzAppleArtist?,
    val reason: MusicBrainzArtistPortraitReason,
)

/** Null means malformed/unverified response; a null link inside a valid
 * response is a settled no-link or conflicting-link result. */
internal fun parseMusicBrainzArtistApplePortrait(mbid: String, response: String): MusicBrainzArtistPortraitEvidence? {
    if (!portraitMbidPattern.matches(mbid) || response.length > 2_000_000) return null
    val root = try { Json.parseToJsonElement(response) as? JsonObject } catch (_: Exception) { null } ?: return null
    if ((root["id"] as? JsonPrimitive)?.contentOrNull?.lowercase(Locale.ROOT) != mbid) return null
    val relations = root["relations"] as? JsonArray ?: return null
    val links = relations.mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        if ((row["target-type"] as? JsonPrimitive)?.contentOrNull != "url" ||
            (row["type-id"] as? JsonPrimitive)?.contentOrNull != "64785d6c-2eeb-4f86-9418-b6c2d6c53c13" ||
            (row["ended"] as? JsonPrimitive)?.contentOrNull == "true") return@mapNotNull null
        val url = ((row["url"] as? JsonObject)?.get("resource") as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        if (url.length > 600 || url.any(Char::isISOControl)) return@mapNotNull null
        val uri = try { URI(url) } catch (_: Exception) { return@mapNotNull null }
        val parts = uri.path?.split('/')?.filter(String::isNotBlank).orEmpty()
        val market = parts.firstOrNull()?.takeIf { it.matches(Regex("[a-z]{2}")) } ?: return@mapNotNull null
        val id = parts.lastOrNull()?.removePrefix("id")?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        if (!AppleArtistUrlIdentity.sameArtist(url, id, market)) return@mapNotNull null
        val route = "itunes:$market:artist:$id"
        val page = exactAppleArtistPageUrl(route, "https://music.apple.com/$market/artist/$id") ?: return@mapNotNull null
        VerifiedMusicBrainzAppleArtist(route, page)
    }.distinct()
    val distinctIds = links.map { it.browseId.substringAfterLast(':') }.distinct()
    return when (distinctIds.size) {
        0 -> MusicBrainzArtistPortraitEvidence(
            null, MusicBrainzArtistPortraitReason.NO_EXACT_RELATION,
        )
        1 -> MusicBrainzArtistPortraitEvidence(
            links.minByOrNull { it.browseId }, MusicBrainzArtistPortraitReason.VERIFIED,
        )
        else -> MusicBrainzArtistPortraitEvidence(
            null, MusicBrainzArtistPortraitReason.AMBIGUOUS_RELATIONS,
        )
    }
}
