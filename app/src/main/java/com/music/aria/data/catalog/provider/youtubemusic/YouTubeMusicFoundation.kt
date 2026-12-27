package com.music.aria.data.catalog.provider.youtubemusic

import com.music.aria.data.providers.ProviderCapability
import java.security.MessageDigest
import java.util.Locale

/**
 * Distinguishes valid complete, truncated/partial and unavailable results.
 * An empty page is valid and distinct from an unavailable upstream response.
 */
internal enum class YouTubeMusicCompleteness {
    PAGE_LIMIT,
    UPSTREAM_INTERRUPTED,
    MISSING_TRACKLIST,
    FILTERED_VIDEO_ONLY,
}

internal sealed interface YouTubeMusicOutcome<out T> {
    data class Complete<T>(val value: T) : YouTubeMusicOutcome<T>
    data class Partial<T>(
        val value: T,
        val reason: YouTubeMusicCompleteness,
    ) : YouTubeMusicOutcome<T>
    data class Unavailable(val reason: String) : YouTubeMusicOutcome<Nothing>
}

internal class YouTubeMusicProtocolException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

internal enum class YouTubeMusicKind(val identityType: String) {
    ARTIST("artist"),
    ALBUM("album"),
    SONG("song"),
    PLAYLIST("playlist"),
    RADIO("radio"),
}

/**
 * Explicit release classification derived only from verified InnerTube
 * labels/headers. Never inferred solely by similarity.
 */
internal enum class YouTubeMusicReleaseType {
    ALBUM,
    EP,
    SINGLE,
    COMPILATION,
    LIVE,
    REMIX,
    REISSUE,
    UNKNOWN,
}

/**
 * Public catalog search filters. Video search is intentionally excluded to
 * keep music videos and non-audio content out of the Aria catalog experience.
 */
internal enum class YouTubeMusicSearchFilter(
    val params: String,
    val expectedKind: YouTubeMusicKind,
) {
    SONGS("EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D", YouTubeMusicKind.SONG),
    ALBUMS("EgWKAQIYAWoKEAkQBRAKEAMQBA%3D%3D", YouTubeMusicKind.ALBUM),
    ARTISTS("EgWKAQIgAWoKEAkQBRAKEAMQBA%3D%3D", YouTubeMusicKind.ARTIST),
    PLAYLISTS("EgWKAQIoAWoKEAkQBRAKEAMQBA%3D%3D", YouTubeMusicKind.PLAYLIST),
}

/**
 * Market and language configuration for InnerTube requests (defaults to Brazil).
 */
internal data class YouTubeMusicMarket(
    val country: String = "BR",
    val language: String = "pt-BR",
) {
    val normalizedCountry: String = country.trim().uppercase(Locale.ROOT)
    val storefront: String = normalizedCountry.lowercase(Locale.ROOT)
    val normalizedLanguage: String = language.trim()

    init {
        require(COUNTRY_REGEX.matches(normalizedCountry)) {
            "Invalid YouTube Music country code: $country"
        }
        require(LANGUAGE_REGEX.matches(normalizedLanguage)) {
            "Invalid YouTube Music language tag: $language"
        }
    }

    companion object {
        // The default instance validates against these fields during static initialization.
        private val COUNTRY_REGEX = Regex("[A-Z]{2}")
        private val LANGUAGE_REGEX = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}")
        val BRAZIL = YouTubeMusicMarket(country = "BR", language = "pt-BR")
    }
}

/**
 * Music video type values emitted by InnerTube. Only ATV (audio track video)
 * represents licensed audio-only tracks in YouTube Music. Official music
 * videos (OMV) and user-generated videos (UGC) are excluded from the catalog.
 */
internal object YouTubeMusicVideoFilter {
    private const val AUDIO_TRACK_VIDEO = "MUSIC_VIDEO_TYPE_ATV"
    private val EXCLUDED_VIDEO_TYPES = setOf(
        "MUSIC_VIDEO_TYPE_OMV",
        "MUSIC_VIDEO_TYPE_UGC",
        "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK",
    )

    fun isAllowedAudioTrack(musicVideoType: String?): Boolean {
        if (musicVideoType.isNullOrBlank()) return false
        return musicVideoType == AUDIO_TRACK_VIDEO
    }

    fun isExplicitlyVideo(musicVideoType: String?): Boolean {
        if (musicVideoType.isNullOrBlank()) return false
        return musicVideoType in EXCLUDED_VIDEO_TYPES
    }
}

/**
 * Validates and upgrades YouTube Music square artwork URLs without touching
 * video thumbnails (`i.ytimg.com` / non-square `hqdefault` assets).
 */
internal object YouTubeMusicArtwork {
    private val ALLOWED_HOSTS = setOf(
        "lh3.googleusercontent.com",
        "yt3.googleusercontent.com",
        "yt3.ggpht.com",
    )
    private val SIZE_PARAM = Regex("=w\\d+-h\\d+[^/]*$")
    private val SINGLE_SIZE_PARAM = Regex("=s\\d+[^/]*$")

    fun sanitizeAndResize(rawUrl: String?, targetSizePx: Int = 600): String? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("https://")) return null
        val afterScheme = trimmed.removePrefix("https://")
        val host = afterScheme.substringBefore('/').substringBefore('?').lowercase(Locale.ROOT)
        if (host !in ALLOWED_HOSTS) return null
        val size = targetSizePx.coerceIn(120, 1200)
        return when {
            SIZE_PARAM.containsMatchIn(trimmed) ->
                trimmed.replace(SIZE_PARAM, "=w$size-h$size-l90-rj")
            SINGLE_SIZE_PARAM.containsMatchIn(trimmed) ->
                trimmed.replace(SINGLE_SIZE_PARAM, "=s$size-c-k-c0x00ffffff-no-rj")
            else -> trimmed
        }
    }
}

internal data class YouTubeMusicScopedId(
    val market: String,
    val kind: YouTubeMusicKind,
    val nativeId: String,
) {
    override fun toString(): String = "youtube_music:$market:${kind.identityType}:$nativeId"

    companion object {
        private val SCOPED_REGEX = Regex("^youtube_music:([a-z]{2}):(artist|album|song|playlist|radio):([A-Za-z0-9_-]{2,128})$")

        fun parse(raw: String?): YouTubeMusicScopedId? {
            if (raw.isNullOrBlank()) return null
            val match = SCOPED_REGEX.matchEntire(raw.trim()) ?: return null
            val market = match.groupValues[1]
            val kind = YouTubeMusicKind.entries.firstOrNull { it.identityType == match.groupValues[2] }
                ?: return null
            val nativeId = match.groupValues[3]
            return YouTubeMusicScopedId(market, kind, nativeId)
        }
    }
}

/**
 * Deterministic cache key contract for public YouTube Music catalog requests.
 * Rejects any auth/cookie/token/secret/key fields so private data can never
 * enter the shared catalog cache.
 */
internal object YouTubeMusicCacheContract {
    private val FORBIDDEN_NAMES = listOf("auth", "token", "cookie", "session", "secret", "password", "sapisid")

    fun maxAgeMs(
        capability: ProviderCapability,
        path: String,
        browseId: String? = null,
    ): Long? {
        if (!YouTubeMusicOperationRegistry.allows(capability, path, browseId)) return null
        val minute = 60_000L
        return when (capability) {
            ProviderCapability.CATALOG_SEARCH ->
                if (path == YouTubeMusicOperationRegistry.SEARCH_SUGGESTIONS_PATH) 2 * minute else 5 * minute
            ProviderCapability.CHART_MOST_PLAYED -> 15 * minute
            ProviderCapability.EDITORIAL_DISCOGRAPHY -> when {
                browseId == YouTubeMusicBrowseIds.HOME -> 15 * minute
                browseId == YouTubeMusicBrowseIds.NEW_RELEASES -> 15 * minute
                browseId == YouTubeMusicBrowseIds.MOODS_AND_GENRES -> 60 * minute
                browseId != null && browseId.startsWith("UC") -> 30 * minute
                else -> 60 * minute
            }
            else -> null
        }
    }

    fun key(
        capability: ProviderCapability,
        market: YouTubeMusicMarket,
        path: String,
        parameters: Map<String, String>,
        browseId: String? = null,
    ): String? {
        if (maxAgeMs(capability, path, browseId) == null || parameters.size > 20) return null
        if (parameters.any { (name, value) ->
                val normalized = name.lowercase(Locale.ROOT)
                FORBIDDEN_NAMES.any(normalized::contains) ||
                    name.length !in 1..100 || value.length > 4096 ||
                    name.any(Char::isISOControl) || value.any(Char::isISOControl)
            }
        ) return null
        val record = buildString {
            append("youtube_music:v1\n")
            append(capability.name).append('\n')
            append(market.storefront).append('\n')
            append(market.normalizedLanguage).append('\n')
            append(path).append('\n')
            if (browseId != null) append("browseId:").append(browseId).append('\n')
            for ((name, value) in parameters.toSortedMap()) {
                append(name.length).append(':').append(name)
                append(value.length).append(':').append(value).append('\n')
            }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(record.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
