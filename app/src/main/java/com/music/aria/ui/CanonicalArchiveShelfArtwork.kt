package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.canvas.AppleArtistArtRepository
import com.music.aria.data.canvas.exactAppleArtistPageUrl
import com.music.aria.data.catalog.metadata.CoverArtArchive
import com.music.aria.data.catalog.metadata.CoverArtSize
import com.music.aria.data.catalog.metadata.MusicBrainzArtistApplePortraitResolver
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

private val publicArchiveEditionRoute =
    Regex("catalog:RELEASE:([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})")

internal fun publicArchiveReleaseId(browseId: String?): String? =
    publicArchiveEditionRoute.matchEntire(browseId.orEmpty())?.groupValues?.get(1)
        ?.lowercase(java.util.Locale.ROOT)

private val publicArchiveRecordingArtworkRoute =
    Regex("catalog:RECORDING_ARTWORK:([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}):([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})")

internal fun publicArchiveRecordingArtworkReleaseId(browseId: String?): String? =
    publicArchiveRecordingArtworkRoute.matchEntire(browseId.orEmpty())?.groupValues?.get(2)
        ?.lowercase(java.util.Locale.ROOT)

internal fun publicArchiveMayResolve(ordered: List<ProviderKey>, currentArtwork: String?): Boolean =
    BuiltInProviderKeys.COVER_ART_ARCHIVE in ordered &&
        (publicArchiveIsPreferred(ordered) || currentArtwork.isNullOrBlank())

private val publicCatalogArtworkWorkers = Semaphore(3)
private val publicArtistPortraitWorkers = Semaphore(1)
private val publicArchiveArtistRoute = Regex("catalog:ARTIST:([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})")

/** An exact Apple storefront artist ID, never a name lookup or a release ID. */
internal fun exactItunesShelfArtistUrl(browseId: String?): String? {
    val match = Regex("itunes:([a-z]{2}):artist:([1-9][0-9]{0,17})")
        .matchEntire(browseId.orEmpty()) ?: return null
    return exactAppleArtistPageUrl(
        requireNotNull(browseId),
        "https://music.apple.com/${match.groupValues[1]}/artist/${match.groupValues[2]}",
    )
}

/** Visible cards independently resolve group-scoped art when CAA is the
 * selected artwork authority. No network work for an offscreen shelf or
 * arbitrary artist/recording ID. A policy change removes the whole
 * composition epoch immediately, including previously loaded covers.
 * Apple-first fallback remains a separate verified-product path. */
@Composable
internal fun rememberCatalogShelfArtwork(active: Boolean): @Composable (String?, String?) -> String? {
    val context = LocalContext.current.applicationContext
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val gate = ProviderRuntime.gateOrNull()
    val ordered = gate?.ordered(ProviderCapability.RELEASE_ARTWORK).orEmpty().map { it.key }
    val archiveEnabled = active && policy != null && BuiltInProviderKeys.COVER_ART_ARCHIVE in ordered
    val artworkTicket = if (archiveEnabled) gate?.open(
        ProviderCapability.RELEASE_ARTWORK, BuiltInProviderKeys.COVER_ART_ARCHIVE,
    ) else null
    val editorialTicket = if (archiveEnabled) gate?.open(
        ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.MUSICBRAINZ,
    ) else null
    val recordingIdentityTicket = if (archiveEnabled) gate?.open(
        ProviderCapability.IDENTITY, BuiltInProviderKeys.MUSICBRAINZ,
    ) else null
    val artistArtTicket = if (active && policy != null) gate?.open(
        ProviderCapability.ARTIST_ARTWORK, BuiltInProviderKeys.APPLE_ARTIST_ART,
    ) else null
    val mbArtistIdentityTicket = if (active && policy != null) gate?.open(
        ProviderCapability.IDENTITY, BuiltInProviderKeys.MUSICBRAINZ,
    ) else null
    val mbArtistEditorialTicket = if (active && policy != null) gate?.open(
        ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.MUSICBRAINZ,
    ) else null
    val portraitResolver = remember(context) { MusicBrainzArtistApplePortraitResolver() }
    val itunesEditorialTicket = if (active && policy != null) gate?.open(
        ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.ITUNES,
    ) else null
    val archive = remember(context) {
        lazy { CoverArtArchive(
            store = RoomMusicBrainzCoverArtStore(CanonicalCatalogDatabase.get(context).catalogDao()),
            networkPermits = publicCatalogArtworkWorkers,
        ) }
    }
    val workers = publicCatalogArtworkWorkers
    return { browseId, currentArtwork ->
        val group = publicArchiveGroupId(browseId)
        val recordingRelease = publicArchiveRecordingArtworkReleaseId(browseId)
        val release = publicArchiveReleaseId(browseId) ?: recordingRelease
        val id = group ?: release
        val artistUrl = exactItunesShelfArtistUrl(browseId)
        val mbArtistId = publicArchiveArtistRoute.matchEntire(browseId.orEmpty())?.groupValues?.get(1)
        if (currentArtwork.isNullOrBlank() && mbArtistId != null && gate != null &&
            artistArtTicket != null && mbArtistIdentityTicket != null && mbArtistEditorialTicket != null &&
            gate.accept(artistArtTicket) && gate.accept(mbArtistIdentityTicket) && gate.accept(mbArtistEditorialTicket)
        ) key(browseId, gate, artistArtTicket, mbArtistIdentityTicket, mbArtistEditorialTicket) {
            val image by produceState<String?>(null, browseId) {
                fun authorized() = ProviderRuntime.gateOrNull() === gate && gate.accept(artistArtTicket) &&
                    gate.accept(mbArtistIdentityTicket) && gate.accept(mbArtistEditorialTicket)
                val resolved = withContext(Dispatchers.IO) {
                    publicArtistPortraitWorkers.withPermit {
                        if (!authorized()) null else {
                            val trace = CatalogDecisionTrace.begin(BuiltInProviderKeys.MUSICBRAINZ, null, "artist_portrait_link")
                            val link = CatalogDecisionTrace.within(trace) {
                                portraitResolver.resolve(mbArtistId, gate, mbArtistIdentityTicket.revision, ::authorized)
                            }
                            trace?.event("artist_portrait", if (link == null) "exact_link_unavailable" else "exact_link_verified",
                                candidate = mbArtistId)
                            if (link == null || !authorized()) null else
                                AppleArtistArtRepository.artForExactStoreArtist(link.browseId, link.pageUrl)?.heroUrl
                        }
                    }
                }
                if (authorized()) value = resolved
            }
            image
        } else if (currentArtwork.isNullOrBlank() && artistUrl != null && gate != null && artistArtTicket != null && itunesEditorialTicket != null &&
            gate.accept(artistArtTicket) && gate.accept(itunesEditorialTicket)
        ) key(browseId, gate, artistArtTicket, itunesEditorialTicket) {
            val image by produceState<String?>(null, browseId) {
                val resolved = withContext(Dispatchers.IO) {
                    workers.withPermit {
                        if (ProviderRuntime.gateOrNull() !== gate ||
                            !gate.accept(artistArtTicket) || !gate.accept(itunesEditorialTicket)
                        ) null else AppleArtistArtRepository.artForExactStoreArtist(
                            requireNotNull(browseId), artistUrl,
                        )?.heroUrl
                    }
                }
                if (ProviderRuntime.gateOrNull() === gate && gate.accept(artistArtTicket) &&
                    gate.accept(itunesEditorialTicket)
                ) value = resolved
            }
            image
        } else if (id == null || gate == null || artworkTicket == null || editorialTicket == null ||
            !gate.accept(artworkTicket) || !gate.accept(editorialTicket) ||
            (recordingRelease != null && (recordingIdentityTicket == null || !gate.accept(recordingIdentityTicket))) ||
            !publicArchiveMayResolve(ordered, currentArtwork)
        ) null else key(browseId, gate, artworkTicket, editorialTicket, recordingIdentityTicket, currentArtwork) {
            val image by produceState<String?>(null, id) {
                val resolved = withContext(Dispatchers.IO) {
                    fun authorized() = ProviderRuntime.gateOrNull() === gate &&
                        gate.accept(artworkTicket) && gate.accept(editorialTicket) &&
                        (recordingRelease == null || (recordingIdentityTicket != null && gate.accept(recordingIdentityTicket)))
                    if (!authorized()) null
                    else if (group != null) archive.value.findPublicGroupFront(group, CoverArtSize.THUMBNAIL, ::authorized)
                    else if (release != null) archive.value.findPublicReleaseFront(release, ::authorized) else null
                }
                if (ProviderRuntime.gateOrNull() === gate &&
                    gate.accept(artworkTicket) && gate.accept(editorialTicket) &&
                    (recordingRelease == null || (recordingIdentityTicket != null && gate.accept(recordingIdentityTicket))) &&
                    publicArchiveMayResolve(gate.ordered(ProviderCapability.RELEASE_ARTWORK).map { it.key }, currentArtwork)
                ) value = resolved
            }
            image
        }
    }
}
