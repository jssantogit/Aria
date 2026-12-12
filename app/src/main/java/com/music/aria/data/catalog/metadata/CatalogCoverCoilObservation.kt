package com.music.aria.data.catalog.metadata

import android.os.SystemClock
import coil3.EventListener
import coil3.network.HttpException
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.net.URI
import java.net.ConnectException
import java.net.EOFException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.io.IOException
import com.music.aria.ui.CatalogDecisionTrace

/**
 * Observe bitmap loading for trusted Cover Art Archive image requests, not
 * the metadata JSON request that merely announces an image URL.
 *
 * Avoid accepting a string containing the host in a query or a hostile URL.
 * Never store the image URL, recording ID, title or other identity in telemetry.
 */
internal fun shouldObserveCaaImageRequest(data: Any?): Boolean =
    isCoverArchiveImageHost(when (data) {
        is String -> data
        is URI -> data.toString()
        else -> null
    })

/**
 * A coarse, identity-free failure category. Never export exception messages,
 * request URLs, headers or server payloads: they may contain private data.
 */
internal fun catalogCoverFailureCategory(error: Throwable): String {
    val causes = generateSequence(error) { it.cause }.take(5).toList()
    val httpStatus = causes.firstNotNullOfOrNull { (it as? HttpException)?.response?.code }
    return when {
        httpStatus != null && httpStatus in 100..599 -> "http_$httpStatus"
        causes.any { it is UnknownHostException } -> "dns"
        causes.any { it is SocketTimeoutException } -> "socket_timeout"
        causes.any { it is ConnectException } -> "connect"
        causes.any { it is SSLException } -> "tls"
        causes.any { it is EOFException } -> "truncated_response"
        causes.any { it is IOException } -> "io"
        causes.any { it is SecurityException } -> "security"
        else -> "decode_or_other"
    }
}

/** Apple CDN covers count separately from CAA. Store badge images are excluded. */
internal fun shouldObserveAppleImageRequest(data: Any?): Boolean =
    safeAppleArtwork(when (data) {
        is String -> data
        is URI -> data.toString()
        else -> null
    }) != null

/**
 * Per-request Coil observer. A successful JSON metadata lookup cannot mark a
 * bitmap successful; only the Coil result callback can. Cancelled offscreen
 * requests are intentionally not classified as failures.
 *
 * This measures decoded image requests, not GPU presentation/pixel accuracy.
 */
internal class CatalogCoverCoilEventListenerFactory(
    private val telemetry: CatalogCoverTelemetry = CatalogCoverTelemetry.process,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val appleTelemetry: AppleArtworkProbeTelemetry = AppleArtworkProbeTelemetry.process,
) : EventListener.Factory {
    override fun create(request: ImageRequest): EventListener {
        val archive = shouldObserveCaaImageRequest(request.data)
        val apple = shouldObserveAppleImageRequest(request.data)
        if (!archive && !apple) return EventListener.NONE
        return object : EventListener() {
            private var startedAt: Long? = null
            private var imageRef: String? = null
            private var requestRef: String? = null

            private fun observe(
                reason: String, duration: Long? = null, source: String? = null,
                failureType: String? = null,
            ) {
                val ref = imageRef ?: return
                if (!CatalogDecisionTrace.enabled()) return
                val fields = linkedMapOf("catalogProvider" to if (archive) "caa" else "apple_cdn",
                    "operation" to "image_decode", "stage" to "coil", "reason" to reason, "imageRef" to ref)
                requestRef?.let { fields["imageRequestRef"] = it }
                duration?.let { fields["durationMs"] = it.toString() }
                source?.let { fields["dataSource"] = it }
                failureType?.let { fields["failureType"] = it }
                CatalogDecisionTrace.recordAggregate(fields)
            }

            override fun onStart(request: ImageRequest) {
                startedAt = elapsedMs()
                imageRef = if (CatalogDecisionTrace.enabled()) {
                    CatalogDecisionTrace.scopeRef(request.data.toString())
                } else null
                requestRef = imageRef?.let { CatalogDecisionTrace.nextImageRequestRef() }
                observe("started")
                if (archive) telemetry.recordImageStart()
            }

            override fun onCancel(request: ImageRequest) {
                if (startedAt != null) {
                    observe("cancelled", (elapsedMs() - requireNotNull(startedAt)).coerceAtLeast(0L))
                    startedAt = null
                    if (archive) telemetry.recordImageCancellation()
                    if (apple) appleTelemetry.recordCoilImageCancellation()
                }
            }

            override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                record(success = true, source = result.dataSource.name)
            }

            override fun onError(request: ImageRequest, result: ErrorResult) {
                record(success = false, failureType = catalogCoverFailureCategory(result.throwable))
            }

            private fun record(
                success: Boolean, source: String? = null, failureType: String? = null,
            ) {
                val start = startedAt ?: return
                startedAt = null
                val duration = (elapsedMs() - start).coerceAtLeast(0L)
                observe(if (success) "decoded" else "failed", duration, source, failureType)
                if (archive) telemetry.recordImageResult(
                    success = success, durationMs = duration, source = source,
                )
                if (apple) appleTelemetry.recordCoilImageResult(
                    success = success, durationMs = duration, source = source,
                )
            }
        }
    }
}
