package com.music.aria.ui.screens

import androidx.compose.foundation.background
import coil3.compose.AsyncImage
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.aria.data.model.ROW_ART_PX
import com.music.aria.data.model.artworkAt
import com.music.aria.sharedui.resources.*
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.components.NativeMediaCardMetrics
import com.music.aria.ui.components.NativeDetailTrackArtwork
import com.music.aria.ui.components.NativeDetailTrackRowLayout
import com.music.aria.ui.components.thumbnailBorder
import org.jetbrains.compose.resources.stringResource

/**
 * Pure search row presentation. Does not contain a browseId, Song.videoId,
 * provider ID, stream URL or playback entitlement. Those belong to the source
 * adapter and its explicit onClick callback.
 */
data class NativeSearchRowUi(
    val title: String,
    val subtitle: String,
    val artworkUri: String?,
    val artistPortrait: Boolean,
    val downloadBadge: Boolean = false,
)

/**
 * One native 56dp artwork and 76dp pitch target + shared detail-row frame for local, server and
 * catalog search. The caller owns identity, capability and all callbacks:
 * metadata-only Recordings still open information rather than playing.
 */
@Composable
fun NativeSearchResultRow(
    row: NativeSearchRowUi,
    onClick: (() -> Unit)?,
    onLongPress: (() -> Unit)? = null,
    horizontalPadding: androidx.compose.ui.unit.Dp? = null,
    genreCategoryArtworkTitle: String? = null,
    recordingRatingId: String? = null,
    compactCollection: Boolean = false,
    cover: (@Composable (Modifier)->Unit)? = null,
) {
    val inset = horizontalPadding ?: if (compactCollection) PAGE_GUTTER else NativeMediaCardMetrics.searchGutter
    val rating = recordingRatingId?.let {
        com.music.aria.ui.components.LocalCanonicalRatingDisplay.current.byRecordingId[it]
    }
    // The same geometry, held capture and touch behavior as SongRow, but
    // without claiming a playable Song, rating or source-specific queue.
    Column(Modifier.fillMaxWidth()) {
    NativeDetailTrackRowLayout(
        onClick = onClick,
        onLongPress = onLongPress,
        modifier = Modifier.testTag(if (compactCollection) "native-ranked-collection-row" else "native-search-result-row"),
        horizontalInset = inset,
        textGap = if (compactCollection) NativeMediaCardMetrics.compactCollectionTitleGap else NativeMediaCardMetrics.searchTitleGap,
        verticalInset = if (compactCollection) NativeMediaCardMetrics.detailRowVerticalInset else NativeMediaCardMetrics.searchRowVerticalInset,
        showRatingSlot = rating != null,
        leading = {
            NativeDetailTrackArtwork(artworkSize = if (compactCollection) NativeMediaCardMetrics.compactCollectionArtwork else NativeMediaCardMetrics.searchArtwork) {
                val shape = if (row.artistPortrait) CircleShape else NativeMediaCardMetrics.squareCoverShape
                if (genreCategoryArtworkTitle != null) {
                    NativeGenreSearchArtwork(
                        title = genreCategoryArtworkTitle,
                        modifier = Modifier.matchParentSize().clip(shape),
                    )
                } else if(cover!=null){
                    cover(Modifier.matchParentSize().clip(shape).thumbnailBorder(shape)
                        .background(MaterialTheme.colorScheme.surfaceVariant))
                } else {
                    AsyncImage(
                        model = row.artworkUri.artworkAt(ROW_ART_PX),
                        contentDescription = null,
                        modifier = Modifier
                            .matchParentSize()
                            .clip(shape)
                            .thumbnailBorder(shape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                }
                if (row.downloadBadge && !row.artistPortrait) {
                    Box(
                        modifier = Modifier.align(Alignment.BottomEnd)
                            .padding(2.dp)
                            .size(17.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.82f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.DownloadDone,
                            contentDescription = stringResource(Res.string.downloaded),
                            tint = Color.White,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
        },
        title = {
            Text(
                text = row.title,
                style = if (compactCollection) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        subtitle = {
            Text(
                text = row.subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        rating = {
            com.music.aria.ui.components.CanonicalRatingStars(rating,
                color = MaterialTheme.colorScheme.onSurface)
        },
    )
    HorizontalDivider(
        modifier = Modifier.padding(start = NativeMediaCardMetrics.searchDividerStart(inset, compactCollection), end = inset)
            .testTag("native-search-row-divider"),
        thickness = NativeMediaCardMetrics.searchRowSeparator,
        color = MaterialTheme.colorScheme.outline,
    )
    }
}
