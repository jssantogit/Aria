package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntRect
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Guard the actual write as well as the UI event, without masking cancellation. */
internal suspend fun persistAdmittedRating(
    isCurrent: () -> Boolean,
    persist: suspend () -> Boolean,
    onFailure: (Exception) -> Unit = {},
): Boolean = try {
    isCurrent() && persist()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    onFailure(failure)
    false
}

/** Canonical mutation lifecycle; each adapter retains its own typed proof and DAO. */
@Composable
internal fun CanonicalRatingEditor(
    identity: Any,
    rating: Double?,
    onDismiss: () -> Unit,
    title: String? = null,
    anchorBounds: IntRect? = null,
    highlightPlayerLauncher: Boolean = false,
    artworkUrl: String? = null,
    hazeState: HazeState? = null,
    isCurrent: () -> Boolean = { true },
    onFailure: (Exception) -> Unit = {},
    artist: String? = null,
    persist: suspend (Double) -> Boolean,
) {
    key(identity) {
        val latestCurrent by rememberUpdatedState(isCurrent)
        var saving by remember { mutableStateOf(false) }
        var denied by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        CanonicalRecordingFeedbackPanel(
            rating = rating,
            title = title,
            artist = artist,
            anchorBounds = anchorBounds,
            highlightPlayerLauncher = highlightPlayerLauncher,
            artworkUrl = artworkUrl,
            hazeState = hazeState,
            saving = saving,
            denied = denied,
            onDismiss = { if (!saving) onDismiss() },
            onSave = { score ->
                if (!saving && latestCurrent()) {
                    saving = true
                    denied = false
                    scope.launch {
                        val ok = try {
                            persistAdmittedRating(
                                isCurrent = { latestCurrent() },
                                persist = { persist(score) },
                                onFailure = onFailure,
                            )
                        } finally {
                            saving = false
                        }
                        if (ok) onDismiss() else denied = true
                    }
                }
            },
        )
    }
}
