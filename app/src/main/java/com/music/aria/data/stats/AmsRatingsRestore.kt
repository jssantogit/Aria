package com.music.aria.data.stats

import android.content.Context
import com.music.aria.data.catalog.AmsSmartPlaylistCatalog
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.ui.screens.AMS_SMART_PLAYLIST_STOREFRONT
import com.music.aria.ui.screens.AmsPromotionSourceExpired
import com.music.aria.ui.screens.promoteAmsPreparedRatings

internal data class AmsRestoreLinkResult(
    val linked: Int = 0,
    val protected: Int = 0,
    val admittedAlbums: Int = 0,
    val reason: String,
)

/**
 * Reconcile only the import's hashes against previously verified full native
 * album responses. No request, SAF read, plaintext queue, or provider alias is
 * created. The one cohort is compared before consuming a note, so two cached
 * editions cannot win by position in the retention order. Unresolved rows
 * remain independently available to normal album admissions.
 */
internal suspend fun linkAmsRatingsDuringRestore(
    context: Context,
    catalog: CanonicalCatalogDatabase,
    listening: ListeningEventDatabase,
    restoreKeys: Set<Pair<String, String>>,
    admission: AmsSmartPlaylistCatalog = AmsSmartPlaylistCatalog(catalog),
    currentGate: () -> ProviderPolicyGate? = ProviderRuntime::gateOrNull,
): AmsRestoreLinkResult {
    if (restoreKeys.isEmpty()) return AmsRestoreLinkResult(reason = "no_pending_in_restore")
    if (restoreKeys.size > 1_500) return AmsRestoreLinkResult(reason = "restore_evidence_limit")
    val gate = currentGate()
    val lease = ProviderReadLease.acquire(gate, listOf(
        ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
    )) ?: return AmsRestoreLinkResult(reason = "source_not_admitted")
    fun current() = currentGate() === gate && lease.isCurrent()
    val snapshot = admission.read(storefront = AMS_SMART_PLAYLIST_STOREFRONT)
    val count = snapshot.albums.size
    if (!current()) return AmsRestoreLinkResult(reason = "source_changed")
    if (snapshot.budgetExceeded) return AmsRestoreLinkResult(admittedAlbums = count, reason = "catalog_evidence_limit")
    if (count == 0) return AmsRestoreLinkResult(reason = "no_verified_album_inventory")
    return try {
        val result = promoteAmsPreparedRatings(context, snapshot.albums, ::current, listening, catalog,
            restoreKeys = restoreKeys, cachedSampleIds = snapshot.previewTrackIds)
        AmsRestoreLinkResult(result.saved, result.shadowed, count, when {
            result.saved > 0 -> "linked"
            result.shadowed > 0 -> "protected"
            else -> "no_unique_verified_match"
        })
    } catch (_: AmsPromotionSourceExpired) {
        AmsRestoreLinkResult(admittedAlbums = count, reason = "source_changed")
    }
}
