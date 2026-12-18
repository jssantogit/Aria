package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.listening.PreparedCatalogRating
import com.music.aria.data.listening.PreparedCatalogRelease
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence.identityText
import com.music.aria.playback.AmsPreviewRoute
import java.net.URI

/** Ephemeral proof for a single provider album response. Never a playable alias or a persisted AMS identity. */
internal data class AmsPreparedReleaseRating(
    val lookupKey: String,
    val exactLookupKey: String,
    val folderTitle: String,
    val orderedTrackIds: List<String>,
    val vocalPrefix: AmsInstrumentalTailProof? = null,
)

internal data class AmsInstrumentalTailProof(
    val lookupKey: String,
    val exactLookupKey: String,
    val vocalCount: Int,
)

/** Rows are selected from the existing v6 index. No rating or provider alias is written. */
internal data class AmsPreparedReleaseFolders(
    val full: List<PreparedCatalogRelease>,
    val exactFull: List<PreparedCatalogRelease>,
    val vocals: List<PreparedCatalogRelease> = emptyList(),
    val exactVocals: List<PreparedCatalogRelease> = emptyList(),
) {
    val hasEditionEvidence: Boolean get() = full.isNotEmpty() || exactFull.isNotEmpty() ||
        vocals.isNotEmpty() || exactVocals.isNotEmpty()
    val usesVocalPrefix: Boolean get() = full.isEmpty() && vocals.size == 1 &&
        exactFull.isEmpty() && exactVocals.isEmpty()
}

private val shortSuffix = Regex("^(.*) - (EP|Single)$", RegexOption.IGNORE_CASE)
private val numberedEp = Regex("""^([1-9][0-9]*(?:st|nd|rd|th)) EP (.+)$""", RegexOption.IGNORE_CASE)
private val editionMarker = Regex(
    """(?iu)\b(deluxe|expanded|remaster(?:ed)?|remix(?:es)?|live|acoustic|anniversary|reissue|rerecord(?:ed|ing)?)\b""",
)

private fun unquoteRelease(title: String): String? {
    val pairs = mapOf('\'' to '\'', '"' to '"', '‘' to '’', '“' to '”')
    val closing = pairs[title.firstOrNull()] ?: return null
    return title.takeIf { it.length > 2 && it.last() == closing }
        ?.substring(1, title.lastIndex)?.trim()?.takeIf(String::isNotBlank)
}

/** Recognize only typed short-release display forms witnessed in AMS. */
internal fun amsPlainFolderTitle(title: String, verifiedArtist: String, singleFlag: Boolean?): String? {
    val cleanTitle = title.trim()
    val artist = verifiedArtist.trim()
    if (artist.isBlank() || editionMarker.containsMatchIn(cleanTitle)) return null
    val hasArtistPrefix = cleanTitle.length > artist.length &&
        cleanTitle[artist.length].isWhitespace() &&
        identityText(cleanTitle.take(artist.length)) == identityText(artist)
    val afterArtist = if (hasArtistPrefix) cleanTitle.drop(artist.length).trimStart() else null
    val numbered = afterArtist?.let(numberedEp::matchEntire)
    val suffix = shortSuffix.matchEntire(cleanTitle)
    val plain = when {
        numbered != null -> if (singleFlag == true) null else unquoteRelease(numbered.groupValues[2])
        suffix != null -> {
            if (singleFlag == true && suffix.groupValues[2].equals("EP", ignoreCase = true)) return null
            val body = suffix.groupValues[1].trim()
            val afterPrefix = afterArtist?.let(shortSuffix::matchEntire)?.groupValues?.get(1)?.trim()
            afterPrefix?.let(::unquoteRelease) ?: body
        }
        else -> null
    }
    return plain?.takeIf { it.isNotBlank() && shortSuffix.matchEntire(it) == null &&
        !editionMarker.containsMatchIn(it) && identityText(it) != identityText(cleanTitle) }
}

/** Only a verified full native album relationship can authorize this second pass. */
internal fun verifiedAmsPreparedReleaseRating(
    album: AppleMusicWebAlbum,
    complete: Boolean,
): AmsPreparedReleaseRating? {
    val release = album.identity
    val tracks = album.tracks
    if (!complete || album.possiblyTruncated || release.kind != AppleMusicWebKind.ALBUM ||
        release.isCompilation == true || release.trackCount != tracks.size || tracks.size !in 1..250) return null
    val artist = album.artists.distinct().singleOrNull { it.kind == AppleMusicWebKind.ARTIST }
        ?.takeIf { it.storefront == release.storefront && it.id.matches(Regex("[1-9][0-9]{0,11}")) }
        ?: return null
    val releaseArtist = release.artistName ?: return null
    if (identityText(artist.title) != identityText(releaseArtist) ||
        (release.artistId != null && release.artistId != artist.id)) return null
    val folder = amsPlainFolderTitle(release.title, artist.title, release.isSingle) ?: return null
    if (tracks.size == 1) {
        val track = tracks.single()
        // Require the provider's typed Single label, one exact position, and
        // an independent song→album link. Absence of the optional flag isn't
        // contradictory, but an explicitly false flag is.
        if (release.isSingle == false ||
            shortSuffix.matchEntire(release.title.trim())?.groupValues?.get(2)?.equals("Single", ignoreCase = true) != true ||
            track.trackNumber != 1 || track.discNumber != 1 ||
            provenAmsRatingAlbumRoute(track.scopedId,
                track.albumId?.let { "apple_music_web:${track.storefront}:album:$it" }, track.storeUrl) != release.scopedId) return null
    }
    val allowedAlbums = setOf(identityText(release.title), identityText(folder))
    val ids = mutableSetOf<String>()
    val positions = tracks.map { track ->
        if (track.kind != AppleMusicWebKind.SONG || track.storefront != release.storefront ||
            AmsPreviewRoute.fromScopedId(track.scopedId) == null || !ids.add(track.scopedId) ||
            track.artistName?.let(::identityText) != identityText(artist.title) ||
            (track.artistId != null && track.artistId != artist.id) ||
            (track.albumId != null && track.albumId != release.id) ||
            (track.albumName?.let(::identityText)?.takeIf(String::isNotBlank)?.let { it !in allowedAlbums } == true)
        ) return null
        val albumFromUrl = appleMusicWebVerifiedStoreUrl(track)
            ?.let { URI(it).path.trim('/').split('/') }?.takeIf { it.getOrNull(1) == "album" }?.last()
        if (albumFromUrl != null && albumFromUrl != release.id) return null
        SymfoniumCatalogRatingEvidence.TrackPosition(track.title,
            track.discNumber?.takeIf { it > 0 } ?: return null,
            track.trackNumber?.takeIf { it > 0 } ?: return null)
    }
    if (positions.map { identityText(it.title) }.distinct().size != positions.size) return null
    val lookup = SymfoniumCatalogRatingEvidence.releaseKey(artist.title, folder, positions) ?: return null
    val exactLookup = SymfoniumCatalogRatingEvidence.releaseKey(artist.title, release.title, positions) ?: return null
    val vocals = pairedInstrumentalTailPrefix(positions).takeIf { it.isNotEmpty() }?.let { prefix ->
        val partial = SymfoniumCatalogRatingEvidence.releaseKey(artist.title, folder, prefix) ?: return null
        val exactPartial = SymfoniumCatalogRatingEvidence.releaseKey(artist.title, release.title, prefix) ?: return null
        AmsInstrumentalTailProof(partial, exactPartial, prefix.size)
    }
    return AmsPreparedReleaseRating(lookup, exactLookup, folder, ids.toList(), vocals)
}

/** A one-to-one, trailing instrumental block, in the exact vocal order.
 * No skipping arbitrary bonus tracks, shared-title guess, variant swapping, or partial AMS page.
 */
private fun pairedInstrumentalTailPrefix(
    positions: List<SymfoniumCatalogRatingEvidence.TrackPosition>,
): List<SymfoniumCatalogRatingEvidence.TrackPosition> {
    if (positions.size !in 4..12 || positions.size % 2 != 0 ||
        positions.any { it.disc != 1 }) return emptyList()
    val count = positions.size / 2
    val prefix = positions.take(count)
    val suffix = positions.drop(count)
    val paired = prefix.zip(suffix).all { (original, instrumental) ->
        val title = identityText(original.title)
        !title.endsWith(" (instrumental)") && !editionMarker.containsMatchIn(title) &&
            identityText(instrumental.title) == "$title (instrumental)"
    }
    return if (paired) prefix else emptyList()
}

/** Exact evidence outranks aliases, including an exact contradiction rather than a successful match. */
internal fun AmsPreparedReleaseRating.project(
    references: List<CatalogLibraryTrackReference>,
    folders: List<PreparedCatalogRelease>,
    exactFolders: List<PreparedCatalogRelease>,
    exactRows: List<PreparedCatalogRating>,
    aliasRows: List<PreparedCatalogRating>,
    identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>,
    explicit: Set<String>,
    vocalFolders: List<PreparedCatalogRelease> = emptyList(),
    exactVocalFolders: List<PreparedCatalogRelease> = emptyList(),
): Map<String, Double> = evidence(references, folders, exactFolders, exactRows, aliasRows, identities,
    explicit, vocalFolders, exactVocalFolders).mapValues { it.value.ratingValue }

internal fun AmsPreparedReleaseRating.evidence(
    references: List<CatalogLibraryTrackReference>,
    folders: List<PreparedCatalogRelease>,
    exactFolders: List<PreparedCatalogRelease>,
    exactRows: List<PreparedCatalogRating>,
    aliasRows: List<PreparedCatalogRating>,
    identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>,
    explicit: Set<String>,
    vocalFolders: List<PreparedCatalogRelease>,
    exactVocalFolders: List<PreparedCatalogRelease>,
): Map<String, PreparedCatalogRating> {
    if (exactFolders.isNotEmpty() || exactVocalFolders.isNotEmpty() || exactRows.isNotEmpty()) return emptyMap()
    if (references.map { it.externalId } != orderedTrackIds) return emptyMap()
    // An observed full inventory always wins. Ambiguous/malformed full evidence
    // must not be treated as absence and rescued by the weaker prefix.
    val folder: PreparedCatalogRelease
    val rows: List<CatalogLibraryTrackReference>
    if (folders.isNotEmpty()) {
        folder = folders.singleOrNull()?.takeIf { it.lookupKey == lookupKey } ?: return emptyMap()
        rows = references
    } else {
        val vocals = vocalPrefix ?: return emptyMap()
        folder = vocalFolders.singleOrNull()?.takeIf { it.lookupKey == vocals.lookupKey } ?: return emptyMap()
        rows = references.take(vocals.vocalCount)
    }
    val pathKeys = folder.orderedPathKeys.chunked(64)
    if (pathKeys.size != rows.size ||
        pathKeys.any { !it.matches(Regex("[0-9a-f]{64}")) } || pathKeys.toSet().size != pathKeys.size
    ) return emptyMap()
    val byPath = aliasRows.groupBy { it.pathKey }
    return rows.mapIndexedNotNull { index, ref ->
        val identity = identities[ref.externalId] ?: return@mapIndexedNotNull null
        if (identity.blocksPreparedRating || ref.externalId in explicit || identity.recordingId?.let(explicit::contains) == true)
            return@mapIndexedNotNull null
        val aliasKey = SymfoniumCatalogRatingEvidence.matchKey(ref.title, ref.artist, folderTitle)
            ?: return@mapIndexedNotNull null
        val score = byPath[pathKeys[index]]?.singleOrNull()?.takeIf { row ->
            row.matchKey == aliasKey && row.trackNumber == ref.trackNumber &&
                (row.discNumber ?: 1) == ref.discNumber
        } ?: return@mapIndexedNotNull null
        ref.externalId to score
    }.toMap()
}
