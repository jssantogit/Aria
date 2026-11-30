package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy
import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease

/** A bounded work list, never an assertion of recording identity.
 * A failed or ambiguous edition must not be retried in the same session batch. */
internal fun itunesGenreIdentityProbeCandidates(
    tag: String,
    storefront: String,
    releases: List<ItunesEditorialRelease>,
    verifiedAlbumIds: Set<String>,
    attemptedAlbumIds: Set<String>,
    limit: Int = 2,
): List<ItunesEditorialRelease> {
    require(limit in 1..2)
    return releases.groupBy { it.appleScopedId }.values.mapNotNull { observations ->
        val album = observations.first()
        val route = AppleCatalogBrowseRoute.parse(album.appleScopedId) ?: return@mapNotNull null
        if (route.kind != ItunesCatalogItemType.ALBUM || route.storefront != storefront ||
            album.appleScopedId in verifiedAlbumIds || album.appleScopedId in attemptedAlbumIds ||
            album.artistId?.let { it > 0 } != true || album.title.isBlank() ||
            album.artistName.isBlank() || album.trackCount?.let { it !in 1..24 } != false ||
            observations.any {
                it.storefront != storefront || it.appleCollectionId != route.id ||
                    it.artistId != album.artistId || it.artistName != album.artistName ||
                    it.title != album.title || !AppleExploreGenrePolicy.matches(tag, it.genre) ||
                    (it.trackCount != null && it.trackCount != album.trackCount)
            } || observations.mapNotNull { it.upc }.distinct().size > 1
        ) return@mapNotNull null
        album
    }.take(limit)
}


/** Shared across routes for this ViewModel, so reopening a genre or a
 * failed request cannot continuously restart expensive identity discovery. */
internal class ItunesGenreIdentityProbeBudget(
    private val nowMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private data class Attempt(val tag: String, val albumId: String, val at: Long)
    private val attempts = mutableListOf<Attempt>()

    @Synchronized
    fun reserve(
        tag: String,
        storefront: String,
        releases: List<ItunesEditorialRelease>,
        verifiedAlbumIds: Set<String>,
    ): ItunesEditorialRelease? {
        val now = nowMillis()
        attempts.removeAll { now - it.at !in 0L until 6L * 60 * 60 * 1000 }
        if (attempts.size >= 12 || attempts.count { it.tag == tag } >= 2) return null
        val candidate = itunesGenreIdentityProbeCandidates(
            tag, storefront, releases, verifiedAlbumIds,
            attempts.map { it.albumId }.toSet(), limit = 1,
        ).singleOrNull() ?: return null
        attempts += Attempt(tag, candidate.appleScopedId, now)
        return candidate
    }
}
