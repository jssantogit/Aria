package com.music.aria

import com.music.aria.data.catalog.metadata.CatalogCoverTelemetry
import com.music.aria.data.catalog.metadata.catalogCoverFailureCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogCoverTelemetryTest {
    @Test fun boundedPrivacySafeLatencySummaryCountsCacheMissAndUnavailable() {
        val meter = CatalogCoverTelemetry(maxSamples = 4)
        meter.recordCacheHit()
        meter.recordCacheHit()
        meter.recordNegativeCacheHit()
        meter.recordJoinedRequest()
        meter.recordNetwork(200, 100)
        meter.recordNetwork(404, 200)
        meter.recordNetwork(503, 300)
        meter.recordNetwork(-1, 400)
        meter.recordNetwork(200, 500)
        val stats = meter.snapshot()
        assertEquals(2, stats.positiveCacheHits)
        assertEquals(1, stats.negativeCacheHits)
        assertEquals(1, stats.coalescedRequests)
        assertEquals(5, stats.networkRequests)
        assertEquals(2, stats.successfulNetworkRequests)
        assertEquals(1, stats.networkNotFound)
        assertEquals(2, stats.transientFailures)
        assertEquals(300L, stats.p50NetworkMs)
        assertEquals(500L, stats.p95NetworkMs)
        assertEquals(4, stats.latencySampleCount)
    }

    @Test fun imageLoadLatencyIsReportedIndependentlyFromCaaMetadataRtt() {
        val meter = CatalogCoverTelemetry()
        meter.recordImageResult(true, 410L)
        meter.recordImageResult(false, 1600L)
        meter.recordImageResult(true, 950L)
        val snapshot = meter.snapshot()
        assertEquals(2, snapshot.imageRenderSuccesses)
        assertEquals(1, snapshot.imageRenderFailures)
        assertEquals(950L, snapshot.p50ImageLoadMs)
        assertEquals(1600L, snapshot.p95ImageLoadMs)
        assertEquals(0, snapshot.networkRequests)
        meter.reset()
        assertEquals(0, meter.snapshot().imageRenderSuccesses)
        assertNull(meter.snapshot().p95ImageLoadMs)
    }

    @Test fun emptyTelemetryHasNoFakeP95AndDoesNotRecordIdentity() {
        val meter = CatalogCoverTelemetry()
        val stats = meter.snapshot()
        assertEquals(0, stats.networkRequests)
        assertNull(stats.p50NetworkMs)
        assertNull(stats.p95NetworkMs)
    }

    @Test fun coilSourceCountersStayAnonymousAndResetBetweenCaptures() {
        val meter = CatalogCoverTelemetry()
        meter.recordImageResult(true, 2L, "MEMORY_CACHE")
        meter.recordImageResult(true, 8L, "MEMORY")
        meter.recordImageResult(true, 50L, "DISK")
        meter.recordImageResult(true, 3000L, "NETWORK")
        meter.recordImageResult(true, 10L, "OTHER")
        meter.recordImageResult(false, 100L, null)
        val stats = meter.snapshot()
        assertEquals(2, stats.coilMemoryHits)
        assertEquals(1, stats.coilDiskHits)
        assertEquals(1, stats.coilNetworkFetches)
        assertEquals(1, stats.coilOtherSources)
        assertEquals(5, stats.imageRenderSuccesses)
        assertEquals(1, stats.imageRenderFailures)
        meter.reset()
        assertEquals(0, meter.snapshot().coilDiskHits)
        assertEquals(0, meter.snapshot().coilNetworkFetches)
    }

    @Test fun coilCoverObserverRecognizesAllValidArchiveCdnSubdomainsButNoThirdParty() {
        assertEquals(true, com.music.aria.data.catalog.metadata.isCoverArchiveImageHost(
            "https://ia800123.us.archive.org/33/items/valid/front.jpg"))
        assertEquals(true, com.music.aria.data.catalog.metadata.isCoverArchiveImageHost(
            "https://coverartarchive.org/release/some-id/front-500"))
        assertEquals(false, com.music.aria.data.catalog.metadata.isCoverArchiveImageHost(
            "https://coverartarchive.org.example.net/unsafe"))
        assertEquals(false, com.music.aria.data.catalog.metadata.isCoverArchiveImageHost(
            "http://archive.org/unsafe"))
    }


    @Test fun coilImageObserverSelectsExactCaaHostAndExcludesOtherArtwork() {
        val eligible = com.music.aria.data.catalog.metadata.shouldObserveCaaImageRequest(
            "https://coverartarchive.org/release/aaaa/front-250.jpg",
        )
        assertEquals(true, eligible)
        assertEquals(true, com.music.aria.data.catalog.metadata.shouldObserveCaaImageRequest(
            "https://ia800123.us.archive.org/12/items/album/front.jpg",
        ))
        assertEquals(false, com.music.aria.data.catalog.metadata.shouldObserveCaaImageRequest(
            "https://example.org/album/cover.jpg",
        ))
        assertEquals(false, com.music.aria.data.catalog.metadata.shouldObserveCaaImageRequest(
            "https://coverartarchive.org.evil.example/release/image.jpg",
        ))
        assertEquals(false, com.music.aria.data.catalog.metadata.shouldObserveCaaImageRequest(
            Any(),
        ))
        assertEquals(false, com.music.aria.data.catalog.metadata.shouldObserveCaaImageRequest(
            null,
        ))
    }

    @Test fun cacheFirstBatchAndOwnerCancellationRetriesAreMeasuredWithoutIds() {
        val telemetry = CatalogCoverTelemetry()
        telemetry.recordVerifiedGroupCachedBatch(12)
        telemetry.recordVerifiedGroupCachedBatch(0)
        telemetry.recordRecoveredCoalescedOwnerCancellation()
        val stats = telemetry.snapshot()
        assertEquals(2, stats.verifiedGroupCachedBatchReads)
        assertEquals(12, stats.verifiedGroupCachedRowsReused)
        assertEquals(1, stats.recoveredCoalescedOwnerCancellations)
        telemetry.reset()
        assertEquals(0, telemetry.snapshot().verifiedGroupCachedBatchReads)
        assertEquals(0, telemetry.snapshot().verifiedGroupCachedRowsReused)
        assertEquals(0, telemetry.snapshot().recoveredCoalescedOwnerCancellations)
    }

    @Test fun coilRequestStartsAndOffscreenCancellationsAreDistinctFromErrors() {
        val meter = CatalogCoverTelemetry()
        meter.recordImageStart()
        meter.recordImageStart()
        meter.recordImageStart()
        meter.recordImageCancellation()
        meter.recordImageResult(true, 40L, "DISK")
        val snapshot = meter.snapshot()
        assertEquals(3, snapshot.imageLoadStarts)
        assertEquals(1, snapshot.imageLoadCancels)
        assertEquals(1, snapshot.imageRenderSuccesses)
        assertEquals(0, snapshot.imageRenderFailures)
        meter.reset()
        assertEquals(0, meter.snapshot().imageLoadStarts)
        assertEquals(0, meter.snapshot().imageLoadCancels)
    }

    @Test fun diskCacheBaselineSurvivesCaptureResetAndExplainsUpgradeEvictionRisk() {
        val meter = CatalogCoverTelemetry()
        assertNull(meter.snapshot().coilDiskBytesAtInitialization)
        meter.recordCoilDiskCacheInitialization(16L * 1024 * 1024, 100L * 1024 * 1024)
        meter.recordImageDiskCachePreservedOnUpgrade()
        meter.recordImageResult(true, 100L, "DISK")
        meter.reset()
        val afterCaptureRestart = meter.snapshot()
        assertEquals(16L * 1024 * 1024, afterCaptureRestart.coilDiskBytesAtInitialization)
        assertEquals(100L * 1024 * 1024, afterCaptureRestart.coilDiskCapacityBytes)
        assertEquals(true, afterCaptureRestart.coilDiskPreservedOnVersionUpgrade)
        assertEquals(0, afterCaptureRestart.coilDiskHits)
    }

    @Test fun recordingArtworkReconciliationCountersNeverRetainIdentityAndResetPerCapture() {
        val meter = CatalogCoverTelemetry()
        meter.recordEditionSleeveReplacedByVerifiedGroup()
        meter.recordEditionSleeveReplacedByVerifiedGroup()
        meter.recordLowerResolutionGroupCoverRejected()
        val snapshot = meter.snapshot()
        assertEquals(2, snapshot.reconciledRecordingEditionCovers)
        assertEquals(1, snapshot.rejectedGroupDowngrades)
        meter.reset()
        assertEquals(0, meter.snapshot().reconciledRecordingEditionCovers)
        assertEquals(0, meter.snapshot().rejectedGroupDowngrades)
    }
    @Test fun coilFailureCategoriesExposeNetworkCauseWithoutExceptionMessages() {
        val privateUrl = "https://private.example/secret-image.jpg"
        val classify = ::catalogCoverFailureCategory
        assertEquals("http_404", classify(coil3.network.HttpException(
            coil3.network.NetworkResponse(code = 404),
        )))
        assertEquals("http_429", classify(coil3.network.HttpException(
            coil3.network.NetworkResponse(code = 429),
        )))
        assertEquals("dns", classify(java.io.IOException(privateUrl,
            java.net.UnknownHostException(privateUrl))))
        assertEquals("socket_timeout", classify(java.net.SocketTimeoutException(privateUrl)))
        assertEquals("connect", classify(java.net.ConnectException(privateUrl)))
        assertEquals("tls", classify(javax.net.ssl.SSLException(privateUrl)))
        assertEquals("truncated_response", classify(java.io.EOFException(privateUrl)))
        assertEquals("io", classify(java.io.IOException(privateUrl)))
        assertEquals("decode_or_other", classify(IllegalArgumentException(privateUrl)))
        assertFalse(classify(java.io.IOException(privateUrl,
            java.net.UnknownHostException(privateUrl))).contains(privateUrl))
    }

}
