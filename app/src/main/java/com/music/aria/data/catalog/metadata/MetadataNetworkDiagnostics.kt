package com.music.aria.data.catalog.metadata

import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.diagnostics.Diagnostics
import kotlinx.coroutines.CancellationException
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.HttpRequestTimeoutException
import java.io.IOException
import java.net.UnknownHostException
import java.net.ConnectException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import com.music.aria.ui.CatalogDecisionTrace

/**
 * Only bounded, low-cardinality metadata is emitted. Never record an MBID,
 * typed query, URL, account, token, response body, or stack trace here.
 * A real-device diagnostic capture can measure API response latency without
 * collecting the listener's catalog or playback history.
 */
internal fun metadataEndpointLabel(path: String): String =
    when (path.substringBefore('/').substringBefore('?')) {
        "artist" -> "artist"
        "release" -> "release"
        "release-group" -> "release_group"
        "recording" -> "recording"
        "work" -> "work"
        else -> "other"
    }

internal fun metadataHttpOutcome(status: Int?): String = when (status) {
    null -> "network_error"
    in 200..203, in 205..299 -> "ok"
    204 -> "empty"
    404 -> "not_found"
    429 -> "rate_limited"
    in 400..499 -> "request_error"
    in 500..599 -> "server_error"
    else -> "unexpected"
}

/** Only finite categories: never exception messages, URLs or stack traces. */
internal fun metadataTransportFailure(error: Exception): String = when (error) {
    is HttpRequestTimeoutException, is SocketTimeoutException -> "timeout"
    is UnknownHostException -> "dns_failure"
    is ConnectException -> "connect_failure"
    is SSLException -> "tls_failure"
    is MusicBrainzBoundedResponseException -> "bounded_response_rejected"
    is IOException -> "io_failure"
    else -> "internal_failure"
}

/** Retain only the numeric code, never a server body, URL, query or account. */
internal fun metadataHttpStatusLabel(status: Int?): String =
    status?.takeIf { it in 100..599 }?.toString() ?: "unknown"

/**
 * Instrument only real Ktor HTTP transports, not cache hits or parsers. The
 * result and cancellation contracts are unaffected when diagnostics is off.
 */
internal suspend fun <T> measureMetadataHttp(
    provider: String,
    endpoint: String,
    status: (T) -> Int?,
    call: suspend () -> T,
): T {
    val started = System.nanoTime()
    var outcome = "network_error"
    var httpStatus: Int? = null
    var failureKind: String? = null
    try {
        val result = call()
        httpStatus = status(result)
        outcome = metadataHttpOutcome(httpStatus)
        return result
    } catch (cancelled: CancellationException) {
        outcome = "cancelled"
        throw cancelled
    } catch (response: ResponseException) {
        // expectSuccess=true throws before the success lambda sees the response.
        // A rejected HTTP response is not a network failure.
        httpStatus = response.response.status.value
        outcome = metadataHttpOutcome(httpStatus)
        failureKind = "http_response"
        throw response
    } catch (error: Exception) {
        failureKind = metadataTransportFailure(error)
        outcome = "network_error"
        if (failureKind == "internal_failure" || failureKind == "bounded_response_rejected") outcome = failureKind
        throw error
    } finally {
        val elapsed = (System.nanoTime() - started).coerceAtLeast(0L)
        runCatching {
            Diagnostics.event(
                category = DiagnosticCategory.APP,
                name = "metadata_http",
                metadata = mapOf(
                    "provider" to provider,
                    "endpoint" to endpoint,
                    "outcome" to outcome,
                    "httpStatus" to metadataHttpStatusLabel(httpStatus),
                ) + (failureKind?.let { mapOf("failureKind" to it) } ?: emptyMap()) + CatalogDecisionTrace.currentFields(),
                durationNanos = elapsed,
            )
        }
    }
}
