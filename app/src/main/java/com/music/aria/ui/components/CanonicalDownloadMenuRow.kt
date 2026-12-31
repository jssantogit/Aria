package com.music.aria.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.music.aria.R
import com.music.aria.ui.icons.AriaIcons
import com.music.aria.ui.theme.appleMusicKeyColor

internal sealed interface DownloadMenuStatus {
    data object Available : DownloadMenuStatus
    data object Waiting : DownloadMenuStatus
    data class Running(val fraction: Float) : DownloadMenuStatus
    data class Failed(val reason: String) : DownloadMenuStatus
    data object Saved : DownloadMenuStatus
}

internal enum class DownloadMenuScope { TRACK, COLLECTION }

internal fun collectionDownloadMenuStatus(
    waiting: Boolean,
    trackIds: Set<String>,
    savedIds: Set<String>,
): DownloadMenuStatus = when {
    waiting -> DownloadMenuStatus.Waiting
    trackIds.isNotEmpty() && trackIds.all { it in savedIds } -> DownloadMenuStatus.Saved
    else -> DownloadMenuStatus.Available
}

/**
 * One visual vocabulary for acquisition state. Track menus can cancel, retry
 * or delete; collection menus retain their idempotent enqueue callback.
 * Admission and execution belong to the caller, not the renderer.
 */
@Composable
internal fun CanonicalDownloadMenuRow(
    scope: DownloadMenuScope,
    status: DownloadMenuStatus,
    accent: Color = appleMusicKeyColor(),
    onClick: () -> Unit,
) {
    val track = scope == DownloadMenuScope.TRACK
    val icon = when (status) {
        DownloadMenuStatus.Available -> AriaIcons.Download
        DownloadMenuStatus.Waiting -> AriaIcons.Clock
        is DownloadMenuStatus.Running -> Icons.Rounded.Downloading
        is DownloadMenuStatus.Failed -> Icons.Rounded.ErrorOutline
        DownloadMenuStatus.Saved -> AriaIcons.Check
    }
    val label = if (!track) null else when (status) {
        DownloadMenuStatus.Available -> null
        DownloadMenuStatus.Waiting -> stringResource(R.string.queued)
        is DownloadMenuStatus.Running -> stringResource(R.string.download_notification_title)
        is DownloadMenuStatus.Failed -> status.reason
        DownloadMenuStatus.Saved -> stringResource(R.string.saved_to_downloads)
    }
    val value = if (track) when (status) {
        DownloadMenuStatus.Available -> null
        DownloadMenuStatus.Waiting -> stringResource(R.string.cancel)
        is DownloadMenuStatus.Running -> status.fraction.takeIf { it > 0f }
            ?.let { "${(it * 100).toInt()}%" }
        is DownloadMenuStatus.Failed -> stringResource(R.string.retry)
        DownloadMenuStatus.Saved -> stringResource(R.string.delete)
    } else when (status) {
        DownloadMenuStatus.Available -> null
        DownloadMenuStatus.Waiting, is DownloadMenuStatus.Running -> stringResource(R.string.downloading)
        is DownloadMenuStatus.Failed -> stringResource(R.string.retry)
        DownloadMenuStatus.Saved -> stringResource(R.string.downloaded)
    }
    val failure = status is DownloadMenuStatus.Failed
    val tint = when {
        failure -> MaterialTheme.colorScheme.error
        track && (status is DownloadMenuStatus.Running || status == DownloadMenuStatus.Saved) -> accent
        else -> null
    }
    CanonicalContextActionRow(
        id = if (track) ContextualActionId.DOWNLOAD else ContextualActionId.DOWNLOAD_ALL,
        labelOverride = label,
        iconOverride = icon,
        value = value,
        tint = tint,
        accent = if (failure) MaterialTheme.colorScheme.error else accent,
        onClick = onClick,
    )
}
