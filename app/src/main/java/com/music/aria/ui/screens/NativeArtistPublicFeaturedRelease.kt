package com.music.aria.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderRuntime
import androidx.compose.ui.platform.LocalContext
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.metadata.RoomMusicBrainzCoverArtStore
import com.music.aria.data.catalog.metadata.CoverArtArchive
import com.music.aria.data.catalog.metadata.CoverArtSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import coil3.compose.AsyncImage
import com.music.aria.R
import com.music.aria.ui.canonicalEditorialReleaseType
import com.music.aria.ui.components.CoverPlaceholder
import com.music.aria.ui.theme.ArtworkPalette

/**
 * A verified Front-v5 is already stored in Room and may be shown offline.
 * Only when it is absent do we try the ordinary CAA group endpoint.
 */
internal suspend fun nativeArtistFeaturedCoverFromCachedGroup(
    groupMbid: String,
    readVerified: suspend (String) -> String?,
    onlineLookup: suspend (String) -> String?,
): String? = readVerified(groupMbid) ?: onlineLookup(groupMbid)

private val FEATURED_GROUP_ID = Regex(
    "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
)

/** Only an identified MusicBrainz release group can be queried for art. */
internal fun nativeArtistFeaturedReleaseCoverTarget(
    release: CanonicalCatalogSearchRow,
): String? = release.musicBrainzId.takeIf {
    release.kind == CanonicalSearchKind.RELEASE_GROUP &&
        FEATURED_GROUP_ID.matches(it)
}

/** Same approved hero card used by Library artists, with public catalog metadata. */
@Composable
internal fun NativeArtistPublicFeaturedRelease(
    release: CanonicalCatalogSearchRow,
    palette: ArtworkPalette,
    onOpen: (CanonicalCatalogSearchRow) -> Unit,
    onLongPress: ((CanonicalCatalogSearchRow) -> Unit)? = null,
) {
    val context = LocalContext.current.applicationContext
    val featuredCoverArchive = remember(context) {
        CoverArtArchive(store = RoomMusicBrainzCoverArtStore(
            CanonicalCatalogDatabase.get(context).catalogDao(),
        ))
    }
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val gate = ProviderRuntime.gateOrNull()
    val archiveTicket = if (policy != null) gate?.open(
        ProviderCapability.RELEASE_ARTWORK, BuiltInProviderKeys.COVER_ART_ARCHIVE,
    ) else null
    // produceState retains its remembered value when only producer keys change.
    // Scope the state itself to the release and policy so an old cover cannot
    // suppress a new lookup or remain visible after a release/policy change.
    val resolvedCover by key(release.kind, release.musicBrainzId, release.artworkUri, gate, archiveTicket) {
        produceState(initialValue = release.artworkUri?.takeIf(String::isNotBlank)) {
            if (!value.isNullOrBlank()) return@produceState
            val verifiedGroup = nativeArtistFeaturedReleaseCoverTarget(release)
                ?: return@produceState
            if (gate == null || archiveTicket == null) return@produceState
            fun authorized() = ProviderRuntime.gateOrNull() === gate && gate.accept(archiveTicket)
            if (!authorized()) return@produceState
            val fetched = try {
                withContext(Dispatchers.IO) {
                    nativeArtistFeaturedCoverFromCachedGroup(
                        verifiedGroup,
                        readVerified = {
                            if (authorized()) featuredCoverArchive.cachedVerifiedGroupCover(
                                it, CoverArtSize.THUMBNAIL, ::authorized,
                            ) else null
                        },
                        onlineLookup = {
                            if (authorized()) featuredCoverArchive.findPublicGroupFront(
                                it, CoverArtSize.THUMBNAIL, ::authorized,
                            ) else null
                        },
                    )
                }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
            if (authorized() && !fetched.isNullOrBlank()) value = fetched
        }
    }
    val label = when (canonicalEditorialReleaseType(release)) {
        "Single" -> stringResource(R.string.recent_single)
        "EP" -> stringResource(R.string.recent_ep)
        else -> stringResource(R.string.recent_album)
    }
    NativeArtistTopReleaseCard(
        title = release.title,
        subtitle = canonicalArtistReleaseDateLabel(release.releaseDate)
            ?: release.subtitle.orEmpty(),
        label = label,
        palette = palette,
        onClick = { onOpen(release) },
        onLongPress = nativeArtistPublicShelfHoldAction(release, onLongPress),
        artwork = {
            Box(Modifier.fillMaxSize()) {
                CoverPlaceholder(Icons.Rounded.Album, Modifier.fillMaxSize())
                resolvedCover?.let { art ->
                    AsyncImage(
                        model = art,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        },
    )
}
