package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import com.music.aria.diagnostics.Diagnostics
import com.music.aria.diagnostics.DiagnosticCategory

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
    val operationId = UUID.randomUUID().toString()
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
