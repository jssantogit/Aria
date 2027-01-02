package com.music.aria.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import com.music.aria.ui.components.PAGE_GUTTER
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.music.aria.ui.icons.PlaylistEditorIcons
import androidx.compose.ui.unit.dp
import androidx.room.InvalidationTracker
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLibraryAvailabilityReaders
import com.music.aria.sharedui.resources.Res
import com.music.aria.sharedui.resources.rediscovery_close
import com.music.aria.sharedui.resources.rediscovery_loading
import com.music.aria.sharedui.resources.rediscovery_title
import com.music.aria.sharedui.resources.rediscovery_unavailable
import com.music.aria.sharedui.resources.canonical_metadata_only
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/** Only RecordingId can identify this destination; no provider ID or playback action. */
internal sealed interface CanonicalRediscoveryRecordingState {
    data object Loading : CanonicalRediscoveryRecordingState
    data object Unavailable : CanonicalRediscoveryRecordingState
    data class Ready(
        val recordingId: String,
        val title: String,
        val artistDisplay: String,
    ) : CanonicalRediscoveryRecordingState

    /** Public metadata identity only. No local RecordingId, feedback or audio claim. */
    data class MetadataOnly(
        val recordingMbid: String,
        val title: String,
        val artistDisplay: String,
    ) : CanonicalRediscoveryRecordingState
}

/** Use the app's native vector and 40dp circle, not Material's back button. */
@Composable
internal fun RediscoveryBackAction(label: String, onClick: () -> Unit) {
    Box(Modifier.size(40.dp).testTag("rediscovery-native-back")) {
        CircleIconButton(
            icon = PlaylistEditorIcons.Back,
            contentDescription = label,
            onClick = onClick,
            size = 40.dp,
        )
    }
}

private suspend fun loadCanonicalRecordingDetails(
    context: Context,
    recordingId: String,
): CanonicalRediscoveryRecordingState {
    if (recordingId.isBlank()) return CanonicalRediscoveryRecordingState.Unavailable
    val available = CanonicalLibraryAvailabilityReaders.persistent(context).availableRecordingIds()
    if (recordingId !in available) return CanonicalRediscoveryRecordingState.Unavailable
    val metadata = CanonicalCatalogDatabase.get(context).catalogDao()
        .recordingById(recordingId) ?: return CanonicalRediscoveryRecordingState.Unavailable
    return CanonicalRediscoveryRecordingState.Ready(
        recordingId = recordingId, title = metadata.title, artistDisplay = metadata.artistDisplay,
    )
}

/**
 * Page within the host's existing AnimatedContent navigation, not an AlertDialog.
 * It rechecks canonical MediaAsset/Recording state and fails closed on deletion.
 * No MediaController, queue, play callback, source key, network or Event Store.
 */
@Composable
internal fun CanonicalRediscoveryRecordingDetailsScreen(
    recordingId: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val catalog = remember(context) { CanonicalCatalogDatabase.get(context) }
    val changes = remember(context, recordingId) { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    DisposableEffect(catalog, changes) {
        val observer = object : InvalidationTracker.Observer("catalog_recording", "catalog_media_asset") {
            override fun onInvalidated(tables: Set<String>) { changes.tryEmit(Unit) }
        }
        catalog.invalidationTracker.addObserver(observer)
        onDispose { catalog.invalidationTracker.removeObserver(observer) }
    }
    val state by produceState<CanonicalRediscoveryRecordingState>(
        initialValue = CanonicalRediscoveryRecordingState.Loading,
        key1 = recordingId, key2 = changes,
    ) {
        changes.onStart { emit(Unit) }.collectLatest {
            value = try {
                withContext(Dispatchers.IO) { loadCanonicalRecordingDetails(context, recordingId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                CanonicalRediscoveryRecordingState.Unavailable
            }
        }
    }
    CanonicalRediscoveryRecordingContent(
        state = state, onBack = onBack,
        feedback = { id -> CanonicalRecordingFeedbackEntry(id) },
    )
}

@Composable
internal fun CanonicalRediscoveryRecordingContent(
    state: CanonicalRediscoveryRecordingState,
    onBack: () -> Unit,
    feedback: (@Composable (String) -> Unit)? = null,
) {
    ListeningLibraryPage(surfaceColor=MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal=PAGE_GUTTER)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(vertical=8.dp),
            ) {
                RediscoveryBackAction(
                    label = stringResource(Res.string.rediscovery_close),
                    onClick = onBack,
                )
                Text(text=stringResource(Res.string.rediscovery_title),
                    style=MaterialTheme.typography.titleLarge,
                    modifier=Modifier.padding(start=12.dp))
            }
            when (state) {
                CanonicalRediscoveryRecordingState.Loading -> NativeLoadingSpinner(modifier=Modifier.weight(1f))
                CanonicalRediscoveryRecordingState.Unavailable -> Text(
                    stringResource(Res.string.rediscovery_unavailable),
                    style=MaterialTheme.typography.bodyMedium,
                    color=MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier=Modifier.padding(top=24.dp),
                )
                is CanonicalRediscoveryRecordingState.MetadataOnly -> {
                    RediscoveryIdentity(title=state.title,artist=state.artistDisplay) {
                        // This is public metadata, not a local RecordingId.
                        Text(stringResource(Res.string.canonical_metadata_only),
                            style=MaterialTheme.typography.bodySmall,
                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                is CanonicalRediscoveryRecordingState.Ready -> {
                    RediscoveryIdentity(title=state.title,artist=state.artistDisplay) {
                        // Rating remains an explicit local action; no audio controls.
                        feedback?.invoke(state.recordingId)
                    }
                }
            }
        }
    }
}

/** Identity-only detail: no fabricated album art or play control. */
@Composable
private fun RediscoveryIdentity(title:String,artist:String,content:@Composable ()->Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top=24.dp,bottom=24.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(title,style=MaterialTheme.typography.headlineLarge)
        if(artist.isNotBlank()) Text(artist,style=MaterialTheme.typography.bodyLarge,
            color=MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(thickness=.5.dp,color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.55f))
        Spacer(Modifier.height(6.dp))
        content()
    }
}
