package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.model.BrowseType
import com.music.aria.playback.CanonicalCollectionIntent
import com.music.aria.ui.MainViewModel
import com.music.aria.ui.amsSearchRow
import com.music.aria.ui.amsSearchTrack
import com.music.aria.ui.components.BrowseActionsSheet
import com.music.aria.ui.components.CanonicalTrackContextMenu
import com.music.aria.ui.components.catalogTrackMenuEntries
import com.music.aria.ui.components.BrowseTarget
import com.music.aria.ui.components.HeldContextMenu
import com.music.aria.ui.components.HeldItem
import com.music.aria.ui.components.LongPressOrigin
import com.music.aria.ui.components.SongActionsPresentation
import dev.chrisbanes.haze.HazeState

internal data class AmsSearchHeldTarget(
    val row: AppleEditorialSearchRow? = null,
    val track: AppleEditorialTrackSearchRow? = null,
) {
    val id get() = row?.browseId ?: track?.key.orEmpty()
    val title get() = row?.title ?: track?.title.orEmpty()
    val credit get() = row?.artistName ?: track?.artistName.orEmpty()
    val art get() = row?.artworkUri ?: track?.artworkUri
    val storeUrl get() = appleMusicWebVerifiedRouteUrl(row?.appleStoreUrl ?: track?.appleStoreUrl,id)
    val type get() = if (row?.kind == AppleEditorialSearchKind.ARTIST) BrowseType.ARTIST
        else if (row != null) BrowseType.ALBUM else BrowseType.OTHER
}

internal class AmsSearchHeldState {
    var target by mutableStateOf<AmsSearchHeldTarget?>(null)
        private set
    var origin by mutableStateOf<HeldItem?>(null)
        private set
    val visible get() = target != null && origin != null
    fun hold(row: AppleEditorialSearchRow) {
        val itunesAlbum = com.music.aria.ui.AppleCatalogBrowseRoute.parse(row.browseId)?.kind ==
            com.music.aria.data.catalog.metadata.ItunesCatalogItemType.ALBUM
        if (!row.browseId.startsWith("apple_music_web:") && !itunesAlbum) return
        origin = LongPressOrigin.consume()
        target = AmsSearchHeldTarget(row=row)
    }
    fun holdTrack(row: AppleEditorialTrackSearchRow) {
        val itunesTrack = com.music.aria.ui.AppleCatalogBrowseRoute.parse(row.key)?.kind ==
            com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK
        if (!row.key.startsWith("apple_music_web:") && !itunesTrack) return
        origin = LongPressOrigin.consume()
        target = AmsSearchHeldTarget(track=row)
    }
    fun dismiss() { target = null }
}

/** A dialog can outlive menu dismissal, but not the admission of its exact target. */
internal fun <T : Any> admittedHeldAction(target: T?, allowed: (T) -> Boolean): T? =
    target?.takeIf(allowed)

/** Local entity actions outlive the lifted card and never imply a MediaAsset. */
private data class AmsHeldRating(val spec: CanonicalCatalogEntityMenuSpec, val artwork: String?)

@Composable
private fun AmsHeldRatingDialog(rating: AmsHeldRating?, isCurrent: () -> Boolean, dismiss: () -> Unit) {
    if (rating != null) CanonicalCatalogEntityRatingDialog(
        target = rating.spec.ratingTarget, title = rating.spec.ratingLabel,
        artworkUrl = rating.artwork, onDismiss = dismiss, isCurrent = isCurrent,
    )
}

@Composable
private fun AmsHeldTrackShare(
    title: String, credit: String, sourceUrl: String?,
    allowed: () -> Boolean, dismiss: () -> Unit,
): () -> Unit {
    val context = LocalContext.current
    return {
        if (allowed()) {
            dismiss()
            val text = buildString {
                append(title)
                if (credit.isNotBlank()) append(" — ").append(credit)
                sourceUrl?.let { append("\n").append(it) }
            }
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            context.startActivity(Intent.createChooser(share, "Compartilhar catálogo"))
        }
    }
}

/** The same lifted bitmap, neutral blur and local entity actions used for MB. */
@Composable
internal fun AmsSearchHeldMenu(
    held: AmsSearchHeldState,
    viewModel: MainViewModel,
    hazeState: HazeState,
    bottomChromeClearance: Dp,
    searchRouteActive: Boolean,
    onCollectionPlayback: AmsCardCollectionPlayback? = null,
    onItunesAlbumPlayback: ((String, String, CanonicalCollectionIntent, Boolean, () -> Boolean) -> Unit)? = null,
    onPreviewPlay: ((com.music.aria.data.model.Song) -> Unit)? = null,
    onPreviewNext: ((com.music.aria.data.model.Song) -> Unit)? = null,
    onPreviewQueue: ((com.music.aria.data.model.Song) -> Unit)? = null,
    onLibraryTrackAction: ((CatalogLibraryTrackReference, CanonicalCollectionIntent, () -> Boolean, () -> Unit) -> Unit)? = null,
) {
    val context = LocalContext.current
    val session = viewModel.appleMusicWebSearchUi
    val snapshot by session.state.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current
    val previewPolicy = com.music.aria.data.providers.ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val previewAllowed = previewPolicy != null && amsPreviewPlaybackAllowed(com.music.aria.data.providers.ProviderRuntime.gateOrNull())
    val routeActive by androidx.compose.runtime.rememberUpdatedState(searchRouteActive)
    var pendingTarget by remember { mutableStateOf<AmsSearchHeldTarget?>(null) }
    var rating by remember { mutableStateOf<AmsHeldRating?>(null) }
    var recordingRating by remember { mutableStateOf<CatalogMetadataRecordingLabel?>(null) }
    var recordingPlaylist by remember { mutableStateOf<CatalogMetadataRecordingLabel?>(null) }
    var collection by remember { mutableStateOf<AmsSearchHeldTarget?>(null) }
    fun allowed(target: AmsSearchHeldTarget): Boolean {
        if (!routeActive) return false
        val itunesTrack = target.track?.takeIf { it.key.startsWith("itunes:") }
        if (itunesTrack != null) return viewModel.isCurrentItunesTrackSearchRow(itunesTrack)
        val itunesAlbum = target.row?.takeIf { it.browseId.startsWith("itunes:") }
        if (itunesAlbum != null) return viewModel.isCurrentItunesAlbumSearchRow(itunesAlbum)
        val live = session.state.value
        return live.selected && session.current() && session.admittedItems().any { item ->
            (target.row != null && amsSearchRow(item) == target.row) ||
                (target.track != null && amsSearchTrack(item) == target.track)
        }
    }
    val admitted = admittedHeldAction(pendingTarget) { allowed(it) }
    LaunchedEffect(pendingTarget, admitted) {
        if (admitted == null) {
            pendingTarget = null; rating = null; recordingRating = null
            recordingPlaylist = null; collection = null
        }
    }
    if (admitted != null) {
        AmsHeldRatingDialog(rating, { allowed(admitted) }) { rating = null; pendingTarget = null }
        recordingRating?.let { CanonicalMetadataRecordingRatingDialog(it.recordingId,{ recordingRating=null; pendingTarget=null },it, isCurrent = { allowed(admitted) }, hazeState = hazeState) }
        recordingPlaylist?.let { CanonicalMetadataRecordingPlaylistPicker(it.recordingId,it.title,it.artist, isCurrent = { allowed(admitted) }) { recordingPlaylist=null; pendingTarget=null } }
        collection?.let { selected ->
            CanonicalSearchMetadataPlaylistPicker(
                CatalogSearchPlaylistTarget(null,selected.id,selected.title,selected.credit),
                onDismiss={ collection=null; pendingTarget=null },
                isCurrent={ allowed(admitted) },
                loadSourceLabels={ if (allowed(selected)) viewModel.loadAmsCollectionLabels(selected.id) else null },
            )
        }
    }
    val target = held.target?.takeIf { allowed(it) }
    LaunchedEffect(target,held.target) {
        if (target == null && held.target != null) held.dismiss()
    }
    fun open(item: AmsSearchHeldTarget) {
        if (!allowed(item)) return
        held.dismiss()
        item.row?.let(viewModel::openAppleEditorialEntry)
        item.track?.let(viewModel::openAppleEditorialTrackAlbum)
    }
    HeldContextMenu(
        item=target,held=held.origin,hazeState=hazeState,
        bottomChromeClearance=bottomChromeClearance,hostProvidesBlur=true,
        onDismiss=held::dismiss,onPreviewClick=::open,
    ) { item ->
        val recording = amsLocalRecordingLabel(item.id,item.title,item.credit)
        val preview = item.track?.takeIf { it.key.startsWith("apple_music_web:") }
            ?.let(::amsSearchPreviewSong).takeIf { previewAllowed }
        val reference = item.track?.let { track ->
            val provider = when {
                com.music.aria.playback.AmsPreviewRoute.fromScopedId(track.key) != null -> "apple_music_web"
                com.music.aria.ui.AppleCatalogBrowseRoute.parse(track.key)?.kind ==
                    com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK -> "itunes"
                else -> null
            }
            provider?.let { CatalogLibraryTrackReference(it, track.key, track.title,
                track.artistName, track.durationMs, track.recordingIsrc) }
        }
        fun action(intent: CanonicalCollectionIntent, callback: ((com.music.aria.data.model.Song) -> Unit)?): (() -> Unit)? {
            val local = onLibraryTrackAction
            if (local == null || reference == null) {
                return if (callback == null || preview == null) null else ({
                    if (allowed(item) && amsPreviewPlaybackAllowed(com.music.aria.data.providers.ProviderRuntime.gateOrNull())) {
                        held.dismiss(); callback(preview)
                    }
                })
            }
            return {
                if (allowed(item)) {
                    held.dismiss()
                    local(reference, intent, { allowed(item) }) {
                        if (preview != null && callback != null &&
                            amsPreviewPlaybackAllowed(com.music.aria.data.providers.ProviderRuntime.gateOrNull())) callback(preview)
                        else android.widget.Toast.makeText(context, "Faixa indisponível na biblioteca.",
                            android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        if (canonicalCatalogEntityMenuSpec(item.id,item.storeUrl) != null) {
            CanonicalCatalogEntityMenuBody(
                browseId=item.id,title=item.title,subtitle=item.credit,artworkUrl=item.art,
                sourceStoreUrl=item.storeUrl,onDismiss=held::dismiss,
                onRate={ pendingTarget=item; rating=AmsHeldRating(it,item.art) },
                onOpen={ open(item) },onOpenLabel="Ver detalhes",isCurrent={ allowed(item) },
                onLocalCollectionAction = onItunesAlbumPlayback?.takeIf {
                    item.id.startsWith("itunes:") && item.type == BrowseType.ALBUM
                }?.let { execute ->
                    { intent, shuffle -> execute(item.id, item.title, intent, shuffle) { allowed(item) } }
                },
                onAddAmsCollection={ pendingTarget=item; collection=item },
                onAmsPlay=amsCardCollectionAction(item.id,item.title,AmsCollectionPlaybackAction.PLAY,(previewAllowed || onCollectionPlayback != null),onCollectionPlayback) { allowed(item) },
                onAmsShuffle=amsCardCollectionAction(item.id,item.title,AmsCollectionPlaybackAction.SHUFFLE,(previewAllowed || onCollectionPlayback != null),onCollectionPlayback) { allowed(item) },
                onAmsPlayNext=amsCardCollectionAction(item.id,item.title,AmsCollectionPlaybackAction.NEXT,(previewAllowed || onCollectionPlayback != null),onCollectionPlayback) { allowed(item) },
                onAmsAddToQueue=amsCardCollectionAction(item.id,item.title,AmsCollectionPlaybackAction.QUEUE,(previewAllowed || onCollectionPlayback != null),onCollectionPlayback) { allowed(item) },
            )
        } else {
            val playAction = action(CanonicalCollectionIntent.PLAY_NOW,onPreviewPlay)
            val nextAction = action(CanonicalCollectionIntent.ADD_NEXT,onPreviewNext)
            val queueAction = action(CanonicalCollectionIntent.ADD_TO_QUEUE,onPreviewQueue)
            val openAction: () -> Unit = { open(item) }
            val ratingAction: (() -> Unit)? = recording?.let { { if (allowed(item)) { held.dismiss(); pendingTarget=item; recordingRating=it } } }
            val playlistAction: (() -> Unit)? = recording?.let { { if (allowed(item)) { held.dismiss(); pendingTarget=item; recordingPlaylist=it } } }
            val shareAction = AmsHeldTrackShare(item.title,item.credit,item.storeUrl,{ allowed(item) },held::dismiss)
            val sourceAction: (() -> Unit)? = item.storeUrl?.let { link ->
                { if (allowed(item)) { held.dismiss(); runCatching { uri.openUri(link) }; Unit } }
            }
            if (item.track != null) {
                CanonicalTrackContextMenu(
                    catalogTrackMenuEntries(
                        onPlay=playAction,
                        onPlayNext=nextAction,
                        onAddToQueue=queueAction,
                        onOpen=openAction,
                        onEditRating=ratingAction,
                        onAddToPlaylist=playlistAction,
                        onShare=shareAction,
                        onViewSource=sourceAction,
                        openAlbum=true,
                        openLabel=if (item.track != null) "Abrir álbum" else "Ver detalhes",
                        sourceLabel="Abrir no Apple Music",
                    ),
                    compact = false,
                    scrollableMenu = true,
                )
            } else BrowseActionsSheet(
                target=BrowseTarget(browseId=item.id,title=item.title,subtitle=item.credit,
                    thumbnailUrl=item.art,type=item.type,fromCard=false),
                presentation=SongActionsPresentation.Menu,
                onPlay=playAction,
                onPlayNext=nextAction,
                onAddToQueue=queueAction,
                onOpen=openAction,
                onEditRating=ratingAction,
                onAddToPlaylist=playlistAction,
                onShare=shareAction,
                onViewSource=sourceAction,
                onOpenLabel=if (item.track != null) "Abrir álbum" else "Ver detalhes",
                viewSourceLabel="Abrir no Apple Music",
            )
        }
    }
}

/** Context is captured with the lifted card, not reconstructed by title. */
internal data class AmsShelfHoldScope(val tab: Int, val genre: String?, val detail: String?, val chart: String? = null)
internal data class AmsShelfHeldTarget(
    val scope: AmsShelfHoldScope,
    val card: com.music.aria.data.model.ShelfItem? = null,
    val track: NativeMetadataTrack? = null,
    val fromCommunity: Boolean = false,
    val communityProof: Any? = null,
) {
    init {
        require((card != null) != (track != null))
        require(!fromCommunity || (card != null && communityProof != null))
    }
}
internal class AmsShelfHeldState {
    var target by mutableStateOf<AmsShelfHeldTarget?>(null)
        private set
    var origin by mutableStateOf<HeldItem?>(null)
        private set
    val visible get() = target != null && origin != null
    fun hold(
        card: com.music.aria.data.model.ShelfItem, scope: AmsShelfHoldScope,
        fromCommunity: Boolean = false, communityProof: Any? = null,
    ) {
        val song = scope.detail == null && com.music.aria.ui.amsSongStorefront(card.browseId) != null &&
            appleMusicWebVerifiedRouteUrl(card.appleStoreUrl,card.browseId) != null
        if ((!song && com.music.aria.ui.AppleMusicWebNativeRoute.parse(card.browseId) == null) ||
            card.videoId != null || card.title.isBlank() || (fromCommunity && communityProof == null)) {
            LongPressOrigin.consume()?.releaseLift()
            return
        }
        origin = LongPressOrigin.consume()
        if (origin == null) return
        target = AmsShelfHeldTarget(scope,card=card,fromCommunity=fromCommunity,communityProof=communityProof)
    }
    fun holdTrack(track: NativeMetadataTrack, scope: AmsShelfHoldScope) {
        val itunes = com.music.aria.ui.AppleCatalogBrowseRoute.parse(track.key)?.kind ==
            com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK &&
            scope.detail?.startsWith("itunes:") == true
        val ams = scope.detail?.startsWith("apple_music_web:") == true &&
            com.music.aria.ui.amsSongStorefront(track.key) != null
        if (!ams && !itunes) {
            LongPressOrigin.consume()?.releaseLift()
            return
        }
        origin = LongPressOrigin.consume()
        if (origin == null) return
        target = AmsShelfHeldTarget(scope,track=track)
    }
    fun dismiss() { target = null }
}

/** Use the same lifted native menu as search and MB, not the toolbar popup. */
@Composable
internal fun AmsShelfHeldMenu(
    held: AmsShelfHeldState,
    allowed: (AmsShelfHeldTarget) -> Boolean,
    onOpen: (AmsShelfHeldTarget) -> Unit,
    hazeState: HazeState,
    bottomChromeClearance: Dp,
    loadCollection: (suspend (String) -> List<CatalogMetadataRecordingLabel>?)? = null,
    onLocalCollectionAction: ((String, String, CanonicalCollectionIntent, Boolean, () -> Boolean) -> Unit)? = null,
    isLocalCollectionAvailable: (String) -> Boolean = { false },
    onCollectionPlayback: AmsCardCollectionPlayback? = null,
    onPreviewPlay: ((com.music.aria.data.model.Song) -> Unit)? = null,
    onPreviewNext: ((com.music.aria.data.model.Song) -> Unit)? = null,
    onPreviewQueue: ((com.music.aria.data.model.Song) -> Unit)? = null,
    onLibraryTrackAction: ((CatalogLibraryTrackReference, CanonicalCollectionIntent, () -> Boolean, () -> Unit) -> Unit)? = null,
) {
    val context = LocalContext.current
    val latestAllowed by androidx.compose.runtime.rememberUpdatedState(allowed)
    val latestOpen by androidx.compose.runtime.rememberUpdatedState(onOpen)
    val uri = LocalUriHandler.current
    val previewPolicy = com.music.aria.data.providers.ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val previewAllowed = previewPolicy != null && amsPreviewPlaybackAllowed(com.music.aria.data.providers.ProviderRuntime.gateOrNull())
    var pendingTarget by remember { mutableStateOf<AmsShelfHeldTarget?>(null) }
    var rating by remember { mutableStateOf<AmsHeldRating?>(null) }
    var recordingRating by remember { mutableStateOf<CatalogMetadataRecordingLabel?>(null) }
    var recordingPlaylist by remember { mutableStateOf<CatalogMetadataRecordingLabel?>(null) }
    var collection by remember { mutableStateOf<com.music.aria.data.model.ShelfItem?>(null) }
    val admitted = admittedHeldAction(pendingTarget, latestAllowed)
    LaunchedEffect(pendingTarget, admitted) {
        if (admitted == null) {
            pendingTarget = null; rating = null; recordingRating = null
            recordingPlaylist = null; collection = null
        }
    }
    if (admitted != null) {
        AmsHeldRatingDialog(rating, { latestAllowed(admitted) }) { rating = null; pendingTarget = null }
        recordingRating?.let { CanonicalMetadataRecordingRatingDialog(it.recordingId,{ recordingRating=null; pendingTarget=null },it, isCurrent = { latestAllowed(admitted) }, hazeState = hazeState) }
        recordingPlaylist?.let { CanonicalMetadataRecordingPlaylistPicker(it.recordingId,it.title,it.artist, isCurrent = { latestAllowed(admitted) }) { recordingPlaylist=null; pendingTarget=null } }
        collection?.let { selected ->
            CanonicalSearchMetadataPlaylistPicker(
                CatalogSearchPlaylistTarget(null,selected.browseId.orEmpty(),selected.title,selected.subtitle),
                onDismiss={ collection=null; pendingTarget=null },
                isCurrent={ latestAllowed(admitted) },
                loadSourceLabels={ if (latestAllowed(admitted)) loadCollection?.invoke(selected.browseId.orEmpty()) else null },
            )
        }
    }
    val target = held.target?.takeIf(latestAllowed)
    LaunchedEffect(target,held.target) {
        if (target == null && held.target != null) held.dismiss()
    }
    fun open(item: AmsShelfHeldTarget) {
        if (!latestAllowed(item)) { held.dismiss(); return }
        held.dismiss()
        latestOpen(item)
    }
    HeldContextMenu(
        item=target,held=held.origin,hazeState=hazeState,
        bottomChromeClearance=bottomChromeClearance,hostProvidesBlur=true,
        onDismiss=held::dismiss,onPreviewClick=if (target?.card != null ||
            target?.track?.let { amsDetailCanOpenTrackAlbum(target.scope.detail,it) } == true) ::open else null,
    ) { item ->
        val card = item.card
        val track = item.track
        val id = card?.browseId ?: track?.key
        val route = com.music.aria.ui.AppleMusicWebNativeRoute.parse(id)
        val song = com.music.aria.ui.amsSongStorefront(id) != null
        val canOpenAlbum = track?.let { amsDetailCanOpenTrackAlbum(item.scope.detail,it) } == true
        val link = appleMusicWebVerifiedRouteUrl(card?.appleStoreUrl ?: track?.sourceStoreUrl,id)
        val recording = amsLocalRecordingLabel(id,card?.title ?: track?.title.orEmpty(),card?.subtitle ?: track?.credit.orEmpty())
        val preview = (track?.takeIf { song }?.let { amsHeldPreviewSong(it,item.scope.detail) }
            ?: card?.takeIf { item.scope.detail == null && item.scope.chart == null }
                ?.let(::amsShelfPreviewSong)).takeIf { previewAllowed }
        val provider = when {
            song -> "apple_music_web"
            track != null && com.music.aria.ui.AppleCatalogBrowseRoute.parse(id)?.kind ==
                com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK -> "itunes"
            else -> null
        }
        val reference = id?.takeIf { provider != null }?.let { key ->
            CatalogLibraryTrackReference(provider ?: return@let null, key,
                card?.title ?: track?.title.orEmpty(), card?.subtitle ?: track?.credit.orEmpty(),
                card?.recordingDurationMs ?: track?.durationMs, card?.recordingIsrc ?: track?.recordingIsrc)
        }
        fun action(intent: CanonicalCollectionIntent, callback: ((com.music.aria.data.model.Song) -> Unit)?): (() -> Unit)? {
            val local = onLibraryTrackAction
            if (local == null || reference == null) {
                return if (callback == null || preview == null) null else ({
                    if (latestAllowed(item) && amsPreviewPlaybackAllowed(com.music.aria.data.providers.ProviderRuntime.gateOrNull())) {
                        held.dismiss(); callback(preview)
                    }
                })
            }
            return {
                if (latestAllowed(item)) {
                    held.dismiss()
                    local(reference, intent, { latestAllowed(item) }) {
                        if (preview != null && callback != null &&
                            amsPreviewPlaybackAllowed(com.music.aria.data.providers.ProviderRuntime.gateOrNull())) callback(preview)
                        else android.widget.Toast.makeText(context, "Faixa indisponível na biblioteca.",
                            android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        if (id != null && card != null && canonicalCatalogEntityMenuSpec(id,link) != null) {
            CanonicalCatalogEntityMenuBody(
                browseId=id,title=card.title,subtitle=card.subtitle.orEmpty(),artworkUrl=card.thumbnailUrl,
                sourceStoreUrl=link,onDismiss=held::dismiss,
                onRate={ pendingTarget=item; rating=AmsHeldRating(it,card.thumbnailUrl) },
                onOpen={ open(item) },onOpenLabel="Ver detalhes",isCurrent={ latestAllowed(item) },
                onLocalCollectionAction = onLocalCollectionAction?.takeIf {
                    (route?.kind == com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ALBUM ||
                        route?.kind == com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.PLAYLIST) &&
                        isLocalCollectionAvailable(id)
                }?.let { execute ->
                    { intent, shuffle ->
                        execute(id, card.title, intent, shuffle) { latestAllowed(item) }
                    }
                },
                onAddAmsCollection=loadCollection?.let { { pendingTarget=item; collection=card } },
                onAmsPlay=amsCardCollectionAction(id,card.title,AmsCollectionPlaybackAction.PLAY,(previewAllowed || onCollectionPlayback != null),onCollectionPlayback) { latestAllowed(item) },
                onAmsShuffle=amsCardCollectionAction(id,card.title,AmsCollectionPlaybackAction.SHUFFLE,(previewAllowed || onCollectionPlayback != null),onCollectionPlayback) { latestAllowed(item) },
                onAmsPlayNext=amsCardCollectionAction(id,card.title,AmsCollectionPlaybackAction.NEXT,(previewAllowed || onCollectionPlayback != null),onCollectionPlayback) { latestAllowed(item) },
                onAmsAddToQueue=amsCardCollectionAction(id,card.title,AmsCollectionPlaybackAction.QUEUE,(previewAllowed || onCollectionPlayback != null),onCollectionPlayback) { latestAllowed(item) },
            )
        } else {
            val playAction = action(CanonicalCollectionIntent.PLAY_NOW,onPreviewPlay)
            val nextAction = action(CanonicalCollectionIntent.ADD_NEXT,onPreviewNext)
            val queueAction = action(CanonicalCollectionIntent.ADD_TO_QUEUE,onPreviewQueue)
            val openAction: (() -> Unit)? = if ((card != null && !song) || canOpenAlbum) ({ open(item) }) else null
            val ratingAction: (() -> Unit)? = recording?.let { { if (latestAllowed(item)) { held.dismiss(); pendingTarget=item; recordingRating=it } } }
            val playlistAction: (() -> Unit)? = recording?.let { { if (latestAllowed(item)) { held.dismiss(); pendingTarget=item; recordingPlaylist=it } } }
            val shareAction = AmsHeldTrackShare(card?.title ?: track?.title.orEmpty(),
                card?.subtitle ?: track?.credit.orEmpty(),link,{ latestAllowed(item) },held::dismiss)
            val sourceAction: (() -> Unit)? = link?.let { url ->
                { if (latestAllowed(item)) { held.dismiss(); runCatching { uri.openUri(url) }; Unit } }
            }
            if (track != null || song) {
                CanonicalTrackContextMenu(
                    catalogTrackMenuEntries(
                        onPlay=playAction,
                        onPlayNext=nextAction,
                        onAddToQueue=queueAction,
                        onOpen=openAction,
                        onEditRating=ratingAction,
                        onAddToPlaylist=playlistAction,
                        onShare=shareAction,
                        onViewSource=sourceAction,
                        openAlbum=canOpenAlbum,
                        openLabel=if (canOpenAlbum) "Abrir álbum" else "Ver detalhes",
                        sourceLabel=if (item.fromCommunity) "Abrir página original" else "Abrir no Apple Music",
                    ),
                    compact = false,
                    scrollableMenu = true,
                )
            } else BrowseActionsSheet(
                target=BrowseTarget(browseId=id,title=card?.title ?: track?.title.orEmpty(),
                    subtitle=card?.subtitle ?: track?.credit.orEmpty(),
                    thumbnailUrl=card?.thumbnailUrl ?: track?.artworkUri,
                    type=when {
                        route?.kind == com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ARTIST -> BrowseType.ARTIST
                        route?.kind == com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.PLAYLIST -> BrowseType.PLAYLIST
                        card != null && !song -> BrowseType.ALBUM
                        else -> BrowseType.OTHER
                    },fromCard=false),
                presentation=SongActionsPresentation.Menu,
                onPlay=playAction,
                onPlayNext=nextAction,
                onAddToQueue=queueAction,
                onOpen=openAction,
                onEditRating=ratingAction,
                onAddToPlaylist=playlistAction,
                onShare=shareAction,
                onViewSource=sourceAction,
                onOpenLabel=if (canOpenAlbum) "Abrir álbum" else "Ver detalhes",
                viewSourceLabel=if (item.fromCommunity) "Abrir página original" else "Abrir no Apple Music",
            )
        }
    }
}


/** The source-specific route never changes the native held-card presentation. */
/** Metadata-only menu; the exact native proof is compared again on every action. */
internal data class GenreCommunityHeldProof(
    val proof: Any,
    val openLabel: String,
    val sourceUrl: String? = null,
)

internal class ProviderShelfHeldState {
    var target by mutableStateOf<com.music.aria.data.model.ShelfItem?>(null)
        private set
    var origin by mutableStateOf<HeldItem?>(null)
        private set
    val visible get() = target != null && origin != null
    var communityOrigin by mutableStateOf(false)
        private set
    var communityGenreRoute by mutableStateOf<String?>(null)
        private set
    var communityProof by mutableStateOf<Any?>(null)
        private set

    fun hold(
        card: com.music.aria.data.model.ShelfItem,
        fromCommunity: Boolean = false,
        genreRoute: String? = null,
        proof: Any? = null,
    ) {
        val captured = LongPressOrigin.consume()
        val positionRoute = card.browseId?.startsWith(com.music.aria.ui.DISCOGS_GENRE_RECORDING_ROUTE_PREFIX) == true
        if (captured == null || card.videoId != null ||
            (fromCommunity && (genreRoute.isNullOrBlank() || proof == null)) ||
            (!fromCommunity && !positionRoute && (canonicalCatalogEntityMenuSpec(card.browseId, card.appleStoreUrl) == null ||
                com.music.aria.ui.providerHeldOverflowRoute(card.browseId, true, true) == null))
        ) {
            captured?.releaseLift()
            return
        }
        origin = captured
        communityOrigin = fromCommunity
        communityGenreRoute = genreRoute.takeIf { fromCommunity }
        communityProof = proof.takeIf { fromCommunity }
        target = card
    }

    fun dismiss() { target = null }

    fun reject() {
        origin?.releaseLift()
        origin = null
        target = null
    }
}

@Composable
internal fun ProviderShelfHeldMenu(
    held: ProviderShelfHeldState,
    allowed: (com.music.aria.data.model.ShelfItem) -> Boolean,
    openFor: (com.music.aria.data.model.ShelfItem) -> (() -> Unit)?,
    hazeState: HazeState,
    bottomChromeClearance: Dp,
    discogsRecordingFor: (com.music.aria.data.model.ShelfItem) -> com.music.aria.ui.DiscogsGenreRecordingProof? = { null },
    communityFor: (com.music.aria.data.model.ShelfItem) -> GenreCommunityHeldProof? = { null },
    onAlbumPlayback: ((String, String, CanonicalCollectionIntent, Boolean, () -> Boolean) -> Unit)? = null,
) {
    val uri = LocalUriHandler.current
    val latestRecordingFor by androidx.compose.runtime.rememberUpdatedState(discogsRecordingFor)
    val latestCommunityFor by androidx.compose.runtime.rememberUpdatedState(communityFor)
    val latestAllowed by androidx.compose.runtime.rememberUpdatedState(allowed)
    val latestOpenFor by androidx.compose.runtime.rememberUpdatedState(openFor)
    fun open(card: com.music.aria.data.model.ShelfItem) {
        if (held.communityOrigin && held.target != card) return
        if (!latestAllowed(card)) return
        val action = latestOpenFor(card) ?: return
        held.dismiss()
        action()
    }
    var ratingCard by remember(held) { mutableStateOf<com.music.aria.data.model.ShelfItem?>(null) }
    var rating by remember(held) { mutableStateOf<AmsHeldRating?>(null) }
    val target = held.target?.takeIf(latestAllowed)
    val ratingAllowed = ratingCard?.let(latestAllowed) == true
    LaunchedEffect(target, held.target, ratingAllowed) {
        if (target == null && held.target != null) held.reject()
        if (!ratingAllowed) { ratingCard = null; rating = null }
    }
    AmsHeldRatingDialog(rating.takeIf { ratingAllowed }, { ratingCard?.let(latestAllowed) == true }) {
        rating = null
        ratingCard = null
    }
    HeldContextMenu(
        item = target, held = held.origin, hazeState = hazeState,
        bottomChromeClearance = bottomChromeClearance, hostProvidesBlur = true,
        onDismiss = held::dismiss,
        onPreviewClick = if (target?.let(latestOpenFor) != null) ::open else null,
    ) { card ->
        if (held.communityOrigin) {
            val proof = latestCommunityFor(card)
            if (proof != null) {
                val current = { held.target == card && latestAllowed(card) && latestCommunityFor(card) == proof }
                BrowseActionsSheet(
                    target = BrowseTarget(
                        browseId = card.browseId.orEmpty(), title = card.title, subtitle = card.subtitle,
                        type = BrowseType.OTHER, fromCard = false,
                    ),
                    presentation = SongActionsPresentation.Menu,
                    onOpenLabel = proof.openLabel,
                    onOpen = { if (current()) open(card) },
                    onShare = AmsHeldTrackShare(card.title, card.subtitle, proof.sourceUrl, current, held::dismiss),
                    onViewSource = proof.sourceUrl?.let { url ->
                        { if (current()) { held.dismiss(); runCatching { uri.openUri(url) }; Unit } }
                    },
                    viewSourceLabel = "Abrir página original",
                )
            }
        } else if (card.browseId?.startsWith(com.music.aria.ui.DISCOGS_GENRE_RECORDING_ROUTE_PREFIX) == true) {
            val proof = latestRecordingFor(card)
            if (proof != null) {
                val source = com.music.aria.ui.discogsNativeAttributionUrl("discogs:release:${proof.releaseId}")
                val current = { latestAllowed(card) && latestRecordingFor(card) == proof }
                CanonicalTrackContextMenu(
                    catalogTrackMenuEntries(
                        openAlbum = true,
                        openLabel = "Abrir álbum",
                        onOpen = { if (current()) open(card) },
                        onShare = AmsHeldTrackShare(card.title, card.subtitle, source, current, held::dismiss),
                        onViewSource = source?.let { url ->
                            { if (current()) { held.dismiss(); runCatching { uri.openUri(url) }; Unit } }
                        },
                        sourceLabel = "Abrir edição no Discogs",
                    ),
                    compact = false,
                    scrollableMenu = true,
                )
            }
        } else CanonicalCatalogEntityMenuBody(
            browseId = card.browseId.orEmpty(), title = card.title,
            subtitle = card.subtitle.orEmpty(), artworkUrl = card.thumbnailUrl,
            sourceStoreUrl = card.appleStoreUrl, onDismiss = held::dismiss,
            onRate = { ratingCard = card; rating = AmsHeldRating(it, card.thumbnailUrl) },
            isCurrent = { latestAllowed(card) },
            onLocalCollectionAction = onAlbumPlayback?.takeIf {
                com.music.aria.ui.AppleCatalogBrowseRoute.parse(card.browseId)?.kind ==
                    com.music.aria.data.catalog.metadata.ItunesCatalogItemType.ALBUM
            }?.let { execute ->
                { intent, shuffle ->
                    execute(card.browseId.orEmpty(), card.title, intent, shuffle) { latestAllowed(card) }
                }
            },
            onOpen = if (latestOpenFor(card) != null) ({ open(card) }) else null,
            onOpenLabel = "Ver detalhes",
        )
    }
}
