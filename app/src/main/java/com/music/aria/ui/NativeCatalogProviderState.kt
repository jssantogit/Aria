package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.model.UiState
import com.music.aria.data.model.DetailPage
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.ui.screens.AppleEditorialAlbumDetailPage
import com.music.aria.ui.screens.AppleEditorialArtistDetailPage
import com.music.aria.ui.screens.AppleEditorialSearchRow
import com.music.aria.ui.screens.AppleNativeDetailKind
import com.music.aria.ui.screens.AppleSharedDetail
import com.music.aria.ui.screens.appleAlbumAsSharedDetail
import com.music.aria.ui.screens.appleArtistAsSharedDetail
import com.music.aria.ui.screens.appleNativeDetailDisplayAllowed
import com.music.aria.ui.screens.appleNativeDetailKind
import com.music.aria.ui.screens.appleNativeDetailRouteKey
import com.music.aria.ui.screens.appleNativePendingDetail

/**
 * Collect source-native route state in one small composable outside
 * AriaApp's already near-64-KiB Kotlin/JVM method. This is DATA/consent
 * projection, not an additional artist screen, navigator, or compositor.
 */
internal data class NativeCatalogProviderState(
    val appleAlbumDetail: UiState<AppleEditorialAlbumDetailPage>?,
    val appleArtistDetail: UiState<AppleEditorialArtistDetailPage>?,
    val appleAlbumNavigation: AppleEditorialSearchRow?,
    val appleArtistNavigation: AppleEditorialSearchRow?,
    val discogsRoute: DiscogsNativeRoute?,
    val discogsBrowseId: String?,
    val discogsDetail: UiState<DiscogsNativePage>?,
    val discogsReadAllowed: Boolean,
    val discogsNativeVisual: DiscogsNativePage?,
    val appleReadAllowed: Boolean,
    val appleSearchAllowed: Boolean,
    val amsStack: List<AppleMusicWebDetailEntry> = emptyList(),
    val amsReadAllowed: Boolean = false,
) {
    val amsOpenRoutes: List<String> get() = amsStack.map { it.route.browseId }
    fun appleDetail(canOpen: Boolean): NativeAppleCatalogDetail {
        if (canOpen && discogsRoute == null && amsReadAllowed) {
            val entry = amsStack.lastOrNull()
            val page = entry?.visible()
            if (entry != null && page != null) {
                val kind = if (entry.route.kind == AppleMusicWebKind.ARTIST)
                    AppleNativeDetailKind.ARTIST else AppleNativeDetailKind.ALBUM
                return NativeAppleCatalogDetail(kind, entry.route.browseId, page)
            }
        }
        val kind = if (canOpen && discogsRoute == null)
            appleNativeDetailKind(appleAlbumDetail, appleArtistDetail)
        else AppleNativeDetailKind.NONE
        val browseId = appleNativeDetailRouteKey(
            kind, appleArtistNavigation, appleAlbumNavigation,
        )
        val displayed = (when (kind) {
            AppleNativeDetailKind.ALBUM ->
                (appleAlbumDetail as? UiState.Success)?.data?.let(::appleAlbumAsSharedDetail)
                    ?: appleAlbumNavigation?.let { row ->
                        appleNativePendingDetail(
                            row, AppleNativeDetailKind.ALBUM,
                            (appleAlbumDetail as? UiState.Error)?.message,
                        )
                    }
            AppleNativeDetailKind.ARTIST ->
                (appleArtistDetail as? UiState.Success)?.data?.let(::appleArtistAsSharedDetail)
                    ?: appleArtistNavigation?.let { row ->
                        appleNativePendingDetail(
                            row, AppleNativeDetailKind.ARTIST,
                            (appleArtistDetail as? UiState.Error)?.message,
                        )
                    }
            AppleNativeDetailKind.NONE -> null
        })?.takeIf { candidate ->
            candidate.page.browseId == browseId &&
                appleNativeDetailDisplayAllowed(
                    candidate, appleReadAllowed, appleSearchAllowed,
                )
        }
        return NativeAppleCatalogDetail(kind, browseId, displayed)
    }
}

internal data class NativeAppleCatalogDetail(
    val kind: AppleNativeDetailKind,
    val browseId: String?,
    val visual: AppleSharedDetail?,
)

@Composable
internal fun rememberNativeCatalogProviderState(
    viewModel: MainViewModel,
): NativeCatalogProviderState {
    val appleAlbumDetail by viewModel.appleEditorialDetail.collectAsStateWithLifecycle()
    val appleArtistDetail by viewModel.appleEditorialArtistDetail.collectAsStateWithLifecycle()
    val appleAlbumNavigation by viewModel.appleAlbumNavigation.collectAsStateWithLifecycle()
    val appleArtistNavigation by viewModel.appleArtistNavigation.collectAsStateWithLifecycle()
    val discogsRoute by viewModel.discogsNativeCatalog.route.collectAsStateWithLifecycle()
    val discogsBrowseId by viewModel.discogsNativeCatalog.browseId.collectAsStateWithLifecycle()
    val discogsDetail by viewModel.discogsNativeCatalog.detail.collectAsStateWithLifecycle()
    val amsStack by viewModel.appleMusicWebDetailNavigation.stack.collectAsStateWithLifecycle()
    // Preserve IDM's reactive policy observation even when the route's
    // result flow does not emit after a provider switch.
    val policySnapshot = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val gate = ProviderRuntime.gateOrNull().takeIf { policySnapshot != null }
    // The route owns its capability: a daily chart is not an editorial read.
    val amsReadAllowed = gate != null && amsStack.isNotEmpty() && amsStack.all { it.lease.isCurrent() }
    LaunchedEffect(amsReadAllowed, amsStack.isNotEmpty()) {
        if (!amsReadAllowed && amsStack.isNotEmpty()) viewModel.appleMusicWebDetailNavigation.purgeRevoked()
    }
    val discogsReadAllowed = gate?.open(
        ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.DISCOGS,
    ) != null
    val discogsSearchAllowed = gate?.open(
        ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.DISCOGS,
    ) != null
    val discogsNativeVisual = (discogsDetail as? UiState.Success)?.data?.takeIf {
        discogsNativePageDisplayAllowed(
            it, discogsReadAllowed, discogsSearchAllowed,
        )
    }
    val appleReadAllowed = gate?.open(
        ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.ITUNES,
    ) != null
    val appleSearchAllowed = gate?.open(
        ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.ITUNES,
    ) != null
    return NativeCatalogProviderState(
        appleAlbumDetail, appleArtistDetail, appleAlbumNavigation,
        appleArtistNavigation, discogsRoute, discogsBrowseId, discogsDetail,
        discogsReadAllowed, discogsNativeVisual, appleReadAllowed, appleSearchAllowed,
        amsStack, amsReadAllowed,
    )
}

/** Only the visible admitted provider page can own the shared overflow. */
internal fun providerOverflowPage(
    route: String, localDetailId: String?, appleRoute: String?, discogsRoute: String?,
    applePage: DetailPage?, discogsPage: DetailPage?,
    amsAllowed: Boolean, appleAllowed: Boolean, discogsAllowed: Boolean,
): DetailPage? = when {
    localDetailId != null -> null
    route.startsWith("apple_music_web:") && amsAllowed ->
        applePage?.takeIf { it.browseId == route && appleRoute == route }
    route.startsWith("itunes:") && appleAllowed ->
        applePage?.takeIf { it.browseId == route && appleRoute == route }
    route.startsWith("discogs:") && discogsAllowed ->
        discogsPage?.takeIf { it.browseId == route && discogsRoute == route }
    else -> null
}

/** Held iTunes/Discogs editorial cards have their own source-only menu.
 * AMS shelf cards use the canonical lifted-card host, not this fallback.
 */
internal fun providerHeldOverflowRoute(
    heldRoute: String?, appleAllowed: Boolean, discogsAllowed: Boolean,
): String? = heldRoute?.takeIf {
    ((it.startsWith("itunes:") && appleAllowed) ||
        (it.startsWith("discogs:") && discogsAllowed)) &&
        com.music.aria.ui.screens.canonicalCatalogEntityRatingTarget(it)?.entityId == it
}

/** A retained or altered card must not borrow authority from an equal route ID. */
internal fun providerShelfHeldCardAllowed(
    card: com.music.aria.data.model.ShelfItem,
    visibleShelves: List<com.music.aria.data.model.HomeShelf>,
    appleAllowed: Boolean, discogsAllowed: Boolean,
): Boolean = card.videoId == null && card.title.isNotBlank() &&
    providerHeldOverflowRoute(card.browseId, appleAllowed, discogsAllowed) != null &&
    visibleShelves.any { card in it.items }


/** A retained menu or editor must not acquire authority from a new
 * provider session. Keep the original lease, including AMS chart roots.
 * All checks are safe on IO: only policy and navigation snapshots. */
internal fun providerOverflowAdmission(
    expectedRoute: String,
    currentRoute: () -> String?,
    stillMounted: () -> Boolean,
    leaseCurrent: () -> Boolean,
): () -> Boolean = {
    stillMounted() && currentRoute() == expectedRoute && leaseCurrent()
}

@Composable
internal fun rememberProviderOverflowAdmission(
    viewModel: MainViewModel,
    route: String,
): () -> Boolean {
    val mounted = androidx.compose.runtime.remember(viewModel, route) {
        java.util.concurrent.atomic.AtomicBoolean(true)
    }
    androidx.compose.runtime.DisposableEffect(mounted) {
        onDispose { mounted.set(false) }
    }
    return androidx.compose.runtime.remember(viewModel, route, mounted) {
        val gate = ProviderRuntime.gateOrNull()
        val ams = route.startsWith("apple_music_web:")
        val discogs = route.startsWith("discogs:")
        val amsLease = viewModel.appleMusicWebDetailNavigation.stack.value.lastOrNull()
            ?.takeIf { ams && it.route.browseId == route }?.lease
        val ticket = if (!ams) gate?.open(
            ProviderCapability.EDITORIAL_DISCOGRAPHY,
            if (discogs) BuiltInProviderKeys.DISCOGS else BuiltInProviderKeys.ITUNES,
        ) else null
        providerOverflowAdmission(route, currentRoute = {
            when {
                ams -> viewModel.appleMusicWebDetailNavigation.stack.value.lastOrNull()?.route?.browseId
                discogs -> viewModel.discogsNativeCatalog.browseId.value
                else -> appleNativeDetailRouteKey(
                    appleNativeDetailKind(
                        viewModel.appleEditorialDetail.value,
                        viewModel.appleEditorialArtistDetail.value,
                    ),
                    viewModel.appleArtistNavigation.value,
                    viewModel.appleAlbumNavigation.value,
                )
            }
        }, stillMounted = mounted::get, leaseCurrent = {
            gate != null && ProviderRuntime.gateOrNull() === gate &&
                if (ams) {
                    val stack = viewModel.appleMusicWebDetailNavigation.stack.value
                    amsLease != null && stack.lastOrNull()?.lease === amsLease &&
                        stack.all { it.lease.isCurrent() }
                } else ticket != null && gate.accept(ticket)
        })
    }
}
