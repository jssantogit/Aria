package com.music.aria.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.aria.BuildConfig
import com.music.aria.R
import com.music.aria.data.model.ROW_ART_PX
import com.music.aria.ui.player.rememberPlaybackArtworkImageModel
import com.music.aria.download.DownloadProgress
import com.music.aria.download.DownloadSession
import com.music.aria.download.Downloads
import com.music.aria.ui.haptics.Haptic
import com.music.aria.ui.theme.appleMusicKeyColor
import com.music.aria.ui.haptics.rememberHaptics

/**
 * The download indicator in the top bar, beside the account photo.
 *
 * Absent until something is actually downloading, and absent again once the user
 * has looked at the result — neither of which is this composable's decision.
 * [DownloadSession.State.visible] owns both, because "should this be on screen"
 * is a question about a batch of work rather than about a bar, and the same
 * answer has to hold whichever page is showing.
 *
 * It draws the batch's overall progress rather than the running track's. The
 * track is what the notification reports on; from here the interesting number is
 * how much of the *album* is left, and a ring that restarts from zero forty
 * times says nothing about that. Once the queue is quiet the ring is dropped for
 * a tick or a warning — a full circle and a finished job look identical, and only
 * one of them is worth walking over to.
 */
@Composable
fun TopBarDownloadButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val session by DownloadSession.state.collectAsStateWithLifecycle()
    val autoRows by Downloads.soulseekAutoTrackRows.collectAsStateWithLifecycle()
    val automaticRunning = session.items.any { !it.progress.settled && it.videoId in autoRows }

    val displayedFraction = if (session.items.isEmpty()) 0f else
        session.items.map { item ->
            val tracks = autoRows[item.videoId].orEmpty()
            if (tracks.isNotEmpty()) tracks.count { it.stage == Downloads.AutoTrackStage.SAVED }
                .toFloat() / tracks.size
            else when (val state = item.progress) {
                DownloadProgress.Done -> 1f
                is DownloadProgress.Running -> state.fraction
                else -> 0f
            }
        }.average().toFloat().coerceIn(0f, 1f)
    val haptics = rememberHaptics()
    // Animated, because the fraction lands in steps — one track at a time, plus
    // whatever the running one reports — and a ring that jumps in twenty-fifths
    // reads as a stutter rather than as progress.
    val progress by animateFloatAsState(
        targetValue = displayedFraction,
        animationSpec = tween(300),
        label = "downloadRingProgress",
    )
    val failed = session.failed > 0
    val tint by animateColorAsState(
        targetValue = when {
            failed -> MaterialTheme.colorScheme.error
            else -> appleMusicKeyColor()
        },
        animationSpec = tween(220),
        label = "downloadRingTint",
    )

    AnimatedVisibility(
        visible = session.visible,
        modifier = modifier,
        // Open the slot first; the glyph arrives as the pill approaches its
        // new width. Siblings move with the expanding slot and make room rather
        // than jumping directly to their final positions.
        enter = expandHorizontally(
            animationSpec = tween(260),
            expandFrom = Alignment.End,
        ) + fadeIn(
            animationSpec = tween(durationMillis = 160, delayMillis = 100),
        ),
        exit = fadeOut(
            animationSpec = tween(120),
        ) + shrinkHorizontally(
            animationSpec = tween(durationMillis = 220, delayMillis = 60),
            shrinkTowards = Alignment.End,
        ),
    ) {
        TopBarDownloadAction(
            onClick = {
                haptics.play(Haptic.Select)
                onClick()
            },
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (session.busy) {
                    CircularProgressIndicator(
                        // Never quite zero: a ring pinned at nothing reads as
                        // stalled where the first sliver reads as starting.
                        progress = { progress.coerceAtLeast(0.02f) },
                        modifier = Modifier.size(RING_SIZE),
                        color = tint,
                        trackColor = tint.copy(alpha = 0.22f),
                        strokeWidth = 2.dp,
                        strokeCap = StrokeCap.Round,
                        gapSize = 0.dp,
                    )
                }
                Icon(
                    imageVector = when {
                        failed -> Icons.Rounded.ErrorOutline
                        // A bare arrow inside the ring, not the tray-and-arrow: the
                        // ring is already saying "downloading", and a second glyph
                        // that says it too is detail nobody can resolve at 15dp.
                        session.busy -> Icons.Rounded.ArrowDownward
                        else -> Icons.Rounded.DownloadDone
                    },
                    contentDescription = when {
                        session.busy && automaticRunning -> stringResource(R.string.aria_download_processing)
                        session.busy -> stringResource(
                            R.string.downloads_progress,
                            (displayedFraction * 100).toInt(),
                        )
                        failed -> pluralStringResource(
                            R.plurals.downloads_failed_count,
                            session.failed,
                            session.failed,
                        )
                        else -> stringResource(R.string.downloads_finished)
                    },
                    tint = tint,
                    modifier = Modifier.size(if (session.busy) GLYPH_IN_RING else GLYPH_SIZE),
                )
            }
        }
    }
}

/**
 * The download indicator uses the same native 40dp icon slot as the three-dot
 * header action. Content may be a ring, success or failure glyph; visibility,
 * completion and the haptic callback stay with the session owner.
 */
@Composable
internal fun TopBarDownloadAction(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(AppleFloatingControlMetrics.toolbarDiameter)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("apple-topbar-download-action"),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * The list behind that indicator: every track asked for this session, what
 * became of it, and a way out of the ones still going.
 *
 * A list rather than a single line because the thing being reported on is a
 * batch. `SongActionsSheet`'s download row already answers "what about *this*
 * song" perfectly well and is the right size for that question; the question
 * here is the one it cannot answer — forty tracks were asked for, which of them
 * arrived — and that has as many answers as there were tracks.
 *
 * Rows carry the cover, the title and the credit because a filename is not how
 * anybody remembers a song, and because a batch download is precisely when a
 * user cannot tell from a name whether the right thing is being fetched: the
 * track that fails is one of forty and the only way to recognise it is to see it.
 *
 * @param onDismiss closes the sheet. Called by the header's own control rather
 *   than left to the drag, so there is something obvious to press once the list
 *   is read — and the host marks the batch seen on the way out, which is what
 *   takes the indicator down.
 */
@Composable
fun DownloadManagerSheet(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val session by DownloadSession.state.collectAsStateWithLifecycle()
    // Newest ask last, the order the queue will actually reach them in.
    val items = remember(session.items) { session.items.sortedBy { it.sequence } }
    val autoTracks by Downloads.soulseekAutoTrackRows.collectAsStateWithLifecycle()
    val autoReviews by Downloads.soulseekAutoReviews.collectAsStateWithLifecycle()
    val manualReviewBusy by Downloads.soulseekManualReviewBusy.collectAsStateWithLifecycle()

    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.downloads),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = session.summary(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (session.failed > 0 && !session.busy) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (session.busy && items.count { !it.progress.settled } > 1) {
                NativeInlineTextAction(
                    label = stringResource(R.string.cancel_all),
                    destructive = true,
                    onClick = {
                        // Only what is still going. Cancelling a finished row
                        // would drop it from the list, which is the one thing
                        // this sheet exists to still be showing.
                        items.filterNot { it.progress.settled }
                            .forEach { Downloads.cancel(it.videoId) }
                    },
                )
            } else if (!session.busy) {
                NativeInlineTextAction(
                    label = stringResource(R.string.clear),
                    subdued = true,
                    onClick = {
                        if (Downloads.clearSoulseekAutoReviews()) {
                            DownloadSession.clear()
                            onDismiss()
                        }
                    },
                )
            }
        }

        // The batch's own bar, under the heading it belongs to. The per-row bars
        // below are about one track each; this is the one that answers "how much
        // longer", which is what someone opening this sheet mid-album wants.
        if (session.busy && items.size > 1 && autoTracks.isEmpty()) {
            LinearProgressIndicator(
                progress = { session.fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .height(3.dp),
                color = appleMusicKeyColor(),
                trackColor = appleMusicKeyColor().copy(alpha = 0.18f),
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(8.dp))
        }

        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

        // Capped rather than left to grow: a hundred-track playlist would
        // otherwise be a sheet that covers the screen and has to be scrolled
        // back up before anything else can be reached.
        LazyColumn(Modifier.heightIn(max = LIST_MAX_HEIGHT)) {
            items(items, key = { it.videoId }) { item ->
                val tracks = autoTracks[item.videoId].orEmpty()
                var expanded by remember(item.videoId) { mutableStateOf(false) }
                DownloadManagerRow(
                    item = item,
                    tracks = tracks,
                    expanded = expanded,
                    onExpand = { expanded = !expanded },
                    onCancel = { Downloads.cancel(item.videoId) },
                    onRetry = { Downloads.enqueue(context, item.song, item.from) },
                )
                if (tracks.size > 1 && expanded) {
                    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 12.dp)) {
                        tracks.forEachIndexed { index, track ->
                            Row(verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                                Text(text = (index + 1).toString().padStart(2, '0'),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(32.dp))
                                Text(text = track.song.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f))
                                RowStatus(when (track.stage) {
                                    Downloads.AutoTrackStage.WAITING -> "Na fila"
                                    Downloads.AutoTrackStage.VERIFYING_SOURCE -> stringResource(R.string.aria_download_track_verify)
                                    Downloads.AutoTrackStage.SEARCHING -> stringResource(R.string.aria_download_track_search)
                                    Downloads.AutoTrackStage.DOWNLOADING -> "Baixando"
                                    Downloads.AutoTrackStage.SAVED -> "Salva"
                                    Downloads.AutoTrackStage.MANUAL_REVIEW -> stringResource(if (track.qualityBlocked)
                                        R.string.aria_download_track_quality_missing else R.string.aria_download_track_match_missing)
                                    Downloads.AutoTrackStage.CANCELLED -> "Cancelada"
                                    Downloads.AutoTrackStage.INTERRUPTED -> "Interrompida"
                                    Downloads.AutoTrackStage.ATTEMPT_FAILED -> "Falha"
                                    Downloads.AutoTrackStage.VERIFY_STORAGE -> "Verifique"
                                })
                            }
                        }
                    }
                }

                val review=autoReviews[item.videoId]
                if(com.music.aria.download.A4AcquisitionAvailability.diagnosticManualReview &&
                    item.progress.settled && !manualReviewBusy &&
                    review?.manualAllowed==true && review.hasRetainedCandidates) {
                    Row(
                        modifier=Modifier.fillMaxWidth()
                            .padding(start=82.dp,end=20.dp,bottom=8.dp),
                        horizontalArrangement=Arrangement.End,
                        verticalAlignment=Alignment.CenterVertically,
                    ) {
                        NativeInlineTextAction(
                            label="Revisar candidatos (${review.needsManualReview})",
                            subdued=true,
                            onClick={
                                val launch=Downloads.reserveSoulseekManualReview(item.videoId)
                                if(launch==null) {
                                    Toast.makeText(context,
                                        "A revisão não está mais disponível.",
                                        Toast.LENGTH_SHORT).show()
                                }else {
                                    val intent=Intent().apply {
                                        setClassName(context,
                                            Downloads.SOULSEEK_MANUAL_REVIEW_ACTIVITY_CLASS)
                                        putExtra(Downloads.EXTRA_MANUAL_REVIEW_SESSION,
                                            launch.sessionId)
                                        putExtra(Downloads.EXTRA_MANUAL_REVIEW_TOKEN,
                                            launch.token)
                                        putExtra(Downloads.EXTRA_MANUAL_REVIEW_INDICES,
                                            launch.originalIndices.toIntArray())
                                        if(launch.entries.size==1) {
                                            val entry=launch.entries.single()
                                            putExtra(Downloads.EXTRA_MANUAL_QUERY,entry.query)
                                            putExtra(Downloads.EXTRA_MANUAL_ALBUM,
                                                entry.album.orEmpty())
                                            putExtra(Downloads.EXTRA_MANUAL_DURATION_SECONDS,
                                                entry.durationSeconds ?: 0)
                                        }else {
                                            putStringArrayListExtra(Downloads.EXTRA_BATCH_QUERIES,
                                                ArrayList(launch.entries.map { it.query }))
                                            putStringArrayListExtra(Downloads.EXTRA_BATCH_ALBUMS,
                                                ArrayList(launch.entries.map { it.album.orEmpty() }))
                                            putExtra(Downloads.EXTRA_BATCH_DURATIONS,
                                                launch.entries.map { it.durationSeconds ?: 0 }.toIntArray())
                                        }
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    try {
                                        context.startActivity(intent)
                                    }catch(_:Exception) {
                                        Downloads.cancelSoulseekManualReviewReservation(
                                            launch.sessionId,launch.token)
                                        Toast.makeText(context,
                                            "Não foi possível abrir a revisão.",
                                            Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** One track: its cover, what it is, and where it has got to. */
@Composable
private fun DownloadManagerRow(
    item: DownloadSession.Item,
    tracks: List<Downloads.AutoTrackRow>,
    expanded: Boolean,
    onExpand: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    val progress = item.progress
    val failed = progress as? DownloadProgress.Failed

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .then(if (tracks.size > 1) Modifier.clickable(role = Role.Button, onClick = onExpand) else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(ART_SIZE), contentAlignment = Alignment.Center) {
            AsyncImage(
                model = rememberPlaybackArtworkImageModel(
                    item.song.copy(thumbnailUrl = item.song.thumbnailUrl
                        ?: tracks.firstNotNullOfOrNull { it.song.thumbnailUrl }), ROW_ART_PX),
                contentDescription = null,
                modifier = Modifier
                    .size(ART_SIZE)
                    .clip(RoundedCornerShape(8.dp))
                    .thumbnailBorder(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            // A finished or failed track is stated over its own cover rather
            // than in a fourth column: the list is scanned for the odd one out,
            // and a mark on the artwork is what the eye actually lands on.
            if (progress.settled) {
                Box(
                    modifier = Modifier
                        .size(ART_SIZE)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (failed != null) {
                            Icons.Rounded.ErrorOutline
                        } else {
                            Icons.Rounded.DownloadDone
                        },
                        contentDescription = null,
                        tint = if (failed != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            Color.White
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            ExplicitSongTitle(
                song = item.song,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                // The release is worth naming where there is one: in a list of
                // forty rows off three albums, the credit alone does not say
                // which batch a row belongs to.
                text = listOfNotNull(
                    item.song.artist.takeIf { it.isNotBlank() },
                    item.from?.takeIf { it.isNotBlank() && it != item.song.artist &&
                        !it.equals(item.song.title, ignoreCase = true) },
                ).joinToString(" · ").ifBlank { stringResource(R.string.unknown_artist) },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            if (tracks.size > 1) {
                val savedCount = tracks.count { it.stage == Downloads.AutoTrackStage.SAVED }
                RowStatus(
                    stringResource(R.string.aria_download_slots_saved, savedCount, tracks.size),
                    if (failed != null) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!progress.settled) {
                    LinearProgressIndicator(
                        progress = { savedCount.toFloat() / tracks.size },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp),
                        color = appleMusicKeyColor(),
                        trackColor = appleMusicKeyColor().copy(alpha = 0.18f),
                        strokeCap = StrokeCap.Round,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )
                }
                // The track rows explain individual outcomes; retain exceptional
                // batch-wide errors when no slot reached a definitive outcome.
                if (failed != null && tracks.all { it.stage in setOf(
                        Downloads.AutoTrackStage.WAITING, Downloads.AutoTrackStage.INTERRUPTED,
                        Downloads.AutoTrackStage.VERIFY_STORAGE, Downloads.AutoTrackStage.VERIFYING_SOURCE) })
                    RowStatus(failed.reason, MaterialTheme.colorScheme.error)
            } else if (tracks.size == 1 && !progress.settled) {
                RowStatus(when (tracks.single().stage) {
                    Downloads.AutoTrackStage.VERIFYING_SOURCE -> stringResource(R.string.aria_download_track_verify)
                    Downloads.AutoTrackStage.SEARCHING -> stringResource(R.string.aria_download_track_search)
                    Downloads.AutoTrackStage.DOWNLOADING -> stringResource(R.string.downloading)
                    else -> stringResource(R.string.queued)
                })
            } else when (progress) {
                is DownloadProgress.Queued -> RowStatus(stringResource(R.string.queued))
                is DownloadProgress.Running -> {
                    LinearProgressIndicator(
                        // Indeterminate until the first response names a
                        // length — a bar frozen at nothing reads as broken.
                        progress = { progress.fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                        color = appleMusicKeyColor(),
                        trackColor = appleMusicKeyColor().copy(alpha = 0.18f),
                        strokeCap = StrokeCap.Round,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )
                    Spacer(Modifier.height(3.dp))
                    RowStatus(
                        if (progress.fraction > 0f) {
                            stringResource(R.string.downloading_progress, (progress.fraction * 100).toInt())
                        } else {
                            stringResource(R.string.starting)
                        },
                    )
                }
                is DownloadProgress.Done -> RowStatus(stringResource(R.string.saved_to_bitchord_folder))
                is DownloadProgress.Failed ->
                    RowStatus(
                        if (tracks.singleOrNull()?.let {
                                it.stage == Downloads.AutoTrackStage.MANUAL_REVIEW && it.qualityBlocked
                            } == true) stringResource(R.string.aria_download_track_quality_missing)
                        else progress.reason,
                        MaterialTheme.colorScheme.error,
                    )
            }
        }
        if (tracks.size > 1) {
            Icon(imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Recolher faixas" else "Expandir faixas",
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        // One control, and which one it is follows the row's state: a running
        // track can be stopped, a failed one can be asked for again, and a
        // finished one needs nothing at all.
        when {
            failed != null && item.videoId.startsWith("soulseek-auto:") ->
                Spacer(Modifier.width(36.dp))
            failed != null -> RowAction(Icons.Rounded.Refresh, stringResource(R.string.retry), onRetry)
            !progress.settled -> RowAction(Icons.Rounded.Close, stringResource(R.string.cancel), onCancel)
            else -> Spacer(Modifier.width(36.dp))
        }
    }
}

@Composable
private fun RowStatus(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = color,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun RowAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * The one line under the heading — what state the batch as a whole is in.
 *
 * Counts rather than a percentage: the sheet already draws the percentage as a
 * bar, and what a percentage cannot say is that thirty-nine of forty arrived and
 * one did not, which is the only outcome anybody needs to act on.
 */
@Composable
private fun DownloadSession.State.summary(): String {
    val queuedCount = items.count { it.progress is DownloadProgress.Queued }
    val runningCount = items.count { it.progress is DownloadProgress.Running }
    val waitingText = if (queuedCount > 0) {
        pluralStringResource(R.plurals.download_waiting_count, queuedCount, queuedCount)
    } else null
    val runningText = if (runningCount > 0)
        stringResource(R.string.aria_download_active_count, runningCount) else null
    val finishedText = if (finished > 0) {
        pluralStringResource(R.plurals.download_done_count, finished, finished)
    } else null
    val failedText = if (failed > 0) {
        pluralStringResource(R.plurals.download_failed_count, failed, failed)
    } else null
    val parts = listOfNotNull(runningText, waitingText, finishedText, failedText)
    return when {
        parts.isEmpty() -> stringResource(R.string.nothing_downloading)
        busy -> parts.joinToString(" · ")
        failed > 0 -> parts.joinToString(" · ")
        else -> pluralStringResource(R.plurals.all_songs_downloaded, finished, finished)
    }
}

/** The progress ring in the bar, sized to the account photo beside it. */
private val RING_SIZE = 26.dp

/** The glyph inside that ring, small enough to leave the stroke clear. */
private val GLYPH_IN_RING = 15.dp

/** With no ring around it, the glyph is a normal bar icon. */
private val GLYPH_SIZE = 22.dp

/** A row's cover: under a track row's 52dp, since this is a status list. */
private val ART_SIZE = 44.dp

/** How much of the screen the list may take before it scrolls instead. */
private val LIST_MAX_HEIGHT = 380.dp
