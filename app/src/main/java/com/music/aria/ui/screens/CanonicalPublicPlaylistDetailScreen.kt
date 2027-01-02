package com.music.aria.ui.screens

import com.music.aria.data.canvas.VisualArtworkCandidate
import com.music.aria.data.canvas.VisualArtworkPriority
import com.music.aria.data.canvas.VisualArtworkPrefetch
import com.music.aria.data.catalog.CanonicalLocalLibrary
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistTrack

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.ui.components.RowMoreButton
import com.music.aria.data.model.ROW_ART_PX
import com.music.aria.data.model.artworkAt
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistDetail
import com.music.aria.data.model.UiState
import com.music.aria.ui.components.NativeDetailTrackRowLayout
import com.music.aria.ui.components.NativeDetailTrackArtwork
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.components.NativeInlineTextAction
import com.music.aria.ui.components.HeldContextMenu
import com.music.aria.ui.components.HeldItem
import com.music.aria.ui.components.LongPressOrigin
import com.music.aria.ui.theme.rememberArtworkPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Match the rounded 52dp sleeves used by the canonical Library track rows. */
internal fun publicPlaylistTrackCoverShape() = RoundedCornerShape(8.dp)

/** Never label the bounded first 150 entries as the entire public playlist. */
internal fun publicPlaylistLoadedSummary(shown: Int, sourceCount: Int?): String {
    val safeShown = shown.coerceAtLeast(0)
    if (sourceCount == null) return "${safeShown} " +
        if (safeShown == 1) "faixa carregada" else "faixas carregadas"
    val safeCount = sourceCount.coerceAtLeast(safeShown)
    return if (safeShown < safeCount) {
        "Mostrando $safeShown de ${verifiedPlaylistMemberCountSummary(safeCount)}"
    } else verifiedPlaylistMemberCountSummary(safeShown)
}

/** Preserve source positions and the loaded denominator, even for rows with no verified MBID.
 * The playback gate rejects the empty external ID without attempting text resolution.
 */
internal fun publicPlaylistPlaybackReferences(
    tracks: List<ListenBrainzPublicPlaylistTrack>,
): List<CatalogLibraryTrackReference> = tracks.map { track ->
    CatalogLibraryTrackReference(
        "musicbrainz",
        track.recordingMbid?.takeIf(::isVerifiedCatalogRecordingId).orEmpty(),
        track.title,
        track.artist,
    )
}

/** Warm only the first visible public sleeves and the exact hero.
 * The shared Coil planner enforces the same trusted-URL policy everywhere. */
internal fun publicPlaylistWarmupCandidates(
    cover: String?,
    tracks: List<ListenBrainzPublicPlaylistTrack>,
): List<VisualArtworkCandidate> = buildList {
    add(VisualArtworkCandidate(cover, VisualArtworkPriority.HERO, 900))
    tracks.take(8).forEach { track ->
        add(VisualArtworkCandidate(track.artworkUrl,
            VisualArtworkPriority.VISIBLE, ROW_ART_PX))
    }
}

/**
 * The SAME native playlist detail frame and header used by Library playlists.
 * This public read-only adapter never saves a remote list as a user's playlist.
 * Playback resolves the current source reference against the local Library
 * at click time; a metadata row never grants playback by itself.
 */
@Composable
internal fun CanonicalPublicPlaylistDetailScreen(
    playlist: ListenBrainzPublicPlaylist,
    state: UiState<ListenBrainzPublicPlaylistDetail>,
    listState: LazyListState,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onRecordingPlay: (ListenBrainzPublicPlaylistTrack) -> Unit,
    onCollectionPlay: ((List<ListenBrainzPublicPlaylistTrack>, Boolean) -> Unit)? = null,
    searching: Boolean = false,
    onSearchingChange: (Boolean) -> Unit = {},
    query: String = "",
    onQueryChange: (String) -> Unit = {},
    sort: PlaylistLibrarySort = PlaylistLibrarySort.DEFAULT,
    onRecordingAction: ((ListenBrainzPublicPlaylistTrack, com.music.aria.playback.CanonicalCollectionIntent) -> Unit)? = null,
    onRecordingRowPlay: ((List<ListenBrainzPublicPlaylistTrack>, Int) -> Unit)? = null,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current.applicationContext
    val pinRepo = remember(context) { LibraryPlaylistPinRepository.get(context) }
    val playlistPins by pinRepo.pins.collectAsStateWithLifecycle()
    val pinnedId = "public:" + playlist.mbid
    val pinned = playlistPins.any { it.id == pinnedId }
    val ratingTarget = remember(playlist.mbid) { canonicalPublicPlaylistRatingTarget(playlist.mbid) }
    val rating by rememberCanonicalCatalogEntityRating(ratingTarget)
    var editingRating by remember(playlist.mbid) { mutableStateOf(false) }
    if (editingRating && ratingTarget != null) {
        CanonicalCatalogEntityRatingDialog(
            target = ratingTarget, title = "Avaliar playlist",
            onDismiss = { editingRating = false },
        )
    }
    var editingRecording by remember(playlist.mbid) { mutableStateOf<String?>(null) }
    var addingRecording by remember(playlist.mbid) {
        mutableStateOf<Triple<String, String, String>?>(null)
    }
    addingRecording?.let { (recording, title, artist) ->
        CanonicalMetadataRecordingPlaylistPicker(
            recordingId = recording, title = title, artist = artist,
            onDismiss = { addingRecording = null },
        )
    }
    editingRecording?.let { recordingId ->
        CanonicalMetadataRecordingRatingDialog(
            recordingId = recordingId, onDismiss = { editingRecording = null },
        )
    }
    val publicDetail = (state as? UiState.Success)?.data
    val entries = publicDetail?.tracks.orEmpty()
    val artworkWarmup = remember(playlist.mbid, playlist.artworkUrl, entries) {
        publicPlaylistWarmupCandidates(playlist.artworkUrl, entries)
    }
    LaunchedEffect(artworkWarmup) {
        VisualArtworkPrefetch.warm(context, artworkWarmup)
    }
    // Keep original public order and unique row identity even after sorting.
    val visibleEntries = remember(entries, query, sort) {
        val filtered = entries.withIndex().filter { (_, track) ->
            track.title.contains(query, ignoreCase = true) ||
                track.artist.contains(query, ignoreCase = true)
        }
        when (sort) {
            PlaylistLibrarySort.TITLE_ASC -> filtered.sortedWith(
                compareBy<IndexedValue<com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistTrack>> {
                    it.value.title.lowercase()
                }.thenBy { it.index },
            )
            PlaylistLibrarySort.TITLE_DESC -> filtered.sortedWith(
                compareByDescending<IndexedValue<com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistTrack>> {
                    it.value.title.lowercase()
                }.thenBy { it.index },
            )
            PlaylistLibrarySort.DEFAULT -> filtered
        }
    }
    val ids = entries.mapNotNull { it.recordingMbid }.distinct()
    val catalogRows by produceState<List<V2DisplayRow>>(
        initialValue = emptyList(), key1 = playlist.mbid, key2 = ids,
    ) {
        value = if (ids.isEmpty()) emptyList() else try {
            withContext(Dispatchers.IO) {
                canonicalNormalPlaylistSelectedRows(
                    context, ids, CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER,
                ).filter { it.isAvailablePlaylistMember() }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { emptyList() }
    }
    val playableReferences = entries.filter { it.recordingMbid?.let(::isVerifiedCatalogRecordingId) == true }
    val palette = rememberArtworkPalette(imageUrl = playlist.artworkUrl)
    var heldMetadataTrack by remember(playlist.mbid) {
        mutableStateOf<Triple<String, String, String>?>(null)
    }
    var heldMetadataOrigin by remember(playlist.mbid) {
        mutableStateOf<HeldItem?>(null)
    }
    val dismissHeldMetadata: () -> Unit = {
        heldMetadataTrack = null
        heldMetadataOrigin = null
    }
    // Measure once against the actual detail viewport, as canonical albums do.
    // A LazyColumn item has unbounded height, so its own BoxWithConstraints
    // cannot reliably enforce the landscape artwork-height limit.
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val releaseSleeve = nativeReleaseSleeveSize(maxWidth, maxHeight)
    NativePlaylistDetailFrame(
        palette = palette,
        listState = listState,
        bottomPadding = contentPadding.calculateBottomPadding(),
        heldActions = { hazeState ->
            HeldContextMenu(
                item = heldMetadataTrack,
                    entity = { (id, title, artist) ->
                        val art = entries.firstOrNull { it.recordingMbid == id }?.artworkUrl
                            ?: catalogRows.firstOrNull { it.id == id }?.localArtworkUri
                        com.music.aria.ui.components.BrowseTarget(null, title, artist, art, fromCard = false)
                    },
                held = heldMetadataOrigin,
                hazeState = hazeState,
                hostProvidesBlur = true,
                bottomChromeClearance = maxOf(154.dp, contentPadding.calculateBottomPadding()),
                plateTint = palette.elevated,
                onDismiss = dismissHeldMetadata,
                onPreviewClick = if (heldMetadataTrack?.first?.let(::isVerifiedCatalogRecordingId) == true) {
                    { chosen ->
                        dismissHeldMetadata()
                        entries.firstOrNull {
                            it.recordingMbid == chosen.first && it.title == chosen.second &&
                                it.artist == chosen.third
                        }?.let(onRecordingPlay)
                    }
                } else null,
            ) { (recording, title, artist) ->
                CanonicalMetadataRecordingHeldActions(
                    recordingId = recording,
                    title = title,
                    artist = artist,
                    onDismiss = dismissHeldMetadata,
                    onRate = { editingRecording = it },
                    onAddToPlaylist = { id, label, credit ->
                        addingRecording = Triple(id, label, credit)
                    },
                    onPlayback = onRecordingAction?.let { execute ->
                        entries.firstOrNull { it.recordingMbid == recording &&
                            it.title == title && it.artist == artist }?.let { track ->
                            { intent -> execute(track, intent) }
                        }
                    },
                )
            }
        },
    ) {
        item(key = "public-playlist-cover") {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                NativePlaylistDetailHeader(
                    title = playlist.title,
                    credit = playlist.creator,
                    meta = "Playlist",
                    palette = palette,
                    rating = rating,
                    onRate = if (ratingTarget != null) ({ editingRating = true }) else null,
                    sleeveSize = releaseSleeve,
                    artwork = {
                        // The Library's custom-cover branch clips its whole
                        // sleeve, not just the fallback underneath the image.
                        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp))) {
                            CanonicalPlaylistCoverArt(
                                rows = emptyList(), modifier = Modifier.fillMaxSize(),
                            )
                            AsyncImage(
                                model = playlist.artworkUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    },
                    // Resolve the currently loaded source membership against
                    // the local library at click time. No remote audio is queued.
                    actions = {
                        Spacer(Modifier.height(18.dp))
                        NativeReleaseActionRow(
                            onPlay = { onCollectionPlay?.invoke(playableReferences, false) },
                            onShuffle = { onCollectionPlay?.invoke(playableReferences, true) },
                            isLocal = false,
                            compactForAlbum = true,
                            canPlay = onCollectionPlay != null && playableReferences.isNotEmpty(),
                            canShuffle = onCollectionPlay != null && playableReferences.isNotEmpty(),
                            reservePinAction = true,
                            pinTargetLabel = "playlist",
                            isPinnedInLibrary = pinned,
                            onTogglePin = {
                                pinRepo.toggle(LibraryPlaylistPin(
                                    id = pinnedId, title = playlist.title,
                                    creator = playlist.creator,
                                ))
                            },
                        )
                    },
                )
            }
        }
        if (searching || query.isNotBlank()) {
            item(key = "public-playlist-search") {
                NativeDetailSearchField(
                    query = query,
                    onQueryChange = onQueryChange,
                    onClose = {
                        onQueryChange("")
                        onSearchingChange(false)
                    },
                    autoFocus = searching,
                    onFocused = {},
                    palette = palette,
                )
            }
        }
        playlist.description?.takeIf { it.isNotBlank() }?.let { description ->
            item(key = "public-playlist-description") {
                AboutSection(
                    title = "Sobre a playlist",
                    text = description,
                    palette = palette,
                    horizontalPadding = PAGE_GUTTER,
                )
            }
        }
        when (state) {
            UiState.Loading -> item(key = "public-playlist-loading") {
                NativeLoadingSpinner(modifier = Modifier.fillParentMaxHeight(0.62f))
            }
            is UiState.Error -> item(key = "public-playlist-error") {
                Text(state.message, color = palette.onBackgroundVariant,
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER))
                NativeInlineTextAction(
                    label = "Tentar novamente",
                    onClick = onRetry,
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER),
                )
            }
            is UiState.Success -> {
                if (entries.isEmpty()) item(key = "public-playlist-empty") {
                    Text("Esta playlist pública não contém faixas disponíveis.",
                        modifier = Modifier.padding(PAGE_GUTTER),
                        color = palette.onBackgroundVariant)
                }
                items(visibleEntries.size, key = { "public-playlist-track:" + visibleEntries[it].index }) { index ->
                    val indexed = visibleEntries[index]
                    val originalIndex = indexed.index
                    val entry = indexed.value
                    val recordingId = entry.recordingMbid
                    // A cached presentation hint is not an authorization or
                    // a prerequisite for reactive matching at tap time.
                    val playable = recordingId?.let(::isVerifiedCatalogRecordingId) == true
                    val coverUri = entry.artworkUrl
                        ?: catalogRows.firstOrNull { it.id == recordingId }?.localArtworkUri
                    NativeDetailTrackRowLayout(
                        modifier = Modifier.heightIn(min = 68.dp),
                        onClick = if (playable && recordingId != null)
                            ({
                                if (onRecordingRowPlay != null) onRecordingRowPlay(entries, originalIndex)
                                else onRecordingPlay(entry)
                            }) else null,
                        onLongPress = if (recordingId?.let(::isVerifiedCatalogRecordingId) == true)
                            ({
                                LongPressOrigin.consume()?.let { origin ->
                                    heldMetadataOrigin = origin
                                    heldMetadataTrack = Triple(
                                        recordingId!!, entry.title, entry.artist,
                                    )
                                }
                            }) else null,
                        onMore = null,
                        opacity = 1f,
                        leading = {
                            NativeDetailTrackArtwork(showPlayingBars = false) {
                                Box(Modifier.fillMaxSize()) {
                                    NativePlaylistMissingArtwork(Modifier.fillMaxSize())
                                    if (!coverUri.isNullOrBlank()) {
                                        AsyncImage(
                                            model = coverUri.artworkAt(ROW_ART_PX),
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                                .clip(publicPlaylistTrackCoverShape()),
                                        )
                                    }
                                }
                            }
                        },
                        title = {
                            Text(entry.title, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.onBackground)
                        },
                        subtitle = {
                            Text(
                                entry.artist,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = palette.onBackgroundVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        },
                        rating = {},
                        showRatingSlot = false,
                        actions = {},

                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 80.dp),
                        thickness = .5.dp,
                        color = palette.divider,
                    )
                }
            }
        }
        if (state is UiState.Success && query.isBlank()) {
            item(key = "public-playlist-member-summary") {
                NativePlaylistDetailFooter(
                    publicPlaylistLoadedSummary(entries.size, publicDetail?.sourceTrackCount),
                    palette,
                )
            }
        }
    }
    } // End common viewport scope.
}