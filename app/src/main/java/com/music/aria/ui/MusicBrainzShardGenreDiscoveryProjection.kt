package com.music.aria.ui

import com.music.aria.data.catalog.metadata.MusicBrainzShardResolution
import com.music.aria.data.catalog.metadata.MusicBrainzShardResolutionStatus
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind

/**
 * Presentation bridge for the verified MusicBrainz shard result. The resolver
 * has already preserved snapshot vote tiers and revalidated current recording
 * identity, exact tag and official audio membership. Keep this signal separate
 * from Last.fm tag rank and ListenBrainz listening popularity.
 *
 * Rows carry no playback grant or artwork entitlement; the existing canonical
 * selection path must revalidate the recording before any action.
 */
internal fun musicBrainzShardGenreDiscoveryRows(
    resolution: MusicBrainzShardResolution,
): List<CanonicalCatalogSearchRow> {
    if (resolution.status in setOf(
            MusicBrainzShardResolutionStatus.NOT_AUTHORIZED,
            MusicBrainzShardResolutionStatus.STALE_OR_FUTURE,
        )) return emptyList()
    val rows = resolution.candidates.map { verified ->
        CanonicalCatalogSearchRow(
            musicBrainzId = verified.candidate.recordingMbid.toString(),
            kind = CanonicalSearchKind.RECORDING,
            title = verified.title,
            subtitle = verified.artistDisplay,
            artworkUri = null,
        )
    }
    return admittedMusicBrainzGenreDiscoveryProofs(rows)
}
