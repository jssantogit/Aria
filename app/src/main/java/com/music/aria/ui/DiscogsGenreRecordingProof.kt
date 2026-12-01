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

internal fun discogsGenrePositionValid(position: String): Boolean =
    position.matches(Regex("(?:[1-9]|1[0-9]|2[0-4])|[1-8]-(?:[1-9]|1[0-9]|2[0-4])|[A-P](?:[1-9]|1[0-9]|2[0-4])"))

/** Translate only three explicit numbering systems. Never infer a side,
 * disc boundary or subtrack from title similarity. Vinyl media must be
 * corroborated independently on both sides of the edition relation. */
private fun discogsTrackPositions(
    release: DiscogsRecord, mb: MusicBrainzCatalogReleaseDetail,
): List<Pair<Int, Int>>? {
    val positions = release.tracklist.map { it.first }
    if (positions.isEmpty() || positions.size > 24 || positions.distinct().size != positions.size ||
        positions.any { !discogsGenrePositionValid(it) }) return null
    val mapped = when {
        positions.all { it.toIntOrNull() != null } ->
            positions.map { 1 to it.toInt() }
        positions.all { '-' in it } ->
            positions.map { it.substringBefore('-').toInt() to it.substringAfter('-').toInt() }
        positions.all { it.first() in 'A'..'P' } -> {
            if (release.formats.none { it.equals("Vinyl", true) } ||
                mb.editionFormats.isEmpty() ||
                mb.editionFormats.any { !it.contains("Vinyl", ignoreCase = true) }) return null
            val sides = positions.groupBy { it.first() }
            if (sides.keys.toList() != ('A'..sides.keys.last()).toList() ||
                sides.values.any { rows ->
                    rows.map { it.substring(1).toInt() } != (1..rows.size).toList()
                }) return null
            positions.map { p ->
                val side = p.first() - 'A'
                val preceding = if (side % 2 == 1) sides[p.first() - 1]?.size ?: return null else 0
                (side / 2 + 1) to (preceding + p.substring(1).toInt())
            }
        }
        else -> return null
    }
    val groups = mapped.groupBy { it.first }
    if (groups.keys.toList() != (1..groups.keys.last()).toList() ||
        groups.values.any { it.map { p -> p.second } != (1..it.size).toList() }) return null
    // The actual row order must agree as well as the set of positions.
    if (mapped != mapped.sortedWith(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })) return null
    return mapped
}

/** Exact edition linkage plus complete ordered track evidence. A barcode
 * only nominates candidates; the exact Release URL is required. */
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
    if (release.nativeTracklistIncomplete) return emptyList()
    release.nativeTracklist?.let { native ->
        if (native.map { it.position to it.title } != rows ||
            native.any { it.workTitle != null ||
                (it.creditSpecified && identityText(it.artistCredit.orEmpty()) != identityText(artist)) })
            return emptyList()
    }
    val tracks = mb.tracks.sortedWith(compareBy<com.music.aria.data.catalog.metadata.MusicBrainzCatalogTrack> {
        it.mediumNumber
    }.thenBy { it.trackNumber })
    val positions = discogsTrackPositions(release, mb) ?: return emptyList()
    if (rows.size != tracks.size || tracks.map { it.trackMbid }.distinct().size != tracks.size ||
        positions != tracks.map { it.mediumNumber to it.trackNumber }) return emptyList()
    return rows.zip(tracks).map { (row, track) ->
        if (!validMbid(track.trackMbid) || !validMbid(track.recordingMbid) ||
            row.second.isBlank() ||
            identityText(track.title) != identityText(row.second) ||
            identityText(track.recordingTitle.orEmpty()) != identityText(row.second) ||
            identityText(track.artistDisplay.orEmpty()) != identityText(artist) ||
            identityText(track.recordingArtistDisplay.orEmpty()) != identityText(artist))
            return emptyList()
        DiscogsGenreRecordingProof(release.link.id, row.first, track.recordingMbid, row.second, artist)
    }
}
