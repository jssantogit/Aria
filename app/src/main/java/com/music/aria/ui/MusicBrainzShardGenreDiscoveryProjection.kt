package com.music.aria.ui

import com.music.aria.data.catalog.metadata.MusicBrainzCompactShardDescriptor
import com.music.aria.data.catalog.metadata.MusicBrainzManifestFloor
import com.music.aria.data.catalog.metadata.MusicBrainzShardResolution
import com.music.aria.data.catalog.metadata.MusicBrainzShardResolutionStatus
import com.music.aria.data.catalog.metadata.MusicBrainzSignedShardSessionResult
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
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
            durationMs = verified.recordingDurationMs,
            recordingIsrc = verified.recordingIsrc,
            // Exact Official audio edition already proved by the live shard
            // adapter. Retain the target, not a URL or an artwork grant.
            coverReleaseMbid = verified.officialAudioRelease
                .takeUnless { it == java.util.UUID(0L, 0L) }?.toString(),
        )
    }
    return admittedMusicBrainzGenreDiscoveryProofs(rows)
}

/**
 * Build the existing community shelf without applying a second text-credit
 * diversity pass. The shard resolver already used canonical artist MBIDs
 * within signed vote tiers; presentation must not reorder those tiers again.
 */
internal fun musicBrainzShardCommunityShelf(
    resolution: MusicBrainzShardResolution,
    existing: List<HomeShelf>,
    visibleRecordingMbids: Set<String>,
    route: String = "",
): HomeShelf? {
    val trace = CatalogDecisionTrace.begin(com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ,
        CatalogEditorialSurface.GENRE, "index_community_projection")
    val existingRoutes = genreVisibleSongRoutes(existing)
    val admitted = ariaIndexV2AdmitRows(route, musicBrainzShardGenreDiscoveryRows(resolution), currentAriaIndexV2Promotion())
    val projected = admitted.mapNotNull { row ->
        musicBrainzGenreDiscoveryCard(row)?.let { GenreDiscoveryCard(row.musicBrainzId, it) }
    }
    val novel = projected.filter { candidate ->
        candidate.recordingMbid !in visibleRecordingMbids &&
            candidate.card.browseId !in existingRoutes
    }
    val distinct = novel.distinctBy { it.recordingMbid }
    val cards = distinct.take(12).map { it.card }
    trace?.event("supplement", "index_community_cards", resolution.candidates.size, cards.size,
        counts = mapOf("count_projected" to projected.size, "count_alreadyVisible" to (projected.size - novel.size),
            "count_distinct" to distinct.size))
    if (cards.isEmpty()) return null
    return HomeShelf(
        GENRE_COMMUNITY_DISCOVERY_HEADING,
        cards,
        catalogRole = CatalogShelfRole.GENRE_COMMUNITY_SONGS,
    )
}

/**
 * Recheck the current persisted floor, authorization and two independent
 * clocks before exposing a completed live lookup to Compose. The dump may be
 * several days old; the live recording proof must remain much shorter-lived.
 */
internal fun currentMusicBrainzShardResolution(
    session: MusicBrainzSignedShardSessionResult,
    currentFloor: MusicBrainzManifestFloor?,
    nowEpochSeconds: Long,
    maxSnapshotAgeSeconds: Long,
    maxLiveProofAgeSeconds: Long,
    authorized: Boolean,
): MusicBrainzShardResolution? {
    val resolved = session as? MusicBrainzSignedShardSessionResult.Resolved ?: return null
    val floor = resolved.floor
    val proofStartedAt = resolved.proofStartedAtEpochSeconds
    val resolvedAt = resolved.resolvedAtEpochSeconds
    if (!authorized || currentFloor != floor ||
        resolved.descriptor.snapshotEpochSeconds != floor.snapshotEpochSeconds || nowEpochSeconds < 0L ||
        maxSnapshotAgeSeconds < 0L || maxLiveProofAgeSeconds < 0L ||
        floor.snapshotEpochSeconds < 0L || proofStartedAt < floor.snapshotEpochSeconds ||
        proofStartedAt > resolvedAt || resolvedAt > nowEpochSeconds ||
        floor.snapshotEpochSeconds > nowEpochSeconds
    ) return null
    if (nowEpochSeconds - floor.snapshotEpochSeconds > maxSnapshotAgeSeconds ||
        resolved.result.status in setOf(
            MusicBrainzShardResolutionStatus.NOT_AUTHORIZED,
            MusicBrainzShardResolutionStatus.STALE_OR_FUTURE,
        )
    ) return null
    // Expire each accepted proof independently. A fresh final candidate must
    // not be hidden by earlier unavailable/rejected attempts, while an early
    // candidate cannot borrow freshness from later lookups.
    val freshCandidates = resolved.result.candidates.filter { candidate ->
        val observedAt = candidate.observedAtEpochSeconds
        observedAt >= proofStartedAt && observedAt <= resolvedAt &&
            observedAt <= nowEpochSeconds &&
            nowEpochSeconds - observedAt <= maxLiveProofAgeSeconds
    }
    return resolved.result.copy(candidates = freshCandidates)
}

internal fun musicBrainzShardGenreDiscoveryRows(
    session: MusicBrainzSignedShardSessionResult,
    currentFloor: MusicBrainzManifestFloor?,
    nowEpochSeconds: Long,
    maxSnapshotAgeSeconds: Long,
    maxLiveProofAgeSeconds: Long,
    authorized: Boolean,
): List<CanonicalCatalogSearchRow> = currentMusicBrainzShardResolution(
    session, currentFloor, nowEpochSeconds, maxSnapshotAgeSeconds, maxLiveProofAgeSeconds, authorized,
)?.let(::musicBrainzShardGenreDiscoveryRows).orEmpty()

internal fun musicBrainzShardCommunityShelf(
    session: MusicBrainzSignedShardSessionResult,
    currentFloor: MusicBrainzManifestFloor?,
    nowEpochSeconds: Long,
    maxSnapshotAgeSeconds: Long,
    maxLiveProofAgeSeconds: Long,
    authorized: Boolean,
    existing: List<HomeShelf>,
    visibleRecordingMbids: Set<String>,
    route: String = "",
): HomeShelf? = currentMusicBrainzShardResolution(
    session, currentFloor, nowEpochSeconds, maxSnapshotAgeSeconds, maxLiveProofAgeSeconds, authorized,
)?.let { musicBrainzShardCommunityShelf(it, existing, visibleRecordingMbids, route) }

/** Distinct research-only request identity for a signed index, not a Last.fm snapshot. */
internal data class MusicBrainzIndexGenreDiscoveryRequest(
    val route: String,
    val generation: Long,
    val descriptor: MusicBrainzCompactShardDescriptor,
)

internal data class MusicBrainzIndexGenreDiscoverySession(
    val request: MusicBrainzIndexGenreDiscoveryRequest,
    val signed: MusicBrainzSignedShardSessionResult,
)

/**
 * Reject a response for an old route, request generation or signed shard even
 * if the entire bundle shares a current manifest floor. The caller must obtain
 * the active request from trusted taxonomy and recheck its actual provider
 * lease around publication and actions. This pure seam is not a runtime grant.
 */
internal fun currentMusicBrainzIndexGenreDiscoveryResolution(
    session: MusicBrainzIndexGenreDiscoverySession,
    activeRequest: MusicBrainzIndexGenreDiscoveryRequest?,
    currentFloor: MusicBrainzManifestFloor?,
    nowEpochSeconds: Long,
    maxSnapshotAgeSeconds: Long,
    maxLiveProofAgeSeconds: Long,
    authorized: Boolean,
): MusicBrainzShardResolution? {
    val request = session.request
    if (activeRequest != request || request.route.isBlank() || request.generation < 0L)
        return null
    val signed = session.signed as? MusicBrainzSignedShardSessionResult.Resolved ?: return null
    if (signed.descriptor != request.descriptor) return null
    return currentMusicBrainzShardResolution(
        signed, currentFloor, nowEpochSeconds, maxSnapshotAgeSeconds, maxLiveProofAgeSeconds, authorized,
    )
}
