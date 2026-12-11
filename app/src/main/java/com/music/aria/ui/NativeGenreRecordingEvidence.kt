package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import java.util.Locale

/** Verified editorial membership and a separately verified recording identity.
 * The recording MBID is a lookup key for public metrics, never a replacement
 * for the native track's identity or evidence of playback availability.
 */
internal data class NativeGenreRecordingEvidence(
    val provider: ProviderKey,
    val nativeTrackId: String,
    val recordingMbid: String,
    val title: String,
    val artist: String,
    val nativeAlbumId: String? = null,
)

private val nativePopularityMbid = Regex(
    "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$",
)

/** Only exact collection membership, independently verified crosswalks and
 * current storefront genre claims. No lookup by names, ISRC guesses, group
 * IDs, or album IDs. The optional links are supplied by the trusted identity
 * layer, not by community data or an unverified search result.
 */
internal fun itunesGenreRecordingEvidence(
    tag: String,
    storefront: String,
    releases: List<ItunesEditorialRelease>,
    verifiedLinks: List<ItunesVerifiedRecordingLink> = emptyList(),
): List<NativeGenreRecordingEvidence> {
    if (!storefront.matches(Regex("[a-z]{2}")) || !AppleExploreGenrePolicy.supports(tag))
        return emptyList()
    val rows = releases.filter { it.storefront == storefront && it.appleCollectionId > 0 &&
        it.appleScopedId == "itunes:$storefront:album:${it.appleCollectionId}" }
    val links = (verifiedLinks.map { it.appleScopedId to it.musicBrainzRecordingId } +
        rows.flatMap { it.musicBrainzRecordingIds.toList() })
        .groupBy({ it.first }, { it.second.lowercase(Locale.ROOT) })
        .mapNotNull { (id, values) ->
            values.distinct().singleOrNull()?.takeIf(nativePopularityMbid::matches)?.let { id to it }
        }.toMap()
    return rows.groupBy { it.appleScopedId }.values.flatMap { editions ->
        // Conflicting album observations cannot certify membership.
        if (editions.any { !AppleExploreGenrePolicy.matches(tag, it.genre) } ||
            editions.map { Triple(it.artistId, it.artistName, it.title) }.distinct().size != 1 ||
            editions.first().artistId?.let { it > 0 } != true) return@flatMap emptyList()
        val albumId = editions.first().appleCollectionId
        editions.flatMap { it.tracks }.groupBy { it.scopedId }.values.mapNotNull { tracks ->
            val track = tracks.first()
            if (tracks.any { it.type != ItunesCatalogItemType.TRACK || it.id <= 0 ||
                    it.storefront != storefront || it.collectionId != albumId ||
                    it.title != track.title || it.artistName != track.artistName ||
                    it.artistId != track.artistId } ||
                track.title.isBlank() || track.artistName.isNullOrBlank() ||
                track.artistId?.let { it > 0 } != true) return@mapNotNull null
            val mbid = links[track.scopedId] ?: return@mapNotNull null
            NativeGenreRecordingEvidence(BuiltInProviderKeys.ITUNES, track.scopedId,
                mbid, track.title, track.artistName.orEmpty(), editions.first().appleScopedId)
        }
    }.groupBy { it.nativeTrackId }.values.mapNotNull { claims ->
        claims.distinct().singleOrNull()
    }
}

/** A single native route cannot identify two recordings. Quarantine every
 * MBID claimed by that route, even if one also has a clean alternate edition.
 * Other recordings remain eligible; identical duplicate proofs are harmless. */
internal fun <T, R> ambiguousGenreRouteRecordingIds(
    proofs: List<T>,
    route: (T) -> R,
    recordingId: (T) -> String,
): Set<String> = proofs.groupBy(route).values.flatMap { claims ->
    claims.map(recordingId).distinct().takeIf { it.size > 1 }.orEmpty()
}.toSet()

/** Shared identity boundary for community discovery and public popularity.
 * Inspect complete admitted-provider batches before discarding malformed rows,
 * so a clean alternate edition cannot mask a contradictory native claim. */
internal fun admittedNativeGenreRecordingEvidence(
    evidence: List<NativeGenreRecordingEvidence>,
    admitted: Set<ProviderKey>,
): List<NativeGenreRecordingEvidence> {
    val scoped = evidence.filter { it.provider in admitted && it.nativeTrackId.isNotBlank() }
    val ambiguous = ambiguousGenreRouteRecordingIds(scoped,
        { it.provider to it.nativeTrackId }, { it.recordingMbid })
    val conflicting = scoped.groupBy { it.recordingMbid }.filterValues { claims ->
        val first = claims.first()
        claims.any { !it.title.equals(first.title, true) || !it.artist.equals(first.artist, true) }
    }.keys
    return scoped.groupBy { it.provider to it.nativeTrackId }.values
        .mapNotNull { it.distinct().singleOrNull() }
        .filter { nativePopularityMbid.matches(it.recordingMbid) &&
            it.recordingMbid !in ambiguous && it.recordingMbid !in conflicting &&
            it.title.isNotBlank() && it.artist.isNotBlank() }
}

/** The metrics client already authorizes ListenBrainz independently. The
 * source's editorial and identity proofs remain the caller's responsibility.
 * A bounded batch does not claim to cover the entire genre.
 */
internal fun nativeGenrePopularityRows(
    evidence: List<NativeGenreRecordingEvidence>,
    admitted: Set<ProviderKey>,
    limit: Int = 100,
): List<CanonicalCatalogSearchRow> {
    require(limit in 1..100)
    return admittedNativeGenreRecordingEvidence(evidence, admitted)
        .distinctBy { it.recordingMbid }.map {
            CanonicalCatalogSearchRow(it.recordingMbid, CanonicalSearchKind.RECORDING, it.title, it.artist)
        }.take(limit)
}
