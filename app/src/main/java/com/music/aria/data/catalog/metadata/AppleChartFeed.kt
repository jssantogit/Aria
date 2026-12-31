package com.music.aria.data.catalog.metadata

import com.music.aria.BuildConfig
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.RateLimitedProviderTransport
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI

internal enum class AppleChartProductKind(val feedSegment: String) {
    SONG("songs"), ALBUM("albums"),
}

internal data class AppleChartFeedRow(
    val position: Int,
    val id: Long,
    val title: String,
    val artist: String,
    val artworkUrl: String?,
    val officialUrl: String,
)

private val artworkHost = Regex("^is[0-9]+-ssl\\.mzstatic\\.com$")
private val positiveAppleNumber = Regex("^[1-9][0-9]{0,18}$")
private const val MAX_CHART_BODY = 750_000

private fun chartAppleArtwork(url: String?): String? {
    if (url.isNullOrBlank() || url.length > 700) return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    return url.takeIf {
        uri.scheme == "https" && artworkHost.matches(uri.host.orEmpty()) &&
            uri.userInfo == null && uri.port == -1 && uri.path.orEmpty().startsWith("/image/")
    }
}

/** Shared structural validation; product-specific URL proof remains with the caller. */
internal fun parseAppleChartFeedRows(
    body: String,
    kind: AppleChartProductKind,
    officialUrl: (String?, Long) -> String?,
): List<AppleChartFeedRow>? {
    if (body.isBlank() || body.length > MAX_CHART_BODY) return null
    val feed = runCatching {
        Json.parseToJsonElement(body).jsonObject["feed"]?.jsonObject
    }.getOrNull() ?: return null
    val results = feed["results"] as? JsonArray ?: return null
    if (results.isEmpty() || results.size > 100) return null
    val ids = mutableSetOf<Long>()
    val valid = buildList {
        for ((index, raw) in results.withIndex()) {
            val obj = raw as? JsonObject ?: continue
            fun str(key: String) = runCatching {
                obj[key]?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            val idText = str("id") ?: continue
            if (!positiveAppleNumber.matches(idText)) continue
            val id = idText.toLongOrNull() ?: continue
            if (str("kind") != kind.feedSegment) continue
            val title = str("name")?.trim()?.takeIf { it.isNotBlank() && it.length <= 220 }
                ?: continue
            val artist = str("artistName")?.trim()?.takeIf {
                it.isNotBlank() && it.length <= 220
            } ?: continue
            val url = officialUrl(str("url"), id) ?: continue
            if (!ids.add(id)) return null
            add(AppleChartFeedRow(index + 1, id, title, artist,
                chartAppleArtwork(str("artworkUrl100")), url))
        }
    }
    return valid.takeIf { it.isNotEmpty() }
}

internal fun newAppleChartHttpClient(): HttpClient = HttpClient(OkHttp) {
    install(HttpTimeout) {
        connectTimeoutMillis = 10_000L
        requestTimeoutMillis = 18_000L
        socketTimeoutMillis = 18_000L
    }
}

internal suspend fun readAppleChartFeed(
    client: HttpClient, country: String, kind: AppleChartProductKind,
): String {
    require(knownAppleChartTerritory(country) != null)
    val response = client.get(
        "https://rss.applemarketingtools.com/api/v2/$country/music/most-played/100/${kind.feedSegment}.json"
    ) {
        header(HttpHeaders.UserAgent,
            "BitChord/${BuildConfig.VERSION_NAME} (https://github.com/jssantogit/BitChord)")
    }
    if (response.status.value != 200) error("Apple chart feed unavailable")
    val length = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (length != null && length > MAX_CHART_BODY.toLong()) error("Apple chart feed too large")
    return response.bodyAsText().also { if (it.length > MAX_CHART_BODY) error("Chart feed too large") }
}

/** All typed storefront feeds pass through the same provider capability gate. */
internal suspend fun <T, R> readAuthorizedAppleChart(
    country: String,
    admission: RateLimitedProviderTransport,
    transport: suspend () -> String,
    parse: (String) -> T?,
    unsupported: R,
    unauthorized: R,
    unavailable: R,
    invalid: R,
    success: (T) -> R,
): R {
    if (knownAppleChartTerritory(country) == null) return unsupported
    if (!admission.permitted(ProviderCapability.CHART_MOST_PLAYED, BuiltInProviderKeys.ITUNES))
        return unauthorized
    return try {
        val raw = admission.execute(
            capability = ProviderCapability.CHART_MOST_PLAYED,
            provider = BuiltInProviderKeys.ITUNES,
            scheduleLimited = { block -> block() },
            networkCall = { transport() },
        )
        val chart = parse(raw)
        if (chart == null) invalid else success(chart)
    } catch (cancelled: CancellationException) { throw cancelled }
      catch (_: Exception) { unavailable }
}
