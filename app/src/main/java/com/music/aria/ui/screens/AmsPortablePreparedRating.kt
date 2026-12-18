package com.music.aria.ui.screens

import com.music.aria.data.catalog.identity.IsrcNormalizer
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.listening.PreparedCatalogRating
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence.identityText
import com.music.aria.playback.AmsPreviewRoute

/** Read-only lookup of existing backup evidence for members of one exact native album. */
internal data class AmsPortablePreparedRating(val members: Map<String, Member>) {
    internal data class Member(
        val source: AmsRatingAlbumClaim,
        val preferred: Set<String>,
        val drafts: List<CatalogLibraryTrackReference>,
    )

    val drafts: List<CatalogLibraryTrackReference> get() = members.values.flatMap { it.drafts }

    fun project(
        references: List<CatalogLibraryTrackReference>,
        exactRows: List<PreparedCatalogRating>,
        aliasRows: List<PreparedCatalogRating>,
        identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>,
        explicit: Set<String>,
    ): Map<String, Double> = evidence(references, exactRows, aliasRows, identities, explicit)
        .mapValues { it.value.ratingValue }

    fun evidence(
        references: List<CatalogLibraryTrackReference>,
        exactRows: List<PreparedCatalogRating>,
        aliasRows: List<PreparedCatalogRating>,
        identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>,
        explicit: Set<String>,
    ): Map<String, PreparedCatalogRating> {
        val preferredRows = (exactRows.asSequence() + aliasRows.asSequence()).mapTo(hashSetOf()) { it.matchKey }
        val notes = aliasRows.groupBy { it.matchKey }
        return unambiguousAmsRatingReferences(references).mapNotNull { reference ->
            val member = members[reference.externalId] ?: return@mapNotNull null
            val source = member.source.reference
            if (!amsProvenVisibleMember(member.source, reference) || reference.albumTitle == null ||
                identityText(reference.albumTitle) != identityText(source.albumTitle.orEmpty()) ||
                reference.trackNumber != source.trackNumber || reference.discNumber != source.discNumber ||
                member.preferred.any(preferredRows::contains)) return@mapNotNull null
            val identity = identities[reference.externalId] ?: return@mapNotNull null
            if (identity.blocksPreparedRating || reference.externalId in explicit ||
                identity.recordingId?.let(explicit::contains) == true) return@mapNotNull null
            // Do not choose among different stored spellings or paths, even if their scores agree.
            val candidate = member.drafts.flatMap { it.portableKey()?.let(notes::get).orEmpty() }.singleOrNull()?.takeIf {
                it.trackNumber == source.trackNumber && (it.discNumber ?: 1) == source.discNumber
            } ?: return@mapNotNull null
            reference.externalId to candidate
        }.toMap()
    }
}

private fun CatalogLibraryTrackReference.portableKey() =
    SymfoniumCatalogRatingEvidence.matchKey(title, artist, albumTitle)

// Bounded variants of the observed filesystem spellings, not punctuation stripping.
internal fun portableSpellings(text: String): Set<String> {
    val pathSafe = text.map { if (it in "<>/:") '_' else it }.joinToString("")
    return setOf(text, pathSafe, pathSafe.replace('’', '\''))
}

private val explicitFeaturedGuest = Regex("""^.+ \(feat\. ([\p{L}\p{M}\p{N} .’'-]{1,80})\)$""", RegexOption.IGNORE_CASE)
private val typedSingle = Regex("""^.+ - Single$""", RegexOption.IGNORE_CASE)

internal fun verifiedAmsPortablePreparedRating(
    album: AppleMusicWebAlbum,
    complete: Boolean,
): AmsPortablePreparedRating? {
    val release = album.identity
    val tracks = album.tracks
    if (!complete || album.possiblyTruncated || release.kind != AppleMusicWebKind.ALBUM ||
        release.isCompilation == true || release.trackCount != tracks.size || tracks.size !in 1..250 ||
        alternateMemberMarker.containsMatchIn(release.title)) return null
    val owner = album.artists.distinct().singleOrNull { it.kind == AppleMusicWebKind.ARTIST }
        ?.takeIf { it.storefront == release.storefront && it.id.matches(Regex("[1-9][0-9]{0,11}")) }
        ?: return null
    val primary = identityText(owner.title)
    if (primary.isBlank() || release.artistName?.let(::identityText) != primary ||
        (release.artistId != null && release.artistId != owner.id)) return null

    val folder = amsPlainFolderTitle(release.title, owner.title, release.isSingle)
    val albumNames = setOfNotNull(release.title, folder)
    val acceptedAlbumNames = albumNames.mapTo(hashSetOf(), ::identityText)
    val albumSpellings = albumNames.flatMap(::portableSpellings).toSet()
    val ids = tracks.groupingBy { it.scopedId }.eachCount()
    val positions = tracks.groupingBy { it.discNumber to it.trackNumber }.eachCount()
    val titles = tracks.groupingBy { identityText(it.title) }.eachCount()

    val members = tracks.mapNotNull { track ->
        val id = track.scopedId
        val disc = track.discNumber?.takeIf { it > 0 } ?: return@mapNotNull null
        val position = track.trackNumber?.takeIf { it > 0 } ?: return@mapNotNull null
        val credit = track.artistName?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val normalizedCredit = identityText(credit)
        if (track.kind != AppleMusicWebKind.SONG || track.storefront != release.storefront ||
            AmsPreviewRoute.fromScopedId(id) == null || ids[id] != 1 || positions[disc to position] != 1 ||
            titles[identityText(track.title)] != 1 || alternateMemberMarker.containsMatchIn(track.title) ||
            (track.artistId != null && track.artistId != owner.id) ||
            (track.albumId != null && track.albumId != release.id) ||
            (track.albumName?.let(::identityText)?.takeIf(String::isNotBlank)?.let { it !in acceptedAlbumNames } == true)
        ) return@mapNotNull null
        val url = appleMusicWebVerifiedStoreUrl(track)
        val parent = provenAmsRatingAlbumRoute(id,
            track.albumId?.let { "apple_music_web:${track.storefront}:album:$it" }, url)
        if ((parent != null && parent != release.scopedId) ||
            (url != null && "/album/" in url && parent == null)) return@mapNotNull null
        // Only the whole first credit may corroborate the verified album artist.
        val soloOrPrimary = normalizedCredit == primary
        val primaryCollaboration = normalizedCredit.startsWith("$primary, ") &&
            normalizedCredit.removePrefix("$primary, ").isNotBlank()
        if (!soloOrPrimary && !primaryCollaboration) return@mapNotNull null

        val source = CatalogLibraryTrackReference("apple_music_web", id, track.title, credit,
            track.durationMillis, IsrcNormalizer.normalize(track.isrc), release.title, position, disc)
        if (source.portableKey() == null) return@mapNotNull null
        val standard = albumNames.mapNotNullTo(hashSetOf()) { source.copy(albumTitle = it).portableKey() }
        val backupCredits = linkedSetOf(credit)
        if (primaryCollaboration) backupCredits += owner.title
        // Only a typed singleton and its exact native membership can translate
        // the explicit terminal featured credit. Never remove it from the title.
        if (soloOrPrimary && tracks.size == 1 && disc == 1 && position == 1 && release.isSingle != false &&
            typedSingle.matches(release.title.trim()) && folder?.let(::identityText) == identityText(track.title)) {
            explicitFeaturedGuest.matchEntire(track.title.trim())?.groupValues?.get(1)?.trim()
                ?.takeIf { it.isNotBlank() && identityText(it) != primary }
                ?.let { backupCredits += "${owner.title}, $it" }
        }
        val pathSpellings = portableSpellings(source.title)
        val drafts = albumSpellings.flatMap { albumName ->
            pathSpellings.flatMap { title ->
                backupCredits.map { artist -> source.copy(title = title, artist = artist, albumTitle = albumName) }
            }
        }.mapNotNull { draft -> draft.portableKey()?.let { it to draft } }
            .distinctBy { it.first }.filterNot { it.first in standard }.map { it.second }
        id to AmsPortablePreparedRating.Member(
            AmsRatingAlbumClaim(source, release.scopedId, release.title), standard, drafts,
        )
    }.toMap()
    val competing = members.values.flatMap { member ->
        (member.preferred + member.drafts.mapNotNull { it.portableKey() }).map { it to member.source.reference.externalId }
    }.groupBy({ it.first }, { it.second }).filterValues { it.distinct().size > 1 }.keys
    return AmsPortablePreparedRating(members.mapValues { (_, member) ->
        member.copy(drafts = member.drafts.filterNot { it.portableKey()?.let(competing::contains) == true })
    }.filterValues { it.drafts.isNotEmpty() }).takeIf { it.members.isNotEmpty() }
}
