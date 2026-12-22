package com.music.aria.ui

import android.content.Context
import com.music.aria.data.catalog.metadata.discogs.*
import com.music.aria.data.model.BrowseType
import com.music.aria.data.model.DetailPage
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.ui.screens.DiscogsNativeArtistSearchRow
import com.music.aria.ui.screens.DiscogsNativeReleaseSearchRow
import com.music.aria.ui.screens.discogsSearchArtistRank
import com.music.aria.ui.screens.discogsSearchDistinctArtists
import com.music.aria.ui.screens.discogsSearchVerifiedArtistObservations
import com.music.aria.ui.screens.discogsArtistDisplayName
import com.music.aria.ui.screens.discogsSearchDistinctReleases
import com.music.aria.ui.screens.discogsSearchNeedsNextRelevantPage
import com.music.aria.ui.screens.NativeMetadataTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class DiscogsNativeRoute { ARTIST, RELEASE }

/** Source attribution is derived from a validated provider ID, never a URL
 * supplied by search text or an untrusted response. */
internal fun discogsNativeAttributionUrl(browseId: String?): String? {
    val kind = when {
        discogsNativeDetailRouteKey(DiscogsNativeRoute.ARTIST, browseId) != null -> "artist"
        discogsNativeDetailRouteKey(DiscogsNativeRoute.RELEASE, browseId) != null -> "release"
        else -> return null
    }
    return "https://www.discogs.com/$kind/${browseId!!.substringAfterLast(':')}"
}

/**
 * Exact provider-scoped entity route. Rejects historical generic screen keys
 * and refuses to reinterpret an Apple/MusicBrainz ID as a Discogs artist.
 */
internal fun discogsNativeDetailRouteKey(
    route: DiscogsNativeRoute?,
    browseId: String?,
): String? {
    val prefix = when (route) {
        DiscogsNativeRoute.ARTIST -> "discogs:artist:"
        DiscogsNativeRoute.RELEASE -> "discogs:release:"
        null -> return null
    }
    val id = browseId?.takeIf { it.startsWith(prefix) }
        ?.removePrefix(prefix)
        ?.takeIf { it.matches(Regex("[1-9][0-9]{0,11}")) }
        ?.toLongOrNull()
        ?.takeIf { it in 1..999_999_999_999L }
        ?: return null
    return "$prefix$id"
}


/** Source-scoped, serial and bounded: duplicates or foreign IDs must not
 * spend another request. Failures are local to the card; cancellation is not. */
internal suspend fun resolveDiscogsEditorialArtworkBatch(
    browseIds: List<String>,
    stillCurrent: () -> Boolean,
    resolve: suspend (String) -> com.music.aria.data.catalog.metadata.DiscogsVerifiedAppleArtwork?,
    onVerified: (String, com.music.aria.data.catalog.metadata.DiscogsVerifiedAppleArtwork) -> Unit,
    eligible: suspend (String) -> Boolean = { true },
    onAttempt: (String) -> Unit = {},
    maximumAttempts: Int = 16,
    onExamined: (String) -> Unit = {},
    stillNeeded: (String) -> Boolean = { true },
) {
    val limit = maximumAttempts.coerceIn(0, 16)
    var attempts = 0
    val candidates = browseIds.asSequence()
        .mapNotNull { discogsNativeDetailRouteKey(DiscogsNativeRoute.RELEASE, it) }
        .distinct()
    for (id in candidates) {
        if (!stillCurrent() || attempts >= limit) return
        if (!stillNeeded(id)) continue
        onExamined(id)
        if (!eligible(id)) continue
        if (!stillCurrent()) return
        if (!stillNeeded(id)) continue
        attempts++
        onAttempt(id)
        val proof = try {
            resolve(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (!stillCurrent()) return
        if (stillNeeded(id) && proof != null && id == "discogs:release:${proof.discogsReleaseId}") {
            onVerified(id, proof)
        }
    }
}

internal data class DiscogsNativePage(
    val page: DetailPage,
    val tracks: List<NativeMetadataTrack> = emptyList(),
    /** Explicit non-playable Release facts shown in native album information. */
    val editionFacts: List<Pair<String, String>> = emptyList(),
    val hasMore: Boolean = false,
    val incomplete: Boolean = false,
    val attributionUrl: String? = null,
    /** Exact release artist, omitted for multi-artist or unproved credits. */
    val albumArtistBrowseId: String? = null,
    val albumArtistDisplayName: String? = null,
    /** Source-owned Master context, never an inferred MusicBrainz group. */
    val versionMasterId: Long? = null,
    /** Volatile exact Release evidence, only for independent artwork proof. */
    val artworkEvidence: DiscogsRecord? = null,
    /** A visible partial window is navigable, but cannot start a second pager. */
    val loadingMore: Boolean = false,
)

/** The active window must settle before the next deliberate scroll can page. */
internal fun discogsNativeArtistCanContinue(page: DiscogsNativePage?, searching: Boolean): Boolean =
    page?.page?.type == BrowseType.ARTIST && page.hasMore && !page.loadingMore && !searching

/** A version link is accepted only from a hydrated, explicitly verified
 * Master-specific carousel. Its source ID cannot be inferred from a title. */
internal fun discogsVerifiedVersionSelection(
    page: DiscogsNativePage,
    browseId: String,
): DiscogsNativeReleaseSearchRow? {
    if (page.page.type != BrowseType.ALBUM ||
        page.versionMasterId !in 1..999_999_999_999L
    ) return null
    val row = page.page.sections
        .singleOrNull { it.title == "Versões" }
        ?.items?.singleOrNull { it.browseId == browseId } ?: return null
    val id = discogsNativeDetailRouteKey(DiscogsNativeRoute.RELEASE, browseId)
        ?.removePrefix("discogs:release:")?.toLongOrNull() ?: return null
    return DiscogsNativeReleaseSearchRow(id, row.title)
}

/** Native loading skeleton, just like a MusicBrainz DetailPage pushed from Search. */
internal fun discogsNativeLoadingPage(
    browseId: String,
    title: String,
    subtitle: String,
    type: BrowseType,
): DiscogsNativePage = DiscogsNativePage(
    page = DetailPage(
        browseId = browseId, title = title, subtitle = subtitle,
        thumbnailUrl = null, songs = UiState.Loading, type = type,
    ),
)

/**
 * A revoked discography cannot keep painting its source-owned metadata.
 * If Catalog Search remains authorized, a metadata-free error page is still
 * allowed to explain which capability the listener needs to enable.
 */
internal fun discogsNativePageDisplayAllowed(
    page: DiscogsNativePage,
    discographyAuthorized: Boolean,
    catalogSearchAuthorized: Boolean,
): Boolean = discographyAuthorized || (
    catalogSearchAuthorized &&
        page.page.songs is UiState.Error &&
        page.page.sections.isEmpty() &&
        page.tracks.isEmpty() &&
        page.editionFacts.isEmpty() &&
        page.attributionUrl == null &&
        page.albumArtistBrowseId == null &&
        page.albumArtistDisplayName == null &&
        page.versionMasterId == null &&
        page.artworkEvidence == null &&
        page.page.thumbnailUrl == null
    )

/**
 * One per Android ViewModel. Independent from MusicBrainz and Apple. Search
 * and discography use separate persisted capability choices and revoke leases.
 * The only source identities stored here are Discogs Artist/Release numbers.
 */
internal class DiscogsNativeCatalogSession(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val tokenVault by lazy { DiscogsSearchTokenVault(appContext) }
    private val searchClient by lazy {
        DiscogsNativeArtistSearchClient(
            enabled = true,
            tokenProvider = { tokenVault.readForSearch() },
        )
    }
    private val releaseSearchClient by lazy {
        DiscogsNativeReleaseSearchClient(
            enabled = true, tokenProvider = { tokenVault.readForSearch() },
        )
    }
    // Search and every source-owned hydration share the same credential,
    // source gate and process-wide limiter. Anonymous fallback remains safe
    // if the token is unavailable or its authorization is rejected.
    private val editionClient by lazy {
        DiscogsClient(
            enabled = true,
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
            tokenProvider = { tokenVault.readForSearch() },
        )
    }
    private val editions by lazy { DiscogsNativeEditionClient(editionClient) }
    private val artistClient by lazy {
        DiscogsNativeArtistCatalog(
            enabled = true, editions = editions,
            tokenProvider = { tokenVault.readForSearch() },
        )
    }
    private val editorialClient by lazy {
        DiscogsNativeGenreEditorial(
            enabled = true, tokenProvider = { tokenVault.readForSearch() },
            editions = editions,
        )
    }

    internal val taxonomyDiscovery by lazy {
        DiscogsGenreDiscoverySession(
            scope = scope,
            source = DiscogsTaxonomyProbeSource { query, cursor, known ->
                editorialClient.discoverGranular(query, cursor, known, maxCandidates = 4)
            },
        )
    }

    internal val genreRecordingMemo = DiscogsGenreRecordingMemo()
    private val genreRecordingCandidateReader by lazy {
        com.music.aria.data.catalog.metadata.DiscogsRecordingEditionCandidateReader()
    }

    /** No extra Discogs request: use only the current hydrated Master/Release.
     * The generation and source snapshot must survive identity discovery. */
    internal suspend fun resolveGenreRecordingProof(
        tag: String,
        candidate: com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialCandidate,
    ): List<DiscogsGenreRecordingProof> {
        val lease = genreIdentityDemandLease(BuiltInProviderKeys.DISCOGS) ?: return emptyList()
        val generation = genreEditorialGeneration.value
        fun current() = lease.isCurrent() && genreEditorialGeneration.value == generation &&
            _genrePaging.value.tag == tag && candidate in _genrePaging.value.releases &&
            _genreEditorial.value[tag] is UiState.Success
        if (!current()) return emptyList()
        val release = editorialClient.cachedMasterReleaseEvidence(candidate.releaseId)
            ?: return emptyList()
        if (release.masterId != candidate.masterId || release.title != candidate.title ||
            release.artistNames.joinToString(", ") != candidate.artist) return emptyList()
        val editions = kotlinx.coroutines.withContext(Dispatchers.IO) {
            genreRecordingCandidateReader.read(release)
        } ?: return emptyList()
        if (!current() || editorialClient.cachedMasterReleaseEvidence(candidate.releaseId) != release)
            return emptyList()
        val proof = discogsGenreRecordingProof(release, editions)
        genreRecordingMemo.record(candidate, proof) {
            lease.isCurrent() && editorialClient.cachedMasterReleaseEvidence(candidate.releaseId) == release
        }
        return proof
    }

    internal fun currentGenreRecordingProof(tag: String): List<DiscogsGenreRecordingProof> {
        if (editorialLease() == null || _genrePaging.value.tag != tag ||
            _genreEditorial.value[tag] !is UiState.Success) return emptyList()
        return genreRecordingMemo.current(_genrePaging.value.releases)
    }

    internal fun currentGenreRecordingSelection(
        tag: String,
        item: ShelfItem,
        snapshot: DiscogsGenrePopularitySnapshot?,
    ): DiscogsGenreRecordingProof? {
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
            ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.DISCOGS,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.DISCOGS,
            ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
            ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ,
        )) ?: return null
        return discogsGenreRecordingSelection(item, currentDiscogsGenreRanking(
            tag, snapshot, currentGenreRecordingProof(tag), lease.isCurrent(),
        ))
    }

    internal fun currentCommunityGenreRecordingSelection(
        tag: String,
        label: String,
        item: ShelfItem,
        snapshot: LastFmGenreDiscoverySnapshot<DiscogsGenreRecordingProof>?,
    ): DiscogsGenreRecordingProof? {
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),
            lastFmGenreDiscoveryCapabilities(BuiltInProviderKeys.DISCOGS)) ?: return null
        val selected = selectDiscogsGenreDiscovery(tag, label, snapshot,
            currentGenreRecordingProof(tag), lease.isCurrent())
        return discogsGenreDiscoverySelection(item, selected)
            .takeIf { lease.isCurrent() && snapshot?.isCurrent?.invoke() == true }
    }

    internal fun openCommunityGenreRecording(
        tag: String,
        label: String,
        item: ShelfItem,
        snapshot: LastFmGenreDiscoverySnapshot<DiscogsGenreRecordingProof>?,
    ): Boolean {
        val proof = currentCommunityGenreRecordingSelection(tag, label, item, snapshot) ?: return false
        val release = _genrePaging.value.releases.filter { it.releaseId == proof.releaseId }
            .distinct().singleOrNull() ?: return false
        if (currentCommunityGenreRecordingSelection(tag, label, item, snapshot) != proof) return false
        openReleaseFromSearch(DiscogsNativeReleaseSearchRow(release.releaseId, release.title))
        return true
    }

    internal fun openGenreRecording(
        tag: String,
        item: ShelfItem,
        snapshot: DiscogsGenrePopularitySnapshot?,
    ): Boolean {
        val proof = currentGenreRecordingSelection(tag, item, snapshot) ?: return false
        val release = _genrePaging.value.releases.filter { it.releaseId == proof.releaseId }
            .distinct().singleOrNull() ?: return false
        if (currentGenreRecordingSelection(tag, item, snapshot) != proof) return false
        openReleaseFromSearch(DiscogsNativeReleaseSearchRow(release.releaseId, release.title))
        return true
    }

    internal suspend fun probeGenreRecordingProof(tag: String) {
        val lease = genreIdentityDemandLease(BuiltInProviderKeys.DISCOGS) ?: return
        repeat(2) {
            if (!lease.isCurrent() || _genrePaging.value.tag != tag ||
                _genreEditorial.value[tag] !is UiState.Success) return
            val candidate = genreRecordingMemo.reserve(tag, _genrePaging.value.releases)
                ?: return
            resolveGenreRecordingProof(tag, candidate)
        }
    }

    private val editorialArtworkMemo = DiscogsEditorialArtworkMemo()

    private val editorialArtworkResolver by lazy {
        com.music.aria.data.catalog.metadata.DiscogsAppleArtworkResolver()
    }

    private val editorialArtworkDimensions by lazy {
        com.music.aria.data.catalog.metadata.AppleHighResolutionArtwork(
            persistence = com.music.aria.data.catalog.metadata
                .AndroidAppleArtworkProbePersistence(appContext),
        )
    }

    /** Optional artwork for a card whose exact release was already verified
     * by this session's editorial adapter. No extra Discogs hydration. */
    internal suspend fun resolveEditorialArtwork(
        browseId: String,
        recordOutcome: (DiscogsArtworkOutcome) -> Unit = {},
    ): com.music.aria.data.catalog.metadata.DiscogsVerifiedAppleArtwork? {
        fun reject(reason: DiscogsArtworkOutcome): com.music.aria.data.catalog.metadata.DiscogsVerifiedAppleArtwork? {
            recordOutcome(reason)
            return null
        }
        val exact = discogsNativeDetailRouteKey(DiscogsNativeRoute.RELEASE, browseId)
            ?: return reject(DiscogsArtworkOutcome.NO_CURRENT_EVIDENCE)
        val releaseId = exact.substringAfterLast(':').toLongOrNull()
            ?: return reject(DiscogsArtworkOutcome.NO_CURRENT_EVIDENCE)
        val authorization = editorialLease() ?: return reject(DiscogsArtworkOutcome.POLICY_DENIED)
        val artGate = ProviderRuntime.gateOrNull() ?: return reject(DiscogsArtworkOutcome.POLICY_DENIED)
        val artTicket = artGate.open(ProviderCapability.RELEASE_ARTWORK, BuiltInProviderKeys.ITUNES)
            ?: return reject(DiscogsArtworkOutcome.POLICY_DENIED)
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            val evidence = editorialClient.cachedArtworkEvidenceForRelease(releaseId, recordOutcome)
                ?: return@withContext null
            fun authorized() = authorization.isCurrent() &&
                ProviderRuntime.gateOrNull() === artGate && artGate.accept(artTicket)
            fun currentEvidence() = editorialClient.cachedArtworkEvidenceForRelease(releaseId) == evidence
            if (!authorized()) return@withContext reject(DiscogsArtworkOutcome.POLICY_DENIED)
            editorialArtworkMemo.read(evidence)?.let { cached ->
                if (!authorized()) return@withContext reject(DiscogsArtworkOutcome.POLICY_DENIED)
                if (!currentEvidence()) return@withContext reject(DiscogsArtworkOutcome.EVIDENCE_CHANGED)
                recordOutcome(DiscogsArtworkOutcome.VERIFIED_REUSED)
                return@withContext cached
            }
            // A completed lookup may legitimately return null; distinguish it
            // from cancellation by this local timeout without swallowing outer cancellation.
            var rejection = DiscogsArtworkOutcome.NO_EXACT_APPLE_PRODUCT
            val completed = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
                Unit to editorialArtworkResolver.resolve(evidence, onRejected = { rejection = it })
            } ?: return@withContext reject(DiscogsArtworkOutcome.LOOKUP_TIMEOUT)
            if (!authorized()) return@withContext reject(DiscogsArtworkOutcome.POLICY_DENIED)
            if (!currentEvidence()) return@withContext reject(DiscogsArtworkOutcome.EVIDENCE_CHANGED)
            val proof = completed.second ?: return@withContext reject(rejection)
            val upgraded = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
                editorialArtworkDimensions.upgrade(proof.artworkUrl, 600)
            }
            if (!authorized()) return@withContext reject(DiscogsArtworkOutcome.POLICY_DENIED)
            if (!currentEvidence() || proof.discogsReleaseId != releaseId)
                return@withContext reject(DiscogsArtworkOutcome.EVIDENCE_CHANGED)
            val selected = upgraded ?: proof.artworkUrl
            if (com.music.aria.ui.screens.appleProminentArtworkOrNull(selected) == null)
                return@withContext reject(DiscogsArtworkOutcome.NO_PROMINENT_IMAGE)
            val promoted = proof.copy(artworkUrl = selected)
            editorialArtworkMemo.remember(evidence, promoted, ::authorized)
            recordOutcome(DiscogsArtworkOutcome.VERIFIED_PROMINENT)
            promoted
        }
    }

    /** One bounded progressive batch; the report measures examinations,
     * not distinct catalog size or actual successful Coil renders. */
    internal suspend fun resolveEditorialArtworkBatch(
        browseIds: List<String>,
        stillCurrent: () -> Boolean,
        onVerified: (String, com.music.aria.data.catalog.metadata.DiscogsVerifiedAppleArtwork) -> Unit,
        onAttempt: (String) -> Unit = {},
        maximumAttempts: Int = 16,
        onExamined: (String) -> Unit = {},
        stillNeeded: (String) -> Boolean = { true },
    ) {
        val report = DiscogsArtworkBatchReport()
        val started = System.nanoTime()
        try {
            resolveDiscogsEditorialArtworkBatch(
                browseIds, stillCurrent,
                resolve = { id ->
                    try {
                        resolveEditorialArtwork(id, report::record)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        report.record(DiscogsArtworkOutcome.ERROR)
                        null
                    }
                },
                onVerified = onVerified,
                eligible = { id ->
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        try {
                            id.substringAfterLast(':').toLongOrNull()?.let {
                                editorialClient.cachedArtworkEvidenceForRelease(it, report::record) != null
                            } == true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            report.record(DiscogsArtworkOutcome.ERROR)
                            false
                        }
                    }
                },
                onAttempt = onAttempt,
                maximumAttempts = maximumAttempts,
                onExamined = onExamined,
                stillNeeded = stillNeeded,
            )
        } finally {
            report.emit(System.nanoTime() - started)
        }
    }

    private val _homeEditorial = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val homeEditorial: StateFlow<UiState<List<HomeShelf>>> = _homeEditorial.asStateFlow()
    private val _genreEditorial =
        MutableStateFlow<Map<String, UiState<List<HomeShelf>>>>(emptyMap())
    val genreEditorial: StateFlow<Map<String, UiState<List<HomeShelf>>>> =
        _genreEditorial.asStateFlow()
    private var homeEditorialJob: Job? = null
    private val _homePaging = MutableStateFlow(DiscogsHomePageSnapshot())
    val homePaging: StateFlow<DiscogsHomePageSnapshot> = _homePaging.asStateFlow()
    private var homePagingJob: Job? = null
    private var homePagingEpoch = 0L
    private var genreEditorialJob: Job? = null
    private val _genrePaging = MutableStateFlow(DiscogsGenrePageSnapshot())
    val genrePaging: StateFlow<DiscogsGenrePageSnapshot> = _genrePaging.asStateFlow()
    private var genrePagingJob: Job? = null
    private var genrePagingEpoch = 0L
    private var homeEditorialAtMs = 0L
    private var homeRetryAfterMs = 0L
    private var homeSnapshotLease: ProviderReadLease? = null
    private var homeLandingComplete = false
    private var genreSnapshotLease: ProviderReadLease? = null
    private var genreLandingComplete = false
    private var genreEditorialAtMs = 0L
    private var genreEditorialTag: String? = null
    private var activeNativeGenreQuery: com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialQuery? = null
    private var homeEditorialExpiryJob: Job? = null
    private var genreEditorialExpiryJob: Job? = null
    private val _homeEditorialGeneration = MutableStateFlow(0L)
    val homeEditorialGeneration: StateFlow<Long> = _homeEditorialGeneration.asStateFlow()
    private val _genreEditorialGeneration = MutableStateFlow(0L)
    val genreEditorialGeneration: StateFlow<Long> = _genreEditorialGeneration.asStateFlow()

    // Absolute snapshot identity, not the separate per-pagination epoch.
    // Even if Loading is conflated and identical IDs reappear, a new
    // source refresh invalidates the old composition's proof projection.
    private var homeEditorialExpiryEpoch: Long
        get() = _homeEditorialGeneration.value
        set(value) { _homeEditorialGeneration.value = value }
    private var genreEditorialExpiryEpoch: Long
        get() = _genreEditorialGeneration.value
        set(value) { _genreEditorialGeneration.value = value }

    // A two-hour reuse window is not an indefinite right to display API
    // Content. Even a Home or Explore page left open overnight purges its
    // Discogs-owned metadata before the six-hour provider freshness deadline.
    private fun scheduleHomeEditorialExpiry(remainingMs: Long = 5L * 60L * 60L * 1_000L) {
        homeEditorialExpiryJob?.cancel()
        val epoch = ++homeEditorialExpiryEpoch
        homeEditorialExpiryJob = scope.launch {
            delay(remainingMs.coerceAtLeast(0L))
            if (homeEditorialExpiryEpoch == epoch) {
                ++homeEditorialExpiryEpoch
                editorialArtworkMemo.clear()
                homeEditorialJob?.cancel()
                homePagingJob?.cancel()
                ++homePagingEpoch
                _homePaging.value = DiscogsHomePageSnapshot()
                homeEditorialAtMs = 0L
                homeRetryAfterMs = 0L
                _homeEditorial.value = UiState.Loading
            }
        }
    }

    private fun scheduleGenreEditorialExpiry(remainingMs: Long = 5L * 60L * 60L * 1_000L) {
        genreEditorialExpiryJob?.cancel()
        val epoch = ++genreEditorialExpiryEpoch
        genreEditorialExpiryJob = scope.launch {
            delay(remainingMs.coerceAtLeast(0L))
            if (genreEditorialExpiryEpoch == epoch) {
                ++genreEditorialExpiryEpoch
                editorialArtworkMemo.clear()
                genreEditorialJob?.cancel()
                genrePagingJob?.cancel()
                ++genrePagingEpoch
                _genrePaging.value = DiscogsGenrePageSnapshot()
                activeNativeGenreQuery = null
                genreEditorialAtMs = 0L
                _genreEditorial.value = emptyMap()
            }
        }
    }

    private val _artists = MutableStateFlow<UiState<List<DiscogsNativeArtistSearchRow>>?>(null)
    val artists: StateFlow<UiState<List<DiscogsNativeArtistSearchRow>>?> = _artists.asStateFlow()
    private val _releasesSearch =
        MutableStateFlow<UiState<List<DiscogsNativeReleaseSearchRow>>?>(null)
    val releaseSearch: StateFlow<UiState<List<DiscogsNativeReleaseSearchRow>>?> =
        _releasesSearch.asStateFlow()
    private val _releaseSearchHasMore = MutableStateFlow(false)
    val releaseSearchHasMore: StateFlow<Boolean> = _releaseSearchHasMore.asStateFlow()
    private val _searchHasMore = MutableStateFlow(false)
    val searchHasMore: StateFlow<Boolean> = _searchHasMore.asStateFlow()
    private val _searchLoadingMore = MutableStateFlow(false)
    val searchLoadingMore: StateFlow<Boolean> = _searchLoadingMore.asStateFlow()
    private val _releaseSearchLoadingMore = MutableStateFlow(false)
    val releaseSearchLoadingMore: StateFlow<Boolean> = _releaseSearchLoadingMore.asStateFlow()
    private val _route = MutableStateFlow<DiscogsNativeRoute?>(null)
    val route: StateFlow<DiscogsNativeRoute?> = _route.asStateFlow()
    // The root navigator uses the same exact browseId route key as a
    // MusicBrainz native DetailPage. Never reuse a generic artist/release slot
    // for two distinct Discogs identities.
    private val _browseId = MutableStateFlow<String?>(null)
    val browseId: StateFlow<String?> = _browseId.asStateFlow()
    private val _detail = MutableStateFlow<UiState<DiscogsNativePage>?>(null)
    val detail: StateFlow<UiState<DiscogsNativePage>?> = _detail.asStateFlow()

    private var query = ""
    @Volatile private var searchEpoch = 0L
    // At most three source pages of twenty typed rows. Keep the raw bounded
    // observations rather than the deduplicated display representatives.
    private var artistSearchObservations = mutableListOf<DiscogsNativeArtistSearchRow>()
    private var releaseSearchObservations = mutableListOf<DiscogsNativeReleaseSearchRow>()
    /** Never let a still-open page display stale Discogs API Content beyond
     * the provider's six-hour maximum. This timer is not extended by paging. */
    private var expirationJob: Job? = null
    private var expirationEpoch = 0L

    private fun expireCurrentSnapshot() {
        expirationJob?.cancel()
        val epoch = ++expirationEpoch
        expirationJob = scope.launch {
            delay(4L * 60L * 60L * 1_000L)
            if (expirationEpoch == epoch) {
                clearSearch()
                backAll()
            }
        }
    }

    private fun ensureDetailSnapshotExpiry() {
        // Search starts this clock on its own. Home/Explore can open the
        // exact same DetailPage without any Search visit, so they also need
        // an absolute expiration. Never reset an already running deadline
        // while opening a related Release or switching native pages.
        if (expirationJob?.isActive != true) expireCurrentSnapshot()
    }

    private var searchPage = 0
    private var releaseSearchPage = 0
    private var searchJob: Job? = null
    private var releaseSearchJob: Job? = null
    private var detailJob: Job? = null
    // Direct Search -> Release -> related Release retains the original native
    // album on Back. Artist -> Release continues to use cachedArtistPage.
    private var directReleaseHistory: List<DiscogsNativePage> = emptyList()
    private var versionHistory: List<DiscogsNativePage> = emptyList()
    private var artist: DiscogsNativeArtistSearchRow? = null
    private var releases: List<DiscogsNativeArtistRelease> = emptyList()
    private var artistPage = 0
    private var artistHasMore = false
    private var artistIncomplete = false
    private var cachedArtistPage: DiscogsNativePage? = null

    private fun lease(capability: ProviderCapability): ProviderReadLease? =
        ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),
            listOf(capability to BuiltInProviderKeys.DISCOGS))

    /** Keep the very same native artist/album header on network failure. */
    private fun editorialLease(): ProviderReadLease? =
        ProviderReadLease.acquire(
            ProviderRuntime.gateOrNull(),
            listOf(
                ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.DISCOGS,
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.DISCOGS,
            ),
        )

    /**
     * Source-only Home discovery: a small bounded cross-genre sample, with
     * exact Discogs IDs and no implied chart ranking or false latest-date.
     * Providers are independently selectable; MB/iTunes need not be enabled.
     */
    fun loadHomeEditorial(force: Boolean = false) {
        val now = System.currentTimeMillis()
        // Authorization is checked BEFORE cache reuse. A capability revoked
        // while the old snapshot is still fresh must not keep its cards live.
        val lease = editorialLease()
        if (lease == null) {
            homeEditorialJob?.cancel()
            homePagingJob?.cancel()
            ++homePagingEpoch
            _homePaging.value = DiscogsHomePageSnapshot()
            homeEditorialExpiryJob?.cancel()
            ++homeEditorialExpiryEpoch
            homeEditorialAtMs = 0L
            homeRetryAfterMs = 0L
            _homeEditorial.value = UiState.Error(
                "Ative Busca e Discografia do Discogs em Provedores.",
            )
            return
        }
        if (!force && (homeEditorialJob?.isActive == true && homeSnapshotLease?.isCurrent() == true ||
            homeSnapshotLease?.isCurrent() == true && now < homeRetryAfterMs ||
            discogsEditorialSnapshotReusable(
                homeEditorialAtMs, now, _homeEditorial.value,
                completeLanding = homeLandingComplete,
                originalLeaseCurrent = homeSnapshotLease?.isCurrent() == true,
            )
        )) return
        val priorAt = homeEditorialAtMs
        val priorShelf = (_homeEditorial.value as? UiState.Success)?.takeIf {
            homeSnapshotLease?.isCurrent() == true &&
                discogsEditorialSnapshotReusable(priorAt, now, it) && it.data.isNotEmpty()
        }
        val priorPaging = _homePaging.value.copy(loading = false)
        homeEditorialJob?.cancel()
        homePagingJob?.cancel()
        val editorialEpoch = ++homePagingEpoch
        _homePaging.value = if (priorShelf != null) priorPaging else DiscogsHomePageSnapshot()
        if (priorShelf == null) {
            homeSnapshotLease = lease
            homeLandingComplete = false
            homeEditorialAtMs = now
            scheduleHomeEditorialExpiry()
            _homeEditorial.value = UiState.Loading
        }
        // A retained snapshot keeps its original expiry while a refresh runs.
        val job = scope.launch(Dispatchers.IO) {
            val verified = mutableListOf<DiscogsEditorialCandidate>()
            var failure: String? = null
            var authorizationFailed = false
            val landingCursors = mutableMapOf<DiscogsEditorialQuery, DiscogsEditorialCursor>()
            val acquisition = com.music.aria.data.catalog.metadata.discogs.DiscogsLandingBudget()
            // Diverse verified catalog slices instead of only Pop and Rock.
            // Publish incrementally and stop at the bounded Home target; no
            // implied chart order, genre-wide completeness or fabricated art.
            for ((index, tag) in discogsHomeDiscoveryTags.withIndex()) {
                val distinctMasters = verified.distinctBy { it.masterId }.size
                val later = discogsHomeDiscoveryTags.size - index - 1
                if (distinctMasters >= 10 || !acquisition.canStart(later)) break
                val request = discogsEditorialQueriesForTag(tag).firstOrNull() ?: continue
                // Reserve one verified slot for each later genre, so success
                // in Pop/Rock cannot prevent K-pop, Metal, R&B and Folk
                // from even being queried. This is discovery, not a chart.
                val budget = discogsMultiStylePageBudget(
                    verifiedMasters = distinctMasters,
                    remainingQueries = discogsHomeDiscoveryTags.size - index - 1,
                    totalSlots = 10,
                ).coerceAtMost(2)
                val inflight = mutableListOf<DiscogsEditorialCandidate>()
                val result = try {
                    editorialClient.discoverDistinct(
                        request, maxReleases = budget,
                        knownMasterIds = verified.map { it.masterId }.toSet(),
                        onCheckpoint = { landingCursors[request] = it },
                        landingBudget = acquisition, laterPredicates = later,
                        onVerified = { candidate ->
                            if (lease.isCurrent() && homePagingEpoch == editorialEpoch &&
                                candidate.masterId !in verified.map { it.masterId } &&
                                inflight.none { it.masterId == candidate.masterId }
                            ) {
                                inflight += candidate
                                val preview = discogsEditorialShelves(
                                    verified + inflight, home = true,
                                )
                                if (priorShelf == null && preview.isNotEmpty())
                                    _homeEditorial.value = UiState.Success(preview)
                            }
                        },
                    )
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { DiscogsEditorialResult.Unavailable }
                if (!lease.isCurrent() || homePagingEpoch != editorialEpoch) return@launch
                if (result is DiscogsEditorialResult.Verified) {
                    verified += result.releases
                    val shelves = discogsEditorialShelves(verified, home = true)
                    if (priorShelf == null && shelves.isNotEmpty()) _homeEditorial.value = UiState.Success(shelves)
                }
                // A partially successful landing still has a terminal reason.
                // Preserve the cards, but do not enter another predicate after
                // a throttle or authorization failure.
                val interruption = if (result is DiscogsEditorialResult.Verified)
                    result.interruption else result
                when (interruption) {
                    null -> Unit
                    DiscogsEditorialResult.Unauthorized -> {
                        authorizationFailed = true
                        failure = "Configure o token do Discogs em Conexões."
                        break
                    }
                    DiscogsEditorialResult.Disabled -> {
                        authorizationFailed = true
                        failure = "Ative Busca e Discografia do Discogs em Provedores."
                        break
                    }
                    is DiscogsEditorialResult.Throttled -> {
                        failure = "O Discogs limitou temporariamente as consultas."
                        break
                    }
                    else -> failure = "Não foi possível consultar o catálogo Discogs."
                }
            }
            if (!lease.isCurrent() || homePagingEpoch != editorialEpoch) return@launch
            val shelves = if (authorizationFailed) emptyList() else discogsEditorialShelves(verified, home = true)
            if (discogsRetainInterruptedLanding(
                    authorizationFailed, failure != null, priorAt, System.currentTimeMillis(),
                    priorShelf, homeSnapshotLease?.isCurrent() == true,
                )
            ) {
                _homePaging.value = priorPaging.copy(failed = true)
                homeRetryAfterMs = System.currentTimeMillis() + 30_000L
                return@launch
            }
            homeSnapshotLease = lease
            homeLandingComplete = failure == null
            homeRetryAfterMs = if (failure != null) System.currentTimeMillis() + 30_000L else 0L
            homeEditorialAtMs = now
            scheduleHomeEditorialExpiry(5L * 60L * 60L * 1_000L - (System.currentTimeMillis() - now))
            _homePaging.value = DiscogsHomePageSnapshot()
            _homeEditorial.value = if (shelves.isNotEmpty()) UiState.Success(shelves)
                else UiState.Error(failure ?: "Nenhum lançamento Discogs verificado nesta amostra.")
            if (shelves.isNotEmpty()) {
                val granularQueries = discogsHomeGranularQueries()
                _homePaging.value = initialDiscogsHomePageSnapshot(
                    verified, granularQueries.size,
                    granularQueries.mapIndexedNotNull { index, predicate ->
                        landingCursors[predicate]?.let { index to it }
                    }.toMap(),
                ).copy(failed = failure != null)
            }
        }
        homeEditorialJob = job
        val unregister = lease.cancelJobOnRevoke(job)
        job.invokeOnCompletion { unregister() }
    }

    /**
     * Round-robin Home continuations query real Discogs Genre/Style predicates.
     * Each gesture checks at most twelve source-index candidates, no more than
     * three four-position chunks. Already verified Masters are never repeated.
     */
    fun loadMoreHomeEditorial() {
        val current = _homePaging.value
        if (!current.hasMore || current.loading ||
            homeEditorialJob?.isActive == true || homePagingJob?.isActive == true ||
            (_homeEditorial.value as? UiState.Success<List<HomeShelf>>)?.data.isNullOrEmpty()
        ) return
        val queries = discogsHomeGranularQueries()
        if (queries.size != current.cursors.size) return
        val lease = homeSnapshotLease?.takeIf { it.isCurrent() } ?: return
        val epoch = ++homePagingEpoch
        _homePaging.value = current.copy(loading = true, failed = false)
        val job = scope.launch(Dispatchers.IO) {
            val gesture = scanDiscogsHomeGesture(
                current, queries, editorialClient,
                stillCurrent = { lease.isCurrent() && homePagingEpoch == epoch },
                onVerified = { candidate ->
                    val visible = _homePaging.value
                    if (lease.isCurrent() && homePagingEpoch == epoch &&
                        candidate.masterId !in visible.knownMasterIds) {
                        _homePaging.value = visible.copy(
                            knownMasterIds = visible.knownMasterIds + candidate.masterId,
                            releases = visible.releases + candidate, loading = true,
                        )
                    }
                },
            ) ?: return@launch
            if (lease.isCurrent() && homePagingEpoch == epoch)
                _homePaging.value = gesture.state
        }
        homePagingJob = job
        val unregister = lease.cancelJobOnRevoke(job)
        job.invokeOnCompletion {
            unregister()
            if (homePagingEpoch == epoch) {
                _homePaging.value = if (!lease.isCurrent()) DiscogsHomePageSnapshot()
                else _homePaging.value.copy(loading = false)
            }
        }
    }

    /** Typed Discogs Genre or Style, verified by hydrated source Master data. */
    fun loadGenreEditorial(tag: String, force: Boolean = false) {
        val native = com.music.aria.data.catalog.metadata.discogsNativeGenreKey(tag) != null
        if (!native && canonicalAllExploreGenres.none { it.tag == tag }) return
        val now = System.currentTimeMillis()
        val lease = editorialLease()
        if (lease == null) {
            genreEditorialJob?.cancel()
            genrePagingJob?.cancel()
            ++genrePagingEpoch
            _genrePaging.value = DiscogsGenrePageSnapshot()
            activeNativeGenreQuery = null
            genreEditorialExpiryJob?.cancel()
            ++genreEditorialExpiryEpoch
            genreEditorialAtMs = 0L
            _genreEditorial.value = mapOf(tag to UiState.Error(
                "Ative Busca e Discografia do Discogs em Provedores.",
            ))
            return
        }
        val nativeQuery = if (native) {
            val observations = com.music.aria.data.catalog.metadata.dynamicNativeGenres(
                discogsTaxonomySeeds(_homePaging.value, _genrePaging.value,
                    taxonomyDiscovery.currentEvidence()),
                setOf(BuiltInProviderKeys.DISCOGS),
            )
            com.music.aria.data.catalog.metadata.observedDiscogsGenreQuery(tag, observations)
                ?: activeNativeGenreQuery?.takeIf { genreEditorialTag == tag }
        } else null
        if (native && nativeQuery == null) {
            _genreEditorial.value = mapOf(tag to UiState.Error("Gênero não disponível na fonte."))
            return
        }
        if (!force && genreEditorialTag == tag &&
            (genreEditorialJob?.isActive == true && genreSnapshotLease?.isCurrent() == true ||
                discogsEditorialSnapshotReusable(
                    genreEditorialAtMs, now, _genreEditorial.value[tag],
                    completeLanding = genreLandingComplete,
                    originalLeaseCurrent = genreSnapshotLease?.isCurrent() == true,
                ))
        ) return
        val priorAt = genreEditorialAtMs
        val priorShelf = (_genreEditorial.value[tag] as? UiState.Success)?.takeIf {
            genreEditorialTag == tag && activeNativeGenreQuery == nativeQuery &&
                genreLandingComplete && genreSnapshotLease?.isCurrent() == true &&
                discogsEditorialSnapshotReusable(priorAt, now, it) && it.data.isNotEmpty()
        }
        val priorPaging = _genrePaging.value.copy(loading = false)
        genreEditorialJob?.cancel()
        genrePagingJob?.cancel()
        val editorialEpoch = ++genrePagingEpoch
        _genrePaging.value = if (priorShelf != null) priorPaging else DiscogsGenrePageSnapshot(tag = tag)
        genreEditorialTag = tag
        activeNativeGenreQuery = nativeQuery
        val queries = nativeQuery?.let(::listOf) ?: discogsEditorialQueriesForTag(tag)
        if (queries.isEmpty()) {
            genreEditorialAtMs = 0L
            genreEditorialExpiryJob?.cancel()
            ++genreEditorialExpiryEpoch
            _genreEditorial.value = mapOf(tag to UiState.Error(
                "Este gênero ainda não possui correspondência verificada no Discogs.",
            ))
            return
        }
        if (priorShelf == null) {
            genreSnapshotLease = lease
            genreLandingComplete = false
            genreEditorialAtMs = now
            scheduleGenreEditorialExpiry()
            _genreEditorial.value = mapOf(tag to UiState.Loading)
        }
        val job = scope.launch(Dispatchers.IO) {
            val landing = scanDiscogsGenreLanding(
                queries, editorialClient,
                recentDate = java.time.LocalDate.now(java.time.ZoneOffset.UTC),
                stillCurrent = { lease.isCurrent() && genrePagingEpoch == editorialEpoch &&
                    genreEditorialTag == tag },
                onProgress = { rows ->
                    val preview = discogsEditorialShelves(rows)
                    if (lease.isCurrent() && genrePagingEpoch == editorialEpoch &&
                        genreEditorialTag == tag && priorShelf == null && preview.isNotEmpty()
                    ) _genreEditorial.value = mapOf(tag to UiState.Success(preview))
                },
            ) ?: return@launch
            if (!lease.isCurrent() || genrePagingEpoch != editorialEpoch ||
                genreEditorialTag != tag
            ) return@launch
            val failure = when (landing.failure) {
                DiscogsEditorialResult.Unauthorized -> "Configure o token do Discogs em Conexões."
                DiscogsEditorialResult.Disabled -> "Ative Busca e Discografia do Discogs em Provedores."
                is DiscogsEditorialResult.Throttled -> "O Discogs limitou temporariamente as consultas."
                null -> null
                else -> "Não foi possível consultar este gênero no Discogs."
            }
            val authorizationFailed = landing.failure == DiscogsEditorialResult.Unauthorized ||
                landing.failure == DiscogsEditorialResult.Disabled
            val shelves = if (authorizationFailed) emptyList() else discogsEditorialShelves(landing.releases)
            if (discogsRetainInterruptedLanding(
                    authorizationFailed, failure != null, priorAt, System.currentTimeMillis(),
                    priorShelf, genreSnapshotLease?.isCurrent() == true,
                )
            ) {
                _genrePaging.value = priorPaging.copy(failed = true)
                return@launch
            }
            genreSnapshotLease = lease
            genreLandingComplete = failure == null
            genreEditorialAtMs = now
            scheduleGenreEditorialExpiry(5L * 60L * 60L * 1_000L - (System.currentTimeMillis() - now))
            _genrePaging.value = DiscogsGenrePageSnapshot(tag = tag)
            _genreEditorial.value = mapOf(tag to if (shelves.isNotEmpty()) {
                UiState.Success(shelves)
            } else UiState.Error(failure ?:
                "Nenhum lançamento com classificação Discogs verificada nesta amostra."))
            if (shelves.isNotEmpty()) _genrePaging.value = landing.paging(tag).copy(failed = failure != null)
        }
        genreEditorialJob = job
        val unregister = lease.cancelJobOnRevoke(job)
        job.invokeOnCompletion { unregister() }
    }

    /** Bounded, scroll-triggered Discogs candidate scan on the SAME genre page. */
    fun loadMoreGenreEditorial(tag: String) {
        if (genreEditorialTag != tag || genreEditorialJob?.isActive == true ||
            (_genreEditorial.value[tag] as? UiState.Success<List<HomeShelf>>)?.data.isNullOrEmpty()
        ) return
        val current = _genrePaging.value
        if (current.cursor == null) return
        val queries = activeNativeGenreQuery?.let(::listOf) ?: discogsEditorialQueriesForTag(tag)
        if (queries.getOrNull(current.queryIndex) == null) return
        if (current.tag != tag || current.loading ||
            genrePagingJob?.isActive == true
        ) return
        val lease = genreSnapshotLease?.takeIf { it.isCurrent() } ?: return
        val epoch = ++genrePagingEpoch
        _genrePaging.value = current.copy(loading = true, failed = false)
        val job = scope.launch(Dispatchers.IO) {
            val gesture = scanDiscogsGenreGesture(
                current, tag, queries, editorialClient,
                stillCurrent = { lease.isCurrent() && genrePagingEpoch == epoch &&
                    genreEditorialTag == tag },
                onVerified = { candidate ->
                    if (lease.isCurrent() && genrePagingEpoch == epoch && genreEditorialTag == tag) {
                        appendDiscogsGenreVerified(_genrePaging.value, tag, candidate)?.let {
                            _genrePaging.value = it
                        }
                    }
                },
            ) ?: return@launch
            if (lease.isCurrent() && genrePagingEpoch == epoch && genreEditorialTag == tag)
                _genrePaging.value = gesture.state
        }
        genrePagingJob = job
        val unregister = lease.cancelJobOnRevoke(job)
        job.invokeOnCompletion {
            unregister()
            if (genrePagingEpoch == epoch && _genrePaging.value.tag == tag &&
                _genrePaging.value.loading
            ) _genrePaging.value = _genrePaging.value.copy(
                loading = false, failed = true,
            )
        }
    }

    private fun failDetail(message: String) {
        val current = (_detail.value as? UiState.Success)?.data
        _detail.value = if (current == null) UiState.Error(message)
            else UiState.Success(current.copy(page = current.page.copy(
                songs = UiState.Error(message),
            )))
    }

    /** Removing consent closes even previously painted provider-owned results. */
    fun purgeRevoked() {
        taxonomyDiscovery.purgeRevoked()
        genreRecordingMemo.purgeRevoked()
        if (ProviderRuntime.gateOrNull()?.open(
                ProviderCapability.RELEASE_ARTWORK, BuiltInProviderKeys.ITUNES,
            ) == null || editorialLease() == null
        ) editorialArtworkMemo.clear()
        val editorialDenied = editorialLease() == null
        if (editorialDenied || homeSnapshotLease?.isCurrent() == false) {
            homeSnapshotLease = null
            homeLandingComplete = false
            homeEditorialJob?.cancel()
            homePagingJob?.cancel()
            ++homePagingEpoch
            _homePaging.value = DiscogsHomePageSnapshot()
            homeEditorialExpiryJob?.cancel()
            ++homeEditorialExpiryEpoch
            homeEditorialAtMs = 0L
            homeRetryAfterMs = 0L
            _homeEditorial.value = UiState.Loading
        }
        if (editorialDenied || genreSnapshotLease?.isCurrent() == false) {
            genreSnapshotLease = null
            genreLandingComplete = false
            genreEditorialJob?.cancel()
            genrePagingJob?.cancel()
            ++genrePagingEpoch
            _genrePaging.value = DiscogsGenrePageSnapshot()
            activeNativeGenreQuery = null
            genreEditorialExpiryJob?.cancel()
            ++genreEditorialExpiryEpoch
            genreEditorialAtMs = 0L
            _genreEditorial.value = emptyMap()
        }
        if (lease(ProviderCapability.CATALOG_SEARCH) == null) clearSearch()
        if (lease(ProviderCapability.EDITORIAL_DISCOGRAPHY) == null) backAll()
    }

    fun clearSearch() {
        ++searchEpoch
        artistSearchObservations = mutableListOf()
        releaseSearchObservations = mutableListOf()
        searchJob?.cancel()
        releaseSearchJob?.cancel()
        searchJob = null
        releaseSearchJob = null
        query = ""
        searchPage = 0
        releaseSearchPage = 0
        _searchHasMore.value = false
        _releaseSearchHasMore.value = false
        _searchLoadingMore.value = false
        _releaseSearchLoadingMore.value = false
        _artists.value = null
        _releasesSearch.value = null
    }

    fun search(raw: String) {
        clearSearch()
        backAll()
        query = raw.trim()
        if (query.isBlank()) return
        expireCurrentSnapshot()
        _artists.value = UiState.Loading
        _releasesSearch.value = UiState.Loading
        loadNextSearchPage()
        loadNextReleaseSearchPage()
    }

    fun loadNextSearchPage() {
        if (query.isBlank() || searchJob?.isActive == true) return
        if (searchPage != 0 && !_searchHasMore.value) return
        val subject = query
        val epoch = searchEpoch
        val observations = artistSearchObservations
        val firstPage = searchPage + 1
        val authorization = lease(ProviderCapability.CATALOG_SEARCH)
        if (authorization == null) {
            _artists.value = UiState.Error(
                if (!tokenVault.configured()) "discogs_token_required"
                else "discogs_search_disabled",
            )
            return
        }
        _searchLoadingMore.value = true
        val job = scope.launch(Dispatchers.Main.immediate) {
            try {
            var currentPage = firstPage
            while (true) {
                val result = try { withContext(Dispatchers.IO) { searchClient.search(subject, currentPage) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { DiscogsNativeArtistSearchResult.Unavailable }
                if (searchEpoch != epoch || query != subject || !authorization.isCurrent()) return@launch
                when (result) {
                    is DiscogsNativeArtistSearchResult.Success -> {
                        val rows = result.page.artists.asSequence()
                            .map { DiscogsNativeArtistSearchRow(it.artistId, it.name) }
                            .toList()
                        val previous = (_artists.value as? UiState.Success)?.data.orEmpty()
                        searchPage = currentPage
                        _searchHasMore.value = result.page.nextPage != null
                        // "(2)" suffixes are Discogs disambiguators, not
                        // visible artist names. The native Artist tab must
                        // collapse duplicate display names just like General,
                        // while a click retains the selected exact source ID.
                        // We never claim that two Discogs IDs are the same
                        // identity outside this search presentation.
                        observations += rows
                        val combined = discogsSearchVerifiedArtistObservations(observations)
                            .filter { discogsSearchArtistRank(subject, it.name) != null }
                        // Do not reorder already published artist cards on continuation.
                        // Corroborate homonyms only on the first landing and only
                        // while both source capabilities remain authorized.
                        val editorialLease = if (currentPage == 1 && previous.isEmpty())
                            lease(ProviderCapability.EDITORIAL_DISCOGRAPHY) else null
                        val resolved = if (editorialLease != null) {
                            withContext(Dispatchers.IO) {
                                discogsResolveArtistSearchHomonyms(
                                    query = subject, rows = combined,
                                    stillCurrent = { searchEpoch == epoch && query == subject &&
                                        authorization.isCurrent() && editorialLease.isCurrent() },
                                    searchReleases = { releaseSearchClient.search(subject) },
                                    readRelease = editionClient::fetchRelease,
                                ).rows
                            }.takeIf { editorialLease.isCurrent() } ?: combined
                        } else combined
                        if (searchEpoch != epoch || query != subject || !authorization.isCurrent()) return@launch
                        // Preserve first-page evidence ordering without throwing
                        // away hidden homonyms or conflicting later observations.
                        if (currentPage == 1) {
                            val ordering = resolved.mapIndexed { index, row -> row.artistId to index }.toMap()
                            observations.sortBy { ordering[it.artistId] ?: Int.MAX_VALUE }
                        }
                        val candidates = discogsSearchDistinctArtists(subject, resolved)
                        val exact = candidates.any {
                            (discogsSearchArtistRank(subject, it.name) ?: 99) <= 2
                        }
                        val projected = if (exact) candidates.filter {
                            (discogsSearchArtistRank(subject, it.name) ?: 99) <= 2
                        } else candidates.take(12)
                        val seen = previous.map { it.artistId }.toSet()
                        val fresh = projected.count { it.artistId !in seen }
                        // Continue across duplicate-only/irrelevant pages even
                        // after a productive first page, within the source cap.
                        if (discogsSearchNeedsNextRelevantPage(
                                fresh, result.page.nextPage,
                            )
                        ) {
                            // Even a valid empty page is a settled snapshot.
                            // Keep its retry affordance if the next read fails.
                            _artists.value = UiState.Success(projected)
                            currentPage = requireNotNull(result.page.nextPage)
                            continue
                        }
                        _artists.value = UiState.Success(projected)
                    }
                    DiscogsNativeArtistSearchResult.AuthenticationRequired -> {
                        _searchHasMore.value = false
                        _artists.value = UiState.Error("discogs_token_required")
                    }
                    DiscogsNativeArtistSearchResult.Disabled -> {
                        _searchHasMore.value = false
                        _artists.value = UiState.Error("discogs_search_disabled")
                    }
                    else -> {
                        if (discogsSearchCanRetrySettledPage(searchPage, _artists.value)) {
                            _searchHasMore.value = true
                        } else {
                            _searchHasMore.value = false
                            _artists.value = UiState.Error("discogs_catalog_unavailable")
                        }
                    }
                }
                break
            }
            } finally {
                if (searchEpoch == epoch) _searchLoadingMore.value = false
            }
        }
        searchJob = job
        val unregister = authorization.cancelJobOnRevoke(job)
        job.invokeOnCompletion { unregister() }
    }

    fun loadNextReleaseSearchPage() {
        if (query.isBlank() || releaseSearchJob?.isActive == true) return
        if (releaseSearchPage != 0 && !_releaseSearchHasMore.value) return
        val subject = query
        val epoch = searchEpoch
        val observations = releaseSearchObservations
        val firstPage = releaseSearchPage + 1
        val authorization = lease(ProviderCapability.CATALOG_SEARCH)
        if (authorization == null) {
            _releasesSearch.value = UiState.Error(
                if (!tokenVault.configured()) "discogs_token_required"
                else "discogs_search_disabled",
            )
            return
        }
        _releaseSearchLoadingMore.value = true
        val job = scope.launch(Dispatchers.Main.immediate) {
            try {
            var currentPage = firstPage
            while (true) {
                val result = try { withContext(Dispatchers.IO) { releaseSearchClient.search(subject, currentPage) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { DiscogsNativeReleaseSearchResult.Unavailable }
                if (searchEpoch != epoch || query != subject || !authorization.isCurrent()) return@launch
                when (result) {
                    is DiscogsNativeReleaseSearchResult.Success -> {
                        val rows = result.page.releases.map {
                            DiscogsNativeReleaseSearchRow(it.releaseId, it.title, it.masterId)
                        }
                        val previous =
                            (_releasesSearch.value as? UiState.Success)?.data.orEmpty()
                        observations += rows
                        val merged = discogsSearchDistinctReleases(subject, observations)
                        releaseSearchPage = currentPage
                        _releaseSearchHasMore.value = result.page.nextPage != null
                        if (discogsSearchNeedsNextRelevantPage(
                                (merged.size - previous.size).coerceAtLeast(0), result.page.nextPage,
                            )
                        ) {
                            // Publish a better-ranked representative even when this
                            // page contributes no new Master/Release identity.
                            _releasesSearch.value = UiState.Success(merged)
                            currentPage = requireNotNull(result.page.nextPage)
                            continue
                        }
                        _releasesSearch.value = UiState.Success(merged)
                    }
                    DiscogsNativeReleaseSearchResult.AuthenticationRequired -> {
                        _releaseSearchHasMore.value = false
                        _releasesSearch.value = UiState.Error("discogs_token_required")
                    }
                    DiscogsNativeReleaseSearchResult.Disabled -> {
                        _releaseSearchHasMore.value = false
                        _releasesSearch.value = UiState.Error("discogs_search_disabled")
                    }
                    else -> {
                        if (discogsSearchCanRetrySettledPage(releaseSearchPage, _releasesSearch.value)) {
                            _releaseSearchHasMore.value = true
                        } else {
                            _releaseSearchHasMore.value = false
                            _releasesSearch.value = UiState.Error("discogs_catalog_unavailable")
                        }
                    }
                }
                break
            }
            } finally {
                if (searchEpoch == epoch) _releaseSearchLoadingMore.value = false
            }
        }
        releaseSearchJob = job
        val unregister = authorization.cancelJobOnRevoke(job)
        job.invokeOnCompletion { unregister() }
    }

    private suspend fun sampleVerifiedVersions(source: DiscogsRecord): DiscogsVerifiedVersionSample =
        sampleDiscogsVerifiedVersions(source, editionClient::fetchMasterVersionPreview,
            editionClient::fetchRelease)

    /**
     * Exact typed Discogs Release search selection. Hydrate the chosen source
     * ID directly, with no artist page or MusicBrainz requirement.
     */
    fun openReleaseFromSearch(
        selected: DiscogsNativeReleaseSearchRow,
        retainDirectParent: Boolean = false,
        expectedMasterId: Long? = null,
        expectedArtistId: Long? = null,
    ) {
        if (selected.releaseId !in 1..999_999_999_999L || selected.title.isBlank()) return
        val previous = if (retainDirectParent && artist == null &&
            _route.value == DiscogsNativeRoute.RELEASE
        ) (_detail.value as? UiState.Success)?.data?.takeIf {
            it.page.type == BrowseType.ALBUM && it.page.browseId == _browseId.value
        } else null
        val history = if (previous != null)
            (directReleaseHistory + previous).takeLast(8) else emptyList()
        // Retained parent pages share the original absolute expiry deadline,
        // even when the first album was opened from Home rather than Search.
        clearDetail(retainingHistory = history.isNotEmpty())
        ensureDetailSnapshotExpiry()
        directReleaseHistory = history
        _browseId.value = selected.browseId
        _route.value = DiscogsNativeRoute.RELEASE
        _detail.value = UiState.Success(discogsNativeLoadingPage(
            selected.browseId, selected.title, "Lançamento", BrowseType.ALBUM,
        ))
        val authorization = lease(ProviderCapability.EDITORIAL_DISCOGRAPHY)
        if (authorization == null) {
            failDetail("Ative a Discografia do Discogs em Provedores.")
            return
        }
        val job = scope.launch(Dispatchers.Main.immediate) {
            val response = try {
                withContext(Dispatchers.IO) { editionClient.fetchRelease(selected.releaseId) }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { DiscogsLookupResult.Unavailable }
            if (!authorization.isCurrent() || artist != null ||
                !discogsNativeDetailRequestMatches(
                    _route.value, _browseId.value, selected.browseId,
                )) return@launch
            val record = (response as? DiscogsLookupResult.Found)?.record
            if (record == null || !discogsDirectReleaseMatches(
                    record, selected.releaseId, expectedMasterId, expectedArtistId,
                )
            ) {
                failDetail("Não foi possível carregar esta edição Discogs.")
                return@launch
            }
            // Paint the canonical album immediately, then enrich the SAME
            // DetailPage with a bounded source-verified editions sample.
            val credit = record.artistNames.joinToString(", ")
            val initial = discogsReleasePage(credit, record)
            _detail.value = UiState.Success(initial)
            val variants = withContext(Dispatchers.IO) { sampleVerifiedVersions(record) }
            if (!authorization.isCurrent() || artist != null ||
                _route.value != DiscogsNativeRoute.RELEASE ||
                _browseId.value != selected.browseId
            ) return@launch
            val withVersions = discogsReleasePage(
                credit, record, versionRecords = variants.records,
                versionsIncomplete = variants.incomplete,
            )
            if (variants.records.isNotEmpty() || variants.incomplete) {
                _detail.value = UiState.Success(withVersions)
            }
            val exactArtistId = initial.albumArtistBrowseId
                ?.removePrefix("discogs:artist:")?.toLongOrNull()
                ?.takeIf { !record.unofficial } ?: return@launch
            // Only one bounded, independently verified Discogs Artist page.
            // Do not re-identify a release through a similar artist name.
            val related = try {
                withContext(Dispatchers.IO) { artistClient.load(exactArtistId, 1) }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { DiscogsNativeArtistLoad.Unavailable }
            if (!authorization.isCurrent() || artist != null ||
                _route.value != DiscogsNativeRoute.RELEASE ||
                _browseId.value != selected.browseId
            ) return@launch
            if (related is DiscogsNativeArtistLoad.Success) {
                val enriched = discogsReleasePage(
                    record.artistNames.single(), record, related.releases,
                    versionRecords = variants.records,
                    versionsIncomplete = variants.incomplete,
                )
                _detail.value = UiState.Success(enriched.copy(
                    incomplete = enriched.incomplete ||
                        related.incomplete || related.hasMore,
                ))
            }
        }
        detailJob = job
        val unregister = authorization.cancelJobOnRevoke(job)
        job.invokeOnCompletion { unregister() }
    }

    /**
     * Home, Explore and Search route through the SAME source-owned catalog
     * session. A malformed Discogs ID is consumed (fail-closed), never
     * handed to a legacy album screen or a name-based search.
     */
    fun openFromShelf(item: ShelfItem): Boolean {
        val browseId = item.browseId ?: return false
        if (!browseId.startsWith("discogs:")) return false
        when {
            discogsNativeDetailRouteKey(DiscogsNativeRoute.RELEASE, browseId) != null ->
                openReleaseFromSearch(DiscogsNativeReleaseSearchRow(
                    browseId.substringAfterLast(':').toLong(), item.title,
                ))
            discogsNativeDetailRouteKey(DiscogsNativeRoute.ARTIST, browseId) != null ->
                openArtist(DiscogsNativeArtistSearchRow(
                    browseId.substringAfterLast(':').toLong(), item.title,
                ))
        }
        return true
    }

    fun openArtist(selected: DiscogsNativeArtistSearchRow) {
        if (selected.artistId !in 1..999_999_999_999L || selected.name.isBlank()) return
        backAll()
        ensureDetailSnapshotExpiry()
        artist = selected
        _browseId.value = selected.browseId
        _route.value = DiscogsNativeRoute.ARTIST
        _detail.value = UiState.Success(discogsNativeLoadingPage(
            selected.browseId, discogsArtistDisplayName(selected.name),
            "Artista", BrowseType.ARTIST,
        ))
        loadNextArtistPage()
    }

    fun loadNextArtistPage() {
        val current = artist ?: return
        if (_route.value != DiscogsNativeRoute.ARTIST ||
            detailJob?.isActive == true || (artistPage != 0 && !artistHasMore)) return
        val authorization = lease(ProviderCapability.EDITORIAL_DISCOGRAPHY)
        if (authorization == null) {
            failDetail("Ative a Discografia do Discogs em Provedores.")
            return
        }
        val page = artistPage + 1
        cachedArtistPage?.let { _detail.value = UiState.Success(it.copy(loadingMore = true)) }
        val job = scope.launch(Dispatchers.Main.immediate) {
            val window = try {
                val known = releases
                withContext(Dispatchers.IO) {
                    artistClient.loadWindow(current.artistId, page, known) { verified ->
                        withContext(Dispatchers.Main.immediate) {
                            if (artist == current && authorization.isCurrent() &&
                                _route.value == DiscogsNativeRoute.ARTIST &&
                                _browseId.value == current.browseId
                            ) {
                                // Publish the verified rows and their navigation
                                // backing together. An interrupted window remains
                                // retryable at the same source page.
                                releases = discogsVerifiedArtistPageReleases(current, releases + verified)
                                artistHasMore = true
                                val snapshot = discogsArtistPage(
                                    current, releases, hasMore = true, incomplete = true,
                                )
                                cachedArtistPage = snapshot
                                _detail.value = UiState.Success(snapshot.copy(loadingMore = true))
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) {
                  DiscogsNativeArtistWindow(DiscogsNativeArtistLoad.Unavailable)
              }
            if (artist != current || !authorization.isCurrent() ||
                _route.value != DiscogsNativeRoute.ARTIST ||
                _browseId.value != current.browseId) return@launch
            when (val response = window.result) {
                is DiscogsNativeArtistLoad.Success -> {
                    releases = discogsVerifiedArtistPageReleases(current, releases + response.releases)
                    // Only settled source pages advance; the last interrupted
                    // page stays retryable even after a productive earlier page.
                    artistPage += window.completedPages
                    artistHasMore = response.hasMore || response.retryCurrentPage
                    artistIncomplete = artistIncomplete || window.settledIncomplete
                    val result = discogsArtistPage(current, releases,
                        artistHasMore, artistIncomplete || response.retryCurrentPage)
                    cachedArtistPage = result
                    _detail.value = UiState.Success(result)
                }
                DiscogsNativeArtistLoad.Disabled ->
                    failDetail("Ative a Discografia do Discogs em Provedores.")
                else -> {
                    if (cachedArtistPage == null) {
                        failDetail("Não foi possível carregar este artista Discogs.")
                    } else {
                        val retryable = cachedArtistPage!!.copy(
                            incomplete = true, loadingMore = false,
                        )
                        cachedArtistPage = retryable
                        _detail.value = UiState.Success(retryable)
                    }
                }
            }
        }
        detailJob = job
        val unregister = authorization.cancelJobOnRevoke(job)
        job.invokeOnCompletion { unregister() }
    }

    private fun openVerifiedArtistVersion(
        selected: DiscogsNativeReleaseSearchRow,
        current: DiscogsNativePage,
        expectedMasterId: Long,
        parent: DiscogsNativeArtistSearchRow,
    ) {
        val authorization = lease(ProviderCapability.EDITORIAL_DISCOGRAPHY) ?: return
        detailJob?.cancel()
        versionHistory = (versionHistory + current).takeLast(8)
        _browseId.value = selected.browseId
        _route.value = DiscogsNativeRoute.RELEASE
        _detail.value = UiState.Success(discogsNativeLoadingPage(
            selected.browseId, selected.title, parent.name, BrowseType.ALBUM,
        ))
        val job = scope.launch(Dispatchers.Main.immediate) {
            val response = try {
                withContext(Dispatchers.IO) { editionClient.fetchRelease(selected.releaseId) }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { DiscogsLookupResult.Unavailable }
            if (!authorization.isCurrent() || artist != parent ||
                _route.value != DiscogsNativeRoute.RELEASE ||
                _browseId.value != selected.browseId) return@launch
            val record = (response as? DiscogsLookupResult.Found)?.record
            if (record == null || record.link.id != selected.releaseId ||
                record.link.kind != DiscogsKind.RELEASE ||
                record.masterId != expectedMasterId || record.unofficial ||
                parent.artistId !in record.artistIds
            ) {
                failDetail("Não foi possível verificar esta versão Discogs.")
                return@launch
            }
            _detail.value = UiState.Success(discogsReleasePage(parent, record, releases))
            val variants = withContext(Dispatchers.IO) { sampleVerifiedVersions(record) }
            if (!authorization.isCurrent() || artist != parent ||
                _route.value != DiscogsNativeRoute.RELEASE ||
                _browseId.value != selected.browseId) return@launch
            _detail.value = UiState.Success(discogsReleasePage(
                parent, record, releases,
                versionRecords = variants.records,
                versionsIncomplete = variants.incomplete,
            ))
        }
        detailJob = job
        val unregister = authorization.cancelJobOnRevoke(job)
        job.invokeOnCompletion { unregister() }
    }

    fun openRelease(browseId: String) {
        val parent = artist
        val visiblePage = (_detail.value as? UiState.Success)?.data
            ?.takeIf { it.page.browseId == _browseId.value } ?: return
        if (!discogsVisibleReleaseSelection(visiblePage, browseId)) return
        val current = visiblePage.takeIf { _route.value == DiscogsNativeRoute.RELEASE }
        val verifiedVersion = current?.let {
            discogsVerifiedVersionSelection(it, browseId)
        }
        if (verifiedVersion != null) {
            val versionParent = current ?: return
            val masterId = versionParent.versionMasterId ?: return
            if (parent != null) {
                openVerifiedArtistVersion(verifiedVersion, versionParent, masterId, parent)
            } else {
                openReleaseFromSearch(
                    verifiedVersion, retainDirectParent = true,
                    expectedMasterId = masterId,
                )
            }
            return
        }
        if (parent == null) {
            // A directly opened source edition can navigate ONLY its verified
            // "Mais do artista" entries; return to the parent album on Back.
            val live = current ?: return
            val related = live.page.sections
                .filter { it.title.startsWith("Mais de ") ||
                    it.title == "Mais do artista" }
                .flatMap { it.items }
                .singleOrNull { it.browseId == browseId } ?: return
            val exact = discogsNativeDetailRouteKey(
                DiscogsNativeRoute.RELEASE, browseId,
            )?.removePrefix("discogs:release:")?.toLongOrNull() ?: return
            val expectedArtistId = discogsNativeDetailRouteKey(
                DiscogsNativeRoute.ARTIST, live.albumArtistBrowseId,
            )?.substringAfterLast(':')?.toLongOrNull() ?: return
            openReleaseFromSearch(
                DiscogsNativeReleaseSearchRow(exact, related.title),
                retainDirectParent = true,
                expectedArtistId = expectedArtistId,
            )
            return
        }
        val release = releases.singleOrNull { it.browseId == browseId } ?: return
        val authorization = lease(ProviderCapability.EDITORIAL_DISCOGRAPHY) ?: return
        detailJob?.cancel()
        // This opens another work from the artist's discography, not a
        // pressing of the current work. Discard its separate version stack.
        versionHistory = emptyList()
        _browseId.value = release.browseId
        _route.value = DiscogsNativeRoute.RELEASE
        _detail.value = UiState.Success(discogsNativeLoadingPage(
            release.browseId, release.title, parent.name, BrowseType.ALBUM,
        ))
        val job = scope.launch(Dispatchers.Main.immediate) {
            val response = try {
                withContext(Dispatchers.IO) { editionClient.fetchRelease(release.releaseId) }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { DiscogsLookupResult.Unavailable }
            if (!authorization.isCurrent() || artist != parent ||
                !discogsNativeDetailRequestMatches(
                    _route.value, _browseId.value, release.browseId,
                )) return@launch
            val record = (response as? DiscogsLookupResult.Found)?.record
            if (record == null || record.unofficial ||
                record.link.kind != DiscogsKind.RELEASE ||
                record.link.id != release.releaseId ||
                parent.artistId !in record.artistIds
            ) {
                failDetail("Não foi possível carregar esta edição Discogs.")
                return@launch
            }
            _detail.value = UiState.Success(discogsReleasePage(parent, record, releases))
            val variants = withContext(Dispatchers.IO) { sampleVerifiedVersions(record) }
            if (!authorization.isCurrent() || artist != parent ||
                _route.value != DiscogsNativeRoute.RELEASE ||
                _browseId.value != release.browseId) return@launch
            _detail.value = UiState.Success(discogsReleasePage(
                parent, record, releases,
                versionRecords = variants.records,
                versionsIncomplete = variants.incomplete,
            ))
        }
        detailJob = job
        val unregister = authorization.cancelJobOnRevoke(job)
        job.invokeOnCompletion { unregister() }
    }

    fun back() {
        detailJob?.cancel()
        detailJob = null
        if (_route.value == DiscogsNativeRoute.RELEASE &&
            versionHistory.isNotEmpty()
        ) {
            val previous = versionHistory.last()
            versionHistory = versionHistory.dropLast(1)
            _browseId.value = previous.page.browseId
            _route.value = DiscogsNativeRoute.RELEASE
            _detail.value = UiState.Success(previous)
        } else if (_route.value == DiscogsNativeRoute.RELEASE && artist != null) {
            _browseId.value = artist?.browseId
            _route.value = DiscogsNativeRoute.ARTIST
            _detail.value = cachedArtistPage?.let { UiState.Success(it) }
                ?: UiState.Error("discogs_catalog_unavailable")
        } else if (_route.value == DiscogsNativeRoute.RELEASE &&
            directReleaseHistory.isNotEmpty()
        ) {
            val previous = directReleaseHistory.last()
            directReleaseHistory = directReleaseHistory.dropLast(1)
            _browseId.value = previous.page.browseId
            _route.value = DiscogsNativeRoute.RELEASE
            _detail.value = UiState.Success(previous)
        } else backAll()
    }

    fun backAll() = clearDetail(retainingHistory = false)

    private fun clearDetail(retainingHistory: Boolean) {
        detailJob?.cancel()
        detailJob = null
        _route.value = null
        _browseId.value = null
        _detail.value = null
        directReleaseHistory = emptyList()
        versionHistory = emptyList()
        artist = null
        releases = emptyList()
        artistPage = 0
        artistHasMore = false
        artistIncomplete = false
        cachedArtistPage = null
        if (discogsMayResetSnapshotExpiry(
                retainingHistory, _artists.value != null || _releasesSearch.value != null,
            )) {
            expirationJob?.cancel()
            expirationJob = null
            expirationEpoch++
        }
    }
}

/** A successful empty page is still a settled, retryable search snapshot. */
internal fun discogsSearchCanRetrySettledPage(settledPage: Int, state: UiState<*>?): Boolean =
    settledPage in 1..2 && state is UiState.Success

/** Retained search results or Back-stack metadata must never extend their TTL. */
internal fun discogsMayResetSnapshotExpiry(retainingHistory: Boolean, retainingSearch: Boolean): Boolean =
    !retainingHistory && !retainingSearch

/** Only a release actually visible in the current source page may be opened. */
internal fun discogsVisibleReleaseSelection(page: DiscogsNativePage, browseId: String): Boolean =
    discogsNativeDetailRouteKey(DiscogsNativeRoute.RELEASE, browseId) != null &&
        page.page.browseId != browseId &&
        page.page.sections.flatMap { it.items }.count { it.browseId == browseId } == 1

/** Search may show unofficial releases; verified related/version rails may not. */
internal fun discogsDirectReleaseMatches(
    record: DiscogsRecord,
    expectedReleaseId: Long,
    expectedMasterId: Long? = null,
    expectedArtistId: Long? = null,
): Boolean = record.link.kind == DiscogsKind.RELEASE &&
    record.link.id == expectedReleaseId &&
    (expectedMasterId == null || (!record.unofficial && record.masterId == expectedMasterId)) &&
    (expectedArtistId == null || (!record.unofficial && expectedArtistId in record.artistIds))

/** A response for a retired album is neither success nor failure of the current album. */
internal fun discogsNativeDetailRequestMatches(
    route: DiscogsNativeRoute?,
    browseId: String?,
    expectedBrowseId: String,
): Boolean = discogsNativeDetailRouteKey(route, browseId) == expectedBrowseId &&
    route == DiscogsNativeRoute.RELEASE

/** The first visible partial page and its tap use the same verified source rows. */
internal fun discogsVerifiedArtistPageReleases(
    artist: DiscogsNativeArtistSearchRow,
    releases: List<DiscogsNativeArtistRelease>,
): List<DiscogsNativeArtistRelease> = discogsMergeArtistPageReleases(releases.filter {
    it.artistId == artist.artistId && it.releaseId in 1..999_999_999_999L &&
        it.title.isNotBlank()
})

/** Exact Discogs format descriptors, never titles or MusicBrainz types. */
internal fun discogsArtistPage(
    artist: DiscogsNativeArtistSearchRow,
    releases: List<DiscogsNativeArtistRelease>,
    hasMore: Boolean,
    incomplete: Boolean,
): DiscogsNativePage {
    fun has(release: DiscogsNativeArtistRelease, label: String) =
        release.formats.any { it.equals(label, ignoreCase = true) }
    val verified = discogsVerifiedArtistPageReleases(artist, releases)
    val buckets = verified.groupBy { release ->
        val album = has(release, "Album")
        val epOrSingle = has(release, "EP") || has(release, "Single")
        val live = has(release, "Live")
        val compilation = has(release, "Compilation")
        when {
            // Contradictory source labels cannot be arbitrarily assigned to
            // one of the confident categories. "Outros" means unconfirmed.
            (album && epOrSingle) || (live && compilation) ->
                "Outros lançamentos"
            album && live -> "Álbuns ao vivo"
            album && compilation -> "Coletâneas"
            epOrSingle -> "Singles e EPs"
            album -> "Álbuns"
            else -> "Outros lançamentos"
        }
    }
    val order = listOf("Álbuns", "Singles e EPs", "Álbuns ao vivo",
        "Coletâneas", "Outros lançamentos")
    return DiscogsNativePage(
        page = DetailPage(
            browseId = artist.browseId,
            title = discogsArtistDisplayName(artist.name),
            subtitle = "Artista",
            thumbnailUrl = null,
            type = BrowseType.ARTIST,
            songs = UiState.Success(emptyList()),
            sections = order.mapNotNull { title ->
                buckets[title]?.takeIf { it.isNotEmpty() }?.let { group ->
                    HomeShelf(title = title, items = group.map { release ->
                        ShelfItem(
                            title = release.title,
                            subtitle = listOfNotNull(
                                release.year?.toString(),
                                release.formats.joinToString(" · ").takeIf { it.isNotBlank() },
                            ).joinToString(" · "),
                            thumbnailUrl = null,
                            videoId = null,
                            browseId = release.browseId,
                        )
                    })
                }
            },
        ),
        // Preserve source/position keys and the release title as context.
        // A track on an artist's Release is not necessarily solely performed
        // by that artist. Do not synthesize a recording ID or play action.
        tracks = verified.asSequence().flatMap { release ->
            release.tracklist.asSequence().take(4).mapIndexed { index, (position, title) ->
                NativeMetadataTrack(
                    key = "discogs:track:${release.releaseId}:$index",
                    title = title, credit = release.title,
                    trackNumber = position.toIntOrNull()?.takeIf { it > 0 },
                    discNumber = null,
                )
            }
        }.filter { it.title.isNotBlank() }.distinctBy { it.key }.take(16).toList(),
        hasMore = hasMore,
        incomplete = incomplete,
        attributionUrl = "https://www.discogs.com/artist/${artist.artistId}",
    )
}

/**
 * The artist's Discogs index has already proved both the Release ID and its
 * source-scoped Artist ID. "Mais de" is another set of releases from that
 * artist, not the Unclassified/Outros bucket; never join by title or MBID.
 */
internal fun discogsAlbumArtistRelatedShelf(
    record: DiscogsRecord,
    artistCredit: String,
    candidates: List<DiscogsNativeArtistRelease>,
): HomeShelf? {
    if (record.unofficial || record.link.kind != DiscogsKind.RELEASE) return null
    val artistId = record.artistIds.singleOrNull()
        ?.takeIf { it in 1..999_999_999_999L } ?: return null
    val artistName = record.artistNames.singleOrNull()?.trim()?.takeIf {
        it.isNotBlank() && it.equals(artistCredit.trim(), ignoreCase = true)
    } ?: return null
    val safe = candidates.asSequence()
        .filter { it.artistId == artistId &&
            it.releaseId in 1..999_999_999_999L &&
            it.releaseId != record.link.id &&
            (record.masterId == null || it.masterId == null ||
                it.masterId != record.masterId) &&
            it.title.isNotBlank()
        }
        .groupBy { it.releaseId }
        .values.mapNotNull { group ->
            group.firstOrNull()?.takeIf { first -> group.all { it == first } }
        }
        .sortedWith(compareByDescending<DiscogsNativeArtistRelease> { it.year ?: 0 }
            .thenBy { it.releaseId })
        .take(12)
        .map { release ->
            ShelfItem(
                title = release.title,
                subtitle = listOfNotNull(
                    release.year?.toString(),
                    release.formats.joinToString(" · ").takeIf(String::isNotBlank),
                ).joinToString(" · "),
                thumbnailUrl = null, videoId = null, browseId = release.browseId,
            )
        }
    if (safe.isEmpty()) return null
    val heading = discogsArtistDisplayName(artistName).takeIf { it.isNotBlank() && it.length <= 80 &&
        !it.equals("Various Artists", ignoreCase = true)
    }?.let { "Mais de $it" } ?: "Mais do artista"
    return HomeShelf(heading, safe)
}

/** Values are copied only from the exact hydrated Discogs Release, not
 * inferred from an artist name, a Master or a search snippet. No market
 * pricing, imagery or invented track playback enters these native facts. */
internal fun discogsReleaseMetadataFacts(record: DiscogsRecord): List<Pair<String, String>> {
    if (record.link.kind != DiscogsKind.RELEASE) return emptyList()
    val facts = mutableListOf<Pair<String, String>>()
    record.year?.takeIf { it in 1800..2200 }?.let {
        facts += "Ano" to it.toString()
    }
    record.country?.trim()?.takeIf { it.isNotBlank() }?.let {
        facts += "País" to it.take(80)
    }
    val formats = record.formats.map { it.trim() }
        .filter { it.isNotBlank() }.distinct().take(8)
    if (formats.isNotEmpty()) facts += "Formatos" to formats.joinToString(" · ").take(240)
    val labels = record.labels.map { it.first.trim() }
        .filter { it.isNotBlank() }.distinct().take(4)
    if (labels.isNotEmpty()) facts += "Gravadoras" to labels.joinToString(" · ").take(240)
    val catalog = record.labels.map { it.second.trim() }
        .filter { it.isNotBlank() && it != "none" }.distinct().take(4)
    if (catalog.isNotEmpty()) facts += "Nº de catálogo" to
        catalog.joinToString(" · ").take(160)
    return facts
}

/**
 * Exact Master membership is proved by the hydrated Release, not by the
 * (potentially extensive) search/versions index. This is a bounded preview,
 * never an exhaustive edition-matching or ranking claim.
 */
internal data class DiscogsVerifiedVersionSample(
    val records: List<DiscogsRecord> = emptyList(),
    val incomplete: Boolean = false,
)

/**
 * A Master version index supplies candidate IDs ONLY. For a native
 * versions carousel we independently hydrate up to three editions and
 * verify their Master membership, unofficial flag and exact Release IDs.
 * The exhaustive edition cross-source matcher is intentionally separate.
 */
internal suspend fun sampleDiscogsVerifiedVersions(
    source: DiscogsRecord,
    readIndex: suspend (Long) -> DiscogsMasterVersionPreviewResult,
    readRelease: suspend (Long) -> DiscogsLookupResult,
): DiscogsVerifiedVersionSample {
    val masterId = source.masterId ?: return DiscogsVerifiedVersionSample()
    if (source.unofficial || source.link.kind != DiscogsKind.RELEASE)
        return DiscogsVerifiedVersionSample()
    val index = try { readIndex(masterId) }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { DiscogsMasterVersionPreviewResult.Unavailable }
    // A Release with an explicit Master link may have other editions.
    // Failure to read its version index is uncertainty, not proof that
    // no other editions exist. Do not invent a Versões shelf.
    val page = (index as? DiscogsMasterVersionPreviewResult.Page)?.result
        ?: return DiscogsVerifiedVersionSample(incomplete = true)
    val candidates = page.releaseIds.filter { it != source.link.id }
    val verified = mutableListOf<DiscogsRecord>()
    var incomplete = page.hasMore || candidates.size > 3
    for (id in candidates.take(3)) {
        val response = try { readRelease(id) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { DiscogsLookupResult.Unavailable }
        val record = (response as? DiscogsLookupResult.Found)?.record
        if (record == null || record.link.kind != DiscogsKind.RELEASE ||
            record.link.id != id || record.masterId != masterId ||
            record.unofficial
        ) {
            incomplete = true
            if (response is DiscogsLookupResult.Throttled ||
                response is DiscogsLookupResult.Disabled ||
                response is DiscogsLookupResult.Unauthorized
            ) break
            continue
        }
        verified += record
    }
    return DiscogsVerifiedVersionSample(verified, incomplete)
}

internal fun discogsMasterVersionsShelf(
    source: DiscogsRecord,
    editionCandidates: List<DiscogsRecord>,
): HomeShelf? {
    val masterId = source.masterId?.takeIf { it in 1..999_999_999_999L }
        ?: return null
    if (source.link.kind != DiscogsKind.RELEASE || source.unofficial) return null
    val verified = editionCandidates
        .filter { candidate ->
            candidate.link.kind == DiscogsKind.RELEASE &&
                candidate.link.id != source.link.id &&
                candidate.link.id in 1..999_999_999_999L &&
                candidate.masterId == masterId &&
                !candidate.unofficial && candidate.title.isNotBlank()
        }
        .groupBy { it.link.id }.values
        .mapNotNull { snapshots ->
            snapshots.firstOrNull()?.takeIf { first ->
                snapshots.all { it == first }
            }
        }.take(3)
    val items = verified.mapNotNull { record ->
        val subtitle = listOfNotNull(
            record.year?.toString(),
            record.country?.trim()?.takeIf(String::isNotBlank),
            record.formats.distinct().take(3).joinToString(" · ")
                .takeIf(String::isNotBlank),
        ).joinToString(" · ").take(240)
        // Two source pressings can have the same title. With no distinguishing
        // date/country/format, a second identical-looking card is just noise.
        if (subtitle.isBlank()) null else ShelfItem(
            title = record.title,
            subtitle = subtitle,
            thumbnailUrl = null, videoId = null,
            browseId = "discogs:release:${record.link.id}",
        )
    }
    return items.takeIf { it.isNotEmpty() }?.let { HomeShelf("Versões", it) }
}

/** A Discogs release's tracklist is non-playable source metadata only. */
internal fun discogsReleasePage(
    artist: DiscogsNativeArtistSearchRow,
    record: DiscogsRecord,
    relatedReleases: List<DiscogsNativeArtistRelease> = emptyList(),
    versionRecords: List<DiscogsRecord> = emptyList(),
    versionsIncomplete: Boolean = false,
): DiscogsNativePage = discogsReleasePage(
    artist.name, record, relatedReleases, versionRecords, versionsIncomplete,
)

internal fun discogsReleasePage(
    artistCredit: String,
    record: DiscogsRecord,
    relatedReleases: List<DiscogsNativeArtistRelease> = emptyList(),
    versionRecords: List<DiscogsRecord> = emptyList(),
    versionsIncomplete: Boolean = false,
): DiscogsNativePage = DiscogsNativePage(
    page = DetailPage(
        browseId = "discogs:release:${record.link.id}",
        title = record.title,
        subtitle = listOfNotNull(
            discogsArtistDisplayName(artistCredit).takeIf(String::isNotBlank),
            record.year?.toString(),
            "Edição não oficial".takeIf { record.unofficial },
        ).joinToString(" · "),
        thumbnailUrl = null,
        type = BrowseType.ALBUM,
        songs = UiState.Success(emptyList()),
        sections = listOfNotNull(
            discogsAlbumArtistRelatedShelf(record, artistCredit, relatedReleases),
            discogsMasterVersionsShelf(record, versionRecords),
        ),
    ),
    editionFacts = discogsReleaseMetadataFacts(record),
    tracks = record.displayTracks.mapIndexed { index, track ->
        val position = track.position
        val discAndTrack = position?.let {
            Regex("(?i)^(?:CD)?([0-9]+)-([0-9]+)$").matchEntire(it)
        }
        NativeMetadataTrack(
            key = "discogs:track:${record.link.id}:$index",
            title = track.title,
            credit = (track.artistCredit ?: if (!track.creditSpecified &&
                record.artistNames.size == 1) artistCredit.takeIf(String::isNotBlank) else null)
                ?.let(::discogsArtistDisplayName),
            discNumber = discAndTrack?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 },
            trackNumber = (discAndTrack?.groupValues?.get(2) ?: position)
                ?.toIntOrNull()?.takeIf { it > 0 },
            sourcePosition = position,
            durationMs = track.durationMs,
            workTitle = track.workTitle,
        )
    },
    attributionUrl = record.attributionUrl,
    albumArtistBrowseId = record.artistIds.singleOrNull()
        ?.takeIf { it in 1..999_999_999_999L &&
            record.artistNames.singleOrNull()?.equals(
                artistCredit.trim(), ignoreCase = true,
            ) == true
        }?.let { "discogs:artist:$it" },
    albumArtistDisplayName = record.artistNames.singleOrNull()?.takeIf { name ->
        record.artistIds.singleOrNull()?.let { it in 1..999_999_999_999L } == true &&
            name.equals(artistCredit.trim(), ignoreCase = true)
    }?.let(::discogsArtistDisplayName),
    versionMasterId = record.masterId,
    artworkEvidence = record.takeIf {
        com.music.aria.data.catalog.metadata.discogsDigitalArtworkUpc(it) != null
    },
    // Even with zero verified cards, an interrupted Master lookup means
    // unknown coverage. The native source footer communicates this without
    // presenting a fabricated Versions carousel.
    incomplete = versionsIncomplete || record.nativeTracklistIncomplete,
)
