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

internal data class AmsRatingPresentation(
    val recordingIds: Map<String, String> = emptyMap(),
    val preparedByExternalId: Map<String, RatingDisplay> = emptyMap(),
)

/** Source-specific ratings; neither the local nor prepared projection grants playback. */
@Composable
internal fun rememberAmsLocalRecordingIds(tracks: List<NativeMetadataTrack>): AmsRatingPresentation {
    val references = remember(tracks) {
        tracks.map { track -> CatalogLibraryTrackReference(
            providerKey = "apple_music_web", externalId = track.key,
            title = track.title, artist = track.credit.orEmpty(), durationMs = track.durationMs,
            isrc = track.recordingIsrc, albumTitle = track.albumTitle,
            trackNumber = track.trackNumber, discNumber = track.discNumber,
        ) }
    }
    return rememberAmsRatingRecordingIds(references, "identity", "presentation")
}

@Composable
internal fun rememberAmsSearchLocalRecordingIds(tracks: List<AppleEditorialTrackSearchRow>): AmsRatingPresentation {
    val references = remember(tracks) {
        tracks.map { track -> CatalogLibraryTrackReference(
            providerKey = "apple_music_web", externalId = track.key,
            title = track.title, artist = track.artistName, durationMs = track.durationMs,
            isrc = track.recordingIsrc,
            albumTitle = track.amsRatingEvidence?.albumTitle,
            trackNumber = track.amsRatingEvidence?.trackNumber,
            discNumber = track.amsRatingEvidence?.discNumber,
        ) }
    }
    return rememberAmsRatingRecordingIds(references, "search_identity", "search_presentation")
}

internal fun unambiguousAmsRatingReferences(references: List<CatalogLibraryTrackReference>) =
    references.groupBy { it.externalId }.values.mapNotNull { it.distinct().singleOrNull() }

@Composable
private fun rememberAmsRatingRecordingIds(
    references: List<CatalogLibraryTrackReference>,
    identityStage: String,
    presentationStage: String,
): AmsRatingPresentation {
    if (references.isEmpty()) return AmsRatingPresentation()
    val context = LocalContext.current.applicationContext
    val localIdentities = LocalCanonicalRatingDisplay.current.recordingIdBySongKey
    val refs = remember(references) { unambiguousAmsRatingReferences(references) }
    // A re-used provider ID with changed metadata cannot flash the former
    // result while its new evidence is being checked.
    return key(context, refs, localIdentities) {
        val operationId = remember { UUID.randomUUID().toString() }
        val listening = remember(context) { ListeningEventDatabase.get(context) }
        val pendingFlow = remember(listening, refs) {
            PreparedAmsRatingProjection.observe(refs, listening.preparedCatalogRatingDao()::observe)
        }
        val explicitFlow = remember(listening) { listening.recordingRatingDao().observeExplicitRatingIds() }
        val pending = pendingFlow.collectAsStateWithLifecycle(initialValue = emptyList()).value
        val explicit: List<String>? = explicitFlow.collectAsStateWithLifecycle(initialValue = null).value
        val matches = produceState<Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>>(emptyMap()) {
            try {
                val identity = CatalogLibraryLocalIdentityRepository(CanonicalCatalogDatabase.get(context)) { reason ->
                    amsRatingDiagnostic(operationId, identityStage, reason)
                }
                val resolved = withContext(Dispatchers.IO) { identity.resolveAmsRatingEvidence(refs) }
                value = refs.map { it.externalId }.zip(resolved).toMap()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                amsRatingDiagnostic(operationId, presentationStage, "failed", mapOf("error" to failure.javaClass.simpleName))
            }
        }.value
        val catalog = remember(refs, matches, pending, explicit) {
            if (explicit == null) PreparedAmsRatingProjection.Projection(emptyMap(), 0)
            else PreparedAmsRatingProjection.project(refs, matches, pending, explicit.toSet())
        }
        val result = remember(matches, catalog) {
            AmsRatingPresentation(
                matches.mapNotNull { (key, identity) -> identity.recordingId?.let { key to it } }.toMap(),
                catalog.ratings.mapValues { (_, score) -> RatingDisplay(localValue = score) },
            )
        }
        LaunchedEffect(operationId, result, catalog.ambiguous, pending.size) {
            amsRatingDiagnostic(operationId, presentationStage, "resolved", mapOf(
                "references" to references.size.toString(),
                "localResolved" to result.recordingIds.size.toString(),
                "preparedCandidates" to pending.size.toString(),
                "preparedMatches" to result.preparedByExternalId.size.toString(),
                "preparedAmbiguous" to catalog.ambiguous.toString(),
            ))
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
        if (evidence == null || !song.isAudioPreview || AmsPreviewRoute.fromScopedId(song.videoId) == null) null
        else CatalogLibraryTrackReference(
            providerKey = "apple_music_web", externalId = song.videoId,
            title = song.title, artist = song.artist, albumTitle = evidence.albumTitle,
            durationMs = evidence.recordingDurationMs, isrc = evidence.recordingIsrc,
            trackNumber = evidence.trackNumber, discNumber = evidence.discNumber,
        )
    }
    val projection = rememberAmsRatingRecordingIds(listOfNotNull(reference), "player_identity", "player_presentation")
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
