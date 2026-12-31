package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.RateLimitedProviderTransport
import io.ktor.client.HttpClient
import java.net.URI

/**
 * Only public Apple Marketing Tools "most-played" territory feeds.
 *
 * - Chart positions belong to the Apple storefront, not a universal ranking.
 * - Chart entries are Apple song products, NOT canonical Recording MBIDs.
 * - The feed proves neither a playable MediaAsset nor an album association.
 * - fetchedAt is our observation time, never an Apple-reported chart period.
 */
internal data class AppleChartTerritory(val code: String, val displayName: String)

internal val appleChartTerritories = listOf(
    AppleChartTerritory("br", "Brasil"),
    AppleChartTerritory("us", "Estados Unidos"),
    AppleChartTerritory("jp", "Japão"),
    AppleChartTerritory("kr", "Coreia do Sul"),
    AppleChartTerritory("gb", "Reino Unido"),
    AppleChartTerritory("fr", "França"),
    AppleChartTerritory("de", "Alemanha"),
    AppleChartTerritory("mx", "México"),
    AppleChartTerritory("ca", "Canadá"),
    AppleChartTerritory("au", "Austrália"),
)

internal fun knownAppleChartTerritory(code: String?) =
    appleChartTerritories.firstOrNull { it.code == code }

internal fun appleChartBrowseId(country: String): String =
    "catalog:CHART:itunes:$country"

internal fun parseAppleChartBrowseId(id: String?): AppleChartTerritory? {
    if (id == null || !id.startsWith("catalog:CHART:itunes:")) return null
    return knownAppleChartTerritory(id.removePrefix("catalog:CHART:itunes:"))
}

internal data class AppleChartSong(
    val position: Int,
    val songId: Long,
    val country: String,
    val title: String,
    val artistName: String,
    val artworkUrl: String?,
    val officialUrl: String,
    val nativeBrowseId: String? = null,
    val hasAudioPreview: Boolean = false,
    val durationMs: Long? = null,
    val isrc: String? = null,
    val albumTitle: String? = null,
    val trackNumber: Int? = null,
) {
    val songBrowseId: String get() = nativeBrowseId ?: "itunes:$country:track:$songId"
}

internal data class AppleCountryChart(
    val territory: AppleChartTerritory,
    val songs: List<AppleChartSong>,
    val fetchedAtMs: Long,
    val sourceRowCount: Int? = null,
)

internal sealed interface AppleCountryChartRead {
    data class Success(val chart: AppleCountryChart): AppleCountryChartRead
    data class Failure(val reason: Reason): AppleCountryChartRead
    enum class Reason { UNSUPPORTED_TERRITORY, NOT_AUTHORIZED, UNAVAILABLE, INVALID_RESPONSE }
}

private val chartSongHost = Regex("^(music\\.apple\\.com)$")

private fun chartAppleSongUrl(url: String?, storefront: String, songId: Long): String? {
    if (url.isNullOrBlank() || url.length > 512) return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (uri.scheme != "https" || !chartSongHost.matches(uri.host.orEmpty()) ||
        uri.userInfo != null || uri.port != -1 ||
        !uri.path.orEmpty().startsWith("/$storefront/album/")
    ) return null
    val candidates = uri.rawQuery.orEmpty().split('&').filter { it.startsWith("i=") }
    if (candidates.size != 1 || candidates[0].substringAfter('=') != songId.toString()) return null
    return url
}

/**
 * Malformed, duplicate and cross-storefront entries are not silently treated
 * as valid Apple chart products. A response with no valid rows is unavailable.
 * Preserve original positions, including gaps left by rejected records.
 */
internal fun parseAppleCountryChart(
    body: String,
    country: String,
    fetchedAtMs: Long,
): AppleCountryChart? {
    val territory = knownAppleChartTerritory(country) ?: return null
    if (fetchedAtMs <= 0) return null
    val rows = parseAppleChartFeedRows(body, AppleChartProductKind.SONG) { url, id ->
        chartAppleSongUrl(url, country, id)
    } ?: return null
    return AppleCountryChart(territory, rows.map { row ->
        AppleChartSong(
            position = row.position,
            songId = row.id,
            country = country,
            title = row.title,
            artistName = row.artist,
            artworkUrl = row.artworkUrl,
            officialUrl = row.officialUrl,
        )
    }, fetchedAtMs)
}

internal fun interface AppleCountryChartTransport {
    suspend fun get(country: String): String
}

internal class HttpAppleCountryChartTransport(
    private val client: HttpClient = newAppleChartHttpClient(),
): AppleCountryChartTransport {
    override suspend fun get(country: String): String =
        readAppleChartFeed(client, country, AppleChartProductKind.SONG)
}

/** All chart network calls obey the independent CHART_MOST_PLAYED authorization. */
internal class AppleCountryChartRepository(
    private val transport: AppleCountryChartTransport = HttpAppleCountryChartTransport(),
    private val admission: RateLimitedProviderTransport = RateLimitedProviderTransport(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun read(country: String): AppleCountryChartRead =
        readAuthorizedAppleChart<AppleCountryChart, AppleCountryChartRead>(
            country = country,
            admission = admission,
            transport = { transport.get(country) },
            parse = { parseAppleCountryChart(it, country, clock()) },
            unsupported = AppleCountryChartRead.Failure(AppleCountryChartRead.Reason.UNSUPPORTED_TERRITORY),
            unauthorized = AppleCountryChartRead.Failure(AppleCountryChartRead.Reason.NOT_AUTHORIZED),
            unavailable = AppleCountryChartRead.Failure(AppleCountryChartRead.Reason.UNAVAILABLE),
            invalid = AppleCountryChartRead.Failure(AppleCountryChartRead.Reason.INVALID_RESPONSE),
            success = { AppleCountryChartRead.Success(it) },
        )
}
