package com.music.aria.ui

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.metadata.discogs.DiscogsKind
import com.music.aria.data.catalog.metadata.discogs.DiscogsRecord
import java.text.Normalizer
import java.util.Locale

/** Discogs has release-scoped positions, not standalone native song IDs.
 * Keep this identity internal until a release-owned navigation path exists. */
internal data class DiscogsGenreRecordingProof(
    val releaseId: Long,
    val position: String,
    val recordingMbid: String,
    val title: String,
    val artist: String,
)

private fun identityText(value: String) =
    Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
        .replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

private fun validMbid(value: String?) = value?.matches(
    Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
) == true

/** First conservative scope: complete single-medium numeric positions.
 * Vinyl-side numbering, subtracks and compilations need additional proof.
 * A barcode only nominates candidates; the exact Release URL is required. */
internal fun discogsGenreRecordingProof(
    release: DiscogsRecord,
    candidates: List<MusicBrainzCatalogReleaseDetail>,
): List<DiscogsGenreRecordingProof> {
    if (release.link.kind != DiscogsKind.RELEASE || release.link.id <= 0 ||
        release.unofficial || release.title.isBlank()) return emptyList()
    val artist = release.artistNames.singleOrNull()?.takeIf { it.isNotBlank() }
        ?: return emptyList()
    val mb = candidates.filter { release.link.id in it.linkedDiscogsReleaseIds }
        .distinct().singleOrNull() ?: return emptyList()
    if (candidates.filter { it.musicBrainzId == mb.musicBrainzId }.distinct().size != 1 ||
        mb.linkedDiscogsReleaseIds.distinct() != listOf(release.link.id) ||
        !validMbid(mb.musicBrainzId) || !mb.status.equals("Official", true) ||
        mb.isVideoOnlyContent == true || !mb.hasCompleteTracklist ||
        !mb.completeness.countsExplicitAndExact || !mb.completeness.offsetsValid ||
        !mb.completeness.positionsExplicitUnique ||
        identityText(mb.title) != identityText(release.title) ||
        identityText(mb.artistDisplay.orEmpty()) != identityText(artist)) return emptyList()
    val rows = release.tracklist
    val tracks = mb.tracks.sortedBy { it.trackNumber }
    if (rows.isEmpty() || rows.size != tracks.size || rows.size > 24 ||
        tracks.map { it.trackMbid }.distinct().size != tracks.size ||
        rows.map { it.first } != (1..rows.size).map { it.toString() }) return emptyList()
    return rows.zip(tracks).mapIndexed { index, (row, track) ->
        if (track.mediumNumber != 1 || track.trackNumber != index + 1 ||
            !validMbid(track.trackMbid) || !validMbid(track.recordingMbid) ||
            row.second.isBlank() ||
            identityText(track.title) != identityText(row.second) ||
            identityText(track.recordingTitle.orEmpty()) != identityText(row.second) ||
            identityText(track.artistDisplay.orEmpty()) != identityText(artist) ||
            identityText(track.recordingArtistDisplay.orEmpty()) != identityText(artist))
            return emptyList()
        DiscogsGenreRecordingProof(release.link.id, row.first, track.recordingMbid, row.second, artist)
    }
}
