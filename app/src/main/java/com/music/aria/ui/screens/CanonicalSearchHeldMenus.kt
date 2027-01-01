package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.model.BrowseType
import com.music.aria.playback.CanonicalCollectionIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.music.aria.sharedui.resources.Res
import com.music.aria.sharedui.resources.apple_search_view_details
import com.music.aria.ui.components.BrowseActionsSheet
import com.music.aria.ui.components.CanonicalTrackContextMenu
import com.music.aria.ui.components.catalogTrackMenuEntries
import com.music.aria.ui.components.BrowseTarget
import com.music.aria.ui.components.HeldContextMenu
import com.music.aria.ui.components.HeldItem
import com.music.aria.ui.components.SongActionsPresentation
import dev.chrisbanes.haze.HazeState
import org.jetbrains.compose.resources.stringResource

/** Public catalog metadata is not an audio source, regardless of a Room hit. */
internal fun canonicalSearchHeldQueueAllowed(@Suppress("UNUSED_PARAMETER") row: CanonicalCatalogSearchRow): Boolean =
    false

internal fun canonicalSearchHeldCanAddToPlaylist(kind: CanonicalSearchKind): Boolean =
    kind == CanonicalSearchKind.RECORDING || kind == CanonicalSearchKind.RELEASE ||
        kind == CanonicalSearchKind.RELEASE_GROUP

/** A no-op download row is a false capability and must never be shown. */
internal fun canonicalSearchHeldShowsDownload(@Suppress("UNUSED_PARAMETER") kind: CanonicalSearchKind): Boolean =
    false

private fun canonicalSearchBrowseType(kind: CanonicalSearchKind): BrowseType = when (kind) {
    CanonicalSearchKind.ARTIST -> BrowseType.ARTIST
    CanonicalSearchKind.RELEASE, CanonicalSearchKind.RELEASE_GROUP -> BrowseType.ALBUM
    CanonicalSearchKind.RECORDING -> BrowseType.OTHER
}

/** Long press uses the same label-first, icon-trailing entity rows as detail overflow. */
@Composable
internal fun CanonicalSearchHeldMenus(
    catalogRow: CanonicalCatalogSearchRow?,
    catalogOrigin: HeldItem?,
    publicPlaylist: CanonicalPublicPlaylistSearchRow?,
    publicPlaylistOrigin: HeldItem?,
    hazeState: HazeState,
    bottomChromeClearance: Dp = 100.dp,
    hostProvidesBlur: Boolean = false,
    plateTint: Color? = null,
    onDismissCatalog: () -> Unit,
    onDismissPublicPlaylist: () -> Unit,
    onOpenCatalog: (CanonicalCatalogSearchRow) -> Unit,
    onOpenPublicPlaylist: (CanonicalPublicPlaylistSearchRow) -> Unit,
    onAddCatalogToPlaylist: (CanonicalCatalogSearchRow) -> Unit,
    onAddPublicPlaylistToPlaylist: (CanonicalPublicPlaylistSearchRow) -> Unit,
    onRateCatalog: (CanonicalCatalogSearchRow) -> Unit,
    onRatePublicPlaylist: (CanonicalPublicPlaylistSearchRow) -> Unit,
    onPinCatalog: (CanonicalCatalogSearchRow) -> Unit,
    onPinPublicPlaylist: (CanonicalPublicPlaylistSearchRow) -> Unit,
    onShareCatalog: (CanonicalCatalogSearchRow) -> Unit,
    onSharePublicPlaylist: (CanonicalPublicPlaylistSearchRow) -> Unit,
    onCatalogTrackPlayback: ((CanonicalCollectionIntent) -> Unit)? = null,
    onCatalogAlbumPlayback: ((CanonicalCatalogSearchRow, CanonicalCollectionIntent, Boolean) -> Unit)? = null,
    onGenreStation: ((CanonicalCatalogSearchRow) -> Unit)? = null,
    stationLabel: String? = null,
    onPublicPlaylistPlayback: ((CanonicalPublicPlaylistSearchRow, CanonicalCollectionIntent, Boolean) -> Unit)? = null,
    onRecordingStation: ((CanonicalCatalogSearchRow) -> Unit)? = null,
) {
    val details = stringResource(Res.string.apple_search_view_details)
    val context = LocalContext.current
    val catalogRepository = remember(context) {
        CatalogMetadataPinRepository.get(context.applicationContext)
    }
    val publicRepository = remember(context) {
        LibraryPlaylistPinRepository.get(context.applicationContext)
    }
    val catalogPins by catalogRepository.pins.collectAsStateWithLifecycle()
    val publicPins by publicRepository.pins.collectAsStateWithLifecycle()

    // A metadata row alone grants nothing. On this explicit hold only, probe
    // the same local-only planner used by the eventual revalidated action.
    val localPlaybackAvailable by produceState(false, catalogRow, catalogOrigin, onCatalogTrackPlayback != null) {
        value = false
        val row = catalogRow?.takeIf { it.kind == CanonicalSearchKind.RECORDING &&
            isVerifiedCatalogRecordingId(it.musicBrainzId) } ?: return@produceState
        if (onCatalogTrackPlayback == null || catalogOrigin == null) return@produceState
        value = try {
            withContext(Dispatchers.IO) {
                catalogLibraryPlaybackGate(context.applicationContext).plan(
                    CatalogLibraryTrackReference("musicbrainz", row.musicBrainzId,
                        row.recordingTitle ?: row.title, row.subtitle.orEmpty(), row.durationMs),
                    CanonicalCollectionIntent.PLAY_NOW,
                ) != null
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { false }
    }

    HeldContextMenu(
        item = catalogRow,
        held = catalogOrigin,
        hazeState = hazeState,
        bottomChromeClearance = bottomChromeClearance,
        hostProvidesBlur = hostProvidesBlur,
        plateTint = plateTint,
        onDismiss = onDismissCatalog,
        onPreviewClick = { row -> onDismissCatalog(); onOpenCatalog(row) },
    ) { row ->
        val route = "catalog:${row.kind.name}:${row.musicBrainzId}"
        val verified = isVerifiedCatalogRecordingId(row.musicBrainzId)
        val pin = CatalogMetadataPin(
            browseId = route,
            title = row.title.trim().take(240),
            subtitle = row.subtitle.orEmpty().take(240),
            artworkUrl = trustedCatalogMetadataPinArtwork(row.artworkUri),
        )
        fun playbackAction(intent: CanonicalCollectionIntent): (() -> Unit)? {
            val execute = onCatalogTrackPlayback ?: return null
            if (!localPlaybackAvailable || !verified || row.kind != CanonicalSearchKind.RECORDING) return null
            return { onDismissCatalog(); execute(intent) }
        }
        val playback = catalogCollectionPlaybackActions { command ->
            onCatalogAlbumPlayback?.takeIf {
                verified && row.kind in setOf(CanonicalSearchKind.RELEASE, CanonicalSearchKind.RELEASE_GROUP)
            }?.let { execute ->
                { onDismissCatalog(); execute(row, command.intent, command.shuffle) }
            }
        }
        val addToPlaylist: (() -> Unit)? = if (verified && canonicalSearchHeldCanAddToPlaylist(row.kind)) {
            { onDismissCatalog(); onAddCatalogToPlaylist(row) }
        } else null
        val editRating: (() -> Unit)? = if (verified) {
            { onDismissCatalog(); onRateCatalog(row) }
        } else null
        val openDetails: () -> Unit = { onDismissCatalog(); onOpenCatalog(row) }
        val share: (() -> Unit)? = if (verified) {
            { onDismissCatalog(); onShareCatalog(row) }
        } else null
        val pinned = catalogPins.any { it.browseId == route }
        val togglePin: (() -> Unit)? = if (validCatalogMetadataPin(pin)) {
            { onDismissCatalog(); onPinCatalog(row) }
        } else null
        if (row.kind == CanonicalSearchKind.RECORDING) {
            CanonicalTrackContextMenu(
                catalogTrackMenuEntries(
                    stationLabel = stationLabel,
                    onRecordingStation = onRecordingStation?.takeIf { verified }?.let { start ->
                        { onDismissCatalog(); start(row) }
                    },
                    onGenreStation = onGenreStation?.let { start -> { onDismissCatalog(); start(row) } },
                    onPlay = playbackAction(CanonicalCollectionIntent.PLAY_NOW),
                    onPlayNext = playbackAction(CanonicalCollectionIntent.ADD_NEXT),
                    onAddToQueue = playbackAction(CanonicalCollectionIntent.ADD_TO_QUEUE),
                    onAddToPlaylist = addToPlaylist,
                    onEditRating = editRating,
                    openLabel = details,
                    onOpen = openDetails,
                    onShare = share,
                    isPinned = pinned,
                    onTogglePin = togglePin,
                ),
                compact = false,
                scrollableMenu = true,
            )
        } else BrowseActionsSheet(
            target = BrowseTarget(
                browseId = route,
                title = row.title,
                subtitle = row.subtitle.orEmpty(),
                type = canonicalSearchBrowseType(row.kind),
                fromCard = false,
            ),
            presentation = SongActionsPresentation.Menu,
            onPlay = playback.play,
            onShuffle = playback.shuffle,
            onPlayNext = playback.playNext,
            onAddToQueue = playback.queue,
            onOpenLabel = details,
            onOpen = openDetails,
            onAddToPlaylist = addToPlaylist,
            onEditRating = editRating,
            isPinned = pinned,
            onTogglePin = togglePin,
            onShare = share,
            // Downloads remain out of scope; playback uses the local planner.
        )
    }

    HeldContextMenu(
        item = publicPlaylist,
        held = publicPlaylistOrigin,
        hazeState = hazeState,
        bottomChromeClearance = bottomChromeClearance,
        hostProvidesBlur = hostProvidesBlur,
        plateTint = plateTint,
        onDismiss = onDismissPublicPlaylist,
        onPreviewClick = { row -> onDismissPublicPlaylist(); onOpenPublicPlaylist(row) },
    ) { row ->
        val pin = LibraryPlaylistPin("public:${row.mbid}", row.title, row.creator)
        val verified = canonicalPublicPlaylistRatingTarget(row.mbid) != null
        val playback = catalogCollectionPlaybackActions { command ->
            onPublicPlaylistPlayback?.takeIf { verified }?.let { execute ->
                {
                    // Start the read while the held row is still admitted.
                    execute(row, command.intent, command.shuffle)
                    onDismissPublicPlaylist()
                }
            }
        }
        BrowseActionsSheet(
            target = BrowseTarget(
                browseId = "public:${row.mbid}",
                title = row.title,
                subtitle = row.creator,
                type = BrowseType.PLAYLIST,
                fromCard = false,
            ),
            presentation = SongActionsPresentation.Menu,
            onPlay = playback.play,
            onShuffle = playback.shuffle,
            onPlayNext = playback.playNext,
            onAddToQueue = playback.queue,
            onOpenLabel = details,
            onOpen = { onDismissPublicPlaylist(); onOpenPublicPlaylist(row) },
            onAddToPlaylist = if (verified) {
                { onDismissPublicPlaylist(); onAddPublicPlaylistToPlaylist(row) }
            } else null,
            onEditRating = if (verified) {
                { onDismissPublicPlaylist(); onRatePublicPlaylist(row) }
            } else null,
            isPinned = publicPins.any { it.id == pin.id },
            onTogglePin = if (validLibraryPlaylistPin(pin)) {
                { onDismissPublicPlaylist(); onPinPublicPlaylist(row) }
            } else null,
            onShare = if (verified) {
                { onDismissPublicPlaylist(); onSharePublicPlaylist(row) }
            } else null,
            // Playlist metadata resolves to verified local recordings only.
        )
    }
}
