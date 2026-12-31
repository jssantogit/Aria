package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.RateLimitedProviderTransport
import io.ktor.client.HttpClient
import java.net.URI

/**
 * Only public Apple Marketing Tools "most-played" territory feeds.
 *
 * - Chart positions belong to the Apple storefront, not a universal ranking.
 * - Chart entries are Apple album products, NOT canonical Recording MBIDs.
 * - The feed proves neither a playable MediaAsset nor an album association.
 * - fetchedAt is our observation time, never an Apple-reported chart period.
 */
internal fun appleAlbumChartBrowseId(country: String): String =
    "catalog:ALBUM_CHART:itunes:$country"

internal fun parseAppleAlbumChartBrowseId(id: String?): AppleChartTerritory? {
    if (id == null || !id.startsWith("catalog:ALBUM_CHART:itunes:")) return null
    return knownAppleChartTerritory(id.removePrefix("catalog:ALBUM_CHART:itunes:"))
}

internal data class AppleChartAlbum(
    val position: Int,
    val albumId: Long,
    val country: String,
    val title: String,
    val artistName: String,
    val artworkUrl: String?,
    val officialUrl: String,
    val nativeBrowseId: String? = null,
) {
    val albumBrowseId: String get() = nativeBrowseId ?: "itunes:$country:album:$albumId"
}

internal data class AppleCountryAlbumChart(
    val territory: AppleChartTerritory,
    val albums: List<AppleChartAlbum>,
    val fetchedAtMs: Long,
    val sourceRowCount: Int? = null,
)

internal sealed interface AppleCountryAlbumChartRead {
    data class Success(val chart: AppleCountryAlbumChart): AppleCountryAlbumChartRead
    data class Failure(val reason: Reason): AppleCountryAlbumChartRead
    enum class Reason { UNSUPPORTED_TERRITORY, NOT_AUTHORIZED, UNAVAILABLE, INVALID_RESPONSE }
}

private val chartAlbumHost = Regex("^(music\\.apple\\.com)$")

private fun chartAppleAlbumUrl(url: String?, storefront: String, albumId: Long): String? {
    if (url.isNullOrBlank() || url.length > 512) return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (uri.scheme != "https" || !chartAlbumHost.matches(uri.host.orEmpty()) ||
        uri.userInfo != null || uri.port != -1 || uri.fragment != null ||
        !uri.path.orEmpty().startsWith("/$storefront/album/") ||
        uri.path.orEmpty().substringAfterLast('/') != albumId.toString()
    ) return null
    return url
}

/**
 * Malformed, duplicate and cross-storefront entries are not silently treated
 * as valid Apple chart products. A response with no valid rows is unavailable.
 * Preserve original positions, including gaps left by rejected records.
 */
internal fun parseAppleCountryAlbumChart(
    body: String,
    country: String,
    fetchedAtMs: Long,
): AppleCountryAlbumChart? {
    val territory = knownAppleChartTerritory(country) ?: return null
    if (fetchedAtMs <= 0) return null
    val rows = parseAppleChartFeedRows(body, AppleChartProductKind.ALBUM) { url, id ->
        chartAppleAlbumUrl(url, country, id)
    } ?: return null
    return AppleCountryAlbumChart(territory, rows.map { row ->
        AppleChartAlbum(
            position = row.position,
            albumId = row.id,
            country = country,
            title = row.title,
            artistName = row.artist,
            artworkUrl = row.artworkUrl,
            officialUrl = row.officialUrl,
        )
    }, fetchedAtMs)
}

internal fun interface AppleCountryAlbumChartTransport {
    suspend fun get(country: String): String
}

internal class HttpAppleCountryAlbumChartTransport(
    private val client: HttpClient = newAppleChartHttpClient(),
): AppleCountryAlbumChartTransport {
    override suspend fun get(country: String): String =
        readAppleChartFeed(client, country, AppleChartProductKind.ALBUM)
}

/** All chart network calls obey the independent CHART_MOST_PLAYED authorization. */
internal class AppleCountryAlbumChartRepository(
    private val transport: AppleCountryAlbumChartTransport = HttpAppleCountryAlbumChartTransport(),
    private val admission: RateLimitedProviderTransport = RateLimitedProviderTransport(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun read(country: String): AppleCountryAlbumChartRead =
        readAuthorizedAppleChart<AppleCountryAlbumChart, AppleCountryAlbumChartRead>(
            country = country,
            admission = admission,
            transport = { transport.get(country) },
            parse = { parseAppleCountryAlbumChart(it, country, clock()) },
            unsupported = AppleCountryAlbumChartRead.Failure(AppleCountryAlbumChartRead.Reason.UNSUPPORTED_TERRITORY),
            unauthorized = AppleCountryAlbumChartRead.Failure(AppleCountryAlbumChartRead.Reason.NOT_AUTHORIZED),
            unavailable = AppleCountryAlbumChartRead.Failure(AppleCountryAlbumChartRead.Reason.UNAVAILABLE),
            invalid = AppleCountryAlbumChartRead.Failure(AppleCountryAlbumChartRead.Reason.INVALID_RESPONSE),
            success = { AppleCountryAlbumChartRead.Success(it) },
        )
}
