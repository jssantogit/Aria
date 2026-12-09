package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.metadata.CoverArtArchive
import com.music.aria.data.catalog.metadata.RoomMusicBrainzCoverArtStore
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private val publicArchiveGroupRoute =
    Regex("catalog:RELEASE_GROUP:([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})")

internal fun publicArchiveGroupId(browseId: String?): String? =
    publicArchiveGroupRoute.matchEntire(browseId.orEmpty())?.groupValues?.get(1)
        ?.lowercase(java.util.Locale.ROOT)

internal fun publicArchiveIsPreferred(ordered: List<ProviderKey>): Boolean =
    ordered.firstOrNull() == BuiltInProviderKeys.COVER_ART_ARCHIVE

/** Visible cards independently resolve group-scoped art when CAA is the
 * selected artwork authority. No network work for an offscreen shelf or
 * arbitrary artist/recording ID. A policy change removes the whole
 * composition epoch immediately, including previously loaded covers.
 * Apple-first fallback remains a separate verified-product path. */
@Composable
internal fun rememberCatalogArchiveArtwork(active: Boolean): @Composable (String?) -> String? {
    val context = LocalContext.current.applicationContext
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val gate = ProviderRuntime.gateOrNull()
    val preferred = active && policy != null && publicArchiveIsPreferred(
        gate?.ordered(ProviderCapability.RELEASE_ARTWORK).orEmpty().map { it.key },
    )
    val artworkTicket = if (preferred) gate?.open(
        ProviderCapability.RELEASE_ARTWORK, BuiltInProviderKeys.COVER_ART_ARCHIVE,
    ) else null
    val editorialTicket = if (preferred) gate?.open(
        ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.MUSICBRAINZ,
    ) else null
    val archive = remember(context) {
        lazy { CoverArtArchive(store = RoomMusicBrainzCoverArtStore(
            CanonicalCatalogDatabase.get(context).catalogDao(),
        )) }
    }
    val workers = remember { Semaphore(3) }
    return { browseId ->
        val id = publicArchiveGroupId(browseId)
        if (id == null || gate == null || artworkTicket == null || editorialTicket == null ||
            !gate.accept(artworkTicket) || !gate.accept(editorialTicket) ||
            !publicArchiveIsPreferred(gate.ordered(ProviderCapability.RELEASE_ARTWORK).map { it.key })
        ) null else key(id, gate, artworkTicket, editorialTicket) {
            val image by produceState<String?>(null, id) {
                val resolved = withContext(Dispatchers.IO) {
                    workers.withPermit {
                        if (ProviderRuntime.gateOrNull() !== gate ||
                            !gate.accept(artworkTicket) || !gate.accept(editorialTicket)
                        ) null else archive.value.findPublicGroupFront(id)
                    }
                }
                if (ProviderRuntime.gateOrNull() === gate &&
                    gate.accept(artworkTicket) && gate.accept(editorialTicket) &&
                    publicArchiveIsPreferred(gate.ordered(ProviderCapability.RELEASE_ARTWORK).map { it.key })
                ) value = resolved
            }
            image
        }
    }
}
