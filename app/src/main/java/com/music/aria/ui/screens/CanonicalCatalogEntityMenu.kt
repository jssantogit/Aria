package com.music.aria.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.model.BrowseType
import com.music.aria.playback.CanonicalCollectionIntent
import com.music.aria.ui.components.BrowseActionsSheet
import com.music.aria.ui.components.BrowseTarget
import com.music.aria.ui.components.SongActionsPresentation

import android.widget.Toast
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.music.aria.BuildConfig
import com.music.aria.acquisition.a0.A0AndroidAutoConsent
import com.music.aria.download.SoulseekDownloadAction
import com.music.aria.download.Downloads
import com.music.aria.download.DownloadTarget
import com.music.aria.data.settings.AppSettings
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch

/**
 * A catalogue artist/release is an identity and metadata, not an audio asset.
 * The header overflow never receives playback callbacks. A held card may
 * explicitly supply local-first collection actions through the same body.
 * Exact source-owned native albums may request verified download preparation.
 */
internal data class CanonicalCatalogEntityMenuSpec(
    val browseType: BrowseType,
    val ratingTarget: CanonicalEntityRatingTarget,
    val musicBrainzUrl: String,
    val ratingLabel: String,
    val playlistKind: CanonicalSearchKind?,
    val sourceUrl: String? = musicBrainzUrl.takeIf(String::isNotBlank),
    val sourceLabel: String = "Ver no MusicBrainz",
)

/** Only exact native album routes can request edition preparation; groups and artists cannot. */
internal fun canonicalNativeEditionMenuKey(spec:CanonicalCatalogEntityMenuSpec):String? {
    if(spec.ratingTarget.entityType!="ALBUM")return null
    val id=spec.ratingTarget.entityId
    val key=if(spec.playlistKind==CanonicalSearchKind.RELEASE) "musicbrainz:release:$id" else id
    return key.takeIf { com.music.aria.acquisition.a0.A0NativeEditionPreparation.parse(it)!=null }
}

internal fun canonicalCatalogEntityMenuSpec(
    browseId: String?, sourceStoreUrl: String? = null,
): CanonicalCatalogEntityMenuSpec? {
    val target = browseId?.let(::canonicalCatalogEntityRatingTarget) ?: return null
    if (target.entityId.startsWith("apple_music_web:")) {
        val (type,label) = when(target.entityType) {
            "ARTIST" -> BrowseType.ARTIST to "Avaliar artista"
            "ALBUM" -> BrowseType.ALBUM to "Avaliar álbum"
            "PLAYLIST" -> BrowseType.PLAYLIST to "Avaliar playlist"
            else -> return null
        }
        return CanonicalCatalogEntityMenuSpec(type,target,"",label,null,
            sourceUrl=appleMusicWebVerifiedRouteUrl(sourceStoreUrl,browseId),
            sourceLabel="Abrir no Apple Music")
    }
    if (target.entityId.startsWith("itunes:") || target.entityId.startsWith("discogs:")) {
        val isDiscogs = target.entityId.startsWith("discogs:")
        val artist = target.entityType == "ARTIST"
        val source = if (isDiscogs)
            com.music.aria.ui.discogsNativeAttributionUrl(browseId)
        else verifiedAppleDetailStoreUrl(sourceStoreUrl, browseId)
        return CanonicalCatalogEntityMenuSpec(
            browseType = if (artist) BrowseType.ARTIST else BrowseType.ALBUM,
            ratingTarget = target,
            musicBrainzUrl = "",
            ratingLabel = if (artist) "Avaliar artista" else "Avaliar álbum",
            playlistKind = null,
            sourceUrl = source,
            sourceLabel = if (isDiscogs) "Abrir no Discogs" else "Abrir no Apple Music",
        )
    }
    val (type, endpoint, label) = when (target.entityType) {
        "ARTIST" -> Triple(BrowseType.ARTIST, "artist", "Avaliar artista")
        "ALBUM" -> Triple(BrowseType.ALBUM, "release", "Avaliar álbum")
        "RELEASE_GROUP" -> Triple(BrowseType.ALBUM, "release-group", "Avaliar álbum")
        else -> return null
    }
    return CanonicalCatalogEntityMenuSpec(
        browseType = type,
        ratingTarget = target,
        musicBrainzUrl = "https://musicbrainz.org/$endpoint/${target.entityId}",
        ratingLabel = label,
        // Edition and group import requires a verified RecordingId listing.
        // Artists have no unique, bounded track collection to import.
        playlistKind = when (target.entityType) {
            "ALBUM" -> CanonicalSearchKind.RELEASE
            "RELEASE_GROUP" -> CanonicalSearchKind.RELEASE_GROUP
            else -> null
        },
    )
}

/**
 * A menu may stay in the same composition slot while its target changes.
 * A captured request belongs to the original route, not to the newest
 * callback. Disposal permanently retires that route's fence, including
 * A -> B -> A navigation. Read the latest host guard for the same route.
 */
@Composable
internal fun rememberCanonicalNativeEditionRouteCurrent(
    browseId: String,
    isCurrent: () -> Boolean,
): () -> Boolean {
    val latest = rememberUpdatedState(browseId to isCurrent)
    val alive = remember(browseId) { AtomicBoolean(true) }
    DisposableEffect(alive) {
        onDispose { alive.set(false) }
    }
    return remember(browseId, alive) {
        {
            alive.get() && latest.value.let { (key, current) ->
                key == browseId && current()
            } && alive.get()
        }
    }
}

/**
 * Renders *only* verified metadata operations for online artists/releases.
 *
 * The host owns the frosted card, anchor and dismissal. This keeps the
 * catalog, Library and Navidrome action geometry and label order identical,
 * while optional callbacks model their real, source-scoped capabilities.
 * A rating dialog is owned by the caller, which can outlive this menu.
 */
@Composable
internal fun CanonicalCatalogEntityMenuBody(
    browseId: String,
    title: String,
    subtitle: String,
    artworkUrl: String?,
    presentation: SongActionsPresentation = SongActionsPresentation.Menu,
    sourceStoreUrl: String? = null,
    onDismiss: () -> Unit,
    onRate: (CanonicalCatalogEntityMenuSpec) -> Unit,
    onAddVerifiedRecordings: ((CanonicalCatalogEntityMenuSpec) -> Unit)? = null,
    onOpen: (() -> Unit)? = null,
    onOpenLabel: String? = null,
    isCurrent: () -> Boolean = { true },
    onAddAmsCollection: (() -> Unit)? = null,
    onAmsPlay: (() -> Unit)? = null,
    onAmsShuffle: (() -> Unit)? = null,
    onAmsPlayNext: (() -> Unit)? = null,
    onAmsAddToQueue: (() -> Unit)? = null,
    onLocalCollectionAction: ((CanonicalCollectionIntent, Boolean) -> Unit)? = null,
) {
    val spec = remember(browseId,sourceStoreUrl) {
        canonicalCatalogEntityMenuSpec(browseId,sourceStoreUrl)
    } ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val nativeRouteCurrent = rememberCanonicalNativeEditionRouteCurrent(browseId, isCurrent)
    var preparingNativeEdition by remember(browseId) { mutableStateOf(false) }
    val nativeEditionKey = remember(spec) { canonicalNativeEditionMenuKey(spec) }
        .takeIf { com.music.aria.download.A4AcquisitionAvailability.automatic && A0AndroidAutoConsent.enabled(context) }
    val repository = remember(context) {
        CatalogMetadataPinRepository.get(context.applicationContext)
    }
    val pinnedItems by repository.pins.collectAsStateWithLifecycle()
    val pin = remember(browseId, title, subtitle, artworkUrl) {
        CatalogMetadataPin(
            browseId = browseId,
            title = title.trim().take(240),
            subtitle = subtitle.take(240),
            artworkUrl = trustedCatalogMetadataPinArtwork(artworkUrl),
        )
    }
    // Only expose pinning for sources with a verified Library reopen route.
    val canPin = (browseId.startsWith("catalog:") || browseId.startsWith("apple_music_web:")) &&
        validCatalogMetadataPin(pin)
    val pinned = pinnedItems.any { it.browseId == browseId }

    BrowseActionsSheet(
        target = BrowseTarget(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = artworkUrl,
            type = spec.browseType,
            fromCard = false,
        ),
        presentation = presentation,
        onOpen = onOpen?.let { open -> { if (isCurrent()) open() } },
        onOpenLabel = onOpenLabel,
        // A source-owned collection is metadata; the host may explicitly
        // resolve it against the local library, never synthesize audio.
        onPlay = catalogLocalCollectionMenuAction(spec, onLocalCollectionAction,
            CanonicalCollectionIntent.PLAY_NOW, false, isCurrent, onDismiss)
            ?: amsCollectionMenuAction(spec,onAmsPlay,isCurrent,onDismiss),
        onShuffle = catalogLocalCollectionMenuAction(spec, onLocalCollectionAction,
            CanonicalCollectionIntent.PLAY_NOW, true, isCurrent, onDismiss)
            ?: amsCollectionMenuAction(spec,onAmsShuffle,isCurrent,onDismiss),
        onPlayNext = catalogLocalCollectionMenuAction(spec, onLocalCollectionAction,
            CanonicalCollectionIntent.ADD_NEXT, false, isCurrent, onDismiss)
            ?: amsCollectionMenuAction(spec,onAmsPlayNext,isCurrent,onDismiss),
        onAddToQueue = catalogLocalCollectionMenuAction(spec, onLocalCollectionAction,
            CanonicalCollectionIntent.ADD_TO_QUEUE, false, isCurrent, onDismiss)
            ?: amsCollectionMenuAction(spec,onAmsAddToQueue,isCurrent,onDismiss),
        onAddToPlaylist = if (onAddAmsCollection != null && spec.ratingTarget.entityId.startsWith("apple_music_web:") &&
            spec.browseType in setOf(BrowseType.ALBUM,BrowseType.PLAYLIST)) {
            { if (isCurrent()) { onDismiss(); onAddAmsCollection() } }
        } else if (spec.playlistKind != null && onAddVerifiedRecordings != null) {
            {
                if (isCurrent()) {
                    onDismiss()
                    onAddVerifiedRecordings(spec)
                }
            }
        } else null,
        onEditRating = {
            if (isCurrent()) {
                onDismiss()
                onRate(spec)
            }
        },
        onDownloadAll = nativeEditionKey?.let { sourceKey ->
            {
                if (nativeRouteCurrent() && !preparingNativeEdition &&
                    sourceKey !in Downloads.nativeQueueActive.value) {
                    preparingNativeEdition = true
                    scope.launch {
                        try {
                            val networkInitiallyRestricted = !AppSettings.downloadsAllowedNow
                            val preparation = SoulseekDownloadAction.prepareNativeEdition(
                                context,sourceKey,userRequested=true,
                            ) { nativeRouteCurrent() }
                            val preparationFailure = (preparation as? SoulseekDownloadAction.NativeEditionPreparation.Refused)?.reason
                            var queueRefusal:Enum<*>?=null
                            val result = when(preparation) {
                                is SoulseekDownloadAction.NativeEditionPreparation.Ready ->
                                    SoulseekDownloadAction.submitNativeEdition(
                                        context,preparation.preview,userRequested=true,sourceArtworkUrl=artworkUrl,
                                        collectionTarget=DownloadTarget(
                                            id=browseId,
                                            title=title,
                                            subtitle=subtitle,
                                            thumbnailUrl=artworkUrl,
                                        ),
                                        onAdmissionRefused={ queueRefusal=it },
                                    )
                                is SoulseekDownloadAction.NativeEditionPreparation.Refused ->
                                    if(networkInitiallyRestricted || !AppSettings.downloadsAllowedNow)
                                        SoulseekDownloadAction.Result.NETWORK_RESTRICTED
                                    else SoulseekDownloadAction.Result.REFUSED
                            }
                            val message = preparationFailure?.let { reason ->
                                SoulseekDownloadAction.nativePreparationRefusalMessage(reason)
                            }
                                ?: queueRefusal?.let(SoulseekDownloadAction::queueRefusalMessage)
                                ?: when(result) {
                                SoulseekDownloadAction.Result.QUEUED -> "Download adicionado à fila."
                                SoulseekDownloadAction.Result.NETWORK_RESTRICTED ->
                                    "Download bloqueado pela opção Somente Wi-Fi."
                                else -> "Não foi possível preparar esta edição."
                            }
                            if (nativeRouteCurrent()) {
                                Toast.makeText(context,message,Toast.LENGTH_SHORT).show()
                                if (result==SoulseekDownloadAction.Result.QUEUED) onDismiss()
                            }
                        } finally {
                            preparingNativeEdition = false
                        }
                    }
                }
            }
        },
        downloadAllValue = if(preparingNativeEdition) "Preparando…" else null,
        isPinned = pinned,
        onTogglePin = if (canPin) {
            {
                if (isCurrent()) {
                    repository.toggle(pin)
                    onDismiss()
                }
            }
        } else null,
        onShare = share@{
            if (!isCurrent()) return@share
            onDismiss()
            val text = buildString {
                append(title)
                if (subtitle.isNotBlank()) append(" — ").append(subtitle)
                spec.sourceUrl?.let { append("\n").append(it) }
            }
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            context.startActivity(Intent.createChooser(share, "Compartilhar catálogo"))
        },
        onViewSource = spec.sourceUrl?.let { source -> {
            if (isCurrent()) {
                onDismiss()
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(source)))
                }
                Unit
            }
        } },
        viewSourceLabel = spec.sourceLabel,
    )
}

internal fun catalogLocalCollectionMenuAction(
    spec: CanonicalCatalogEntityMenuSpec,
    action: ((CanonicalCollectionIntent, Boolean) -> Unit)?,
    intent: CanonicalCollectionIntent,
    shuffle: Boolean,
    isCurrent: () -> Boolean,
    dismiss: () -> Unit,
): (() -> Unit)? {
    if (action == null || spec.browseType !in setOf(BrowseType.ALBUM, BrowseType.PLAYLIST) ||
        spec.ratingTarget.entityId.startsWith("discogs:") ||
        (shuffle && intent != CanonicalCollectionIntent.PLAY_NOW)) return null
    return { if (isCurrent()) { dismiss(); action(intent, shuffle) } }
}

internal fun amsCollectionMenuAction(spec: CanonicalCatalogEntityMenuSpec, action: (() -> Unit)?,
    isCurrent: () -> Boolean, dismiss: () -> Unit): (() -> Unit)? {
    if (action == null || !spec.ratingTarget.entityId.startsWith("apple_music_web:") ||
        spec.browseType !in setOf(BrowseType.ALBUM,BrowseType.PLAYLIST)) return null
    return { if (isCurrent()) { dismiss(); action() } }
}
