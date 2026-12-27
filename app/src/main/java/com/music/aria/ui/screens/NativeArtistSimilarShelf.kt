package com.music.aria.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.aria.data.canvas.AppleArtistArtRepository
import com.music.aria.data.catalog.metadata.ListenBrainzSimilarArtist
import com.music.aria.data.catalog.metadata.ListenBrainzSimilarArtistsClient
import com.music.aria.ui.components.CoverPlaceholder
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.theme.ArtworkPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.URI
import com.music.aria.data.canvas.VisualSurface
import com.music.aria.data.canvas.VisualStillMedia
import java.util.Locale

private val similarArtistClient by lazy { ListenBrainzSimilarArtistsClient() }

/** Artist identity art is round; release/track sleeves remain square. */
internal val nativeArtistSimilarArtworkShape = CircleShape

/** Verified MBIDs are the identity and page target; name-only Apple art is
 * optional decoration, never evidence for merging artist identities. */
internal fun nativeArtistSimilarPhotoTargets(
    artists: List<ListenBrainzSimilarArtist>,
): List<ListenBrainzSimilarArtist> =
    artists.distinctBy { it.mbid.lowercase(Locale.ROOT) }.take(8)

internal fun nativeArtistSimilarPortraitUri(
    url: String?, trustedSavedUri: String? = null,
): String? {
    if (url.isNullOrBlank() || url.length > 2_000) return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    // Exact provider-validated still saved by our own VisualStillMedia store:
    // never accept an arbitrary file:// value from metadata or a remote API.
    if (uri.scheme.equals("file", ignoreCase = true)) {
        return url.takeIf { trustedSavedUri != null && it == trustedSavedUri }
    }
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    return url.takeIf {
        uri.scheme.equals("https", ignoreCase = true) &&
            (host == "mzstatic.com" || host.endsWith(".mzstatic.com")) &&
            uri.userInfo == null && !uri.path.isNullOrBlank()
    }
}

/** Only two optional Apple portrait lookups are in flight at once.
 * Publish each verified cover independently, so a slow first result does not
 * delay other artists. No name-based identity merge or persisted association. */
internal suspend fun resolveNativeSimilarPortraits(
    artists: List<ListenBrainzSimilarArtist>,
    lookup: suspend (String) -> String?,
    onResolved: (String, String) -> Unit,
    trustedSavedUri: (String) -> String? = { null },
) = coroutineScope {
    val permits = Semaphore(2)
    artists.map { candidate ->
        launch {
            val url = try {
                permits.withPermit { lookup(candidate.name) }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
            nativeArtistSimilarPortraitUri(
                url, trustedSavedUri = trustedSavedUri(candidate.name),
            )?.let { onResolved(candidate.mbid, it) }
        }
    }.joinAll()
}

/** Shared portrait slot for the existing artist card in every catalog.
 * Callers provide an already authorized source portrait, never a name lookup.
 */
@Composable
internal fun NativeArtistPortraitArtwork(portrait: String?) {
    Box(Modifier.fillMaxSize()) {
        CoverPlaceholder(Icons.Rounded.Person, Modifier.fillMaxSize())
        portrait?.let {
            AsyncImage(model = it, contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** Native artist shelf with actual ListenBrainz identity evidence and optional
 * exact-name Apple artist artwork, reusing the existing artist hero resolver. */
@Composable
internal fun NativeArtistSimilarShelf(
    artistMbid: String,
    palette: ArtworkPalette,
    onOpen: (CanonicalCatalogSearchRow) -> Unit,
    onLongPress: ((CanonicalCatalogSearchRow) -> Unit)? = null,
    onExpand: ((HomeShelf) -> Unit)? = null,
) {
    val related by produceState<List<ListenBrainzSimilarArtist>>(
        initialValue = emptyList(), key1 = artistMbid,
    ) {
        value = try {
            withContext(Dispatchers.IO) { similarArtistClient.load(artistMbid) }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { emptyList() }
    }
    val visible = nativeArtistSimilarPhotoTargets(related)
    val artwork by produceState<Map<String, String>>(
        initialValue = emptyMap(), key1 = visible,
    ) {
        // AppleArtistArtRepository already validates exact-name responses.
        // Resolve a bounded number in parallel, publishing each portrait as
        // it arrives, even when a previous Apple request is slow.
        resolveNativeSimilarPortraits(
            artists = visible,
            lookup = { name ->
                withContext(Dispatchers.IO) {
                    AppleArtistArtRepository.artFor(name)?.heroUrl
                }
            },
            onResolved = { mbid, portrait -> value = value + (mbid to portrait) },
            trustedSavedUri = { name ->
                AppleArtistArtRepository.savedHeroFile(name)?.toURI()?.toString()
            },
        )
    }
    if (visible.isEmpty()) return
    NativeArtistReleaseShelf(
        title = "Artistas semelhantes",
        releases = visible,
        palette = palette,
        horizontalPadding = PAGE_GUTTER,
        topPadding = 22.dp,
        itemKey = { it.mbid },
        onShowAll=if(onExpand!=null&&related.distinctBy{it.mbid}.size>visible.size)({
            onExpand(HomeShelf("Artistas semelhantes",related.distinctBy{it.mbid}.map{artist->
                ShelfItem(artist.name,"",artwork[artist.mbid],null,"catalog:ARTIST:"+artist.mbid)
            },moreBrowseId="aria-similar:"+artistMbid))
        })else null,
    ) { artist ->
        val page = CanonicalCatalogSearchRow(
            musicBrainzId = artist.mbid,
            kind = CanonicalSearchKind.ARTIST,
            title = artist.name,
            subtitle = "",
        )
        NativeArtistReleaseCard(
            title = artist.name,
            subtitle = "",
            centeredPortraitCaption = true,
            palette = palette,
            onClick = { onOpen(page) },
            onLongPress = nativeArtistPublicShelfHoldAction(page, onLongPress),
            artworkShape = nativeArtistSimilarArtworkShape,
            artwork = { NativeArtistPortraitArtwork(artwork[artist.mbid]) },
        )
    }
}
