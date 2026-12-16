package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

private val amsRatingLogBudget = AtomicInteger(0)
private fun amsRatingLog(message: String, warning: Boolean = false) {
    if (amsRatingLogBudget.getAndIncrement() >= 100) return
    if (warning) android.util.Log.w("AmsRating", message) else android.util.Log.i("AmsRating", message)
}

/** Displays a local rating on an AMS track only when the existing local-first
 * playback identity resolver returns one unambiguous canonical Recording. */
@Composable
internal fun rememberAmsLocalRecordingIds(tracks: List<NativeMetadataTrack>): Map<String, String> {
    val context = LocalContext.current.applicationContext
    val state = produceState<Map<String, String>>(emptyMap(), context, tracks) {
        try {
            val identity = CatalogLibraryLocalIdentityRepository(CanonicalCatalogDatabase.get(context)) { reason ->
                amsRatingLog("phase=identity reason=$reason")
            }
            val refs = tracks.map { track -> CatalogLibraryTrackReference(
                providerKey = "apple_music_web", externalId = track.key,
                title = track.title, artist = track.credit.orEmpty(), durationMs = track.durationMs,
                isrc = track.recordingIsrc, albumTitle = track.albumTitle,
            ) }
            val resolved = withContext(Dispatchers.IO) { identity.resolveCollection(refs) }
            value = resolved.mapIndexedNotNull { index, id -> id?.let { refs[index].externalId to it } }.toMap()
            amsRatingLog("phase=lookup references=${refs.size} localResolved=${value.size} unmatched=${refs.size - value.size}")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            amsRatingLog("phase=lookup reason=failed error=${failure.javaClass.simpleName}", warning = true)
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
                amsRatingLog("phase=search_identity reason=$reason")
            }
            val refs = tracks.map { track -> CatalogLibraryTrackReference(
                providerKey = "apple_music_web", externalId = track.key,
                title = track.title, artist = track.artistName, durationMs = track.durationMs,
                isrc = track.recordingIsrc, albumTitle = track.albumTitle,
            ) }
            val resolved = withContext(Dispatchers.IO) { identity.resolveCollection(refs) }
            value = resolved.mapIndexedNotNull { index, id -> id?.let { refs[index].externalId to it } }.toMap()
            amsRatingLog("phase=search_lookup references=${refs.size} localResolved=${value.size} unmatched=${refs.size - value.size}")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            amsRatingLog("phase=search_lookup reason=failed error=${failure.javaClass.simpleName}", warning = true)
            value = emptyMap()
        }
    }
    return state.value
}
