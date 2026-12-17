package com.music.aria.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.aria.R
import com.music.aria.data.model.BrowseType
import com.music.aria.data.model.ROW_ART_PX
import com.music.aria.data.model.Song
import com.music.aria.data.model.UserPlaylist
import com.music.aria.data.model.artworkAt
import com.music.aria.download.DownloadState
import com.music.aria.download.Downloads
import com.music.aria.ui.icons.AriaIcons
import com.music.aria.ui.icons.PlaylistEditorIcons
import java.util.Locale

/** Original, shared vector identities for rating and playlist destructive actions. */
internal fun browseRatingActionIcon() = PlaylistEditorIcons.RatingPlain
internal fun browsePlaylistDeleteIcon() = PlaylistEditorIcons.Delete

/**
 * The album or playlist a long-press is acting on.
 *
 * Deliberately not one of the browse models: every surface in the app describes
 * a release with a different type — a [com.music.aria.data.model.ShelfItem]
 * on the home feed, a [com.music.aria.data.model.BrowseItem] in search, a
 * [com.music.aria.data.model.DetailPage] on the page itself, a plain album
 * name on the Local Music tab — and the menu needs the same five things from
 * all of them.
 */
data class BrowseTarget(
    /**
     * What to fetch the track list with, or null when there is nothing to
     * fetch: a Local Music album is a grouping of rows already on screen, not
     * a page anything can be asked for.
     */
    val browseId: String?,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String? = null,
    val type: BrowseType = BrowseType.OTHER,
    /**
     * The tracks already in hand. Empty for a card whose page was never
     * opened — the queue actions then fetch the listing themselves, which is
     * why they are offered either way.
     */
    val songs: List<Song> = emptyList(),
    /**
     * Set when this is one of the account's own playlists, which is the only
     * case where renaming and deleting are things that can be done to it.
     *
     * Filled in where the sheet is raised rather than by whatever built the
     * target: only the playlist's own page states who made it, so for a card
     * this has to be sent for and arrives after the sheet is already up. Left
     * null by every caller, and null is also the honest answer while the
     * question is still out.
     */
    val playlist: UserPlaylist? = null,
    /**
     * False when the menu was opened from the page it would otherwise navigate
     * to — the release page's own overflow. Play, Shuffle and Open are already
     * on that page, so there they are left off the sheet.
     */
    val fromCard: Boolean = true,
    /**
     * The id this release is recorded under in [com.music.aria.download.Downloads.collections],
     * when it was downloaded whole — set so [onDelete] in the caller can offer
     * "Delete download" alongside (or instead of) deleting the account's own
     * copy.
     *
     * Left for the caller to resolve rather than derived here: a card off the
     * Local Music screen has no browse id to derive it from at all (see
     * `albumEntries` in `LocalMusicScreen`), while a real page's id needs
     * `Downloads.recordIdOf` run on it first for a downloaded playlist. Both are
     * questions about the download record, not about what this sheet is.
     */
    val downloadId: String? = null,
)

/**
 * Long-press menu for an album or playlist — the collection-level counterpart
 * to [SongActionsSheet].
 *
 * Every action is optional, and which ones a caller passes is how the same
 * sheet serves a card on the home feed and the page that card opens. A card
 * has no other way to play its album without navigating to it, so it gets Play
 * and Shuffle; the page's own header already carries both, so there they are
 * null and the sheet is the queue rows and the download.
 *
 * Queue rows are shown only when the caller provides working handlers. In
 * particular, canonical pinned items must not expose legacy queue operations
 * without a real RecordingId-based implementation.
 *
 * Deleting asks a second time, in place. A playlist is the only thing in this
 * app whose loss can't be undone by tapping the same row again, and a
 * mis-tapped card in a shelf is exactly how it would happen.
 */
internal fun browseActionsDownloadWaiting(
    browseId:String?,
    nativeQueueActive:Set<String>,
    requested:Map<String,Set<String>>,
    active:Map<String,DownloadState>,
):Boolean {
    if(browseId==null)return false
    if(browseId in nativeQueueActive)return true
    return requested[browseId].orEmpty().any { id ->
        active[id] is DownloadState.Queued || active[id] is DownloadState.Running
    }
}

@Composable
fun BrowseActionsSheet(
    target: BrowseTarget,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onPlay: (() -> Unit)? = null,
    onShuffle: (() -> Unit)? = null,
    /** Null where the sheet was opened from the page it would navigate to. */
    onOpen: (() -> Unit)? = null,
    /** Metadata search opens details, while source-backed albums open their page. */
    onOpenLabel: String? = null,
    /** Only a verified canonical Recording → ReleaseGroup relationship may
     * open an album from a track's Library context menu. */
    onOpenAlbum: (() -> Unit)? = null,
    onDownloadAll: (() -> Unit)? = null,
    /** Transient value for explicit native edition preparation before queue admission. */
    downloadAllValue: String? = null,
    /**
     * Shares the release's own YouTube Music link — the album/playlist
     * counterpart to a track's own Share row in [SongActionsSheet]. Null for
     * anything with no such link to share: an artist card, or a page built
     * from something other than a real browse id (a Local Music grouping).
     */
    onShare: (() -> Unit)? = null,
    /** Preserve entity-specific share labels without changing the native action layout. */
    shareLabel: String? = null,
    /** Optional, identity-verified source link for metadata-only catalog entities. */
    onViewSource: (() -> Unit)? = null,
    viewSourceLabel: String = "Ver no MusicBrainz",
    /**
     * Set whenever [target] is a playlist, regardless of who owns it — pinning
     * doesn't touch the account, only what sits at the top of this device's
     * Library tab. Null everywhere else (albums, artists), where "pin" has
     * nothing to mean.
     */
    isPinned: Boolean = false,
    onTogglePin: (() -> Unit)? = null,
    onRename: ((String) -> Unit)? = null,
    /** First-party playlist editing that does not require a YouTube UserPlaylist. */
    onEdit: (() -> Unit)? = null,
    /** Optional native actions for canonical tracks/releases/artists; no fake Song IDs. */
    onAddToPlaylist: (() -> Unit)? = null,
    onEditRating: (() -> Unit)? = null,
    onSelect: (() -> Unit)? = null,
    /** Typed artwork slot for canonical RecordingId collections without a legacy thumbnail URL. */
    headerArtwork: (@Composable () -> Unit)? = null,
    /**
     * Opens the reorder sheet for one of the account's own playlists — set
     * under the same rule as [onRename], since YouTube refuses to rearrange a
     * playlist the account only saved.
     */
    onReorder: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    /**
     * Removes the files this release was downloaded as, when it was downloaded
     * whole — see [BrowseTarget.downloadId]. Independent of [onDelete]: that one
     * deletes the playlist from the account, this one only ever touches what's
     * on the device, so both can be offered together for an owned playlist that
     * also happens to be downloaded.
     */
    onDeleteDownload: (() -> Unit)? = null,
    /**
     * [SongActionsPresentation.Menu] draws only the rows, compact, for the
     * popup a held card lifts into — [HeldContextMenu] shows the card itself,
     * so the header here would only say the same thing twice.
     */
    presentation: SongActionsPresentation = SongActionsPresentation.Sheet,
    /**
     * Rename in the popup: a text field and its keyboard have no place on a
     * menu floating over the page, so the popup hands the job to the sheet,
     * which then opens straight on the form via [startRenaming].
     */
    onRenameInSheet: (() -> Unit)? = null,
    startRenaming: Boolean = false,
    onRenameDraftChanged: (Boolean) -> Unit = {},
    /** Explicit metadata recording action; not a release or a local-asset badge. */
    onDownloadTrack: (() -> Unit)? = null,
) {
    val menu = presentation == SongActionsPresentation.Menu
    var renaming by remember { mutableStateOf(startRenaming) }
    var confirmingDelete by remember { mutableStateOf(false) }
    var confirmingDeleteDownload by remember { mutableStateOf(false) }

    val playlist = target.playlist
    if (renaming && playlist != null && onRename != null) {
        RenamePlaylistForm(
            playlist = playlist,
            onBack = { renaming = false },
            onRename = onRename,
            modifier = modifier,
            onDraftChanged = onRenameDraftChanged,
        )
        return
    }

    CompositionLocalProvider(
        LocalActionRowStyle provides if (menu) ActionRowStyle.Menu else ActionRowStyle.AppleSolid,
    ) {
        Column(
            modifier
                .fillMaxWidth()
                .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.85f)
                .verticalScroll(rememberScrollState()),
        ) {
            if (!menu) {
                BrowseSheetHeader(target, headerArtwork)
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
            }

            onPlay?.let { ActionRow(Icons.Rounded.PlayArrow, stringResource(R.string.play), onClick = it) }
            onShuffle?.let { ActionRow(AriaIcons.Shuffle, stringResource(R.string.shuffle), onClick = it) }
            onPlayNext?.let { playNext ->
                ActionRow(
                    Icons.AutoMirrored.Rounded.PlaylistPlay,
                    stringResource(R.string.play_next),
                    onClick = playNext,
                )
            }
            onAddToQueue?.let { addToQueue ->
                ActionRow(
                    Icons.AutoMirrored.Rounded.QueueMusic,
                    stringResource(R.string.add_to_queue),
                    onClick = addToQueue,
                )
            }
            onAddToPlaylist?.let { add ->
                ActionRow(Icons.AutoMirrored.Rounded.PlaylistPlay,
                    "Adicionar à playlist", onClick = add)
            }
            onEditRating?.let { edit ->
                ActionRow(browseRatingActionIcon(), "Editar avaliação", onClick = edit)
            }
            onSelect?.let { select ->
                ActionRow(Icons.Rounded.CheckCircle, "Selecionar", onClick = select)
            }
            onDownloadTrack?.let { download ->
                ActionRow(AriaIcons.Download, "Baixar", onClick = download)
            }
            onDownloadAll?.let { download ->
                // Saying which of the three it is, rather than offering the same row
                // whatever the state — this is where a release is asked for now that
                // its page's header spends that spot on the search, and a menu that
                // can't say "already on the device" leaves the question open. The
                // tap is left live in every state: [Downloads.enqueue] leaves a
                // track that is saved, queued or running alone.
                val active by Downloads.active.collectAsStateWithLifecycle()
                val requested by Downloads.requested.collectAsStateWithLifecycle()
                val nativeQueueActive by Downloads.nativeQueueActive.collectAsStateWithLifecycle()
                val saved by Downloads.saved.collectAsStateWithLifecycle()
                // Only the tracks *this release* asked for — two releases can share
                // a track, and reading the whole queue would show this release
                // waiting on a download some other one started. Failed entries stay
                // in [Downloads.active] until dismissed, and a failure is not a wait.
                val waiting = browseActionsDownloadWaiting(
                    target.browseId,nativeQueueActive,requested,active,
                )
                // The same reading [DownloadedBadge] does per row: a release counts
                // as downloaded once every one of its tracks is in the saved set,
                // not from any record of the release itself. Empty for a card whose
                // page was never opened, which is not an answer either way.
                val requestedIds = target.browseId?.let { requested[it] }.orEmpty()
                val ids = remember(target.songs,requestedIds) {
                    target.songs.mapTo(HashSet()) { it.videoId }.ifEmpty { requestedIds }
                }
                val downloaded = !waiting && ids.isNotEmpty() && ids.all { it in saved }
                ActionRow(
                    icon = when {
                        waiting -> AriaIcons.Clock
                        downloaded -> AriaIcons.Check
                        else -> AriaIcons.Download
                    },
                    label = when {
                        waiting -> stringResource(R.string.downloading)
                        downloaded -> stringResource(R.string.downloaded)
                        else -> stringResource(R.string.download_all)
                    },
                    value = if (waiting || downloaded) null else downloadAllValue,
                    enabled = !waiting,
                    onClick = download,
                )
            }
            onOpen?.let {
                ActionRow(
                    AriaIcons.ChevronRight,
                    onOpenLabel ?: target.type.localizedOpenLabel(),
                    onClick = it,
                )
            }
            onOpenAlbum?.let {
                ActionRow(
                    Icons.Rounded.Album,
                    "Abrir álbum",
                    onClick = it,
                )
            }
            onShare?.let {
                ActionRow(Icons.Rounded.Share,
                    shareLabel ?: stringResource(R.string.share), onClick = it)
            }
            onTogglePin?.let {
                ActionRow(
                    AriaIcons.Pin,
                    stringResource(if (isPinned) R.string.unpin else R.string.pin),
                    onClick = it,
                )
            }
            onViewSource?.let { open ->
                ActionRow(PlaylistEditorIcons.Globe, viewSourceLabel, onClick = open)
            }
            if (onRename != null) {
                ActionRow(PlaylistEditorIcons.Edit, stringResource(R.string.rename)) {
                    if (menu && onRenameInSheet != null) {
                        onRenameInSheet()
                    } else {
                        renaming = true
                    }
                }
            }
            onEdit?.let { edit ->
                ActionRow(PlaylistEditorIcons.Edit, "Editar playlist", onClick = edit)
            }
            onReorder?.let {
                ActionRow(Icons.Rounded.SwapVert, stringResource(R.string.reorder_songs), onClick = it)
            }
            if (onDelete != null) {
                if (confirmingDelete) {
                    ActionRow(
                        icon = browsePlaylistDeleteIcon(),
                        label = stringResource(R.string.delete_playlist_confirmation, target.title),
                        tint = MaterialTheme.colorScheme.error,
                        onClick = onDelete,
                    )
                } else {
                    ActionRow(browsePlaylistDeleteIcon(), stringResource(R.string.delete_playlist)) { confirmingDelete = true }
                }
            }
            if (onDeleteDownload != null) {
                if (confirmingDeleteDownload) {
                    ActionRow(
                        icon = browsePlaylistDeleteIcon(),
                        label = stringResource(R.string.delete_download_confirmation, target.title),
                        tint = MaterialTheme.colorScheme.error,
                        onClick = onDeleteDownload,
                    )
                } else {
                    ActionRow(browsePlaylistDeleteIcon(), stringResource(R.string.delete_download)) {
                        confirmingDeleteDownload = true
                    }
                }
            }
        }
    }
}

/** Which release the sheet is about: the same row the shelf card was. */
@Composable
private fun BrowseSheetHeader(
    target: BrowseTarget,
    artwork: (@Composable () -> Unit)? = null,
) {
    val shape = if (target.type == BrowseType.ARTIST) CircleShape else RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("native-solid-browse-header")
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(80.dp)
                .clip(shape)
                .thumbnailBorder(shape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (artwork != null) artwork()
            else AsyncImage(
                model = target.thumbnailUrl.artworkAt(ROW_ART_PX),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = target.title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                // A card frequently has no subtitle at all, and the kind of
                // thing it is beats a blank line under the title. A card of
                // unknown kind has neither, and gets the track count instead —
                // which by then is the one thing actually known about it.
                text = target.subtitle.ifBlank {
                    target.type.localizedNoun().replaceFirstChar { it.uppercase(Locale.getDefault()) }.ifBlank {
                        target.songs.size.takeIf { it > 0 }
                            ?.let { pluralStringResource(R.plurals.song_count_plural, it, it) }
                            .orEmpty()
                    }
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * What to call the thing the sheet is about, in a sentence. [BrowseType.OTHER]
 * is a home card nobody has identified yet — "Open" without a noun is still a
 * true label for it, and guessing "album" would not be.
 */
@Composable
private fun BrowseType.localizedNoun(): String = when (this) {
    BrowseType.ALBUM -> stringResource(R.string.album)
    BrowseType.PLAYLIST -> stringResource(R.string.playlist)
    BrowseType.ARTIST -> stringResource(R.string.artist)
    BrowseType.OTHER -> ""
}

@Composable
private fun BrowseType.localizedOpenLabel(): String = when (this) {
    BrowseType.ALBUM -> stringResource(R.string.open_album)
    BrowseType.ARTIST -> stringResource(R.string.open_artist)
    BrowseType.PLAYLIST -> stringResource(R.string.open_playlist)
    BrowseType.OTHER -> stringResource(R.string.open)
}
