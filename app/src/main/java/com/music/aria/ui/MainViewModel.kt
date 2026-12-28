package com.music.aria.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.music.aria.R
import com.music.aria.auth.SignedIn
import com.music.aria.data.AppUpdateChecker
import com.music.aria.data.canvas.AppleArtistArtRepository
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.CatalogSearchItem
import com.music.aria.data.providers.CatalogSearchKind
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCallResult
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.orderedCatalogProviders
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.configuredCanonicalPersonalProviderKeys
import com.music.aria.data.catalog.isCanonicalPersonalProviderCurrentlyAuthorized
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.catalog.allowedCanonicalLyricsSources
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogGraph
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogPage
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit
import com.music.aria.data.catalog.metadata.MusicBrainzArtistDiscographyPager
import com.music.aria.data.catalog.metadata.retryTransientArtistDiscography
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogGraphResult
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseHit
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistDetail
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistClient
import com.music.aria.data.catalog.metadata.ListenBrainzRecommendationClient
import com.music.aria.data.catalog.metadata.ListenBrainzRecommendationFetchResult
import com.music.aria.data.catalog.metadata.ListenBrainzPopularityClient
import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.data.catalog.metadata.ListenBrainzPopularityFetchResult
import com.music.aria.data.catalog.metadata.ListenBrainzArtistTopFetchResult
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideFetchResult
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRange
import com.music.aria.data.catalog.metadata.listenBrainzSitewideSnapshotIsCurrent
import com.music.aria.data.catalog.metadata.MusicBrainzMetadataEnrichmentProvider
import com.music.aria.data.catalog.metadata.MetadataLookupResult
import com.music.aria.data.catalog.metadata.RecordingMetadataEnrichment
import com.music.aria.data.catalog.metadata.discoveryDescriptor
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogIndex
import com.music.aria.data.catalog.metadata.MusicBrainzCachedSearchRepository
import com.music.aria.data.catalog.metadata.MusicBrainzCachedSearchLimits
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearch
import com.music.aria.data.catalog.metadata.MUSICBRAINZ_PUBLIC_WORK_LANDING_LIMIT
import com.music.aria.data.catalog.metadata.MUSICBRAINZ_ARTIST_SAMPLE_LIMIT
import com.music.aria.data.catalog.metadata.publicMusicBrainzArtistRows
import com.music.aria.data.catalog.metadata.publicMusicBrainzWorkMatches
import com.music.aria.data.catalog.metadata.isCuratedMusicBrainzRecording
import com.music.aria.data.catalog.metadata.isCuratedMusicBrainzRelease
import com.music.aria.data.catalog.metadata.isCuratedMusicBrainzReleaseGroup
import com.music.aria.data.catalog.metadata.canonicalStreamingTitleIsSafe
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchResult
import com.music.aria.data.catalog.metadata.AppleArtistDiscographyPager
import com.music.aria.data.catalog.metadata.ApplePublicSearchPager
import com.music.aria.data.catalog.metadata.ApplePublicSearchPageLoad
import com.music.aria.data.catalog.metadata.ApplePublicSearchSnapshot
import com.music.aria.data.catalog.metadata.ItunesCatalogEntity
import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.data.catalog.metadata.ItunesPublicSearchSource
import com.music.aria.data.catalog.metadata.ItunesEditorialCatalog
import com.music.aria.data.catalog.metadata.MusicBrainzDiscogsAppleTitleHintSource
import com.music.aria.data.catalog.metadata.AppleArtistPageLoad
import com.music.aria.data.catalog.metadata.ItunesArtistAlbumDiscoverySource
import com.music.aria.data.catalog.metadata.AppleEditorialCatalogRepository
import com.music.aria.data.catalog.metadata.AppleEditorialArtistLoad
import com.music.aria.data.catalog.metadata.AppleEditorialTrackLoad
import com.music.aria.data.catalog.metadata.AppleEditorialLoad
import com.music.aria.data.catalog.metadata.AppleEditorialReadState
import com.music.aria.data.catalog.metadata.ItunesCatalogFailure
import com.music.aria.ui.screens.AppleEditorialAlbumDetailPage
import com.music.aria.ui.screens.AppleEditorialArtistDetailPage
import com.music.aria.ui.screens.appleArtistPagingFailureState
import com.music.aria.ui.screens.appleArtistDetailWithoutExternalPortrait
import com.music.aria.ui.screens.AppleEditorialTrackSearchRow
import com.music.aria.ui.screens.AppleEditorialSearchKind
import com.music.aria.ui.screens.AppleEditorialSearchRow
import com.music.aria.ui.screens.AppleSearchSection
import com.music.aria.ui.screens.AppleSearchPageStatus
import com.music.aria.ui.screens.CanonicalCatalogDetailPage
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalServerSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import com.music.aria.data.LocalMediaRepository
import com.music.aria.data.LikeState
import com.music.aria.data.model.SPOTIFY_MISSING_PREFIX
import com.music.aria.data.model.SPOTIFY_PENDING_PREFIX
import com.music.aria.data.spotify.SPOTIFY_PAGE_PREFIX
import com.music.aria.data.spotify.selectSpotifyCanonicalAsset
import com.music.aria.data.spotify.spotifyCanonicalAssetAsSong
import com.music.aria.data.spotify.SpotifyLibrary
import com.music.aria.data.spotify.SpotifyTrack
import com.music.aria.data.lyrics.EmbeddedLyrics
import com.music.aria.data.lyrics.LyricLine
import com.music.aria.data.lyrics.LyricsRepository
import com.music.aria.data.lyrics.LyricsSource
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.model.Account
import com.music.aria.data.model.BrowseType
import com.music.aria.data.model.DetailPage
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.withoutRepeatsOf
import com.music.aria.data.model.LibraryPage
import com.music.aria.data.model.LibraryState
import com.music.aria.data.model.LikeStatus
import com.music.aria.data.model.MoodGenre
import com.music.aria.data.model.MoodGenreSection
import com.music.aria.data.model.PlaylistPrivacy
import com.music.aria.data.model.SearchFilter
import com.music.aria.data.model.SearchResult
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.Song
import com.music.aria.data.model.SongMenu
import com.music.aria.data.model.SubscriptionState
import com.music.aria.data.model.UiState
import com.music.aria.data.model.UserPlaylist
import com.music.aria.data.model.SearchHistoryEntity
import com.music.aria.data.model.EntityType
import com.music.aria.data.settings.SearchHistory
import com.music.aria.download.Downloads
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import com.music.aria.data.sources.AddonSource
import com.music.aria.data.sources.SourceConfig
import com.music.aria.data.sources.SourceKind
import com.music.aria.data.sources.SourceRegistry
import com.music.aria.data.sources.SourceResolver
import com.music.aria.playback.AudioCache
import com.music.aria.playback.BoundedContextRequests
import com.music.aria.playback.contextEntryKey
import com.music.aria.ui.screens.CACHE_FOLDER_BROWSE_ID
import com.music.aria.data.LocalGroup
import com.music.aria.data.LocalGroups
import com.music.aria.data.matchesSearch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** What the Search tab searches: YouTube Music, or the Local Music folder on this device. */
enum class SearchSource { YOUTUBE, LIBRARY, ADDONS, CANONICAL }

/** User-facing boundaries. Providers do not own separate search interfaces. */
internal enum class SearchOrigin { GENERAL, SERVER, LOCAL }

internal fun searchOriginOf(source: SearchSource): SearchOrigin = when (source) {
    SearchSource.YOUTUBE, SearchSource.CANONICAL -> SearchOrigin.GENERAL
    SearchSource.ADDONS -> SearchOrigin.SERVER
    SearchSource.LIBRARY -> SearchOrigin.LOCAL
}

internal fun searchSourceForOrigin(
    origin: SearchOrigin,
    canonicalMode: Boolean,
    configs: List<SourceConfig>,
): SearchSource = when (origin) {
    SearchOrigin.GENERAL -> SearchSource.CANONICAL
    SearchOrigin.SERVER -> SearchSource.ADDONS
    SearchOrigin.LOCAL -> SearchSource.LIBRARY
}

/**
 * Playback source opt-out is authoritative for search too. A disabled YT
 * provider must not be contacted by a legacy search tab selection, even if
 * the pre-migration preference or source config still enables YouTube.
 */
internal fun effectiveSearchSource(
    requested: SearchSource,
    @Suppress("UNUSED_PARAMETER") configs: List<SourceConfig>,
): SearchSource = if (requested == SearchSource.YOUTUBE) SearchSource.CANONICAL else requested

/** #208: discovery is canonical on new and upgraded installs, regardless of legacy opt-in. */
internal fun shouldUseCanonicalDiscovery(
    @Suppress("UNUSED_PARAMETER") explicitlyEnabled: Boolean,
    @Suppress("UNUSED_PARAMETER") configs: List<SourceConfig>,
): Boolean = true

internal fun isYouTubeSourceEnabled(
    @Suppress("UNUSED_PARAMETER") configs: List<SourceConfig>,
): Boolean = false

internal fun shouldPrefetchLegacyYouTubeAccountData(
    @Suppress("UNUSED_PARAMETER") signedIn: Boolean,
    @Suppress("UNUSED_PARAMETER") canonicalDiscoveryEnabled: Boolean,
    @Suppress("UNUSED_PARAMETER") configs: List<SourceConfig>,
): Boolean = false

internal fun defaultDiscoverySearchSource(
    @Suppress("UNUSED_PARAMETER") explicitlyEnabled: Boolean,
    @Suppress("UNUSED_PARAMETER") configs: List<SourceConfig>,
): SearchSource = SearchSource.CANONICAL

internal enum class LegacyDiscoveryRequest {
    HOME,
    HOME_SUPPLEMENT,
    RECENTLY_PLAYED,
    MOODS_AND_GENRES,
    MOOD_GENRE_ARTWORK,
    MOOD_GENRE_SHELVES,
}

internal fun shouldRunLegacyYoutubeVersionLookup(
    @Suppress("UNUSED_PARAMETER") canonicalMode: Boolean,
    @Suppress("UNUSED_PARAMETER") configs: List<SourceConfig>,
): Boolean = false

/**
 * Compatibility only for an explicitly opened YouTube link. Unlike
 * background discovery it is not an implicit YouTube lookup, and cannot
 * turn a provider browse/video ID into canonical musical identity.
 * Remove after the link-migration contract is implemented.
 */
internal fun shouldHandleExplicitLegacyYoutubeLink(configs: List<SourceConfig>): Boolean =
    isYouTubeSourceEnabled(configs)

/**
 * The retired YouTube backend has been deleted. A stale discovery-mode flag
 * must never turn a previously supplied closure into a network request.
 */
internal class LegacyDiscoveryRequestGate(
    @Suppress("UNUSED_PARAMETER") useCanonicalDiscovery: Boolean,
) {
    suspend fun <T> run(
        @Suppress("UNUSED_PARAMETER") request: LegacyDiscoveryRequest,
        @Suppress("UNUSED_PARAMETER") legacyRequest: suspend () -> T,
    ): T? = null
}

/** Historical Spotify→YouTube matching is unavailable on Android. */
internal suspend fun <T> runLegacySpotifyMatchIfAllowed(
    @Suppress("UNUSED_PARAMETER") allowed: () -> Boolean,
    @Suppress("UNUSED_PARAMETER") resolve: suspend () -> T?,
): T? = null

/** An old enabled flag cannot initiate a removed YouTube browse endpoint. */
internal suspend fun <T> runLegacyYoutubeBrowseIfEnabled(
    @Suppress("UNUSED_PARAMETER") enabled: () -> Boolean,
    @Suppress("UNUSED_PARAMETER") request: suspend () -> T,
): T? = null

/** A monotonically increasing token makes uncancellable old responses harmless. */
internal class DiscoveryRequestEpoch {
    private val current = AtomicLong(0L)

    fun next(): Long = current.incrementAndGet()

    fun current(): Long = current.get()

    fun invalidateAndNext(): Long = current.incrementAndGet()

    fun isCurrent(generation: Long): Boolean = generation == current.get()
}

class MainViewModel(app: Application) : AndroidViewModel(app) {


    // Process-wide, so the playback service offers Like on the same tracks.
    private val _signedIn = SignedIn.state(app)
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    private val _home = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val home: StateFlow<UiState<List<HomeShelf>>> = _home.asStateFlow()

    /**
     * Token for the next page of Home shelves; null once there's nothing
     * more. Declared here rather than by [loadMoreHome] because [init] calls
     * [loadHome] synchronously up to its first suspension point — a property
     * declared after [init] would still be null when that runs.
     */
    private var homeContinuation: String? = null

    /** Titles already on screen, so a later page can't repeat a shelf. */
    private val homeSeenTitles = mutableSetOf<String>()

    private val _homeLoadingMore = MutableStateFlow(false)

    /**
     * Requests still filling out the first Play page. The core feed and each
     * supplement browse run in parallel and publish as they land, so the list
     * goes Success while several shelves are still on the wire — counted here
     * so the feed can say more is coming instead of just ending mid-load.
     */
    private val _homePendingShelves = MutableStateFlow(0)

    /** True whenever shelves are still due at the end of the feed, from either source. */
    val homeLoadingMore: StateFlow<Boolean> =
        combine(_homeLoadingMore, _homePendingShelves) { paging, pending -> paging || pending > 0 }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _homeRecentlyPlayedLoading = MutableStateFlow(false)
    val homeRecentlyPlayedLoading: StateFlow<Boolean> = _homeRecentlyPlayedLoading.asStateFlow()
    private val homeLoadGeneration = DiscoveryRequestEpoch()
    private var homeLoadJob: Job? = null
    private var homePagingJob: Job? = null
    private var homeRefreshJob: Job? = null

    private val _explore = MutableStateFlow<UiState<List<MoodGenreSection>>>(UiState.Loading)
    val explore: StateFlow<UiState<List<MoodGenreSection>>> = _explore.asStateFlow()
    private val exploreLoadGeneration = DiscoveryRequestEpoch()
    private var exploreLoadJob: Job? = null
    private var exploreRefreshJob: Job? = null
    private var moodGenreRequestJob: Job? = null
    private var moodGenreArtworkJob: Job? = null
    private val _usesCanonicalDiscovery = MutableStateFlow(isCanonicalDiscoverySelected())
    val usesCanonicalDiscovery: StateFlow<Boolean> = _usesCanonicalDiscovery.asStateFlow()
    private val _canonicalDiscoveryCatalog = MutableStateFlow<UiState<List<CanonicalCatalogSearchRow>>>(
        UiState.Loading,
    )
    val canonicalDiscoveryCatalog: StateFlow<UiState<List<CanonicalCatalogSearchRow>>> =
        _canonicalDiscoveryCatalog.asStateFlow()
    /** Only verified local file URIs; never any legacy YouTube video handles. */
    private val _canonicalHomeLocalPicks = MutableStateFlow<List<Song>>(emptyList())
    val canonicalHomeLocalPicks: StateFlow<List<Song>> = _canonicalHomeLocalPicks.asStateFlow()
    /** Read-only, synced OpenSubsonic/Jellyfin media assets for the native Home shelf. */
    private val _canonicalHomeRemotePicks =
        MutableStateFlow<List<CanonicalServerSearchRow>>(emptyList())
    val canonicalHomeRemotePicks: StateFlow<List<CanonicalServerSearchRow>> =
        _canonicalHomeRemotePicks.asStateFlow()

    /** Ranked by actual recent local listening starts, not public MusicBrainz popularity. */
    /** On-demand Apple most-played chart reads, with capability-scoped admission. */
    private val countryChartsController = CanonicalCountryChartController(viewModelScope)
    internal val appleCountryCharts = countryChartsController.snapshots
    internal fun loadAppleCountryChart(code: String, force: Boolean = false,
        provider: ProviderKey? = BuiltInProviderKeys.ITUNES) {
        if (provider == BuiltInProviderKeys.APPLE_MUSIC_WEB) amsCountryCharts.load(code,false,force)
        else if (provider == BuiltInProviderKeys.ITUNES) countryChartsController.load(code,force)
    }

    private val albumChartsController = CanonicalCountryAlbumChartController(viewModelScope)
    internal val appleCountryAlbumCharts = albumChartsController.snapshots
    internal fun loadAppleCountryAlbumChart(code: String, force: Boolean = false,
        provider: ProviderKey? = BuiltInProviderKeys.ITUNES) {
        if (provider == BuiltInProviderKeys.APPLE_MUSIC_WEB) amsCountryCharts.load(code,true,force)
        else if (provider == BuiltInProviderKeys.ITUNES) albumChartsController.load(code,force)
    }
    internal val amsCountryCharts by lazy {
        AmsCountryChartController(viewModelScope,{ ProviderRuntime.gateOrNull() },appleMusicWebNativeCatalog::countryChart)
    }

    internal val amsDailyCharts by lazy {
        AmsDailyChartDirectoryController(viewModelScope,{ ProviderRuntime.gateOrNull() },
            appleMusicWebNativeCatalog::dailyChartTiles)
    }

    private val _canonicalTrendingRecordingMbids = MutableStateFlow<List<String>>(emptyList())
    val canonicalTrendingRecordingMbids: StateFlow<List<String>> =
        _canonicalTrendingRecordingMbids.asStateFlow()

    /** Local top plays from real Listening events joined to MediaStore URIs. */
    private val _canonicalTrendingLocalSongs = MutableStateFlow<List<Song>>(emptyList())
    val canonicalTrendingLocalSongs: StateFlow<List<Song>> =
        _canonicalTrendingLocalSongs.asStateFlow()
    /** Public cumulative community counts, never local/personal play history. */
    private val _canonicalExplorePublicPopularity =
        MutableStateFlow<List<ListenBrainzPopularityEvidence>>(emptyList())
    internal val canonicalExplorePublicPopularity: StateFlow<List<ListenBrainzPopularityEvidence>> =
        _canonicalExplorePublicPopularity.asStateFlow()
    private val listenBrainzPopularityClient = ListenBrainzPopularityClient()
    private val _canonicalExplorePersonalRecommendations =
        MutableStateFlow(CanonicalPersonalRecommendationState())
    internal val canonicalExplorePersonalRecommendations: StateFlow<CanonicalPersonalRecommendationState> =
        _canonicalExplorePersonalRecommendations.asStateFlow()
    private val personalRecommendationClient = ListenBrainzRecommendationClient()
    private val personalRecommendationEpoch = DiscoveryRequestEpoch()
    private var personalRecommendationJob: Job? = null
    private var personalRecommendationAccountDigest: String? = null
    @Volatile private var personalRecommendationRetryAtMs = 0L
    private val _canonicalExploreSitewide =
        MutableStateFlow(CanonicalSitewideDiscoveryState())
    internal val canonicalExploreSitewide: StateFlow<CanonicalSitewideDiscoveryState> =
        _canonicalExploreSitewide.asStateFlow()
    private val sitewideEpoch = DiscoveryRequestEpoch()
    private var sitewideJob: Job? = null
    private var sitewideChartLease: ProviderReadLease? = null
    private var sitewideIdentityLease: ProviderReadLease? = null
    @Volatile private var sitewideRetryAfterMs: Long = 0L
    private val explorePublicPopularityEpoch = DiscoveryRequestEpoch()
    private var explorePublicPopularityJob: Job? = null
    @Volatile private var explorePublicPopularityFreshBatch: Pair<List<String>, Long>? = null
    @Volatile private var explorePublicPopularityLoadingBatch: List<String>? = null
    private val _canonicalArtistPublicTop = MutableStateFlow(CanonicalArtistPublicTopState())
    internal val canonicalArtistPublicTop: StateFlow<CanonicalArtistPublicTopState> =
        _canonicalArtistPublicTop.asStateFlow()
    private val artistPublicTopEpoch = DiscoveryRequestEpoch()
    private var artistPublicTopJob: Job? = null
    private val artistTopMetadataProvider by lazy { MusicBrainzMetadataEnrichmentProvider() }
    private val artistTopMetadataMemo = CanonicalRecordingMetadataMemo(fetch = { mbid, official ->
        val result = withTimeoutOrNull(16_000L) {
            if (official) artistTopMetadataProvider.lookupOfficialAudioRecording(mbid)
            else artistTopMetadataProvider.lookupRecording(mbid)
        }
        (result as? MetadataLookupResult.Success)?.value
    })


    // Public metadata discovery must work on a fresh installation with an
    // empty Room catalog. This feed never manufactures a playable MediaAsset.
    private val _canonicalWorldwideReleases =
        MutableStateFlow<List<CanonicalCatalogSearchRow>>(emptyList())
    val canonicalWorldwideReleases: StateFlow<List<CanonicalCatalogSearchRow>> =
        _canonicalWorldwideReleases.asStateFlow()
    private val _canonicalHomePaging = MutableStateFlow(CanonicalHomePageSnapshot())
    internal val canonicalHomePaging: StateFlow<CanonicalHomePageSnapshot> =
        _canonicalHomePaging.asStateFlow()
    private var canonicalHomePagingJob: Job? = null
    private val canonicalHomePagingEpoch = DiscoveryRequestEpoch()
    /**
     * Home storefront proof: MB worldwide ReleaseGroups provide candidate
     * text only, never a visible release or an Apple↔MB identity edge.
     */
    private val _appleHomeReleases =
        MutableStateFlow<UiState<List<
            com.music.aria.data.catalog.metadata.ItunesEditorialRelease
        >>>(UiState.Loading)
    internal val appleHomeReleases: StateFlow<UiState<List<
        com.music.aria.data.catalog.metadata.ItunesEditorialRelease
    >>> = _appleHomeReleases.asStateFlow()
    private val _appleHomeProbeReport = MutableStateFlow<
        com.music.aria.data.catalog.metadata.AppleEditorialProbeReport?
    >(null)
    internal val appleHomeProbeReport = _appleHomeProbeReport.asStateFlow()
    private val appleHomeEpoch = DiscoveryRequestEpoch()
    private val _appleHomeVerifiedPool = MutableStateFlow<List<com.music.aria.data.catalog.metadata.ItunesEditorialRelease>>(emptyList())
    internal val appleHomeVerifiedPool = _appleHomeVerifiedPool.asStateFlow()
    private val _appleHomeRevealedCount = MutableStateFlow(0)
    internal val appleHomeRevealedCount = _appleHomeRevealedCount.asStateFlow()
    private var appleHomeJob: Job? = null
    private var appleHomeFingerprint: String? = null
    private var appleHomeRetryAtMs: Long = 0L
    private var appleHomeSnapshotAtMs: Long = 0L
    private var appleHomeVisibleAtMs: Long = 0L
    private var appleHomeSnapshotLease: ProviderReadLease? = null
    private var appleHomeRequestLease: ProviderReadLease? = null

    private val _canonicalWorldwideLoading = MutableStateFlow(false)
    val canonicalWorldwideLoading: StateFlow<Boolean> =
        _canonicalWorldwideLoading.asStateFlow()
    private var worldwideReleaseJob: Job? = null
    private val worldwideReleaseEpoch = DiscoveryRequestEpoch()
    private var worldwideReleaseFetchedAtMs: Long = 0L
    private var worldwideReleaseVisibleAtMs: Long = 0L
    private var worldwideReleaseRetryAtMs: Long = 0L
    private var worldwideReleaseRequestLease: ProviderReadLease? = null
    private var worldwideReleaseSnapshotLease: ProviderReadLease? = null

    private val _appleGenreReleases = MutableStateFlow<Map<String, UiState<List<
        com.music.aria.data.catalog.metadata.ItunesEditorialRelease
    >>>>(emptyMap())
    internal val appleGenreReleases: StateFlow<Map<String, UiState<List<
        com.music.aria.data.catalog.metadata.ItunesEditorialRelease
    >>>> = _appleGenreReleases.asStateFlow()
    private val appleGenreEpoch = DiscoveryRequestEpoch()
    /** iTunes Search has no upstream offset. Show additional verified products
     * from the retained 200-response pool in native 24-card increments. */
    private val _appleGenreVisibleCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    internal val appleGenreVisibleCounts = _appleGenreVisibleCounts.asStateFlow()
    private var appleGenreJob: Job? = null
    private var appleGenreActiveTag: String? = null
    private var appleGenreFingerprint: String? = null
    private var appleGenreRetryAtMs = 0L
    private var appleGenreSnapshotAtMs = 0L
    private var appleGenreSnapshotTag: String? = null
    private var appleGenreSnapshotLease: ProviderReadLease? = null
    private var appleGenreRequestLease: ProviderReadLease? = null
    private val _appleGenreProbeReports = MutableStateFlow<Map<String,
        com.music.aria.data.catalog.metadata.AppleEditorialProbeReport>>(emptyMap())
    internal val appleGenreProbeReports = _appleGenreProbeReports.asStateFlow()

    private val _canonicalGenreResults =
        MutableStateFlow<UiState<List<CanonicalCatalogSearchRow>>>(UiState.Loading)
    val canonicalGenreResults: StateFlow<UiState<List<CanonicalCatalogSearchRow>>> =
        _canonicalGenreResults.asStateFlow()
    private val _canonicalGenreArtists =
        MutableStateFlow<CanonicalGenreArtistSnapshot?>(null)
    internal val canonicalGenreArtists = _canonicalGenreArtists.asStateFlow()
    private val _canonicalGenrePopular =
        MutableStateFlow<CanonicalGenrePopularSnapshot?>(null)
    internal val canonicalGenrePopular = _canonicalGenrePopular.asStateFlow()
    internal /**
 * Editorial MusicBrainz search seeded into the existing Last.fm community-proof path.
 * This is not the compact signed MusicBrainz tag-index session; keep source ranking and
 * permission semantics separate from MusicBrainzIndexGenreDiscoverySession.
 */
data class MusicBrainzGenreDiscoverySession(
        val snapshot: LastFmGenreDiscoverySnapshot<CanonicalCatalogSearchRow>,
        val lease: ProviderReadLease,
        val generation: Long,
        val editorialObservedAt: Long,
    )
    private val _musicBrainzGenreDiscovery = MutableStateFlow<MusicBrainzGenreDiscoverySession?>(null)
    internal val musicBrainzGenreDiscovery = _musicBrainzGenreDiscovery.asStateFlow()

    internal fun currentMusicBrainzGenreDiscovery(tag: String): List<CanonicalCatalogSearchRow> {
        val state = _musicBrainzGenreDiscovery.value ?: return emptyList()
        val label = musicBrainzGenreQuery(tag) ?: return emptyList()
        fun currentSession() = _musicBrainzGenreDiscovery.value === state &&
            canonicalGenreResultTag == tag && canonicalGenreEpoch.isCurrent(state.generation) &&
            musicBrainzGenreQuery(tag) == label && state.lease.isCurrent() &&
            musicBrainzGenreProofFresh(state.editorialObservedAt, android.os.SystemClock.elapsedRealtime())
        if (!currentSession()) return emptyList()
        val selected = selectMusicBrainzGenreDiscovery(tag, label, state.snapshot, state.snapshot.requested, true)
        return selected.takeIf { currentSession() && state.snapshot.isCurrent() }.orEmpty()
    }
    private val musicBrainzIndexSession = MusicBrainzIndexCatalogSession()

    internal fun setMusicBrainzIndexVisibleRoute(tag: String?) =
        musicBrainzIndexSession.setVisibleRoute(tag)

    internal fun clearMusicBrainzIndexVisibleRoute(tag: String) =
        musicBrainzIndexSession.clearVisibleRoute(tag)

    internal fun musicBrainzIndexEditorialGeneration(tag: String?, amsSupplement: Boolean = false): Long? {
        if (tag == null) return null
        // The signed MB read is independent of AMS's pagination and refresh
        // generation. Visibility and both provider leases still bound it.
        if (amsSupplement) return Long.MAX_VALUE.takeIf {
            shouldSupplementAmsWithSignedIndex(tag, _catalogEditorialOrder.value,
                appleMusicWebEditorialUi.state.value.genres[tag])
        }
        return canonicalGenreEpoch.current().takeIf {
            canonicalGenreResultTag == tag && _canonicalGenreResults.value is UiState.Success
        }
    }

    internal suspend fun refreshMusicBrainzIndexGenreDiscovery(tag: String,
        amsSupplement: Boolean = false,
        onProgress: (suspend (com.music.aria.data.catalog.metadata.MusicBrainzShardResolution) -> Unit)? = null):
        com.music.aria.data.catalog.metadata.MusicBrainzShardResolution? {
        val label = musicBrainzGenreQuery(tag)?.trim()?.lowercase(java.util.Locale.ROOT) ?: return null
        val nativeId = com.music.aria.data.catalog.metadata.musicBrainzNativeGenreId(tag)
        val nativeMbid = nativeId?.let {
            try { java.util.UUID.fromString(it) } catch (_: IllegalArgumentException) { return null }
        }
        val generation = musicBrainzIndexEditorialGeneration(tag, amsSupplement) ?: return null
        val supplementGate = if (amsSupplement) ProviderRuntime.gateOrNull() ?: return null else null
        val supplementLease = if (amsSupplement) ProviderReadLease.acquire(supplementGate, listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
        )) ?: return null else null
        fun currentRoute(): Boolean =
            musicBrainzIndexEditorialGeneration(tag, amsSupplement) == generation &&
                (!amsSupplement || (supplementGate === ProviderRuntime.gateOrNull() &&
                    supplementLease?.isCurrent() == true)) &&
                (nativeId == null || musicBrainzGenreDirectory.genres.value.singleOrNull {
                    it.key.nativeId == nativeId
                }?.title?.trim()?.lowercase(java.util.Locale.ROOT) == label)
        return musicBrainzIndexSession.refresh(tag, label, nativeMbid, generation, ::currentRoute, onProgress)
    }

    /** Keep signed-index and Last.fm action admission separate even when their
     * metadata cards have an identical visual presentation. */
    internal fun currentMusicBrainzCommunityActionSelection(
        tag: String,
        item: ShelfItem,
        displayedIndex: com.music.aria.data.catalog.metadata.MusicBrainzShardResolution?,
        signedOnly: Boolean = false,
    ): CanonicalCatalogSearchRow? {
        val indexRows = displayedIndex?.let { musicBrainzShardGenreDiscoveryRowsForRoute(it, tag) }.orEmpty()
        val signedCard = musicBrainzGenreDiscoverySelection(item, indexRows) != null
        if (signedOnly && !signedCard) return null
        val liveRows = if (signedCard) musicBrainzIndexSession.currentResolutionForAction(tag)
            ?.let { musicBrainzShardGenreDiscoveryRowsForRoute(it, tag) }.orEmpty()
        else currentMusicBrainzGenreDiscovery(tag)
        return musicBrainzGenreDiscoverySelection(item, liveRows)
    }

    private val musicBrainzCommunityRefreshMutex = kotlinx.coroutines.sync.Mutex()
    private var musicBrainzCommunityRefreshGeneration = -1L
    private var musicBrainzCommunityAttemptMs = -1L
    private var musicBrainzCommunityAttemptRoute: String? = null
    private var musicBrainzCommunityAttemptLabel: String? = null
    private var musicBrainzCommunityAttemptLease: ProviderReadLease? = null

    /** Screen-scoped refresh of optional evidence; never reset the release
     * feed or rerun a valid editorial recording batch just for a cache miss. */
    internal suspend fun refreshMusicBrainzGenreDiscovery(tag: String): Boolean {
        if (!musicBrainzCommunityRefreshMutex.tryLock()) return false
        try {
            val generation = canonicalGenreEpoch.current()
            val label = musicBrainzGenreQuery(tag) ?: return false
            fun currentRoute() = canonicalGenreResultTag == tag &&
                canonicalGenreEpoch.isCurrent(generation) &&
                musicBrainzGenreQuery(tag) == label &&
                _canonicalGenreResults.value is UiState.Success
            if (!currentRoute()) return false
            val previous = _musicBrainzGenreDiscovery.value
            val previousCurrent = previous?.takeIf {
                it.generation == generation && it.snapshot.route == tag &&
                    it.snapshot.label == label && it.lease.isCurrent() &&
                    musicBrainzGenreProofFresh(it.editorialObservedAt, android.os.SystemClock.elapsedRealtime())
            }
            if (previousCurrent?.snapshot?.isCurrent?.invoke() == true) return true
            // The initial full genre job already owns its recording query.
            if (canonicalGenreJob?.isActive == true) return false
            val provider = BuiltInProviderKeys.MUSICBRAINZ
            val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),
                lastFmGenreDiscoveryCapabilities(provider)) ?: return false
            val now = android.os.SystemClock.elapsedRealtime()
            if (musicBrainzGenreRefreshThrottled(
                    tag, label, musicBrainzCommunityAttemptRoute, musicBrainzCommunityAttemptLabel,
                    generation, musicBrainzCommunityRefreshGeneration, now,
                    musicBrainzCommunityAttemptMs, musicBrainzCommunityAttemptLease?.isCurrent() == true,
                )) return false
            musicBrainzCommunityRefreshGeneration = generation
            musicBrainzCommunityAttemptMs = now
            musicBrainzCommunityAttemptRoute = tag
            musicBrainzCommunityAttemptLabel = label
            musicBrainzCommunityAttemptLease = lease
            val rows = previousCurrent?.snapshot?.requested ?: withContext(Dispatchers.IO) {
                val tagged = try {
                    musicBrainzEditorialSearch.searchRecordingsForTag(label, 40)
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { null }
                admittedMusicBrainzGenreDiscoveryProofs(
                    (tagged as? MusicBrainzCatalogSearchResult.Success)?.page?.items.orEmpty()
                        .filter(::isCuratedMusicBrainzRecording).map { hit ->
                            CanonicalCatalogSearchRow(hit.musicBrainzId, CanonicalSearchKind.RECORDING,
                                hit.title, hit.artistDisplay, artworkUri = null,
                        coverReleaseMbid = hit.coverReleaseMbid,
                        coverGroupMbid = hit.coverGroupMbid,
                        durationMs = hit.durationMs,
                        artistCreditMbids = hit.artistCreditMbids)
                        },
                )
            }
            val observedAt = previousCurrent?.editorialObservedAt ?: android.os.SystemClock.elapsedRealtime()
            fun currentProofs() = if (currentRoute() && lease.isCurrent() &&
                musicBrainzGenreProofFresh(observedAt, android.os.SystemClock.elapsedRealtime()) &&
                _musicBrainzGenreDiscovery.value === previous &&
                (previousCurrent == null || previousCurrent.lease.isCurrent())) rows else emptyList()
            if (currentProofs().isEmpty()) return false
            val snapshot = readLastFmGenreDiscovery(lastFmCommunityReader, tag, label,
                provider, currentProofs = ::currentProofs) ?: return false
            currentCoroutineContext().ensureActive()
            if (currentProofs().isEmpty() || !snapshot.isCurrent()) return false
            return _musicBrainzGenreDiscovery.compareAndSet(previous,
                MusicBrainzGenreDiscoverySession(snapshot, lease, generation, observedAt))
        } finally {
            musicBrainzCommunityRefreshMutex.unlock()
        }
    }

    private var canonicalGenreJob: Job? = null
    private var canonicalGenreSnapshotAtMs = 0L
    private var canonicalGenreSnapshotQuery: String? = null
    private var canonicalGenreSnapshotLease: ProviderReadLease? = null
    private var canonicalGenrePopularLease: ProviderReadLease? = null
    private val canonicalGenreEpoch = DiscoveryRequestEpoch()
    private val _canonicalGenrePaging = MutableStateFlow(CanonicalGenrePageSnapshot())
    internal val canonicalGenrePaging = _canonicalGenrePaging.asStateFlow()
    private val canonicalGenrePagingEpoch = DiscoveryRequestEpoch()
    private var canonicalGenrePagingJob: Job? = null
    /** MusicBrainz tag evidence supplements an Apple-primary genre without
     * cancelling or overwriting Apple's own editorial release discovery. */
    private var genreSupplementJob: Job? = null
    private val genreSupplementEpoch = DiscoveryRequestEpoch()
    private var genreSupplementFingerprint: String? = null
    private var genreSupplementTicket: com.music.aria.data.providers.ProviderRequestTicket? = null
    private var genreSupplementChartTicket: com.music.aria.data.providers.ProviderRequestTicket? = null
    private var genreSupplementAttemptMs = 0L
    private var genreSupplementComplete = false
    private var genreSupplementAcceptedMs: Long? = null
    // Verified Cover Art Archive art for the original Explore category tiles.
    // These are optional image previews, not metadata or playable identities.
    private val _canonicalExploreGenreCovers = MutableStateFlow<Map<String, String>>(emptyMap())
    val canonicalExploreGenreCovers: StateFlow<Map<String, String>> =
        _canonicalExploreGenreCovers.asStateFlow()
    private var canonicalGenrePreviewJob: Job? = null
    private var canonicalGenrePreviewAttemptMs = 0L

    /** Independent, anonymous public playlists per genre; NEVER user library data. */
    private val publicPlaylistClient = ListenBrainzPublicPlaylistClient()
    private val _canonicalPublicPlaylists =
        MutableStateFlow<Map<String, List<ListenBrainzPublicPlaylist>>>(emptyMap())
    internal val canonicalPublicPlaylists: StateFlow<Map<String, List<ListenBrainzPublicPlaylist>>> =
        _canonicalPublicPlaylists.asStateFlow()
    private val _canonicalPublicPlaylistSearchStatus =
        MutableStateFlow<Map<String, UiState<List<ListenBrainzPublicPlaylist>>>>(emptyMap())
    internal val canonicalPublicPlaylistSearchStatus: StateFlow<
        Map<String, UiState<List<ListenBrainzPublicPlaylist>>>
    > = _canonicalPublicPlaylistSearchStatus.asStateFlow()
    private val _canonicalPublicPlaylistQuery =
        MutableStateFlow<Pair<String, UiState<List<ListenBrainzPublicPlaylist>>>?>(null)
    internal val canonicalPublicPlaylistQuery:
        StateFlow<Pair<String, UiState<List<ListenBrainzPublicPlaylist>>>?> =
        _canonicalPublicPlaylistQuery.asStateFlow()
    private var publicPlaylistFreeTextJob: Job? = null
    private var publicPlaylistFreeTextFetchedAt: Long = 0L
    private val publicPlaylistQueryAt = ConcurrentHashMap<String, Long>()
    private val publicPlaylistQueryJobs = ConcurrentHashMap<String, Job>()
    private val _canonicalPublicPlaylistDetail =
        MutableStateFlow<UiState<ListenBrainzPublicPlaylistDetail>>(UiState.Loading)
    internal val canonicalPublicPlaylistDetail: StateFlow<UiState<ListenBrainzPublicPlaylistDetail>> =
        _canonicalPublicPlaylistDetail.asStateFlow()
    private val publicPlaylistDetailEpoch = DiscoveryRequestEpoch()
    private var publicPlaylistDetailJob: Job? = null

    private val canonicalDiscoveryCatalogEpoch = DiscoveryRequestEpoch()
    private var canonicalDiscoveryCatalogJob: Job? = null

    private val _selectedMoodGenre = MutableStateFlow<MoodGenre?>(null)
    val selectedMoodGenre: StateFlow<MoodGenre?> = _selectedMoodGenre.asStateFlow()

    private val _moodGenreShelves = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val moodGenreShelves: StateFlow<UiState<List<HomeShelf>>> = _moodGenreShelves.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _results = MutableStateFlow<UiState<List<SearchResult>>?>(null)
    val results: StateFlow<UiState<List<SearchResult>>?> = _results.asStateFlow()

    /** The mixed YouTube Music result page is the fast, useful default. */
    private val _filter = MutableStateFlow(SearchFilter.ALL)
    val filter: StateFlow<SearchFilter> = _filter.asStateFlow()

    private val _searchLoadingMore = MutableStateFlow(false)
    val searchLoadingMore: StateFlow<Boolean> = _searchLoadingMore.asStateFlow()

    /** Increments once per first-page request so the UI can reset its list. */
    private val _searchScrollReset = MutableStateFlow(0)
    val searchScrollReset: StateFlow<Int> = _searchScrollReset.asStateFlow()

    /** True while a committed search is in flight — gates suggestion/media callbacks. */
    private var searchSubmitted = false
    // Compose observes the same submit gate as the existing search pipelines:
    // origin choices before submit, result-type tabs after submit.
    private val _searchCommitted = MutableStateFlow(false)
    val searchCommitted: StateFlow<Boolean> = _searchCommitted.asStateFlow()

    /**
     * What the search page offers while a query is being typed, led by the
     * query itself.
     *
     * Non-empty *is* the signal that the field is mid-edit, so the screen
     * needs no second flag: these rows are shown in place of the results
     * whenever there are any, and cleared the moment a search is actually run
     * — see [submitSearch], [searchFor].
     *
     * Element 0 is always the raw text as typed. It's put there by the
     * keystroke itself rather than taken from the response, so the row the
     * thumb is already heading for is correct before the network answers, and
     * stays correct if it never does — YouTube's list never contains the
     * half-typed text, only completions of it.
     */
    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions.asStateFlow()

    /**
     * Live media results shown alongside typeahead suggestions. Populated by a
     * lightweight search that runs in parallel with text completions; the UI
     * renders these as playable track cards and browse items below the text
     * suggestion rows. Cleared when the user commits to a search or empties
     * the field.
     */
    private val _typeaheadResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val typeaheadResults: StateFlow<List<SearchResult>> = _typeaheadResults.asStateFlow()

    /** Where the Search tab looks — see [setSearchSource]. */
    private var searchSourceExplicitlySelected = false
    private var suggestPipelineJob: Job? = null
    private var typeaheadPipelineJob: Job? = null
    private val _searchSource = MutableStateFlow(defaultDiscoverySearchSource(
        AppSettings.canonicalDiscoveryEnabled.value,
        SourceRegistry.configs.value,
    ))
    val searchSource: StateFlow<SearchSource> = _searchSource.asStateFlow()
    // A dedicated search tab names one configured API/indexed provider. Never
    // reuse the previous blended ADDONS namespace for unrelated servers.
    private val _selectedSearchProviderKey = MutableStateFlow<String?>(null)
    val selectedSearchProviderKey: StateFlow<String?> = _selectedSearchProviderKey.asStateFlow()

    /**
     * The Addons source's answer for the submitted query: every enabled addon
     * searched at once and their rows interleaved. Null until something has
     * been submitted. These songs carry source track keys, so a tap plays the
     * addon's own stream with no YouTube lookup in between.
     */
    private val _addonResults = MutableStateFlow<UiState<List<Song>>?>(null)
    val addonResults: StateFlow<UiState<List<Song>>?> = _addonResults.asStateFlow()
    private var addonSearchJob: Job? = null

    /** Search of synced remote-provider assets, keyed by canonical RecordingId. */
    private val _serverResults = MutableStateFlow<UiState<List<CanonicalServerSearchRow>>?>(null)
    val serverResults: StateFlow<UiState<List<CanonicalServerSearchRow>>?> = _serverResults.asStateFlow()
    private var serverSearchJob: Job? = null

    /** Public MusicBrainz identities are not Song/videoId and cannot be queued. */
    private val _canonicalResults = MutableStateFlow<UiState<List<CanonicalCatalogSearchRow>>?>(null)
    val canonicalResults: StateFlow<UiState<List<CanonicalCatalogSearchRow>>?> = _canonicalResults.asStateFlow()
    private var canonicalSearchJob: Job? = null
    /** Selects the existing native result renderer for the winning source. */
    /** Source search snapshots are only reusable for the exact submitted query. */
    private var catalogDiscogsQuery: String? = null
    private val _catalogDiscogsSearchVisible = MutableStateFlow(true)
    internal val catalogDiscogsSearchVisible = _catalogDiscogsSearchVisible.asStateFlow()
    private var catalogAppleQuery: String? = null
    private var catalogMusicBrainzQuery: String? = null
    private var canonicalSearchJobProvider: ProviderKey? = null

    /** Discogs owns source IDs and pages independently of MusicBrainz. */
    internal val discogsNativeCatalog by lazy {
        DiscogsNativeCatalogSession(getApplication<Application>(), viewModelScope)
    }
    // Keep AMS BLOCKED until native presentation routes are complete.
    internal val appleMusicWebNativeCatalog by lazy {
        AppleMusicWebNativeCatalogSession(getApplication<Application>())
    }
    internal val appleMusicWebEditorialUi by lazy {
        AppleMusicWebEditorialUiSession(viewModelScope, { ProviderRuntime.gateOrNull() },
            appleMusicWebNativeCatalog::home, appleMusicWebNativeCatalog::genre,
            readNext = appleMusicWebNativeCatalog::nextEditorial,
            readTaxonomy = appleMusicWebNativeCatalog::nativeGenreDirectory,
            readGenreArtwork = ::readAmsIndexEnrichedGenreArtwork,
            readSourceGenre = appleMusicWebNativeCatalog::sourceGenre,
            readHomeProgressive = appleMusicWebNativeCatalog::homeProgressive)
    }
    // Cache authenticated candidate shards for image nominations only. Unlike
    // editorial card actions, a category illustration needs no live audio-release proof.
    private val amsGenreSeedMutex = Mutex()
    private var amsGenreSeedBundle: com.music.aria.data.catalog.metadata.MusicBrainzManifestBundleAdmission.Available? = null
    private var amsGenreSeedConfig: com.music.aria.data.catalog.metadata.MusicBrainzIndexAndroidRuntime.Configuration? = null

    private suspend fun amsGenreIndexArtists(category: CanonicalExploreGenre, authorized: () -> Boolean):
        List<java.util.UUID> = withContext(Dispatchers.IO) {
        amsGenreSeedMutex.withLock {
            val config = com.music.aria.data.catalog.metadata.MusicBrainzIndexAndroidRuntime.current()
                ?: return@withLock emptyList()
            if (!authorized()) return@withLock emptyList()
            val now = System.currentTimeMillis() / 1000L
            val label = musicBrainzGenreQuery(category.tag)?.trim()?.lowercase(java.util.Locale.ROOT)
                ?: return@withLock emptyList()
            val mbid = com.music.aria.data.catalog.metadata.musicBrainzNativeGenreId(category.tag)?.let {
                runCatching { java.util.UUID.fromString(it) }.getOrNull()
            }
            var bundle = amsGenreSeedBundle?.takeIf {
                amsGenreSeedConfig === config && config.store.isCurrent(it.manifest.floor)
            }
            if (bundle == null) {
                bundle = config.store.readCurrent(now, Long.MAX_VALUE, authorized)
                    as? com.music.aria.data.catalog.metadata.MusicBrainzManifestBundleAdmission.Available
                if (bundle == null) {
                    config.prepareManifest(now, Long.MAX_VALUE, authorized)
                    bundle = config.store.readCurrent(now, Long.MAX_VALUE, authorized)
                        as? com.music.aria.data.catalog.metadata.MusicBrainzManifestBundleAdmission.Available
                }
                if (!authorized()) return@withLock emptyList()
                amsGenreSeedBundle = bundle
                amsGenreSeedConfig = config
            }
            val verified = bundle ?: return@withLock emptyList()
            val descriptor = verified.manifest.discoveryDescriptor(label, mbid) ?: return@withLock emptyList()
            val candidates = verified.shards.singleOrNull { it.shard.descriptor == descriptor }
                ?.shard?.candidates.orEmpty()
            val artists = candidates.asSequence().sortedByDescending { it.netVotes }
                .mapNotNull { it.orderedArtistMbids.singleOrNull() }.distinct().take(5).toList()
            artists.takeIf { authorized() && config.store.isCurrent(verified.manifest.floor) }.orEmpty()
        }
    }

    /** Reviewed representatives, native AMS artist, signed index artist, then album/song. */
    private suspend fun readAmsIndexEnrichedGenreArtwork(category: CanonicalExploreGenre): ProviderCallResult<String?> {
        val artistKind = com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ARTIST
        val nominations = amsGenrePortraitNominations(category.tag)
        // Known representative names require no live MB lookup and only one AMS request.
        for (name in nominations.take(3)) {
            when (val result = appleMusicWebNativeCatalog.namedArtistArtwork(name,category)) {
                is ProviderCallResult.Success -> result.value?.let { return ProviderCallResult.Success(it) }
                ProviderCallResult.Denied -> return ProviderCallResult.Denied
                ProviderCallResult.Stale -> return ProviderCallResult.Stale
                is ProviderCallResult.Failed -> return result
            }
        }
        val direct = appleMusicWebNativeCatalog.genreArtwork(category, listOf(artistKind))
        if (direct == ProviderCallResult.Denied) return ProviderCallResult.Denied
        if (direct == ProviderCallResult.Stale) return ProviderCallResult.Stale
        if (direct is ProviderCallResult.Failed) return direct
        (direct as? ProviderCallResult.Success)?.value?.url?.let { return ProviderCallResult.Success(it) }

        val gate = ProviderRuntime.gateOrNull() ?: return ProviderCallResult.Stale
        val lease = ProviderReadLease.acquire(gate, listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
            ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.APPLE_MUSIC_WEB,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
            ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
        ) + musicBrainzIndexGenreDiscoveryCapabilities())
        fun authorized() = ProviderRuntime.gateOrNull() === gate && lease?.isCurrent() == true
        val ids = if (authorized()) amsGenreIndexArtists(category, ::authorized) else emptyList()
        // Uncovered categories can still nominate exact signed-index members.
        suspend fun indexedPortrait(id: java.util.UUID): String? {
            if (!authorized()) return null
            val name = kotlinx.coroutines.withTimeoutOrNull(3_000L) { readAmsIndexArtistName(id) } ?: return null
            if (!authorized()) return null
            val result = appleMusicWebNativeCatalog.namedArtistArtwork(name,category)
            return (result as? ProviderCallResult.Success)?.value?.takeIf { authorized() }
        }
        for (id in ids.take(3)) {
            indexedPortrait(id)?.let { return ProviderCallResult.Success(it) }
        }
        for (id in ids.drop(3).take(2)) {
            indexedPortrait(id)?.let { return ProviderCallResult.Success(it) }
        }
        return when (val fallback = appleMusicWebNativeCatalog.genreArtwork(category, listOf(
            com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ALBUM,
            com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.SONG,
        ))) {
            is ProviderCallResult.Success -> ProviderCallResult.Success(fallback.value?.url)
            is ProviderCallResult.Failed -> fallback
            ProviderCallResult.Denied -> ProviderCallResult.Denied
            ProviderCallResult.Stale -> ProviderCallResult.Stale
        }
    }

    internal fun loadAmsHomeEditorial(force: Boolean = false) {
        if (isCanonicalDiscoverySelected()) appleMusicWebEditorialUi.loadHome(force)
    }
    internal fun loadAmsGenreEditorial(tag: String, force: Boolean = false) {
        if (isCanonicalDiscoverySelected()) appleMusicWebEditorialUi.loadGenre(tag, force)
    }
    internal val ariaContributionUi by lazy {
        AriaContributionUiSession(viewModelScope,{ProviderRuntime.gateOrNull()},openVerifiedAms=::openVerifiedAmsSearchItem)
    }
    /** A verified consolidated search row uses the same exact AMS
     * native detail navigation (including its existing art and motion).
     * Its authorization comes from the current two-source proof, not
     * from an unrelated legacy/raw Apple search snapshot. */
    private fun openVerifiedAmsSearchItem(item:CatalogSearchItem,admitted:()->Boolean):Boolean{
        if(_searchSource.value!=SearchSource.CANONICAL||!admitted()||
            item.identity.provider!=BuiltInProviderKeys.APPLE_MUSIC_WEB)return false
        val market=item.identity.storefront?:return false
        val kind=when(item.identity.kind){
            CatalogSearchKind.ARTIST->"artist";CatalogSearchKind.ALBUM->"album";CatalogSearchKind.TRACK->"song"
        }
        val key="apple_music_web:$market:$kind:${item.identity.nativeId}"
        if(item.identity.kind==CatalogSearchKind.TRACK){
            if(amsSongStorefront(key)!=market)return false
            viewModelScope.launch{
                val route=appleMusicWebNativeCatalog.songAlbumRoute(key)
                if(_searchSource.value!=SearchSource.CANONICAL||!admitted())return@launch
                if(route!=null)openAppleMusicWebDetail(ShelfItem("Álbum",item.subtitle.orEmpty(),item.artworkUrl,null,route))
                else ariaContributionUi.openVerifiedMetadataOnly(key)
            }
            return true
        }
        if(AppleMusicWebNativeRoute.parse(key)==null)return false
        return openAppleMusicWebDetail(ShelfItem(item.title,item.subtitle.orEmpty(),item.artworkUrl,null,key))
    }
    internal val appleMusicWebSearchUi by lazy {
        AppleMusicWebSearchUiSession(viewModelScope,{ ProviderRuntime.gateOrNull() },
            ::eligibleCatalogSearchProviders,appleMusicWebNativeCatalog::search, settled = { query ->
                if (_searchSource.value == SearchSource.CANONICAL && _query.value.trim() == query &&
                    searchSubmitted) routeCatalogFilterFromExistingSearch(query)
            },readArtistProducts=appleMusicWebNativeCatalog::searchArtistProducts)
    }
    private fun selectAmsSearch(query: String) {
        if (appleMusicWebSearchUi.state.value.selected &&
            appleMusicWebSearchUi.state.value.query == query && appleMusicWebSearchUi.current()) return
        // Switching the displayed provider is not a new query. Keep settled
        // coverage and paging sessions so an empty AMS tab cannot loop back
        // into an already exhausted predecessor.
        canonicalTypeaheadJob?.cancel()
        discogsNativeCatalog.backAll()
        backAppleEditorialAlbum()
        backAppleEditorialArtist()
        clearCanonicalCatalogNavigation()
        _detailStack.update { pages -> pages.filterNot { it.browseId.startsWith("catalog:") } }
        _catalogDiscogsSearchVisible.value = false
        _catalogSearchMusicBrainzVisible.value = false
        appleMusicWebSearchUi.select(query)
    }
    internal val appleMusicWebDetailNavigation by lazy {
        AppleMusicWebDetailNavigation(viewModelScope, {
            ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
            ))
        }, readNext = appleMusicWebNativeCatalog::nextArtistDetail,
            resolveSongAlbum = appleMusicWebNativeCatalog::songAlbumRoute,
            read = appleMusicWebNativeCatalog::sharedDetail)
    }
    /** Read the exact unopened collection without changing navigation.
     * Local playback only needs source metadata permission; preview audio
     * remains separately gated and is never mixed into the local queue. */
    internal suspend fun loadAmsCollectionPlayback(
        browseId: String,
    ): com.music.aria.ui.screens.AmsCatalogCollectionPlayback? {
        val route = AppleMusicWebNativeRoute.parse(browseId) ?: return null
        if (route.kind !in setOf(
                com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ALBUM,
                com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.PLAYLIST)) return null
        val owner = ProviderRuntime.gateOrNull() ?: return null
        val chart = amsDailyCharts.tile(browseId)
        val lease = ProviderReadLease.acquire(owner, buildList {
            add(ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB)
            if (chart != null) add(ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.APPLE_MUSIC_WEB)
        }) ?: return null
        fun current() = lease.isCurrent() && ProviderRuntime.gateOrNull() === owner &&
            (chart == null || amsDailyCharts.tile(browseId) == chart)
        val job = currentCoroutineContext()[Job] ?: return null
        val unregister = lease.cancelJobOnRevoke(job)
        try {
            if (!current()) return null
            val result = if (chart != null) appleMusicWebNativeCatalog.dailyChartSharedDetail(chart)
                else appleMusicWebNativeCatalog.sharedDetail(browseId)
            currentCoroutineContext().ensureActive()
            if (!current()) return null
            val detail = ((result as? ProviderCallResult.Success)?.value as?
                com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebOutcome.Complete)?.value
                ?: return null
            if (detail.page.browseId != browseId || detail.metadataTracks.isEmpty() ||
                detail.metadataTracks.size > com.music.aria.playback.CanonicalCollectionIntentPlanner.MAX_INPUT_SIZE
            ) return null
            val references = detail.metadataTracks.map { track ->
                val identity = com.music.aria.playback.AmsPreviewRoute.fromScopedId(track.key)
                    ?: return null
                if (identity.storefront != route.storefront) return null
                com.music.aria.ui.screens.CatalogLibraryTrackReference(
                    "apple_music_web", track.key, track.title, track.credit.orEmpty(),
                    track.durationMs, track.recordingIsrc, track.albumTitle, track.trackNumber,
                )
            }
            val previews = if (com.music.aria.ui.screens.amsPreviewPlaybackAllowed(owner))
                com.music.aria.ui.screens.amsCollectionPreviewSongs(browseId, detail.page, detail.metadataTracks)
            else emptyList()
            return com.music.aria.ui.screens.AmsCatalogCollectionPlayback(
                references, previews, ::current, detail.sourceDeclaredTrackCount,
            )
        } finally { unregister() }
    }

    internal suspend fun loadAmsCollectionPreviews(browseId: String): List<Song> {
        if (!com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull())) return emptyList()
        return loadAmsCollectionPlayback(browseId)?.takeIf { it.isCurrent() &&
            com.music.aria.ui.screens.amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull())
        }?.previews.orEmpty()
    }

    internal suspend fun loadAmsCollectionLabels(browseId: String): List<com.music.aria.ui.screens.CatalogMetadataRecordingLabel>? {
        val current = appleMusicWebDetailNavigation.stack.value.lastOrNull()
        val snapshot = current?.takeIf { it.route.browseId == browseId && it.lease.isCurrent() }?.visible()
        if (snapshot != null && snapshot.notice == null) {
            com.music.aria.ui.screens.amsCollectionRecordingLabels(browseId,snapshot.metadataTracks,true)?.let { return it }
        }
        val chart = amsDailyCharts.tile(browseId)
        val result = if (chart != null) appleMusicWebNativeCatalog.dailyChartSharedDetail(chart)
            else appleMusicWebNativeCatalog.sharedDetail(browseId)
        val detail = ((result as? ProviderCallResult.Success)?.value as?
            com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebOutcome.Complete)?.value
            ?: return null
        if (detail.page.browseId != browseId) return null
        return com.music.aria.ui.screens.amsCollectionRecordingLabels(browseId,detail.metadataTracks,detail.notice == null)
    }

    /** Resolve the recording's own artist, never the local asset's artist or a name search. */
    internal suspend fun resolveCatalogPlaybackArtist(sourceId: String, name: String): String? {
        if (name.isBlank()) return null
        val provider = when {
            sourceId.startsWith("apple_music_web:") -> BuiltInProviderKeys.APPLE_MUSIC_WEB
            sourceId.startsWith("itunes:") -> BuiltInProviderKeys.ITUNES
            sourceId.startsWith("catalog:RECORDING:") -> BuiltInProviderKeys.MUSICBRAINZ
            else -> return null
        }
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),
            listOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to provider)) ?: return null
        val resolved = withTimeoutOrNull(16_000L) {
            when (provider) {
                BuiltInProviderKeys.APPLE_MUSIC_WEB -> appleMusicWebNativeCatalog.songArtistRoute(sourceId, name)
                BuiltInProviderKeys.ITUNES -> {
                    val route = AppleCatalogBrowseRoute.parse(sourceId)
                        ?.takeIf { it.kind == ItunesCatalogItemType.TRACK } ?: return@withTimeoutOrNull null
                    val track = com.music.aria.data.catalog.metadata.ItunesCatalogClient()
                        .lookupTrackForArtist(route.id, route.storefront) ?: return@withTimeoutOrNull null
                    val artist = track.artistId?.takeIf { it > 0 } ?: return@withTimeoutOrNull null
                    if (!track.artistName.orEmpty().trim().equals(name.trim(), ignoreCase = true)) null
                    else "itunes:${route.storefront}:artist:$artist"
                }
                BuiltInProviderKeys.MUSICBRAINZ -> {
                    val id = sourceId.substringAfterLast(':')
                    if (!com.music.aria.ui.screens.isVerifiedCatalogRecordingId(id)) return@withTimeoutOrNull null
                    val row = (artistTopMetadataProvider.lookupRecording(id) as? MetadataLookupResult.Success)?.value
                        ?.takeIf { it.musicBrainzId == id } ?: return@withTimeoutOrNull null
                    row.artistCredits.orEmpty().filter { it.name.trim().equals(name.trim(), ignoreCase = true) }
                        .map { it.musicBrainzArtistId }.distinct().singleOrNull()
                        ?.takeIf { com.music.aria.ui.screens.isVerifiedCatalogRecordingId(it) }
                        ?.let { "catalog:ARTIST:$it" }
                }
                else -> null
            }
        }
        return resolved.takeIf { lease.isCurrent() }
    }

    /** Album navigation follows the original catalog recording, not its local
     * playback asset. Never issue a name search or substitute a different provider. */
    internal suspend fun resolveCatalogPlaybackAlbum(
        sourceId: String, collectionRoute: String?,
    ): com.music.aria.ui.components.CatalogPlayerAlbum? {
        val provider = when {
            sourceId.startsWith("apple_music_web:") -> BuiltInProviderKeys.APPLE_MUSIC_WEB
            sourceId.startsWith("itunes:") -> BuiltInProviderKeys.ITUNES
            sourceId.startsWith("catalog:RECORDING:") -> BuiltInProviderKeys.MUSICBRAINZ
            else -> return null
        }
        val owner = ProviderRuntime.gateOrNull() ?: return null
        val lease = ProviderReadLease.acquire(owner,
            listOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to provider)) ?: return null
        val resolved = withTimeoutOrNull(16_000L) {
            when (provider) {
                BuiltInProviderKeys.APPLE_MUSIC_WEB -> {
                    val route = appleMusicWebNativeCatalog.songAlbumRoute(sourceId)
                        ?: return@withTimeoutOrNull null
                    com.music.aria.ui.components.CatalogPlayerAlbum(route, "", "")
                }
                BuiltInProviderKeys.ITUNES -> {
                    val route = AppleCatalogBrowseRoute.parse(sourceId)
                        ?.takeIf { it.kind == ItunesCatalogItemType.TRACK } ?: return@withTimeoutOrNull null
                    val track = com.music.aria.data.catalog.metadata.ItunesCatalogClient()
                        .lookupTrackForArtist(route.id, route.storefront) ?: return@withTimeoutOrNull null
                    val album = track.collectionId?.takeIf { it > 0 } ?: return@withTimeoutOrNull null
                    com.music.aria.ui.components.CatalogPlayerAlbum(
                        "itunes:${route.storefront}:album:$album",
                        track.collectionTitle.orEmpty(), track.artistName.orEmpty(),
                    )
                }
                BuiltInProviderKeys.MUSICBRAINZ -> {
                    val id = sourceId.removePrefix("catalog:RECORDING:")
                    if (!com.music.aria.ui.screens.isVerifiedCatalogRecordingId(id)) return@withTimeoutOrNull null
                    // Retain an explicit catalog album context only when its
                    // recording membership is independently verified.
                    val preferred = collectionRoute?.takeIf {
                        (it.startsWith("catalog:RELEASE:") || it.startsWith("catalog:RELEASE_GROUP:")) &&
                            com.music.aria.ui.screens.isVerifiedCatalogRecordingId(it.substringAfterLast(':'))
                    }
                    if (preferred != null) {
                        val snapshot = loadCatalogAlbumPlayback(preferred, "")
                        if (snapshot?.isCurrent?.invoke() == true &&
                            snapshot.references.any { it.providerKey == "musicbrainz" && it.externalId == id }) {
                            return@withTimeoutOrNull com.music.aria.ui.components.CatalogPlayerAlbum(preferred, "", "")
                        }
                    }
                    val row = (artistTopMetadataProvider.lookupOfficialAudioRecording(id)
                        as? MetadataLookupResult.Success)?.value
                        ?.takeIf { it.musicBrainzId == id } ?: return@withTimeoutOrNull null
                    val release = row.officialAudioReleaseMbid?.takeIf {
                        com.music.aria.ui.screens.isVerifiedCatalogRecordingId(it)
                    } ?: return@withTimeoutOrNull null
                    com.music.aria.ui.components.CatalogPlayerAlbum(
                        "catalog:RELEASE:$release", row.officialAudioReleaseTitle.orEmpty(),
                        row.artistDisplay.orEmpty(),
                    )
                }
                else -> null
            }
        }
        return resolved.takeIf { lease.isCurrent() && ProviderRuntime.gateOrNull() === owner }
    }

    internal fun openAppleMusicWebDetail(item: ShelfItem): Boolean {
        val chart = amsDailyCharts.tile(item.browseId)
        val opened = if (chart != null) {
            val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),listOf(
                ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.APPLE_MUSIC_WEB)) ?: return false
            appleMusicWebDetailNavigation.openDailyChart(chart,lease,appleMusicWebNativeCatalog::dailyChartSharedDetail)
        } else appleMusicWebDetailNavigation.openRoot(item)
        if (!opened) return false
        backAppleEditorialAlbum()
        backAppleEditorialArtist()
        discogsNativeCatalog.backAll()
        clearCanonicalCatalogNavigation()
        _detailStack.value = emptyList()
        return true
    }
    private val _catalogSearchMusicBrainzVisible = MutableStateFlow(false)
    val catalogSearchMusicBrainzVisible: StateFlow<Boolean> =
        _catalogSearchMusicBrainzVisible.asStateFlow()

    private fun eligibleCatalogSearchProviders() = orderedCatalogProviders(
        ProviderRuntime.gateOrNull(),
        ProviderCapability.CATALOG_SEARCH,
        setOf(BuiltInProviderKeys.MUSICBRAINZ, BuiltInProviderKeys.ITUNES,
            BuiltInProviderKeys.DISCOGS, BuiltInProviderKeys.APPLE_MUSIC_WEB),
    )

    private fun eligibleEditorialProviders() = orderedCatalogProviders(
        ProviderRuntime.gateOrNull(),
        ProviderCapability.EDITORIAL_DISCOGRAPHY,
        setOf(BuiltInProviderKeys.MUSICBRAINZ, BuiltInProviderKeys.ITUNES,
            BuiltInProviderKeys.DISCOGS, BuiltInProviderKeys.APPLE_MUSIC_WEB),
    )

    // Discovery has a narrower authority than source-native detail reads.
    // Keep full discography eligibility for independent revocation below.
    private val _catalogEditorialOrder = MutableStateFlow(dynamicCatalogEditorialOrder(eligibleEditorialProviders()))
    val catalogEditorialOrder: StateFlow<List<ProviderKey>> =
        _catalogEditorialOrder.asStateFlow()

    /** The Apple commercial shelf is independent of MB artist/recording search. */
    private val appleEditorialRepository by lazy { AppleEditorialCatalogRepository() }
    private val _appleEditorialResults =
        MutableStateFlow<UiState<List<AppleEditorialSearchRow>>?>(null)
    val appleEditorialResults: StateFlow<UiState<List<AppleEditorialSearchRow>>?> =
        _appleEditorialResults.asStateFlow()
    private val _appleEditorialDetail =
        MutableStateFlow<UiState<AppleEditorialAlbumDetailPage>?>(null)
    val appleEditorialDetail: StateFlow<UiState<AppleEditorialAlbumDetailPage>?> =
        _appleEditorialDetail.asStateFlow()
    private var appleEditorialSearchJob: Job? = null
    private var appleEditorialDetailJob: Job? = null
    private var activeAppleAlbumId: String? = null
    // The exact clicked Apple product survives Loading/Error, so the native
    // route never falls back to a generic artist/album screen key.
    private val _appleAlbumNavigation = MutableStateFlow<AppleEditorialSearchRow?>(null)
    val appleAlbumNavigation = _appleAlbumNavigation.asStateFlow()
    /** Immutable Apple-only snapshot; external proofs never overwrite this. */
    private var appleAlbumNativeBaseline: AppleEditorialAlbumDetailPage? = null
    private val _appleEditorialArtists =
        MutableStateFlow<UiState<List<AppleEditorialSearchRow>>?>(null)
    val appleEditorialArtists: StateFlow<UiState<List<AppleEditorialSearchRow>>?> =
        _appleEditorialArtists.asStateFlow()
    private val _appleEditorialArtistDetail =
        MutableStateFlow<UiState<AppleEditorialArtistDetailPage>?>(null)
    val appleEditorialArtistDetail: StateFlow<UiState<AppleEditorialArtistDetailPage>?> =
        _appleEditorialArtistDetail.asStateFlow()
    private var appleArtistSearchJob: Job? = null
    private var appleArtistDetailJob: Job? = null
    private var appleArtistRelationJob: Job? = null
    private var activeAppleArtistLinkedMbid: String? = null
    private var appleArtistPagingJob: Job? = null
    private var appleArtistArtworkJob: Job? = null
    private val appleArtistArtworkQueueLock = Any()
    private var appleArtistArtworkQueue: Channel<Pair<Int, AppleEditorialSearchRow>>? = null
    private var appleArtistArtworkQueueArtistId: String? = null
    private val appleArtistArtworkQueued = mutableSetOf<String>()
    private var appleArtistPager: AppleArtistDiscographyPager? = null
    private var appleArtistEditorialLease: ProviderReadLease? = null
    private var activeAppleArtistId: String? = null
    private val _appleArtistNavigation = MutableStateFlow<AppleEditorialSearchRow?>(null)
    val appleArtistNavigation = _appleArtistNavigation.asStateFlow()
    private val _appleEditorialTracks =
        MutableStateFlow<UiState<List<AppleEditorialTrackSearchRow>>?>(null)
    val appleEditorialTracks: StateFlow<UiState<List<AppleEditorialTrackSearchRow>>?> =
        _appleEditorialTracks.asStateFlow()
    private var appleTrackSearchJob: Job? = null
    /** Independent page sessions per Apple entity; never share cursors across queries. */
    private val applePublicPagers =
        java.util.concurrent.ConcurrentHashMap<AppleSearchSection, ApplePublicSearchPager>()
    /** Bind page continuation to the request's original priority epoch, not the current one. */
    private val applePublicPagerOrders =
        java.util.concurrent.ConcurrentHashMap<AppleSearchSection, List<ProviderKey>>()
    private val applePublicPagingJobs = mutableMapOf<AppleSearchSection, Job>()
    private val _appleSearchPaging =
        MutableStateFlow<Map<AppleSearchSection, AppleSearchPageStatus>>(emptyMap())
    val appleSearchPaging: StateFlow<Map<AppleSearchSection, AppleSearchPageStatus>> =
        _appleSearchPaging.asStateFlow()
    private var canonicalTypeaheadJob: Job? = null
    private var canonicalSearchPagingJob: Job? = null
    private var canonicalSearchPageCursors: CanonicalSearchPageCursors? = null
    private val _canonicalSearchHasMore = MutableStateFlow(false)
    val canonicalSearchHasMore: StateFlow<Boolean> = _canonicalSearchHasMore.asStateFlow()
    private val _canonicalSearchLoadingMore = MutableStateFlow(false)
    val canonicalSearchLoadingMore: StateFlow<Boolean> = _canonicalSearchLoadingMore.asStateFlow()

    private fun resetCanonicalSearchPagination() {
        canonicalSearchPagingJob?.cancel()
        canonicalSearchPageCursors = null
        _canonicalSearchHasMore.value = false
        _canonicalSearchLoadingMore.value = false
    }

    /**
     * Device-possession decoration, separate from Media3's playable-asset gate.
     * Use only a strong MusicBrainz Recording -> local-mediastore join, then
     * probe real content URIs on IO. A Server asset or title match is not a download.
     */
    private suspend fun withVerifiedLocalBadges(
        rows: List<CanonicalCatalogSearchRow>,
    ): List<CanonicalCatalogSearchRow> {
        val mbids = rows.asSequence()
            .filter { it.kind == CanonicalSearchKind.RECORDING }
            .map { it.musicBrainzId }
            .distinct().toList()
        if (mbids.isEmpty()) return rows
        return withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            val claims = try {
                val database = CanonicalCatalogDatabase.get(app)
                val dao = database.catalogDao()
                val identity = com.music.aria.ui.screens.CatalogLibraryLocalIdentityRepository(database)
                val gate = ProviderRuntime.gateOrNull()
                val ticket = gate?.open(ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.MUSICBRAINZ)
                // Only existing indexed MBID observations can enter this
                // path; no title scan or provider request for each search hit.
                val tagged = mbids.chunked(400).flatMap {
                    dao.localRecordingIdentityEvidenceIds("musicbrainz-recording", it)
                }.toSet()
                if (gate != null && ticket != null) {
                    for (row in rows.filter { it.kind == CanonicalSearchKind.RECORDING &&
                        it.musicBrainzId in tagged && it.durationMs?.let { duration -> duration > 0 } == true }) {
                        if (!gate.accept(ticket)) break
                        identity.verifyEmbeddedMusicBrainz(
                            com.music.aria.ui.screens.CatalogLibraryTrackReference("musicbrainz",
                                row.musicBrainzId, row.title, row.subtitle.orEmpty(), row.durationMs),
                        )
                    }
                }
                dao.musicBrainzRecordingLocalAssetClaims(mbids)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            val readability = mutableMapOf<String, Boolean>()
            val local = canonicalVerifiedLocalBadgeMbids(claims) { rawUri ->
                readability.getOrPut(rawUri) {
                    try {
                        app.contentResolver.openFileDescriptor(
                            android.net.Uri.parse(rawUri), "r",
                        )?.use { it.statSize != 0L } == true
                    } catch (_: Exception) {
                        false
                    }
                }
            }
            rows.map { row ->
                if (row.kind == CanonicalSearchKind.RECORDING) {
                    row.copy(hasVerifiedLocalAsset = row.musicBrainzId in local,
                        hasCatalogedAsset = row.hasCatalogedAsset || row.musicBrainzId in local)
                } else row
            }
        }
    }

    private val musicBrainzSearch by lazy { MusicBrainzCatalogSearch() }
    /** Discovery/release listings have independent EDITORIAL_DISCOGRAPHY authorization. */
    private val musicBrainzEditorialSearch by lazy {
        MusicBrainzCatalogSearch(capability = ProviderCapability.EDITORIAL_DISCOGRAPHY)
    }
    private val musicBrainzGraph by lazy { MusicBrainzCatalogGraph() }
    // Verified iTunes covers are now the target catalog source, regardless
    // of whether the group already has a CAA sleeve.
    private val canonicalGroupCardArtworkResolver by lazy {
        com.music.aria.data.catalog.metadata.AppleVerifiedGroupCardArtworkResolver(
            editions = com.music.aria.data.catalog.metadata.AppleGroupCardArtworkSource { release, storefront ->
                canonicalAppleArtworkResolver.resolve(release, storefront)
            },
            artworkGate = { ProviderRuntime.gateOrNull() },
        )
    }
    // CDN variants are never trusted until a bounded HTTP bounds probe confirms
    // real image dimensions; the original Apple URL is the safe fallback.
    private val appleHighResolutionArtwork by lazy {
        com.music.aria.data.catalog.metadata.AppleHighResolutionArtwork(
            persistence = com.music.aria.data.catalog.metadata
                .AndroidAppleArtworkProbePersistence(getApplication<Application>()),
        )
    }
    private var canonicalGroupCardArtworkJob: Job? = null
    private val groupCardAppleQueueLock = Any()
    private var groupCardAppleQueue: Channel<Pair<Int, CanonicalCatalogSearchRow>>? = null
    private var groupCardAppleArtistMbid: String? = null
    private val groupCardAppleEnqueued = mutableSetOf<String>()
    private val _canonicalGroupCardApplePromotions =
        MutableStateFlow<Map<String, Pair<String, String>>>(emptyMap())
    internal val canonicalGroupCardApplePromotions =
        _canonicalGroupCardApplePromotions.asStateFlow()

    // No MusicBrainz→CAA cover enrichment in the public catalog. Apple
    // Search/artist/discography products and exact UPC-certified editions
    // provide artwork through independently attributed Apple routes.
    // On ambiguous editions, preserve an empty cover instead of fabricating
    // a match or reading a pre-migration archive image.

    private val _canonicalDetail = MutableStateFlow<UiState<CanonicalCatalogDetailPage>?>(null)
    val canonicalDetail: StateFlow<UiState<CanonicalCatalogDetailPage>?> = _canonicalDetail.asStateFlow()
    private var canonicalBrowseJob: Job? = null
    private var searchPagingJob: Job? = null
    private val _canonicalLoadingMore = MutableStateFlow(false)
    val canonicalLoadingMore: StateFlow<Boolean> = _canonicalLoadingMore.asStateFlow()
    private var canonicalPagingJob: Job? = null

    /**
     * MusicBrainz browse pages can be shorter than the requested limit due to
     * its 500-track response cap. Never assume offset += 25.
     */
    fun loadMoreCanonicalDetail() {
        val lease = canonicalMusicBrainzDetailLease(ProviderRuntime.gateOrNull()) ?: return
        val entry = canonicalPath.lastOrNull() ?: return
        val current = (_canonicalDetail.value as? UiState.Success)?.data ?: return
        val offset = current.nextOffset ?: return
        if (_searchSource.value != SearchSource.CANONICAL || _canonicalLoadingMore.value ||
            (entry.kind != CanonicalSearchKind.ARTIST && entry.kind != CanonicalSearchKind.RELEASE_GROUP)) return
        _canonicalLoadingMore.value = true
        canonicalPagingJob?.cancel()
        val pageJob = viewModelScope.launch {
            try {
                val page = when (entry.kind) {
                    CanonicalSearchKind.ARTIST -> when (
                        val result = musicBrainzGraph.browseReleaseGroupsForArtist(entry.musicBrainzId, offset = offset)
                    ) {
                        is MusicBrainzCatalogGraphResult.Success -> {
                            try {
                                withContext(Dispatchers.IO) {
                                    MusicBrainzCatalogIndex(CanonicalCatalogDatabase.get(
                                        getApplication<Application>(),
                                    )).persistArtistGroups(entry.musicBrainzId, result.value.items)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) { /* Live results remain usable. */ }
                            result.value.items.map { hit ->
                                CanonicalCatalogSearchRow(
                                    hit.musicBrainzId, CanonicalSearchKind.RELEASE_GROUP,
                                    hit.title, hit.artistDisplay ?: hit.primaryType,
                                    releaseDate = hit.firstReleaseDate,
                                    releaseKind = hit.primaryType,
                                    secondaryTypes = hit.secondaryTypes,
                                )
                            } to result.value.nextOffset
                        }
                        is MusicBrainzCatalogGraphResult.Failure -> null
                    }
                    CanonicalSearchKind.RELEASE_GROUP -> when (
                        val result = musicBrainzGraph.browseGroupReleases(entry.musicBrainzId, offset = offset)
                    ) {
                        is MusicBrainzCatalogGraphResult.Success -> {
                            try {
                                withContext(Dispatchers.IO) {
                                    MusicBrainzCatalogIndex(CanonicalCatalogDatabase.get(
                                        getApplication<Application>(),
                                    )).persistGroupEditions(entry.musicBrainzId, result.value.items)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) { /* No false offline claim; live list still usable. */ }
                            result.value.items.filter(::isCuratedMusicBrainzRelease).map { hit ->
                                CanonicalCatalogSearchRow(hit.musicBrainzId, CanonicalSearchKind.RELEASE,
                                    hit.title, listOfNotNull(hit.country, hit.releaseDate).joinToString(" · "),
                                    releaseDate = hit.releaseDate,
                                    coverGroupMbid = hit.releaseGroupMbid,
                                )
                            } to result.value.nextOffset
                        }
                        is MusicBrainzCatalogGraphResult.Failure -> null
                    }
                    else -> null
                }
                val stillCurrent = (_canonicalDetail.value as? UiState.Success)?.data
                if (page != null && lease.isCurrent() &&
                    _searchSource.value == SearchSource.CANONICAL &&
                    canonicalPath.lastOrNull() == entry && stillCurrent != null &&
                    stillCurrent.nextOffset == offset
                ) {
                    val merged = (stillCurrent.rows + page.first)
                        .distinctBy { it.kind to it.musicBrainzId }
                    _canonicalDetail.value = UiState.Success(stillCurrent.copy(
                        rows = merged,
                        nextOffset = page.second,
                        summary = "${merged.size} of ${stillCurrent.totalCount ?: merged.size} catalog entries",
                    ))
                    // Manual next-page clicks must refresh the same native
                    // shelves as auto-pagination. Search-only rows aren't
                    // enough for the Android artist DetailScreen.
                    val nativeId = canonicalNativeBrowseId(entry)
                    _detailStack.value = _detailStack.value.map { detail ->
                        if (detail.browseId != nativeId) detail else detail.copy(
                            sections = canonicalNativeSections(
                                parentKind = entry.kind, rows = merged,
                                heading = getApplication<Application>().getString(
                                    if (entry.kind == CanonicalSearchKind.ARTIST)
                                        R.string.shelf_new_albums_singles else R.string.albums),
                                albumsHeading = getApplication<Application>().getString(R.string.albums),
                                singlesHeading = getApplication<Application>().getString(
                                    R.string.canonical_singles_eps),
                            ),
                        )
                    }
                    if (entry.kind == CanonicalSearchKind.ARTIST) {
                        // New pages join the SAME worker queue, not a new CAA
                        // pass or a restart of 48 earlier Apple lookups.
                        canonicalAppleGroupCardArtworkBatches(merged).forEach {
                            startCanonicalGroupCardAppleCoverage(entry, it)
                        }
                        enrichCanonicalNativeDetailCovers(entry)
                    }
                }
            } finally {
                _canonicalLoadingMore.value = false
            }
        }
        val unregister = lease.cancelJobOnRevoke(pageJob)
        pageJob.invokeOnCompletion { unregister() }
        canonicalPagingJob = pageJob
    }
    private val canonicalPath = mutableListOf<CanonicalCatalogSearchRow>()
    private var canonicalDetailCoverJob: Job? = null
    private var canonicalAppleArtworkJob: Job? = null
    // Serializes presentation only; network lookups remain concurrent.
    private val canonicalArtworkPresentationMutex = Mutex()
    private val canonicalAppleArtworkResolver by lazy {
        com.music.aria.data.catalog.metadata.AppleVerifiedEditionArtworkResolver(
            artworkGate = { ProviderRuntime.gateOrNull() },
        )
    }
    private val _canonicalAppleArtworkPromotion = MutableStateFlow<
        Pair<String, com.music.aria.data.catalog.metadata.AppleVerifiedEditionArtwork>?
    >(null)
    internal val canonicalAppleArtworkPromotion =
        _canonicalAppleArtworkPromotion.asStateFlow()

    /**
     * Retain artist titles and editorial format from MusicBrainz; only
     * proven Apple products own public catalog covers. No CAA warmup.
     */
    private var activeDetailCoverArtistMbid: String? = null

    private fun enrichCanonicalNativeDetailCovers(artist: CanonicalCatalogSearchRow) {
        // A new page of 75 groups must not cancel an ongoing cover request
        // queue; older code restarted the first 12 on each pagination.
        if (activeDetailCoverArtistMbid == artist.musicBrainzId &&
            canonicalDetailCoverJob?.isActive == true
        ) return
        canonicalDetailCoverJob?.cancel()
        activeDetailCoverArtistMbid = artist.musicBrainzId
        canonicalDetailCoverJob = viewModelScope.launch(Dispatchers.IO) {
            // One artist-level API page supplies official ReleaseGroup edges
            // for most small/medium discographies. Falls back per-group only
            // when no matching verified edition was included in that page.
            val offlineOnly = (_canonicalDetail.value as? UiState.Success)
                ?.data?.rows?.firstOrNull()?.fromOfflineCache == true
            // One bounded worker queue covers all fetched groups, including
            // the cached-first artist page. The iTunes source owns the image
            // even if an obsolete CAA URL was previously stored in Room.
            canonicalAppleGroupCardArtworkBatches(
                (_canonicalDetail.value as? UiState.Success)?.data?.rows.orEmpty(),
            ).forEach { startCanonicalGroupCardAppleCoverage(artist, it) }
            // Additional edition pages now stream concurrently with CAA
            // lookups. The map must support safe independent IO workers.
            val artistEditions = java.util.concurrent.ConcurrentHashMap<
                String, List<MusicBrainzReleaseHit>>()
            // Never hydrate legacy CAA Front images into artist cards:
            // the Apple proof worker owns artwork and store attribution.
            if (!offlineOnly) try {
                when (val batch = musicBrainzGraph.browseOfficialReleasesForArtist(
                    artist.musicBrainzId, limit = 100,
                )) {
                    is MusicBrainzCatalogGraphResult.Success -> {
                        artistEditions.putAll(batch.value.items.filter {
                            isCuratedMusicBrainzRelease(it) && it.releaseGroupMbid != null
                        }.groupBy { requireNotNull(it.releaseGroupMbid) })
                    }
                    is MusicBrainzCatalogGraphResult.Failure -> Unit
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { /* Stored editions remain available. */ }
            // Editorial labels come from Official edition evidence, not CAA
            // availability: a correct name must survive even with no artwork.
            // Persist only the groups with a provable composite -> edition
            // correction, keeping Room's raw ReleaseGroup title unchanged.
            val titleCorrections = (_canonicalDetail.value as? UiState.Success)
                ?.data?.rows.orEmpty().mapNotNull { row ->
                    if (row.kind != CanonicalSearchKind.RELEASE_GROUP) return@mapNotNull null
                    val editions = artistEditions[row.musicBrainzId].orEmpty()
                    val label = canonicalOfficialGroupDisplayTitle(row.title, editions)
                    if (label == row.title) null else Triple(row.musicBrainzId, label, editions)
                }
            if (titleCorrections.isNotEmpty() &&
                _searchSource.value == SearchSource.CANONICAL &&
                canonicalPath.lastOrNull() == artist
            ) {
                try {
                    val index = MusicBrainzCatalogIndex(CanonicalCatalogDatabase.get(
                        getApplication<Application>(),
                    ))
                    titleCorrections.forEach { (mbid, _, editions) ->
                        index.persistGroupEditions(mbid, editions)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { /* On-screen evidence still applies. */ }
                val corrections = titleCorrections.associate { it.first to it.second }
                _canonicalDetail.update { old ->
                    if (old !is UiState.Success) old else UiState.Success(old.data.copy(
                        rows = old.data.rows.map { row ->
                            corrections[row.musicBrainzId]?.let { row.copy(title = it) } ?: row
                        },
                    ))
                }
                val nativeId = canonicalNativeBrowseId(artist)
                _detailStack.update { stack ->
                    val rows = (_canonicalDetail.value as? UiState.Success)?.data?.rows.orEmpty()
                    stack.map { page ->
                        if (page.browseId != nativeId) page else page.copy(
                            sections = canonicalNativeSections(
                                parentKind = CanonicalSearchKind.ARTIST, rows = rows,
                                heading = getApplication<Application>().getString(
                                    R.string.shelf_new_albums_singles,
                                ),
                                albumsHeading = getApplication<Application>().getString(
                                    R.string.albums,
                                ),
                                singlesHeading = getApplication<Application>().getString(
                                    R.string.canonical_singles_eps,
                                ),
                            ),
                        )
                    }
                }
            }
            // Apple card coverage above runs independently. Only metadata
            // corrections (from Official MB editions) remain in this job.
        }
    }

    /**
     * Artist shelves prefer exact iTunes covers. A complete group browse
     * proves a unique canonical Official edition; ambiguous standard-looking
     * editions remain without a cover instead of borrowing a CAA image.
     * Apple artwork and mandatory store attribution remain UI-only.
     */
    private fun startCanonicalGroupCardAppleCoverage(
        artist: CanonicalCatalogSearchRow,
        candidates: List<CanonicalCatalogSearchRow>,
    ) {
        if (candidates.isEmpty()) return
        synchronized(groupCardAppleQueueLock) {
            if (groupCardAppleArtistMbid != artist.musicBrainzId ||
                canonicalGroupCardArtworkJob?.isActive != true
            ) {
                canonicalGroupCardArtworkJob?.cancel()
                groupCardAppleQueue?.close()
                groupCardAppleEnqueued.clear()
                groupCardAppleArtistMbid = artist.musicBrainzId
                val queue = Channel<Pair<Int, CanonicalCatalogSearchRow>>(Channel.UNLIMITED)
                groupCardAppleQueue = queue
                canonicalGroupCardArtworkJob = viewModelScope.launch(Dispatchers.IO) {
                    // Exactly two IO workers across all album pages. New artist
                    // pagination appends tasks instead of restarting the first
                    // 16 covers and cancelling slow but valid verifications.
                    coroutineScope {
                        repeat(2) {
                            launch {
                                for ((index, candidate) in queue) {
                        currentCoroutineContext().ensureActive()
                        if (_searchSource.value != SearchSource.CANONICAL ||
                            canonicalPath.lastOrNull() != artist
                        ) continue
                        val proof = try {
                            canonicalGroupCardArtworkResolver.resolve(
                                candidate.musicBrainzId, "br", candidate.title,
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { null } ?: continue
                        val route = canonicalNativeBrowseId(artist)
                        suspend fun publishGroupCard(
                            verified: com.music.aria.data.catalog.metadata.AppleVerifiedEditionArtwork,
                        ) {
                            val artwork = verified.artworkUrl
                            canonicalArtworkPresentationMutex.withLock {
                                if (_searchSource.value != SearchSource.CANONICAL ||
                                    canonicalPath.lastOrNull() != artist
                                ) return@withLock
                                val rows = (_canonicalDetail.value as? UiState.Success)
                                    ?.data?.rows ?: return@withLock
                                val row = rows.singleOrNull {
                                    it.kind == CanonicalSearchKind.RELEASE_GROUP &&
                                        it.musicBrainzId == candidate.musicBrainzId
                                } ?: return@withLock
                                if (canonicalEditorialReleaseType(row) == null ||
                                    com.music.aria.data.catalog.metadata
                                        .verifiedAppleArtworkForDisplayedGroupCover(
                                            verified, candidate.musicBrainzId,
                                            verified.musicBrainzReleaseId, row.artworkUri,
                                        ) == null
                                ) return@withLock
                                // The official product badge and its cover always
                                // update together. Nothing enters the CAA cache.
                                _canonicalGroupCardApplePromotions.update {
                                    it + (candidate.musicBrainzId to
                                        (artwork to verified.storeUrl))
                                }
                                _canonicalDetail.update { state ->
                                    if (state !is UiState.Success) state else UiState.Success(
                                        state.data.copy(rows = state.data.rows.map { item ->
                                            if (item.kind == CanonicalSearchKind.RELEASE_GROUP &&
                                                item.musicBrainzId == candidate.musicBrainzId &&
                                                item.artworkUri != artwork
                                            ) item.copy(artworkUri = artwork) else item
                                        }),
                                    )
                                }
                                _detailStack.update { pages ->
                                    pages.map { page ->
                                        if (page.browseId != route ||
                                            page.sections.none { shelf ->
                                                shelf.items.any {
                                                    it.browseId ==
                                                        "catalog:RELEASE_GROUP:${candidate.musicBrainzId}" &&
                                                        it.thumbnailUrl != artwork
                                                }
                                            }
                                        ) page else page.copy(
                                            sections = canonicalArtistShelvesWithCoverUpdates(
                                                page.sections,
                                                mapOf(candidate.musicBrainzId to
                                                    (artwork to row.title)),
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                        // Never hold the certified first paint behind a
                        // slower, optional 1024px CDN bounds verification.
                        publishGroupCard(proof)
                        val promoted = appleHighResolutionArtwork.upgrade(
                            proof, appleArtworkTargetPxForShelf(index, 2),
                        )
                        if (promoted.artworkUrl != proof.artworkUrl)
                            publishGroupCard(promoted)

                                }
                            }
                        }
                    }
                }
            }
            val queue = groupCardAppleQueue ?: return
            candidates.forEachIndexed { index, row ->
                if (groupCardAppleEnqueued.add(row.musicBrainzId))
                    queue.trySend(index to row)
            }
        }
    }

    /**
     * Canonical identity uses the same native DetailScreen as the rest of
     * BitChord. A public MBID remains a browse key, NEVER a Song.videoId.
     */
    fun openCanonicalNativeDetail(row: CanonicalCatalogSearchRow) {
        if (canonicalMusicBrainzDetailLease(ProviderRuntime.gateOrNull()) == null) return
        appleMusicWebDetailNavigation.clear()
        backAppleEditorialAlbum()
        backAppleEditorialArtist()
        val nativeType = canonicalNativePageType(row.kind) ?: return
        val browseId = canonicalNativeBrowseId(row)
        if (_detailStack.value.lastOrNull()?.browseId == browseId) return
        if (_searchSource.value != SearchSource.CANONICAL) {
            switchSearchSource(SearchSource.CANONICAL, rerunCurrentQuery = false)
        }
        _detailStack.value += DetailPage(
            browseId = browseId,
            title = row.title,
            subtitle = when (row.kind) {
                CanonicalSearchKind.ARTIST -> ""
                CanonicalSearchKind.RELEASE_GROUP ->
                    listOfNotNull(row.subtitle, row.releaseKind?.takeUnless {
                        it.equals("Other", ignoreCase = true)
                    }).filter { it.isNotBlank() }.joinToString(" · ")
                else -> row.subtitle.orEmpty()
            },
            thumbnailUrl = canonicalPublicWithoutLegacyArchiveArtwork(
                row.artworkUri,
            ).takeUnless {
                row.kind == CanonicalSearchKind.RELEASE_GROUP &&
                    canonicalEditorialReleaseType(row) == null
            },
            songs = UiState.Loading,
            type = nativeType,
        )
        openCanonicalCatalogEntry(row)
    }

    fun openCanonicalNativeShelfItem(browseId: String): Boolean {
        if (!browseId.startsWith("catalog:")) return false
        val current = (_canonicalDetail.value as? UiState.Success)?.data
        val currentRows = current?.rows.orEmpty() + current?.editionRows.orEmpty() +
            current?.artistRelatedRows.orEmpty()
        val fromCatalog = (_canonicalDiscoveryCatalog.value as? UiState.Success)?.data.orEmpty()
        val row = (currentRows + fromCatalog).firstOrNull {
            canonicalNativeBrowseId(it) == browseId
        } ?: return false
        openCanonicalNativeDetail(row)
        return true
    }

    fun openCanonicalCatalogEntry(row: CanonicalCatalogSearchRow) {
        if (_searchSource.value != SearchSource.CANONICAL ||
            row.kind == CanonicalSearchKind.RECORDING ||
            canonicalMusicBrainzDetailLease(ProviderRuntime.gateOrNull()) == null
        ) return
        val publicRow = row.copy(
            artworkUri = canonicalPublicWithoutLegacyArchiveArtwork(row.artworkUri),
        )
        canonicalPath.add(publicRow)
        showCanonicalCatalogEntry(publicRow)
    }

    fun backCanonicalCatalogEntry() {
        if (_searchSource.value != SearchSource.CANONICAL) return
        canonicalAppleArtworkJob?.cancel()
        _canonicalAppleArtworkPromotion.value = null
        canonicalBrowseJob?.cancel()
        if (canonicalPath.isNotEmpty()) canonicalPath.removeAt(canonicalPath.lastIndex)
        if (canonicalPath.isEmpty()) {
            _canonicalDetail.value = null
            _searchScrollReset.value += 1
        } else showCanonicalCatalogEntry(canonicalPath.last())
    }

    private fun clearCanonicalCatalogNavigation() {
        canonicalGroupCardArtworkJob?.cancel()
        _canonicalGroupCardApplePromotions.value = emptyMap()
        canonicalAppleArtworkJob?.cancel()
        _canonicalAppleArtworkPromotion.value = null
        canonicalDetailCoverJob?.cancel()
        canonicalBrowseJob?.cancel()
        canonicalPagingJob?.cancel()
        _canonicalLoadingMore.value = false
        canonicalPath.clear()
        _canonicalDetail.value = null
    }

    /**
     * Native release tracks must never be delayed by CAA/Archive redirects.
     * Artwork updates only the still-open canonical page, never an old browse.
     */
    private fun enrichCanonicalNativeReleaseCover(
        entry: CanonicalCatalogSearchRow,
        displayedGroupReleaseMbid: String? = null,
    ) {
        canonicalAppleArtworkJob?.cancel()
        _canonicalAppleArtworkPromotion.value = null
        // Group art can use Apple ONLY for the MB Release chosen to supply
        // this detail page's tracklist. A group name/ID alone is insufficient.
        val appleEditionMbid = when (entry.kind) {
            CanonicalSearchKind.RELEASE -> entry.musicBrainzId
            // Preserve the existing MusicBrainz editorial exclusion for
            // non-audio / unclassified groups; Apple cannot bypass it.
            CanonicalSearchKind.RELEASE_GROUP ->
                displayedGroupReleaseMbid?.takeIf {
                    canonicalEditorialReleaseType(entry) != null
                }
            else -> null
        }
        // Run independently of CAA; never delay the native tracklist.
        if (appleEditionMbid != null) {
            canonicalAppleArtworkJob = viewModelScope.launch(Dispatchers.IO) {
                val resolved = try {
                    canonicalAppleArtworkResolver.resolve(appleEditionMbid, "br")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null } ?: return@launch
                val proof = (if (entry.kind == CanonicalSearchKind.RELEASE_GROUP) {
                    com.music.aria.data.catalog.metadata
                        .verifiedAppleArtworkForDisplayedGroupEdition(
                            resolved, entry.musicBrainzId, displayedGroupReleaseMbid,
                        )
                } else resolved) ?: return@launch
                val route = canonicalNativeBrowseId(entry)
                suspend fun publishSelectedAppleCover(
                    verified: com.music.aria.data.catalog.metadata.AppleVerifiedEditionArtwork,
                ) {
                    canonicalArtworkPresentationMutex.withLock {
                        if (_searchSource.value != SearchSource.CANONICAL ||
                            canonicalPath.lastOrNull() != entry ||
                            _detailStack.value.none { it.browseId == route }
                        ) return@withLock
                        val current = (_canonicalDetail.value as? UiState.Success)?.data
                            ?: return@withLock
                        val chosenArtwork = com.music.aria.data.catalog.metadata
                            .bestCertifiedAppleOrArchiveCover(
                                verified.artworkUrl, current.artworkUri,
                            )
                        if (entry.kind == CanonicalSearchKind.RELEASE_GROUP &&
                            com.music.aria.data.catalog.metadata
                                .verifiedAppleArtworkForDisplayedGroupCover(
                                    verified, entry.musicBrainzId, displayedGroupReleaseMbid,
                                    current.artworkUri,
                                ) == null
                        ) return@withLock
                        _canonicalAppleArtworkPromotion.value = route to verified
                        if (chosenArtwork != null && chosenArtwork != current.artworkUri) {
                            _canonicalDetail.value = UiState.Success(current.copy(
                                artworkUri = chosenArtwork,
                                rows = canonicalReleaseTracksWithArtwork(
                                    current.rows, chosenArtwork,
                                    previousInheritedArtwork = current.artworkUri,
                                ),
                            ))
                            _detailStack.value = _detailStack.value.map { page ->
                                if (page.browseId == route)
                                    page.copy(thumbnailUrl = chosenArtwork)
                                else page
                            }
                        }
                    }
                }
                // Show the certified Apple thumbnail immediately instead of
                // waiting behind a network request for a larger rendition.
                publishSelectedAppleCover(proof)
                val large = appleHighResolutionArtwork.upgrade(proof, 1024)
                if (large.artworkUrl != proof.artworkUrl)
                    publishSelectedAppleCover(large)
            }
        }
        // No archive worker on public Release / ReleaseGroup details. Apple
        // proof above owns all cover upgrades, including the selected exact
        // edition and its store attribution. On ambiguous identity, preserve
        // the empty sleeve rather than borrowing a CAA cover from a different
        // physical package. Native tracks remain independent of artwork IO.
        canonicalDetailCoverJob?.cancel()
    }

    /** Cancel the old namespace before the new source starts answering the same query. */
    private fun cancelSearchSourceRequests() {
        appleMusicWebSearchUi.clear()
        catalogDiscogsQuery = null
        _catalogDiscogsSearchVisible.value = true
        appleEditorialSearchJob?.cancel()
        appleEditorialDetailJob?.cancel()
        appleArtistSearchJob?.cancel()
        appleArtistDetailJob?.cancel()
        appleArtistPagingJob?.cancel()
        appleArtistHeroJob?.cancel()
        appleArtistRelationJob?.cancel()
        appleArtistHeroLease = null
        activeAppleArtistHeroArt = null
        activeAppleArtistLinkedMbid = null
        appleAlbumNativeBaseline = null
        resetAppleArtistArtworkQueue()
        appleArtistPager = null
        appleArtistEditorialLease = null
        appleTrackSearchJob?.cancel()
        resetApplePublicSearchPaging()
        _appleEditorialTracks.value = null
        _appleEditorialResults.value = null
        _appleEditorialDetail.value = null
        _appleEditorialArtists.value = null
        _appleEditorialArtistDetail.value = null
        activeAppleAlbumId = null
        activeAppleArtistId = null
        _appleAlbumNavigation.value = null
        _appleArtistNavigation.value = null
        newestRequestId.incrementAndGet()
        searchSession = null
        searchPagingJob?.cancel()
        _searchLoadingMore.value = false
        suggestPipelineJob?.cancel()
        typeaheadPipelineJob?.cancel()
        suggestPipelineJob = null
        typeaheadPipelineJob = null
        // collectLatest uses this blank request to cancel an outstanding YT call
        // without sending another query to YouTube.
        searchRequests.tryEmit(SearchRequest("", _filter.value, newestRequestId.get()))
        suggestRequests.tryEmit("")
        addonSearchJob?.cancel()
        serverSearchJob?.cancel()
        _serverResults.value = null
        canonicalSearchJob?.cancel()
        canonicalTypeaheadJob?.cancel()
        resetCanonicalSearchPagination()
        canonicalBrowseJob?.cancel()
        canonicalPagingJob?.cancel()
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        _canonicalResults.value = null
        _addonResults.value = null
        clearCanonicalCatalogNavigation()
    }

    private fun switchSearchSource(
        source: SearchSource,
        rerunCurrentQuery: Boolean = true,
        force: Boolean = false,
    ) {
        if (_searchSource.value == source && !force) return
        val wasSubmitted = searchSubmitted
        searchSubmitted = false
        _searchCommitted.value = false
        _searchSource.value = source
        if (source == SearchSource.CANONICAL &&
            _filter.value !in setOf(
                SearchFilter.ALL, SearchFilter.SONGS,
                SearchFilter.ALBUMS, SearchFilter.ARTISTS,
            )
        ) _filter.value = SearchFilter.ALL
        cancelSearchSourceRequests()
        _results.value = null
        _searchScrollReset.value += 1
        when (source) {
            SearchSource.LIBRARY -> loadLibrarySongs()
            SearchSource.YOUTUBE,
            SearchSource.ADDONS,
            SearchSource.CANONICAL -> if (rerunCurrentQuery && wasSubmitted && _query.value.isNotBlank()) submitSearch()
        }
        if (source == SearchSource.YOUTUBE) {
            suggestPipelineJob = startSuggestPipeline()
            typeaheadPipelineJob = startTypeaheadMediaPipeline()
        }
    }

    private fun showCanonicalCatalogEntry(entry: CanonicalCatalogSearchRow) {
        val lease = canonicalMusicBrainzDetailLease(ProviderRuntime.gateOrNull())
        if (lease == null) {
            clearCanonicalCatalogNavigation()
            _detailStack.update { pages ->
                pages.filterNot { it.browseId.startsWith("catalog:") }
            }
            return
        }
        val startedNanos = System.nanoTime()
        canonicalGroupCardArtworkJob?.cancel()
        _canonicalGroupCardApplePromotions.value = emptyMap()
        canonicalAppleArtworkJob?.cancel()
        _canonicalAppleArtworkPromotion.value = null
        canonicalDetailCoverJob?.cancel()
        canonicalBrowseJob?.cancel()
        canonicalPagingJob?.cancel()
        _canonicalLoadingMore.value = false
        _canonicalDetail.value = UiState.Loading
        _searchScrollReset.value += 1
        val browseJob = viewModelScope.launch {
            // CAA cache entries belong to the retired artwork authority.
            // A previously persisted Front must not re-enter the public
            // Album/EP/Single header while Apple proof is still loading.
            val initialArtwork = canonicalPublicWithoutLegacyArchiveArtwork(
                entry.artworkUri,
            )
            // Reopening an already browsed artist should paint persisted
            // metadata and verified Front-v4 artwork immediately. A slow
            // MusicBrainz browse refreshes this page later; it must not hold
            // the old, valid Room catalog behind a network loading spinner.
            if (entry.kind == CanonicalSearchKind.ARTIST) {
                val saved = try {
                    withContext(Dispatchers.IO) {
                        MusicBrainzCatalogIndex(CanonicalCatalogDatabase.get(
                            getApplication<Application>(),
                        )).cachedArtistGroups(entry.musicBrainzId)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { emptyList() }
                if (saved.isNotEmpty() && lease.isCurrent() &&
                    _searchSource.value == SearchSource.CANONICAL &&
                    canonicalPath.lastOrNull() == entry
                ) {
                    val cachedRows = saved.map { hit -> CanonicalCatalogSearchRow(
                        hit.musicBrainzId, CanonicalSearchKind.RELEASE_GROUP, hit.title,
                        hit.artistDisplay?.takeUnless { it.equals("Other", true) },
                        releaseDate = hit.firstReleaseDate,
                        releaseKind = hit.primaryType?.takeUnless { it.equals("Other", true) },
                        secondaryTypes = hit.secondaryTypes,
                        artworkUri = canonicalPublicWithoutLegacyArchiveArtwork(
                            hit.artworkUri,
                        ),
                        fromOfflineCache = true,
                    ) }
                    val preview = CanonicalCatalogDetailPage(
                        entry.title, "Saved release groups · refreshing",
                        cachedRows,
                    )
                    _canonicalDetail.value = UiState.Success(preview)
                    val nativeId = canonicalNativeBrowseId(entry)
                    _detailStack.update { stack ->
                        stack.map { page ->
                            if (page.browseId != nativeId) page else page.copy(
                                songs = UiState.Success(emptyList()),
                                sections = canonicalNativeSections(
                                    parentKind = CanonicalSearchKind.ARTIST,
                                    rows = cachedRows,
                                    heading = getApplication<Application>().getString(
                                        R.string.shelf_new_albums_singles,
                                    ),
                                    albumsHeading = getApplication<Application>().getString(
                                        R.string.albums,
                                    ),
                                    singlesHeading = getApplication<Application>().getString(
                                        R.string.canonical_singles_eps,
                                    ),
                                ),
                            )
                        }
                    }
                }
            }
            // A specific MusicBrainz Release is an exact edition identity:
            // its previously persisted Track rows can paint immediately,
            // while lookupRelease refreshes in the network branch below.
            if (entry.kind == CanonicalSearchKind.RELEASE) {
                val cachedReleasePreview = try {
                    withContext(Dispatchers.IO) {
                        val db = CanonicalCatalogDatabase.get(getApplication<Application>())
                        val detail = canonicalMatchingCachedRelease(
                            entry.musicBrainzId,
                            MusicBrainzCatalogIndex(db).cachedRelease(entry.musicBrainzId),
                        )
                        detail?.let { cached ->
                            val assets = db.catalogDao().musicBrainzRecordingMbidsWithAssets(
                                cached.tracks.map { it.recordingMbid },
                            ).toSet()
                            CanonicalCatalogDetailPage(
                                title = cached.title,
                                summary = "Saved release · refreshing",
                                artworkUri = initialArtwork,
                                rows = canonicalReleaseTracksWithArtwork(
                                    cached.tracks.map { track ->
                                        CanonicalCatalogSearchRow(
                                            musicBrainzId = track.recordingMbid,
                                            kind = CanonicalSearchKind.RECORDING,
                                            title = track.title,
                                            subtitle = track.artistDisplay ?: cached.artistDisplay,
                                            hasCatalogedAsset = track.recordingMbid in assets,
                                            fromOfflineCache = true,
                                            trackMbid = track.trackMbid,
                                            durationMs = track.durationMs,
                                        )
                                    },
                                    initialArtwork,
                                ),
                            )
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                if (cachedReleasePreview != null && lease.isCurrent() &&
                    _searchSource.value == SearchSource.CANONICAL &&
                    canonicalPath.lastOrNull() == entry
                ) {
                    _canonicalDetail.value = UiState.Success(cachedReleasePreview)
                    val pageId = canonicalNativeBrowseId(entry)
                    _detailStack.update { pages -> pages.map { page ->
                        if (page.browseId != pageId) page else page.copy(
                            title = cachedReleasePreview.title,
                            thumbnailUrl = cachedReleasePreview.artworkUri ?: page.thumbnailUrl,
                            songs = UiState.Success(emptyList()),
                            sections = canonicalNativeSections(
                                parentKind = entry.kind,
                                rows = cachedReleasePreview.rows,
                                heading = getApplication<Application>().getString(R.string.albums),
                            ),
                        )
                    } }
                }
            }
            var artistFirstPage: MusicBrainzCatalogPage<MusicBrainzReleaseGroupHit>? = null
            // Exact Release providing the Group page's displayed tracklist.
            // Never reuse Apple artwork from a different Release of that group.
            var displayedGroupReleaseMbid: String? = null
            // A directly opened Release also knows its own exact ReleaseGroup.
            // Use this relation for optional native "Outras versões" and
            // "Mais do artista" shelves, without guessing from title/artist.
            var displayedEditionGroupMbid: String? = null
            val output: UiState<CanonicalCatalogDetailPage> = when (entry.kind) {
                CanonicalSearchKind.ARTIST -> when (
                    // A single transient MB 503/rate-limit must not discard
                    // NewJeans (or any other verified artist) on first entry.
                    // Keep the same exact Artist MBID and bounded browse page.
                    val result = retryTransientArtistDiscography(
                        fetch = {
                            musicBrainzGraph.browseReleaseGroupsForArtist(
                                entry.musicBrainzId, limit = 75,
                            )
                        },
                    )
                ) {
                    is MusicBrainzCatalogGraphResult.Success -> {
                        artistFirstPage = result.value
                        val verifiedGroups = try {
                            withContext(Dispatchers.IO) {
                                val index = MusicBrainzCatalogIndex(CanonicalCatalogDatabase.get(
                                    getApplication<Application>(),
                                ))
                                index.persistArtistGroups(entry.musicBrainzId, result.value.items)
                                // Full offset-zero one-page browses need no
                                // continuation to prove a replacement set.
                                val snapshot = MusicBrainzArtistDiscographyPager
                                    .singlePageOutcome(result.value)
                                if (snapshot.reconciliationEligible) {
                                    index.reconcileVerifiedArtistGroups(entry.musicBrainzId, snapshot)
                                }
                                index.cachedArtistGroups(entry.musicBrainzId)
                                    .associateBy { it.musicBrainzId }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { emptyMap() }
                        UiState.Success(CanonicalCatalogDetailPage(entry.title,
                            "Release groups · showing ${result.value.items.size} of ${result.value.total}",
                            result.value.items.map { hit -> CanonicalCatalogSearchRow(
                                hit.musicBrainzId, CanonicalSearchKind.RELEASE_GROUP,
                                verifiedGroups[hit.musicBrainzId]?.title ?: hit.title,
                                hit.artistDisplay?.takeUnless { it.equals("Other", true) },
                                releaseDate = hit.firstReleaseDate,
                                releaseKind = hit.primaryType?.takeUnless { it.equals("Other", true) },
                                secondaryTypes = hit.secondaryTypes,
                                artistScopeMbid = entry.musicBrainzId,
                                artworkUri = canonicalPublicWithoutLegacyArchiveArtwork(
                                    verifiedGroups[hit.musicBrainzId]?.artworkUri,
                                ),
                            ) },
                            nextOffset = result.value.nextOffset,
                            totalCount = result.value.total,
                        ))
                    }
                    is MusicBrainzCatalogGraphResult.Failure -> {
                        val cached = try {
                            withContext(Dispatchers.IO) {
                                MusicBrainzCatalogIndex(
                                    CanonicalCatalogDatabase.get(getApplication<Application>()),
                                ).cachedArtistGroups(entry.musicBrainzId)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { emptyList() }
                        if (cached.isEmpty()) UiState.Error("Não foi possível carregar a discografia do artista. Tente novamente.")
                        else UiState.Success(CanonicalCatalogDetailPage(
                            title = entry.title,
                            summary = "Saved release groups · offline catalog",
                            rows = cached.map { hit -> CanonicalCatalogSearchRow(
                                hit.musicBrainzId, CanonicalSearchKind.RELEASE_GROUP,
                                hit.title, hit.artistDisplay?.takeUnless { it.equals("Other", true) },
                                releaseDate = hit.firstReleaseDate,
                                releaseKind = hit.primaryType?.takeUnless { it.equals("Other", true) },
                                secondaryTypes = hit.secondaryTypes,
                                artistScopeMbid = entry.musicBrainzId,
                                artworkUri = canonicalPublicWithoutLegacyArchiveArtwork(
                                    hit.artworkUri,
                                ),
                                fromOfflineCache = true,
                            ) },
                        ))
                    }
                }
                CanonicalSearchKind.RELEASE_GROUP -> {
                    // Revisits should paint an Official cached tracklist before
                    // paying for a new MB release browse and release detail.
                    // Only persisted exact ReleaseGroup → Official Release →
                    // Track relations qualify. The online branch below can
                    // refresh this preview without blocking the first paint.
                    val cachedPreview = try {
                        withContext(Dispatchers.IO) {
                            val db = CanonicalCatalogDatabase.get(getApplication<Application>())
                            val index = MusicBrainzCatalogIndex(db)
                            val editions = index.cachedGroupReleases(entry.musicBrainzId)
                            val detail = canonicalCachedOfficialGroupTracklist(
                                entry.musicBrainzId, entry.title, editions,
                                readRelease = { index.cachedRelease(it) },
                            )
                            detail?.let { cached ->
                                val assets = db.catalogDao().musicBrainzRecordingMbidsWithAssets(
                                    cached.tracks.map { it.recordingMbid },
                                ).toSet()
                                CanonicalCatalogDetailPage(
                                    title = canonicalOfficialGroupDisplayTitle(
                                        entry.title, editions,
                                    ),
                                    summary = null,
                                    artworkUri = initialArtwork.takeIf {
                                        canonicalEditorialReleaseType(entry) != null
                                    },
                                    rows = canonicalReleaseTracksWithArtwork(
                                        cached.tracks.map { track ->
                                            CanonicalCatalogSearchRow(
                                                musicBrainzId = track.recordingMbid,
                                                kind = CanonicalSearchKind.RECORDING,
                                                title = track.title,
                                                subtitle = track.artistDisplay ?: cached.artistDisplay,
                                                hasCatalogedAsset = track.recordingMbid in assets,
                                                fromOfflineCache = true,
                                                trackMbid = track.trackMbid,
                                                durationMs = track.durationMs,
                                            )
                                        },
                                        initialArtwork,
                                        inheritedFromGroup = true,
                                    ),
                                    editionRows = canonicalReleaseGroupEditionRows(
                                        entry.musicBrainzId, editions, cached.musicBrainzId,
                                    ),
                                )
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { null }
                    if (cachedPreview != null && lease.isCurrent() &&
                        _searchSource.value == SearchSource.CANONICAL &&
                        canonicalPath.lastOrNull() == entry
                    ) {
                        _canonicalDetail.value = UiState.Success(cachedPreview)
                        val nativeId = canonicalNativeBrowseId(entry)
                        _detailStack.update { pages -> pages.map { page ->
                            if (page.browseId != nativeId) page else page.copy(
                                title = cachedPreview.title,
                                thumbnailUrl = cachedPreview.artworkUri ?: page.thumbnailUrl,
                                songs = UiState.Success(emptyList()),
                                sections = canonicalNativeSections(
                                    parentKind = entry.kind,
                                    rows = cachedPreview.editionRows,
                                    heading = "Outras versões",
                                ),
                            )
                        } }
                    }
                    // Album / Single / EP tiles are *works*, not a demand that
                    // the listener choose among every national/digital edition.
                    // Resolve the best documented Release to its native tracklist
                    // without synthesizing a Song or discarding edition MBIDs.
                    val live = musicBrainzGraph.browseGroupReleases(
                        entry.musicBrainzId, limit = 75,
                    )
                    val versions = if (live is MusicBrainzCatalogGraphResult.Success) {
                        try {
                            withContext(Dispatchers.IO) {
                                MusicBrainzCatalogIndex(CanonicalCatalogDatabase.get(
                                    getApplication<Application>(),
                                )).persistGroupEditions(entry.musicBrainzId, live.value.items)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { }
                        live.value.items
                    } else try {
                        withContext(Dispatchers.IO) {
                            MusicBrainzCatalogIndex(
                                CanonicalCatalogDatabase.get(getApplication<Application>()),
                            ).cachedGroupReleases(entry.musicBrainzId)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { emptyList() }

                    // A failed group browse plus a valid local tracklist
                    // must not trigger up to four additional sequential
                    // lookupRelease network requests just to re-read Room.
                    val ranked = if (cachedPreview != null &&
                        live is MusicBrainzCatalogGraphResult.Failure
                    ) emptyList() else canonicalPreferredEditions(versions, entry.title)
                    val editorialTitle = canonicalOfficialGroupDisplayTitle(entry.title, versions)
                    var chosen: MusicBrainzCatalogReleaseDetail? = null
                    // Bounded retry: an MB edition can have no usable tracks,
                    // even when its Release Group is perfectly valid.
                    for (candidate in ranked.take(4)) {
                        val detail = musicBrainzGraph.lookupRelease(candidate.musicBrainzId)
                        if (detail is MusicBrainzCatalogGraphResult.Success &&
                            detail.value.groupMbid == entry.musicBrainzId &&
                            detail.value.tracks.isNotEmpty()
                        ) {
                            chosen = detail.value
                            break
                        }
                        val cached = try {
                            withContext(Dispatchers.IO) {
                                MusicBrainzCatalogIndex(
                                    CanonicalCatalogDatabase.get(getApplication<Application>()),
                                ).cachedRelease(candidate.musicBrainzId)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { null }
                        if (cached?.groupMbid == entry.musicBrainzId &&
                            cached.tracks.isNotEmpty()
                        ) {
                            chosen = cached
                            break
                        }
                    }
                    if (chosen == null) {
                        if (cachedPreview != null) UiState.Success(cachedPreview)
                        else UiState.Error(getApplication<Application>().getString(
                            R.string.canonical_discovery_cache_empty,
                        ))
                    } else {
                        val detail = chosen
                        val page = try {
                            withContext(Dispatchers.IO) {
                                val db = CanonicalCatalogDatabase.get(getApplication<Application>())
                                canonicalPersistedReleaseDetailPage(
                                    database = db,
                                    index = MusicBrainzCatalogIndex(db),
                                    incoming = detail,
                                    title = editorialTitle,
                                    summary = null,
                                    artworkUri = initialArtwork.takeIf {
                                        canonicalEditorialReleaseType(entry) != null
                                    },
                                    inheritedFromGroup = true,
                                    expectedGroupMbid = entry.musicBrainzId,
                                )
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { null }
                        // Publish tracks immediately; remote cover is a separate,
                        // cancellable decoration, never a tracklist prerequisite.
                        if (page != null) {
                            displayedGroupReleaseMbid = detail.musicBrainzId
                            UiState.Success(page.copy(
                                editionRows = canonicalReleaseGroupEditionRows(
                                    entry.musicBrainzId, versions, detail.musicBrainzId,
                                ),
                            ))
                        } else UiState.Error(getApplication<Application>().getString(
                            R.string.canonical_discovery_cache_empty,
                        ))
                    }
                }
                CanonicalSearchKind.RELEASE -> when (
                    val result = musicBrainzGraph.lookupRelease(entry.musicBrainzId)
                ) {
                    is MusicBrainzCatalogGraphResult.Success -> {
                        val details = result.value
                        displayedEditionGroupMbid = details.groupMbid
                        val page = try {
                            withContext(Dispatchers.IO) {
                                val db = CanonicalCatalogDatabase.get(getApplication<Application>())
                                canonicalPersistedReleaseDetailPage(
                                    database = db,
                                    index = MusicBrainzCatalogIndex(db),
                                    incoming = details,
                                    title = details.title,
                                    summary = listOfNotNull(details.country, details.releaseDate)
                                        .joinToString(" · "),
                                    artworkUri = entry.artworkUri,
                                    includeTrackPosition = true,
                                )
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        if (page != null) UiState.Success(page)
                        else canonicalVerifiedLiveReleaseDetailPage(
                            incoming = details,
                            artworkUri = entry.artworkUri,
                        )?.let { UiState.Success(it) }
                            ?: UiState.Error("Não foi possível carregar as faixas desta edição.")
                    }
                    is MusicBrainzCatalogGraphResult.Failure -> {
                        val cached = try {
                            withContext(Dispatchers.IO) {
                                val db = CanonicalCatalogDatabase.get(getApplication<Application>())
                                val detail = MusicBrainzCatalogIndex(db).cachedRelease(entry.musicBrainzId)
                                val available = detail?.let {
                                    db.catalogDao().musicBrainzRecordingMbidsWithAssets(
                                        it.tracks.map { track -> track.recordingMbid },
                                    ).toSet()
                                } ?: emptySet()
                                detail to available
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { null to emptySet<String>() }
                        val details = cached.first
                        displayedEditionGroupMbid = details?.groupMbid
                        if (details == null) UiState.Error("Não foi possível carregar as faixas desta edição.")
                        else UiState.Success(CanonicalCatalogDetailPage(
                            title = details.title,
                            summary = "Saved release · offline catalog",
                            artworkUri = entry.artworkUri,
                            rows = canonicalReleaseTracksWithArtwork(details.tracks.map { track -> CanonicalCatalogSearchRow(
                                musicBrainzId = track.recordingMbid,
                                kind = CanonicalSearchKind.RECORDING,
                                title = track.title,
                                subtitle = track.artistDisplay ?: details.artistDisplay,
                                hasCatalogedAsset = track.recordingMbid in cached.second,
                                fromOfflineCache = true,
                                trackMbid = track.trackMbid,
                                durationMs = track.durationMs,
                            ) }, entry.artworkUri),
                        ))
                    }
                }
                CanonicalSearchKind.RECORDING -> return@launch
            }
            if (lease.isCurrent() &&
                _searchSource.value == SearchSource.CANONICAL &&
                canonicalPath.lastOrNull() == entry
            ) {
                _canonicalDetail.value = output
                if (output is UiState.Success) {
                    recordCanonicalLoadTiming(
                        when (entry.kind) {
                            CanonicalSearchKind.ARTIST -> "artist_detail_ready"
                            CanonicalSearchKind.RELEASE -> "release_detail_ready"
                            CanonicalSearchKind.RELEASE_GROUP -> "group_detail_ready"
                            CanonicalSearchKind.RECORDING -> "recording_detail_ready"
                        },
                        startedNanos, output.data.rows.size,
                    )
                }
                val nativeId = canonicalNativeBrowseId(entry)
                _detailStack.value = _detailStack.value.map { page ->
                    if (page.browseId != nativeId) page else when (output) {
                        is UiState.Success -> page.copy(
                            title = output.data.title,
                            songs = UiState.Success(emptyList()),
                            sections = canonicalNativeSections(
                                parentKind = entry.kind,
                                rows = if (entry.kind == CanonicalSearchKind.RELEASE_GROUP)
                                    output.data.editionRows else output.data.rows,
                                heading = if (entry.kind == CanonicalSearchKind.RELEASE_GROUP)
                                    "Outras versões" else getApplication<Application>().getString(
                                    if (entry.kind == CanonicalSearchKind.ARTIST) R.string.shelf_new_albums_singles
                                    else R.string.albums,
                                ),
                                albumsHeading = getApplication<Application>().getString(R.string.albums),
                                singlesHeading = getApplication<Application>().getString(R.string.canonical_singles_eps),
                            ),
                            thumbnailUrl = output.data.artworkUri ?: page.thumbnailUrl,
                        )
                        is UiState.Error -> page.copy(songs = UiState.Error(output.message))
                        UiState.Loading -> page
                    }
                }
                // Publish the complete page before starting any competing
                // asynchronous image update, including an immediate cache hit.
                if (output is UiState.Success) {
                    if (entry.kind == CanonicalSearchKind.ARTIST) {
                        enrichCanonicalNativeDetailCovers(entry)
                    } else if (entry.kind == CanonicalSearchKind.RELEASE ||
                        entry.kind == CanonicalSearchKind.RELEASE_GROUP
                    ) {
                        enrichCanonicalNativeReleaseCover(entry, displayedGroupReleaseMbid)
                    }
                }
            }

            // Album first paint (tracks and any group editions) happened above.
            // Both exact editions and grouped works use the same native detail
            // shelves. Only a MusicBrainz-supplied group MBID permits related
            // edition/artist requests; titles cannot establish this relation.
            val albumGroupMbid = canonicalAlbumGroupMbid(
                entry.kind, entry.musicBrainzId, displayedEditionGroupMbid,
            )
            if (albumGroupMbid != null && output is UiState.Success &&
                lease.isCurrent() && _searchSource.value == SearchSource.CANONICAL &&
                canonicalPath.lastOrNull() == entry
            ) {
                // Direct edition pages previously stopped after tracks. The
                // same "Outras versões" native shelf used by ReleaseGroup
                // pages can be filled from an exact release-group browse.
                if (entry.kind == CanonicalSearchKind.RELEASE) {
                    val siblingBrowse = musicBrainzGraph.browseGroupReleases(
                        albumGroupMbid, limit = 75,
                    )
                    if (siblingBrowse is MusicBrainzCatalogGraphResult.Success &&
                        lease.isCurrent() && _searchSource.value == SearchSource.CANONICAL &&
                        canonicalPath.lastOrNull() == entry
                    ) {
                        val editions = canonicalReleaseGroupEditionRows(
                            albumGroupMbid, siblingBrowse.value.items, entry.musicBrainzId,
                        )
                        val nativeSections = canonicalNativeSections(
                            CanonicalSearchKind.RELEASE_GROUP, editions, "Outras versões",
                        )
                        if (nativeSections.isNotEmpty()) {
                            _canonicalDetail.update { state ->
                                if (state is UiState.Success)
                                    UiState.Success(state.data.copy(editionRows = editions))
                                else state
                            }
                            val nativeId = canonicalNativeBrowseId(entry)
                            _detailStack.update { pages -> pages.map { page ->
                                if (page.browseId != nativeId) page else page.copy(
                                    sections = page.sections + nativeSections,
                                )
                            } }
                        }
                    }
                }
                // Do not borrow the edition's display credit as proof of
                // group ownership: only a verified, single-artist Group credit
                // can authorize the scoped "Mais do artista" browse.
                var artistMbid = if (entry.kind == CanonicalSearchKind.RELEASE_GROUP)
                    entry.artistCreditMbids?.singleOrNull() ?: entry.artistScopeMbid
                    else null
                var artistName = if (entry.kind == CanonicalSearchKind.RELEASE_GROUP)
                    entry.subtitle?.takeIf { it.isNotBlank() && '·' !in it }
                    else null
                if (artistMbid == null) {
                    val sourceGroup = musicBrainzGraph.lookupReleaseGroup(albumGroupMbid)
                    if (sourceGroup is MusicBrainzCatalogGraphResult.Success) {
                        artistMbid = sourceGroup.value.artistCreditMbids?.singleOrNull()
                        artistName = sourceGroup.value.artistDisplay
                    }
                }
                val sourceArtist = artistMbid
                if (sourceArtist != null && lease.isCurrent() &&
                    _searchSource.value == SearchSource.CANONICAL &&
                    canonicalPath.lastOrNull() == entry
                ) {
                    val relatedBrowse = retryTransientArtistDiscography(
                        fetch = {
                            musicBrainzGraph.browseReleaseGroupsForArtist(
                                sourceArtist, limit = 45,
                            )
                        },
                    )
                    if (relatedBrowse is MusicBrainzCatalogGraphResult.Success) {
                        val related = canonicalAlbumArtistRelatedRows(
                            sourceArtist, albumGroupMbid, relatedBrowse.value.items,
                        )
                        val shelf = canonicalAlbumArtistRelatedShelf(related, artistName)
                        if (shelf != null && lease.isCurrent() &&
                            _searchSource.value == SearchSource.CANONICAL &&
                            canonicalPath.lastOrNull() == entry
                        ) {
                            _canonicalDetail.update { state ->
                                if (state is UiState.Success)
                                    UiState.Success(state.data.copy(artistRelatedRows = related))
                                else state
                            }
                            val nativeId = canonicalNativeBrowseId(entry)
                            _detailStack.update { pages -> pages.map { page ->
                                if (page.browseId != nativeId) page
                                else page.copy(sections = page.sections + shelf)
                            } }
                        }
                    }
                }
            }
            // Publish the first artist page immediately. Complete the next
            // four pages progressively, still respecting MusicBrainz's global
            // rate limiter and the same cancellation/navigation boundary.
            // The remaining real cursor stays available to the existing
            // "more" action for unusually large discographies.
            val first = artistFirstPage
            if (entry.kind == CanonicalSearchKind.ARTIST && first?.nextOffset != null &&
                lease.isCurrent() && _searchSource.value == SearchSource.CANONICAL &&
                canonicalPath.lastOrNull() == entry
            ) {
                _canonicalLoadingMore.value = true
                try {
                val completedArtistBrowse = MusicBrainzArtistDiscographyPager.collect(
                    first, maxAdditionalPages = 4,
                    fetch = { offset ->
                        musicBrainzGraph.browseReleaseGroupsForArtist(
                            entry.musicBrainzId, limit = 75, offset = offset)
                    },
                    onPage = { hits, next ->
                        val artworkById = try {
                            withContext(Dispatchers.IO) {
                                val idx = MusicBrainzCatalogIndex(
                                    CanonicalCatalogDatabase.get(getApplication<Application>()))
                                idx.persistArtistGroups(entry.musicBrainzId, hits)
                                idx.cachedArtistGroups(entry.musicBrainzId)
                                    .associate { it.musicBrainzId to it.artworkUri }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { emptyMap() }
                        if (lease.isCurrent() &&
                            _searchSource.value == SearchSource.CANONICAL &&
                            canonicalPath.lastOrNull() == entry
                        ) {
                            val current = (_canonicalDetail.value as? UiState.Success)?.data
                            if (current != null) {
                                val known = current.rows.associateBy { it.musicBrainzId }
                                val incoming = hits.map { hit ->
                                    val previous = known[hit.musicBrainzId]
                                    CanonicalCatalogSearchRow(
                                        hit.musicBrainzId, CanonicalSearchKind.RELEASE_GROUP,
                                        hit.title,
                                        hit.artistDisplay?.takeUnless { it.equals("Other", true) },
                                        releaseDate = hit.firstReleaseDate,
                                        releaseKind = hit.primaryType?.takeUnless {
                                            it.equals("Other", true)
                                        },
                                        secondaryTypes = hit.secondaryTypes,
                                        artistScopeMbid = entry.musicBrainzId,
                                        artworkUri = previous?.artworkUri ?:
                                            artworkById[hit.musicBrainzId],
                                    )
                                }
                                // Earlier pages may already have verified art
                                // and an edition-backed title. A continuation
                                // cannot discard them or reintroduce raw labels.
                                val rows = canonicalArtistContinuationRows(current.rows, incoming)
                                _canonicalDetail.value = UiState.Success(current.copy(
                                    rows = rows,
                                    nextOffset = next,
                                    summary = "Release groups · showing ${rows.size} of ${current.totalCount ?: rows.size}",
                                ))
                                val nativeId = canonicalNativeBrowseId(entry)
                                _detailStack.value = _detailStack.value.map { page ->
                                    if (page.browseId != nativeId) page else page.copy(
                                        sections = canonicalNativeSections(
                                            parentKind = CanonicalSearchKind.ARTIST,
                                            rows = rows,
                                            heading = getApplication<Application>().getString(
                                                R.string.shelf_new_albums_singles),
                                            albumsHeading = getApplication<Application>().getString(
                                                R.string.albums),
                                            singlesHeading = getApplication<Application>().getString(
                                                R.string.canonical_singles_eps),
                                        ),
                                    )
                                }
                            }
                        }
                    },
                )
                // Progressive pages only ADD evidence while loading. Prune
                // obsolete memberships once, after a complete contiguous
                // source snapshot, never after a partial page or HTTP 503.
                if (completedArtistBrowse.reconciliationEligible &&
                    lease.isCurrent() && _searchSource.value == SearchSource.CANONICAL &&
                    canonicalPath.lastOrNull() == entry
                ) {
                    try {
                        withContext(Dispatchers.IO) {
                            MusicBrainzCatalogIndex(CanonicalCatalogDatabase.get(
                                getApplication<Application>(),
                            )).reconcileVerifiedArtistGroups(
                                entry.musicBrainzId, completedArtistBrowse)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Preserve prior membership on any storage failure.
                    }
                }
                if (lease.isCurrent() &&
                    _searchSource.value == SearchSource.CANONICAL &&
                    canonicalPath.lastOrNull() == entry
                ) enrichCanonicalNativeDetailCovers(entry)
                } finally {
                    _canonicalLoadingMore.value = false
                }
            }
        }
        val unregister = lease.cancelJobOnRevoke(browseJob)
        browseJob.invokeOnCompletion { unregister() }
        canonicalBrowseJob = browseJob
    }

    /** The words typed into the Addons search before, newest first. */
    val addonSearchHistory: StateFlow<List<String>> = SearchHistory.addonRecent

    fun removeAddonSearch(query: String) = SearchHistory.removeAddonQuery(query)

    fun clearAddonSearchHistory() = SearchHistory.clearAddonQueries()

    /** Every track in the Local Music folder, read when the Library source is picked. */
    private val _librarySongs = MutableStateFlow<UiState<List<Song>>>(UiState.Loading)
    /** Exposes *unfiltered* local availability for the optional Local source tab. */
    val availableLocalSongs: StateFlow<UiState<List<Song>>> = _librarySongs.asStateFlow()

    /**
     * The Library source's answer for the current query: the Local Music
     * folder narrowed by the same match its own filter box uses, so the two
     * places never disagree about what is on the device. Null while the field
     * is empty — there is nothing asked yet.
     */
    val libraryResults: StateFlow<UiState<List<Song>>?> = combine(_librarySongs, _query) { state, query ->
        val term = query.trim()
        when {
            term.isEmpty() -> null
            state is UiState.Success -> UiState.Success(state.data.filter { it.matchesSearch(term) })
            else -> state
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // The search pipeline's own state. Declared here, above [init], because
    // that is where the collector is started from and a property declared
    // below it would still be null when it runs. See [startSearchPipeline].

    /**
     * Buffered so an emission is never lost to a collector that happens to be
     * mid-search, and [BufferOverflow.DROP_OLDEST] because when two arrive
     * together the later one is the one meant.
     */
    private val searchRequests = MutableSharedFlow<SearchRequest>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * The same arrangement as [searchRequests], for the typeahead — where the
     * drop policy earns its keep rather than just being safe: this one really
     * does take a keystroke each, and a fast typist's backlog should collapse
     * to the prefix they ended on instead of being worked through a letter at
     * a time.
     */
    private val suggestRequests = MutableSharedFlow<String>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val newestRequestId = AtomicLong(0L)

    /**
     * Results of recent searches, so a query searched before is answered
     * without asking again. That covers the two ways a query is repeated most:
     * a filter tab, which re-runs the same text against a different tab and
     * then usually goes back, and a term tapped out of the recent searches.
     *
     * Its other half is [prefixMatch], which is what the typeahead makes worth
     * keeping: picking "coldplay yellow" off a list is normally preceded by
     * having searched "coldplay", and those results are close enough to leave
     * up for the moment the narrower one takes rather than blanking the page
     * to a spinner.
     */
    private data class SearchCacheEntry(
        val rows: List<SearchResult>,
        val continuation: String?,
    )

    private data class SearchSession(
        val key: String,
        val requestId: Long,
        val filter: SearchFilter,
        val continuation: String?,
    )

    private val searchCache = LruCache<String, SearchCacheEntry>(SEARCH_CACHE_ENTRIES)
    private var searchSession: SearchSession? = null

    /** Synced lyrics for whatever is playing; null while unknown or absent. */
    private val _lyrics = MutableStateFlow<List<LyricLine>?>(null)
    val lyrics: StateFlow<List<LyricLine>?> = _lyrics.asStateFlow()

    /** Which of the four databases [lyrics] came from, for the panel's credit. */
    private val _lyricsSource = MutableStateFlow<LyricsSource?>(null)
    val lyricsSource: StateFlow<LyricsSource?> = _lyricsSource.asStateFlow()

    /**
     * Whether the lookup for the current track has finished. [lyrics] alone
     * can't tell "still looking" apart from "looked, found nothing" — both
     * are null — and the player needs that distinction to show "Lyrics not
     * available" only once it actually means that.
     */
    private val _lyricsChecked = MutableStateFlow(false)
    val lyricsChecked: StateFlow<Boolean> = _lyricsChecked.asStateFlow()

    private var lyricsJob: Job? = null
    private val manualLyricsJobs = mutableMapOf<LyricsSource, Job>()

    private val _lyricsProviderStates = MutableStateFlow(
        LyricsSource.entries.associateWith { LyricsProviderState.NOT_FETCHED },
    )
    val lyricsProviderStates: StateFlow<Map<LyricsSource, LyricsProviderState>> =
        _lyricsProviderStates.asStateFlow()

    /** Completed hits are retained for the playing track so choosing one is instant. */
    private val lyricsProviderResults = ConcurrentHashMap<LyricsSource, LyricsRepository.Result>()

    private data class LyricsRequest(
        val videoId: String,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val album: String?,
    )

    private var currentLyricsRequest: LyricsRequest? = null
    private var lyricsGeneration = 0L
    private var selectedLyricsSource: LyricsSource? = null

    /**
     * What the loaded lyrics are for. Both the track *and* the settings that
     * chose them, so switching a source on or off re-runs the lookup rather
     * than leaving the last answer sitting on a player that would now find a
     * different one.
     */
    private var lyricsFor: Triple<String, Set<LyricsSource>, Boolean>? = null

    /**
     * Called as the playing track changes; cheap no-op when already loaded.
     *
     * [localUri] is the file this track plays from when it is on the device,
     * and it is tried before the network: a downloaded track had its lyrics
     * fetched once already and written into its own file (see `LyricsTag`), so
     * asking the same servers again is a round trip to arrive at a string that
     * is on disk — and one that fails outright with the connection off, which
     * is what made a downloaded song show nothing offline.
     */
    fun loadLyrics(
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        localUri: String? = null,
        isAudioPreview: Boolean = false,
    ) {
        val sources = allowedCanonicalLyricsSources(
            requested = if (AppSettings.syncedLyrics.value) {
                AppSettings.lyricsSources.value
            } else {
                emptySet()
            },
            canonicalDiscovery = isCanonicalDiscoverySelected(),
            configs = SourceRegistry.configs.value,
        )
        val key = Triple(videoId, sources, isAudioPreview)
        if (lyricsFor == key) return
        // The duration lands a beat after the track, and a database match needs
        // it. Turned away here rather than inside the job below: claiming the
        // lookup first and giving it up asynchronously means the very re-trigger
        // that carries the duration can arrive while the claim still stands, be
        // dropped as a duplicate, and leave the track marked as being looked up
        // by nobody — which is what left a paused track loading for ever, since
        // pausing is when the duration is most likely to arrive a frame late.
        if (!isAudioPreview && localUri == null && durationMs <= 0L) return
        lyricsFor = key
        lyricsGeneration += 1
        val generation = lyricsGeneration
        // Preview playback does not expose lyrics or manual provider requests.
        currentLyricsRequest = if (isAudioPreview) null else LyricsRequest(videoId, title, artist, durationMs, album)
        selectedLyricsSource = null
        manualLyricsJobs.values.forEach(Job::cancel)
        manualLyricsJobs.clear()
        lyricsProviderResults.clear()
        _lyricsProviderStates.value =
            LyricsSource.entries.associateWith { LyricsProviderState.NOT_FETCHED }
        _lyrics.value = null
        _lyricsSource.value = null
        lyricsJob?.cancel()
        if (isAudioPreview) {
            _lyricsChecked.value = true
            return
        }
        if (sources.isEmpty() && localUri == null) {
            // No network provider remains permitted. Still try embedded
            // lyrics below when the exact local file is available.
            _lyricsChecked.value = true
            return
        }
        _lyricsChecked.value = false
        lyricsJob = viewModelScope.launch {
            // The file first, and without the duration gate below: a length is
            // only needed to *match* a track against a stranger's database, and
            // nothing is being matched here — these lyrics were written into
            // this exact file, for this exact recording.
            if (!isAudioPreview && localUri != null) {
                EmbeddedLyrics.forUri(getApplication(), localUri)?.let { embedded ->
                    if (generation != lyricsGeneration) return@launch
                    _lyrics.value = embedded
                    // No source to name: what the file records is the lyrics,
                    // not which of the eight services they came from months ago.
                    _lyricsSource.value = null
                    _lyricsChecked.value = true
                    return@launch
                }
            }
            if (sources.isEmpty()) {
                // Embedded lyrics were checked first. Neither the opted-out
                // YouTube endpoints nor any other provider should be called.
                _lyricsChecked.value = true
                return@launch
            }
            if (generation != lyricsGeneration) return@launch
            if (durationMs <= 0L) {
                lyricsFor = null
                return@launch
            }
            val found = LyricsRepository.lyrics(
                videoId, title, artist, durationMs, album,
                allowedCanonicalLyricsSources(
                    sources, isCanonicalDiscoverySelected(), SourceRegistry.configs.value,
                ),
                AppSettings.lyricsSourceOrder.value, AppSettings.prioritizeSyllableSync.value,
                onSourceStarted = { source -> providerStarted(generation, source) },
                onSourceResult = { source, result ->
                    providerFinished(generation, source, result)
                },
                onSourceCancelled = { source -> providerCancelled(generation, source) },
            )
            if (generation != lyricsGeneration) return@launch
            val selected = selectedLyricsSource?.let(lyricsProviderResults::get) ?: found
            _lyrics.value = selected?.lines
            _lyricsSource.value = selected?.source
            _lyricsChecked.value = true
        }
    }

    /**
     * Selects a provider from the player drawer. Completed hits are applied
     * from memory; misses are inert; only an untouched provider goes online.
     */
    fun selectLyricsProvider(source: LyricsSource) {
        // The manual picker must not bypass the automatic provider filter.
        if (source !in allowedCanonicalLyricsSources(
                setOf(source), isCanonicalDiscoverySelected(), SourceRegistry.configs.value,
            )
        ) return
        val request = currentLyricsRequest ?: return
        when (_lyricsProviderStates.value[source]) {
            LyricsProviderState.FOUND -> {
                selectedLyricsSource = source
                lyricsProviderResults[source]?.let(::showLyricsResult)
            }
            LyricsProviderState.FETCHING -> {
                // Apply it as soon as the already-running automatic attempt completes.
                selectedLyricsSource = source
            }
            LyricsProviderState.NOT_FETCHED, null -> {
                selectedLyricsSource = source
                fetchLyricsProvider(request, lyricsGeneration, source)
            }
            LyricsProviderState.NOT_FOUND -> Unit
        }
    }

    private fun fetchLyricsProvider(
        request: LyricsRequest,
        generation: Long,
        source: LyricsSource,
    ) {
        if (source !in allowedCanonicalLyricsSources(
                setOf(source), isCanonicalDiscoverySelected(), SourceRegistry.configs.value,
            )
        ) return
        if (manualLyricsJobs[source]?.isActive == true) return
        manualLyricsJobs[source] = viewModelScope.launch {
            // Recheck inside the launched job in case opt-out raced dispatch.
            val permitted = allowedCanonicalLyricsSources(
                setOf(source), isCanonicalDiscoverySelected(), SourceRegistry.configs.value,
            )
            if (source !in permitted) return@launch
            LyricsRepository.lyrics(
                videoId = request.videoId,
                title = request.title,
                artist = request.artist,
                durationMs = request.durationMs,
                album = request.album,
                sources = permitted,
                order = listOf(source),
                prioritizeSyllableSync = false,
                onSourceStarted = { provider -> providerStarted(generation, provider) },
                onSourceResult = { provider, result ->
                    providerFinished(generation, provider, result)
                },
                onSourceCancelled = { provider -> providerCancelled(generation, provider) },
            )
        }
    }

    private fun providerStarted(generation: Long, source: LyricsSource) {
        if (generation != lyricsGeneration) return
        _lyricsProviderStates.update { it + (source to LyricsProviderState.FETCHING) }
    }

    private fun providerFinished(
        generation: Long,
        source: LyricsSource,
        result: LyricsRepository.Result?,
    ) {
        if (generation != lyricsGeneration) return
        if (result == null) {
            _lyricsProviderStates.update { it + (source to LyricsProviderState.NOT_FOUND) }
            return
        }
        lyricsProviderResults[source] = result
        _lyricsProviderStates.update { it + (source to LyricsProviderState.FOUND) }
        if (selectedLyricsSource == source) showLyricsResult(result)
    }

    private fun providerCancelled(generation: Long, source: LyricsSource) {
        if (generation != lyricsGeneration) return
        _lyricsProviderStates.update { states ->
            if (states[source] == LyricsProviderState.FETCHING) {
                states + (source to LyricsProviderState.NOT_FETCHED)
            } else {
                states
            }
        }
        // A tap may have selected a provider while the priority race was still
        // using it. If that race then cancels the loser, honour the tap with a
        // dedicated request instead of leaving the row stuck at "Fetching".
        if (selectedLyricsSource == source) {
            currentLyricsRequest?.let { fetchLyricsProvider(it, generation, source) }
        }
    }

    private fun showLyricsResult(result: LyricsRepository.Result) {
        _lyrics.value = result.lines
        _lyricsSource.value = result.source
        _lyricsChecked.value = true
    }

    private val _account = MutableStateFlow<Account?>(null)
    val account: StateFlow<Account?> = _account.asStateFlow()
    private var accountLoadJob: Job? = null

    private val _history = MutableStateFlow<UiState<List<Song>>>(UiState.Loading)
    val history: StateFlow<UiState<List<Song>>> = _history.asStateFlow()
    private var historyLoadJob: Job? = null
    private var historyStateBeforeLoad: UiState<List<Song>>? = null

    private val _library = MutableStateFlow<UiState<LibraryPage>>(UiState.Loading)
    val library: StateFlow<UiState<LibraryPage>> = _library.asStateFlow()
    private var libraryLoadJob: Job? = null
    private var libraryRefreshJob: Job? = null
    private var libraryStateBeforeLoad: UiState<LibraryPage>? = null
    private var libraryStale = false

    enum class Feed { HOME, EXPLORE, LIBRARY }

    private val _refreshing = MutableStateFlow(emptySet<Feed>())
    val refreshing: StateFlow<Set<Feed>> = _refreshing.asStateFlow()

    /**
     * Album / artist / playlist pages, as a stack — opening an artist from an
     * album page and pressing back returns to the album, not to search.
     */
    private val _detailStack = MutableStateFlow<List<DetailPage>>(emptyList())
    val detailStack: StateFlow<List<DetailPage>> = _detailStack.asStateFlow()

    /** UI-side continuation fetches that can be handed to the playback service. */

    private val _releaseLibrary = MutableStateFlow<Map<String, LibraryState>>(emptyMap())

    /**
     * Library state of releases that are only a card on some page — the artist
     * page's top release — keyed by browse id. They have no page of their own on
     * the stack to carry it, so it is read off the release and kept here.
     */
    val releaseLibrary: StateFlow<Map<String, LibraryState>> = _releaseLibrary.asStateFlow()

    /** Historical YouTube release state is archived, never re-fetched. */
    fun loadReleaseLibrary(@Suppress("UNUSED_PARAMETER") browseId: String) = Unit

    /** Saving a retired provider release cannot fabricate a catalog relationship. */
    fun toggleReleaseLibrary(@Suppress("UNUSED_PARAMETER") browseId: String) = Unit

    /** Set once per launch if GitHub has a release newer than this build. */
    val updateAvailable: StateFlow<AppUpdateChecker.UpdateInfo?> = AppUpdateChecker.available

    // ---- Ratings, library and playlists -------------------------------------

    /**
     * Ratings this session has set, which win over whatever the library feed
     * last said.
     *
     * Kept apart from the library rather than folded into it because the two
     * answer different questions: Liked Music is what YouTube knew when the
     * page was fetched, and this is what the user has done since. Layering
     * them ([likeStatuses]) means a tap shows immediately without the library
     * having to be re-fetched, and a later refresh can't undo it.
     */
    /** Every rating known for this account: the library's, then this session's. */
    val likeStatuses: StateFlow<Map<String, LikeStatus>> =
        combine(_library, LikeState.overrides) { library, overrides ->
            val liked = (library as? UiState.Success)?.data?.likedSongs
                ?.associate { it.videoId to LikeStatus.LIKE }
                .orEmpty()
            liked + overrides
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    fun likeStatusOf(videoId: String): LikeStatus =
        likeStatuses.value[videoId] ?: LikeStatus.INDIFFERENT

    /** YouTube thumbs are archival state, never converted into native ratings. */
    fun setLike(
        @Suppress("UNUSED_PARAMETER") videoId: String,
        @Suppress("UNUSED_PARAMETER") status: LikeStatus,
    ) = Unit

    /** The heart: liked becomes neutral, anything else becomes liked. */
    fun toggleLike(videoId: String) = setLike(
        videoId,
        if (likeStatusOf(videoId) == LikeStatus.LIKE) LikeStatus.INDIFFERENT else LikeStatus.LIKE,
    )

    /** As [toggleLike], for the thumb-down. */
    fun toggleDislike(videoId: String): LikeStatus? {
        if (!requireSignIn()) return null
        val previous = likeStatusOf(videoId)
        setLike(
            videoId,
            if (previous == LikeStatus.DISLIKE) {
                LikeStatus.INDIFFERENT
            } else {
                LikeStatus.DISLIKE
            },
        )
        return previous
    }

    /** Retired provider follows/saves are not canonical pins. */
    fun toggleLibrary(@Suppress("UNUSED_PARAMETER") browseId: String) = Unit

    /** Native artist ratings belong to the canonical artist route. */
    fun toggleSubscription(@Suppress("UNUSED_PARAMETER") browseId: String) = Unit

    /**
     * The open track menu's account state, or null while it is still being
     * fetched. Only one menu can be open at a time, so one slot is enough.
     */
    private val _songMenu = MutableStateFlow<SongMenu?>(null)
    val songMenu: StateFlow<SongMenu?> = _songMenu.asStateFlow()

    private var songMenuJob: Job? = null

    /** In-flight liked-library continuation sync — see [syncLikedMusic]. */
    private var likedSyncJob: Job? = null

    /** Historical provider-only menu tokens are not fetched from YouTube. */
    fun loadSongMenu(@Suppress("UNUSED_PARAMETER") videoId: String?) {
        songMenuJob?.cancel()
        _songMenu.value = null
    }

    /** The account's own playlists, for the picker and the library tab. */
    private val _playlists = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val playlists: StateFlow<List<UserPlaylist>> = _playlists.asStateFlow()

    private val _playlistsLoading = MutableStateFlow(false)
    val playlistsLoading: StateFlow<Boolean> = _playlistsLoading.asStateFlow()
    private var playlistsLoadJob: Job? = null

    /**
     * Retired account playlists remain archival. Canonical and historical
     * local playlists have their own persistent store and unified detail route.
     */
    fun loadPlaylists() {
        playlistsLoadJob?.cancel()
        _playlistsLoading.value = false
    }

    /** A retired online account playlist cannot be edited through YouTube. */
    fun addToPlaylists(
        playlists: List<UserPlaylist>,
        @Suppress("UNUSED_PARAMETER") song: Song,
        onResult: (added: Int, alreadyThere: Int, failed: Int) -> Unit = { _, _, _ -> },
    ) {
        onResult(0, 0, playlists.size)
    }

    /** New playlists are local, even when an archived Google login exists. */
    fun createPlaylist(
        title: String,
        @Suppress("UNUSED_PARAMETER") privacy: PlaylistPrivacy,
        song: Song? = null,
        onResult: (Boolean) -> Unit = {},
    ) {
        val name = title.trim().ifBlank { text(R.string.new_playlist) }
        viewModelScope.launch {
            val saved = try {
                com.music.aria.data.spotify.LocalPlaylistStore.savePlaylist(name, listOfNotNull(song))
                true
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            onResult(saved)
        }
    }

    /**
     * Preserve historical IDs and ordering in LocalPlaylistStore. Never send
     * an API request to an account whose music backend was removed.
     */
    fun createPlaylistWithVideoIds(
        title: String,
        @Suppress("UNUSED_PARAMETER") privacy: PlaylistPrivacy,
        @Suppress("UNUSED_PARAMETER") videoIds: List<String>,
        songs: List<Song> = emptyList(),
        onResult: ((browseId: String?, title: String, savedLocally: Boolean) -> Unit)? = null,
    ) {
        val name = title.trim().ifBlank { text(R.string.new_playlist) }
        viewModelScope.launch {
            val local = com.music.aria.data.spotify.LocalPlaylistStore.savePlaylist(name, songs)
            onResult?.invoke(local.browseId, local.title, true)
        }
    }

    /** Historical online playlist edits require a provider that no longer exists. */
    fun removeFromPlaylist(
        @Suppress("UNUSED_PARAMETER") browseId: String,
        @Suppress("UNUSED_PARAMETER") song: Song,
    ) = Unit

    fun addSuggestedSong(
        @Suppress("UNUSED_PARAMETER") browseId: String,
        @Suppress("UNUSED_PARAMETER") song: Song,
    ) = Unit

    fun renamePlaylist(
        @Suppress("UNUSED_PARAMETER") playlist: UserPlaylist,
        @Suppress("UNUSED_PARAMETER") title: String,
    ) = Unit

    fun loadPlaylistEntries(
        @Suppress("UNUSED_PARAMETER") playlist: UserPlaylist,
        onResult: (Result<List<Song>>) -> Unit,
    ) {
        onResult(Result.failure(UnsupportedOperationException("Retired online playlist")))
    }

    fun reorderPlaylist(
        @Suppress("UNUSED_PARAMETER") playlist: UserPlaylist,
        @Suppress("UNUSED_PARAMETER") original: List<Song>,
        @Suppress("UNUSED_PARAMETER") reordered: List<Song>,
        onResult: (Boolean) -> Unit = {},
    ) { onResult(false) }

    fun deletePlaylist(@Suppress("UNUSED_PARAMETER") playlist: UserPlaylist) = Unit

    fun editablePlaylist(@Suppress("UNUSED_PARAMETER") browseId: String?): UserPlaylist? = null

    private val _playlistOwned = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val playlistOwned: StateFlow<Map<String, Boolean>> = _playlistOwned.asStateFlow()

    fun resolvePlaylistOwnership(@Suppress("UNUSED_PARAMETER") browseId: String?) = Unit

    /** True only when a locally verified or archived response supplies ownership. */
    private fun setPlaylistOwned(browseId: String, owned: Boolean) {
        _playlistOwned.value = _playlistOwned.value + (browseId to owned)
    }

    private fun requireSignIn(): Boolean = _signedIn.value

    /** Call when the library tab becomes visible. */
    fun onLibraryShown() {
        loadPlaylists()
        if (!isYouTubeSourceEnabled(SourceRegistry.configs.value)) {
            if (_library.value is UiState.Loading) {
                _library.value = UiState.Error(text(R.string.legacy_library_youtube_disabled))
            }
            return
        }
        if (_signedIn.value && _library.value is UiState.Loading && libraryLoadJob?.isActive != true) {
            loadLibrary()
            return
        }
        if (!libraryStale) return
        libraryStale = false
        if (_library.value is UiState.Success) refresh(Feed.LIBRARY)
    }

    private fun isCanonicalDiscoverySelected(): Boolean = shouldUseCanonicalDiscovery(
        explicitlyEnabled = AppSettings.canonicalDiscoveryEnabled.value,
        configs = SourceRegistry.configs.value,
    )

    /** Canonical opt-in is a metadata boundary even while playback YT remains enabled. */
    private fun canRunLegacyYoutubeCatalogLookup(): Boolean =
        shouldRunLegacyYoutubeVersionLookup(
            canonicalMode = isCanonicalDiscoverySelected(),
            configs = SourceRegistry.configs.value,
        )

    private fun legacyDiscoveryGate() = LegacyDiscoveryRequestGate(
        useCanonicalDiscovery = isCanonicalDiscoverySelected(),
    )

    /**
     * Fetch community popularity only for already known, canonically identified
     * recordings, and only when Explore actually requests it. Public popularity
     * never changes personal Em alta, MediaAsset availability, or ratings.
     */
    /**
     * Public ListenBrainz sitewide week chart. It is only an identity ranking;
     * rendering later intersects with actual MusicBrainz catalog rows.
     * Missing, expired and unavailable data never become invented trends.
     */
    /**
     * This is intentionally separate from the public community chart.
     * Only an enabled ListenBrainz account is consulted, and only MusicBrainz
     * independently verified recordings become metadata-only Explore cards.
     */
    fun loadCanonicalPersonalRecommendations() {
        val token = AppSettings.listenBrainzToken.value.takeIf {
            AppSettings.scrobblingAvailable && AppSettings.listenBrainzEnabled.value &&
                it.isNotBlank()
        }
        val account = token?.let(::canonicalRecommendationAccountKey)
        if (account != personalRecommendationAccountDigest) {
            personalRecommendationEpoch.next()
            personalRecommendationJob?.cancel()
            personalRecommendationJob = null
            _canonicalExplorePersonalRecommendations.value = CanonicalPersonalRecommendationState()
            personalRecommendationAccountDigest = account
            personalRecommendationRetryAtMs = 0L
        }
        if (token == null) return
        val now = System.currentTimeMillis()
        if (canonicalPersonalRecommendationIsFresh(
                _canonicalExplorePersonalRecommendations.value, now,
            ) || personalRecommendationJob?.isActive == true ||
            now < personalRecommendationRetryAtMs
        ) return

        val generation = personalRecommendationEpoch.next()
        personalRecommendationJob?.cancel()
        _canonicalExplorePersonalRecommendations.value = CanonicalPersonalRecommendationState()
        personalRecommendationJob = viewModelScope.launch(Dispatchers.IO) {
            val stillCurrent = {
                personalRecommendationEpoch.isCurrent(generation) &&
                    AppSettings.scrobblingAvailable &&
                    AppSettings.listenBrainzEnabled.value &&
                    AppSettings.listenBrainzToken.value == token
            }
            val response = try {
                personalRecommendationClient.recordings(token, count = 16)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ListenBrainzRecommendationFetchResult.Unavailable
            }
            if (!stillCurrent()) return@launch
            val success = response as? ListenBrainzRecommendationFetchResult.Success
            if (success == null) {
                personalRecommendationRetryAtMs = System.currentTimeMillis() + 15L * 60_000L
                return@launch
            }
            val verified = mutableMapOf<String, RecordingMetadataEnrichment>()
            val candidates = success.items.take(8)
            for (candidate in candidates) {
                currentCoroutineContext().ensureActive()
                if (!stillCurrent()) return@launch
                val id = candidate.recordingMbid
                val metadata = try {
                    artistTopMetadataMemo.lookup(id, requireOfficialAudio = false)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                if (metadata != null && metadata.musicBrainzId.equals(id, ignoreCase = true) && stillCurrent()) {
                    verified[id] = metadata
                    val rows = canonicalVerifiedPersonalRecommendationRows(candidates, verified)
                    if (stillCurrent()) {
                        _canonicalExplorePersonalRecommendations.value =
                            CanonicalPersonalRecommendationState(
                                accountDigest = account,
                                recordings = success.items,
                                verifiedRows = rows,
                                upstreamUpdatedSeconds = success.upstreamUpdatedSeconds,
                            )
                    }
                }
            }
            if (stillCurrent()) {
                val rows = canonicalVerifiedPersonalRecommendationRows(candidates, verified)
                _canonicalExplorePersonalRecommendations.value =
                    CanonicalPersonalRecommendationState(
                        accountDigest = account,
                        recordings = success.items,
                        verifiedRows = rows,
                        fetchedAtMs = success.fetchedAtMs.takeIf { rows.isNotEmpty() },
                        upstreamUpdatedSeconds = success.upstreamUpdatedSeconds,
                    )
                personalRecommendationRetryAtMs =
                    if (rows.isEmpty()) System.currentTimeMillis() + 15L * 60_000L else 0L
            }
        }
    }

    private fun clearCanonicalSitewide() {
        sitewideEpoch.invalidateAndNext()
        sitewideJob?.cancel()
        sitewideJob = null
        sitewideChartLease = null
        sitewideIdentityLease = null
        sitewideRetryAfterMs = 0L
        _canonicalExploreSitewide.value = CanonicalSitewideDiscoveryState()
    }

    internal fun currentWeeklyChartArtist(
        item: ShelfItem, cachedRows: List<CanonicalCatalogSearchRow>,
    ): CanonicalCatalogSearchRow? {
        val state = _canonicalExploreSitewide.value
        if (sitewideChartLease?.isCurrent() != true || sitewideIdentityLease?.isCurrent() != true) return null
        val shelf=canonicalHomeChartArtistsShelf(state,cachedRows,System.currentTimeMillis())
        if (shelf?.items?.none { it.browseId==item.browseId } != false) return null
        return (state.independentArtistRows+state.verifiedArtistRows+cachedRows).firstOrNull {
            it.kind==CanonicalSearchKind.ARTIST && canonicalNativeBrowseId(it)==item.browseId
        }
    }

    fun loadCanonicalExploreSitewide() {
        if (sitewideChartLease?.isCurrent() == false ||
            sitewideIdentityLease?.isCurrent() == false) clearCanonicalSitewide()
        val gate = ProviderRuntime.gateOrNull()
        val chartLease = ProviderReadLease.acquire(gate,
            listOf(ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ))
            ?: run { clearCanonicalSitewide(); return }
        val identityLease = ProviderReadLease.acquire(gate,
            listOf(ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ))
        val now = System.currentTimeMillis()
        val previous = _canonicalExploreSitewide.value
        val indexed = canonicalPublicPopularityCandidates(
            (canonicalDiscoveryCatalog.value as? UiState.Success)?.data.orEmpty(),
            limit = 100,
        ).toSet()
        val hasVerifiedRows = previous.verifiedRows.isNotEmpty() ||
            previous.recordings.any { it.recordingMbid in indexed }
        val newlyAvailableIdentity = identityLease != null && sitewideIdentityLease == null
        val artistsFresh = identityLease == null ||
            (previous.independentArtists?.isFresh(now) == true && previous.independentArtistRows.isNotEmpty())
        if (!newlyAvailableIdentity && ((canonicalSitewideDiscoveryIsFresh(previous, now) && hasVerifiedRows && artistsFresh) ||
            sitewideJob?.isActive == true || now < sitewideRetryAfterMs)
        ) return
        val generation = sitewideEpoch.next()
        sitewideJob?.cancel()
        sitewideChartLease = chartLease
        sitewideIdentityLease = identityLease
        _canonicalExploreSitewide.value = CanonicalSitewideDiscoveryState()
        sitewideJob = viewModelScope.launch(Dispatchers.IO) {
            fun current() = chartLease.isCurrent() && sitewideEpoch.isCurrent(generation)
            fun identityCurrent() = current() && identityLease?.isCurrent() == true
            if (identityCurrent()) launch {
                val chart=try { listenBrainzPopularityClient.weeklySitewideArtists() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                val freshChart=chart?.takeIf { it.isFresh(System.currentTimeMillis()) } ?: return@launch
                val rows=scanCanonicalWeeklyArtists(freshChart,::identityCurrent) { mbid ->
                    (artistTopMetadataProvider.lookupArtist(mbid) as? MetadataLookupResult.Success)?.value
                }
                if (identityCurrent()) _canonicalExploreSitewide.update {
                    it.copy(independentArtists=freshChart,independentArtistRows=rows)
                }
            }
            val response = try {
                listenBrainzPopularityClient.homeSitewideRecordings(count = 25).selected
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ListenBrainzSitewideFetchResult.Unavailable
            }
            if (!current()) return@launch
            val success = response as? ListenBrainzSitewideFetchResult.Success
            if (success == null) {
                sitewideRetryAfterMs = System.currentTimeMillis() + 5L * 60_000L
                return@launch
            }
            sitewideRetryAfterMs = 0L
            val snapshot = CanonicalSitewideDiscoveryState(
                range = success.range,
                recordings = success.recordings,
                fetchedAtMs = success.fetchedAtMs,
                upstreamUpdatedAtSeconds = success.lastUpdatedSeconds,
            )
            _canonicalExploreSitewide.update { snapshot.copy(
                independentArtists=it.independentArtists,independentArtistRows=it.independentArtistRows) }
            // If ListenBrainz's own snapshot is undated or too old, never
            // spend MusicBrainz requests or advertise it as a weekly chart.
            if (!canonicalSitewideDiscoveryIsFresh(snapshot, System.currentTimeMillis())) {
                // The public client uses a short negative TTL for undated
                // or outdated charts. Retry at that boundary, not an hour later.
                sitewideRetryAfterMs = System.currentTimeMillis() + 15L * 60_000L
                return@launch
            }
            // Existing catalog rows already carry MusicBrainz identity; only
            // missing top entries need independent direct MB recording reads.
            val catalogRows = (canonicalDiscoveryCatalog.value as? UiState.Success)?.data.orEmpty()
            val inCatalog = canonicalPublicPopularityCandidates(catalogRows, limit = 100).toSet()
            val knownArtwork = canonicalSitewideKnownArtworkIds(catalogRows)
            if (!identityCurrent()) return@launch
            val scan = scanCanonicalSitewideMetadata(
                success.recordings, knownArtwork, stillCurrent = ::identityCurrent,
                lookup = { mbid ->
                    // Share exact recording evidence, not a different provider's
                    // artwork authorization. A basic cached row cannot prove an edition.
                    artistTopMetadataMemo.lookup(mbid, requireOfficialAudio = true,
                        allowBasicFallback = true).takeIf { identityCurrent() }
                },
                onProgress = { verified ->
                    if (identityCurrent()) {
                        _canonicalExploreSitewide.update { it.copy(
                            verifiedRows = canonicalVerifiedSitewideRows(success.recordings, verified),
                            verifiedArtistRows = canonicalVerifiedSitewideArtistRows(success.recordings, verified),
                        ) }
                    }
                },
            )
            if (current() &&
                canonicalVerifiedSitewideRows(success.recordings, scan.verified).isEmpty() &&
                success.recordings.none { it.recordingMbid in inCatalog }
            ) {
                // Don't hide a chart for a full 6-hour TTL merely because
                // MusicBrainz verification temporarily failed at startup.
                sitewideRetryAfterMs = System.currentTimeMillis() + 15L * 60_000L
                _canonicalExploreSitewide.update { it.copy(fetchedAtMs = null) }
            }
        }.also { job ->
            val unregisterChart = chartLease.cancelJobOnRevoke(job)
            val unregisterIdentity = identityLease?.cancelJobOnRevoke(job)
            job.invokeOnCompletion { unregisterChart(); unregisterIdentity?.invoke() }
        }
    }

    fun loadCanonicalExplorePublicPopularity(rows: List<CanonicalCatalogSearchRow>) {
        val ids = canonicalPublicPopularityCandidates(rows)
        val previous = explorePublicPopularityFreshBatch
        if (canonicalPublicPopularityCacheIsFresh(
                requested = ids, previous = previous?.first,
                fetchedAtMs = previous?.second, nowMs = System.currentTimeMillis(),
            ) || (ids.isNotEmpty() && ids == explorePublicPopularityLoadingBatch &&
                explorePublicPopularityJob?.isActive == true)
        ) return
        val generation = explorePublicPopularityEpoch.next()
        explorePublicPopularityJob?.cancel()
        explorePublicPopularityLoadingBatch = if (ids.isEmpty()) null else ids
        if (ids.isEmpty()) {
            explorePublicPopularityFreshBatch = null
            _canonicalExplorePublicPopularity.value = emptyList()
            return
        }
        // A changed MBID set invalidates previous ranks. For the exact same,
        // fresh batch the fast path above retains UI and avoids repeated calls.
        _canonicalExplorePublicPopularity.value = emptyList()
        explorePublicPopularityJob = viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                listenBrainzPopularityClient.recordingPopularity(ids)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ListenBrainzPopularityFetchResult.Unavailable
            }
            if (explorePublicPopularityEpoch.isCurrent(generation)) {
                val success = result as? ListenBrainzPopularityFetchResult.Success
                explorePublicPopularityFreshBatch =
                    success?.let { ids to it.fetchedAtMs }
                explorePublicPopularityLoadingBatch = null
                _canonicalExplorePublicPopularity.value = success?.observations.orEmpty()
            }
        }
    }

    /**
     * Only a canonical artist detail requests these public rankings. ListenBrainz
     * establishes the ordering; the existing MusicBrainz client must independently
     * prove both recording identity and artist credit before a row becomes visible.
     * No listen is submitted and no MediaAsset or playback identity is generated.
     */
    fun loadCanonicalArtistPublicTop(artistMbid: String?) {
        val id = artistMbid?.lowercase(Locale.ROOT)?.takeIf {
            Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
                .matches(it)
        }
        val access = currentArtistPublicTopAccess()
        if (id != null && _canonicalArtistPublicTop.value.access == access && (
            canonicalArtistPublicTopIsFresh(
                id, _canonicalArtistPublicTop.value, System.currentTimeMillis(),
            ) || (_canonicalArtistPublicTop.value.artistMbid == id &&
                artistPublicTopJob?.isActive == true)
        )) return
        val generation = artistPublicTopEpoch.next()
        artistPublicTopJob?.cancel()
        _canonicalArtistPublicTop.value = CanonicalArtistPublicTopState(artistMbid = id, access = access)
        if (id == null || access.editorial == null) return
        fun accessCurrent() = currentArtistPublicTopAccess() == access
        val trace = CatalogDecisionTrace.begin(
            BuiltInProviderKeys.MUSICBRAINZ, null, "artist_public_top", id,
        )
        artistPublicTopJob = viewModelScope.launch(Dispatchers.IO) {
            CatalogDecisionTrace.within(trace) {
            val startedNanos = System.nanoTime()
            var firstVerifiedPublished = false
            trace?.event("artist_top", "started", counts = mapOf(
                "chartAuthorized" to if (access.chart != null) 1 else 0,
                "editorialAuthorized" to if (access.editorial != null) 1 else 0,
            ))
            val popularity = if (access.chart == null) ListenBrainzArtistTopFetchResult.Unavailable else try {
                listenBrainzPopularityClient.topRecordingsForArtist(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ListenBrainzArtistTopFetchResult.Unavailable
            }
            val success = popularity as? ListenBrainzArtistTopFetchResult.Success
            trace?.event("artist_top", when {
                success != null && success.recordings.isNotEmpty() -> "artist_endpoint_available"
                access.chart == null -> "chart_not_authorized"
                else -> "artist_endpoint_unavailable"
            }, output = success?.recordings?.size ?: 0,
                counts = mapOf("fromCache" to if (success?.fromCache == true) 1 else 0))
            // Artist-wide popularity may 401. Before the old arbitrary
            // first-page MusicBrainz search, try the real all-time sitewide
            // ListenBrainz counts. Only source rows with this exact Artist MBID
            // qualify. This is not Spotify stream data, nor a full artist chart.
            val original = success?.recordings?.take(8).orEmpty()
            val allTimeRanking = if (access.chart != null && original.isEmpty() &&
                _detailStack.value.lastOrNull()?.browseId
                    ?.equals("catalog:ARTIST:$id", ignoreCase = true) == true
            ) try {
                val global = withTimeoutOrNull(12_000L) {
                    listenBrainzPopularityClient.sitewideRecordings(
                        ListenBrainzSitewideRange.ALL_TIME, count = 100,
                    )
                }
                val currentGlobal = global as? ListenBrainzSitewideFetchResult.Success
                val freshGlobal = currentGlobal?.takeIf {
                    listenBrainzSitewideSnapshotIsCurrent(
                        ListenBrainzSitewideRange.ALL_TIME,
                        it.lastUpdatedSeconds, System.currentTimeMillis(),
                    )
                }
                if (freshGlobal != null) {
                    val selected = canonicalArtistSitewideAllTimeRanking(
                        id, freshGlobal.recordings, limit = 8,
                    )
                    trace?.event("artist_top_all_time", "available",
                        input = freshGlobal.recordings.size, output = selected.size)
                    selected
                } else {
                    trace?.event("artist_top_all_time", when {
                        global == null -> "timeout"
                        currentGlobal != null -> "stale_snapshot"
                        else -> "unavailable"
                    }, input = currentGlobal?.recordings?.size ?: 0)
                    emptyList()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { emptyList() }
            else emptyList()
            // For artists outside the top-100 sitewide, the bounded recording
            // popularity sample is still explicitly partial, never Spotify.
            var unrankedRows = emptyList<CanonicalCatalogSearchRow>()
            val sampledRanking = if (original.isEmpty() && allTimeRanking.isEmpty() &&
                _detailStack.value.lastOrNull()?.browseId
                    ?.equals("catalog:ARTIST:$id", ignoreCase = true) == true
            ) try {
                // MusicBrainz relevance is not play-count order. One WS/2 page
                // of up to 100 rows gives the same bounded candidate window as
                // four 25-row requests, while respecting the global 1 req/s
                // budget and leaving the actual ranking to ListenBrainz.
                val sampleLimit = if (access.chart == null) 25 else MUSICBRAINZ_ARTIST_SAMPLE_LIMIT
                val candidates = mutableListOf<com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit>()
                val sampleCompleted = withTimeoutOrNull(18_000L) {
                    val result = musicBrainzSearch.searchRecordingsForArtistMbid(
                        id, limit = sampleLimit, offset = 0,
                    )
                    val page = (result as? MusicBrainzCatalogSearchResult.Success)?.page
                    if (page == null) {
                        val reason = (result as? MusicBrainzCatalogSearchResult.Failure)
                            ?.reason?.name?.lowercase(Locale.ROOT) ?: "unavailable"
                        trace?.event("artist_top_mb_sample", reason)
                    } else {
                        candidates += page.items.filter(::isCuratedMusicBrainzRecording)
                        unrankedRows = canonicalUnrankedArtistRecordingRows(id, candidates)
                        if (unrankedRows.isNotEmpty() && accessCurrent() &&
                            artistPublicTopEpoch.isCurrent(generation) &&
                            _detailStack.value.lastOrNull()?.browseId
                                ?.equals("catalog:ARTIST:$id", ignoreCase = true) == true
                        ) {
                            _canonicalArtistPublicTop.value = CanonicalArtistPublicTopState(
                                artistMbid = id, access = access, fallbackRows = unrankedRows,
                            )
                        }
                        trace?.event("artist_top_mb_sample", "received",
                            input = page.consumedCount, output = candidates.size,
                            counts = mapOf("parsedRows" to page.items.size,
                                "sampleLimit" to sampleLimit, "requestCount" to 1))
                    }
                    true
                } ?: false
                if (!sampleCompleted) trace?.event("artist_top_mb_sample", "timeout")
                val distinctHits = candidates.distinctBy { it.musicBrainzId }.take(sampleLimit)
                unrankedRows = canonicalUnrankedArtistRecordingRows(id, distinctHits)
                val distinctCandidates = distinctHits.map { it.musicBrainzId }
                val popularityBatch = if (access.chart != null && distinctCandidates.isNotEmpty())
                    listenBrainzPopularityClient.recordingPopularity(distinctCandidates)
                else null
                trace?.event("artist_top_sampled_popularity",
                    when (popularityBatch) {
                        is ListenBrainzPopularityFetchResult.Success -> "available"
                        ListenBrainzPopularityFetchResult.Malformed -> "malformed"
                        ListenBrainzPopularityFetchResult.InvalidRequest -> "invalid_request"
                        ListenBrainzPopularityFetchResult.Unavailable -> "unavailable"
                        null -> "not_requested"
                    }, input = distinctCandidates.size,
                    output = (popularityBatch as? ListenBrainzPopularityFetchResult.Success)
                        ?.observations?.size ?: 0)
                if (popularityBatch is ListenBrainzPopularityFetchResult.Success) {
                    canonicalArtistSampledPopularityRanking(distinctCandidates,
                        popularityBatch.observations)
                } else emptyList()
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) {
                  trace?.event("artist_top_sampled_popularity", "internal_failure")
                  emptyList()
              }
            else emptyList()
            val ranked = original.ifEmpty { allTimeRanking }.ifEmpty { sampledRanking }
            // This exact MBID -> canonical Recording -> MediaAsset association
            // is a presentation hint only. The playback executor still verifies
            // source authorization and streamability before starting playback.
            val localIdentity = try {
                com.music.aria.ui.screens.CatalogLibraryLocalIdentityRepository(
                    CanonicalCatalogDatabase.get(getApplication<Application>()),
                )
            } catch (_: Exception) { null }
            // Artist-top playback is a local-library action. Remote-only assets
            // must not advertise a button that this executor cannot play.
            val playableMbids = try {
                val ids = ranked.map { it.recordingMbid }.distinct()
                if (ids.isEmpty()) emptySet<String>()
                else CanonicalCatalogDatabase.get(getApplication<Application>())
                    .catalogDao().musicBrainzRecordingMbidsWithPersonalAssets(
                        ids, listOf(com.music.aria.data.catalog.CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER),
                    ).toSet()
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { emptySet() }
            val verifiedLocalMbids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val sampled = original.isEmpty() && ranked.isNotEmpty()
            if (success != null && ranked.isEmpty() && accessCurrent() && artistPublicTopEpoch.isCurrent(generation) &&
                _detailStack.value.lastOrNull()?.browseId
                    ?.equals("catalog:ARTIST:$id", ignoreCase = true) == true
            ) {
                _canonicalArtistPublicTop.value = CanonicalArtistPublicTopState(
                    artistMbid = id, access = access, fetchedAtMs = success.fetchedAtMs,
                    fallbackRows = unrankedRows,
                )
            }
            val verified = mutableMapOf<String, RecordingMetadataEnrichment>()
            // Cover requests are optional. Never serialize an eight-second
            // CAA timeout ahead of the following Recording metadata checks.
            // Background workers run on IO and must synchronize publication.
            val verifiedMutex = Mutex()
            fun publishVerified() {
                if (accessCurrent() && artistPublicTopEpoch.isCurrent(generation) &&
                    _detailStack.value.lastOrNull()?.browseId
                        ?.equals("catalog:ARTIST:$id", ignoreCase = true) == true
                ) {
                    val rows = canonicalArtistTopPlaybackDecoration(
                        canonicalVerifiedArtistTopRows(id, ranked, verified),
                        playableMbids + verifiedLocalMbids.toSet(),
                    )
                    _canonicalArtistPublicTop.value = CanonicalArtistPublicTopState(
                        artistMbid = id, access = access,
                        rows = rows,
                        sampled = sampled,
                        fallbackRows = if (rows.isEmpty()) unrankedRows else emptyList(),
                    )
                    if (!firstVerifiedPublished && rows.isNotEmpty()) {
                        firstVerifiedPublished = true
                        recordCanonicalLoadTiming("artist_top_first_verified", startedNanos, rows.size)
                    }
                }
            }
            canonicalProcessArtistTopInParallel(
                candidates = ranked,
                maxConcurrentCovers = 3,
                onMetadataComplete = {
                    if (accessCurrent() && artistPublicTopEpoch.isCurrent(generation) &&
                        _detailStack.value.lastOrNull()?.browseId
                            ?.equals("catalog:ARTIST:$id", ignoreCase = true) == true
                    ) {
                        recordCanonicalLoadTiming("artist_top_metadata_ready", startedNanos,
                            canonicalVerifiedArtistTopRows(id, ranked, verified).size)
                    }
                },
                verifyAndPublish = { candidate ->
                    currentCoroutineContext().ensureActive()
                    if (_detailStack.value.lastOrNull()?.browseId
                            ?.equals("catalog:ARTIST:$id", ignoreCase = true) != true
                    ) false
                    else {
                        val mbid = candidate.recordingMbid
                        val record = try {
                            artistTopMetadataMemo.lookup(mbid, requireOfficialAudio = true)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { null }
                        if (record == null || !record.musicBrainzId.equals(
                                mbid, ignoreCase = true,
                            )
                        ) false
                        else {
                            // MusicBrainz independently confirms the recording
                            // metadata. If the same MBID is embedded in a local
                            // file, corroborate title/artist/duration and persist
                            // only an asset-scoped provider alias.
                            val localRecording = try {
                                localIdentity?.verifyEmbeddedMusicBrainz(
                                    com.music.aria.ui.screens.CatalogLibraryTrackReference(
                                        "musicbrainz", mbid, record.title.orEmpty(),
                                        record.artistDisplay.orEmpty(), record.durationMs,
                                    ),
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) { null }
                            if (localRecording != null) verifiedLocalMbids.add(mbid.lowercase(Locale.ROOT))
                            verifiedMutex.withLock {
                                verified[mbid] = record
                                publishVerified()
                            }
                            // Upstream CAA art is already sufficient when the
                            // source URL names this exact proved release.
                            verifiedMutex.withLock {
                                val eligible = canonicalVerifiedArtistTopRows(id, ranked, verified)
                                    .firstOrNull {
                                        it.musicBrainzId.equals(mbid, ignoreCase = true)
                                    }
                                record.officialAudioReleaseMbid != null &&
                                    eligible != null && eligible.artworkUri.isNullOrBlank()
                            }
                        }
                    }
                },
                enrichCoverAndPublish = { candidate ->
                    val mbid = candidate.recordingMbid
                    val record = verifiedMutex.withLock { verified[mbid] }
                    val releaseId = record?.officialAudioReleaseMbid
                    if (releaseId != null && accessCurrent() && artistPublicTopEpoch.isCurrent(generation) &&
                        _detailStack.value.lastOrNull()?.browseId
                            ?.equals("catalog:ARTIST:$id", ignoreCase = true) == true
                    ) {
                        // The MusicBrainz recording -> Official Release
                        // link is not cover authorization by itself. Verify the
                        // exact Apple edition's UPC and full tracklist; only
                        // then attach its sleeve and product attribution.
                        val proof = try {
                            withTimeoutOrNull(8_000L) {
                                canonicalAppleArtworkResolver.resolve(releaseId, "br")
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                          catch (_: Exception) { null }
                        val exactArt = record.officialAudioReleaseGroupMbid?.let { group ->
                            com.music.aria.data.catalog.metadata
                                .canonicalAppleArtworkFor(proof, releaseId, group)
                        }
                        if (exactArt != null && proof != null &&
                            accessCurrent() && artistPublicTopEpoch.isCurrent(generation)
                        ) {
                            verifiedMutex.withLock {
                                val current = verified[mbid]
                                if (current?.officialAudioReleaseMbid == releaseId &&
                                    current.officialAudioReleaseGroupMbid ==
                                        proof.musicBrainzReleaseGroupId
                                ) {
                                    val enriched = current.copy(
                                        officialAudioArtworkUri = exactArt,
                                        officialAudioAppleStoreUrl = proof.storeUrl,
                                    )
                                    verified[mbid] = enriched
                                    publishVerified()
                                }
                            }
                        }
                    }
                },
            )
            if (accessCurrent() && artistPublicTopEpoch.isCurrent(generation) &&
                _detailStack.value.lastOrNull()?.browseId
                    ?.equals("catalog:ARTIST:$id", ignoreCase = true) == true
            ) {
                val rows = canonicalArtistTopPlaybackDecoration(
                    canonicalVerifiedArtistTopRows(id, ranked, verified),
                    playableMbids + verifiedLocalMbids.toSet(),
                )
                recordCanonicalLoadTiming("artist_top_complete", startedNanos, rows.size)
                _canonicalArtistPublicTop.value = CanonicalArtistPublicTopState(
                    artistMbid = id, access = access,
                    rows = rows,
                    sampled = sampled,
                    fallbackRows = if (rows.isEmpty()) unrankedRows else emptyList(),
                    // Empty metadata after a nonempty public chart can reflect
                    // a transient MusicBrainz outage, so allow a later retry.
                    fetchedAtMs = if ((rows.isNotEmpty() && sampled) ||
                        (rows.isEmpty() && unrankedRows.isNotEmpty()))
                        System.currentTimeMillis()
                    else success?.fetchedAtMs?.takeIf { rows.isNotEmpty() },
                )
                trace?.event("artist_top", "completed", output = rows.size,
                    counts = mapOf("rankedCandidates" to ranked.size,
                        "metadataVerified" to verified.size,
                        "officialEditionProofs" to verified.values.count {
                            !it.officialAudioReleaseMbid.isNullOrBlank()
                        },
                        "appleArtworkProofs" to verified.values.count {
                            !it.officialAudioArtworkUri.isNullOrBlank() &&
                                !it.officialAudioAppleStoreUrl.isNullOrBlank()
                        },
                        "playableAssets" to playableMbids.size,
                        "fallbackRows" to if (rows.isEmpty()) unrankedRows.size else 0,
                        "sampled" to if (sampled) 1 else 0))
            } else trace?.event("artist_top", "superseded")
            }
        }
    }

    /**
     * The Apple-first Home samples Apple-native album genres under ONE
     * iTunes editorial ticket; it no longer needs MusicBrainz seed searches.
     * Only Apple release dates determine the "recent" shelf and actual
     * storefront IDs determine navigation. Coverage is explicitly bounded.
     */
    private fun clearAppleHomeEditorial() {
        appleHomeEpoch.invalidateAndNext()
        appleHomeJob?.cancel()
        appleHomeRequestLease = null
        appleHomeSnapshotLease = null
        appleHomeSnapshotAtMs = 0L
        appleHomeVisibleAtMs = 0L
        appleHomeFingerprint = null
        appleHomeRetryAtMs = 0L
        _appleHomeVerifiedPool.value = emptyList()
        _appleHomeRevealedCount.value = 0
        _appleHomeProbeReport.value = null
        _appleHomeReleases.value = UiState.Success(emptyList())
    }

    private fun clearAppleGenreEditorial() {
        appleGenreEpoch.invalidateAndNext()
        appleGenreJob?.cancel()
        appleGenreRequestLease = null
        appleGenreSnapshotLease = null
        appleGenreSnapshotAtMs = 0L
        appleGenreSnapshotTag = null
        appleGenreFingerprint = null
        appleGenreActiveTag = null
        appleGenreRetryAtMs = 0L
        _appleGenreReleases.value = emptyMap()
        _appleGenreVisibleCounts.value = emptyMap()
        _appleGenreProbeReports.value = emptyMap()
    }

    fun loadAppleHomeEditorial(force: Boolean = false) {
        if (BuiltInProviderKeys.ITUNES !in _catalogEditorialOrder.value) {
            clearAppleHomeEditorial()
            return
        }
        if (!isCanonicalDiscoverySelected()) return
        if (appleHomeRequestLease?.isCurrent() == false) clearAppleHomeEditorial()
        val lease = ProviderReadLease.acquire(
            ProviderRuntime.gateOrNull(),
            listOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
            ),
        )
        if (lease == null) {
            clearAppleHomeEditorial()
            return
        }
        val today = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString()
        val fingerprint = "itunes-native:br:$today:genre-v2"
        val now = System.currentTimeMillis()
        if (!force && appleEditorialRequestReusable(
                sameScope = fingerprint == appleHomeFingerprint,
                originalLeaseCurrent = appleHomeRequestLease?.isCurrent() == true,
                active = appleHomeJob?.isActive == true,
                retryAt = appleHomeRetryAtMs,
                snapshotAt = appleHomeSnapshotAtMs,
                snapshotLeaseCurrent = appleHomeSnapshotLease?.isCurrent() == true,
                now = now,
            )
        ) return
        val retainedHome = (_appleHomeReleases.value as? UiState.Success)?.takeIf {
            it.data.isNotEmpty() && appleHomeFingerprint == fingerprint &&
                appleHomeSnapshotLease?.isCurrent() == true &&
                now - appleHomeVisibleAtMs in 0L until 6L * 60L * 60L * 1000L
        }
        val retainedPool = _appleHomeVerifiedPool.value
        val retainedCount = _appleHomeRevealedCount.value
        val retainedAt = appleHomeVisibleAtMs
        appleHomeJob?.cancel()
        val generation = appleHomeEpoch.next()
        if (appleHomeFingerprint != fingerprint) appleHomeRetryAtMs = 0L
        appleHomeFingerprint = fingerprint
        appleHomeRequestLease = lease
        if (retainedHome == null) {
            _appleHomeVerifiedPool.value = emptyList()
            _appleHomeRevealedCount.value = 0
            _appleHomeReleases.value = UiState.Loading
        }
        appleHomeJob = viewModelScope.launch(Dispatchers.IO) {
            var freshPool = emptyList<com.music.aria.data.catalog.metadata.ItunesEditorialRelease>()
            val result = try {
                com.music.aria.data.catalog.metadata
                    .AppleNativeHomeDiscovery().discover(
                        storefront = "br", todayIsoDate = today,
                        onVerifiedPool = { pool ->
                            if (lease.isCurrent() && appleHomeEpoch.isCurrent(generation) &&
                                isCanonicalDiscoverySelected()
                            ) freshPool = pool
                        },
                        onProgress = { releases ->
                            if (retainedHome == null && lease.isCurrent() && appleHomeEpoch.isCurrent(generation) &&
                                isCanonicalDiscoverySelected()
                            ) _appleHomeReleases.update { state ->
                                UiState.Success(appleReleasesPreservingVerifiedArtwork(
                                    releases,
                                    (state as? UiState.Success)?.data.orEmpty(),
                                ))
                            }
                        },
                    )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppleEditorialLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
            }
            if (!lease.isCurrent() || !appleHomeEpoch.isCurrent(generation) ||
                !isCanonicalDiscoverySelected()
            ) return@launch
            if (appleRetainInterruptedEditorialLanding(
                    result, retainedHome?.data.orEmpty(), retainedAt, System.currentTimeMillis(),
                    appleHomeSnapshotLease?.isCurrent() == true,
                )
            ) {
                _appleHomeProbeReport.value = result.probeReportForRetention()
                com.music.aria.data.catalog.metadata
                    .recordAppleEditorialProbeReport("home", result.probeReportForRetention())
                appleHomeRetryAtMs = System.currentTimeMillis() + 30_000L
                // The original landing, pool, reveal count and freshness remain
                // coherent. No successful-snapshot timestamp or cursor reset.
                return@launch
            }
            _appleHomeReleases.value = when (result) {
                is AppleEditorialLoad.Success -> {
                    appleHomeRetryAtMs = if (appleEditorialProbeInterrupted(result))
                        System.currentTimeMillis() + 30_000L else 0L
                    val snapshotAt = appleEditorialSnapshotTimestamp(result, System.currentTimeMillis())
                    appleHomeSnapshotAtMs = snapshotAt ?: 0L
                    appleHomeVisibleAtMs = if (result.releases.isNotEmpty()) System.currentTimeMillis() else 0L
                    appleHomeSnapshotLease = if (snapshotAt != null || result.releases.isNotEmpty()) lease else null
                    _appleHomeVerifiedPool.value = freshPool
                    _appleHomeRevealedCount.value = 0
                    _appleHomeProbeReport.value = result.probeReport
                    com.music.aria.data.catalog.metadata
                        .recordAppleEditorialProbeReport("home", result.probeReport)
                    UiState.Success(appleReleasesPreservingVerifiedArtwork(
                        result.releases,
                        (_appleHomeReleases.value as? UiState.Success)?.data.orEmpty(),
                    ))
                }
                is AppleEditorialLoad.Failure -> {
                    _appleHomeProbeReport.value = result.probeReport
                    com.music.aria.data.catalog.metadata
                        .recordAppleEditorialProbeReport("home", result.probeReport)
                    appleHomeRetryAtMs = System.currentTimeMillis() + 30_000L
                    if (retainedHome != null && appleHomeSnapshotLease?.isCurrent() == true &&
                        System.currentTimeMillis() - retainedAt in 0L until 6L * 60L * 60L * 1000L
                    ) {
                        _appleHomeVerifiedPool.value = retainedPool
                        _appleHomeRevealedCount.value = retainedCount
                        retainedHome
                    } else {
                        appleHomeSnapshotAtMs = 0L
                        appleHomeVisibleAtMs = 0L
                        appleHomeSnapshotLease = null
                        _appleHomeVerifiedPool.value = emptyList()
                        _appleHomeRevealedCount.value = 0
                        UiState.Error("Não foi possível consultar o catálogo Apple.")
                    }
                }
            }
            if (result is AppleEditorialLoad.Success) {
                val permits = Semaphore(2)
                result.releases.take(36).forEachIndexed { index, album ->
                    launch {
                        permits.withPermit {
                            val target = appleArtworkTargetPxForShelf(index, 4)
                            val upgraded = appleHighResolutionArtwork.upgrade(
                                album.artworkUrl, target,
                            )
                            if (upgraded != null && upgraded != album.artworkUrl &&
                                lease.isCurrent() && appleHomeEpoch.isCurrent(generation) &&
                                isCanonicalDiscoverySelected()
                            ) _appleHomeReleases.update { state ->
                                if (state !is UiState.Success) state else UiState.Success(
                                    appleEditorialReleasesWithProbedArtwork(
                                        state.data, album.appleScopedId,
                                        album.artworkUrl, upgraded,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }.also { job ->
            val unregister = lease.cancelJobOnRevoke(job)
            job.invokeOnCompletion { unregister() }
        }
    }

    /** Reveal only already-verified Apple Home products; no extra Search call. */
    fun revealMoreAppleHome() {
        if (!isCanonicalDiscoverySelected()) return
        val lease = appleHomeRequestLease ?: return
        if (!lease.isCurrent() || _appleHomeReleases.value !is UiState.Success)
            return
        val maximum = _appleHomeVerifiedPool.value.size
        _appleHomeRevealedCount.update { current ->
            (current + 24).coerceAtMost(maximum)
        }
    }

    /**
     * Query current first-release dates globally, independently of local
     * recordings. A brief absence is not a permanent empty-catalog state.
     * Keep the most recent verified snapshot when the network is unavailable.
     */
    private fun clearCanonicalWorldwideEditorial() {
        worldwideReleaseEpoch.invalidateAndNext()
        canonicalHomePagingEpoch.invalidateAndNext()
        worldwideReleaseJob?.cancel()
        canonicalHomePagingJob?.cancel()
        worldwideReleaseJob = null
        canonicalHomePagingJob = null
        worldwideReleaseRequestLease = null
        worldwideReleaseSnapshotLease = null
        worldwideReleaseFetchedAtMs = 0L
        worldwideReleaseVisibleAtMs = 0L
        worldwideReleaseRetryAtMs = 0L
        _canonicalHomePaging.value = CanonicalHomePageSnapshot()
        _canonicalWorldwideReleases.value = emptyList()
        _canonicalWorldwideLoading.value = false
    }

    fun loadCanonicalWorldwideReleases(force: Boolean = false) {
        if (worldwideReleaseRequestLease?.isCurrent() == false ||
            worldwideReleaseSnapshotLease?.isCurrent() == false) clearCanonicalWorldwideEditorial()
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
        )) ?: run { clearCanonicalWorldwideEditorial(); return }
        if (worldwideReleaseJob?.isActive == true) return
        val now = System.currentTimeMillis()
        val date = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
        val previousAt = worldwideReleaseFetchedAtMs
        val previousVisibleAt = worldwideReleaseVisibleAtMs
        val previousLease = worldwideReleaseSnapshotLease
        val priorPaging = _canonicalHomePaging.value
        val priorRows = _canonicalWorldwideReleases.value
        val sameScope = priorPaging.todayIsoDate == date.toString() && priorRows.isNotEmpty()
        val leaseCurrent = previousLease?.isCurrent() == true
        val fresh = sameScope && musicBrainzHomeLandingFresh(previousAt, now, leaseCurrent)
        // Partial landings have no complete TTL, but verified rows remain
        // visible during a bounded, same-date retry under their original lease.
        val retain = sameScope && musicBrainzHomeLandingFresh(previousVisibleAt, now, leaseCurrent)
        if (!force && !musicBrainzHomeShouldRefresh(now, worldwideReleaseRetryAtMs, fresh)) return
        val generation = worldwideReleaseEpoch.next()
        canonicalHomePagingJob?.cancel()
        canonicalHomePagingEpoch.invalidateAndNext()
        worldwideReleaseRequestLease = lease
        if (!retain) {
            worldwideReleaseSnapshotLease = null
            worldwideReleaseFetchedAtMs = 0L
            worldwideReleaseVisibleAtMs = 0L
            _canonicalHomePaging.value = CanonicalHomePageSnapshot()
            _canonicalWorldwideReleases.value = emptyList()
        } else _canonicalHomePaging.value = priorPaging.copy(loading = false)
        _canonicalWorldwideLoading.value = true
        worldwideReleaseJob = viewModelScope.launch(Dispatchers.IO) {
            fun current() = lease.isCurrent() && worldwideReleaseEpoch.isCurrent(generation)
            val landing = try {
                scanMusicBrainzHomeLanding(musicBrainzEditorialSearch, date) { preview ->
                    // Never replace a coherent retained refresh with a partial
                    // generation; cold previews do not expose a scroll cursor.
                    if (current() && !retain && preview.isNotEmpty()) {
                        worldwideReleaseSnapshotLease = lease
                        _canonicalWorldwideReleases.value = preview
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
            if (!current()) return@launch
            val settledAt = System.currentTimeMillis()
            val rows = landing?.rows.orEmpty()
            val incomplete = landing == null || landing.partial
            val keep = retain && (incomplete || rows.isEmpty()) &&
                musicBrainzHomeLandingFresh(previousVisibleAt, settledAt, previousLease?.isCurrent() == true)
            if (keep) {
                _canonicalHomePaging.value = priorPaging.copy(loading = false, failed = true)
                // Neither age nor original authorization is renewed.
                worldwideReleaseRetryAtMs = settledAt + 30_000L
            } else if (rows.isNotEmpty() && landing != null) {
                _canonicalHomePaging.value = landing.paging
                worldwideReleaseSnapshotLease = lease
                _canonicalWorldwideReleases.value = rows
                worldwideReleaseFetchedAtMs = if (incomplete) 0L else settledAt
                worldwideReleaseVisibleAtMs = settledAt
                worldwideReleaseRetryAtMs = if (incomplete) settledAt + 30_000L else 0L
            } else {
                // A thrown transport exception after a cold preview may keep
                // those verified rows briefly, but no cursor or positive TTL.
                if (retain || landing != null) {
                    _canonicalWorldwideReleases.value = emptyList()
                    worldwideReleaseSnapshotLease = null
                }
                _canonicalHomePaging.value = CanonicalHomePageSnapshot()
                worldwideReleaseFetchedAtMs = 0L
                worldwideReleaseVisibleAtMs = 0L
                worldwideReleaseRetryAtMs = settledAt + if (incomplete) 30_000L else 15L * 60_000L
            }
            _canonicalWorldwideLoading.value = false
        }.also { job ->
            val unregister = lease.cancelJobOnRevoke(job)
            job.invokeOnCompletion {
                unregister()
                if (worldwideReleaseEpoch.isCurrent(generation)) {
                    _canonicalWorldwideLoading.value = false
                }
            }
        }
    }

    /**
     * Home's first editorial shelves are immutable after publication. Scroll
     * continues the same raw MusicBrainz source windows into an independent
     * rail, with at most three 100-position requests per user gesture. A
     * failed offset remains retryable and does not manufacture source EOF.
     */
    fun loadMoreCanonicalHome() {
        if (worldwideReleaseJob?.isActive == true ||
            canonicalHomePagingJob?.isActive == true
        ) return
        val originalLease = worldwideReleaseSnapshotLease?.takeIf { it.isCurrent() } ?: return
        val current = _canonicalHomePaging.value
        if (!current.hasMore || current.loading ||
            _canonicalWorldwideLoading.value ||
            _canonicalWorldwideReleases.value.isEmpty()
        ) return
        val gate = ProviderRuntime.gateOrNull() ?: return
        val ticket = gate.open(
            ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.MUSICBRAINZ,
        ) ?: return
        val generation = canonicalHomePagingEpoch.next()
        _canonicalHomePaging.value = current.copy(loading = true, failed = false)
        canonicalHomePagingJob = viewModelScope.launch(Dispatchers.IO) {
            var progress = current
            val originallyShown = _canonicalWorldwideReleases.value
                .mapTo(hashSetOf()) { it.musicBrainzId }
            for (batch in 1..3) {
                val window = progress.nextWindow ?: break
                val offset = progress.offsets.getOrNull(window) ?: break
                val dates = progress.todayIsoDate?.let {
                    canonicalHomeWindowDates(it, window)
                } ?: break
                val scanned = try {
                    scanMusicBrainzRecentEditorial(
                        musicBrainzEditorialSearch, dates.first, dates.second,
                        maxPages = 1, startOffset = offset,
                        includeCoarseDatesForUnrankedHome = true,
                    )
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) {
                      MusicBrainzRecentEditorialScan(
                          rows = emptyList(), attempts = 1, sourcePositions = 0,
                          parsedRows = 0, cursorRemaining = false,
                          sourceFailure = true, nextOffset = offset,
                      )
                  }
                if (!gate.accept(ticket) || !originalLease.isCurrent() ||
                    !canonicalHomePagingEpoch.isCurrent(generation)
                ) return@launch
                progress = advanceCanonicalHomePage(
                    progress, window, offset, scanned,
                ) ?: progress.copy(loading = false, failed = true)
                if (progress.failed || !progress.hasMore ||
                    progress.rows.any { it.musicBrainzId !in originallyShown }
                ) break
                // Rows still overlapping the already published landing source
                // are not progress to the user. Bound attempts in this gesture.
            }
            if (gate.accept(ticket) && originalLease.isCurrent() && canonicalHomePagingEpoch.isCurrent(generation))
                _canonicalHomePaging.value = progress.copy(loading = false)
        }.also { job ->
            val unregister = gate.onRevoke(ticket) {
                canonicalHomePagingEpoch.invalidateAndNext()
                job.cancel()
                _canonicalHomePaging.value = CanonicalHomePageSnapshot()
            }
            job.invokeOnCompletion {
                unregister()
                if (canonicalHomePagingEpoch.isCurrent(generation)) {
                    _canonicalHomePaging.update { currentState ->
                        if (currentState.loading) currentState.copy(loading = false)
                        else currentState
                    }
                }
            }
        }
    }

    /**
     * Progressively decorate the native Explore grid with REAL covers. Each
     * preview comes from a tagged MusicBrainz ReleaseGroup and its own trusted
     * CAA lookup. No random artwork or obsolete YouTube requests.
     *
     * One bounded, sequential metadata scan respects the MusicBrainz request
     * limiter. An unsuccessful scan is not repeated on every tab re-entry.
     */
    /** Public Explore artwork is derived from official Apple storefront
     * releases in MainActivity's appleExploreGenreCoverMap. Legacy CAA image
     * fetching here would be unlabelled and frequently unrelated to the
     * displayed genre/product, so this compatibility entry is inert. */
    fun loadCanonicalExploreGenreCovers() = Unit

    /**
     * Small, cached public searches. An empty or failing query never delays
     * MusicBrainz shelves or starts per-card requests. The 6h positive and
     * 15m negative TTLs prevent rate-limit bursts across tab re-entries.
     */
    internal fun clearContextualPublicPlaylists() {
        publicPlaylistQueryJobs.values.forEach { it.cancel() }
        publicPlaylistQueryJobs.clear()
        publicPlaylistQueryAt.clear()
        _canonicalPublicPlaylists.value = emptyMap()
        _canonicalPublicPlaylistSearchStatus.value = emptyMap()
    }

    fun loadCanonicalPublicPlaylists(genreTag: String? = null, genreQuery: String? = null) {
        val label = if (genreTag == null) null else
            com.music.aria.data.catalog.metadata.nativeGenreLabelKey(
                genreQuery ?: canonicalAllExploreGenres.firstOrNull { it.tag == genreTag }?.tag,
            ) ?: return
        val required = listOf(ProviderCapability.PUBLIC_PLAYLISTS to BuiltInProviderKeys.LISTENBRAINZ) +
            listOfNotNull(genreTag?.let { com.music.aria.data.catalog.metadata.nativeGenreRouteProvider(it) }
                ?.let { ProviderCapability.EDITORIAL_DISCOGRAPHY to it })
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), required) ?: return
        val key = genreTag ?: "home"
        val now = System.currentTimeMillis()
        val previous = publicPlaylistQueryAt[key]
        val cached = _canonicalPublicPlaylists.value.containsKey(key)
        val hasRows = cached && _canonicalPublicPlaylists.value[key]?.isNotEmpty() == true
        val ttl = if (hasRows) 6L * 60L * 60L * 1_000L else 15L * 60L * 1_000L
        if (previous != null && now >= previous && now - previous < ttl) return
        if (publicPlaylistQueryJobs[key]?.isActive == true) return
        publicPlaylistQueryAt[key] = now
        _canonicalPublicPlaylistSearchStatus.update { old -> old + (key to UiState.Loading) }
        publicPlaylistQueryJobs[key] = viewModelScope.launch(Dispatchers.IO) {
            val results = if (label == null) publicPlaylistClient.searchHome()
                else publicPlaylistClient.searchGenre(label)
            if (!lease.isCurrent()) return@launch
            if (results != null) {
                _canonicalPublicPlaylists.update { old -> old + (key to results) }
                publicPlaylistQueryAt[key] = System.currentTimeMillis()
                _canonicalPublicPlaylistSearchStatus.update { old ->
                    old + (key to UiState.Success(results))
                }
            } else {
                _canonicalPublicPlaylistSearchStatus.update { old ->
                    old + (key to UiState.Error("Playlists públicas indisponíveis no momento."))
                }
            }
        }.also { job ->
            val unregister = lease.cancelJobOnRevoke(job)
            job.invokeOnCompletion { unregister() }
        }
    }


    /**
     * The General > Playlists filter is a separate public query. Search does
     * not relabel MusicBrainz recordings as playlists or infer playback.
     * Only one in-flight text search; results are keyed to the exact query.
     */
    internal fun searchCanonicalPublicPlaylists(query: String) {
        val text = query.trim()
        if (text.length !in 2..80 || text.any(Char::isISOControl)) {
            publicPlaylistFreeTextJob?.cancel()
            _canonicalPublicPlaylistQuery.value =
                text to UiState.Success(emptyList())
            return
        }
        val previous = _canonicalPublicPlaylistQuery.value
        if (previous?.first == text &&
            (publicPlaylistFreeTextJob?.isActive == true ||
                (previous.second is UiState.Success &&
                    System.currentTimeMillis() - publicPlaylistFreeTextFetchedAt < 900_000L))
        ) return
        publicPlaylistFreeTextJob?.cancel()
        _canonicalPublicPlaylistQuery.value = text to UiState.Loading
        publicPlaylistFreeTextJob = viewModelScope.launch(Dispatchers.IO) {
            val rows = try { publicPlaylistClient.searchPublicQuery(text) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { emptyList() }
            if (_canonicalPublicPlaylistQuery.value?.first == text) {
                publicPlaylistFreeTextFetchedAt = System.currentTimeMillis()
                _canonicalPublicPlaylistQuery.value = text to UiState.Success(rows)
            }
        }
    }

    internal fun isPublicPlaylistPlaybackAllowed(): Boolean {
        val gate = ProviderRuntime.gateOrNull() ?: return false
        val ticket = gate.open(ProviderCapability.PUBLIC_PLAYLISTS, BuiltInProviderKeys.LISTENBRAINZ)
            ?: return false
        return gate.accept(ticket)
    }

    /** Resolve a public playlist only after an explicit long-press menu action.
     * The snapshot is read-only, bounded, and tied to the current ListenBrainz lease. */
    internal suspend fun loadPublicPlaylistPlaybackSnapshot(
        selected: ListenBrainzPublicPlaylist,
    ): com.music.aria.ui.screens.CatalogCollectionPlaybackSnapshot? {
        if (com.music.aria.data.catalog.metadata.publicPlaylistMbid(selected.browseId) != selected.mbid)
            return null
        val owner = ProviderRuntime.gateOrNull() ?: return null
        val lease = ProviderReadLease.acquire(owner, listOf(
            ProviderCapability.PUBLIC_PLAYLISTS to BuiltInProviderKeys.LISTENBRAINZ,
        )) ?: return null
        fun current() = lease.isCurrent() && ProviderRuntime.gateOrNull() === owner
        val job = currentCoroutineContext()[Job] ?: return null
        val unregister = lease.cancelJobOnRevoke(job)
        try {
            if (!current()) return null
            val detail = withContext(Dispatchers.IO) {
                publicPlaylistClient.detail(selected)
            } ?: return null
            val limit = com.music.aria.playback.CanonicalCollectionIntentPlanner.MAX_INPUT_SIZE
            // Never present a truncated public playlist as a complete collection.
            if (!current() || detail.playlist.mbid != selected.mbid ||
                detail.tracks.isEmpty() || detail.sourceTrackCount != detail.tracks.size ||
                detail.tracks.size > limit
            ) return null
            val references = com.music.aria.ui.screens.publicPlaylistPlaybackReferences(detail.tracks)
            if (!current() || references.none { it.externalId.isNotBlank() }) return null
            return com.music.aria.ui.screens.CatalogCollectionPlaybackSnapshot(references, ::current)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        } finally {
            unregister()
        }
    }

    internal fun loadCanonicalPublicPlaylistDetail(selected: ListenBrainzPublicPlaylist) {
        val startedNanos = System.nanoTime()
        val generation = publicPlaylistDetailEpoch.next()
        publicPlaylistDetailJob?.cancel()
        _canonicalPublicPlaylistDetail.value = UiState.Loading
        publicPlaylistDetailJob = viewModelScope.launch(Dispatchers.IO) {
            val details = publicPlaylistClient.detail(selected)
            if (!publicPlaylistDetailEpoch.isCurrent(generation)) return@launch
            val loaded = details ?: run {
                _canonicalPublicPlaylistDetail.value = UiState.Error(
                    "Não foi possível carregar esta playlist pública.",
                )
                recordCanonicalLoadTiming("playlist_detail_ready", startedNanos, 0)
                return@launch
            }
            // A public playlist's exact MBID, title and artist can corroborate
            // an existing embedded Recording tag. This is local-only: no
            // MusicBrainz request, title-based alias, or canonical merge.
            try {
                val database = CanonicalCatalogDatabase.get(getApplication<Application>())
                val dao = database.catalogDao()
                val mbids = loaded.tracks.mapNotNull { it.recordingMbid }.distinct()
                val tagged = mbids.chunked(400).flatMap {
                    dao.localRecordingIdentityEvidenceIds("musicbrainz-recording", it)
                }.toSet()
                val identity = com.music.aria.ui.screens.CatalogLibraryLocalIdentityRepository(database)
                loaded.tracks.filter { it.recordingMbid?.let(tagged::contains) == true }
                    .forEach { track ->
                    val mbid = track.recordingMbid ?: return@forEach
                    identity.verifyEmbeddedMusicBrainz(
                        com.music.aria.ui.screens.CatalogLibraryTrackReference(
                            "musicbrainz", mbid, track.title, track.artist,
                        ),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The public playlist remains readable even if local indexing
                // is unavailable; it simply won't advertise unverified audio.
            }
            if (!publicPlaylistDetailEpoch.isCurrent(generation)) return@launch
            _canonicalPublicPlaylistDetail.value = UiState.Success(loaded)
            recordCanonicalLoadTiming("playlist_detail_ready", startedNanos, loaded.tracks.size)
            // Display the JSPF immediately. Covers enrich asynchronously from
            // exact Recording MBIDs, never a title-based search or an audio source.
            // Shared ListenBrainz budget spaces requests without blocking the UI.
            val unresolved = loaded.tracks.asSequence()
                .filter { it.artworkUrl == null }
                .mapNotNull { it.recordingMbid }.distinct().take(150).toList()
            var enriched = loaded
            for (batch in unresolved.chunked(25)) {
                currentCoroutineContext().ensureActive()
                val artwork = publicPlaylistClient.artworkForRecordings(batch)
                if (!publicPlaylistDetailEpoch.isCurrent(generation)) return@launch
                if (artwork.isEmpty()) continue
                enriched = enriched.copy(tracks = enriched.tracks.map { track ->
                    val uri = if (track.artworkUrl == null) track.recordingMbid?.let(artwork::get)
                        else null
                    if (uri != null) track.copy(artworkUrl = uri) else track
                })
                _canonicalPublicPlaylistDetail.value = UiState.Success(enriched)
            }
        }
    }

    /**
     * Reveal a second source-confirmed Apple genre batch. No extra API call,
     * fake iTunes offset, or title-based identity is involved.
     */
    fun revealNextAppleGenrePage(tag: String) {
        if (appleGenreActiveTag != tag || appleGenreRequestLease?.isCurrent() != true ||
            !com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy.supports(tag)
        ) return
        val verified = (_appleGenreReleases.value[tag]
            as? UiState.Success<List<
                com.music.aria.data.catalog.metadata.ItunesEditorialRelease
            >>)?.data.orEmpty()
        val eligible = appleSourceGenreCandidates(tag, verified).size
        _appleGenreVisibleCounts.update { current ->
            val before = current[tag] ?: 24
            if (eligible <= before) current
            else current + (tag to (before + 24).coerceAtMost(eligible))
        }
    }

    /**
     * Explore release cards require both a returned Apple product and an
     * independently matching Apple primaryGenreName. MusicBrainz tag results
     * are candidate search terms, NOT a genre assertion about that product.
     */
    fun loadAppleGenreEditorial(
        tag: String,
        @Suppress("UNUSED_PARAMETER") rows: List<CanonicalCatalogSearchRow>,
        force: Boolean = false,
    ) {
        if (BuiltInProviderKeys.ITUNES !in _catalogEditorialOrder.value) {
            clearAppleGenreEditorial()
            return
        }
        if (appleGenreRequestLease?.isCurrent() == false) clearAppleGenreEditorial()
        if (appleHomeRequestLease?.isCurrent() == false) clearAppleHomeEditorial()
        if (!com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy.supports(tag)) {
            return
        }
        val observedCategory = if (com.music.aria.data.catalog.metadata.itunesNativeGenreLabel(tag) != null) {
            val products = itunesGenreSeedProducts(_appleHomeReleases.value, _appleGenreReleases.value) +
                itunesGenreDiscoverySession.currentEvidence()
            com.music.aria.data.catalog.metadata.itunesObservedGenreForTag(tag, products)
                ?: run {
                    _appleGenreReleases.update { it + (tag to UiState.Error("Gênero não disponível na fonte.")) }
                    return
                }
        } else null
        val lease = ProviderReadLease.acquire(
            ProviderRuntime.gateOrNull(),
            listOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES),
        )
        if (lease == null) {
            clearAppleGenreEditorial()
            _appleGenreReleases.update { it + (tag to UiState.Success(emptyList())) }
            return
        }
        // Apple native Explore must never depend on MusicBrainz query seeds.
        val fingerprint = "apple-native:$tag"
        val now = System.currentTimeMillis()
        if (!force && appleEditorialRequestReusable(
                sameScope = appleGenreActiveTag == tag && appleGenreFingerprint == fingerprint,
                originalLeaseCurrent = appleGenreRequestLease?.isCurrent() == true,
                active = appleGenreJob?.isActive == true,
                retryAt = appleGenreRetryAtMs,
                snapshotAt = appleGenreSnapshotAtMs,
                snapshotLeaseCurrent = appleGenreSnapshotTag == tag &&
                    appleGenreSnapshotLease?.isCurrent() == true,
                now = now,
            )
        ) return
        val retainedGenre = (_appleGenreReleases.value[tag] as? UiState.Success)?.takeIf {
            it.data.isNotEmpty() && appleGenreSnapshotTag == tag &&
                appleGenreSnapshotLease?.isCurrent() == true &&
                now - appleGenreSnapshotAtMs in 0L until 6L * 60L * 60L * 1000L
        }
        val retainedAt = appleGenreSnapshotAtMs
        appleGenreJob?.cancel()
        val generation = appleGenreEpoch.next()
        if (retainedGenre == null) _appleGenreVisibleCounts.update { it - tag }
        if (appleGenreActiveTag != tag) appleGenreRetryAtMs = 0L
        appleGenreActiveTag = tag
        appleGenreFingerprint = fingerprint
        appleGenreRequestLease = lease
        // An expired or explicitly refreshed Apple snapshot is no longer a
        // settled answer. Retaining Success(empty) here would let lower-priority
        // Discogs/MB queries bypass this freshly dispatched Apple request.
        if (retainedGenre == null) _appleGenreReleases.update { it + (tag to UiState.Loading) }
        appleGenreJob = viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                com.music.aria.data.catalog.metadata
                    .AppleExploreGenreDiscovery().discoverNative(
                        tag, "br", expandSparseCapacity = true,
                        observedCategory = observedCategory,
                        onProgress = { releases ->
                            if (retainedGenre == null && releases.isNotEmpty() && lease.isCurrent() &&
                                appleGenreEpoch.isCurrent(generation) &&
                                appleGenreActiveTag == tag
                            ) _appleGenreReleases.update { state ->
                                val old = (state[tag] as? UiState.Success)?.data.orEmpty()
                                state + (tag to UiState.Success(
                                    appleReleasesPreservingVerifiedArtwork(releases, old),
                                ))
                            }
                        },
                    )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppleEditorialLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
            }
            if (!lease.isCurrent() || !appleGenreEpoch.isCurrent(generation) ||
                appleGenreActiveTag != tag
            ) return@launch
            if (appleRetainInterruptedEditorialLanding(
                    result, retainedGenre?.data.orEmpty(), retainedAt, System.currentTimeMillis(),
                    appleGenreSnapshotLease?.isCurrent() == true,
                )
            ) {
                result.probeReportForRetention()?.let { report ->
                    _appleGenreProbeReports.update { it + (tag to report) }
                    com.music.aria.data.catalog.metadata
                        .recordAppleEditorialProbeReport("genre", report)
                }
                appleGenreRetryAtMs = System.currentTimeMillis() + 30_000L
                return@launch
            }
            if (result is AppleEditorialLoad.Failure || appleEditorialProbeInterrupted(result))
                appleGenreRetryAtMs = System.currentTimeMillis() + 30_000L
            _appleGenreReleases.update { old ->
                old + (tag to when (result) {
                    is AppleEditorialLoad.Success -> {
                        result.probeReport?.let { report ->
                            _appleGenreProbeReports.update { it + (tag to report) }
                            com.music.aria.data.catalog.metadata
                                .recordAppleEditorialProbeReport("genre", report)
                        }
                        UiState.Success(appleReleasesPreservingVerifiedArtwork(
                            result.releases,
                            (old[tag] as? UiState.Success)?.data.orEmpty(),
                        ))
                    }
                    is AppleEditorialLoad.Failure -> {
                        result.probeReport?.let { report ->
                            _appleGenreProbeReports.update { it + (tag to report) }
                            com.music.aria.data.catalog.metadata
                                .recordAppleEditorialProbeReport("genre", report)
                        }
                        retainedGenre?.takeIf {
                            appleGenreSnapshotLease?.isCurrent() == true &&
                                System.currentTimeMillis() - retainedAt in 0L until 6L * 60L * 60L * 1000L
                        } ?: UiState.Error("Não foi possível consultar o gênero na Apple.")
                    }
                })
            }
            if (result is AppleEditorialLoad.Success) {
                if (!appleEditorialProbeInterrupted(result)) appleGenreRetryAtMs = 0L
                val snapshotAt = appleEditorialSnapshotTimestamp(result, System.currentTimeMillis())
                appleGenreSnapshotAtMs = snapshotAt ?: 0L
                appleGenreSnapshotTag = snapshotAt?.let { tag }
                appleGenreSnapshotLease = snapshotAt?.let { lease }
                _appleGenreVisibleCounts.update { it - tag }
                val permits = Semaphore(2)
                appleSourceGenreCandidates(tag, result.releases).take(24).forEachIndexed { index, album ->
                    launch {
                        permits.withPermit {
                            // Only the first four featured Explore cards use
                            // 1024px; the remaining compact tiles use 600px.
                            val target = appleArtworkTargetPxForShelf(index, 4)
                            val upgraded = appleHighResolutionArtwork.upgrade(
                                album.artworkUrl, target,
                            )
                            if (upgraded != null && upgraded != album.artworkUrl &&
                                lease.isCurrent() && appleGenreEpoch.isCurrent(generation) &&
                                appleGenreActiveTag == tag
                            ) _appleGenreReleases.update { old ->
                                val current = old[tag] as? UiState.Success ?: return@update old
                                old + (tag to UiState.Success(
                                    appleEditorialReleasesWithProbedArtwork(
                                        current.data, album.appleScopedId,
                                        album.artworkUrl, upgraded,
                                    ),
                                ))
                            }
                        }
                    }
                }
            }
        }.also { job ->
            val unregister = lease.cancelJobOnRevoke(job)
            job.invokeOnCompletion { unregister() }
        }
    }

    /**
     * Apple remains the release authority while a *separately authorized*
     * MusicBrainz tag query supplies artists and recording membership. An
     * independent ListenBrainz chart ticket supplies popularity; neither one
     * creates Apple identity links or playable audio.
     */
    fun clearCanonicalGenreSupplement() {
        if (genreSupplementFingerprint == null && genreSupplementJob == null) return
        genreSupplementJob?.cancel()
        genreSupplementEpoch.invalidateAndNext()
        genreSupplementJob = null
        genreSupplementFingerprint = null
        genreSupplementTicket = null
        genreSupplementChartTicket = null
        genreSupplementComplete = false
        genreSupplementAcceptedMs = null
        _canonicalGenreArtists.value = null
        _canonicalGenrePopular.value = null
    }

    fun loadCanonicalGenreSupplement(tag: String, force: Boolean = false) {
        val selected = canonicalAllExploreGenres.firstOrNull { it.tag == tag } ?: return
        val query = canonicalMusicBrainzGenreLabel(tag) ?: return
        val gate = ProviderRuntime.gateOrNull()
        val ticket = gate?.open(
            ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.MUSICBRAINZ,
        )
        if (ticket == null) {
            clearCanonicalGenreSupplement()
            return
        }
        val chartTicket = gate.open(
            ProviderCapability.CHART_MOST_PLAYED, BuiltInProviderKeys.LISTENBRAINZ,
        )
        val fingerprint = "$tag:$query:popular=${chartTicket != null}"
        val now = System.currentTimeMillis()
        val previousTicketCurrent = genreSupplementTicket?.let(gate::accept) == true
        val previousChartCurrent = chartTicket == null ||
            genreSupplementChartTicket?.let(gate::accept) == true
        if (!force && genreSupplementFingerprint == fingerprint &&
            previousTicketCurrent && previousChartCurrent &&
            (genreSupplementJob?.isActive == true ||
                canonicalGenreSupplementFresh(now,genreSupplementAttemptMs,genreSupplementComplete))
        ) return
        genreSupplementJob?.cancel()
        val generation = genreSupplementEpoch.next()
        val retain=genreSupplementFingerprint == fingerprint &&
            previousTicketCurrent && previousChartCurrent &&
            genreSupplementAcceptedMs?.let { canonicalGenreSupplementFresh(now,it,true) } == true
        genreSupplementFingerprint = fingerprint
        genreSupplementTicket = ticket
        genreSupplementChartTicket = chartTicket
        genreSupplementAttemptMs = now
        genreSupplementComplete = false
        if (!retain) {
            genreSupplementAcceptedMs = null
            _canonicalGenreArtists.value = null
            _canonicalGenrePopular.value = null
        }
        genreSupplementJob = viewModelScope.launch(Dispatchers.IO) {
            val artists = try {
                musicBrainzEditorialSearch.searchArtistsForTag(query, 18)
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
            if (!gate.accept(ticket) || !genreSupplementEpoch.isCurrent(generation))
                return@launch
            val artistPage=(artists as? MusicBrainzCatalogSearchResult.Success)?.page
                ?.takeIf { canonicalGenreRawPageValid(it,0,18) }
            val taggedArtists = artistPage?.items.orEmpty().distinctBy { it.musicBrainzId }
                .map { hit ->
                    CanonicalCatalogSearchRow(
                        hit.musicBrainzId, CanonicalSearchKind.ARTIST, hit.name,
                        hit.disambiguation ?: hit.country,
                    )
                }
            withContext(Dispatchers.Main.immediate) {
                if (gate.accept(ticket) && genreSupplementEpoch.isCurrent(generation) &&
                    artistPage != null) {
                    _canonicalGenreArtists.value = CanonicalGenreArtistSnapshot(selected.tag,taggedArtists)
                    if (chartTicket == null) {
                        genreSupplementComplete = true
                        genreSupplementAcceptedMs = now
                    }
                }
            }

            if (chartTicket == null) return@launch
            val tagged = try {
                musicBrainzEditorialSearch.searchRecordingsForTag(query, 40)
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
            if (!gate.accept(ticket) || !gate.accept(chartTicket) ||
                !genreSupplementEpoch.isCurrent(generation)
            ) return@launch
            val recordingPage=(tagged as? MusicBrainzCatalogSearchResult.Success)?.page
                ?.takeIf { canonicalGenreRawPageValid(it,0,40) }
            val recordings = recordingPage?.items.orEmpty()
                .filter(::isCuratedMusicBrainzRecording)
                .distinctBy { it.musicBrainzId }
                .map { hit ->
                    CanonicalCatalogSearchRow(
                        hit.musicBrainzId, CanonicalSearchKind.RECORDING,
                        hit.title, hit.artistDisplay, artworkUri = null,
                        coverReleaseMbid = hit.coverReleaseMbid,
                        coverGroupMbid = hit.coverGroupMbid,
                        durationMs = hit.durationMs,
                        artistCreditMbids = hit.artistCreditMbids,
                    )
                }
            val popularity = if (recordings.isEmpty()) null else try {
                listenBrainzPopularityClient.recordingPopularity(
                    recordings.map { it.musicBrainzId },
                )
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { ListenBrainzPopularityFetchResult.Unavailable }
            withContext(Dispatchers.Main.immediate) {
                if (gate.accept(ticket) && gate.accept(chartTicket) &&
                    genreSupplementEpoch.isCurrent(generation) &&
                    recordingPage != null &&
                    (recordings.isEmpty() || popularity is ListenBrainzPopularityFetchResult.Success)
                ) {
                    _canonicalGenrePopular.value = CanonicalGenrePopularSnapshot(
                        selected.tag, recordings,
                        (popularity as? ListenBrainzPopularityFetchResult.Success)
                            ?.observations.orEmpty(),
                    )
                    genreSupplementComplete = artistPage != null
                    if (genreSupplementComplete) genreSupplementAcceptedMs = now
                }
            }
        }.also { job ->
            val unregister = gate.onRevoke(ticket) { job.cancel() }
            val unregisterChart = chartTicket?.let { gate.onRevoke(it) { job.cancel() } }
            job.invokeOnCompletion { unregister(); unregisterChart?.invoke() }
        }
    }

    /** Explore genre requests use actual MusicBrainz tags, not YouTube pages. */
    /** Provenance of the last MB genre snapshot; not an Apple storefront claim. */
    var canonicalGenreResultTag: String? = null
        private set

    internal val lastFmCommunityReader by lazy {
        com.music.aria.data.catalog.metadata.AuthorizedLastFmPublicGenreReader()
    }

    internal val itunesGenreVerifiedRecordings = ItunesGenreVerifiedRecordingMemo()

    private val itunesGenreIdentityProbeBudget = ItunesGenreIdentityProbeBudget()
    private val itunesGenreIdentityReconciler by lazy {
        com.music.aria.data.catalog.metadata.AppleAlbumEditionReconciliationService()
    }

    /** Optional exact identity enrichment; never mutate the native release list. */
    internal suspend fun probeNativeItunesGenreIdentities(tag: String) {
        val lease = genreIdentityDemandLease(BuiltInProviderKeys.ITUNES) ?: return
        fun releases() = (_appleGenreReleases.value[tag] as? UiState.Success)?.data.orEmpty()
        repeat(2) {
            currentCoroutineContext().ensureActive()
            if (!lease.isCurrent()) return
            val rows = releases()
            val verified = itunesGenreVerifiedRecordings.evidenceFor(tag, "br", rows)
                .mapNotNull { it.nativeAlbumId }.toSet()
            val candidate = itunesGenreIdentityProbeBudget.reserve(tag, "br", rows, verified)
                ?: return
            fun currentCandidate() = lease.isCurrent() &&
                itunesGenreIdentityProbeCandidates(tag, "br",
                    releases().filter { it.appleScopedId == candidate.appleScopedId },
                    emptySet(), emptySet(), limit = 1).singleOrNull() == candidate
            try {
                if (!currentCandidate()) return@repeat
                val album = withContext(Dispatchers.IO) {
                    val result = appleEditorialRepository.albumDetail(candidate.appleCollectionId, "br")
                        as? AppleEditorialLoad.Success ?: return@withContext null
                    if (result.state != AppleEditorialReadState.COMPLETE) return@withContext null
                    result.releases.singleOrNull { it.appleScopedId == candidate.appleScopedId &&
                        it.storefront == "br" && it.appleCollectionId == candidate.appleCollectionId &&
                        it.artistId == candidate.artistId && it.artistName == candidate.artistName &&
                        it.title == candidate.title && it.trackCount == candidate.trackCount &&
                        (candidate.upc == null || candidate.upc == it.upc) &&
                        com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy.matches(tag, it.genre) }
                } ?: return@repeat
                if (!currentCandidate()) return@repeat
                val proof = withContext(Dispatchers.IO) {
                    itunesGenreIdentityReconciler.resolveIdentity(album)
                } ?: return@repeat
                currentCoroutineContext().ensureActive()
                if (currentCandidate()) itunesGenreVerifiedRecordings.record(album, proof) {
                    lease.isCurrent()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Optional evidence failures never replace the native genre page.
            }
        }
    }

    internal val amsGenreIdentityMemo = AmsGenreIdentityMemo()
    private val amsRecordingIdentityResolver by lazy {
        com.music.aria.data.catalog.metadata.AmsRecordingIdentityResolver()
    }

    private fun currentAmsGenreIdentityShelves(tag: String): List<HomeShelf> {
        val session = appleMusicWebEditorialUi
        return (session.state.value.genres[tag] as? UiState.Success)?.data.orEmpty()
            .filter { it.catalogRole == com.music.aria.data.model.CatalogShelfRole.GENRE_STYLE_SONGS }
            .map { shelf -> shelf.copy(items = shelf.items.filter { session.containsCard(tag, it) }) }
    }

    internal fun currentAmsGenreRecordingEvidence(tag: String): List<NativeGenreRecordingEvidence> {
        val shelves = currentAmsGenreIdentityShelves(tag)
        val memo = itunesGenreVerifiedRecordings.verifiedTracksFor(
            "br", amsGenreIdentityAlbumIds("br", shelves),
        )
        return (amsGenreRecordingEvidence("br", shelves, memo) +
            amsGenreIdentityMemo.current(shelves.flatMap { it.items }))
            .groupBy { it.nativeTrackId }.values.mapNotNull { it.distinct().singleOrNull() }
    }

    internal suspend fun probeAmsGenreIdentities(tag: String) {
        val lease = genreIdentityDemandLease(BuiltInProviderKeys.APPLE_MUSIC_WEB) ?: return
        repeat(4) {
            currentCoroutineContext().ensureActive()
            if (!lease.isCurrent()) return
            val known = currentAmsGenreRecordingEvidence(tag).map { it.nativeTrackId }.toSet()
            val card = amsGenreIdentityMemo.reserve(
                tag, currentAmsGenreIdentityShelves(tag).flatMap { it.items }, known,
            ) ?: return
            fun currentCard() = lease.isCurrent() &&
                card in currentAmsGenreIdentityShelves(tag).flatMap { it.items }
            try {
                val album = amsGenreIdentityAlbumIds("br", listOf(HomeShelf(
                    "Músicas do estilo", listOf(card),
                    catalogRole = com.music.aria.data.model.CatalogShelfRole.GENRE_STYLE_SONGS,
                ))).singleOrNull()?.substringAfterLast(':') ?: return@repeat
                if (!currentCard()) return@repeat
                val claim = appleMusicWebNativeCatalog.genreSongIdentity(card) ?: return@repeat
                if (!currentCard()) return@repeat
                val mbid = withContext(Dispatchers.IO) { amsRecordingIdentityResolver.resolve(claim) }
                    ?: return@repeat
                currentCoroutineContext().ensureActive()
                if (currentCard()) amsGenreIdentityMemo.record(card, NativeGenreRecordingEvidence(
                    BuiltInProviderKeys.APPLE_MUSIC_WEB, requireNotNull(card.browseId), mbid,
                    card.title, card.subtitle, "apple_music_web:br:album:$album",
                )) { lease.isCurrent() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Unverified identity never changes AMS editorial membership.
            }
        }
    }

    internal suspend fun measureDiscogsGenrePopularity(
        tag: String,
        requested: List<DiscogsGenreRecordingProof>,
    ): DiscogsGenrePopularitySnapshot? {
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
            ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.DISCOGS,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.DISCOGS,
            ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
            ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ,
        )) ?: return null
        val current = discogsNativeCatalog.currentGenreRecordingProof(tag).toSet()
        val admitted = requested.filter { it in current }
        val ids = discogsGenrePopularityIds(admitted)
        if (ids.isEmpty() || !lease.isCurrent()) return null
        val response = try {
            withContext(Dispatchers.IO) { listenBrainzPopularityClient.recordingPopularity(ids) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { return null }
        val observations = (response as? ListenBrainzPopularityFetchResult.Success)
            ?.observations ?: return null
        val remaining = discogsNativeCatalog.currentGenreRecordingProof(tag).toSet()
        if (!lease.isCurrent() || admitted.none { it in remaining }) return null
        return DiscogsGenrePopularitySnapshot(tag, admitted, observations)
    }

    internal suspend fun measureAmsGenrePopularity(
        tag: String,
        requested: List<NativeGenreRecordingEvidence>,
    ): NativeGenrePopularitySnapshot? {
        val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to provider,
            ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ,
        )) ?: return null
        val current = currentAmsGenreRecordingEvidence(tag).toSet()
        val admitted = requested.filter { it in current }
        val ids = nativeGenrePopularityRows(admitted, setOf(provider)).map { it.musicBrainzId }
        if (ids.isEmpty() || !lease.isCurrent()) return null
        val result = try {
            withContext(Dispatchers.IO) { listenBrainzPopularityClient.recordingPopularity(ids) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { return null }
        val observations = (result as? ListenBrainzPopularityFetchResult.Success)
            ?.observations ?: return null
        val remaining = currentAmsGenreRecordingEvidence(tag).toSet()
        if (!lease.isCurrent() || admitted.none { it in remaining }) return null
        return NativeGenrePopularitySnapshot(tag, admitted, observations)
    }

    internal fun currentAmsCommunityProof(
        tag: String,
        label: String,
        item: ShelfItem,
        snapshot: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>?,
    ): NativeGenreRecordingEvidence? {
        val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),
            lastFmGenreDiscoveryCapabilities(provider)) ?: return null
        val selected = selectAppleGenreDiscovery(tag, label, provider, snapshot,
            currentAmsGenreRecordingEvidence(tag), lease.isCurrent())
        val card = amsGenreDiscoveryCards(currentAmsGenreIdentityShelves(tag), selected)
            .filter { it.card == item }.singleOrNull() ?: return null
        val proof = selected.filter {
            it.nativeTrackId == item.browseId && it.recordingMbid == card.recordingMbid &&
                it.title == item.title && it.artist == item.subtitle
        }.singleOrNull() ?: return null
        return proof.takeIf { lease.isCurrent() && snapshot?.isCurrent?.invoke() == true }
    }

    internal fun isCurrentAmsCommunityCard(
        tag: String,
        label: String,
        item: ShelfItem,
        snapshot: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>?,
    ): Boolean = currentAmsCommunityProof(tag, label, item, snapshot) != null

    internal fun currentLastFmItunesGenreTrack(
        tag: String,
        label: String,
        item: ShelfItem,
        snapshot: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>?,
    ): NativeGenreRecordingEvidence? {
        val provider = BuiltInProviderKeys.ITUNES
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(),
            lastFmGenreDiscoveryCapabilities(provider)) ?: return null
        val fresh = itunesGenreVerifiedRecordings.evidenceFor(
            tag, "br", (_appleGenreReleases.value[tag] as? UiState.Success)?.data.orEmpty(),
        )
        val selected = selectAppleGenreDiscovery(tag, label, provider, snapshot, fresh, lease.isCurrent())
        val proof = itunesGenreDiscoverySelection(item, selected) ?: return null
        return proof.takeIf { lease.isCurrent() && snapshot?.isCurrent?.invoke() == true }
    }

    internal fun openLastFmItunesGenreTrack(
        tag: String,
        label: String,
        item: ShelfItem,
        snapshot: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>?,
    ): Boolean {
        val proof = currentLastFmItunesGenreTrack(tag, label, item, snapshot) ?: return false
        val album = nativeItunesGenreAlbumRoute(proof) ?: return false
        if (currentLastFmItunesGenreTrack(tag, label, item, snapshot) != proof) return false
        return openAppleHomeAlbum(album, "Álbum", proof.artist, null)
    }

    internal fun openNativeItunesGenreTrack(
        tag: String,
        item: ShelfItem,
        snapshot: NativeGenrePopularitySnapshot?,
    ): Boolean {
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
            ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ,
        )) ?: return false
        val fresh = itunesGenreVerifiedRecordings.evidenceFor(
            tag, "br", (_appleGenreReleases.value[tag] as? UiState.Success)?.data.orEmpty(),
        )
        val ranked = currentNativeItunesGenreRanking(tag, snapshot, fresh, lease.isCurrent())
        val recording = nativeItunesGenrePopularityClick(item, ranked) ?: return false
        val album = nativeItunesGenreAlbumRoute(recording) ?: return false
        return lease.isCurrent() && openAppleHomeAlbum(album, "Álbum", recording.artist, null)
    }

    internal suspend fun measureNativeItunesGenrePopularity(
        tag: String,
        requested: List<NativeGenreRecordingEvidence>,
    ): NativeGenrePopularitySnapshot? {
        val lease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
            ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ,
        )) ?: return null
        fun currentEvidence() = itunesGenreVerifiedRecordings.evidenceFor(
            tag, "br", (_appleGenreReleases.value[tag] as? UiState.Success)?.data.orEmpty(),
        ).toSet()
        val current = currentEvidence()
        val admitted = requested.filter { it in current && nativeItunesGenreAlbumRoute(it) != null }
        val ids = nativeGenrePopularityRows(admitted, setOf(BuiltInProviderKeys.ITUNES))
            .map { it.musicBrainzId }
        if (ids.isEmpty() || !lease.isCurrent()) return null
        val result = try {
            withContext(Dispatchers.IO) { listenBrainzPopularityClient.recordingPopularity(ids) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        if (!lease.isCurrent()) return null
        val observations = (result as? ListenBrainzPopularityFetchResult.Success)
            ?.observations ?: return null
        val remaining = currentEvidence()
        if (!lease.isCurrent() || admitted.none { it in remaining }) return null
        return NativeGenrePopularitySnapshot(tag, admitted, observations)
    }

    internal val itunesGenreDiscoverySession by lazy {
        ItunesGenreDiscoverySession(viewModelScope)
    }

    internal val musicBrainzGenreDirectory by lazy {
        MusicBrainzGenreDirectory(viewModelScope,{ ProviderRuntime.gateOrNull() },musicBrainzEditorialSearch)
    }

    private fun musicBrainzGenreQuery(tag: String): String? =
        if (com.music.aria.data.catalog.metadata.musicBrainzNativeGenreId(tag) != null)
            musicBrainzGenreDirectory.category(tag)?.title
        else canonicalMusicBrainzGenreLabel(tag)

    fun loadCanonicalGenre(tag: String, force: Boolean = false) {
        val query = musicBrainzGenreQuery(tag) ?: return
        val selected = canonicalAllExploreGenres.firstOrNull { it.tag == tag }
            ?: CanonicalExploreGenre(tag,query)
        // Retain a complete, fresh landing only for the exact same admitted
        // route. Cancel outstanding cursor work before a new generation starts.
        val now = System.currentTimeMillis()
        val previousAt = canonicalGenreSnapshotAtMs
        val retained = (_canonicalGenreResults.value as? UiState.Success)?.takeIf {
            canonicalGenreResultTag == tag && canonicalGenreSnapshotQuery == query &&
                canonicalGenreSnapshotLease?.isCurrent() == true && it.data.isNotEmpty() &&
                now - previousAt in 0L until 6L * 60L * 60L * 1000L
        }
        val sameAuthorizedRoute = canonicalGenreResultTag == tag && canonicalGenreSnapshotQuery == query &&
            canonicalGenreSnapshotLease?.isCurrent() == true
        if (!force && sameAuthorizedRoute && (canonicalGenreJob?.isActive == true || retained != null)) return
        val retainedPaging = _canonicalGenrePaging.value.copy(loading = false)
        val retainedArtists = _canonicalGenreArtists.value.takeIf { retained != null && it?.tag == tag }
        val retainedPopular = _canonicalGenrePopular.value.takeIf {
            retained != null && it?.tag == tag && canonicalGenrePopularLease?.isCurrent() == true
        }
        canonicalGenrePagingEpoch.invalidateAndNext()
        canonicalGenrePagingJob?.cancel()
        _canonicalGenrePaging.value = if (retained != null && retainedPaging.tag == tag)
            retainedPaging else CanonicalGenrePageSnapshot(tag = tag)
        // Full MB fallback owns artist/popularity rows exclusively. A slower
        // Apple-primary supplement from another tag must not overwrite them.
        clearCanonicalGenreSupplement()
        _musicBrainzGenreDiscovery.value = null
        val gate = ProviderRuntime.gateOrNull()
        val ticket = gate?.open(
            ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.MUSICBRAINZ,
        )
        val snapshotLease = ProviderReadLease.acquire(gate, listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
        ))
        if (ticket == null || snapshotLease == null) {
            canonicalGenreSnapshotAtMs = 0L
            canonicalGenreSnapshotQuery = null
            canonicalGenreSnapshotLease = null
            canonicalGenrePopularLease = null
            _canonicalGenrePaging.value = CanonicalGenrePageSnapshot()
            canonicalGenreResultTag = null
            canonicalGenreJob?.cancel()
            canonicalGenreEpoch.invalidateAndNext()
            _canonicalGenreArtists.value = null
            _canonicalGenrePopular.value = null
            _canonicalGenreResults.value = UiState.Success(emptyList())
            return
        }
        canonicalGenreResultTag = tag
        appleGenreJob?.cancel()
        appleGenreEpoch.invalidateAndNext()
        appleGenreActiveTag = tag
        val generation = canonicalGenreEpoch.next()
        canonicalGenreJob?.cancel()
        _canonicalGenreArtists.value = retainedArtists
        _canonicalGenrePopular.value = retainedPopular
        if (retainedPopular == null) canonicalGenrePopularLease = null
        if (retained == null) {
            canonicalGenreSnapshotAtMs = 0L
            canonicalGenreSnapshotQuery = query
            canonicalGenreSnapshotLease = snapshotLease
            _canonicalGenreResults.value = UiState.Loading
        }
        canonicalGenreJob = viewModelScope.launch(Dispatchers.IO) {
            val today = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
            val todayIso = today.toString()
            val historical = try { musicBrainzEditorialSearch.searchReleaseGroupsForTag(query, 60) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            if (!gate.accept(ticket) || !canonicalGenreEpoch.isCurrent(generation)) return@launch
            // Publish a nonempty, authorized historical landing before the
            // second rate-limited read. It has no completed snapshot TTL yet.
            // Never publish an empty interim result (which would trigger fallback).
            if (retained == null) {
                val firstPage = (historical as? MusicBrainzCatalogSearchResult.Success)
                    ?.page?.takeIf { canonicalGenreRawPageValid(it, 0, 60) }
                val firstRows = canonicalPublicGenreRows(firstPage?.items.orEmpty(), todayIso)
                if (firstRows.isNotEmpty() && gate.accept(ticket) &&
                    canonicalGenreEpoch.isCurrent(generation)) {
                    canonicalGenreSnapshotAtMs = 0L
                    canonicalGenreSnapshotQuery = query
                    canonicalGenreSnapshotLease = snapshotLease
                    _canonicalGenreResults.value = UiState.Success(firstRows)
                }
            }
            // The tag-only page can be entirely historical; query the same
            // verified tag over the recent window so 'Lançamentos' isn't
            // accidentally hidden by MusicBrainz relevance ordering.
            val recent = try {
                musicBrainzEditorialSearch.searchRecentReleaseGroupsForTag(
                    query, today.minusDays(180).toString(), todayIso, limit = 40,
                )
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
            if (!gate.accept(ticket) || !canonicalGenreEpoch.isCurrent(generation)) return@launch
            val historicalPage = (historical as? MusicBrainzCatalogSearchResult.Success)
                ?.page?.takeIf { canonicalGenreRawPageValid(it, 0, 60) }
            val historicalHits = historicalPage?.items
            val recentPage = (recent as? MusicBrainzCatalogSearchResult.Success)
                ?.page?.takeIf { canonicalGenreRawPageValid(it, 0, 40) }
            val recentHits = recentPage?.items
            // A recent-only partial read must not silently consume the
            // historical cursor. Preserve the coherent admitted landing when
            // either half of a refresh failed, without extending its age.
            val incomplete = historicalHits == null || recentHits == null
            val keepLanding = incomplete && retained != null &&
                canonicalGenreSnapshotLease?.isCurrent() == true &&
                System.currentTimeMillis() - previousAt in 0L until 6L * 60L * 60L * 1000L
            // The first visible page remains the existing bounded editorial
            // sample. A separate cursor unlocks further raw tag pages on scroll.
            if (!keepLanding && gate.accept(ticket) && canonicalGenreEpoch.isCurrent(generation)) {
                // The first source page can contain sixty verified releases
                // while the landing composer intentionally publishes forty.
                // Retain the others in the append-only rail: a cursor must
                // never silently discard rows behind the viewport limit.
                val firstPageRows = historicalPage?.items?.takeIf {
                    it.isNotEmpty() && it.size <= 60
                }
                    ?.let { hits ->
                        canonicalPublicGenreRows(hits, todayIso, maxItems = hits.size)
                    }.orEmpty()
                val freshPaging = CanonicalGenrePageSnapshot(
                    tag = tag, nextOffset = historicalPage?.nextOffset ?: 0.takeIf { historicalPage == null },
                    rows = firstPageRows, failed = historicalPage == null,
                )
                _canonicalGenrePaging.value = reconcileCanonicalGenreRefreshPaging(
                    retainedPaging.takeIf { retained != null }, freshPaging,
                )
            }
            if (!gate.accept(ticket) || !canonicalGenreEpoch.isCurrent(generation)) return@launch
            val releasesUnavailable = historicalHits == null && recentHits == null
            if (keepLanding) {
                _canonicalGenrePaging.value = retainedPaging.copy(failed = true)
            } else if (releasesUnavailable) {
                canonicalGenreSnapshotAtMs = 0L
                canonicalGenreSnapshotQuery = null
                canonicalGenreSnapshotLease = null
                _canonicalGenreResults.value = UiState.Error(
                    "Não foi possível carregar os lançamentos deste gênero.",
                )
            }
            var hits = (historicalHits.orEmpty() + recentHits.orEmpty())
                .distinctBy { it.musicBrainzId }
            var rows = canonicalPublicGenreRows(hits, todayIso)
            if (!gate.accept(ticket) || !canonicalGenreEpoch.isCurrent(generation)) return@launch
            if (!keepLanding && !releasesUnavailable) {
                canonicalGenreSnapshotAtMs = canonicalGenreSnapshotTimestamp(
                    historicalHits != null, recentHits != null, System.currentTimeMillis(),
                )
                canonicalGenreSnapshotQuery = query
                canonicalGenreSnapshotLease = snapshotLease
                _canonicalGenreResults.value = UiState.Success(rows)
            }
            // One bounded follow-up at the actual upstream date-query cursor
            // when the first landing lacks four verified recent releases.
            // Keep the historical scrolling cursor entirely independent.
            val recentOffset = recentPage?.nextOffset
            if (!keepLanding && !releasesUnavailable && recentOffset != null &&
                canonicalGenreRecentCount(rows, todayIso) < 4
            ) {
                val extra = try {
                    musicBrainzEditorialSearch.searchRecentReleaseGroupsForTag(
                        query, today.minusDays(180).toString(), todayIso, limit = 40, offset = recentOffset,
                    )
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { null }
                if (!gate.accept(ticket) || !canonicalGenreEpoch.isCurrent(generation)) return@launch
                val page = (extra as? MusicBrainzCatalogSearchResult.Success)?.page
                    ?.takeIf { canonicalGenreRawPageValid(it, recentOffset, 40) }
                if (page != null) {
                    val combined = (hits + page.items).distinctBy { it.musicBrainzId }
                    val enriched = canonicalPublicGenreRows(combined, todayIso)
                    if (canonicalGenreRecentCount(enriched, todayIso) > canonicalGenreRecentCount(rows, todayIso)) {
                        hits = combined
                        rows = enriched
                        _canonicalGenreResults.value = UiState.Success(rows)
                    }
                } else {
                    // A failed supplemental request is not a completed six-hour landing.
                    canonicalGenreSnapshotAtMs = 0L
                }
            }
            // Repair the actual dedicated album shelf, not merely an empty
            // raw Album result. At most one bounded follow-up per landing.
            if (!keepLanding && !releasesUnavailable &&
                canonicalGenreNeedsAlbumRepair(selected, rows, todayIso)
            ) {
                val additional = try {
                    musicBrainzEditorialSearch.searchAlbumReleaseGroupsForTag(query, 24)
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { null }
                if (!gate.accept(ticket) || !canonicalGenreEpoch.isCurrent(generation)) return@launch
                val albumPage = (additional as? MusicBrainzCatalogSearchResult.Success)
                    ?.page?.takeIf { canonicalGenreRawPageValid(it, 0, 24) }
                if (albumPage == null) {
                    // A failed repair is retryable, not proof of a complete landing.
                    canonicalGenreSnapshotAtMs = 0L
                } else {
                    val enriched = canonicalGenreImprovedAlbumRows(
                        selected, rows, hits, albumPage.items, todayIso,
                    )
                    if (enriched != null) {
                        rows = enriched
                        if (!gate.accept(ticket) || !canonicalGenreEpoch.isCurrent(generation)) return@launch
                        _canonicalGenreResults.value = UiState.Success(rows)
                    }
                }
            }
            // Artist-to-genre membership is sourced from this exact MusicBrainz
            // tag query, never inferred from an album title or artist spelling.
            val artists = try {
                musicBrainzEditorialSearch.searchArtistsForTag(query, 18)
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
            if (gate.accept(ticket) && canonicalGenreEpoch.isCurrent(generation) &&
                artists is MusicBrainzCatalogSearchResult.Success) {
                val rowsForGenre = artists.page.items
                    .distinctBy { it.musicBrainzId }
                    .map { hit ->
                        CanonicalCatalogSearchRow(
                            hit.musicBrainzId, CanonicalSearchKind.ARTIST, hit.name,
                            hit.disambiguation ?: hit.country,
                        )
                    }
                _canonicalGenreArtists.value =
                    CanonicalGenreArtistSnapshot(selected.tag, rowsForGenre)
            }
            // MusicBrainz verifies membership of tagged recordings. ListenBrainz
            // independently verifies popularity (listeners + listens); no
            // recording is ranked from a search score or from a release date.
            val chartTicket = gate.open(
                ProviderCapability.CHART_MOST_PLAYED, BuiltInProviderKeys.LISTENBRAINZ,
            )
            val popularityLease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.CHART_MOST_PLAYED to BuiltInProviderKeys.LISTENBRAINZ,
            ))
            val communityLease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.COMMUNITY_DISCOVERY to BuiltInProviderKeys.LASTFM,
            ))
            if (chartTicket != null || communityLease?.isCurrent() == true) {
                val tagged = try {
                    musicBrainzEditorialSearch.searchRecordingsForTag(query, 40)
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { null }
                if (!gate.accept(ticket) ||
                    !canonicalGenreEpoch.isCurrent(generation)
                ) return@launch
                val recordings = (tagged as? MusicBrainzCatalogSearchResult.Success)
                    ?.page?.items.orEmpty()
                    .filter(::isCuratedMusicBrainzRecording)
                    .map { hit ->
                        CanonicalCatalogSearchRow(
                            hit.musicBrainzId, CanonicalSearchKind.RECORDING,
                            hit.title, hit.artistDisplay, artworkUri = null,
                        coverReleaseMbid = hit.coverReleaseMbid,
                        coverGroupMbid = hit.coverGroupMbid,
                        durationMs = hit.durationMs,
                        artistCreditMbids = hit.artistCreditMbids,
                        )
                    }
                val admitted = admittedMusicBrainzGenreDiscoveryProofs(recordings)
                val editorialObservedAt = android.os.SystemClock.elapsedRealtime()
                if (communityLease?.isCurrent() == true && admitted.isNotEmpty()) {
                    // Separate child read: ListenBrainz latency or failure must not block discovery.
                    launch {
                        fun currentProofs() = if (canonicalGenreEpoch.isCurrent(generation) &&
                            canonicalGenreResultTag == tag && musicBrainzGenreQuery(tag) == query &&
                            gate.accept(ticket) && communityLease.isCurrent() &&
                            musicBrainzGenreProofFresh(editorialObservedAt, android.os.SystemClock.elapsedRealtime())
                        ) admitted else emptyList()
                        val snapshot = readLastFmGenreDiscovery(lastFmCommunityReader, tag, query,
                            BuiltInProviderKeys.MUSICBRAINZ, currentProofs = ::currentProofs)
                        currentCoroutineContext().ensureActive()
                        if (snapshot != null) {
                            val incoming = MusicBrainzGenreDiscoverySession(
                                snapshot, communityLease, generation, editorialObservedAt,
                            )
                            // Atomic update: if another generation publishes while the
                            // old request is completing, the newer session wins.
                            _musicBrainzGenreDiscovery.update { published ->
                                if (musicBrainzInitialDiscoveryCanReplace(generation, published?.generation) &&
                                    currentProofs().isNotEmpty() && snapshot.isCurrent()) incoming
                                else published
                            }
                        }
                    }
                }
                val measured = if (chartTicket == null || !gate.accept(chartTicket) || admitted.isEmpty()) null else try {
                    listenBrainzPopularityClient.recordingPopularity(
                        admitted.map { it.musicBrainzId },
                    )
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { ListenBrainzPopularityFetchResult.Unavailable }
                if (chartTicket != null && gate.accept(ticket) && gate.accept(chartTicket) &&
                    canonicalGenreEpoch.isCurrent(generation) && popularityLease?.isCurrent() == true &&
                    tagged is MusicBrainzCatalogSearchResult.Success &&
                    (measured is ListenBrainzPopularityFetchResult.Success || admitted.isEmpty())
                ) {
                    val evidence = (measured as? ListenBrainzPopularityFetchResult.Success)
                        ?.observations.orEmpty()
                    canonicalGenrePopularLease = popularityLease
                    _canonicalGenrePopular.value =
                        CanonicalGenrePopularSnapshot(selected.tag, admitted, evidence)
                }
            }
            // These MB tag results are editorial search seeds only.
            // The user-facing Explore genre tiles and album shelves are
            // populated from Apple products and their primaryGenreName.
            // Their artwork does not come from MusicBrainz/CAA. Avoid a
            // duplicate, unused archive-image enrichment pass here.
        }.also { job ->
            val unregister = gate.onRevoke(ticket) { job.cancel() }
            job.invokeOnCompletion { unregister() }
        }
    }

    /**
     * Continue the exact MusicBrainz tag query after the first genre sample.
     * The original shelves stay immutable. New verified releases are appended
     * to an independent rail, without altering Apple/Discogs priority or IDs.
     */
    fun loadMoreCanonicalGenre(tag: String) {
        val query = musicBrainzGenreQuery(tag) ?: return
        if (canonicalGenreResultTag != tag || canonicalGenreSnapshotQuery != query ||
            canonicalGenreSnapshotLease?.isCurrent() != true ||
            canonicalGenreJob?.isActive == true || _canonicalGenreResults.value !is UiState.Success
        ) return
        val current = _canonicalGenrePaging.value
        val offset = current.nextOffset ?: return
        if (current.tag != tag || current.loading ||
            canonicalGenrePagingJob?.isActive == true
        ) return
        val gate = ProviderRuntime.gateOrNull() ?: return
        val ticket = gate.open(
            ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.MUSICBRAINZ,
        ) ?: return
        val generation = canonicalGenrePagingEpoch.next()
        _canonicalGenrePaging.value = current.copy(loading = true, failed = false)
        canonicalGenrePagingJob = viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                musicBrainzEditorialSearch.searchReleaseGroupsForTag(
                    query, limit = 60, offset = offset,
                )
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { null }
            if (!gate.accept(ticket) || !canonicalGenrePagingEpoch.isCurrent(generation) ||
                canonicalGenreSnapshotLease?.isCurrent() != true ||
                canonicalGenreSnapshotQuery != query
            ) return@launch
            val page = (result as?
                MusicBrainzCatalogSearchResult.Success<MusicBrainzReleaseGroupHit>)
                ?.page
            val date = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString()
            _canonicalGenrePaging.update { snapshot ->
                if (snapshot.tag != tag || snapshot.nextOffset != offset) snapshot
                else if (page == null) snapshot.copy(loading = false, failed = true)
                else appendCanonicalGenrePage(
                    snapshot, tag, offset, 60, page, date,
                ) ?: snapshot.copy(loading = false, failed = true)
            }
        }.also { job ->
            val unregister = gate.onRevoke(ticket) {
                canonicalGenrePagingEpoch.invalidateAndNext()
                job.cancel()
                _canonicalGenrePaging.value = CanonicalGenrePageSnapshot()
            }
            job.invokeOnCompletion {
                unregister()
                if (canonicalGenrePagingEpoch.isCurrent(generation)) {
                    _canonicalGenrePaging.update {
                        if (it.tag == tag && it.loading) it.copy(loading = false)
                        else it
                    }
                }
            }
        }
    }

    fun loadCanonicalDiscoveryCatalog() {
        if (!isCanonicalDiscoverySelected()) return
        val startedNanos = System.nanoTime()
        if (canonicalDiscoveryCatalogJob?.isActive == true) return
        val generation = canonicalDiscoveryCatalogEpoch.next()
        canonicalDiscoveryCatalogJob?.cancel()
        _canonicalDiscoveryCatalog.value = UiState.Loading
        canonicalDiscoveryCatalogJob = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            // The Home owns two independent sorts of evidence. Room editorial
            // rows come ONLY from the provider's discography capability; local
            // and configured personal-server assets remain visible after opt-out.
            val editorialLease = canonicalMusicBrainzDetailLease(ProviderRuntime.gateOrNull())
            val personalProviders = {
                (setOf("local-mediastore") +
                    configuredCanonicalPersonalProviderKeys(app).filter { key ->
                        isCanonicalPersonalProviderCurrentlyAuthorized(app, key)
                    }).toSet()
            }
            val state: UiState<List<CanonicalCatalogSearchRow>> = try {
                val cache = MusicBrainzCachedSearchRepository(
                    CanonicalCatalogDatabase.get(app),
                    personalProviderKeys = personalProviders,
                )
                val snapshot = cache.search(
                    query = "",
                    limits = MusicBrainzCachedSearchLimits(
                        artists = 12, groups = 300, releases = 300, recordings = 100,
                    ),
                    capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                )
                val rows = buildList {
                    snapshot.artists.forEach { hit ->
                        add(CanonicalCatalogSearchRow(
                            hit.musicBrainzId, CanonicalSearchKind.ARTIST, hit.name,
                            hit.disambiguation ?: hit.country, fromOfflineCache = true,
                        ))
                    }
                    snapshot.groups.forEach { hit ->
                        add(CanonicalCatalogSearchRow(
                            hit.musicBrainzId, CanonicalSearchKind.RELEASE_GROUP, hit.title,
                            hit.artistDisplay ?: hit.primaryType, fromOfflineCache = true,
                            releaseDate = hit.firstReleaseDate, releaseKind = hit.primaryType,
                            secondaryTypes = hit.secondaryTypes,
                            artworkUri = canonicalPublicWithoutLegacyArchiveArtwork(hit.artworkUri),
                        ))
                    }
                    snapshot.releases.filter(::isCuratedMusicBrainzRelease).forEach { hit ->
                        add(CanonicalCatalogSearchRow(
                            hit.musicBrainzId, CanonicalSearchKind.RELEASE, hit.title,
                            listOfNotNull(hit.artistDisplay, hit.country, hit.releaseDate)
                                .joinToString(" · "),
                            fromOfflineCache = true, releaseDate = hit.releaseDate,
                            artworkUri = canonicalPublicWithoutLegacyArchiveArtwork(hit.artworkUri),
                        ))
                    }
                    snapshot.recordings.forEach { hit ->
                        if (hit.musicBrainzId !in snapshot.recordingMbidsWithAssets &&
                            !isCuratedMusicBrainzRecording(hit)
                        ) return@forEach
                        add(CanonicalCatalogSearchRow(
                            hit.musicBrainzId, CanonicalSearchKind.RECORDING, hit.title,
                            hit.artistDisplay,
                            hasCatalogedAsset =
                                hit.musicBrainzId in snapshot.recordingMbidsWithAssets,
                            fromOfflineCache = true,
                        ))
                    }
                }.distinctBy { it.kind to it.musicBrainzId }
                UiState.Success(rows)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                UiState.Error(text(R.string.canonical_discovery_cache_error))
            }
            fun visibleCache(): UiState<List<CanonicalCatalogSearchRow>> =
                if (editorialLease?.isCurrent() == true) state
                else UiState.Success(
                    (state as? UiState.Success)?.data.orEmpty()
                        .filter { it.kind == CanonicalSearchKind.RECORDING &&
                            it.hasCatalogedAsset },
                )
            // Keep the catalog in Loading until independent local + Server
            // candidates have been read. Publishing an empty metadata cache
            // first used to flash a false "no catalog" screen on YT opt-out,
            // even when available server audio was about to populate Home.
            // MediaStore is scanned off-main and independent of the MusicBrainz
            // cache: a fresh YT-off installation must not render a blank Home
            // just because no public MBID has been looked up yet.
            // Run the independent Room server snapshot alongside MediaStore
            // instead of serially holding back the first Home shelves.
            val remoteDeferred = async(Dispatchers.IO) {
                try {
                    val eligibleRemote = configuredCanonicalPersonalProviderKeys(app)
                        .filter { it.startsWith("opensubsonic:") || it.startsWith("jellyfin:") }
                    CanonicalCatalogDatabase.get(app).catalogDao()
                        .searchCanonicalRemoteServerAssets(
                            "", limit = 400, providerKeys = eligibleRemote,
                        )
                        .filter {
                            isCanonicalPersonalProviderCurrentlyAuthorized(app, it.providerKey)
                        }
                        .distinctBy { it.providerKey to it.mediaAssetId }
                        .map { row ->
                            CanonicalServerSearchRow(
                                recordingId = row.recordingId,
                                mediaAssetId = row.mediaAssetId,
                                providerKey = row.providerKey,
                                title = row.title,
                                artistDisplay = row.artistDisplay,
                                artworkUri = row.artworkUri,
                            )
                        }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            }
            val picks = try {
                val local = if (LocalMediaRepository.hasStoragePermission(app)) {
                    LocalMediaRepository.getLocalMusic(app)
                } else emptyList()
                val downloaded = Downloads.getDownloadedSongs(app)
                (local + downloaded)
                    .filter { com.music.aria.ui.isPlayableLocalPick(it) }
                    .distinctBy { it.localUri }
                    .take(500)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (canonicalDiscoveryCatalogEpoch.isCurrent(generation) && isCanonicalDiscoverySelected()) {
                _canonicalHomeLocalPicks.value = picks
            }

            // A valid Server MediaAsset can populate "Escolha a dedo" even when
            // MediaStore is empty and MusicBrainz has not been searched yet.
            // This DAO projection omits stream URLs and provider-native IDs.
            val remotePicks = remoteDeferred.await()
            if (canonicalDiscoveryCatalogEpoch.isCurrent(generation) &&
                isCanonicalDiscoverySelected()
            ) {
                _canonicalHomeRemotePicks.value = remotePicks
                val verifiedCache = visibleCache()
                _canonicalDiscoveryCatalog.value = verifiedCache
                val count = (verifiedCache as? UiState.Success)?.data?.size ?: 0
                recordCanonicalLoadTiming("home_initial_sections", startedNanos,
                    count + picks.size + remotePicks.size)
            }

            val popularMbids = try {
                val listening = ListeningEventDatabase.get(app).listeningEventDao()
                val dao = CanonicalCatalogDatabase.get(app).catalogDao()
                val since = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
                val popular = listening.recentPopularRecordings(
                    sinceEpochMs = since, limit = 40,
                )
                // The local Room join is by canonical RecordingId and actual
                // persisted URI, never by artist/title/legacy YouTube handle.
                val localByRecording = dao.localRows(
                    localProvider = "local-mediastore",
                    youtubeProvider = "youtube", recordingEntityType = "recording",
                ).groupBy { it.recordingId }
                val songsByUri = picks.associateBy { it.localUri }
                val trendingLocal = popular.mapNotNull { entry ->
                    localByRecording[entry.recordingId].orEmpty()
                        .firstNotNullOfOrNull { asset ->
                            songsByUri[asset.uri]?.takeIf {
                                com.music.aria.ui.isPlayableLocalPick(it)
                            }
                        }
                }.distinctBy { it.localUri }
                if (canonicalDiscoveryCatalogEpoch.isCurrent(generation) &&
                    isCanonicalDiscoverySelected()
                ) {
                    _canonicalTrendingLocalSongs.value = trendingLocal
                }
                popular.mapNotNull { entry ->
                    dao.externalIdentitiesForEntity(
                        provider = "musicbrainz", entityType = "recording",
                        entityId = entry.recordingId,
                    ).firstOrNull()?.externalId
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (canonicalDiscoveryCatalogEpoch.isCurrent(generation) && isCanonicalDiscoverySelected()) {
                _canonicalTrendingRecordingMbids.value = popularMbids
                // The alphabetical cached Recording search is only a browse
                // preview. A well-played Recording can lie outside that page.
                // Add it from the EXISTING trusted recording/MBID claim only;
                // never infer identity by matching title or artist.
                val indexed = (visibleCache() as? UiState.Success)?.data.orEmpty()
                val seen = indexed.mapTo(HashSet()) { it.kind to it.musicBrainzId }
                val trendingRows = try {
                    val dao = CanonicalCatalogDatabase.get(app).catalogDao()
                    val available = dao.musicBrainzRecordingMbidsWithPersonalAssets(
                        popularMbids, personalProviders().toList(),
                    ).toSet()
                    popularMbids
                        .filter { it in available && (CanonicalSearchKind.RECORDING to it) !in seen }
                        .mapNotNull { mbid ->
                            val id = dao.entityIdForExternalIdentity("musicbrainz", "recording", mbid)
                                ?: return@mapNotNull null
                            val recording = dao.recordingById(id) ?: return@mapNotNull null
                            CanonicalCatalogSearchRow(
                                musicBrainzId = mbid, kind = CanonicalSearchKind.RECORDING,
                                title = recording.title, subtitle = recording.artistDisplay,
                                hasCatalogedAsset = true, fromOfflineCache = true,
                            )
                        }.toList()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                if (canonicalDiscoveryCatalogEpoch.isCurrent(generation) &&
                    isCanonicalDiscoverySelected() && visibleCache() is UiState.Success
                ) {
                    _canonicalDiscoveryCatalog.value = UiState.Success(
                        (indexed + trendingRows).distinctBy { it.kind to it.musicBrainzId },
                    )
                }
            }
            // These MusicBrainz discovery rows only supply identity and
            // title hints; native canonical Home renders Apple-confirmed
            // album cards exclusively. Do not prefetch CAA covers for a
            // hidden metadata feed. Exact MB detail still has its own
            // guarded artwork transition until CAA retirement is complete.
        }
    }

    private fun onCanonicalDiscoveryModeChanged(enabled: Boolean) {
        if (!enabled) {
            appleMusicWebEditorialUi.clear()
            appleMusicWebDetailNavigation.clear()
        }
        _usesCanonicalDiscovery.value = enabled
        cancelDiscoveryRequests()
        _home.value = UiState.Loading
        _explore.value = UiState.Loading
        _moodGenreShelves.value = UiState.Loading
        _selectedMoodGenre.value = null
        if (enabled) loadCanonicalDiscoveryCatalog()
        loadHome()
        loadExplore()
    }

    /** Stop all work owned by the old mode and invalidate responses already on the wire. */
    private fun cancelDiscoveryRequests() {
        homeLoadJob?.cancel()
        homePagingJob?.cancel()
        homeRefreshJob?.cancel()
        exploreLoadJob?.cancel()
        exploreRefreshJob?.cancel()
        moodGenreRequestJob?.cancel()
        moodGenreArtworkJob?.cancel()
        canonicalDiscoveryCatalogJob?.cancel()
        homeLoadGeneration.invalidateAndNext()
        exploreLoadGeneration.invalidateAndNext()
        canonicalDiscoveryCatalogEpoch.invalidateAndNext()
        homeContinuation = null
        homeSeenTitles.clear()
        _homeLoadingMore.value = false
        _homePendingShelves.value = 0
        _homeRecentlyPlayedLoading.value = false
        _refreshing.value = _refreshing.value - Feed.HOME - Feed.EXPLORE
    }

    /** Stop account/library prefetch after YouTube is opted out, preserving cached rows. */
    private fun cancelLegacyYouTubeAccountRequests() {
        accountLoadJob?.cancel()
        libraryLoadJob?.cancel()
        libraryRefreshJob?.cancel()
        playlistsLoadJob?.cancel()
        likedSyncJob?.cancel()
        historyLoadJob?.cancel()
        if (_library.value is UiState.Loading) {
            _library.value = libraryStateBeforeLoad
                ?.takeUnless { it is UiState.Loading }
                ?: UiState.Error(text(R.string.legacy_library_youtube_disabled))
        }
        libraryStateBeforeLoad = null
        if (_history.value is UiState.Loading) {
            historyStateBeforeLoad?.let { _history.value = it }
        }
        historyStateBeforeLoad = null
        libraryStale = true
        _playlistsLoading.value = false
        _refreshing.value = _refreshing.value - Feed.LIBRARY
    }

    init {
        startSearchPipeline()
        viewModelScope.launch {
            combine(discogsNativeCatalog.artists,discogsNativeCatalog.releaseSearch) { a,b -> a to b }
                .collect { (a,b) ->
                    val query = catalogDiscogsQuery ?: return@collect
                    if (a != null && b != null && a !is UiState.Loading && b !is UiState.Loading &&
                        _searchSource.value == SearchSource.CANONICAL && _query.value.trim() == query &&
                        searchSubmitted && BuiltInProviderKeys.APPLE_MUSIC_WEB in eligibleCatalogSearchProviders())
                        routeCatalogFilterFromExistingSearch(query)
                }
        }
        ProviderRuntime.state?.let { snapshots ->
            viewModelScope.launch {
                var previous = eligibleCatalogSearchProviders()
                var previousEditorial = eligibleEditorialProviders()
                var previousDiscogs = ProviderRuntime.gateOrNull()?.open(
                    ProviderCapability.EDITION_METADATA, BuiltInProviderKeys.DISCOGS,
                ) != null
                snapshots.collect {
                    discogsNativeCatalog.purgeRevoked()
                    appleMusicWebEditorialUi.purgeRevoked()
                    musicBrainzGenreDirectory.purgeRevoked()
                    itunesGenreDiscoverySession.purgeRevoked()
                    itunesGenreVerifiedRecordings.purgeRevoked()
                    amsCountryCharts.purgeRevoked()
                    amsDailyCharts.purgeRevoked()
                    amsDailyCharts.load()
                    appleMusicWebDetailNavigation.purgeRevoked()
                    // The exact Apple artist portrait is a separate capability.
                    // Remove its enrichment without dropping the native discography.
                    if (appleArtistHeroLease?.isCurrent() == false) {
                        appleArtistHeroJob?.cancel()
                        appleArtistHeroLease = null
                        val selected = _appleArtistNavigation.value
                        activeAppleArtistHeroArt = selected?.artworkUri
                        _appleEditorialArtistDetail.update { state ->
                            if (state is UiState.Success && selected != null)
                                UiState.Success(appleArtistDetailWithoutExternalPortrait(state.data, selected))
                            else state
                        }
                    }
                    // iTunes artist pages survive without MusicBrainz. If
                    // the optional verified crosswalk loses consent, remove
                    // only its MB identity evidence, never Apple releases.
                    if (ProviderRuntime.gateOrNull()?.open(
                            ProviderCapability.IDENTITY, BuiltInProviderKeys.MUSICBRAINZ,
                        ) == null
                    ) {
                        appleArtistRelationJob?.cancel()
                        activeAppleArtistLinkedMbid = null
                        _appleEditorialArtistDetail.update { state ->
                            if (state !is UiState.Success ||
                                state.data.verifiedMusicBrainzArtistMbid == null
                            ) state else UiState.Success(state.data.copy(
                                verifiedMusicBrainzArtistMbid = null,
                            ))
                        }
                    }
                    val nextEditorial = eligibleEditorialProviders()
                    val currentGate = ProviderRuntime.gateOrNull()
                    if (sitewideChartLease?.isCurrent() == false ||
                        sitewideIdentityLease?.isCurrent() == false) clearCanonicalSitewide()
                    if (worldwideReleaseRequestLease?.isCurrent() == false ||
                        worldwideReleaseSnapshotLease?.isCurrent() == false) clearCanonicalWorldwideEditorial()
                    if (appleHomeRequestLease?.isCurrent() == false) clearAppleHomeEditorial()
                    if (appleGenreRequestLease?.isCurrent() == false) clearAppleGenreEditorial()
                    if (canonicalGenrePopularLease?.isCurrent() == false) {
                        canonicalGenrePopularLease = null
                        _canonicalGenrePopular.value = null
                    }
                    if (genreSupplementTicket?.let { currentGate?.accept(it) != true } == true) {
                        clearCanonicalGenreSupplement()
                    } else if (genreSupplementChartTicket?.let { currentGate?.accept(it) != true } == true) {
                        // The artist membership is still independently authorized.
                        genreSupplementChartTicket = null
                        _canonicalGenrePopular.value = null
                    }
                    val nextDiscogs = ProviderRuntime.gateOrNull()?.open(
                        ProviderCapability.EDITION_METADATA, BuiltInProviderKeys.DISCOGS,
                    ) != null
                    val externalProofRevoked =
                        (BuiltInProviderKeys.MUSICBRAINZ in previousEditorial &&
                            BuiltInProviderKeys.MUSICBRAINZ !in nextEditorial) ||
                        (previousDiscogs && !nextDiscogs)
                    previousDiscogs = nextDiscogs
                    if (externalProofRevoked) {
                        val baseline = appleAlbumNativeBaseline
                        _appleEditorialDetail.update { state ->
                            if (state is UiState.Success) UiState.Success(
                                appleEditionDetailWithoutExternalEvidence(state.data, baseline),
                            ) else state
                        }
                    }
                    if (BuiltInProviderKeys.ITUNES in previousEditorial &&
                        BuiltInProviderKeys.ITUNES !in nextEditorial
                    ) {
                        // Revocation must close the source-native ARTIST route
                        // as well as the ALBUM route. Neither may keep a stale
                        // page shell after iTunes discography consent is lost.
                        backAppleEditorialAlbum()
                        backAppleEditorialArtist()
                    }
                    if (nextEditorial != previousEditorial) {
                        val restoreMbCache = BuiltInProviderKeys.MUSICBRAINZ !in
                            previousEditorial &&
                            BuiltInProviderKeys.MUSICBRAINZ in nextEditorial
                        previousEditorial = nextEditorial
                        _catalogEditorialOrder.value = dynamicCatalogEditorialOrder(nextEditorial)
                        if (BuiltInProviderKeys.MUSICBRAINZ !in nextEditorial) {
                            // These pages contain source-owned MB discography,
                            // never the personal MediaAssets that share MBIDs.
                            clearCanonicalCatalogNavigation()
                            _detailStack.update { pages ->
                                pages.filterNot { it.browseId.startsWith("catalog:") }
                            }
                            clearCanonicalWorldwideEditorial()
                            _canonicalDiscoveryCatalog.update { current ->
                                if (current is UiState.Success) UiState.Success(
                                    current.data.filter { row ->
                                        row.kind == CanonicalSearchKind.RECORDING &&
                                            row.hasCatalogedAsset
                                    },
                                ) else UiState.Success(emptyList())
                            }
                            canonicalGenreJob?.cancel()
                            canonicalGenreEpoch.invalidateAndNext()
                            canonicalGenrePagingEpoch.invalidateAndNext()
                            canonicalGenrePagingJob?.cancel()
                            _canonicalGenrePaging.value = CanonicalGenrePageSnapshot()
                            canonicalGenreSnapshotAtMs = 0L
                            canonicalGenreSnapshotQuery = null
                            canonicalGenreSnapshotLease = null
                            canonicalGenrePopularLease = null
                            clearCanonicalGenreSupplement()
                            _canonicalGenreArtists.value = null
                            _canonicalGenrePopular.value = null
                            _musicBrainzGenreDiscovery.value = null
                            _canonicalGenreResults.value = UiState.Success(emptyList())
                            canonicalGenreResultTag = null
                        }
                        // Apple Home now owns its native genre sample outright:
                        // revoking MusicBrainz MUST NOT evict Apple cards or
                        // cancel its independent editorial work.
                        if (BuiltInProviderKeys.ITUNES !in nextEditorial) {
                            clearAppleHomeEditorial()
                            clearAppleGenreEditorial()
                        }
                        if (restoreMbCache && isCanonicalDiscoverySelected()) {
                            canonicalDiscoveryCatalogJob?.cancel()
                            canonicalDiscoveryCatalogEpoch.invalidateAndNext()
                            loadCanonicalDiscoveryCatalog()
                        }
                    }
                    val next = eligibleCatalogSearchProviders()
                    if (next != previous) {
                        appleMusicWebSearchUi.clear()
                        previous = next
                        // Never reuse rows fetched under an earlier permission/order epoch.
                        catalogAppleQuery = null
                        catalogMusicBrainzQuery = null
                        if (searchSubmitted && _searchSource.value == SearchSource.CANONICAL &&
                            _query.value.isNotBlank()
                        ) runVerifiedCatalogSearch(_query.value.trim())
                    }
                }
            }
        }
        if (_searchSource.value == SearchSource.YOUTUBE) {
            suggestPipelineJob = startSuggestPipeline()
            typeaheadPipelineJob = startTypeaheadMediaPipeline()
        }
        viewModelScope.launch {
            combine(
                AppSettings.canonicalDiscoveryEnabled,
                SourceRegistry.configs,
            ) { explicitlyEnabled, configs -> explicitlyEnabled to configs }
                .distinctUntilChanged().collect { (explicitlyEnabled, configs) ->
                if (!isYouTubeSourceEnabled(configs)) {
                    cancelLegacyYouTubeAccountRequests()
                }
                val enabled = shouldUseCanonicalDiscovery(explicitlyEnabled, configs)
                if (_usesCanonicalDiscovery.value != enabled) {
                    onCanonicalDiscoveryModeChanged(enabled)
                }
                val nextSearchSource = if (searchSourceExplicitlySelected) {
                    effectiveSearchSource(_searchSource.value, configs)
                } else {
                    defaultDiscoverySearchSource(explicitlyEnabled, configs)
                }
                if (nextSearchSource != _searchSource.value) {
                    switchSearchSource(nextSearchSource)
                }
            }
        }
        loadHome()
        loadExplore()
        if (shouldPrefetchLegacyYouTubeAccountData(
                signedIn = _signedIn.value,
                canonicalDiscoveryEnabled = AppSettings.canonicalDiscoveryEnabled.value,
                configs = SourceRegistry.configs.value,
            )
        ) {
            loadLibrary()
            loadAccount()
            loadPlaylists()
        }
        viewModelScope.launch {
            BoundedContextRequests.snapshot.collect { snapshot ->
                snapshot?.let(::applyBoundedContextSnapshot)
            }
        }
        viewModelScope.launch {
            AppSettings.filterNonMusicAudio.drop(1).collect {
                if (_detailStack.value.any { page -> page.browseId == "local:all" }) {
                    reloadLocalDetail("local:all")
                }
            }
        }
        viewModelScope.launch {
            // Emptied from Settings while the folder sits open underneath.
            AudioCache.contentsChanged.drop(1).collect {
                if (_detailStack.value.any { page -> page.browseId == CACHE_FOLDER_BROWSE_ID }) {
                    reloadLocalDetail(CACHE_FOLDER_BROWSE_ID)
                }
            }
        }
        viewModelScope.launch {
            AppSettings.webdavUrl.drop(1).collect {
                reloadRemoteDetail(com.music.aria.data.webdav.WebDavConfig.BROWSE_ID)
            }
        }
        viewModelScope.launch {
            combine(
                AppSettings.smbHost,
                AppSettings.smbShare,
                AppSettings.smbBasePath,
                AppSettings.smbUsername,
                AppSettings.smbPassword,
            ) { fields -> fields.toList() }
                .drop(1)
                .debounce(300)
                .collect { reloadRemoteDetail(com.music.aria.data.smb.SmbConfig.BROWSE_ID) }
        }
        viewModelScope.launch {
            // A leftover APK only means "Install Now" for the session that
            // downloaded it — see AppUpdateChecker.clearCache.
            AppUpdateChecker.clearCache(getApplication())
            AppUpdateChecker.check()
        }
    }

    /**
     * Whether a play has been registered since the home feed was last fetched.
     *
     * The feed leads with listening history, so it's out of date the moment a
     * track starts — but re-fetching there would rearrange the page under
     * whoever is reading it, and the tab is usually in the background anyway.
     * It's re-fetched when the tab is next opened instead.
     */
    private var homeStale = false

    /** Call when the home tab becomes visible. */
    fun onHomeShown() {
        if (!homeStale) return
        homeStale = false
        // A first load already in flight will pick the new play up by itself.
        if (_home.value is UiState.Success) refresh(Feed.HOME)
    }

    /** Historical Google account data stays on disk; it is no longer fetched. */
    fun loadAccount() {
        accountLoadJob?.cancel()
        _account.value = null
    }

    /** Only canonical discovery is a live refresh source in this build. */
    fun refresh(feed: Feed) {
        if (feed in _refreshing.value) return
        _refreshing.value = _refreshing.value + feed
        viewModelScope.launch {
            try {
                when (feed) {
                    Feed.HOME, Feed.EXPLORE -> {
                        loadCanonicalDiscoveryCatalog()
                        loadCanonicalWorldwideReleases(force = true)
                    }
                    Feed.LIBRARY -> loadLibrary()
                }
            } finally {
                _refreshing.value = _refreshing.value - feed
            }
        }
    }

    fun loadExplore() {
        _explore.value = UiState.Success(emptyList())
        loadCanonicalDiscoveryCatalog()
        loadCanonicalWorldwideReleases()
    }

    /** An old YouTube category link has no valid provider-backed destination. */
    fun openMoodGenre(@Suppress("UNUSED_PARAMETER") item: MoodGenre) {
        moodGenreRequestJob?.cancel()
        _selectedMoodGenre.value = null
        _moodGenreShelves.value = UiState.Error(text(R.string.nothing_to_explore))
    }

    fun closeMoodGenre(): Boolean {
        if (_selectedMoodGenre.value == null) return false
        moodGenreRequestJob?.cancel()
        exploreLoadGeneration.invalidateAndNext()
        _selectedMoodGenre.value = null
        return true
    }

    fun clearDetail() {
        appleMusicWebDetailNavigation.clear()
        if (_detailStack.value.isNotEmpty()) _detailStack.value = emptyList()
    }

    fun loadHome() {
        homeLoadJob?.cancel()
        homePagingJob?.cancel()
        homeLoadGeneration.invalidateAndNext()
        _home.value = UiState.Success(emptyList())
        homeContinuation = null
        homeSeenTitles.clear()
        _homeLoadingMore.value = false
        _homeRecentlyPlayedLoading.value = false
        _homePendingShelves.value = 0
        loadCanonicalDiscoveryCatalog()
        loadCanonicalWorldwideReleases()
    }

    fun loadMoreHome() {
        homeContinuation = null
        _homeLoadingMore.value = false
    }

    /** Legacy account library is historical; the unified library is native. */
    fun loadLibrary() {
        libraryLoadJob?.cancel()
        _library.value = UiState.Error(text(R.string.legacy_library_youtube_disabled))
    }

    /** The dedicated listening store owns recent playback, not YouTube. */
    fun loadHistory() {
        historyLoadJob?.cancel()
        _history.value = UiState.Error(text(R.string.history_empty))
    }

    /** Recent searches, kept on device as rich entity records. */
    val searchHistory: StateFlow<List<SearchHistoryEntity>> = SearchHistory.recent

    /**
     * Records a full entity payload in the history — used when the user taps
     * a suggestion, result row, or typeahead card so the recents list shows
     * real artwork and metadata instead of raw text.
     */
    fun recordEntity(entity: SearchHistoryEntity) = SearchHistory.record(entity)

    /**
     * Records a track entity from a search hit.
     * Checks _typeaheadResults first (live media while typing), then _results
     * (committed search). Falls back to recording the raw query if no song data
     * is available.
     */
    fun recordSearch() {
        val q = _query.value.trim()
        if (q.isEmpty()) return
        // Prefer typeahead results — they are live and always available while typing.
        val fromTypeahead = _typeaheadResults.value.firstOrNull {
            it is SearchResult.TopTrack || it is SearchResult.Track
        }
        if (fromTypeahead is SearchResult.Track) {
            recordEntity(SearchHistoryEntity(
                id = fromTypeahead.song.videoId,
                title = fromTypeahead.song.title,
                subtitle = listOfNotNull(fromTypeahead.song.artist).joinToString(" · "),
                artworkUrl = fromTypeahead.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
            return
        }
        if (fromTypeahead is SearchResult.TopTrack) {
            recordEntity(SearchHistoryEntity(
                id = fromTypeahead.song.videoId,
                title = fromTypeahead.song.title,
                subtitle = listOfNotNull(fromTypeahead.song.artist).joinToString(" · "),
                artworkUrl = fromTypeahead.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
            return
        }
        // Fall back to committed search results.
        val topResult = (_results.value as? UiState.Success)?.data?.firstOrNull {
            it is SearchResult.TopTrack || it is SearchResult.Track
        }
        if (topResult is SearchResult.Track) {
            recordEntity(SearchHistoryEntity(
                id = topResult.song.videoId,
                title = topResult.song.title,
                subtitle = listOfNotNull(topResult.song.artist).joinToString(" · "),
                artworkUrl = topResult.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
        } else if (topResult is SearchResult.TopTrack) {
            recordEntity(SearchHistoryEntity(
                id = topResult.song.videoId,
                title = topResult.song.title,
                subtitle = listOfNotNull(topResult.song.artist).joinToString(" · "),
                artworkUrl = topResult.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
        } else {
            // Fallback: record as a raw-text entity for backwards compatibility
            recordEntity(SearchHistoryEntity(
                id = "q:$q",
                title = q,
                subtitle = "",
                artworkUrl = null,
                entityType = EntityType.TRACK,
            ))
        }
    }

    /**
     * Runs a term the user picked out of a list rather than typed — a recent
     * search, or one of [suggestions] — and floats it to the top of the
     * history. Picking is as deliberate as submitting, so it searches on the
     * spot.
     *
     * Recording happens downstream via [recordSearch] when the user actually
     * interacts with a result (taps a song, album, or artist card), which
     * ensures the saved entity carries real artwork and metadata instead of
     * a blank placeholder.
     */
    fun searchFor(term: String) {
        _query.value = term
        val allowed = effectiveSearchSource(_searchSource.value, SourceRegistry.configs.value)
        if (allowed != _searchSource.value) switchSearchSource(allowed, rerunCurrentQuery = false)
        searchSubmitted = true
        _searchCommitted.value = true
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        // A saved search/suggestion must stay in its selected namespace.
        // Never send a MusicBrainz query to YouTube or interpret an MBID as a
        // bare videoId. Only actual YouTube searches use anonymous history.
        when (_searchSource.value) {
            SearchSource.YOUTUBE -> {
                runSearch(anonymous = true)
                runAddonSearch(term.trim(), recordHistory = false)
            }
            SearchSource.CANONICAL -> {
                SearchHistory.recordCanonicalQuery(term)
                runVerifiedCatalogSearch(term.trim())
            }
            SearchSource.ADDONS -> runAddonSearch(term.trim())
            SearchSource.LIBRARY -> loadLibrarySongs()
        }
    }

    fun removeSearch(id: String) = SearchHistory.remove(id)

    fun clearSearchHistory() = SearchHistory.clear()

    fun onQueryChange(newValue: String) {
        val effective = effectiveSearchSource(_searchSource.value, SourceRegistry.configs.value)
        if (_query.value != newValue) {
            appleMusicWebSearchUi.clear()
            catalogDiscogsQuery = null
        }
        _query.value = newValue
        if (effective != _searchSource.value) {
            switchSearchSource(effective, rerunCurrentQuery = false)
        }
        if (newValue.isBlank()) {
            searchSubmitted = false
        _searchCommitted.value = false
            _suggestions.value = emptyList()
            _typeaheadResults.value = emptyList()
            _results.value = null
            addonSearchJob?.cancel()
            _addonResults.value = null
            serverSearchJob?.cancel()
            _serverResults.value = null
            canonicalSearchJob?.cancel()
            canonicalTypeaheadJob?.cancel()
            appleEditorialSearchJob?.cancel()
            appleArtistSearchJob?.cancel()
            appleTrackSearchJob?.cancel()
            resetApplePublicSearchPaging()
            backAppleEditorialAlbum()
            backAppleEditorialArtist()
            _appleEditorialResults.value = null
            _appleEditorialArtists.value = null
            _appleEditorialTracks.value = null
            resetCanonicalSearchPagination()
            _canonicalResults.value = null
            clearCanonicalCatalogNavigation()
            // The list is about to switch from search results to recent
            // searches (or the empty state) — without this it can keep
            // whatever scroll offset the results list was left at, landing
            // the new, much shorter list somewhere other than the top.
            _searchScrollReset.value += 1
            return
        }
        // Reset the submission gate so typeahead pipelines fire again.
        serverSearchJob?.cancel()
        _serverResults.value = null
        addonSearchJob?.cancel()
        _addonResults.value = null
        searchSubmitted = false
        _searchCommitted.value = false
        if (_searchSource.value == SearchSource.CANONICAL) {
            // A stale metadata result must not appear under a new query.
            canonicalSearchJob?.cancel()
            canonicalTypeaheadJob?.cancel()
            appleEditorialSearchJob?.cancel()
            appleArtistSearchJob?.cancel()
            appleTrackSearchJob?.cancel()
            resetApplePublicSearchPaging()
            backAppleEditorialAlbum()
            backAppleEditorialArtist()
            _appleEditorialResults.value = null
            _appleEditorialArtists.value = null
            _appleEditorialTracks.value = null
            resetCanonicalSearchPagination()
            _canonicalResults.value = null
            clearCanonicalCatalogNavigation()
            // Public typeahead is text/taxonomy only until verified after submit.
        }
        // The Library source answers from the device on every keystroke (see
        // [libraryResults]); YouTube's completions have nothing to add to it.
        if (_searchSource.value != SearchSource.YOUTUBE) return
        // While typing, surface text completions — the pipeline already feeds
        // them through [suggestRequests] and publishes results via typeahead.
        suggestRequests.tryEmit(newValue)
    }

    /**
     * Commits the current query text: clears suggestions/typeahead, runs the
     * full search, and records the term in history for future recall.
     */
    fun submitSearch() {
        val allowed = effectiveSearchSource(_searchSource.value, SourceRegistry.configs.value)
        if (allowed != _searchSource.value) switchSearchSource(allowed, rerunCurrentQuery = false)
        val q = _query.value.trim()
        if (q.isEmpty() || _searchSource.value == SearchSource.LIBRARY) return
        searchSubmitted = true
        _searchCommitted.value = true
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        if (_searchSource.value == SearchSource.ADDONS) {
            runAddonSearch(q)
            return
        }
        if (_searchSource.value == SearchSource.CANONICAL) {
            SearchHistory.recordCanonicalQuery(q)
            runVerifiedCatalogSearch(q)
            return
        }
        runSearch(anonymous = false)
        runAddonSearch(q, recordHistory = false)
    }

    /**
     * Fast typeahead from identities already indexed on this phone. Public
     * MusicBrainz has a shared 1 req/s budget: never send a request on each
     * keystroke. Submitting the query performs the explicit live search.
     */
    /** One IO-only typed Room lookup shared by typeahead and submitted search.
     * Local matches can paint immediately while MusicBrainz's global rate limit
     * meters the subsequent artist/recording/group/release HTTP requests. */
    private suspend fun canonicalCachedSearchRows(
        query: String,
    ): List<CanonicalCatalogSearchRow> {
            val policy = ProviderRuntime.gateOrNull()
            val ticket = policy?.open(
                ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.MUSICBRAINZ,
            ) ?: return emptyList()
            return try {
                val cached = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    val snapshot = MusicBrainzCachedSearchRepository(
                        CanonicalCatalogDatabase.get(app),
                        personalProviderKeys = {
                            (setOf("local-mediastore") +
                                configuredCanonicalPersonalProviderKeys(app).filter { key ->
                                    isCanonicalPersonalProviderCurrentlyAuthorized(app, key)
                                }).toSet()
                        },
                    ).search(query, MusicBrainzCachedSearchLimits(
                        artists = 6, groups = 6, releases = 6, recordings = 8,
                    ), capability = ProviderCapability.CATALOG_SEARCH)
                    buildList {
                        publicMusicBrainzArtistRows(query, snapshot.artists).forEach { artist ->
                            add(CanonicalCatalogSearchRow(
                                artist.musicBrainzId, CanonicalSearchKind.ARTIST,
                                artist.name, artist.disambiguation ?: artist.country,
                                fromOfflineCache = true,
                            ))
                        }
                        canonicalCuratedCachedMusicBrainzGroups(
                            snapshot.groups,
                        ).filter { publicMusicBrainzWorkMatches(query, it.title, it.artistDisplay) }
                            .forEach { group ->
                            add(CanonicalCatalogSearchRow(
                                group.musicBrainzId, CanonicalSearchKind.RELEASE_GROUP,
                                group.title, group.artistDisplay ?: group.primaryType,
                                releaseDate = group.firstReleaseDate, releaseKind = group.primaryType,
                                secondaryTypes = group.secondaryTypes,
                                fromOfflineCache = true,
                            ))
                        }
                        snapshot.releases.filter(::isCuratedMusicBrainzRelease)
                            .filter { publicMusicBrainzWorkMatches(query, it.title, it.artistDisplay) }.forEach { release ->
                            add(CanonicalCatalogSearchRow(
                                release.musicBrainzId, CanonicalSearchKind.RELEASE,
                                release.title,
                                listOfNotNull(release.artistDisplay, release.country, release.releaseDate)
                                    .joinToString(" · "),
                                fromOfflineCache = true,
                            ))
                        }
                        snapshot.recordings.filter(::isCuratedMusicBrainzRecording)
                            .filter { publicMusicBrainzWorkMatches(query, it.title, it.artistDisplay) }.forEach { recording ->
                            add(CanonicalCatalogSearchRow(
                                recording.musicBrainzId, CanonicalSearchKind.RECORDING,
                                recording.title, recording.artistDisplay,
                                hasCatalogedAsset = recording.musicBrainzId in
                                    snapshot.recordingMbidsWithAssets,
                                fromOfflineCache = true,
                                durationMs = recording.durationMs,
                            ))
                        }
                    }.distinctBy { it.kind to it.musicBrainzId }
                }
                if (policy.accept(ticket)) cached else emptyList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { emptyList() }
    }

    private fun showCachedCanonicalTypeahead(query: String) {
        canonicalTypeaheadJob?.cancel()
        if (query.isBlank() ||
            eligibleCatalogSearchProviders().firstOrNull() != BuiltInProviderKeys.MUSICBRAINZ
        ) return
        canonicalTypeaheadJob = viewModelScope.launch {
            delay(180L)
            if (_searchSource.value != SearchSource.CANONICAL ||
                searchSubmitted || _query.value.trim() != query
            ) return@launch

            val cached = canonicalCachedSearchRows(query)

            if (!searchSubmitted && _searchSource.value == SearchSource.CANONICAL &&
                _query.value.trim() == query && cached.isNotEmpty()
            ) {
                val verified = withVerifiedLocalBadges(cached)
                if (!searchSubmitted && _searchSource.value == SearchSource.CANONICAL &&
                    _query.value.trim() == query &&
                    eligibleCatalogSearchProviders().firstOrNull() == BuiltInProviderKeys.MUSICBRAINZ
                ) _canonicalResults.value = UiState.Success(verified)
            }
        }
    }

    /**
     * Apple owns editorial Album/EP/Single existence in the General catalog.
     * This request does not create MBIDs, local tracks or playable audio.
     * A failed request must remain visibly unavailable: never replace Apple
     * albums with raw MusicBrainz releases behind the user's back.
     */
    /** Preserve already-displayed entities while loading distinct public search slices. */
    private var appleSearchArtworkJob: Job? = null
    private var appleArtistPortraitsJob: Job? = null
    private var appleArtistHeroJob: Job? = null
    private var appleArtistHeroLease: ProviderReadLease? = null
    private var activeAppleArtistHeroArt: String? = null

    private fun resetApplePublicSearchPaging() {
        appleSearchArtworkJob?.cancel()
        appleArtistPortraitsJob?.cancel()
        appleSearchArtworkJob = null
        applePublicPagingJobs.values.forEach { it.cancel() }
        applePublicPagingJobs.clear()
        applePublicPagers.clear()
        applePublicPagerOrders.clear()
        _appleSearchPaging.value = emptyMap()
    }

    private fun publishApplePublicSearch(
        section: AppleSearchSection,
        snapshot: ApplePublicSearchSnapshot,
        ticket: com.music.aria.data.providers.ProviderRequestTicket,
        requestOrder: List<ProviderKey>,
    ) {
        if (ProviderRuntime.gateOrNull()?.accept(ticket) != true ||
            !catalogSearchOrderIsCurrent(
                BuiltInProviderKeys.ITUNES, requestOrder, eligibleCatalogSearchProviders(),
            )
        ) return
        when (section) {
            AppleSearchSection.ARTISTS -> {
                val prior = (_appleEditorialArtists.value as? UiState.Success)?.data.orEmpty()
                val rows = appleNativeArtistSearchRows(
                    AppleEditorialArtistLoad.Success(
                        snapshot.visible, snapshot.coverageUncertain,
                    ),
                ).map { fresh ->
                    // Do not erase a previously verified portrait on paging.
                    val old = prior.singleOrNull {
                        it.browseId == fresh.browseId &&
                            it.appleStoreUrl == fresh.appleStoreUrl
                    }
                    if (old?.artworkUri != null) fresh.copy(artworkUri = old.artworkUri)
                    else fresh
                }
                _appleEditorialArtists.value = UiState.Success(rows)
                val pager = applePublicPagers[section]
                val query = _query.value.trim()
                appleArtistPortraitsJob?.cancel()
                appleArtistPortraitsJob = viewModelScope.launch(Dispatchers.IO) {
                    // The iTunes artist search doesn't provide portraits.
                    // Reuse the existing Apple artist photo reader, gated to
                    // each exact storefront artist ID instead of namesakes.
                    val permits = Semaphore(2)
                    // All fetched artist rows are eligible, not only the first
                    // eight. Earlier successful portraits remain in state;
                    // the existing reader caches both success and known misses.
                    rows.filter { it.artworkUri.isNullOrBlank() }.forEach { artist ->
                        launch {
                            permits.withPermit {
                                val portrait = AppleArtistArtRepository.artForExactStoreArtist(
                                    artist.browseId, artist.appleStoreUrl,
                                )?.heroUrl ?: return@withPermit
                                if (_searchSource.value != SearchSource.CANONICAL ||
                                    _query.value.trim() != query ||
                                    applePublicPagers[section] !== pager ||
                                    !catalogSearchOrderIsCurrent(
                                        BuiltInProviderKeys.ITUNES, requestOrder,
                                        eligibleCatalogSearchProviders(),
                                    )
                                ) return@withPermit
                                _appleEditorialArtists.update { state ->
                                    if (state !is UiState.Success) state else UiState.Success(
                                        state.data.map { current ->
                                            if (current.browseId == artist.browseId &&
                                                current.appleStoreUrl == artist.appleStoreUrl
                                            ) current.copy(artworkUri = portrait)
                                            else current
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            AppleSearchSection.TRACKS ->
                _appleEditorialTracks.value = UiState.Success(
                    appleNativeTrackSearchRows(
                        AppleEditorialTrackLoad.Success(
                            snapshot.visible, snapshot.coverageUncertain,
                        ),
                    ),
                )
            AppleSearchSection.ALBUMS -> {
                val rows = appleSearchRowsPreservingVerifiedArtwork(
                    appleNativeAlbumSearchRowsInSourceOrder(
                        snapshot.visible, storefront = "br",
                        reuseCommercialFormat = appleEditorialRepository::reuseCommercialFormat,
                    ),
                    (_appleEditorialResults.value as? UiState.Success)?.data.orEmpty(),
                )
                _appleEditorialResults.value = UiState.Success(rows)
                // A 48px search row does not justify 1024px. Verify at most
                // twelve 600px images after the first paint, without delaying
                // search pagination or the native album detail route.
                val pager = applePublicPagers[section]
                val query = _query.value.trim()
                appleSearchArtworkJob?.cancel()
                appleSearchArtworkJob = viewModelScope.launch(Dispatchers.IO) {
                    val permits = Semaphore(2)
                    rows.take(12).forEach { album ->
                        launch {
                            permits.withPermit {
                                val higher = appleHighResolutionArtwork.upgrade(
                                    album.artworkUri, 600,
                                )
                                if (higher != null && higher != album.artworkUri &&
                                    applePublicPagers[section] === pager &&
                                    _query.value.trim() == query &&
                                    _searchSource.value == SearchSource.CANONICAL
                                ) _appleEditorialResults.update { state ->
                                    if (state !is UiState.Success) state
                                    else UiState.Success(
                                        appleArtistAlbumRowsWithProbedArtwork(
                                            state.data, album.browseId,
                                            album.artworkUri, higher,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        _appleSearchPaging.update { current ->
            current + (section to AppleSearchPageStatus(
                hasMore = snapshot.hasMore,
                coverageUncertain = snapshot.coverageUncertain,
            ))
        }
    }

    private fun startApplePublicSearch(
        query: String,
        section: AppleSearchSection,
    ): Job {
        val entity = when (section) {
            AppleSearchSection.ARTISTS -> ItunesCatalogEntity.ARTIST
            AppleSearchSection.TRACKS -> ItunesCatalogEntity.SONG
            AppleSearchSection.ALBUMS -> ItunesCatalogEntity.ALBUM
        }
        val requestOrder = eligibleCatalogSearchProviders()
        val pager = ApplePublicSearchPager(
            query = query, entity = entity, country = "br", pageSize = 24,
            source = ItunesPublicSearchSource(),
        )
        applePublicPagers[section] = pager
        applePublicPagerOrders[section] = requestOrder
        _appleSearchPaging.update { it - section }
        return viewModelScope.launch(Dispatchers.IO) {
            val permissionGate = ProviderRuntime.gateOrNull()
            val permissionTicket = permissionGate?.open(
                ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.ITUNES,
            ) ?: return@launch
            val result = try {
                pager.start()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ApplePublicSearchPageLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
            }
            if (!permissionGate.accept(permissionTicket) ||
                !catalogSearchOrderIsCurrent(
                    BuiltInProviderKeys.ITUNES, requestOrder, eligibleCatalogSearchProviders(),
                ) ||
                _searchSource.value != SearchSource.CANONICAL ||
                _query.value.trim() != query || applePublicPagers[section] !== pager
            ) return@launch
            when (result) {
                is ApplePublicSearchPageLoad.Success ->
                    publishApplePublicSearch(section, result.snapshot, permissionTicket, requestOrder)
                is ApplePublicSearchPageLoad.Failure -> {
                    when (section) {
                        AppleSearchSection.ARTISTS ->
                            _appleEditorialArtists.value = UiState.Error("apple_catalog_unavailable")
                        AppleSearchSection.TRACKS ->
                            _appleEditorialTracks.value = UiState.Error("apple_catalog_unavailable")
                        AppleSearchSection.ALBUMS ->
                            _appleEditorialResults.value = UiState.Error("apple_catalog_unavailable")
                    }
                    // A failed first typed request must remain recoverable even
                    // when the other two streams produced useful General rows.
                    // Retry is user-driven through the existing page admission.
                    if (result.reason != ItunesCatalogFailure.INVALID_QUERY) {
                        _appleSearchPaging.update { current ->
                            current + (section to AppleSearchPageStatus(
                                hasMore = true, retryableError = true,
                            ))
                        }
                    }
                }
            }
        }
    }

    /** Public iTunes has no offset; local pages then query alternate attributes. */
    fun loadMoreApplePublicSearch(section: AppleSearchSection) {
        if (appleMusicWebSearchUi.state.value.selected) {
            appleMusicWebSearchUi.loadMore(section)
            return
        }
        val pager = applePublicPagers[section] ?: return
        val status = _appleSearchPaging.value[section] ?: return
        if (!status.hasMore || status.loadingMore ||
            applePublicPagingJobs[section]?.isActive == true ||
            _searchSource.value != SearchSource.CANONICAL
        ) return
        val query = _query.value.trim()
        val requestOrder = applePublicPagerOrders[section] ?: return
        if (catalogAppleQuery != query ||
            !catalogSearchOrderIsCurrent(
                BuiltInProviderKeys.ITUNES, requestOrder, eligibleCatalogSearchProviders(),
            )
        ) return
        _appleSearchPaging.update {
            it + (section to status.copy(loadingMore = true, retryableError = false))
        }
        applePublicPagingJobs[section] = viewModelScope.launch(Dispatchers.IO) {
            val permissionGate = ProviderRuntime.gateOrNull()
            val permissionTicket = permissionGate?.open(
                ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.ITUNES,
            ) ?: return@launch
            val result = try {
                pager.loadMore()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ApplePublicSearchPageLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
            }
            if (!permissionGate.accept(permissionTicket) ||
                !catalogSearchOrderIsCurrent(
                    BuiltInProviderKeys.ITUNES, requestOrder, eligibleCatalogSearchProviders(),
                ) ||
                applePublicPagers[section] !== pager ||
                _query.value.trim() != query ||
                _searchSource.value != SearchSource.CANONICAL
            ) return@launch
            when (result) {
                is ApplePublicSearchPageLoad.Success ->
                    publishApplePublicSearch(section, result.snapshot, permissionTicket, requestOrder)
                is ApplePublicSearchPageLoad.Failure ->
                    _appleSearchPaging.update { current ->
                        current + (section to status.copy(retryableError = true))
                    }
            }
        }
    }

    private fun runAppleEditorialAlbumSearch(query: String) {
        appleEditorialSearchJob?.cancel()
        backAppleEditorialAlbum()
        _appleEditorialResults.value = UiState.Loading
        appleEditorialSearchJob = startApplePublicSearch(query, AppleSearchSection.ALBUMS)
    }

    /** Artist names remain independently scoped in Apple's storefront. */
    private fun runAppleEditorialArtistSearch(query: String) {
        catalogAppleQuery = query
        appleArtistSearchJob?.cancel()
        backAppleEditorialArtist()
        _appleEditorialArtists.value = UiState.Loading
        appleArtistSearchJob = startApplePublicSearch(query, AppleSearchSection.ARTISTS)
    }

    private fun runAppleEditorialTrackSearch(query: String) {
        appleTrackSearchJob?.cancel()
        _appleEditorialTracks.value = UiState.Loading
        appleTrackSearchJob = startApplePublicSearch(query, AppleSearchSection.TRACKS)
    }

    /** Resolve an unopened album only after an explicit collection action.
     * Use the same preferred-edition policy as the native MusicBrainz page. */
    internal suspend fun loadCatalogAlbumPlayback(
        browseId: String,
        title: String,
    ): com.music.aria.ui.screens.CatalogCollectionPlaybackSnapshot? {
        val limit = com.music.aria.playback.CanonicalCollectionIntentPlanner.MAX_INPUT_SIZE
        val owner = ProviderRuntime.gateOrNull() ?: return null
        val apple = AppleCatalogBrowseRoute.parse(browseId)
        val group = browseId.startsWith("catalog:RELEASE_GROUP:")
        val release = browseId.startsWith("catalog:RELEASE:")
        if (apple?.kind != ItunesCatalogItemType.ALBUM && !group && !release) return null
        val provider = if (apple != null) BuiltInProviderKeys.ITUNES else BuiltInProviderKeys.MUSICBRAINZ
        val lease = ProviderReadLease.acquire(owner, listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to provider,
        )) ?: return null
        fun current() = lease.isCurrent() && ProviderRuntime.gateOrNull() === owner
        val job = currentCoroutineContext()[Job] ?: return null
        val unregister = lease.cancelJobOnRevoke(job)
        try {
            if (!current()) return null
            val references = withContext(Dispatchers.IO) {
                if (apple != null) {
                    val response = appleEditorialRepository.albumDetail(apple.id, apple.storefront)
                        as? AppleEditorialLoad.Success ?: return@withContext null
                    val native = appleNativeAlbumDetail(response, browseId) ?: return@withContext null
                    val page = com.music.aria.ui.screens.appleAlbumAsSharedDetail(native)
                        ?: return@withContext null
                    if (page.page.browseId != browseId || page.metadataTracks.isEmpty() ||
                        page.metadataTracks.size > limit) return@withContext null
                    page.metadataTracks.map { track ->
                        val route = AppleCatalogBrowseRoute.parse(track.key) ?: return@withContext null
                        if (route.kind != ItunesCatalogItemType.TRACK || route.storefront != apple.storefront)
                            return@withContext null
                        com.music.aria.ui.screens.CatalogLibraryTrackReference(
                            "itunes", track.key, track.title, track.credit.orEmpty(),
                            track.durationMs, track.recordingIsrc, track.albumTitle, track.trackNumber,
                        )
                    }
                } else {
                    val mbid = browseId.substringAfterLast(':')
                    if (!com.music.aria.ui.screens.isVerifiedCatalogRecordingId(mbid))
                        return@withContext null
                    val candidates = if (group) {
                        val editions = (musicBrainzGraph.browseGroupReleases(mbid, limit = 75)
                            as? MusicBrainzCatalogGraphResult.Success)?.value?.items ?: return@withContext null
                        canonicalPreferredEditions(editions, title).take(4).map { it.musicBrainzId }
                    } else listOf(mbid)
                    var chosen: MusicBrainzCatalogReleaseDetail? = null
                    for (id in candidates) {
                        currentCoroutineContext().ensureActive()
                        if (!current()) return@withContext null
                        val detail = (musicBrainzGraph.lookupRelease(id)
                            as? MusicBrainzCatalogGraphResult.Success)?.value ?: continue
                        val proof = detail.completeness
                        if (detail.musicBrainzId != id || (group && detail.groupMbid != mbid) ||
                            !proof.countsExplicitAndExact || !proof.offsetsValid || !proof.positionsExplicitUnique ||
                            detail.tracks.isEmpty() || detail.tracks.size > limit) continue
                        chosen = detail
                        break
                    }
                    val detail = chosen ?: return@withContext null
                    detail.tracks.map { track ->
                        if (!com.music.aria.ui.screens.isVerifiedCatalogRecordingId(track.recordingMbid))
                            return@withContext null
                        com.music.aria.ui.screens.CatalogLibraryTrackReference(
                            "musicbrainz", track.recordingMbid, track.title,
                            (track.artistDisplay ?: detail.artistDisplay).orEmpty(), track.durationMs,
                        )
                    }
                }
            } ?: return null
            if (!current()) return null
            return com.music.aria.ui.screens.CatalogCollectionPlaybackSnapshot(references, ::current)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        } finally { unregister() }
    }

    /** Snapshot of the exact album/playlist currently admitted by its source.
     * No network request and no inferred edition or provider ID. */
    internal fun currentCatalogCollectionReferences(
        route: String,
    ): List<com.music.aria.ui.screens.CatalogLibraryTrackReference> {
        val limit = com.music.aria.playback.CanonicalCollectionIntentPlanner.MAX_INPUT_SIZE
        if (route.startsWith("apple_music_web:")) {
            val parsed = AppleMusicWebNativeRoute.parse(route) ?: return emptyList()
            if (parsed.kind !in setOf(
                    com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ALBUM,
                    com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.PLAYLIST,
                )) return emptyList()
            val entry = appleMusicWebDetailNavigation.stack.value.lastOrNull()
                ?.takeIf { it.route.browseId == route && it.lease.isCurrent() } ?: return emptyList()
            val detail = entry.visible() ?: return emptyList()
            if (detail.page.browseId != route ||
                detail.metadataTracks.size > limit) return emptyList()
            return detail.metadataTracks.map { track ->
                val id = com.music.aria.playback.AmsPreviewRoute.fromScopedId(track.key)
                    ?: return emptyList()
                if (id.storefront != parsed.storefront) return emptyList()
                com.music.aria.ui.screens.CatalogLibraryTrackReference(
                    "apple_music_web", track.key, track.title, track.credit.orEmpty(),
                    track.durationMs, track.recordingIsrc, track.albumTitle, track.trackNumber,
                )
            }
        }
        if (route.startsWith("itunes:")) {
            val parsed = AppleCatalogBrowseRoute.parse(route) ?: return emptyList()
            if (parsed.kind != ItunesCatalogItemType.ALBUM) return emptyList()
            val source = (_appleEditorialDetail.value as? UiState.Success)?.data ?: return emptyList()
            val page = com.music.aria.ui.screens.appleAlbumAsSharedDetail(source) ?: return emptyList()
            val tracks = page.metadataTracks
            if (tracks.size > limit || !isCurrentItunesAlbumTracks(route, tracks)) return emptyList()
            return tracks.map { track ->
                val id = AppleCatalogBrowseRoute.parse(track.key) ?: return emptyList()
                if (id.kind != ItunesCatalogItemType.TRACK || id.storefront != parsed.storefront)
                    return emptyList()
                com.music.aria.ui.screens.CatalogLibraryTrackReference(
                    "itunes", track.key, track.title, track.credit.orEmpty(),
                    track.durationMs, track.recordingIsrc, track.albumTitle, track.trackNumber,
                )
            }
        }
        if (!route.startsWith("catalog:RELEASE:") && !route.startsWith("catalog:RELEASE_GROUP:"))
            return emptyList()
        val parent = canonicalPath.lastOrNull() ?: return emptyList()
        if (canonicalNativeBrowseId(parent) != route ||
            _detailStack.value.lastOrNull()?.browseId != route ||
            !isMusicBrainzEditorialPlaybackReferenceAllowed()) return emptyList()
        val rows = (_canonicalDetail.value as? UiState.Success)?.data?.rows.orEmpty()
        if (rows.size > limit || rows.any { it.kind != CanonicalSearchKind.RECORDING ||
                !com.music.aria.ui.screens.isVerifiedCatalogRecordingId(it.musicBrainzId) })
            return emptyList()
        return rows.map { row ->
            com.music.aria.ui.screens.CatalogLibraryTrackReference(
                "musicbrainz", row.musicBrainzId, row.recordingTitle ?: row.title,
                row.subtitle.orEmpty(), row.durationMs,
            )
        }
    }

    internal fun isMusicBrainzEditorialPlaybackReferenceAllowed(): Boolean =
        canonicalMusicBrainzDetailLease(ProviderRuntime.gateOrNull())?.isCurrent() == true

    /** Only an admitted, current MusicBrainz search recording can initiate
     * reactive metadata matching. Artwork refreshes do not change identity. */
    internal fun currentMusicBrainzSearchRecording(mbid: String): CanonicalCatalogSearchRow? {
        if (_searchSource.value != SearchSource.CANONICAL ||
            !_catalogSearchMusicBrainzVisible.value ||
            catalogMusicBrainzQuery != _query.value.trim() ||
            !com.music.aria.ui.screens.isVerifiedCatalogRecordingId(mbid)) return null
        val gate = ProviderRuntime.gateOrNull() ?: return null
        val ticket = gate.open(ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.MUSICBRAINZ)
            ?: return null
        val row = (_canonicalResults.value as? UiState.Success)?.data?.filter {
            it.kind == CanonicalSearchKind.RECORDING && it.musicBrainzId == mbid
        }?.distinctBy { Triple(it.title, it.subtitle, it.durationMs) }?.singleOrNull()
        return row?.takeIf { gate.accept(ticket) }
    }

    internal fun isCurrentMusicBrainzSearchAlbum(row: CanonicalCatalogSearchRow): Boolean {
        if (row.kind !in setOf(CanonicalSearchKind.RELEASE, CanonicalSearchKind.RELEASE_GROUP) ||
            _searchSource.value != SearchSource.CANONICAL || !_catalogSearchMusicBrainzVisible.value ||
            catalogMusicBrainzQuery != _query.value.trim()) return false
        val gate = ProviderRuntime.gateOrNull() ?: return false
        val ticket = gate.open(ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.MUSICBRAINZ)
            ?: return false
        return (_canonicalResults.value as? UiState.Success)?.data?.any {
            it.musicBrainzId == row.musicBrainzId && it.kind == row.kind && it.title == row.title
        } == true && gate.accept(ticket)
    }

    internal fun isCurrentItunesAlbumSearchRow(row: AppleEditorialSearchRow): Boolean {
        val parsed = AppleCatalogBrowseRoute.parse(row.browseId) ?: return false
        if (parsed.kind != ItunesCatalogItemType.ALBUM ||
            _searchSource.value != SearchSource.CANONICAL || appleMusicWebSearchUi.state.value.selected)
            return false
        val order = applePublicPagerOrders[AppleSearchSection.ALBUMS] ?: return false
        val gate = ProviderRuntime.gateOrNull() ?: return false
        val ticket = gate.open(ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.ITUNES) ?: return false
        return catalogSearchOrderIsCurrent(BuiltInProviderKeys.ITUNES, order, eligibleCatalogSearchProviders()) &&
            (_appleEditorialResults.value as? UiState.Success)?.data?.contains(row) == true && gate.accept(ticket)
    }

    /** Revalidate the exact current iTunes search row before a local playback lookup. */
    internal fun isCurrentItunesTrackSearchRow(track: AppleEditorialTrackSearchRow): Boolean {
        val route = AppleCatalogBrowseRoute.parse(track.key) ?: return false
        if (route.kind != com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK ||
            _searchSource.value != SearchSource.CANONICAL ||
            appleMusicWebSearchUi.state.value.selected) return false
        val order = applePublicPagerOrders[AppleSearchSection.TRACKS] ?: return false
        val gate = ProviderRuntime.gateOrNull() ?: return false
        val ticket = gate.open(ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.ITUNES) ?: return false
        return catalogSearchOrderIsCurrent(BuiltInProviderKeys.ITUNES, order, eligibleCatalogSearchProviders()) &&
            (_appleEditorialTracks.value as? UiState.Success)?.data?.contains(track) == true &&
            gate.accept(ticket)
    }

    internal fun isCurrentItunesAlbumTracks(
        route: String, tracks: List<com.music.aria.ui.screens.NativeMetadataTrack>,
    ): Boolean {
        if (activeAppleAlbumId != route || _appleAlbumNavigation.value?.browseId != route ||
            _searchSource.value != SearchSource.CANONICAL) return false
        val gate = ProviderRuntime.gateOrNull() ?: return false
        val ticket = gate.open(ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.ITUNES) ?: return false
        val source = (_appleEditorialDetail.value as? UiState.Success)?.data ?: return false
        val live = com.music.aria.ui.screens.appleAlbumAsSharedDetail(source) ?: return false
        return live.page.browseId == route && tracks.isNotEmpty() &&
            tracks.all { it in live.metadataTracks } && gate.accept(ticket)
    }

    /** Revalidate exact iTunes artist track rows before local-only resolution. */
    internal fun isCurrentItunesArtistTracks(
        route: String, tracks: List<com.music.aria.ui.screens.NativeMetadataTrack>,
    ): Boolean {
        val parsed = AppleCatalogBrowseRoute.parse(route) ?: return false
        if (parsed.kind != ItunesCatalogItemType.ARTIST ||
            activeAppleArtistId != route || _appleArtistNavigation.value?.browseId != route ||
            _searchSource.value != SearchSource.CANONICAL
        ) return false
        val gate = ProviderRuntime.gateOrNull() ?: return false
        val ticket = gate.open(
            ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.ITUNES,
        ) ?: return false
        val source = (_appleEditorialArtistDetail.value as? UiState.Success)?.data ?: return false
        val live = com.music.aria.ui.screens.appleArtistAsSharedDetail(source) ?: return false
        return live.page.browseId == route && tracks.isNotEmpty() &&
            tracks.all { native ->
                live.artistTracks.any { track ->
                    com.music.aria.ui.screens.appleArtistTrackPlaybackEvidenceMatches(track, native)
                }
            } && gate.accept(ticket)
    }

    /** A song tap may open its Apple album, never invent a playable Song. */
    fun openAppleEditorialTrackAlbum(track: AppleEditorialTrackSearchRow) {
        if (track.key.startsWith("apple_music_web:")) {
            val snapshot = appleMusicWebSearchUi.state.value
            if (!snapshot.selected || !appleMusicWebSearchUi.current() ||
                snapshot.query != _query.value.trim() ||
                appleMusicWebSearchUi.admittedItems().none { amsSearchTrack(it) == track }) return
            viewModelScope.launch {
                val item = appleMusicWebNativeCatalog.songAlbumRoute(track.key) ?: return@launch
                if (appleMusicWebSearchUi.state.value.query != snapshot.query ||
                    !appleMusicWebSearchUi.state.value.selected || !appleMusicWebSearchUi.current() ||
                    _searchSource.value != SearchSource.CANONICAL) return@launch
                openAppleMusicWebDetail(ShelfItem("Álbum",track.artistName,track.artworkUri,null,item))
            }
            return
        }
        val albumId = track.albumBrowseId ?: return
        val route = AppleCatalogBrowseRoute.parse(albumId)
            ?.takeIf { it.kind ==
                com.music.aria.data.catalog.metadata.ItunesCatalogItemType.ALBUM }
            ?: return
        openAppleEditorialAlbum(AppleEditorialSearchRow(
            browseId = albumId,
            // The selected row is a TRACK, not an album title. The exact
            // collection lookup replaces this neutral loading title later.
            title = "Álbum",
            artistName = track.artistName,
            artworkUri = track.artworkUri,
            releaseDate = null,
        ))
    }

    /** Search and artist-shelf routes retain their exact storefront namespace. */
    fun openAppleEditorialEntry(row: AppleEditorialSearchRow) {
        if (row.browseId.startsWith("apple_music_web:")) {
            val snapshot = appleMusicWebSearchUi.state.value
            if (snapshot.selected && appleMusicWebSearchUi.current() &&
                snapshot.query == _query.value.trim() &&
                appleMusicWebSearchUi.admittedItems().any { amsSearchRow(it) == row }) {
                openAppleMusicWebDetail(ShelfItem(row.title,row.artistName,row.artworkUri,
                    null,row.browseId,appleStoreUrl=row.appleStoreUrl))
            }
            return
        }
        appleMusicWebDetailNavigation.clear()
        when (row.kind) {
            AppleEditorialSearchKind.ARTIST -> openAppleEditorialArtist(row)
            AppleEditorialSearchKind.ALBUM -> openAppleEditorialAlbum(row)
        }
    }

    private fun openAppleEditorialArtist(row: AppleEditorialSearchRow) {
        val route = AppleCatalogBrowseRoute.parse(row.browseId)
            ?.takeIf { it.kind ==
                com.music.aria.data.catalog.metadata.ItunesCatalogItemType.ARTIST }
            ?: return
        if (_searchSource.value != SearchSource.CANONICAL) return
        discogsNativeCatalog.backAll()
        clearCanonicalCatalogNavigation()
        // A previously pushed MB DetailPage must not outrank the iTunes
        // Search artist's own native route when providers are reordered.
        _detailStack.update { stack ->
            stack.filterNot { it.browseId.startsWith("catalog:") }
        }
        backAppleEditorialAlbum()
        appleArtistDetailJob?.cancel()
        appleArtistPagingJob?.cancel()
        resetAppleArtistArtworkQueue()
        appleArtistHeroJob?.cancel()
        appleArtistHeroLease = null
        appleArtistRelationJob?.cancel()
        activeAppleArtistLinkedMbid = null
        activeAppleArtistHeroArt = row.artworkUri
        // Only the Apple search record for THIS exact artist route can supply
        // a candidate store URL. A stage name, album title, or external page
        // cannot authorize an artist crosswalk.
        val appleArtistUrl = appleExactArtistStoreUrl(
            applePublicPagers[AppleSearchSection.ARTISTS]?.snapshot()?.visible.orEmpty(),
            row,
        ) ?: row.appleStoreUrl
        val pager = AppleArtistDiscographyPager(
            artistId = route.id,
            artistName = row.title,
            country = route.storefront,
            pageSize = 24,
            source = ItunesArtistAlbumDiscoverySource(appleEditorialRepository),
            titleHintSource = com.music.aria.data.catalog.metadata
                .VerifiedAppleArtistTitleHintSource(
                    artistId = route.id,
                    storefront = route.storefront,
                    appleArtistUrl = appleArtistUrl,
                ),
            // No MB artist ID is inferred from an Apple stage name.
            verifiedMbArtistId = null,
        )
        appleArtistPager = pager
        activeAppleArtistId = row.browseId
        _appleArtistNavigation.value = row
        _appleEditorialArtistDetail.value = UiState.Loading
        // Search permission does not implicitly grant public discography.
        // Show the native artist page with a useful error instead of a dead tap.
        val editorialLease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
        ))
        appleArtistEditorialLease = editorialLease
        if (editorialLease == null) {
            _appleEditorialArtistDetail.value = UiState.Error("itunes_discography_disabled")
            return
        }
        fun currentArtist() = appleArtistEditorialLease === editorialLease &&
            editorialLease.isCurrent() && activeAppleArtistId == row.browseId &&
            appleArtistPager === pager && _searchSource.value == SearchSource.CANONICAL
        // Bridge optional artist relation shelves only when the user enabled
        // MusicBrainz identity and the official URL resolves unambiguously.
        // The lookup runs in parallel, never blocks the first Apple paint.
        val relationLease = ProviderReadLease.acquire(
            ProviderRuntime.gateOrNull(),
            listOf(ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ),
        )
        if (appleArtistUrl != null && relationLease != null) {
            appleArtistRelationJob = viewModelScope.launch(Dispatchers.Main.immediate) {
                val relatedMbid = try {
                    withContext(Dispatchers.IO) {
                        com.music.aria.data.catalog.metadata
                            .MusicBrainzAppleArtistUrlResolver().resolve(
                                route.id, route.storefront, appleArtistUrl,
                            )
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { null }
                currentCoroutineContext().ensureActive()
                if (relatedMbid != null && relationLease.isCurrent() && currentArtist()) {
                    activeAppleArtistLinkedMbid = relatedMbid
                    _appleEditorialArtistDetail.update { state ->
                        if (state !is UiState.Success ||
                            state.data.artist.browseId != row.browseId
                        ) state else UiState.Success(state.data.copy(
                            verifiedMusicBrainzArtistMbid = relatedMbid,
                        ))
                    }
                }
            }.also { job ->
                val unregister = relationLease.cancelJobOnRevoke(job)
                val unregisterEditorial = editorialLease.cancelJobOnRevoke(job)
                job.invokeOnCompletion { unregister(); unregisterEditorial() }
            }
        }
        val portraitLease = ProviderReadLease.acquire(ProviderRuntime.gateOrNull(), listOf(
            ProviderCapability.ARTIST_ARTWORK to BuiltInProviderKeys.APPLE_ARTIST_ART,
        ))
        appleArtistHeroLease = portraitLease
        if (portraitLease != null) appleArtistHeroJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            // Reuse the exact verified store route resolved above. A shelf
            // row may omit the URL even when the current artist snapshot has it.
            val portrait = withContext(Dispatchers.IO) {
                AppleArtistArtRepository.artForExactStoreArtist(row.browseId, appleArtistUrl)
            }?.heroUrl?.takeIf(String::isNotBlank) ?: return@launch
            currentCoroutineContext().ensureActive()
            if (!currentArtist() || !portraitLease.isCurrent() ||
                appleArtistHeroLease !== portraitLease) return@launch
            activeAppleArtistHeroArt = portrait
            _appleEditorialArtistDetail.update { state ->
                if (state !is UiState.Success ||
                    state.data.artist.browseId != row.browseId
                ) state else UiState.Success(state.data.copy(
                    artist = state.data.artist.copy(artworkUri = portrait),
                ))
            }
        }.also { job ->
            val unregister = editorialLease.cancelJobOnRevoke(job)
            val unregisterPortrait = portraitLease.cancelJobOnRevoke(job)
            job.invokeOnCompletion { unregister(); unregisterPortrait() }
        }
        appleArtistDetailJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            val result = try {
                withContext(Dispatchers.IO) { pager.start() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppleArtistPageLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
            }
            currentCoroutineContext().ensureActive()
            if (!currentArtist()) return@launch
            _appleEditorialArtistDetail.value = when (result) {
                is AppleArtistPageLoad.Success -> {
                    val detail = buildAppleArtistPage(pager, row.browseId, row.title)
                    if (detail != null) UiState.Success(detail)
                    else UiState.Error("apple_artist_not_in_storefront")
                }
                is AppleArtistPageLoad.Failure, AppleArtistPageLoad.InvalidQuery ->
                    UiState.Error("apple_catalog_unavailable")
            }
            val displayed = (_appleEditorialArtistDetail.value as? UiState.Success)?.data
            if (displayed?.artist?.browseId == row.browseId)
                upgradeAppleArtistCardArtwork(
                    row.browseId, displayed.albums, featuredCount = 4,
                )
            // An exact Apple Artist ID can show real track metadata even if no
            // MusicBrainz identity or listen count exists. Never call this a
            // popularity ranking, and never map its IDs to playable Songs.
            if (displayed?.artist?.browseId == row.browseId) {
                val sourceTracks = try {
                    withContext(Dispatchers.IO) {
                        appleEditorialRepository.artistTracks(
                            route.id, route.storefront, limit = 40,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    AppleEditorialTrackLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
                }
                currentCoroutineContext().ensureActive()
                if (sourceTracks is AppleEditorialTrackLoad.Success && currentArtist()) {
                    // Preserve observations until the adapter rejects disputed IDs.
                    val actual = appleNativeTrackSearchRows(sourceTracks)
                    _appleEditorialArtistDetail.update { state ->
                        if (state !is UiState.Success ||
                            state.data.artist.browseId != row.browseId
                        ) state else UiState.Success(state.data.copy(tracks = actual))
                    }
                }
            }
        }.also { job ->
            val unregister = editorialLease.cancelJobOnRevoke(job)
            job.invokeOnCompletion { unregister() }
        }
    }

    /**
     * One queue per exact Apple artist: successive pages append work instead
     * of cancelling already inflight probes. Two IO workers verify actual
     * 1024/600px CDN dimensions before the native shelf paints large covers.
     */
    private fun resetAppleArtistArtworkQueue() {
        synchronized(appleArtistArtworkQueueLock) {
            appleArtistArtworkJob?.cancel()
            appleArtistArtworkQueue?.close()
            appleArtistArtworkQueue = null
            appleArtistArtworkQueueArtistId = null
            appleArtistArtworkQueued.clear()
            appleArtistArtworkJob = null
        }
    }

    private fun upgradeAppleArtistCardArtwork(
        artistBrowseId: String,
        candidates: List<AppleEditorialSearchRow>,
        featuredCount: Int = 0,
    ) {
        val editorialLease = appleArtistEditorialLease ?: return
        if (candidates.isEmpty() || !editorialLease.isCurrent()) return
        synchronized(appleArtistArtworkQueueLock) {
            if (appleArtistArtworkQueueArtistId != artistBrowseId ||
                appleArtistArtworkJob?.isActive != true
            ) {
                appleArtistArtworkJob?.cancel()
                appleArtistArtworkQueue?.close()
                appleArtistArtworkQueued.clear()
                appleArtistArtworkQueueArtistId = artistBrowseId
                val queue = Channel<Pair<Int, AppleEditorialSearchRow>>(Channel.UNLIMITED)
                appleArtistArtworkQueue = queue
                appleArtistArtworkJob = viewModelScope.launch(Dispatchers.Main.immediate) {
                    coroutineScope {
                        repeat(2) {
                            launch {
                                for ((targetPx, album) in queue) {
                                    currentCoroutineContext().ensureActive()
                                    if (activeAppleArtistId != artistBrowseId ||
                                        appleArtistEditorialLease !== editorialLease ||
                                        !editorialLease.isCurrent() ||
                                        _searchSource.value != SearchSource.CANONICAL
                                    ) continue
                                    val upgraded = try {
                                        withContext(Dispatchers.IO) {
                                            appleHighResolutionArtwork.upgrade(album.artworkUri, targetPx)
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) { null }
                                    currentCoroutineContext().ensureActive()
                                    if (upgraded == null || upgraded == album.artworkUri ||
                                        activeAppleArtistId != artistBrowseId ||
                                        appleArtistEditorialLease !== editorialLease ||
                                        !editorialLease.isCurrent()
                                    ) continue
                                    _appleEditorialArtistDetail.update { state ->
                                        if (state !is UiState.Success ||
                                            state.data.artist.browseId != artistBrowseId
                                        ) state else UiState.Success(state.data.copy(
                                            albums = appleArtistAlbumRowsWithProbedArtwork(
                                                state.data.albums, album.browseId,
                                                album.artworkUri, upgraded,
                                            ),
                                        ))
                                    }
                                }
                            }
                        }
                    }
                }.also { job ->
                    val unregister = editorialLease.cancelJobOnRevoke(job)
                    job.invokeOnCompletion { unregister() }
                }
            }
            val queue = appleArtistArtworkQueue ?: return
            appleArtistArtworkTasksForNewPages(candidates, appleArtistArtworkQueued, featuredCount)
                .forEach { queue.trySend(it) }
        }
    }

    /** Convert only Apple-confirmed products into the native artist page. */
    private fun buildAppleArtistPage(
        pager: AppleArtistDiscographyPager,
        browseId: String,
        artistName: String,
        loading: Boolean = false,
        error: Boolean = false,
        noNew: Boolean = false,
    ): AppleEditorialArtistDetailPage? {
        val snapshot = pager.snapshot()
        val readState = if (snapshot.coverageUncertain)
            AppleEditorialReadState.POSSIBLY_TRUNCATED
        else AppleEditorialReadState.COMPLETE
        val current = (_appleEditorialArtistDetail.value as? UiState.Success)?.data
        return appleNativeArtistDetail(
            AppleEditorialLoad.Success(
                appleEditorialRepository.reuseCommercialFormats(snapshot.visible), readState,
            ),
            browseId, artistName,
        )?.let { fresh ->
            // Paging cannot revert already-decoded higher-resolution assets to
            // Apple's original 100px thumbnails for unchanged Apple product IDs.
            val restored = fresh.albums.map { album ->
                val previous = current?.albums?.singleOrNull {
                    it.browseId == album.browseId
                }
                val displayedArtwork = appleKeepVerifiedArtworkAcrossPaging(
                    album.artworkUri, previous?.artworkUri,
                )
                if (displayedArtwork != album.artworkUri)
                    album.copy(artworkUri = displayedArtwork) else album
            }
            fresh.copy(
                artist = fresh.artist.copy(artworkUri = activeAppleArtistHeroArt),
                albums = restored,
                tracks = current?.takeIf {
                    it.artist.browseId == browseId
                }?.tracks.orEmpty(),
                verifiedMusicBrainzArtistMbid = activeAppleArtistLinkedMbid,
                hasMore = snapshot.hasMore,
                loadingMore = loading,
                pageError = error,
                noAdditionalResults = noNew,
            )
        }
    }

    /** Load local pages first, then bounded public iTunes discovery probes. */
    fun loadMoreAppleEditorialArtist() {
        val pager = appleArtistPager ?: return
        val editorialLease = appleArtistEditorialLease?.takeIf { it.isCurrent() } ?: return
        val detail = (_appleEditorialArtistDetail.value as? UiState.Success)?.data ?: return
        if (!detail.hasMore || detail.loadingMore || appleArtistPagingJob?.isActive == true)
            return
        val browseId = detail.artist.browseId
        val artistName = detail.artist.title
        _appleEditorialArtistDetail.value = UiState.Success(detail.copy(
            loadingMore = true, pageError = false, noAdditionalResults = false))
        appleArtistPagingJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            val result = try {
                withContext(Dispatchers.IO) { pager.loadMore() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppleArtistPageLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
            }
            if (activeAppleArtistId != browseId || appleArtistPager !== pager ||
                appleArtistEditorialLease !== editorialLease || !editorialLease.isCurrent())
                return@launch
            currentCoroutineContext().ensureActive()
            _appleEditorialArtistDetail.update { state ->
                if (activeAppleArtistId != browseId || appleArtistPager !== pager ||
                appleArtistEditorialLease !== editorialLease || !editorialLease.isCurrent())
                    return@update state
                when (result) {
                is AppleArtistPageLoad.Success -> buildAppleArtistPage(
                    pager, browseId, artistName, noNew = false
                )?.let { UiState.Success(it) } ?: UiState.Error("apple_catalog_unavailable")
                is AppleArtistPageLoad.Failure, AppleArtistPageLoad.InvalidQuery ->
                    appleArtistPagingFailureState(state, browseId)
                }
            }
            if (result is AppleArtistPageLoad.Success) {
                val updated = (_appleEditorialArtistDetail.value as? UiState.Success)?.data
                if (updated?.artist?.browseId == browseId)
                    upgradeAppleArtistCardArtwork(browseId,
                        updated.albums.filter { added ->
                            detail.albums.none { it.browseId == added.browseId }
                        })
            }
        }.also { job ->
            val unregister = editorialLease.cancelJobOnRevoke(job)
            job.invokeOnCompletion { unregister() }
        }
    }

    /** Search an album title within the same Apple artist, even past the cap. */
    fun searchMoreAppleEditorialArtist(title: String) {
        val pager = appleArtistPager ?: return
        val editorialLease = appleArtistEditorialLease?.takeIf { it.isCurrent() } ?: return
        val detail = (_appleEditorialArtistDetail.value as? UiState.Success)?.data ?: return
        if (detail.loadingMore || appleArtistPagingJob?.isActive == true) return
        val browseId = detail.artist.browseId
        val artistName = detail.artist.title
        _appleEditorialArtistDetail.value = UiState.Success(detail.copy(
            loadingMore = true, pageError = false, noAdditionalResults = false))
        appleArtistPagingJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            val result = try {
                withContext(Dispatchers.IO) { pager.searchMore(title) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppleArtistPageLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
            }
            if (activeAppleArtistId != browseId || appleArtistPager !== pager ||
                appleArtistEditorialLease !== editorialLease || !editorialLease.isCurrent())
                return@launch
            currentCoroutineContext().ensureActive()
            _appleEditorialArtistDetail.update { state ->
                if (activeAppleArtistId != browseId || appleArtistPager !== pager ||
                appleArtistEditorialLease !== editorialLease || !editorialLease.isCurrent())
                    return@update state
                when (result) {
                is AppleArtistPageLoad.Success -> buildAppleArtistPage(
                    pager, browseId, artistName, noNew = result.added == 0,
                )?.let { UiState.Success(it) } ?: UiState.Error("apple_catalog_unavailable")
                is AppleArtistPageLoad.Failure, AppleArtistPageLoad.InvalidQuery ->
                    appleArtistPagingFailureState(state, browseId)
                }
            }
            if (result is AppleArtistPageLoad.Success) {
                val updated = (_appleEditorialArtistDetail.value as? UiState.Success)?.data
                if (updated?.artist?.browseId == browseId)
                    upgradeAppleArtistCardArtwork(browseId,
                        updated.albums.filter { added ->
                            detail.albums.none { it.browseId == added.browseId }
                        })
            }
        }.also { job ->
            val unregister = editorialLease.cancelJobOnRevoke(job)
            job.invokeOnCompletion { unregister() }
        }
    }

    fun backAppleEditorialArtist() {
        _appleArtistNavigation.value = null
        activeAppleArtistId = null
        activeAppleArtistLinkedMbid = null
        activeAppleArtistHeroArt = null
        appleArtistRelationJob?.cancel()
        appleArtistHeroJob?.cancel()
        appleArtistHeroLease = null
        appleArtistDetailJob?.cancel()
        appleArtistPagingJob?.cancel()
        resetAppleArtistArtworkQueue()
        appleArtistPager = null
        appleArtistEditorialLease = null
        _appleEditorialArtistDetail.value = null
    }

    /**
     * Home/Explore cards are already Apple products, not MB browse rows.
     * Enter the existing Apple detail route without submitting an unrelated
     * search query, resolving any retired legacy playback context.
     */
    internal fun openAppleShelfArtist(item: ShelfItem, admitted: List<HomeShelf>): Boolean {
        val row = appleEditorialMemberArtistRow(item, admitted) ?: return false
        if (ProviderRuntime.gateOrNull()?.open(
                ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.ITUNES,
            ) == null) return false
        searchSourceExplicitlySelected = true
        switchSearchSource(SearchSource.CANONICAL, rerunCurrentQuery = false)
        appleMusicWebDetailNavigation.clear()
        openAppleEditorialArtist(row)
        return true
    }

    fun openAppleHomeAlbum(
        browseId: String?,
        title: String,
        artistName: String,
        artworkUri: String?,
    ): Boolean {
        val route = AppleCatalogBrowseRoute.parse(browseId)
            ?.takeIf { it.kind ==
                com.music.aria.data.catalog.metadata.ItunesCatalogItemType.ALBUM }
            ?: return false
        if (title.isBlank() || artistName.isBlank()) return false
        searchSourceExplicitlySelected = true
        switchSearchSource(SearchSource.CANONICAL, rerunCurrentQuery = false)
        backAppleEditorialArtist()
        openAppleEditorialAlbum(AppleEditorialSearchRow(
            browseId = "itunes:${route.storefront}:album:${route.id}",
            title = title,
            artistName = artistName,
            artworkUri = artworkUri,
            releaseDate = null,
        ))
        return true
    }

    /** Apple storefront IDs are not MBIDs and bypass the old canonical stack. */
    fun openAppleEditorialAlbum(row: AppleEditorialSearchRow) {
        val route = AppleCatalogBrowseRoute.parse(row.browseId)
            ?.takeIf { it.kind == com.music.aria.data.catalog.metadata.ItunesCatalogItemType.ALBUM }
            ?: return
        if (_searchSource.value != SearchSource.CANONICAL) return
        discogsNativeCatalog.backAll()
        clearCanonicalCatalogNavigation()
        _detailStack.update { stack ->
            stack.filterNot { it.browseId.startsWith("catalog:") }
        }
        appleEditorialDetailJob?.cancel()
        activeAppleAlbumId = row.browseId
        _appleAlbumNavigation.value = row
        appleAlbumNativeBaseline = null
        _appleEditorialDetail.value = UiState.Loading
        val gate = ProviderRuntime.gateOrNull()
        val lease = ProviderReadLease.acquire(gate, listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
        ))
        if (lease == null) {
            _appleEditorialDetail.value = UiState.Error("itunes_discography_disabled")
            return
        }
        appleEditorialDetailJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            fun currentAlbum() = lease.isCurrent() && activeAppleAlbumId == row.browseId &&
                _searchSource.value == SearchSource.CANONICAL
            val response = try {
                withContext(Dispatchers.IO) {
                    appleEditorialRepository.albumDetail(route.id, route.storefront)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppleEditorialLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
            }
            currentCoroutineContext().ensureActive()
            if (!currentAlbum()) return@launch
            _appleEditorialDetail.value = when (response) {
                is AppleEditorialLoad.Success -> {
                    val detail = appleNativeAlbumDetail(response, row.browseId)
                    appleAlbumNativeBaseline = detail
                    if (detail != null) UiState.Success(detail)
                    else UiState.Error("apple_album_not_in_storefront")
                }
                is AppleEditorialLoad.Failure -> UiState.Error("apple_catalog_unavailable")
            }
            // Store identity is already typed and exact. A 100px thumbnail is
            // retained only as fallback metadata: the native hero waits for a
            // dimension-verified CDN cover, independent of any store badge.
            val initialAlbum = (_appleEditorialDetail.value as? UiState.Success)?.data
            if (initialAlbum != null && appleNativeAlbumMayProbeLargeCover(initialAlbum)) {
                launch {
                    val originalUrl = initialAlbum.album.artworkUri
                    val upgraded = withContext(Dispatchers.IO) {
                        appleHighResolutionArtwork.upgrade(originalUrl, 1024)
                    }
                    currentCoroutineContext().ensureActive()
                    if (upgraded != null && upgraded != originalUrl && currentAlbum()) {
                        _appleEditorialDetail.update { state ->
                            if (state !is UiState.Success ||
                                state.data.album.browseId != row.browseId ||
                                state.data.album.artworkUri != originalUrl
                            ) state else UiState.Success(state.data.copy(
                                album = state.data.album.copy(artworkUri = upgraded),
                            ))
                        }
                    }
                }
            }
            // Fetch the official artist discography independently after the
            // album hero/tracklist has painted. The exact Apple artist ID
            // comes from this selected storefront product, not a name guess.
            // Failure only omits the shelf; never turn it into a bogus claim.
            if (response is AppleEditorialLoad.Success) {
                val selected = response.releases.singleOrNull {
                    it.appleScopedId == row.browseId &&
                        it.storefront == route.storefront &&
                        it.appleCollectionId == route.id
                }
                val artistId = selected?.artistId?.takeIf { it > 0L }
                if (artistId != null) launch {
                    val discography = try {
                        withContext(Dispatchers.IO) {
                            appleEditorialRepository.artistDiscography(
                                artistId, route.storefront, limit = 40,
                            )
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        AppleEditorialLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
                    }
                    currentCoroutineContext().ensureActive()
                    if (discography is AppleEditorialLoad.Success && currentAlbum()) {
                        // Keep the bounded source observations intact until the
                        // shared rail admission rejects conflicts and applies its limit.
                        val siblings = appleNativeSearchRows(discography)
                        _appleEditorialDetail.update { state ->
                            if (state !is UiState.Success ||
                                state.data.album.browseId != row.browseId
                            ) state else UiState.Success(state.data.copy(
                                relatedAlbums = siblings,
                            ))
                        }
                    }
                }
            }
            // First paint is strictly Apple. The extra MusicBrainz lookups
            // happen only after the detail is already visible, and cannot
            // replace its artwork, name, track order or commercial identity.
            if (response is AppleEditorialLoad.Success &&
                _appleEditorialDetail.value is UiState.Success
            ) {
                val album = response.releases.singleOrNull {
                    it.appleScopedId == row.browseId &&
                        it.storefront == route.storefront &&
                        it.appleCollectionId == route.id
                }
                if (album != null) {
                    val mbLease = ProviderReadLease.acquire(gate, listOf(
                        ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
                    ))
                    val discogsLease = ProviderReadLease.acquire(gate, listOf(
                        ProviderCapability.EDITION_METADATA to BuiltInProviderKeys.DISCOGS,
                    ))
                    val evidence = try {
                        if (mbLease == null) null else withContext(Dispatchers.IO) {
                            com.music.aria.data.catalog.metadata
                                .AppleAlbumEditionReconciliationService().resolve(album)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    currentCoroutineContext().ensureActive()
                    if (evidence != null && currentAlbum() && mbLease?.isCurrent() == true &&
                        (evidence.discogsEdition == null || discogsLease?.isCurrent() == true)
                    ) {
                        itunesGenreVerifiedRecordings.record(album, evidence) {
                            lease.isCurrent() && mbLease.isCurrent()
                        }
                        val refined = appleNativeReconciledAlbumDetail(
                            response, row.browseId, evidence,
                        )
                        if (refined != null) _appleEditorialDetail.update { state ->
                            if (state !is UiState.Success || !currentAlbum() ||
                                mbLease.isCurrent() != true ||
                                (evidence.discogsEdition != null && discogsLease?.isCurrent() != true)
                            ) state else UiState.Success(
                                appleEditionDetailWithExternalEvidence(state.data, refined),
                            )
                        }
                    }
                }
            }
        }.also { job ->
            val unregister = lease.cancelJobOnRevoke(job)
            job.invokeOnCompletion { unregister() }
        }
    }

    fun backAppleEditorialAlbum() {
        _appleAlbumNavigation.value = null
        activeAppleAlbumId = null
        appleAlbumNativeBaseline = null
        appleEditorialDetailJob?.cancel()
        _appleEditorialDetail.value = null
    }

    /**
     * Independent MusicBrainz search. Each page is metadata-only: never map an
     * MBID into Song.videoId (that would route it through YouTube playback).
     * A provider-owned MediaAsset lookup must be wired before enabling play.
     */
    private fun verifiedCatalogKinds(filter:SearchFilter):Set<CatalogSearchKind> = when(filter){
        SearchFilter.ALL->CatalogSearchKind.entries.toSet()
        SearchFilter.ARTISTS->setOf(CatalogSearchKind.ARTIST)
        SearchFilter.ALBUMS->setOf(CatalogSearchKind.ALBUM)
        SearchFilter.SONGS->setOf(CatalogSearchKind.TRACK)
        else->emptySet()
    }

    /** The committed public query has one owner. Cancel the old primary
     * provider cascade rather than presenting its raw candidates alongside
     * the independently confirmed source projection. */
    private fun runVerifiedCatalogSearch(query:String){
        canonicalSearchJob?.cancel();canonicalTypeaheadJob?.cancel()
        appleEditorialSearchJob?.cancel();appleArtistSearchJob?.cancel();appleTrackSearchJob?.cancel()
        appleMusicWebSearchUi.clear();appleMusicWebDetailNavigation.clear()
        clearLegacyPublicSearchNavigation()
        _searchScrollReset.value+=1
        ariaContributionUi.clear()
        ariaContributionUi.start(query,verifiedCatalogKinds(_filter.value))
    }
    private fun clearLegacyPublicSearchNavigation(){
        resetCanonicalSearchPagination();resetApplePublicSearchPaging()
        catalogMusicBrainzQuery=null;catalogAppleQuery=null;catalogDiscogsQuery=null
        discogsNativeCatalog.clearSearch();discogsNativeCatalog.backAll()
        backAppleEditorialAlbum();backAppleEditorialArtist();clearCanonicalCatalogNavigation()
        _detailStack.update{pages->pages.filterNot{it.browseId.startsWith("catalog:")}}
        _canonicalResults.value=null;_appleEditorialResults.value=null
        _appleEditorialArtists.value=null;_appleEditorialTracks.value=null
        _catalogSearchMusicBrainzVisible.value=false;_catalogDiscogsSearchVisible.value=false
    }

    private fun runCanonicalCatalogSearch(query: String) {
        appleMusicWebDetailNavigation.clear()
        appleMusicWebSearchUi.clear()
        val providers = eligibleCatalogSearchProviders()
        if (BuiltInProviderKeys.APPLE_MUSIC_WEB in providers) {
            // Initialize one ordered query epoch. Subsequent filter routing
            // does not clear the coverage of providers already consulted.
            canonicalSearchJob?.cancel()
            canonicalTypeaheadJob?.cancel()
            appleEditorialSearchJob?.cancel()
            appleArtistSearchJob?.cancel()
            appleTrackSearchJob?.cancel()
            resetCanonicalSearchPagination()
            resetApplePublicSearchPaging()
            catalogMusicBrainzQuery = null
            catalogAppleQuery = null
            catalogDiscogsQuery = null
            discogsNativeCatalog.clearSearch()
            discogsNativeCatalog.backAll()
            backAppleEditorialAlbum()
            backAppleEditorialArtist()
            clearCanonicalCatalogNavigation()
            _detailStack.update { pages -> pages.filterNot { it.browseId.startsWith("catalog:") } }
            _canonicalResults.value = null
            _appleEditorialResults.value = null
            _appleEditorialArtists.value = null
            _appleEditorialTracks.value = null
            _catalogSearchMusicBrainzVisible.value = false
            _catalogDiscogsSearchVisible.value = false
            _searchScrollReset.value += 1
            routeCatalogFilterFromExistingSearch(query)
            return
        }
        _catalogDiscogsSearchVisible.value = true
        when (providers.firstOrNull()) {
            BuiltInProviderKeys.DISCOGS -> {
                // Source-native pages must not inherit a previous Apple detail
                // route when a provider is switched or reordered.
                backAppleEditorialAlbum()
                backAppleEditorialArtist()
                canonicalSearchJob?.cancel()
                canonicalTypeaheadJob?.cancel()
                appleEditorialSearchJob?.cancel()
                appleArtistSearchJob?.cancel()
                appleTrackSearchJob?.cancel()
                resetCanonicalSearchPagination()
                resetApplePublicSearchPaging()
                clearCanonicalCatalogNavigation()
                // A MusicBrainz DetailPage still present in the shared stack
                // must never outrank a subsequently selected Discogs artist
                // route. Keep other device/library pages untouched.
                _detailStack.update { pages ->
                    pages.filterNot { it.browseId.startsWith("catalog:") }
                }
                _searchScrollReset.value += 1
                _catalogSearchMusicBrainzVisible.value = false
                _canonicalResults.value = null
                _appleEditorialResults.value = null
                _appleEditorialArtists.value = null
                _appleEditorialTracks.value = null
                discogsNativeCatalog.search(query)
            }
            BuiltInProviderKeys.MUSICBRAINZ -> {
                discogsNativeCatalog.clearSearch()
                discogsNativeCatalog.backAll()
                // The previous Apple artist/album must not remain a visible
                // native route after MusicBrainz takes over Search.
                backAppleEditorialAlbum()
                backAppleEditorialArtist()
                _catalogSearchMusicBrainzVisible.value = true
                runMusicBrainzCatalogSearch(
                    query, allowAppleFallback = BuiltInProviderKeys.ITUNES in providers,
                )
            }
            BuiltInProviderKeys.ITUNES -> {
                discogsNativeCatalog.clearSearch()
                discogsNativeCatalog.backAll()
                canonicalSearchJobProvider = BuiltInProviderKeys.ITUNES
                canonicalSearchJob?.cancel()
                canonicalTypeaheadJob?.cancel()
                resetCanonicalSearchPagination()
                resetApplePublicSearchPaging()
                clearCanonicalCatalogNavigation()
                _searchScrollReset.value += 1
                _canonicalResults.value = null
                _catalogSearchMusicBrainzVisible.value = false
                runAppleEditorialArtistSearch(query)
                runAppleEditorialTrackSearch(query)
                runAppleEditorialAlbumSearch(query)
                canonicalSearchJob = viewModelScope.launch {
                    // Preserve Apple's three native typed searches. MusicBrainz
                    // is consulted only if the winner delivered no usable rows.
                    for (job in listOfNotNull(
                        appleArtistSearchJob, appleTrackSearchJob, appleEditorialSearchJob,
                    )) job.join()
                    val appleFound = catalogSearchHasUsableRows(
                        filter = _filter.value,
                        artists = (_appleEditorialArtists.value as? UiState.Success)
                            ?.data?.isNotEmpty() == true,
                        albums = (_appleEditorialResults.value as? UiState.Success)
                            ?.data?.isNotEmpty() == true,
                        songs = (_appleEditorialTracks.value as? UiState.Success)
                            ?.data?.isNotEmpty() == true,
                    )
                    val current = eligibleCatalogSearchProviders()
                    if (!appleFound && _searchSource.value == SearchSource.CANONICAL &&
                        _query.value.trim() == query &&
                        current.firstOrNull() == BuiltInProviderKeys.ITUNES
                    ) {
                        if (BuiltInProviderKeys.APPLE_MUSIC_WEB in current)
                            viewModelScope.launch { routeCatalogFilterFromExistingSearch(query) }
                        else if (BuiltInProviderKeys.MUSICBRAINZ in current) {
                            _catalogSearchMusicBrainzVisible.value = true
                            runMusicBrainzCatalogSearch(query)
                        }
                    }
                }
            }
            else -> {
                discogsNativeCatalog.clearSearch()
                discogsNativeCatalog.backAll()
                backAppleEditorialAlbum()
                backAppleEditorialArtist()
                canonicalSearchJob?.cancel()
                canonicalTypeaheadJob?.cancel()
                appleEditorialSearchJob?.cancel()
                appleArtistSearchJob?.cancel()
                appleTrackSearchJob?.cancel()
                resetCanonicalSearchPagination()
                resetApplePublicSearchPaging()
                clearCanonicalCatalogNavigation()
                _catalogSearchMusicBrainzVisible.value = true
                _canonicalResults.value = UiState.Success(emptyList())
                _appleEditorialArtists.value = UiState.Success(emptyList())
                _appleEditorialTracks.value = UiState.Success(emptyList())
                _appleEditorialResults.value = UiState.Success(emptyList())
            }
        }
    }

    /** Metadata remains provider-native; no Apple ID is ever recast as an MBID. */
    private fun runMusicBrainzCatalogSearch(
        query: String,
        allowAppleFallback: Boolean = false,
    ) {
        val startedNanos = System.nanoTime()
        val firstPaintReported = java.util.concurrent.atomic.AtomicBoolean(false)
        fun reportFirstPaint(stage: String, count: Int) {
            if (firstPaintReported.compareAndSet(false, true)) {
                recordCanonicalLoadTiming(stage, startedNanos, count)
            }
        }
        canonicalSearchJob?.cancel()
        canonicalTypeaheadJob?.cancel()
        resetCanonicalSearchPagination()
        if (BuiltInProviderKeys.APPLE_MUSIC_WEB !in eligibleCatalogSearchProviders())
            resetApplePublicSearchPaging()
        clearCanonicalCatalogNavigation()
        _searchScrollReset.value += 1
        _canonicalResults.value = UiState.Loading
        catalogMusicBrainzQuery = query
        canonicalSearchJobProvider = BuiltInProviderKeys.MUSICBRAINZ
        val requestOrder = eligibleCatalogSearchProviders()
        val permissionGate = ProviderRuntime.gateOrNull()
        val permissionTicket = permissionGate?.open(
            ProviderCapability.CATALOG_SEARCH, BuiltInProviderKeys.MUSICBRAINZ,
        )
        if (permissionTicket == null) {
            _canonicalResults.value = UiState.Success(emptyList())
            return
        }
        fun mayPublish() = catalogPublicationAllowed(
            permissionGate, permissionTicket,
            correctSource = _searchSource.value == SearchSource.CANONICAL,
            correctQuery = _query.value.trim() == query,
            visibleProvider = _catalogSearchMusicBrainzVisible.value,
        ) && catalogSearchOrderIsCurrent(
            BuiltInProviderKeys.MUSICBRAINZ, requestOrder, eligibleCatalogSearchProviders(),
        )
        val searchJob = viewModelScope.launch {
            // Do not wait for the first public HTTP response to paint a previously
            // indexed catalog. A sibling IO task also avoids putting Room work
            // in front of the rate-limited MusicBrainz request.
            launch(Dispatchers.IO) {
                val cached = canonicalCachedSearchRows(query)
                if (cached.isNotEmpty() && mayPublish() &&
                    _canonicalResults.value is UiState.Loading
                ) {
                    val verified = withVerifiedLocalBadges(cached)
                    if (mayPublish() && _canonicalResults.value is UiState.Loading) {
                        _canonicalResults.value = UiState.Success(verified)
                        reportFirstPaint("search_cache", verified.size)
                    }
                }
            }
            // Resolve the artist identity FIRST. A query exactly naming an
            // artist must browse that artist's MBID, not return unrelated
            // recordings with the same word in their title.
            val artists = musicBrainzSearch.searchPublicArtists(query, limit = 15)
            val artistScopeMbid = if (artists is MusicBrainzCatalogSearchResult.Success) {
                com.music.aria.data.catalog.metadata.musicBrainzUnambiguousArtistScope(
                    query, artists.page.items,
                )
            } else null
            // Publish the first live typed artist identities while the other
            // three rate-limited requests are still pending. Final results
            // replace this preview after all entity types have been queried.
            if (artists is MusicBrainzCatalogSearchResult.Success &&
                mayPublish() && artists.page.items.isNotEmpty()
            ) {
                val current = (_canonicalResults.value as? UiState.Success)?.data.orEmpty()
                val fresh = artists.page.items.map { hit ->
                    CanonicalCatalogSearchRow(
                        musicBrainzId = hit.musicBrainzId,
                        kind = CanonicalSearchKind.ARTIST,
                        title = hit.name,
                        subtitle = hit.disambiguation ?: hit.country,
                    )
                }
                _canonicalResults.value = UiState.Success(
                    canonicalProgressiveSearchPreview(current, fresh),
                )
                reportFirstPaint("search_artist", fresh.size)
            }
            val recordings = if (artistScopeMbid != null) {
                musicBrainzSearch.searchRecordingsForArtistMbid(artistScopeMbid, limit = 25)
            } else musicBrainzSearch.searchPublicRecordings(
                query, limit = MUSICBRAINZ_PUBLIC_WORK_LANDING_LIMIT,
            )
            // Do not make listeners wait for the two release endpoints just
            // to see the verified recording results. These are metadata-only
            // until the final local MediaAsset claim query has completed.
            if (recordings is MusicBrainzCatalogSearchResult.Success &&
                mayPublish()
            ) {
                val fresh = recordings.page.items
                    .filter(::isCuratedMusicBrainzRecording)
                    .map { hit -> CanonicalCatalogSearchRow(
                        musicBrainzId = hit.musicBrainzId,
                        kind = CanonicalSearchKind.RECORDING,
                        title = hit.title,
                        subtitle = hit.artistDisplay,
                        artistScopeMbid = artistScopeMbid,
                        coverReleaseMbid = hit.coverReleaseMbid,
                        coverGroupMbid = hit.coverGroupMbid,
                        durationMs = hit.durationMs,
                        artistCreditMbids = hit.artistCreditMbids,
                    ) }
                val current = (_canonicalResults.value as? UiState.Success)?.data.orEmpty()
                if (fresh.isNotEmpty()) {
                    _canonicalResults.value = UiState.Success(
                        canonicalProgressiveSearchPreview(current, fresh),
                    )
                    reportFirstPaint("search_recordings", fresh.size)
                }
            }
            val groups = if (artistScopeMbid != null) {
                musicBrainzSearch.searchReleaseGroupsForArtistMbid(artistScopeMbid, limit = 15)
            } else musicBrainzSearch.searchPublicReleaseGroups(
                query, limit = MUSICBRAINZ_PUBLIC_WORK_LANDING_LIMIT,
            )
            if (groups is MusicBrainzCatalogSearchResult.Success &&
                mayPublish()
            ) {
                val fresh = groups.page.items.filter(::isCuratedMusicBrainzReleaseGroup)
                    .map { hit -> CanonicalCatalogSearchRow(
                    musicBrainzId = hit.musicBrainzId,
                    kind = CanonicalSearchKind.RELEASE_GROUP,
                    title = hit.title,
                    subtitle = hit.artistDisplay ?: hit.primaryType,
                    releaseDate = hit.firstReleaseDate,
                    releaseKind = hit.primaryType,
                    secondaryTypes = hit.secondaryTypes,
                    artistCreditMbids = hit.artistCreditMbids,
                    artistScopeMbid = artistScopeMbid,
                ) }
                val current = (_canonicalResults.value as? UiState.Success)?.data.orEmpty()
                if (fresh.isNotEmpty()) {
                    _canonicalResults.value = UiState.Success(
                        canonicalProgressiveSearchPreview(current, fresh),
                    )
                    reportFirstPaint("search_groups", fresh.size)
                }
            }
            val editions = if (artistScopeMbid != null) {
                musicBrainzSearch.searchReleasesForArtistMbid(artistScopeMbid, limit = 15)
            } else musicBrainzSearch.searchPublicReleases(query, limit = MUSICBRAINZ_PUBLIC_WORK_LANDING_LIMIT)
            if (!mayPublish()) return@launch
            if (groups is MusicBrainzCatalogSearchResult.Success) {
                try {
                    withContext(Dispatchers.IO) {
                        MusicBrainzCatalogIndex(
                            CanonicalCatalogDatabase.get(getApplication<Application>()),
                        ).persistReleaseGroups(groups.page.items)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { /* Offline index is optional, never an audio stream. */ }
            }
            if (artists is MusicBrainzCatalogSearchResult.Success) {
                try {
                    withContext(Dispatchers.IO) {
                        MusicBrainzCatalogIndex(
                            CanonicalCatalogDatabase.get(getApplication<Application>()),
                        ).persistArtists(artists.page.items)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { /* Network results remain independent. */ }
            }
            if (editions is MusicBrainzCatalogSearchResult.Success) {
                try {
                    withContext(Dispatchers.IO) {
                        MusicBrainzCatalogIndex(
                            CanonicalCatalogDatabase.get(getApplication<Application>()),
                        ).persistReleases(editions.page.items)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { /* Never mistake edition metadata for available audio. */ }
            }
            // A public Recording remains known even with zero MediaAssets.
            // Only a trusted MBID claim creates/reuses a canonical identity;
            // never match local tracks by title or artist name.
            val catalogedAssetMbids = if (recordings is MusicBrainzCatalogSearchResult.Success) {
                try {
                    withContext(Dispatchers.IO) {
                        val db = CanonicalCatalogDatabase.get(getApplication<Application>())
                        MusicBrainzCatalogIndex(db).persistRecordings(recordings.page.items)
                        db.catalogDao().musicBrainzRecordingMbidsWithPersonalAssets(
                            recordings.page.items.map { it.musicBrainzId },
                            (setOf("local-mediastore") +
                            configuredCanonicalPersonalProviderKeys(getApplication<Application>())
                                .filter { key ->
                                    isCanonicalPersonalProviderCurrentlyAuthorized(
                                        getApplication<Application>(), key,
                                    )
                                }).toList(),
                        ).toSet()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptySet()
                }
            } else emptySet()
            val rows = buildList {
                if (recordings is MusicBrainzCatalogSearchResult.Success) {
                    recordings.page.items.filter(::isCuratedMusicBrainzRecording).forEach { hit ->
                        add(CanonicalCatalogSearchRow(
                            musicBrainzId = hit.musicBrainzId,
                            kind = CanonicalSearchKind.RECORDING,
                            title = hit.title,
                            subtitle = hit.artistDisplay,
                            hasCatalogedAsset = hit.musicBrainzId in catalogedAssetMbids,
                            artistScopeMbid = artistScopeMbid,
                            coverReleaseMbid = hit.coverReleaseMbid,
                            coverGroupMbid = hit.coverGroupMbid,
                            durationMs = hit.durationMs,
                            artistCreditMbids = hit.artistCreditMbids,
                        ))
                    }
                }
                if (groups is MusicBrainzCatalogSearchResult.Success) {
                    groups.page.items.filter(::isCuratedMusicBrainzReleaseGroup).forEach { hit ->
                        add(CanonicalCatalogSearchRow(
                            musicBrainzId = hit.musicBrainzId,
                            kind = CanonicalSearchKind.RELEASE_GROUP,
                            title = hit.title,
                            subtitle = hit.artistDisplay ?: hit.primaryType,
                            releaseDate = hit.firstReleaseDate,
                            releaseKind = hit.primaryType,
                            secondaryTypes = hit.secondaryTypes,
                            artistCreditMbids = hit.artistCreditMbids,
                            artistScopeMbid = artistScopeMbid,
                        ))
                    }
                }
                if (editions is MusicBrainzCatalogSearchResult.Success) {
                    editions.page.items.filter(::isCuratedMusicBrainzRelease).forEach { hit ->
                        add(CanonicalCatalogSearchRow(
                            musicBrainzId = hit.musicBrainzId,
                            kind = CanonicalSearchKind.RELEASE,
                            title = hit.title,
                            subtitle = listOfNotNull(hit.artistDisplay, hit.country, hit.releaseDate)
                                .joinToString(" · "),
                            releaseDate = hit.releaseDate,
                            artistScopeMbid = artistScopeMbid,
                            coverGroupMbid = hit.releaseGroupMbid,
                            artistCreditMbids = hit.artistCreditMbids,
                        ))
                    }
                }
                if (artists is MusicBrainzCatalogSearchResult.Success) {
                    artists.page.items.forEach { hit ->
                        add(CanonicalCatalogSearchRow(
                            musicBrainzId = hit.musicBrainzId,
                            kind = CanonicalSearchKind.ARTIST,
                            title = hit.name,
                            subtitle = hit.disambiguation ?: hit.country,
                        ))
                    }
                }
            }.distinctBy { it.kind to it.musicBrainzId }
            val pageCursors = CanonicalSearchPageCursors.initial(
                query, recordings, groups, editions, artists,
                artistScopeMbid = artistScopeMbid,
            )
            canonicalSearchPageCursors = pageCursors
            _canonicalSearchHasMore.value = pageCursors.hasMore
            val failedKinds = buildSet<CanonicalSearchKind> {
                if (recordings is MusicBrainzCatalogSearchResult.Failure) add(CanonicalSearchKind.RECORDING)
                if (groups is MusicBrainzCatalogSearchResult.Failure) add(CanonicalSearchKind.RELEASE_GROUP)
                if (editions is MusicBrainzCatalogSearchResult.Failure) add(CanonicalSearchKind.RELEASE)
                if (artists is MusicBrainzCatalogSearchResult.Failure) add(CanonicalSearchKind.ARTIST)
            }
            // Recover each failed type independently. Successful MusicBrainz
            // responses take precedence and must not be replaced by stale cache.
            val cached: List<CanonicalCatalogSearchRow> = if (failedKinds.isEmpty()) {
                emptyList()
            } else try {
                withContext(Dispatchers.IO) {
                    val dao = CanonicalCatalogDatabase.get(getApplication<Application>()).catalogDao()
                    buildList {
                        if (CanonicalSearchKind.RECORDING in failedKinds) {
                            val known = dao.searchKnownMusicBrainzRecordings(query, 25)
                            val available = dao.musicBrainzRecordingMbidsWithPersonalAssets(
                                known.map { it.musicBrainzId },
                                (setOf("local-mediastore") +
                            configuredCanonicalPersonalProviderKeys(getApplication<Application>())
                                .filter { key ->
                                    isCanonicalPersonalProviderCurrentlyAuthorized(
                                        getApplication<Application>(), key,
                                    )
                                }).toList(),
                            ).toSet()
                            known.filter(::isCuratedMusicBrainzRecording)
                                .filter { publicMusicBrainzWorkMatches(query, it.title, it.artistDisplay) }.forEach { hit -> add(CanonicalCatalogSearchRow(
                                hit.musicBrainzId, CanonicalSearchKind.RECORDING,
                                hit.title, hit.artistDisplay,
                                hasCatalogedAsset = hit.musicBrainzId in available,
                                fromOfflineCache = true,
                                durationMs = hit.durationMs,
                            )) }
                        }
                        if (CanonicalSearchKind.RELEASE_GROUP in failedKinds) {
                            dao.searchKnownMusicBrainzGroups(query, 25)
                                .filter(::isCuratedMusicBrainzReleaseGroup)
                                .filter { publicMusicBrainzWorkMatches(query, it.title, it.artistDisplay) }.forEach { hit ->
                                add(CanonicalCatalogSearchRow(
                                    hit.musicBrainzId, CanonicalSearchKind.RELEASE_GROUP, hit.title,
                                    hit.artistDisplay ?: hit.primaryType, fromOfflineCache = true,
                                    releaseDate = hit.firstReleaseDate,
                                    releaseKind = hit.primaryType, secondaryTypes = hit.secondaryTypes,
                                ))
                            }
                        }
                        if (CanonicalSearchKind.RELEASE in failedKinds) {
                            dao.searchKnownMusicBrainzReleases(query, 25)
                                .filter(::isCuratedMusicBrainzRelease)
                                .filter { publicMusicBrainzWorkMatches(query, it.title, it.artistDisplay) }.forEach { hit ->
                                add(CanonicalCatalogSearchRow(
                                    hit.musicBrainzId, CanonicalSearchKind.RELEASE, hit.title,
                                    listOfNotNull(hit.artistDisplay, hit.country, hit.releaseDate)
                                        .joinToString(" · "), fromOfflineCache = true,
                                ))
                            }
                        }
                        if (CanonicalSearchKind.ARTIST in failedKinds) {
                            publicMusicBrainzArtistRows(query, dao.searchKnownMusicBrainzArtists(query, 25)).forEach { hit ->
                                add(CanonicalCatalogSearchRow(
                                    hit.musicBrainzId, CanonicalSearchKind.ARTIST, hit.name,
                                    hit.disambiguation ?: hit.country, fromOfflineCache = true,
                                ))
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (!mayPublish()) return@launch
            val mergedSearchRows = mergeCanonicalSearchRows(rows, cached, failedKinds)
            val editionLabelRows = canonicalSearchRowsWithOfficialEditionTitles(
                mergedSearchRows,
                if (editions is MusicBrainzCatalogSearchResult.Success) editions.page.items
                else emptyList(),
            )
            val deduplicated = canonicalSearchRowsWithoutRedundantEditions(
                editionLabelRows.filter { row ->
                    row.kind != CanonicalSearchKind.RECORDING || canonicalStreamingTitleIsSafe(row.title)
                },
            )
            val combined = withVerifiedLocalBadges(
                if (artistScopeMbid != null) deduplicated else rankMusicBrainzInitialAlbumRows(
                    query, deduplicated,
                    if (groups is MusicBrainzCatalogSearchResult.Success) groups.page.items else emptyList(),
                    if (editions is MusicBrainzCatalogSearchResult.Success) editions.page.items else emptyList(),
                ),
            )
            if (!mayPublish()) return@launch
            _canonicalResults.value =
                if (failedKinds.size == CanonicalSearchKind.entries.size && combined.isEmpty()) {
                    UiState.Error("MusicBrainz unavailable and no local matches")
                } else UiState.Success(combined)
            if (combined.isNotEmpty()) reportFirstPaint("search_complete_first", combined.size)
            recordCanonicalLoadTiming("search_complete", startedNanos, combined.size)
            val matchedFilter = catalogSearchHasUsableRows(
                filter = _filter.value,
                artists = combined.any { it.kind == CanonicalSearchKind.ARTIST },
                albums = combined.any {
                    it.kind == CanonicalSearchKind.RELEASE ||
                        it.kind == CanonicalSearchKind.RELEASE_GROUP
                },
                songs = combined.any { it.kind == CanonicalSearchKind.RECORDING },
            )
            if (BuiltInProviderKeys.APPLE_MUSIC_WEB in eligibleCatalogSearchProviders()) {
                val finishing = currentCoroutineContext()[Job]
                viewModelScope.launch {
                    finishing?.join()
                    if (_searchSource.value == SearchSource.CANONICAL &&
                        _query.value.trim() == query && searchSubmitted)
                        routeCatalogFilterFromExistingSearch(query)
                }
            } else if (allowAppleFallback && !matchedFilter &&
                eligibleCatalogSearchProviders().firstOrNull() == BuiltInProviderKeys.MUSICBRAINZ &&
                BuiltInProviderKeys.ITUNES in eligibleCatalogSearchProviders()
            ) {
                _catalogSearchMusicBrainzVisible.value = false
                runAppleEditorialArtistSearch(query)
                runAppleEditorialTrackSearch(query)
                runAppleEditorialAlbumSearch(query)
            }
            // Preserve the same native presentation paths for all providers.
        }
        val unregister = permissionGate.onRevoke(permissionTicket) { searchJob.cancel() }
        searchJob.invokeOnCompletion { unregister() }
        canonicalSearchJob = searchJob
    }


    /** Each entity type continues independently; failures retain its raw offset for retry. */
    fun loadMoreCanonicalSearchResults() {
        val lease = canonicalCatalogSearchPagingLease(ProviderRuntime.gateOrNull()) ?: return
        if (!_catalogSearchMusicBrainzVisible.value) return
        val cursor = canonicalSearchPageCursors ?: return
        if (_searchSource.value != SearchSource.CANONICAL ||
            _query.value.trim() != cursor.query ||
            _canonicalDetail.value != null ||
            _canonicalSearchLoadingMore.value ||
            !cursor.hasMore ||
            _canonicalResults.value !is UiState.Success
        ) return
        _canonicalSearchLoadingMore.value = true
        canonicalSearchPagingJob?.cancel()
        val pagingJob = viewModelScope.launch {
            try {
                val recordings = cursor.recordings?.let { offset ->
                    cursor.artistScopeMbid?.let {
                        musicBrainzSearch.searchRecordingsForArtistMbid(it, limit = 25, offset = offset)
                    } ?: musicBrainzSearch.searchPublicRecordings(cursor.query, limit = 25, offset = offset)
                }
                val groups = cursor.groups?.let { offset ->
                    cursor.artistScopeMbid?.let {
                        musicBrainzSearch.searchReleaseGroupsForArtistMbid(it, limit = 15, offset = offset)
                    } ?: musicBrainzSearch.searchPublicReleaseGroups(cursor.query, limit = 15, offset = offset)
                }
                val editions = cursor.releases?.let { offset ->
                    cursor.artistScopeMbid?.let {
                        musicBrainzSearch.searchReleasesForArtistMbid(it, limit = 15, offset = offset)
                    } ?: musicBrainzSearch.searchPublicReleases(cursor.query, limit = 15, offset = offset)
                }
                val artists = cursor.artists?.let {
                    musicBrainzSearch.searchPublicArtists(cursor.query, limit = 15, offset = it)
                }
                if (!lease.isCurrent() ||
                    !_catalogSearchMusicBrainzVisible.value ||
                    _searchSource.value != SearchSource.CANONICAL ||
                    _query.value.trim() != cursor.query ||
                    canonicalSearchPageCursors !== cursor || _canonicalDetail.value != null
                ) return@launch

                val assetMbids = try {
                    withContext(Dispatchers.IO) {
                        val db = CanonicalCatalogDatabase.get(getApplication<Application>())
                        val index = MusicBrainzCatalogIndex(db)
                        if (groups is MusicBrainzCatalogSearchResult.Success) {
                            index.persistReleaseGroups(groups.page.items)
                        }
                        if (editions is MusicBrainzCatalogSearchResult.Success) {
                            index.persistReleases(editions.page.items)
                        }
                        if (artists is MusicBrainzCatalogSearchResult.Success) {
                            index.persistArtists(artists.page.items)
                        }
                        if (recordings is MusicBrainzCatalogSearchResult.Success) {
                            index.persistRecordings(recordings.page.items)
                            db.catalogDao().musicBrainzRecordingMbidsWithPersonalAssets(
                                recordings.page.items.map { it.musicBrainzId },
                                (setOf("local-mediastore") +
                            configuredCanonicalPersonalProviderKeys(getApplication<Application>())
                                .filter { key ->
                                    isCanonicalPersonalProviderCurrentlyAuthorized(
                                        getApplication<Application>(), key,
                                    )
                                }).toList(),
                            ).toSet()
                        } else emptySet()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptySet()
                }
                if (!lease.isCurrent() ||
                    !_catalogSearchMusicBrainzVisible.value ||
                    _searchSource.value != SearchSource.CANONICAL ||
                    _query.value.trim() != cursor.query || canonicalSearchPageCursors !== cursor ||
                    _canonicalDetail.value != null
                ) return@launch
                val additional = buildList {
                    if (recordings is MusicBrainzCatalogSearchResult.Success) {
                        recordings.page.items.filter(::isCuratedMusicBrainzRecording).forEach { hit ->
                            add(CanonicalCatalogSearchRow(
                                hit.musicBrainzId, CanonicalSearchKind.RECORDING, hit.title,
                                hit.artistDisplay, hasCatalogedAsset = hit.musicBrainzId in assetMbids,
                                artistScopeMbid = cursor.artistScopeMbid,
                                coverReleaseMbid = hit.coverReleaseMbid,
                                coverGroupMbid = hit.coverGroupMbid,
                                durationMs = hit.durationMs,
                                artistCreditMbids = hit.artistCreditMbids,
                            ))
                        }
                    }
                    if (groups is MusicBrainzCatalogSearchResult.Success) {
                        groups.page.items.filter(::isCuratedMusicBrainzReleaseGroup).forEach { hit ->
                            add(CanonicalCatalogSearchRow(
                                hit.musicBrainzId, CanonicalSearchKind.RELEASE_GROUP, hit.title,
                                hit.artistDisplay ?: hit.primaryType,
                                releaseDate = hit.firstReleaseDate, releaseKind = hit.primaryType,
                                secondaryTypes = hit.secondaryTypes,
                                artistCreditMbids = hit.artistCreditMbids,
                                artistScopeMbid = cursor.artistScopeMbid,
                            ))
                        }
                    }
                    if (editions is MusicBrainzCatalogSearchResult.Success) {
                        editions.page.items.filter(::isCuratedMusicBrainzRelease).forEach { hit ->
                            add(CanonicalCatalogSearchRow(
                                hit.musicBrainzId, CanonicalSearchKind.RELEASE, hit.title,
                                listOfNotNull(hit.artistDisplay, hit.country, hit.releaseDate)
                                    .joinToString(" · "),
                                artistScopeMbid = cursor.artistScopeMbid,
                                coverGroupMbid = hit.releaseGroupMbid,
                                artistCreditMbids = hit.artistCreditMbids,
                            ))
                        }
                    }
                    if (artists is MusicBrainzCatalogSearchResult.Success) {
                        artists.page.items.forEach { hit ->
                            add(CanonicalCatalogSearchRow(
                                hit.musicBrainzId, CanonicalSearchKind.ARTIST, hit.name,
                                hit.disambiguation ?: hit.country,
                            ))
                        }
                    }
                }
                val existing = (_canonicalResults.value as? UiState.Success)?.data ?: return@launch
                val appended = (existing + additional).distinctBy { it.kind to it.musicBrainzId }
                val named = canonicalSearchRowsWithOfficialEditionTitles(
                    appended,
                    if (editions is MusicBrainzCatalogSearchResult.Success) editions.page.items
                    else emptyList(),
                )
                val verified = withVerifiedLocalBadges(
                    canonicalSearchRowsWithoutRedundantEditions(named),
                )
                if (!lease.isCurrent() ||
                    !_catalogSearchMusicBrainzVisible.value ||
                    _searchSource.value != SearchSource.CANONICAL ||
                    _query.value.trim() != cursor.query ||
                    canonicalSearchPageCursors !== cursor || _canonicalDetail.value != null
                ) return@launch
                _canonicalResults.value = UiState.Success(verified)
                // ApplePublicSearchPager owns the visible search artwork.
                // Never warm legacy CAA images for this hidden MB page.
                val advanced = cursor.advance(recordings, groups, editions, artists)
                canonicalSearchPageCursors = advanced
                _canonicalSearchHasMore.value = advanced.hasMore
            } finally {
                if (canonicalSearchPageCursors === cursor ||
                    canonicalSearchPageCursors?.query == cursor.query
                ) _canonicalSearchLoadingMore.value = false
            }
        }
        val unregister = lease.cancelJobOnRevoke(pagingJob)
        pagingJob.invokeOnCompletion { unregister() }
        canonicalSearchPagingJob = pagingJob
    }

    /**
     * Asks every enabled addon for [q] in parallel. A slow or failing addon
     * only costs its own rows; the list is the rest of them, round-robin so
     * no single catalogue buries the others.
     */
    private fun runAddonSearch(q: String, recordHistory: Boolean = true) {
        if (recordHistory) SearchHistory.recordAddonQuery(q)
        val selected = _selectedSearchProviderKey.value
            .takeIf { _searchSource.value == SearchSource.ADDONS }
        if (selected?.startsWith("remote:") == true || selected == null) {
            runServerAssetSearch(q)
        } else {
            serverSearchJob?.cancel()
            _serverResults.value = UiState.Success(emptyList())
        }
        addonSearchJob?.cancel()
        if (selected?.startsWith("remote:") == true) {
            // This is an indexed OpenSubsonic/Jellyfin account. Never query
            // unrelated network addons from its dedicated tab.
            _addonResults.value = UiState.Success(emptyList())
            return
        }
        if (recordHistory) _searchScrollReset.value += 1
        val addons = SourceRegistry.active().filterIsInstance<AddonSource>()
            .filter { selected == null || selected == "addon:${it.configId}" }
        if (addons.isEmpty()) {
            _addonResults.value = UiState.Success(emptyList())
            return
        }
        _addonResults.value = UiState.Loading
        addonSearchJob = viewModelScope.launch {
            val perAddon = coroutineScope {
                addons.map { addon ->
                    async {
                        withTimeoutOrNull(ADDON_SEARCH_TIMEOUT_MS) {
                            runCatching { addon.search(q, limit = ADDON_SEARCH_LIMIT) }.getOrDefault(emptyList())
                        } ?: emptyList()
                    }
                }.map { it.await() }
            }
            val merged = buildList {
                val longest = perAddon.maxOfOrNull { it.size } ?: 0
                for (i in 0 until longest) perAddon.forEach { rows -> rows.getOrNull(i)?.let(::add) }
            }
            _addonResults.value = UiState.Success(merged)
        }
    }

    /** Read-only persisted remote search. Playback revalidates account access. */
    private fun runServerAssetSearch(query: String) {
        serverSearchJob?.cancel()
        val selected = _selectedSearchProviderKey.value
            .takeIf { _searchSource.value == SearchSource.ADDONS }
        if (selected?.startsWith("addon:") == true) {
            _serverResults.value = UiState.Success(emptyList())
            return
        }
        val scopedProvider = selected?.removePrefix("remote:")
        _serverResults.value = UiState.Loading
        serverSearchJob = viewModelScope.launch {
            val result: UiState<List<CanonicalServerSearchRow>> = try {
                val rows = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    val eligibleRemote = configuredCanonicalPersonalProviderKeys(app)
                        .filter { it.startsWith("opensubsonic:") || it.startsWith("jellyfin:") }
                    CanonicalCatalogDatabase.get(app).catalogDao()
                        .searchCanonicalRemoteServerAssets(
                            query, limit = 250, providerKeys = eligibleRemote,
                        ).filter {
                            isCanonicalPersonalProviderCurrentlyAuthorized(app, it.providerKey)
                        }
                }
                UiState.Success(rows.asSequence()
                    .filter { scopedProvider == null || it.providerKey == scopedProvider }
                    .distinctBy { it.recordingId to it.providerKey }.map { row ->
                    CanonicalServerSearchRow(
                        recordingId = row.recordingId,
                        mediaAssetId = row.mediaAssetId,
                        providerKey = row.providerKey,
                        title = row.title,
                        artistDisplay = row.artistDisplay,
                        artworkUri = row.artworkUri,
                    )
                }.toList())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                UiState.Error(text(R.string.canonical_discovery_cache_error))
            }
            if (_query.value.trim() == query &&
                _searchSource.value in setOf(
                    SearchSource.CANONICAL, SearchSource.YOUTUBE, SearchSource.ADDONS,
                )
            ) _serverResults.value = result
        }
    }

    /**
     * Points the Search tab at YouTube Music or at the Local Music folder.
     *
     * The query carries over: whatever is in the field is answered again by
     * the source just picked, so flipping is a way to compare the two rather
     * than a reset.
     */
    fun setSearchSource(source: SearchSource) {
        val allowed = effectiveSearchSource(source, SourceRegistry.configs.value)
        searchSourceExplicitlySelected = true
        if (allowed != SearchSource.ADDONS) _selectedSearchProviderKey.value = null
        switchSearchSource(allowed)
    }

    /** An API tab binds one provider, including when switching between two APIs. */
    fun selectSearchProvider(providerKey: String) {
        if (!providerKey.startsWith("addon:") && !providerKey.startsWith("remote:")) return
        if (providerKey == _selectedSearchProviderKey.value &&
            _searchSource.value == SearchSource.ADDONS
        ) return
        _selectedSearchProviderKey.value = providerKey
        searchSourceExplicitlySelected = true
        switchSearchSource(SearchSource.ADDONS, force = true)
    }

    /**
     * Reads the Local Music folder for the Library source. Re-read on every
     * switch to it, so files added since — or a permission granted since —
     * are in the next answer; the last list stays up meanwhile.
     */
    fun loadLibrarySongs() {
        viewModelScope.launch {
            val context = getApplication<Application>()
            _librarySongs.value = if (!LocalMediaRepository.hasStoragePermission(context)) {
                UiState.Error(text(R.string.storage_required_read))
            } else {
                runCatching { LocalMediaRepository.getLocalMusic(context) }.fold(
                    onSuccess = { songs ->
                        if (songs.isEmpty()) UiState.Error(text(R.string.no_local_audio_found))
                        else UiState.Success(songs)
                    },
                    onFailure = { UiState.Error(text(R.string.no_local_audio_found)) },
                )
            }
        }
    }

    /**
     * Reassess the provider for a newly selected tab without blindly
     * resubmitting every already-complete HTTP search.
     *
     * Previous Apple and MB responses are admissible only for the same query.
     * A provider returning artists must not conceal eligible album/songs
     * returned by another provider when the user changes the tab.
     */
    private fun routeCatalogFilterFromExistingSearch(query: String) {
        val order = eligibleCatalogSearchProviders()
        val selected = _filter.value
        if (selected !in setOf(
                SearchFilter.ALL, SearchFilter.ARTISTS,
                SearchFilter.ALBUMS, SearchFilter.SONGS,
            )
        ) return

        val mbCoverage = when {
            catalogMusicBrainzQuery != query -> CatalogFilterCoverage.NOT_QUERIED
            canonicalSearchJobProvider == BuiltInProviderKeys.MUSICBRAINZ &&
                canonicalSearchJob?.isActive == true -> CatalogFilterCoverage.LOADING
            else -> {
                val rows = (_canonicalResults.value as? UiState.Success)?.data.orEmpty()
                if (catalogSearchHasUsableRows(
                    selected,
                    artists = rows.any { it.kind == CanonicalSearchKind.ARTIST },
                    albums = rows.any {
                        it.kind == CanonicalSearchKind.RELEASE ||
                            it.kind == CanonicalSearchKind.RELEASE_GROUP
                    },
                    songs = rows.any { it.kind == CanonicalSearchKind.RECORDING },
                )) CatalogFilterCoverage.MATCHING else CatalogFilterCoverage.EMPTY
            }
        }

        val applePending = when (selected) {
            SearchFilter.ARTISTS -> appleArtistSearchJob?.isActive == true
            SearchFilter.ALBUMS -> appleEditorialSearchJob?.isActive == true
            SearchFilter.SONGS -> appleTrackSearchJob?.isActive == true
            SearchFilter.ALL -> listOfNotNull(
                appleArtistSearchJob, appleEditorialSearchJob, appleTrackSearchJob,
            ).any { it.isActive }
            else -> false
        }
        val appleCoverage = when {
            catalogAppleQuery != query -> CatalogFilterCoverage.NOT_QUERIED
            applePending -> CatalogFilterCoverage.LOADING
            else -> if (catalogSearchHasUsableRows(
                selected,
                artists = (_appleEditorialArtists.value as? UiState.Success)
                    ?.data?.isNotEmpty() == true,
                albums = (_appleEditorialResults.value as? UiState.Success)
                    ?.data?.isNotEmpty() == true,
                songs = (_appleEditorialTracks.value as? UiState.Success)
                    ?.data?.isNotEmpty() == true,
            )) CatalogFilterCoverage.MATCHING else CatalogFilterCoverage.EMPTY
        }
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val amsState = appleMusicWebSearchUi.state.value
        val amsCoverage = if (amsState.query == query && appleMusicWebSearchUi.current())
            amsState.coverage(selected) else CatalogFilterCoverage.NOT_QUERIED
        val discogs = BuiltInProviderKeys.DISCOGS
        val chain = ams in order
        val discogsCoverage = if (!chain) CatalogFilterCoverage.NOT_QUERIED else when {
            selected == SearchFilter.SONGS -> CatalogFilterCoverage.EMPTY
            catalogDiscogsQuery != query -> CatalogFilterCoverage.NOT_QUERIED
            else -> {
                val artistState = discogsNativeCatalog.artists.value
                val albumState = discogsNativeCatalog.releaseSearch.value
                val artists = (artistState as? UiState.Success)?.data?.isNotEmpty() == true
                val albums = (albumState as? UiState.Success)?.data?.isNotEmpty() == true
                when {
                    catalogSearchHasUsableRows(selected,artists,albums,false) -> CatalogFilterCoverage.MATCHING
                    (selected != SearchFilter.ALBUMS && (artistState == null || artistState is UiState.Loading)) ||
                        (selected != SearchFilter.ARTISTS && (albumState == null || albumState is UiState.Loading)) ->
                        CatalogFilterCoverage.LOADING
                    else -> CatalogFilterCoverage.EMPTY
                }
            }
        }
        val choice = catalogSearchFilterRoute(order, mapOf(
            BuiltInProviderKeys.MUSICBRAINZ to mbCoverage,
            BuiltInProviderKeys.ITUNES to appleCoverage,
            ams to amsCoverage,
            discogs to discogsCoverage,
        ))
        when (choice.provider) {
            ams -> selectAmsSearch(query)
            discogs -> if (chain) {
                appleMusicWebSearchUi.deselect()
                _catalogSearchMusicBrainzVisible.value = false
                _catalogDiscogsSearchVisible.value = true
                if (choice.shouldFetch) {
                    catalogDiscogsQuery = query
                    discogsNativeCatalog.search(query)
                }
            }
            BuiltInProviderKeys.MUSICBRAINZ -> {
                if (chain) _catalogDiscogsSearchVisible.value = false
                appleMusicWebSearchUi.deselect()
                _catalogSearchMusicBrainzVisible.value = true
                if (choice.shouldFetch) {
                    runMusicBrainzCatalogSearch(
                        query,
                        allowAppleFallback = order.firstOrNull() ==
                            BuiltInProviderKeys.MUSICBRAINZ &&
                            BuiltInProviderKeys.ITUNES in order && !chain,
                    )
                }
            }
            BuiltInProviderKeys.ITUNES -> {
                if (chain) _catalogDiscogsSearchVisible.value = false
                appleMusicWebSearchUi.deselect()
                _catalogSearchMusicBrainzVisible.value = false
                if (choice.shouldFetch) {
                    runAppleEditorialArtistSearch(query)
                    runAppleEditorialTrackSearch(query)
                    runAppleEditorialAlbumSearch(query)
                    val jobs = listOfNotNull(
                        appleArtistSearchJob, appleTrackSearchJob, appleEditorialSearchJob,
                    )
                    viewModelScope.launch {
                        jobs.forEach { it.join() }
                        if (_searchSource.value == SearchSource.CANONICAL &&
                            _query.value.trim() == query &&
                            searchSubmitted
                        ) routeCatalogFilterFromExistingSearch(query)
                    }
                }
            }
            else -> Unit
        }
    }

    fun onFilterChange(value: SearchFilter) {
        val source = _searchSource.value
        if (source != SearchSource.YOUTUBE && source != SearchSource.CANONICAL) return
        if (_filter.value == value) return
        _filter.value = value
        if (source == SearchSource.CANONICAL) {
            _searchScrollReset.value += 1
            if (searchSubmitted && _query.value.isNotBlank()) {
                ariaContributionUi.start(_query.value.trim(),verifiedCatalogKinds(value))
            }
            return
        }
        searchSubmitted = true
        _searchCommitted.value = true
        runSearch()
    }

    /**
     * A search asked for, as a request the pipeline below decides what to do
     * with.
     *
     * [requestId] is what makes a late answer harmless: a response is only
     * written to the screen if its id is still the newest one asked for.
     */
    private data class SearchRequest(
        val query: String,
        val filter: SearchFilter,
        val requestId: Long,
        val anonymous: Boolean = true,
    )

    private fun cacheKey(query: String, filter: SearchFilter) = "${filter.name}:$query"

    /**
     * The results of the longest earlier query this one starts with — near
     * enough to leave up while the narrower search runs.
     */
    private fun prefixMatch(query: String, filter: SearchFilter): List<SearchResult>? {
        val prefix = "${filter.name}:"
        return searchCache.snapshot()
            .filterKeys { it.startsWith(prefix) && query.startsWith(it.removePrefix(prefix), true) }
            .maxByOrNull { it.key.length }
            ?.value
            ?.rows
    }

    private fun runSearch(anonymous: Boolean = true) {
        if (_searchSource.value != SearchSource.YOUTUBE ||
            effectiveSearchSource(SearchSource.YOUTUBE, SourceRegistry.configs.value) != SearchSource.YOUTUBE
        ) return // No hidden YT search after a provider opt-out.
        val query = _query.value
        if (query.isBlank()) {
            // Nothing in flight can still be waiting to overwrite this: the
            // id it would be checked against has already moved past it.
            newestRequestId.incrementAndGet()
            searchSession = null
            _searchLoadingMore.value = false
            _results.value = null
            return
        }
        val id = newestRequestId.incrementAndGet()
        _searchScrollReset.value += 1
        searchSession = null
        _searchLoadingMore.value = false
        searchRequests.tryEmit(SearchRequest(query, _filter.value, id, anonymous))
    }

    /**
     * Legacy YouTube search events are accepted for restored navigation, but
     * never routed to a retired catalog. Canonical search has its own typed
     * MusicBrainz/MediaStore/OpenSubsonic presentation pipeline.
     */
    private fun startSearchPipeline() = viewModelScope.launch {
        searchRequests.collectLatest { request ->
            searchSession = null
            _searchLoadingMore.value = false
            _results.value = if (request.query.isBlank()) null
                else UiState.Error(text(R.string.legacy_library_youtube_disabled))
        }
    }

    fun loadMoreSearchResults() {
        searchSession = null
        _searchLoadingMore.value = false
    }

    private fun startSuggestPipeline() = viewModelScope.launch {
        suggestRequests.collectLatest { input ->
            _suggestions.value = if (input.isNotBlank() &&
                _searchSource.value == SearchSource.YOUTUBE && !searchSubmitted
            ) listOf(input) else emptyList()
        }
    }

    private fun startTypeaheadMediaPipeline() = viewModelScope.launch {
        suggestRequests.collectLatest {
            _typeaheadResults.value = emptyList()
        }
    }

    /**
     * The enabled non-YouTube sources, asked at the same time and returned
     * split at YouTube's own place in the order.
     *
     * The split is what makes the Sources screen's ordering visible where it
     * matters most. A library server ranked above YouTube puts its own copies
     * at the top of the results — which is the whole point of ranking it there —
     * and one ranked below appears under them instead.
     *
     * Only the Songs filter fans out: albums, artists and playlists are
     * browse-shaped, and [MusicSource] deliberately answers for tracks only.
     *
     * Asked of the playback list rather than every enabled source, so a result
     * offered here is one this connection's ceiling would actually let play —
     * a row that can only be tapped into a YouTube stream is a lie about where
     * the track is coming from.
     */
    private suspend fun sourceResults(
        query: String,
        filter: SearchFilter,
    ): Pair<List<SearchResult>, List<SearchResult>> = coroutineScope {
        if (filter != SearchFilter.SONGS) return@coroutineScope emptyList<SearchResult>() to emptyList()
        val active = SourceRegistry.activeForPlayback()
        val youtubeRank = active.indexOfFirst { it.kind == SourceKind.YOUTUBE }
            .let { if (it < 0) active.size else it }

        val answers = active
            .filter { it.kind != SourceKind.YOUTUBE }
            .map { source ->
                source to async {
                    // Per-source, so one slow or unreachable server delays the
                    // results by at most this much rather than for as long as
                    // its socket takes to give up.
                    runCatching {
                        withTimeout(SOURCE_SEARCH_TIMEOUT_MS) { source.search(query, SOURCE_SEARCH_LIMIT) }
                    }.getOrDefault(emptyList())
                }
            }

        val above = mutableListOf<SearchResult>()
        val below = mutableListOf<SearchResult>()
        answers.forEach { (source, job) ->
            val rows = job.await().map { SearchResult.Track(it) }
            val rank = active.indexOfFirst { it.configId == source.configId }
            if (rank in 0 until youtubeRank) above += rows else below += rows
        }
        above to below
    }

    companion object {
        /** Per-addon budget for the Addons search tab; a slow addon is left out, not waited on. */
        private const val ADDON_SEARCH_TIMEOUT_MS = 12_000L
        private const val ADDON_SEARCH_LIMIT = 20

        /** How many Spotify tracks are looked up on YouTube Music at once. */
        private const val SPOTIFY_MATCH_PARALLELISM = 6

        /**
         * How long a keystroke waits before the typeahead is asked about it.
         *
         * Not the search's timer — searches aren't on a timer any more. This
         * one only stops a fast typist spending a round trip per letter, so it
         * wants to be as short as it can be while still collapsing a burst:
         * long enough that "cold" isn't four lookups, short enough that the
         * list is up by the time the thumb has left the key.
         */
        const val SUGGEST_DEBOUNCE_MS = 180L

        /**
         * Debounce for the parallel media-search pipeline. Slightly longer than
         * text suggestions so it doesn't fire on every single keystroke — a
         * full search is heavier than a suggestion request, and the UI only
         * needs a few results to fill the dropdown.
         */
        const val TYPEAHEAD_MEDIA_DEBOUNCE_MS = 350L

        /**
         * Maximum number of live media results shown in the typeahead dropdown.
         * Enough to give variety without making the list unscrollable.
         */
        const val TYPEAHEAD_MAX_RESULTS = 15

        const val SEARCH_CACHE_ENTRIES = 100

        /**
         * How long any one source gets to answer a search.
         *
         * Short on purpose: these run alongside the YouTube search, and their
         * only job is to be *there* when it lands. A home server reached over
         * a VPN that takes eight seconds has effectively not answered, and
         * holding the whole result list for it would make search feel worse
         * for the sake of results the user can still get by searching again.
         */
        const val SOURCE_SEARCH_TIMEOUT_MS = 4000L

        /** Enough to be worth scrolling, short enough not to bury YouTube's own rows. */
        const val SOURCE_SEARCH_LIMIT = 12

        /**
         * What a page with an empty listing says.
         *
         * Named because it is a state one can be got *out* of, not just a
         * message: an own playlist with nothing in it lands here, and adding the
         * first track to it has to be able to tell "this page is empty" apart
         * from "this page failed to load" — see [appendToOpenPlaylist].
         */

        /**
         * What a downloaded playlist's page says once the files under it are
         * gone.
         *
         * A record here outlives the folder it names — the user is expected to
         * manage Downloads with a file manager — so this is a state its page has
         * to be able to reach, not an error. Named because three places say it:
         * the page, its refresh, and the long-press menu that queues it without
         * opening it.
         */

        fun browseTypeOf(browseId: String, fallback: BrowseType = BrowseType.OTHER): BrowseType = when {
            // Canonical IDs are typed declarations; never infer an artist
            // or an album from a display title, and never treat an Artist
            // as a generic playlist for long-press queue actions.
            browseId.startsWith("catalog:ARTIST:") -> BrowseType.ARTIST
            browseId.startsWith("catalog:RELEASE:") ||
                browseId.startsWith("catalog:RELEASE_GROUP:") -> BrowseType.ALBUM
            // Built for playlists, but an album downloaded whole opens through
            // the same prefix, and its page should read as the album it is.
            browseId.startsWith(Downloads.PLAYLIST_PREFIX) ->
                Downloads.recordIdOf(browseId)
                    ?.let { Downloads.collections.value[it] }
                    ?.takeIf { !it.playlist }
                    ?.let { BrowseType.ALBUM }
                    ?: BrowseType.PLAYLIST
            browseId.startsWith(LocalGroups.PREFIX) -> LocalGroups.typeOf(browseId) ?: fallback
            browseId.startsWith("UC") -> BrowseType.ARTIST
            browseId.startsWith("MPREb") || browseId.startsWith("VLOLAK") || browseId.startsWith("OLAK") -> BrowseType.ALBUM
            browseId.startsWith("VL") || browseId.startsWith("PL") -> BrowseType.PLAYLIST
            else -> fallback
        }
    }

    /**
     * A remote file library behind a `local:` page: how to list it and what
     * an empty listing says. One entry per library keeps the detail loader,
     * the refresher and the queue collector from each repeating the switch —
     * a third library adds one line here and nothing anywhere else.
     */
    private data class RemoteLibrary(
        val emptyRes: Int,
        val songs: suspend () -> List<Song>,
    )

    private fun remoteLibrary(browseId: String): RemoteLibrary? = when (browseId) {
        com.music.aria.data.webdav.WebDavConfig.BROWSE_ID ->
            RemoteLibrary(
                R.string.webdav_empty,
                com.music.aria.data.webdav.WebDavRepository::getSongs,
            )
        com.music.aria.data.smb.SmbConfig.BROWSE_ID ->
            RemoteLibrary(
                R.string.smb_empty,
                com.music.aria.data.smb.SmbRepository::getSongs,
            )
        else -> null
    }

    private suspend fun remoteSongsState(remote: RemoteLibrary): UiState<List<Song>> =
        com.music.aria.data.remote.RemoteListing.state(runCatching { remote.songs() }, text(remote.emptyRes))

    /**
     * Re-reads an open remote-library page after its server settings change.
     * A no-op when the page isn't open — the next visit lists fresh anyway.
     */
    private fun reloadRemoteDetail(browseId: String) {
        if (_detailStack.value.any { page -> page.browseId == browseId }) {
            reloadLocalDetail(browseId)
        }
    }

    fun openDetail(
        browseId: String,
        title: String,
        subtitle: String = "",
        thumbnailUrl: String? = null,
        type: BrowseType = BrowseType.OTHER,
    ) {
        // MusicBrainz has no YouTube playlist/album browse ID. Opening a
        // catalog card through an overflow menu must use the same native
        // metadata route as tapping its tile; no retired backend request.
        if (browseId.startsWith("catalog:")) {
            val known = (
                (_canonicalDetail.value as? UiState.Success)?.data?.rows.orEmpty() +
                (_canonicalDiscoveryCatalog.value as? UiState.Success)?.data.orEmpty() +
                (_canonicalResults.value as? UiState.Success)?.data.orEmpty()
            ).firstOrNull { canonicalNativeBrowseId(it) == browseId }
            val target = known ?: canonicalRowFromBrowseTarget(
                browseId, title, subtitle, thumbnailUrl,
            )
            if (target != null) openCanonicalNativeDetail(target)
            return
        }
        // A fast double tap used to push two identical loading pages and launch
        // two identical browse requests. Besides wasting the connection, both
        // completions then raced to update every matching browse id in the
        // stack. The page is pushed synchronously, so this closes that window
        // without suppressing a deliberate revisit after the first page loads.
        if (_detailStack.value.lastOrNull()?.let {
                it.browseId == browseId && it.songs is UiState.Loading
            } == true
        ) return
        if (browseId.startsWith(SPOTIFY_PAGE_PREFIX)) {
            openSpotifyPage(browseId, title, subtitle, thumbnailUrl)
            return
        }
        val resolved = browseTypeOf(browseId, type)
        _detailStack.value += DetailPage(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = thumbnailUrl,
            songs = UiState.Loading,
            type = resolved,
        )
        viewModelScope.launch {
            var sections = emptyList<HomeShelf>()
            // Callers that open an artist from a track — the player, the
            // long-press menu — only have that track's cover art and its full
            // credit ("A, B & C") to hand, so the page swaps in the artist's
            // own picture and name once they arrive.
            var artwork: String? = null
            var name: String? = null
            /**
             * The credit line, when the page had to supply its own.
             *
             * Only a link tapped outside the app arrives with neither — see
             * [com.music.aria.playback.MusicLink]. Every other caller was
             * looking at a card that already said this.
             */
            var credit: String? = null
            /** Set when the track list carries on past its first response. */
            var more: String? = null
            /** Tracks YouTube offers to round the playlist out — see [DetailPage.suggestedSongs]. */
            var suggested: List<Song> = emptyList()
            /** Whether this release is already saved — see [DetailPage.library]. */
            var library: LibraryState? = null
            /** YouTube's own "About" blurb — see [DetailPage.description]. */
            var description: String? = null
            /** Artist header stats — see [DetailPage.subscriberCountText]. */
            var subscriberCountText: String? = null
            var monthlyListenerCount: String? = null
            /** Whether this artist is subscribed to — see [DetailPage.subscription]. */
            var subscription: SubscriptionState? = null
            val localPlaylist = com.music.aria.data.spotify.LocalPlaylistStore.getPlaylist(browseId)
            val remote = remoteLibrary(browseId)
            // A release downloaded whole and opened by its YouTube id — the
            // Playlists shelf, a search hit — used to wait on the network for
            // tracks already on the device, and showed an error with no
            // connection at all. Its downloaded copy goes up first; the
            // online listing replaces it if and when that arrives.
            val onDevice = if (localPlaylist == null && remote == null && !browseId.startsWith("local:")) {
                downloadedCopyOf(browseId)
            } else {
                emptyList()
            }
            if (onDevice.isNotEmpty()) {
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId == browseId && it.songs is UiState.Loading) it.copy(songs = UiState.Success(onDevice)) else it
                }
            }
            if (localPlaylist != null) {
                name = localPlaylist.title
                credit = getApplication<Application>().getString(R.string.local_playlist_subtitle, localPlaylist.songs.size)
                artwork = localPlaylist.songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
            }
            val local = localPageState(browseId)
            // Library/Spotify/provider-owned pages are resolved above. Historical
            // YouTube browse IDs remain readable, but never initiate a network lookup.
            val safeState = local ?: UiState.Error(text(R.string.legacy_library_youtube_disabled))
            // Update by id — the user may have pushed another page meanwhile.
            // A page showing its downloaded copy takes only a real listing: a
            // failed or empty fetch leaves the downloaded tracks up.
            _detailStack.value = _detailStack.value.map {
                if (it.browseId == browseId &&
                    (it.songs is UiState.Loading || (onDevice.isNotEmpty() && safeState is UiState.Success))
                ) {
                    it.copy(
                        songs = safeState,
                        sections = if (safeState is UiState.Error) emptyList() else sections,
                        thumbnailUrl = artwork ?: it.thumbnailUrl,
                        title = name ?: it.title,
                        subtitle = credit ?: it.subtitle,
                        suggestedSongs = suggested,
                        continuation = more,
                        library = library,
                        description = description,
                        subscriberCountText = subscriberCountText,
                        monthlyListenerCount = monthlyListenerCount,
                        subscription = subscription,
                    )
                } else {
                    it
                }
            }
        }
    }

    /**
     * A Spotify playlist opened as an ordinary playlist page.
     *
     * Spotify's rows go up as soon as they are read, each marked as still
     * waiting on a verified MediaStore/Navidrome asset (see [isMatchPending]).
     * Resolved assets replace rows in place; unmatched entries retain Spotify
     * metadata, never a guessed YouTube video or canonical Recording identity.
     */
    private fun openSpotifyPage(browseId: String, title: String, subtitle: String, thumbnailUrl: String?) {
        _detailStack.value += DetailPage(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = thumbnailUrl,
            songs = UiState.Loading,
            type = BrowseType.PLAYLIST,
        )
        viewModelScope.launch {
            val playlistId = browseId.removePrefix(SPOTIFY_PAGE_PREFIX)
            fun open() = _detailStack.value.any { it.browseId == browseId }
            fun setSongs(songs: UiState<List<Song>>) {
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId == browseId) it.copy(songs = songs) else it
                }
            }
            // The list only had a thumbnail; the full-size cover replaces it
            // once this page has asked for it.
            launch {
                val cover = runCatching { SpotifyLibrary.cover(playlistId) }.getOrNull() ?: return@launch
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId == browseId) it.copy(thumbnailUrl = cover) else it
                }
            }
            val tracks = runCatching {
                SpotifyLibrary.tracks(playlistId) { soFar ->
                    setSongs(UiState.Success(soFar.map { it.asPendingSong() }))
                }
            }.getOrElse {
                setSongs(UiState.Error(it.message ?: text(R.string.failed)))
                return@launch
            }
            if (tracks.isEmpty()) {
                setSongs(UiState.Error(text(R.string.spotify_empty_tracks)))
                return@launch
            }
            // Resolve only from the user's canonical MediaStore/server assets.
            // A Spotify track ID is never a RecordingId and never falls back
            // to the first YouTube result. Ambiguity remains metadata-only.
            val allowedSpotifyProviders = withContext(Dispatchers.IO) {
                configuredCanonicalPersonalProviderKeys(getApplication<Application>()).toList()
            }
            val gate = Semaphore(SPOTIFY_MATCH_PARALLELISM)
            coroutineScope {
                tracks.forEachIndexed { index, track ->
                    launch {
                        gate.withPermit {
                            if (!open()) return@withPermit
                            val match = try {
                                withContext(Dispatchers.IO) {
                                    val app = getApplication<Application>()
                                    val candidates = CanonicalCatalogDatabase.get(app)
                                        .catalogDao()
                                        .spotifyCanonicalAssetCandidates(
                                            track.title, allowedSpotifyProviders,
                                        ).filter {
                                            isCanonicalPersonalProviderCurrentlyAuthorized(
                                                    app, it.providerKey,
                                                )
                                        }
                                    selectSpotifyCanonicalAsset(track, candidates)?.let { asset ->
                                        spotifyCanonicalAssetAsSong(track, asset)
                                    }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // A stale/disconnected provider never makes a
                                // Spotify playlist fail or creates fake audio.
                                null
                            }
                            val found = match?.copy(thumbnailUrl = match.thumbnailUrl ?: track.imageUrl)
                                ?: track.asPendingSong().let {
                                    it.copy(videoId = SPOTIFY_MISSING_PREFIX + track.id)
                                }
                            _detailStack.value = _detailStack.value.map { page ->
                                val list = (page.songs as? UiState.Success<List<Song>>)?.data
                                if (page.browseId == browseId && list != null && index < list.size) {
                                    page.copy(songs = UiState.Success(list.toMutableList().also { it[index] = found }))
                                } else page
                            }
                        }
                    }
                }
            }
        }
    }

    private fun SpotifyTrack.asPendingSong() = Song(
        videoId = SPOTIFY_PENDING_PREFIX + id,
        title = title,
        artist = artist,
        thumbnailUrl = imageUrl,
        durationText = durationMs.takeIf { it > 0 }?.let { ms ->
            "%d:%02d".format(ms / 60000, ms / 1000 % 60)
        },
        albumName = album,
    )

    /**
     * Pushes one album, playlist or artist out of a device folder as a page of
     * its own, with the rows the folder already had in hand — so it opens on
     * its tracks rather than on a skeleton while the folder is read again.
     * [reloadLocalDetail] keeps it current from there, like any `local:` page.
     */
    fun openLocalGroup(group: LocalGroup) {
        if (_detailStack.value.lastOrNull()?.browseId == group.browseId) return
        _detailStack.value += DetailPage(
            browseId = group.browseId,
            title = group.title,
            subtitle = group.subtitle,
            thumbnailUrl = group.thumbnailUrl,
            songs = if (group.songs.isEmpty()) UiState.Error(text(R.string.no_tracks_here)) else UiState.Success(group.songs),
            type = group.type,
            sections = if (LocalGroups.isArtist(group.browseId)) {
                LocalGroups.artistReleaseShelves(group.browseId, group.songs)
            } else emptyList(),
        )
    }

    fun reloadLocalDetail(browseId: String) {
        viewModelScope.launch {
            val state = localPageState(browseId) ?: return@launch
            _detailStack.value = _detailStack.value.map {
                if (it.browseId == browseId) {
                    it.copy(
                        songs = state,
                        sections = if (LocalGroups.isArtist(browseId) &&
                            state is UiState.Success
                        ) LocalGroups.artistReleaseShelves(browseId, state.data)
                        else it.sections,
                    )
                } else it
            }
        }
    }

    /**
     * The listing behind a page whose tracks come from this device or a file
     * server rather than YouTube — a device folder, a release downloaded whole,
     * a playlist in the app's own store, a remote library, or one album or
     * artist grouped out of a folder — or null for every other page.
     *
     * The one place each of those is read, so opening a page, refreshing it
     * and queueing it from a menu can't disagree about what is on it.
     */
    private suspend fun localPageState(browseId: String): UiState<List<Song>>? {
        val context = getApplication<Application>()
        fun nonEmpty(songs: List<Song>, empty: () -> String): UiState<List<Song>> =
            if (songs.isEmpty()) UiState.Error(empty()) else UiState.Success(songs)

        com.music.aria.data.spotify.LocalPlaylistStore.getPlaylist(browseId)?.let { playlist ->
            return nonEmpty(playlist.songs) { text(R.string.spotify_import_empty_playlist) }
        }
        remoteLibrary(browseId)?.let { return remoteSongsState(it) }
        LocalGroups.folderOf(browseId)?.let { folderId ->
            // Read off a fresh listing of the folder it came from: a grouping
            // has nothing of its own to read, and whatever the folder says
            // when it can't be listed is what this page says too.
            return when (val folder = localPageState(folderId)) {
                is UiState.Success -> nonEmpty(LocalGroups.songsOf(browseId, folder.data)) { text(R.string.no_tracks_here) }
                null -> UiState.Error(text(R.string.no_tracks_here))
                else -> folder
            }
        }
        return when {
            Downloads.recordIdOf(browseId) != null ->
                nonEmpty(downloadedPlaylist(browseId)) { text(R.string.downloaded_playlist_empty) }
            browseId == "local:downloads" ->
                nonEmpty(Downloads.getDownloadedSongs(context)) { "No downloaded tracks" }
            browseId == CACHE_FOLDER_BROWSE_ID -> cachedSongsState()
            browseId == "local:all" -> if (!LocalMediaRepository.hasStoragePermission(context)) {
                UiState.Error(text(R.string.storage_required_read))
            } else {
                nonEmpty(LocalMediaRepository.getLocalMusic(context)) { text(R.string.no_local_audio_found) }
            }
            else -> null
        }
    }

    /**
     * The tracks of the downloaded playlist [browseId] names that are still on
     * disk, in the order the playlist had.
     *
     * The download record already names those files, so opening this page must
     * not scan every unrelated download first. [Downloads.getCollectionSongs]
     * verifies only this collection and still collapses aliases that point to
     * the same saved file.
     *
     * Empty is the honest answer for a record whose files have all been deleted
     * from under it, and callers turn that into an empty-state message rather than
     * into a blank page.
     */
    private suspend fun downloadedPlaylist(browseId: String): List<Song> {
        val id = Downloads.recordIdOf(browseId) ?: return emptyList()
        return Downloads.getCollectionSongs(getApplication(), id)
    }

    /**
     * The downloaded copy of the release YouTube calls [browseId], if there
     * is one. A playlist is filed under whichever id it was downloaded from,
     * which may or may not carry the `VL` its page id does.
     */
    private suspend fun downloadedCopyOf(browseId: String): List<Song> {
        val bare = browseId.removePrefix("VL")
        val id = Downloads.collections.value.keys.firstOrNull { it.removePrefix("VL") == bare } ?: return emptyList()
        return Downloads.getCollectionSongs(getApplication(), id)
    }

    /**
     * The Cached songs folder: the YouTube and JioSaavn tracks the song cache
     * is holding, most recently played first. See [AudioCache.cachedSongs].
     */
    private suspend fun cachedSongsState(): UiState<List<Song>> {
        val songs = AudioCache.cachedSongs().map { it.song }
        return if (songs.isEmpty()) UiState.Error(text(R.string.cached_songs_empty)) else UiState.Success(songs)
    }

    /**
     * Applies the service-owned canonical context to its matching open page.
     *
     * The service only materialises a small queue window, while its registry
     * keeps the complete canonical list. Mirroring that registry here avoids a
     * page that appears to stop growing as soon as playback starts.
     */
    private fun applyBoundedContextSnapshot(snapshot: BoundedContextRequests.Snapshot) {
        val browseId = snapshot.request.source.id ?: return
        val stack = _detailStack.value
        val index = stack.indexOfLast { it.browseId == browseId }
        if (index < 0) return
        val page = stack[index]
        if (page.type != BrowseType.ALBUM && page.type != BrowseType.PLAYLIST) return
        // Service-owned canonical contexts supply their own verified continuation.
        // The retired YouTube continuation loader must never be resumed here.
        val existing = (page.songs as? UiState.Success)?.data ?: return
        val known = existing.mapTo(HashSet()) { it.contextEntryKey() }
        val added = snapshot.songs
            .filter { known.add(it.contextEntryKey()) }
            .withArtwork(page.thumbnailUrl)
        // Never move the page's token backwards: a page whose own fill-in is
        // ahead of the service would otherwise hand a later tap a token for
        // songs it already has, which the registry rejects as a duplicate page.
        val continuation = if (snapshot.songs.size >= existing.size) snapshot.continuationToken else page.continuation
        if (added.isEmpty() && page.continuation == continuation) return
        _detailStack.value = stack.toMutableList().also {
            it[index] = page.copy(
                songs = UiState.Success(existing + added),
                continuation = continuation,
            )
        }
    }

    /**
     * Returns the newest page snapshot for a bounded playback handoff. The
     * page's own fill-in keeps running until the service reports that it has
     * taken the continuation over (see [applyBoundedContextSnapshot]); the
     * tap may yet go down another path, and cancelling here left the page
     * permanently cut short whenever it did.
     */
    fun takePlaybackContext(browseId: String): DetailPage? {
        val stack = _detailStack.value
        val index = stack.indexOfLast { it.browseId == browseId }
        if (index < 0) return null
        val mirrored = BoundedContextRequests.snapshot.value
            ?.takeIf { it.request.source.id == browseId }
        if (mirrored != null) {
            applyBoundedContextSnapshot(mirrored)
            return _detailStack.value.getOrNull(index)
        }
        return stack[index]
    }

    /**
     * An album's track listing doesn't repeat the cover on every row — the
     * page carries it once — so rows arrive with no artwork and stay blank
     * through to the queue and the notification. Fall back to the page's.
     */
    private fun List<Song>.withArtwork(fallback: String?): List<Song> {
        if (fallback == null) return this
        return map { if (it.thumbnailUrl == null) it.copy(thumbnailUrl = fallback) else it }
    }

    /**
     * Home and Explore cards don't say what they point at, and an artist
     * fetched as an album only yields the five songs on its landing page.
     * YouTube's browse ids are prefixed by kind, so use that.
     *
     * Public because the long-press menus ask the same question of a card
     * before offering to queue what is behind it — an artist is not a running
     * order, so it gets no queue actions.
     */
    fun browseTypeOf(browseId: String, fallback: BrowseType = BrowseType.OTHER): BrowseType =
        Companion.browseTypeOf(browseId, fallback)

    /**
     * Every track behind an album or playlist, handed to [onResult] once it is
     * all in.
     *
     * What a long-press on a card is acting on. A card has nothing but a browse
     * id — its page was never opened, so there is no track list anywhere to
     * read — and "add this album to the queue" means the whole album, so this
     * follows continuations to the end rather than taking the first page.
     *
     * Runs in [viewModelScope], not the caller's: the sheet the tap came from
     * closes immediately, and a three-hundred-track playlist must not be
     * abandoned halfway because of it.
     */
    fun collectSongs(
        browseId: String,
        artworkFallback: String? = null,
        onResult: (Result<List<Song>>) -> Unit,
    ) {
        viewModelScope.launch {
            val result = when (val local = localPageState(browseId)) {
                is UiState.Success -> Result.success(local.data)
                is UiState.Error -> Result.failure(IllegalStateException(local.message))
                UiState.Loading -> Result.failure(IllegalStateException(text(R.string.no_tracks_here)))
                null -> Result.failure(IllegalStateException(text(R.string.legacy_library_youtube_disabled)))
            }
            onResult(result.map { it.withArtwork(artworkFallback) })
        }
    }

    /** Pops one page; returns false when there was nothing to pop. */
    fun closeDetail(): Boolean {
        val stack = _detailStack.value
        if (stack.isEmpty()) return false
        val wasCanonical = stack.last().browseId.startsWith("catalog:")
        _detailStack.value = stack.dropLast(1)
        if (wasCanonical) backCanonicalCatalogEntry()
        return true
    }

    private fun Throwable.friendly(): String = when {
        message?.contains("resolve host", true) == true ||
            message?.contains("Unable to resolve", true) == true -> text(R.string.no_internet_connection)
        message?.contains("401") == true || message?.contains("403") == true ->
            text(R.string.youtube_request_rejected)
        else -> message ?: text(R.string.something_went_wrong)
    }

    private fun text(id: Int): String = getApplication<Application>().getString(id)
}
