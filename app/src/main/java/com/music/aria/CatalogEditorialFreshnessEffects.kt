package com.music.aria

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.music.aria.ui.CanonicalSitewideDiscoveryState
import com.music.aria.ui.CanonicalPersonalRecommendationState
import com.music.aria.ui.canonicalSitewideDiscoveryIsFresh
import com.music.aria.ui.canonicalSitewideDiscoveryExpiresAtMs
import com.music.aria.ui.canonicalPersonalRecommendationIsFresh
import com.music.aria.ui.canonicalPersonalRecommendationExpiresAtMs
import kotlinx.coroutines.delay

/** Preserve the same expiry-triggered refresh but keep Compose state machines
 * outside the giant AriaApp renderer (JVM methods have a 64-KiB limit).
 * Expired data is never promoted to a current chart or personal shelf. */
@Composable
internal fun rememberCatalogSitewideFreshness(
    active: Boolean,
    selectedTab: Int,
    snapshot: CanonicalSitewideDiscoveryState,
    onExpiry: () -> Unit,
): Long {
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active, selectedTab, snapshot.range, snapshot.fetchedAtMs,
        snapshot.upstreamUpdatedAtSeconds, snapshot.independentArtists) {
        if (!active) return@LaunchedEffect
        val now = System.currentTimeMillis()
        nowMs = now
        val expires = listOfNotNull(
            canonicalSitewideDiscoveryExpiresAtMs(snapshot)
                ?.takeIf { canonicalSitewideDiscoveryIsFresh(snapshot,now) },
            snapshot.independentArtists?.expiresAtMs()
                ?.takeIf { snapshot.independentArtists?.isFresh(now) == true },
        ).minOrNull() ?: return@LaunchedEffect
        val delayMs = expires - now
        if (delayMs > 0L) delay(delayMs + 1L)
        nowMs = System.currentTimeMillis()
        onExpiry()
    }
    return nowMs
}

/** No ListenBrainz token or private score enters a public recommendation shelf. */
@Composable
internal fun rememberCatalogPersonalFreshness(
    active: Boolean,
    selectedTab: Int,
    snapshot: CanonicalPersonalRecommendationState,
    accountEnabled: Boolean,
    accountToken: String,
    onExpiry: () -> Unit,
): Long {
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(
        selectedTab, snapshot.fetchedAtMs, snapshot.upstreamUpdatedSeconds,
        accountEnabled, accountToken,
    ) {
        if (!active) return@LaunchedEffect
        val now = System.currentTimeMillis()
        nowMs = now
        if (!canonicalPersonalRecommendationIsFresh(snapshot, now)) return@LaunchedEffect
        val expires = canonicalPersonalRecommendationExpiresAtMs(snapshot) ?: return@LaunchedEffect
        val delayMs = expires - now
        if (delayMs > 0L) delay(delayMs + 1L)
        nowMs = System.currentTimeMillis()
        onExpiry()
    }
    return nowMs
}

/** All editorial date comparisons use UTC, including when the app stays open
 * across midnight. Updating the same date does not invalidate composition. */
internal fun catalogEditorialUtcDate(nowMs: Long): String =
    java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()

@Composable
internal fun rememberCatalogEditorialUtcDate(): String {
    var date by remember { mutableStateOf(catalogEditorialUtcDate(System.currentTimeMillis())) }
    LaunchedEffect(Unit) {
        while (true) {
            val now = System.currentTimeMillis()
            date = catalogEditorialUtcDate(now)
            // Wake at the next UTC day, with a bounded delay to tolerate clock changes.
            val nextDay = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneOffset.UTC)
                .toLocalDate().plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
            delay((nextDay - now).coerceIn(1L, 60_000L))
        }
    }
    return date
}
