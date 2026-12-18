package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.listening.PreparedCatalogRating
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence.identityText
import com.music.aria.playback.AmsPreviewRoute
import java.net.URI

/** Same release family, not device-to-provider edition equivalence. Contains only source-proven members. */
internal data class AmsIndividualReleaseRating(
    val folderTitle: String,
    val members: Map<String, AmsRatingAlbumClaim>,
    val portable: AmsPortablePreparedRating? = null,
)

internal val alternateMemberMarker = Regex(
    """(?iu)\b(deluxe|expanded|remaster(?:ed)?|remix(?:es)?|live|acoustic|anniversary|reissue|instrumental|demo|ver(?:sion)?|alternate|karaoke|radio edit|re[ -]?record(?:ed|ing)?)\b""",
)

/**
 * Use the exact admitted album's complete relationship as parent evidence.
 * An optional member ID or song-linked URL may corroborate it, not contradict it.
 * Unrelated credits and non-identifiable rows stay unprojected without vetoing a
 * different, exactly positioned and uniquely identified vocal recording.
 */
internal fun verifiedAmsIndividualReleaseRating(
    album: AppleMusicWebAlbum,
    complete: Boolean,
): AmsIndividualReleaseRating? {
    val release = album.identity
    val tracks = album.tracks
    if (!complete || album.possiblyTruncated || release.kind != AppleMusicWebKind.ALBUM ||
        release.isCompilation == true || release.trackCount != tracks.size || tracks.size !in 2..250) return null
    val artist = album.artists.distinct().singleOrNull { it.kind == AppleMusicWebKind.ARTIST }
        ?.takeIf { it.storefront == release.storefront && it.id.matches(Regex("[1-9][0-9]{0,11}")) }
        ?: return null
    val credit = identityText(artist.title)
    if (release.artistName?.let(::identityText) != credit || (release.artistId != null && release.artistId != artist.id))
        return null
    val folder = amsPlainFolderTitle(release.title, artist.title, release.isSingle) ?: return null
    if (alternateMemberMarker.containsMatchIn(release.title) || alternateMemberMarker.containsMatchIn(folder)) return null
    val allowedAlbums = setOf(identityText(release.title), identityText(folder))
    val ids = tracks.groupingBy { it.scopedId }.eachCount()
    val titles = tracks.groupingBy { identityText(it.title) }.eachCount()
    val positions = tracks.groupingBy { it.discNumber to it.trackNumber }.eachCount()
    val members = tracks.mapNotNull { row ->
        val id = row.scopedId
        val disc = row.discNumber?.takeIf { it > 0 } ?: return@mapNotNull null
        val track = row.trackNumber?.takeIf { it > 0 } ?: return@mapNotNull null
        if (row.kind != AppleMusicWebKind.SONG || row.storefront != release.storefront ||
            AmsPreviewRoute.fromScopedId(id) == null || ids[id] != 1 || titles[identityText(row.title)] != 1 ||
            positions[disc to track] != 1 || row.title.isBlank() || alternateMemberMarker.containsMatchIn(row.title) ||
            row.artistName?.let(::identityText) != credit || (row.artistId != null && row.artistId != artist.id) ||
            (row.albumId != null && row.albumId != release.id) ||
            (row.albumName?.let(::identityText)?.takeIf(String::isNotBlank)?.let { it !in allowedAlbums } == true)
        ) return@mapNotNull null
        val albumFromUrl = appleMusicWebVerifiedStoreUrl(row)
            ?.let { URI(it).path.trim('/').split('/') }?.takeIf { it.getOrNull(1) == "album" }?.last()
        if (albumFromUrl != null && albumFromUrl != release.id) return@mapNotNull null
        val reference = CatalogLibraryTrackReference(
            "apple_music_web", id, row.title, row.artistName.orEmpty(), row.durationMillis?.takeIf { it > 0 },
            com.music.aria.data.catalog.identity.IsrcNormalizer.normalize(row.isrc),
            release.title, track, disc,
        )
        id to AmsRatingAlbumClaim(reference, release.scopedId, folder)
    }.toMap()
    return AmsIndividualReleaseRating(folder, members).takeIf { members.isNotEmpty() }
}

/** There is no member-level fallback when exact evidence exists or a portable observation is ambiguous. */
internal fun AmsIndividualReleaseRating.project(
    references: List<CatalogLibraryTrackReference>,
    exactRows: List<PreparedCatalogRating>,
    aliasRows: List<PreparedCatalogRating>,
    identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>,
    explicit: Set<String>,
): Map<String, Double> = evidence(references, exactRows, aliasRows, identities, explicit)
    .mapValues { it.value.ratingValue }

internal fun AmsIndividualReleaseRating.evidence(
    references: List<CatalogLibraryTrackReference>,
    exactRows: List<PreparedCatalogRating>,
    aliasRows: List<PreparedCatalogRating>,
    identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>,
    explicit: Set<String>,
): Map<String, PreparedCatalogRating> {
    val exact = exactRows.mapTo(hashSetOf()) { it.matchKey }
    val pending = aliasRows.groupBy { it.matchKey }
    return unambiguousAmsRatingReferences(references).mapNotNull { row ->
        val proof = members[row.externalId] ?: return@mapNotNull null
        val member = proof.reference
        if (!amsProvenVisibleMember(proof, row) || member.trackNumber != row.trackNumber ||
            member.discNumber != row.discNumber ||
            (row.albumTitle != null && identityText(row.albumTitle) != identityText(member.albumTitle.orEmpty()))
        ) return@mapNotNull null
        val exactKey = SymfoniumCatalogRatingEvidence.matchKey(member.title, member.artist, member.albumTitle)
        if (exactKey != null && exactKey in exact) return@mapNotNull null
        val identity = identities[row.externalId] ?: return@mapNotNull null
        if (identity.blocksPreparedRating || row.externalId in explicit || identity.recordingId?.let(explicit::contains) == true)
            return@mapNotNull null
        val aliasKey = SymfoniumCatalogRatingEvidence.matchKey(member.title, member.artist, folderTitle)
            ?: return@mapNotNull null
        val note = pending[aliasKey]?.singleOrNull()?.takeIf {
            it.trackNumber == member.trackNumber && (it.discNumber ?: 1) == member.discNumber
        } ?: return@mapNotNull null
        row.externalId to note
    }.toMap()
}
