package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence.PlaylistHint
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence.identityText
import com.music.aria.playback.AmsPreviewRoute

/** Search terms never carry a track, score, path, or URI. Send only with prior explicit consent. */
internal fun PlaylistHint.amsReleaseSearchTerm(): String? =
    "${artist.trim()} ${album.trim()}".takeIf {
        artist.isNotBlank() && album.isNotBlank() && it.length <= 120 && it.none(Char::isISOControl) &&
            !alternateMemberMarker.containsMatchIn(album)
    }

/** Search only supplies a candidate identity. It does not bind any recording. */
internal fun PlaylistHint.amsReleaseCandidate(row: AppleMusicWebItem, market: String): Boolean {
    if (row.kind != AppleMusicWebKind.ALBUM || row.storefront != market || row.isCompilation == true ||
        !row.id.matches(Regex("[1-9][0-9]{0,11}")) || alternateMemberMarker.containsMatchIn(row.title)) return false
    val owner = row.artistName ?: return false
    if (identityText(owner) != identityText(artist)) return false
    val names = setOfNotNull(row.title, amsPlainFolderTitle(row.title, owner, row.isSingle))
    return names.any { spelling -> portableSpellings(spelling).any { identityText(it) == identityText(album) } }
}

/** Verify membership before persisting provider-owned catalog metadata. Never creates rating aliases. */
internal fun PlaylistHint.provesAmsRelease(candidate: AppleMusicWebItem, album: AppleMusicWebAlbum): Boolean {
    val release = album.identity
    if (!amsReleaseCandidate(candidate, release.storefront) || release.scopedId != candidate.scopedId ||
        !amsReleaseCandidate(release, release.storefront) ||
        (candidate.artistId != null && release.artistId != null && candidate.artistId != release.artistId) ||
        album.possiblyTruncated || release.trackCount != album.tracks.size || album.tracks.size !in 1..250) return false
    val owner = album.artists.distinct().singleOrNull()?.takeIf {
        it.kind == AppleMusicWebKind.ARTIST && it.storefront == release.storefront &&
            it.id.matches(Regex("[1-9][0-9]{0,11}")) && identityText(it.title) == identityText(artist) &&
            (release.artistId == null || release.artistId == it.id) &&
            (candidate.artistId == null || candidate.artistId == it.id)
    } ?: return false
    val native = album.tracks
    if (native.distinctBy { it.scopedId }.size != native.size || native.any {
            it.kind != AppleMusicWebKind.SONG || it.storefront != release.storefront ||
                AmsPreviewRoute.fromScopedId(it.scopedId) == null ||
                (it.albumId != null && it.albumId != release.id) ||
                !consistentSongAlbumUrl(it, release)
        }) return false
    val positions = native.map {
        SymfoniumCatalogRatingEvidence.TrackPosition(it.title, it.discNumber ?: return false, it.trackNumber ?: return false)
    }
    if (SymfoniumCatalogRatingEvidence.releaseKey(owner.title, release.title, positions) == null) return false
    if (tracks.isEmpty() || tracks.size > native.size ||
        (tracks.size == 1 && native.size > 1) ||
        tracks.distinctBy { it.disc to it.track }.size != tracks.size) return false
    val byPosition = native.associateBy { it.discNumber to it.trackNumber }
    val titles = native.groupingBy { identityText(it.title) }.eachCount()
    val spellingCounts = native.flatMap { row -> portableSpellings(row.title).map(::identityText).distinct() }
        .groupingBy { it }.eachCount()
    return tracks.all { hint ->
        val member = byPosition[hint.disc to hint.track] ?: return@all false
        val credit = member.artistName?.let(::identityText) ?: return@all false
        val primary = identityText(owner.title)
        (credit == primary || credit.startsWith("$primary, ") && credit.removePrefix("$primary, ").isNotBlank()) &&
            (member.artistId == null || member.artistId == owner.id) &&
            !alternateMemberMarker.containsMatchIn(member.title) && titles[identityText(member.title)] == 1 &&
            spellingCounts[identityText(hint.title)] == 1 &&
            portableSpellings(member.title).any { identityText(it) == identityText(hint.title) }
    }
}

private fun consistentSongAlbumUrl(track: AppleMusicWebItem, release: AppleMusicWebItem): Boolean {
    val url = appleMusicWebVerifiedStoreUrl(track) ?: return track.storeUrl.isNullOrBlank()
    return "/album/" !in url || provenAmsRatingAlbumRoute(track.scopedId, release.scopedId, url) == release.scopedId
}
