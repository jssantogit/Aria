package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.music.aria.data.catalog.CanonicalCatalogDatabase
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

/** Displays a local rating on an AMS track only when the existing local-first
 * playback identity resolver returns one unambiguous canonical Recording. */
@Composable
internal fun rememberAmsLocalRecordingIds(tracks: List<NativeMetadataTrack>): Map<String, String> {
    val context = LocalContext.current.applicationContext
    val operationId = remember(tracks) { UUID.randomUUID().toString() }
    val state = produceState<Map<String, String>>(emptyMap(), context, tracks) {
        try {
            val identity = CatalogLibraryLocalIdentityRepository(CanonicalCatalogDatabase.get(context)) { reason ->
                amsRatingDiagnostic(operationId, "identity", reason)
            }
            val refs = tracks.map { track -> CatalogLibraryTrackReference(
                providerKey = "apple_music_web", externalId = track.key,
                title = track.title, artist = track.credit.orEmpty(), durationMs = track.durationMs,
                isrc = track.recordingIsrc, albumTitle = track.albumTitle,
            ) }
            val resolved = withContext(Dispatchers.IO) { identity.resolveCollection(refs) }
            value = resolved.mapIndexedNotNull { index, id -> id?.let { refs[index].externalId to it } }.toMap()
            amsRatingDiagnostic(operationId, "presentation", "resolved", mapOf("references" to refs.size.toString(), "localResolved" to value.size.toString(), "unmatched" to (refs.size - value.size).toString()))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            amsRatingDiagnostic(operationId, "presentation", "failed", mapOf("error" to failure.javaClass.simpleName))
            value = emptyMap()
        }
    }
    return state.value
}

@Composable
internal fun rememberAmsSearchLocalRecordingIds(tracks: List<AppleEditorialTrackSearchRow>): Map<String, String> {
    val context = LocalContext.current.applicationContext
    val operationId = remember(tracks) { UUID.randomUUID().toString() }
    val state = produceState<Map<String, String>>(emptyMap(), context, tracks) {
        try {
            val identity = CatalogLibraryLocalIdentityRepository(CanonicalCatalogDatabase.get(context)) { reason ->
                amsRatingDiagnostic(operationId, "search_identity", reason)
            }
            val refs = tracks.map { track -> CatalogLibraryTrackReference(
                providerKey = "apple_music_web", externalId = track.key,
                title = track.title, artist = track.artistName, durationMs = track.durationMs,
                isrc = track.recordingIsrc, albumTitle = track.albumTitle,
            ) }
            val resolved = withContext(Dispatchers.IO) { identity.resolveCollection(refs) }
            value = resolved.mapIndexedNotNull { index, id -> id?.let { refs[index].externalId to it } }.toMap()
            amsRatingDiagnostic(operationId, "search_presentation", "resolved", mapOf("references" to refs.size.toString(), "localResolved" to value.size.toString(), "unmatched" to (refs.size - value.size).toString()))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            amsRatingDiagnostic(operationId, "search_presentation", "failed", mapOf("error" to failure.javaClass.simpleName))
            value = emptyMap()
        }
    }
    return state.value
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
    val found = resolvedIds.count { byRecordingId[it] != null }
    val visible = resolvedIds.count { byRecordingId[it]?.visibleStarValues()?.isNotEmpty() == true }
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
