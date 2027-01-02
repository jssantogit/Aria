package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.music.aria.data.listening.ListeningEventDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Policy callbacks can inspect the application-thread MediaController.
 * Keep persistence on IO, but evaluate every admission on its owner thread. */
internal suspend fun writeMetadataRatingAfterAdmission(
    isCurrent: () -> Boolean,
    persistLabel: () -> Boolean,
    writeRating: suspend () -> Unit,
    admissionDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
): Boolean = withContext(Dispatchers.IO) {
    if (!withContext(admissionDispatcher) { isCurrent() }) return@withContext false
    if (!persistLabel()) return@withContext false
    if (!withContext(admissionDispatcher) { isCurrent() }) return@withContext false
    writeRating()
    true
}

/** One native first-party recording rating editor for trusted MusicBrainz
 * metadata, including recordings without an audio asset. No play capability
 * follows from recording a preference. */
@Composable
internal fun CanonicalMetadataRecordingRatingDialog(recordingId: String, onDismiss: () -> Unit) =
    CanonicalMetadataRecordingRatingDialog(recordingId,onDismiss,null)

@Composable
internal fun CanonicalMetadataRecordingRatingDialog(
    recordingId: String,
    onDismiss: () -> Unit,
    sourceLabel: CatalogMetadataRecordingLabel?,
    isCurrent: () -> Boolean = { true },
    anchorBounds: androidx.compose.ui.unit.IntRect? = null,
    artworkUrl: String? = null,
    hazeState: dev.chrisbanes.haze.HazeState? = null,
) {
    val latestCurrent by rememberUpdatedState(isCurrent)
    if (!isLocalMetadataRecordingId(recordingId) ||
        (com.music.aria.ui.amsSongStorefront(recordingId) != null &&
            (sourceLabel == null || sourceLabel.recordingId != recordingId || !validCatalogMetadataRecordingLabel(sourceLabel)))) return
    val context = LocalContext.current.applicationContext
    val dao = remember(context) { ListeningEventDatabase.get(context).recordingRatingDao() }
    val current by remember(dao, recordingId) { dao.observeCurrent(recordingId) }
        .collectAsState(initial = null)
    CanonicalRatingEditor(
        identity = recordingId,
        rating = current?.ratingValue,
        title = sourceLabel?.takeIf { it.recordingId==recordingId && validCatalogMetadataRecordingLabel(it) }?.title ?: "Avaliar faixa",
        artist = sourceLabel?.takeIf { it.recordingId==recordingId && validCatalogMetadataRecordingLabel(it) }?.artist,
        anchorBounds = anchorBounds,
        artworkUrl = artworkUrl,
        hazeState = hazeState,
        isCurrent = { latestCurrent() },
        onDismiss = onDismiss,
        onFailure = { failure ->
            android.util.Log.w("MetadataRating", "write failed: " + failure.javaClass.simpleName)
        },
        persist = { value ->
            if (!isLocalMetadataRecordingId(recordingId) ||
                (value != 0.0 && !isValidCanonicalEntityRating(value))) false
            else writeMetadataRatingAfterAdmission(
                isCurrent = { latestCurrent() },
                persistLabel = {
                    value == 0.0 || sourceLabel == null ||
                        CatalogMetadataRecordingLabelRepository.get(context).rememberLabel(sourceLabel)
                },
                writeRating = {
                    val now = System.currentTimeMillis()
                    if (value == 0.0) dao.clearRating(recordingId, now)
                    else dao.setRating(recordingId, value, now)
                },
            )
        },
    )
}
