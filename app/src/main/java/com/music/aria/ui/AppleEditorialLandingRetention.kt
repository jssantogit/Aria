package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AppleEditorialLoad
import com.music.aria.data.catalog.metadata.AppleEditorialProbeReport
import com.music.aria.data.catalog.metadata.AppleEditorialReadState
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease

internal fun AppleEditorialLoad.probeReportForRetention(): AppleEditorialProbeReport? = when (this) {
    is AppleEditorialLoad.Success -> probeReport
    is AppleEditorialLoad.Failure -> probeReport
}

/**
 * A bounded search is not itself a transport failure. Budget limits are
 * intentional; actual truncation, failed requests and contradictory product
 * observations are incomplete generations and must not refresh snapshot age.
 */
internal fun appleEditorialProbeInterrupted(result: AppleEditorialLoad): Boolean {
    if (result is AppleEditorialLoad.Failure) return true
    result as AppleEditorialLoad.Success
    if (result.state == AppleEditorialReadState.PARTIAL_TRACKLIST) return true
    val report = result.probeReport ?: return result.state == AppleEditorialReadState.POSSIBLY_TRUNCATED
    return report.failedRequests > 0 || report.incompleteResponses > 0 ||
        report.conflictingProducts > 0
}

/** A failed or incomplete observation is never a new six-hour snapshot. */
internal fun appleEditorialSnapshotTimestamp(
    result: AppleEditorialLoad,
    now: Long,
): Long? = now.takeUnless { appleEditorialProbeInterrupted(result) }

/**
 * An interrupted response cannot replace a coherent current landing. Keep the
 * old generation wholesale, including its original timestamp and paging state;
 * conflicting rows are retried rather than reconciled against stale metadata.
 */
internal fun appleRetainInterruptedEditorialLanding(
    result: AppleEditorialLoad,
    previous: List<ItunesEditorialRelease>,
    previousAt: Long,
    now: Long,
    previousLeaseCurrent: Boolean,
): Boolean = appleEditorialProbeInterrupted(result) &&
    result is AppleEditorialLoad.Success &&
    previousLeaseCurrent &&
    previous.isNotEmpty() &&
    previousAt > 0L &&
    now - previousAt in 0L until 6L * 60L * 60L * 1000L


/** Active work, retry throttling and coherent snapshots all belong to the
 * original request grant. A new consent generation must not inherit any of
 * those guards, even if its provider and tag are identical. */
internal fun appleEditorialRequestReusable(
    sameScope: Boolean,
    originalLeaseCurrent: Boolean,
    active: Boolean,
    retryAt: Long,
    snapshotAt: Long,
    snapshotLeaseCurrent: Boolean,
    now: Long,
): Boolean = sameScope && originalLeaseCurrent &&
    (active || now < retryAt ||
        (snapshotLeaseCurrent && snapshotAt > 0L &&
            now - snapshotAt in 0L until 6L * 60L * 60L * 1000L && retryAt == 0L))
