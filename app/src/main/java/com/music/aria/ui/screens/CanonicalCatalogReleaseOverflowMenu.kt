package com.music.aria.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * Online release/ReleaseGroup and online artist are metadata identities.
 * Exact native album routes may expose the verified edition download action;
 * artists and generic MusicBrainz identities never receive fabricated audio actions.
 */
@Composable
internal fun CanonicalCatalogReleaseOverflowMenu(
    browseId: String,
    title: String,
    subtitle: String,
    cover: String?,
    @Suppress("UNUSED_PARAMETER") plateTint: Color? = null,
    expanded: Boolean,
    onDismiss: () -> Unit,
    hazeState: dev.chrisbanes.haze.HazeState,
    anchorBounds: androidx.compose.ui.unit.IntRect? = null,
    sourceStoreUrl: String? = null,
    loadAmsLabels: (suspend () -> List<CatalogMetadataRecordingLabel>?)? = null,
    onAmsPlay: (() -> Unit)? = null,
    onAmsShuffle: (() -> Unit)? = null,
    onAmsPlayNext: (() -> Unit)? = null,
    onAmsAddToQueue: (() -> Unit)? = null,
    onSettings: () -> Unit,
    isCurrent: () -> Boolean = { true },
) {
    val spec = remember(browseId, sourceStoreUrl) {
        canonicalCatalogEntityMenuSpec(browseId, sourceStoreUrl)
    }
    var ratingOpen by remember(browseId) { mutableStateOf(false) }
    var playlistOpen by remember(browseId) { mutableStateOf(false) }
    if (playlistOpen && loadAmsLabels != null) {
        CanonicalSearchMetadataPlaylistPicker(
            target=CatalogSearchPlaylistTarget(null,browseId,title,subtitle),
            onDismiss={ playlistOpen=false },loadSourceLabels=loadAmsLabels,
            isCurrent = isCurrent,
        )
    } else if (playlistOpen && spec?.playlistKind != null) {
        CanonicalSearchMetadataPlaylistPicker(
            target = CatalogSearchPlaylistTarget(
                kind = spec.playlistKind,
                id = spec.ratingTarget.entityId,
                title = title,
                artist = subtitle,
            ),
            onDismiss = { playlistOpen = false },
            loadSourceLabels = null,
            isCurrent = isCurrent,
        )
    }
    if (ratingOpen && spec != null) {
        CanonicalCatalogEntityRatingDialog(
            target = spec.ratingTarget,
            title = spec.ratingLabel,
            onDismiss = { ratingOpen = false },
            isCurrent = isCurrent,
        )
    }

    if (expanded) {
        com.music.aria.FrostedMenuPanel(
            hazeState = hazeState,
            anchorBounds = anchorBounds,
            onDismiss = onDismiss,
        ) {
            if (spec != null) {
                CanonicalCatalogEntityMenuBody(
                    browseId = browseId,
                    title = title,
                    subtitle = subtitle,
                    artworkUrl = cover,
                    sourceStoreUrl = sourceStoreUrl,
                    onDismiss = onDismiss,
                    onRate = { ratingOpen = true },
                    isCurrent = isCurrent,
                    onAddVerifiedRecordings = { playlistOpen = true },
                    onAddAmsCollection = loadAmsLabels?.let { { playlistOpen=true } },
                    onAmsPlay = onAmsPlay, onAmsShuffle = onAmsShuffle,
                    onAmsPlayNext = onAmsPlayNext, onAmsAddToQueue = onAmsAddToQueue,
                )
            }
            com.music.aria.FrostedMenuRow(
                label = "Configurações",
                checked = false,
                icon = Icons.Rounded.Settings,
                onClick = {
                    onDismiss()
                    onSettings()
                },
            )
        }
    }
}
