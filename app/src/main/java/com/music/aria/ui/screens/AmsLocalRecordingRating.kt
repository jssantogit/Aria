package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.model.Song
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.playback.AmsPreviewRoute
import com.music.aria.ui.components.LocalCanonicalRatingDisplay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import com.music.aria.diagnostics.Diagnostics
import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.ui.components.RatingDisplay
import com.music.aria.ui.components.visibleStarValues

private fun amsRatingDiagnostic(operationId: String, stage: String, reason: String, values: Map<String, String> = emptyMap()) {
    Diagnostics.event(
        category = DiagnosticCategory.CATALOG,
        name = "ams_local_rating_v1",
        metadata = mapOf("operationId" to operationId, "stage" to stage, "reason" to reason) + values,
    )
}

private fun amsProjectionDiagnostic(projectionRef: String, surface: String, state: String, counts: Map<String, String>) {
    Diagnostics.event(
        category = DiagnosticCategory.CATALOG,
        name = "ams_prepared_rating_projection_v1",
        metadata = mapOf("projectionRef" to projectionRef, "surface" to surface, "state" to state) + counts,
    )
}

internal data class AmsRatingPresentation(
    val recordingIds: Map<String, String> = emptyMap(),
    val preparedByExternalId: Map<String, RatingDisplay> = emptyMap(),
)

/** Source-specific ratings; neither the local nor prepared projection grants playback. */
@Composable
internal fun rememberAmsLocalRecordingIds(
    tracks: List<NativeMetadataTrack>,
    release: AmsPreparedReleaseRating? = null,
): AmsRatingPresentation {
    val references = remember(tracks) { tracks.mapNotNull(::amsDetailRatingReference) }
    return rememberAmsRatingRecordingIds(references, "detail", release)
}

@Composable
internal fun rememberAmsSearchLocalRecordingIds(tracks: List<AppleEditorialTrackSearchRow>): AmsRatingPresentation {
    val references = remember(tracks) { tracks.mapNotNull(::amsSearchRatingReference) }
    return rememberAmsRatingRecordingIds(references, "search")
}

/** Exact source references shared by the production screens and integration tests. */
internal fun amsDetailRatingReference(track: NativeMetadataTrack): CatalogLibraryTrackReference? {
    if (AmsPreviewRoute.fromScopedId(track.key) == null) return null
    val evidence = track.amsRatingEvidence
    return CatalogLibraryTrackReference(
        providerKey = "apple_music_web", externalId = track.key,
        title = track.title, artist = track.credit.orEmpty(), durationMs = track.durationMs,
        isrc = track.recordingIsrc,
        albumTitle = if (evidence == null) track.albumTitle else evidence.albumTitle,
        trackNumber = if (evidence == null) track.trackNumber else evidence.trackNumber,
        discNumber = if (evidence == null) track.discNumber else evidence.discNumber,
    )
}

internal fun amsSearchRatingReference(track: AppleEditorialTrackSearchRow): CatalogLibraryTrackReference? {
    if (AmsPreviewRoute.fromScopedId(track.key) == null) return null
    val evidence = track.amsRatingEvidence
    return CatalogLibraryTrackReference(
        providerKey = "apple_music_web", externalId = track.key,
        title = track.title, artist = track.artistName, durationMs = track.durationMs,
        isrc = track.recordingIsrc,
        albumTitle = if (evidence == null) track.albumTitle else evidence.albumTitle,
        trackNumber = if (evidence == null) track.trackNumber else evidence.trackNumber,
        discNumber = evidence?.discNumber,
    )
}

internal fun unambiguousAmsRatingReferences(references: List<CatalogLibraryTrackReference>) =
    references.groupBy { it.externalId }.values.mapNotNull { it.distinct().singleOrNull() }

private fun <T> Flow<T>.ratingOutcome(): Flow<Result<T>> =
    map { Result.success(it) }.catch { failure ->
        if (failure is kotlinx.coroutines.CancellationException) throw failure
        if (failure !is Exception) throw failure
        emit(Result.failure(failure))
    }

@Composable
private fun rememberAmsRatingRecordingIds(
    references: List<CatalogLibraryTrackReference>,
    surface: String,
    release: AmsPreparedReleaseRating? = null,
): AmsRatingPresentation {
    if (references.isEmpty()) return AmsRatingPresentation()
    val context = LocalContext.current.applicationContext
    val localIdentities = LocalCanonicalRatingDisplay.current.recordingIdBySongKey
    val refs = remember(references) { unambiguousAmsRatingReferences(references) }
    // A re-used provider ID with changed metadata cannot flash the former result.
    return key(context, references, localIdentities, release) {
        val projectionRef = remember { "run_" + UUID.randomUUID().toString().replace("-", "").take(12) }
        val listening = remember(context) { ListeningEventDatabase.get(context) }
        val pendingFlow = remember(listening, refs) {
            PreparedAmsRatingProjection.observe(refs, listening.preparedCatalogRatingDao()::observe).ratingOutcome()
        }
        val fallbackFlow = remember(listening, release, refs) {
            if (release == null) flowOf(null) else combine(
                listening.preparedCatalogReleaseDao().observe(release.lookupKey),
                listening.preparedCatalogReleaseDao().observe(release.exactLookupKey),
                PreparedAmsRatingProjection.observe(refs.map { it.copy(albumTitle = release.folderTitle) },
                    listening.preparedCatalogRatingDao()::observe),
            ) { folders, exactFolders, rows -> Triple(folders, exactFolders, rows) }.ratingOutcome()
        }
        val fallback = fallbackFlow.collectAsStateWithLifecycle(initialValue = null).value
        val explicitFlow = remember(listening) { listening.recordingRatingDao().observeExplicitRatingIds().ratingOutcome() }
        val pending = pendingFlow.collectAsStateWithLifecycle(initialValue = null).value
        val explicit = explicitFlow.collectAsStateWithLifecycle(initialValue = null).value
        val identityOutcome = produceState<Result<Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>>?>(null) {
            try {
                val identity = CatalogLibraryLocalIdentityRepository(CanonicalCatalogDatabase.get(context))
                val resolved = withContext(Dispatchers.IO) { identity.resolveAmsRatingEvidence(refs) }
                value = Result.success(refs.map { it.externalId }.zip(resolved).toMap())
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                value = Result.failure(failure)
            }
        }.value
        val matches = identityOutcome?.getOrNull()
        val preparedRows = pending?.getOrNull()
        val explicitIds = explicit?.getOrNull()
        val projection = remember(references, matches, preparedRows, explicitIds) {
            if (matches == null || preparedRows == null || explicitIds == null) null
            else PreparedAmsRatingProjection.project(references, matches, preparedRows, explicitIds.toSet())
        }
        val aliasRatings = remember(release, references, matches, preparedRows, explicitIds, fallback) {
            val stored = fallback?.getOrNull()
            if (release == null || stored == null || matches == null || preparedRows == null || explicitIds == null)
                emptyMap()
            else release.project(references, stored.first, stored.second, preparedRows, stored.third, matches, explicitIds.toSet())
        }
        val result = remember(matches, projection, aliasRatings) {
            AmsRatingPresentation(
                matches.orEmpty().mapNotNull { (key, identity) -> identity.recordingId?.let { key to it } }.toMap(),
                (aliasRatings + projection?.ratings.orEmpty()).mapValues { (_, score) -> RatingDisplay(localValue = score) },
            )
        }
        val failure = when {
            pending?.isFailure == true -> "prepared_query_failed"
            explicit?.isFailure == true -> "explicit_query_failed"
            identityOutcome?.isFailure == true -> "identity_resolution_failed"
            else -> null
        }
        val counts = projection?.diagnosticCounts().orEmpty() + mapOf(
            "verifiedReleaseAliases" to aliasRatings.size.toString(),
            "releaseAliasFolders" to (fallback?.getOrNull()?.first?.size ?: 0).toString(),
            "releaseAliasReady" to if (fallback != null || release == null) "1" else "0",
        )
        val candidates = preparedRows?.size ?: 0
        val projectedStars = result.preparedByExternalId.values.count { it.visibleStarValues().isNotEmpty() }
        LaunchedEffect(projectionRef) {
            amsProjectionDiagnostic(projectionRef, surface, "projection_started", mapOf(
                "inputRows" to references.size.toString(),
                "distinctReferences" to references.distinctBy { it.externalId }.size.toString(),
            ))
        }
        LaunchedEffect(projectionRef, failure, projection != null, counts, candidates, projectedStars, result.recordingIds.size) {
            if (failure != null || projection != null) {
                amsProjectionDiagnostic(projectionRef, surface, failure ?: "projection_complete", mapOf(
                    "inputRows" to references.size.toString(),
                    "distinctReferences" to references.distinctBy { it.externalId }.size.toString(),
                    "localResolved" to result.recordingIds.size.toString(),
                    "preparedCandidates" to candidates.toString(),
                    "projectedStarRows" to projectedStars.toString(),
                ) + counts)
            }
        }
        result
    }
}

/**
 * Now Playing's shared star renderer reads a Song-keyed snapshot. Shadow only
 * the current preview's visual entry and leave explicit catalog ratings, edit
 * targets, playback and the rest of the queue unchanged.
 */
@Composable
internal fun AmsPreviewRatingPresentation(song: Song, content: @Composable () -> Unit) {
    val snapshot = LocalCanonicalRatingDisplay.current
    val reference = remember(song) {
        val evidence = song.amsPreviewRatingEvidence
        if (!song.isAudioPreview || AmsPreviewRoute.fromScopedId(song.videoId) == null) null
        else CatalogLibraryTrackReference(
            providerKey = "apple_music_web", externalId = song.videoId,
            title = song.title, artist = song.artist, albumTitle = evidence?.albumTitle,
            durationMs = evidence?.recordingDurationMs, isrc = evidence?.recordingIsrc,
            trackNumber = evidence?.trackNumber, discNumber = evidence?.discNumber,
        )
    }
    val projection = rememberAmsRatingRecordingIds(listOfNotNull(reference), "player")
    val inherited = projection.recordingIds[song.videoId]?.let(snapshot.byRecordingId::get)
        ?: projection.preparedByExternalId[song.videoId]
    val displayed = if (inherited != null && song.videoId !in snapshot.bySongKey) {
        snapshot.copy(bySongKey = snapshot.bySongKey + (song.videoId to inherited))
    } else snapshot
    CompositionLocalProvider(LocalCanonicalRatingDisplay provides displayed, content = content)
}

/** Counts aggregate evidence without retaining or logging catalog identifiers. */
internal data class AmsRatingPresentationCounts(
    val references: Int,
    val localResolved: Int,
    val ratingsFound: Int,
    val ratedRows: Int,
    val unratedLocalResolved: Int,
    val unmatched: Int,
)

internal fun amsRatingPresentationCounts(
    references: Int,
    recordingIds: Map<String, String>,
    byRecordingId: Map<String, RatingDisplay>,
): AmsRatingPresentationCounts {
    val resolvedIds = recordingIds.values
    val visible = resolvedIds.count { byRecordingId[it]?.visibleStarValues()?.isNotEmpty() == true }
    val found = visible
    return AmsRatingPresentationCounts(
        references.coerceAtLeast(0), recordingIds.size, found, visible,
        recordingIds.size - found, (references - recordingIds.size).coerceAtLeast(0),
    )
}

internal fun reportAmsRatingPresentation(
    operationId: String,
    references: Int,
    recordingIds: Map<String, String>,
    byRecordingId: Map<String, RatingDisplay>,
) {
    val counts = amsRatingPresentationCounts(references, recordingIds, byRecordingId)
    amsRatingDiagnostic(operationId, "rating_presentation", "complete", mapOf(
        "references" to counts.references.toString(),
        "localResolved" to counts.localResolved.toString(),
        "ratingsFound" to counts.ratingsFound.toString(),
        "ratedRows" to counts.ratedRows.toString(),
        "unratedLocalResolved" to counts.unratedLocalResolved.toString(),
        "unmatched" to counts.unmatched.toString(),
    ))
}
