package com.music.aria.ui.screens

import com.music.aria.data.listening.PreparedCatalogRating
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence.identityText
import com.music.aria.playback.AmsPreviewRoute
import com.music.aria.ui.AppleMusicWebNativeRoute
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import java.net.URI
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal data class AmsRatingAlbumClaim(
    val reference: CatalogLibraryTrackReference,
    val albumRoute: String,
    val folderTitle: String,
) {
    val draft: CatalogLibraryTrackReference get() = reference.copy(albumTitle = folderTitle)
}

/** A song URL is corroboration only when the URL itself authenticates the exact song and storefront. */
internal fun provenAmsRatingAlbumRoute(songKey: String, suppliedRoute: String?, storeUrl: String?): String? {
    val song = AmsPreviewRoute.fromScopedId(songKey) ?: return null
    val supplied = suppliedRoute?.let {
        AppleMusicWebNativeRoute.parse(it)?.takeIf { route ->
            route.kind == AppleMusicWebKind.ALBUM && route.storefront == song.storefront
        } ?: return null
    }
    val linked = appleMusicWebVerifiedRouteUrl(storeUrl, songKey)?.let {
        val fields = URI(it).path.trim('/').split('/')
        if (fields.getOrNull(1) != "album") null
        else AppleMusicWebNativeRoute.parse("apple_music_web:${song.storefront}:album:${fields.last()}")
    }
    if (supplied != null && linked != null && supplied != linked) return null
    return (supplied ?: linked)?.browseId
}

internal fun amsRatingAlbumClaim(
    reference: CatalogLibraryTrackReference, suppliedRoute: String?, verifiedStoreUrl: String?,
): AmsRatingAlbumClaim? {
    val folder = amsPlainFolderTitle(reference.albumTitle ?: return null, reference.artist, null) ?: return null
    val parent = provenAmsRatingAlbumRoute(reference.externalId, suppliedRoute, verifiedStoreUrl) ?: return null
    return AmsRatingAlbumClaim(reference, parent, folder)
}

/** In-memory network budget reused across recompositions/pagination for one active route or query. */
internal class AmsRatingAlbumHydration(
    private val current: () -> Boolean,
    private val onRevoked: (kotlinx.coroutines.Job) -> (() -> Unit),
    private val read: suspend (String) -> AppleSharedDetail?,
) {
    private val guard = Mutex()
    private val attempted = linkedMapOf<String, AppleSharedDetail?>()

    suspend fun load(albumRoute: String): AppleSharedDetail? = guard.withLock {
        if (!current()) return@withLock null
        if (albumRoute in attempted) return@withLock attempted[albumRoute]
        if (attempted.size >= 2) return@withLock null
        attempted[albumRoute] = null
        val loaded = try {
            withTimeoutOrNull(6_000) {
                val release = onRevoked(currentCoroutineContext().job)
                try { if (current()) read(albumRoute) else null }
                finally { release() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        loaded?.takeIf { current() && it.page.browseId == albumRoute &&
            (it.amsPreparedReleaseRating != null || it.amsIndividualReleaseRating?.members?.isNotEmpty() == true) }
            .also { attempted[albumRoute] = it }
    }

    fun active(): Boolean = current()
}

/** Only unresolved rows backed by a private exact draft triple can cause a metadata read. */
internal fun amsHydrationCandidates(
    claims: List<AmsRatingAlbumClaim>,
    aliasRows: List<PreparedCatalogRating>,
): List<AmsRatingAlbumClaim> {
    val matches = aliasRows.groupBy { it.matchKey }
    return claims.groupBy { it.reference.externalId }.values.mapNotNull { siblings ->
        val claim = siblings.distinct().singleOrNull() ?: return@mapNotNull null
        val ref = claim.reference
        val key = SymfoniumCatalogRatingEvidence.matchKey(ref.title, ref.artist, claim.folderTitle) ?: return@mapNotNull null
        val rows = matches[key].orEmpty().filter {
            (ref.trackNumber == null || ref.trackNumber == it.trackNumber) &&
                (ref.discNumber == null || (it.discNumber ?: 1) == ref.discNumber)
        }
        claim.takeIf { rows.size == 1 }
    }
}

/** Match the visible row to the exact member of its independently retrieved edition. */
internal fun amsProvenVisibleMember(claim: AmsRatingAlbumClaim, full: CatalogLibraryTrackReference): Boolean {
    val row = claim.reference
    return row.externalId == full.externalId && row.providerKey == full.providerKey &&
        identityText(row.title) == identityText(full.title) && identityText(row.artist) == identityText(full.artist) &&
        (row.trackNumber == null || row.trackNumber == full.trackNumber) &&
        (row.discNumber == null || row.discNumber == full.discNumber) &&
        (row.isrc == null || full.isrc == null || row.isrc == full.isrc) &&
        (row.durationMs == null || full.durationMs == null || abs(row.durationMs - full.durationMs) <= 2_000L)
}
