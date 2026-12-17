package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.model.Song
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

/** Displays a local rating on an AMS track only with an unambiguous canonical Recording. */
@Composable
internal fun rememberAmsLocalRecordingIds(tracks: List<NativeMetadataTrack>): Map<String, String> {
    val references = remember(tracks) {
        tracks.map { track -> CatalogLibraryTrackReference(
            providerKey = "apple_music_web", externalId = track.key,
            title = track.title, artist = track.credit.orEmpty(), durationMs = track.durationMs,
            isrc = track.recordingIsrc, albumTitle = track.albumTitle, trackNumber = track.trackNumber,
        ) }
    }
    return rememberAmsRatingRecordingIds(references, "identity", "presentation")
}

@Composable
internal fun rememberAmsSearchLocalRecordingIds(tracks: List<AppleEditorialTrackSearchRow>): Map<String, String> {
    val references = remember(tracks) {
        tracks.map { track -> CatalogLibraryTrackReference(
            providerKey = "apple_music_web", externalId = track.key,
            title = track.title, artist = track.artistName, durationMs = track.durationMs,
            isrc = track.recordingIsrc,
            albumTitle = track.amsRatingEvidence?.albumTitle,
            trackNumber = track.amsRatingEvidence?.trackNumber,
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
): Map<String, String> {
    val context = LocalContext.current.applicationContext
    val localIdentities = LocalCanonicalRatingDisplay.current.recordingIdBySongKey
    // Starting a new composition group clears the previous asynchronous map
    // immediately. A re-used provider ID with changed metadata cannot flash
    // the previous track's local rating while the resolver is running.
    return key(context, references, localIdentities) {
        produceState<Map<String, String>>(emptyMap()) {
            if (references.isEmpty()) return@produceState
            val operationId = UUID.randomUUID().toString()
            try {
                val refs = unambiguousAmsRatingReferences(references)
                val identity = CatalogLibraryLocalIdentityRepository(CanonicalCatalogDatabase.get(context)) { reason ->
                    amsRatingDiagnostic(operationId, identityStage, reason)
                }
                val resolved = withContext(Dispatchers.IO) { identity.resolveAmsRatingCollection(refs) }
                value = resolved.mapIndexedNotNull { index, id -> id?.let { refs[index].externalId to it } }.toMap()
                amsRatingDiagnostic(operationId, presentationStage, "resolved", mapOf(
                    "references" to references.size.toString(),
                    "localResolved" to value.size.toString(),
                    "unmatched" to (references.size - value.size).toString(),
                    "ambiguousExternalIds" to (references.map { it.externalId }.distinct().size - refs.size).toString(),
                ))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                amsRatingDiagnostic(operationId, presentationStage, "failed", mapOf("error" to failure.javaClass.simpleName))
            }
        }.value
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
            durationMs = evidence.recordingDurationMs, isrc = evidence.recordingIsrc, trackNumber = evidence.trackNumber,
        )
    }
    val match = rememberAmsRatingRecordingIds(listOfNotNull(reference), "player_identity", "player_presentation")[song.videoId]
    val inherited = match?.let(snapshot.byRecordingId::get)?.localValue
    val displayed = if (inherited != null && song.videoId !in snapshot.bySongKey) {
        snapshot.copy(bySongKey = snapshot.bySongKey + (song.videoId to RatingDisplay(localValue = inherited)))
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
