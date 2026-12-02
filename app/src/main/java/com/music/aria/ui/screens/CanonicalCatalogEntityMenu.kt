package com.music.aria.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.aria.BuildConfig
import com.music.aria.acquisition.a0.A0AndroidAutoConsent
import com.music.aria.acquisition.a0.A0NativeEditionPreparation
import com.music.aria.download.SoulseekDownloadAction
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderRuntime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.model.BrowseType
import com.music.aria.ui.components.BrowseActionsSheet
import com.music.aria.ui.components.BrowseTarget
import com.music.aria.ui.components.SongActionsPresentation

/**
 * A catalogue artist/release is an identity and metadata, not an audio asset.
 * Its menu uses the SAME native entity action rows as the Library, but no
 * playback is never inferred from identity. Exact native editions may
 * request the explicit acquisition service; this does not assert availability.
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
) {
    val spec = remember(browseId,sourceStoreUrl) {
        canonicalCatalogEntityMenuSpec(browseId,sourceStoreUrl)
    } ?: return
    val context = LocalContext.current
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
    val nativeKey = nativeEditionDownloadKey(browseId,spec)
    val providerState = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    // Observe policy revisions so a disabled download capability can remove
    // the action. Checking a ticket here is metadata-only, never discovery.
    val canRequestNative = remember(nativeKey,providerState,context) {
        nativeKey!=null && BuildConfig.DEBUG && BuildConfig.FLAVOR=="dev" &&
            A0AndroidAutoConsent.enabled(context.applicationContext) &&
            ProviderRuntime.gateOrNull()?.open(ProviderCapability.DOWNLOAD,ProviderKey("soulseek"))!=null
    }
    var submittingNative by remember(browseId) { mutableStateOf(false) }
    // The menu's composition owns preparation until service acceptance.
    // Dismissal/navigation cancels an unfinished preparation, not a queued job.
    LaunchedEffect(browseId,submittingNative) {
        if(!submittingNative || nativeKey==null)return@LaunchedEffect
        try {
            if(!isCurrent())return@LaunchedEffect
            val result=SoulseekDownloadAction.submitNativeEdition(context,nativeKey,true)
            val message=when(result) {
                SoulseekDownloadAction.Result.QUEUED -> "Download adicionado à fila."
                SoulseekDownloadAction.Result.NETWORK_RESTRICTED -> "Download bloqueado pela opção Somente Wi-Fi."
                else -> "Não foi possível confirmar esta edição para download."
            }
            Toast.makeText(context,message,Toast.LENGTH_SHORT).show()
            if(result==SoulseekDownloadAction.Result.QUEUED)onDismiss()
        } finally { submittingNative=false }
    }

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
        onDownloadAll = if(canRequestNative && !submittingNative) {
            { if(isCurrent())submittingNative=true }
        } else null,
        // Only AMS collections can receive explicitly admitted sample actions.
        onPlay = amsCollectionMenuAction(spec,onAmsPlay,isCurrent,onDismiss),
        onShuffle = amsCollectionMenuAction(spec,onAmsShuffle,isCurrent,onDismiss),
        onPlayNext = amsCollectionMenuAction(spec,onAmsPlayNext,isCurrent,onDismiss),
        onAddToQueue = amsCollectionMenuAction(spec,onAmsAddToQueue,isCurrent,onDismiss),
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

/** Only the literal native edition route may request the download.
 * Ratings/artist/master/playlist/group keys are not substitutes. */
internal fun nativeEditionDownloadKey(browseId:String,spec:CanonicalCatalogEntityMenuSpec):String? =
    browseId.takeIf {
        spec.browseType==BrowseType.ALBUM && spec.ratingTarget.entityId==it &&
            A0NativeEditionPreparation.parse(it)!=null
    }

internal fun amsCollectionMenuAction(spec: CanonicalCatalogEntityMenuSpec, action: (() -> Unit)?,
    isCurrent: () -> Boolean, dismiss: () -> Unit): (() -> Unit)? {
    if (action == null || !spec.ratingTarget.entityId.startsWith("apple_music_web:") ||
        spec.browseType !in setOf(BrowseType.ALBUM,BrowseType.PLAYLIST)) return null
    return { if (isCurrent()) { dismiss(); action() } }
}
