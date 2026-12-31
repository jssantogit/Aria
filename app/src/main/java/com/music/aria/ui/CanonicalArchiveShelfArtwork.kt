package com.music.aria.ui

import androidx.compose.runtime.Composable
import android.os.SystemClock
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.music.aria.data.catalog.metadata.AppleVerifiedEditionArtworkResolver
import com.music.aria.data.catalog.metadata.AppleVerifiedGroupCardArtworkResolver
import com.music.aria.data.catalog.metadata.AppleGroupCardArtworkSource
import com.music.aria.data.catalog.metadata.NativeArtEntity
import com.music.aria.data.catalog.metadata.nativeArtTarget
import kotlinx.coroutines.withTimeoutOrNull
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
import kotlinx.coroutines.CancellationException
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
// MusicBrainz URL-relation lookups stay serialized; Apple page artwork uses
// the shared three-worker artwork budget below instead of holding this permit.
private val publicArtistIdentityWorkers = Semaphore(1)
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
    val nativeArtwork=remember(gate,policy){gate?.let{com.music.aria.data.catalog.metadata.AriaNativeArtworkResolver(it)}}
    val editions=remember(gate){AppleVerifiedEditionArtworkResolver(artworkGate={ProviderRuntime.gateOrNull()})}
    val groups=remember(gate){AppleVerifiedGroupCardArtworkResolver(
        editions=AppleGroupCardArtworkSource{release,country->editions.resolve(release,country)},
        artworkGate={ProviderRuntime.gateOrNull()})}
    return { browseId, currentArtwork ->
        val group = publicArchiveGroupId(browseId)
        val recordingRelease = publicArchiveRecordingArtworkReleaseId(browseId)
        val release = publicArchiveReleaseId(browseId) ?: recordingRelease
        val id = group ?: release
        val artistUrl = exactItunesShelfArtistUrl(browseId)
        val mbArtistId = publicArchiveArtistRoute.matchEntire(browseId.orEmpty())?.groupValues?.get(1)
        val existing=if (currentArtwork.isNullOrBlank() && mbArtistId != null && gate != null &&
            artistArtTicket != null && mbArtistIdentityTicket != null && mbArtistEditorialTicket != null &&
            gate.accept(artistArtTicket) && gate.accept(mbArtistIdentityTicket) && gate.accept(mbArtistEditorialTicket)
        ) key(browseId, gate, artistArtTicket, mbArtistIdentityTicket, mbArtistEditorialTicket) {
            val image by produceState<String?>(null, browseId) {
                fun authorized() = ProviderRuntime.gateOrNull() === gate && gate.accept(artistArtTicket) &&
                    gate.accept(mbArtistIdentityTicket) && gate.accept(mbArtistEditorialTicket)
                val trace = CatalogDecisionTrace.begin(
                    BuiltInProviderKeys.MUSICBRAINZ, null, "artist_portrait_link", mbArtistId,
                )
                val resolved = withContext(Dispatchers.IO) {
                    CatalogDecisionTrace.within(trace) {
                        val identityQueuedAt = SystemClock.elapsedRealtime()
                        val outcome = publicArtistIdentityWorkers.withPermit {
                            val queueWait = (SystemClock.elapsedRealtime() - identityQueuedAt).coerceAtLeast(0L)
                            CatalogDecisionTrace.observeCurrent("artist_portrait_queue", "admitted",
                                mapOf("count_queue_wait_ms" to queueWait.toString()))
                            if (!authorized()) {
                                trace?.event("artist_portrait_identity", "not_authorized",
                                    counts = mapOf("cacheHit" to 0), candidate = mbArtistId)
                                null
                            } else {
                                val lookupStarted = SystemClock.elapsedRealtime()
                                val result = portraitResolver.resolveDetailed(
                                    mbArtistId, gate, mbArtistIdentityTicket.revision, ::authorized,
                                )
                                val lookupMs = (SystemClock.elapsedRealtime() - lookupStarted).coerceAtLeast(0L)
                                trace?.event("artist_portrait_identity",
                                    result.reason.name.lowercase(java.util.Locale.ROOT),
                                    output = if (result.link == null) 0 else 1,
                                    counts = mapOf("cacheHit" to if (result.fromCache) 1 else 0,
                                        "lookupMs" to lookupMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()),
                                    candidate = mbArtistId)
                                result
                            }
                        }
                        val link = outcome?.link
                        if (link == null || !authorized()) null else {
                            val artworkQueuedAt = SystemClock.elapsedRealtime()
                            workers.withPermit {
                                val artworkQueueWait = (SystemClock.elapsedRealtime() - artworkQueuedAt)
                                    .coerceAtLeast(0L)
                                CatalogDecisionTrace.observeCurrent("artist_portrait_art_queue", "admitted",
                                    mapOf("count_queue_wait_ms" to artworkQueueWait.toString()))
                                if (!authorized()) null else {
                                    val artStarted = SystemClock.elapsedRealtime()
                                    val artwork = try {
                                        AppleArtistArtRepository.artForExactStoreArtist(
                                            link.browseId, link.pageUrl,
                                        )?.heroUrl
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        null
                                    }
                                    trace?.event("artist_portrait_artwork",
                                        if (artwork.isNullOrBlank()) "unavailable" else "available",
                                        output = if (artwork.isNullOrBlank()) 0 else 1,
                                        counts = mapOf("lookupMs" to (SystemClock.elapsedRealtime() - artStarted)
                                            .coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()),
                                        candidate = mbArtistId)
                                    artwork
                                }
                            }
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
        } else null
        val target=nativeArtTarget(browseId)
        val fallback=if(active && gate!=null && policy!=null && nativeArtwork!=null && target!=null &&
            (currentArtwork.isNullOrBlank() || (id!=null && publicArchiveIsPreferred(ordered))) &&
            existing.isNullOrBlank()) key(target,gate,policy,currentArtwork) {
            val image by produceState<String?>(null,target){
                suspend fun usable(url:String):Boolean {
                    if(!url.startsWith("https://"))return false
                    return withTimeoutOrNull(4500L){
                        context.imageLoader.execute(ImageRequest.Builder(context).data(url).size(512).build()) is SuccessResult
                    }==true
                }
                suspend fun archiveImage():String? {
                if(id==null || artworkTicket==null || editorialTicket==null)return null
                fun authorized() = ProviderRuntime.gateOrNull() === gate &&
                    gate.accept(artworkTicket) && gate.accept(editorialTicket) &&
                    (recordingRelease == null || (recordingIdentityTicket != null && gate.accept(recordingIdentityTicket))) &&
                    publicArchiveMayResolve(gate.ordered(ProviderCapability.RELEASE_ARTWORK).map { it.key }, currentArtwork)
                val trace = CatalogDecisionTrace.begin(
                    BuiltInProviderKeys.MUSICBRAINZ, null, "archive_shelf_artwork",
                )
                val cardFields = if (trace != null) mapOf(
                    "cardRef" to CatalogDecisionTrace.scopeRef(requireNotNull(browseId)),
                    "dataSource" to if (group != null) "release_group" else "release",
                ) else emptyMap()
                trace?.attributes("cover_resolution", "started", cardFields)
                try {
                    val resolved = withContext(Dispatchers.IO) {
                        CatalogDecisionTrace.within(trace) {
                            if (!authorized()) null
                            else if (group != null) archive.value.findPublicGroupFront(group, CoverArtSize.THUMBNAIL, ::authorized)
                            else if (recordingRelease != null) archive.value.findPublicRecordingReleaseFront(recordingRelease, ::authorized)
                            else if (release != null) archive.value.findPublicReleaseFront(release, ::authorized) else null
                        }
                    }
                    if (authorized()) {

                        trace?.attributes("cover_resolution",
                            if (resolved.isNullOrBlank()) "no_model" else "model_available",
                            cardFields + (if (trace != null && !resolved.isNullOrBlank())
                                mapOf("imageRef" to CatalogDecisionTrace.scopeRef(resolved)) else emptyMap()))
                        return resolved
                    } else trace?.attributes("cover_resolution", "not_authorized", cardFields)
                } catch (cancelled: CancellationException) {
                    trace?.attributes("cover_resolution", "cancelled", cardFields)
                    throw cancelled
                }
                return null
                }
                val native=nativeArtwork.eligible(target)
                val plan=if(target.kind==NativeArtEntity.ARTIST)native else ordered
                val pending=plan.toMutableList()
                while(pending.isNotEmpty() && ProviderRuntime.gateOrNull()===gate){
                    val provider=pending.removeAt(0)
                    try {
                        if(provider in native){
                            val batch=mutableListOf(provider)
                            while(pending.isNotEmpty()&&pending.first() in native)batch+=pending.removeAt(0)
                            val url=withContext(Dispatchers.IO){nativeArtwork.resolve(target,batch,::usable)}
                            if(url!=null){value=url;break}
                            continue
                        }
                        val ticket=gate.open(ProviderCapability.RELEASE_ARTWORK,provider)?:continue
                        val url=when(provider){
                            BuiltInProviderKeys.ITUNES->{
                                if(mbArtistEditorialTicket==null || mbArtistIdentityTicket==null ||
                                    !gate.accept(mbArtistEditorialTicket) || !gate.accept(mbArtistIdentityTicket))continue
                                withContext(Dispatchers.IO){
                                    when{
                                        group!=null->groups.resolve(group)
                                        target.kind==NativeArtEntity.RELEASE->editions.resolve(target.mbid)
                                        else->null
                                    }?.artworkUrl
                                }
                            }
                            BuiltInProviderKeys.COVER_ART_ARCHIVE->archiveImage()
                            else->null
                        }
                        if(url!=null && gate.accept(ticket) && usable(url) &&
                            ProviderRuntime.gateOrNull()===gate && gate.accept(ticket)){
                            value=url
                            break
                        }
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){continue}
                }
            }
            image
        }else null
        existing?:fallback
    }
}
