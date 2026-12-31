package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind

/**
 * Pure projection for the existing Home/Explore widgets.
 * Keeping these provider-neutral selections outside AriaApp prevents a
 * giant Compose function from exceeding the JVM's 64 KiB method limit.
 * No UI elements, composable invocation, identity conversion or network read.
 */
internal fun projectCanonicalHomeEditorial(
    canonicalHomeShelves: List<HomeShelf>,
    appleHomeReleases: UiState<List<ItunesEditorialRelease>>,
    catalogEditorialOrder: List<ProviderKey>,
    canonicalWorldwideLoading: Boolean,
    releasesHeading: String,
    discoveryHeading: String,
    todayIsoDate: String,
    musicBrainzRows: List<CanonicalCatalogSearchRow> = emptyList(),
    picksHeading: String = "Escolha a dedo",
    albumsHeading: String = "Álbuns",
    singlesHeading: String = "Singles e EPs",
    moreHeading: String = "Mais",
    discogsEditorial: UiState<List<HomeShelf>> = UiState.Loading,
    amsEditorial: UiState<List<HomeShelf>> = UiState.Loading,
): CatalogEditorialSelection {
    val mb = BuiltInProviderKeys.MUSICBRAINZ
    val apple = BuiltInProviderKeys.ITUNES
    val discogs = BuiltInProviderKeys.DISCOGS
    val musicBrainzShelves = musicBrainzHomeEditorialShelves(
        canonicalHomeShelves, releasesHeading,
    )
    val admittedMusicBrainzShelves = musicBrainzHomeAdmittedShelves(
        canonicalHomeShelves, releasesHeading,
    )
    // Reuse the existing full native Home composer, retaining real MB IDs.
    // Earlier the projection discarded discovery/album/more shelves even when
    // typed release evidence was already present in the catalog snapshot.
    val verifiedPublicRows = musicBrainzRows.asSequence()
        // The full Home composer only accepts ReleaseGroup identities.
        // Counting individual editions here could select that compositor
        // while it has no groups, silently erasing a valid edition shelf.
        .filter { it.kind == CanonicalSearchKind.RELEASE_GROUP }
        .filter { canonicalEditorialReleaseType(it) != null }
        .filter { row ->
            // Direct/cache-sourced rows have not necessarily gone through the
            // MusicBrainz genre parser. Validate real calendar precision
            // before allowing any album into the public Home compositor.
            canonicalCatalogReleaseDateNotFuture(row.releaseDate, todayIsoDate)
        }
        .distinctBy { it.kind to it.musicBrainzId }
        .toList()
    val nativeMusicBrainzShelves = if (musicBrainzShelves.isNotEmpty() &&
        verifiedPublicRows.size >= 5
    ) canonicalHomeWithWorldwideEditorial(
        localShelves = emptyList(),
        worldwideReleases = verifiedPublicRows,
        releasesHeading = releasesHeading,
        picksHeading = picksHeading,
        trendingHeading = "Em alta",
        worldwideTrending = null,
        todayIsoDate = todayIsoDate,
        albumsHeading = albumsHeading,
        singlesHeading = singlesHeading,
        moreHeading = moreHeading,
    ) else admittedMusicBrainzShelves
    val nativeAppleState: UiState<List<HomeShelf>> = when (val source = appleHomeReleases) {
        is UiState.Success -> UiState.Success(
            appleFirstHomeShelves(
                appleAlbums = source.data,
                existingLocalShelves = emptyList(),
                releasesHeading = releasesHeading,
                discoveryHeading = discoveryHeading,
                todayIsoDate = todayIsoDate,
            ),
        )
        UiState.Loading -> UiState.Loading
        is UiState.Error -> source
    }
    val appleState = compositeEditorialReadState(
        nativeAppleState,
        // An empty completed MB primary makes Apple an actively scheduled
        // fallback, not an unstarted/empty source. Preserve Loading until
        // the Apple request settles; never promote Apple before MB finishes.
        // A lower-priority Apple read may be scheduled after any sequence
        // of MB and Discogs misses, not only when MB was the first provider.
        // Keep the Apple loading state visible once it is eligible, while
        // preserving earlier providers' pending/verified priority.
        requestCanStart = shouldStartAppleHomeEditorial(
            catalogEditorialOrder, canonicalWorldwideLoading,
            canonicalHomeShelves, releasesHeading, discogsEditorial, amsEditorial,
        ),
        evidenceAuthorized = apple in catalogEditorialOrder,
    )
    val primary = selectCatalogEditorial(
        catalogEditorialOrder, mapOf(
            mb to if (canonicalWorldwideLoading && admittedMusicBrainzShelves.isEmpty())
                UiState.Loading else UiState.Success(
                    nativeMusicBrainzShelves,
                ),
            apple to appleState,
            discogs to nonEmptyEditorialShelfState(discogsEditorial),
            BuiltInProviderKeys.APPLE_MUSIC_WEB to nonEmptyEditorialShelfState(amsEditorial),
        ),
        surface = CatalogEditorialSurface.HOME,
    )
    return withIndependentHomeContributions(primary,catalogEditorialOrder,listOf(
        HomeEditorialSource(BuiltInProviderKeys.APPLE_MUSIC_WEB,amsEditorial,::verifyAppleHomeContribution),
    ))
}

/** Native action validation belongs to the adapter boundary, not the
 * catalog's role selection. This is the first wired contributor; the same
 * catalog roles can later receive independently verified Index/YTM/Spotify data. */
private fun verifyAppleHomeContribution(role:CatalogShelfRole,item:com.music.aria.data.model.ShelfItem):Boolean {
    val id=item.browseId ?: return false
    if(!id.startsWith("apple_music_web:") ||
        com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(item.appleStoreUrl,id)==null) return false
    val kind=id.split(':').getOrNull(2) ?: return false
    return when(role) {
        CatalogShelfRole.HOME_STATIONS -> kind=="station"
        CatalogShelfRole.HOME_DJ_MIXES,CatalogShelfRole.HOME_ESSENTIAL_ALBUMS -> kind=="album"
        CatalogShelfRole.HOME_UPDATED_PLAYLISTS -> kind=="playlist"
        else -> kind in setOf("album","song","artist","playlist","station")
    }
}

/**
 * When a cold/permission-limited installation has little verified editorial
 * content, keep Home usable with actual navigation destinations from Explore.
 * These tiles claim no album, cover, playback, chart or provider popularity.
 */
internal fun canonicalHomeGenreDiscoveryShelf(): HomeShelf = HomeShelf(
    title = "Explore gêneros",
    items = canonicalExploreGenres.take(8).map { genre ->
        com.music.aria.data.model.ShelfItem(
            title = genre.title,
            subtitle = "Categoria",
            thumbnailUrl = null,
            videoId = null,
            browseId = canonicalGenreBrowseId(genre),
        )
    },
)

/**
 * A public ListenBrainz playlist search is user-generated discovery, not
 * verified editorial curation. Keep those playlists discoverable in Search and
 * the relevant genre page, but never auto-promote them into the global Home.
 * A title such as "Essentials" alone proves neither playlist quality nor
 * popularity. Verified charts and personal recommendations remain eligible.
 *
 * The input is retained until upstream async callers migrate; deliberately
 * ignored so a cached broad-search result cannot bypass this quality gate.
 */
internal fun projectCanonicalHomeDisplay(
    canonicalHomeShelves: List<HomeShelf>,
    selection: CatalogEditorialSelection,
    @Suppress("UNUSED_PARAMETER") publicPlaylistShelf: HomeShelf?,
    countryChartShelf: HomeShelf? = null,
    communityShelf: HomeShelf? = null,
    personalRecommendationShelf: HomeShelf? = null,
    chartArtistsShelf: HomeShelf? = null,
    musicBrainzPaging: CanonicalHomePageSnapshot = CanonicalHomePageSnapshot(),
    appleHomePool: List<ItunesEditorialRelease> = emptyList(),
    appleRevealedCount: Int = 0,
    discogsPaging: DiscogsHomePageSnapshot = DiscogsHomePageSnapshot(),
    amsPaging: AmsEditorialPaging? = null,
    todayIsoDate: String = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString(),
): List<HomeShelf> {
    val selectedShelves = (selection.state as? UiState.Success)?.data
        .takeIf { selection.admittedProvider != null }.orEmpty()
    val primaryShelves = if (selection.admittedProvider == BuiltInProviderKeys.APPLE_MUSIC_WEB)
        amsHomeWithTrendingContinuation(selectedShelves,amsPaging) else selectedShelves
    val sourceShelves = primaryShelves + selection.homeComplements.map { it.shelf }
    val sourceArtists = if (selection.admittedProvider == BuiltInProviderKeys.ITUNES)
        appleEditorialMemberArtists(primaryShelves, appleHomeEditorialCandidates(appleHomePool, todayIsoDate),
            CatalogEditorialSurface.HOME) else null
    val editorial = listOfNotNull(countryChartShelf?.takeIf { it.items.isNotEmpty() }) +
        sourceShelves + listOfNotNull(sourceArtists) +
        listOfNotNull(communityShelf?.takeIf { it.items.isNotEmpty() &&
            (!selection.hasHomeContributor(BuiltInProviderKeys.APPLE_MUSIC_WEB) ||
                sourceShelves.none { source -> source.title == it.title }) }) +
        listOfNotNull(personalRecommendationShelf?.takeIf { it.items.isNotEmpty() }) +
        listOfNotNull(chartArtistsShelf?.takeIf { it.items.isNotEmpty() })
    val other = personalHomeShelves(canonicalHomeShelves)
    // Do not mistake an empty chart capability for empty music. Show a small
    // navigation rail rather than an invented ranking/album/stream.
    val genreDiscovery = if (sourceShelves.isEmpty() || editorial.size + other.size < 3)
        listOf(canonicalHomeGenreDiscoveryShelf()) else emptyList()
    val original = editorial + genreDiscovery + other
    // An append-only rail at the very end preserves the native LazyColumn
    // index-based keys of ALL existing editorial, community and local shelves.
    val continuation = canonicalHomeContinuationShelf(
        selection.admittedProvider, original, musicBrainzPaging,
    )
    val appleContinuation = appleHomeContinuationShelf(
        selectedProviderIsApple = selection.admittedProvider == BuiltInProviderKeys.ITUNES,
        initialShelves = original,
        sourcePool = appleHomePool,
        revealedCount = appleRevealedCount,
        todayIsoDate = todayIsoDate,
    )
    val discogsContinuation = discogsHomeContinuationShelf(
        selection.admittedProvider, original, discogsPaging,
    )
    val amsContinuation = if (selection.admittedProvider == BuiltInProviderKeys.APPLE_MUSIC_WEB)
        amsEditorialContinuationShelf(original,amsPaging,false) else null
    return original + listOfNotNull(continuation, appleContinuation, discogsContinuation, amsContinuation)
}

internal fun projectCanonicalHomeState(
    displayed: List<HomeShelf>,
    selected: CatalogEditorialSelection,
): UiState<List<HomeShelf>> = when {
    displayed.isNotEmpty() -> UiState.Success(displayed)
    selected.state is UiState.Loading -> UiState.Loading
    else -> UiState.Error("Nenhum lançamento disponível nas fontes editoriais habilitadas.")
}

/** Genre tabs use original provider IDs, with public playlists outside fallback. */
internal fun projectCanonicalGenreState(
    tag: String?,
    genrePlaylists: List<ListenBrainzPublicPlaylist>,
    playlistHeading: String,
    appleByTag: Map<String, UiState<List<ItunesEditorialRelease>>>,
    musicBrainzRows: UiState<List<CanonicalCatalogSearchRow>>,
    ordered: List<ProviderKey>,
    releasesHeading: String,
    /** The exact requested tag, never inferred from an old MBID row. */
    musicBrainzResultTag: String? = tag,
    genreArtists: CanonicalGenreArtistSnapshot? = null,
    genrePopular: CanonicalGenrePopularSnapshot? = null,
    genrePopularityAuthorized: Boolean = false,
    todayIsoDate: String = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString(),
    discogsByTag: Map<String, UiState<List<HomeShelf>>> = emptyMap(),
    musicBrainzPaging: CanonicalGenrePageSnapshot = CanonicalGenrePageSnapshot(),
    discogsPaging: DiscogsGenrePageSnapshot = DiscogsGenrePageSnapshot(),
    appleVisibleCount: Int = 24,
    amsByTag: Map<String, UiState<List<HomeShelf>>> = emptyMap(),
    amsPagingByTag: Map<String?,AmsEditorialPaging> = emptyMap(),
    nativePopularity: NativeGenrePopularitySnapshot? = null,
    nativeRecordingEvidence: List<NativeGenreRecordingEvidence> = emptyList(),
    amsPopularity: NativeGenrePopularitySnapshot? = null,
    amsRecordingEvidence: List<NativeGenreRecordingEvidence> = emptyList(),
    discogsPopularity: DiscogsGenrePopularitySnapshot? = null,
    discogsRecordingEvidence: List<DiscogsGenreRecordingProof> = emptyList(),
    communityLabel: String? = null,
    itunesCommunity: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>? = null,
    amsCommunity: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>? = null,
    discogsCommunity: LastFmGenreDiscoverySnapshot<DiscogsGenreRecordingProof>? = null,
    mbCommunityRows: List<CanonicalCatalogSearchRow> = emptyList(),
    communityAuthorized: Set<ProviderKey> = emptySet(),
    mbIndexResolution: com.music.aria.data.catalog.metadata.MusicBrainzShardResolution? = null,
): UiState<List<HomeShelf>> = projectCanonicalGenreDisplay(
    tag = tag,
    genrePlaylists = genrePlaylists,
    playlistHeading = playlistHeading,
    appleByTag = appleByTag,
    musicBrainzRows = musicBrainzRows,
    ordered = ordered,
    releasesHeading = releasesHeading,
    musicBrainzResultTag = musicBrainzResultTag,
    genreArtists = genreArtists,
    genrePopular = genrePopular,
    genrePopularityAuthorized = genrePopularityAuthorized,
    todayIsoDate = todayIsoDate,
    discogsByTag = discogsByTag,
    musicBrainzPaging = musicBrainzPaging,
    discogsPaging = discogsPaging,
    appleVisibleCount = appleVisibleCount,
    amsByTag = amsByTag,
    amsPagingByTag = amsPagingByTag,
    nativePopularity = nativePopularity,
    nativeRecordingEvidence = nativeRecordingEvidence,
    amsPopularity = amsPopularity,
    amsRecordingEvidence = amsRecordingEvidence,
    discogsPopularity = discogsPopularity,
    discogsRecordingEvidence = discogsRecordingEvidence,
    communityLabel = communityLabel,
    itunesCommunity = itunesCommunity,
    amsCommunity = amsCommunity,
    discogsCommunity = discogsCommunity,
    mbCommunityRows = mbCommunityRows,
    communityAuthorized = communityAuthorized,
    mbIndexResolution = mbIndexResolution,
).state

/**
 * Order the final genre landing by semantic function, not provider room order
 * or translated headings. Within a band preserve producer order and card rank.
 * Navigation is appended by HomeScreen after all real editorial modules.
 */
internal fun orderGenreEditorialShelves(shelves: List<HomeShelf>): List<HomeShelf> =
    shelves.sortedBy { shelf ->
        when (shelf.catalogRole) {
            CatalogShelfRole.GENRE_RELEASES, CatalogShelfRole.GENRE_PLAYLIST_RELEASES,
            CatalogShelfRole.GENRE_ARTIST_RELEASES -> 0
            CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS, CatalogShelfRole.GENRE_ARTIST_ESSENTIALS -> 1
            CatalogShelfRole.GENRE_PLAYLISTS, CatalogShelfRole.GENRE_ARTIST_PLAYLISTS,
            CatalogShelfRole.GENRE_PUBLIC_PLAYLISTS -> 2
            CatalogShelfRole.GENRE_POPULAR_SONGS, CatalogShelfRole.GENRE_STYLE_SONGS,
            CatalogShelfRole.GENRE_PLAYLIST_SONGS, CatalogShelfRole.GENRE_STYLE_ALBUM_SONGS -> 3
            CatalogShelfRole.GENRE_FEATURED_ARTISTS, CatalogShelfRole.GENRE_MEMBER_ARTISTS,
            CatalogShelfRole.GENRE_STYLE_ARTISTS, CatalogShelfRole.GENRE_PLAYLIST_ARTISTS,
            CatalogShelfRole.GENRE_STYLE_ALBUM_ARTISTS, CatalogShelfRole.GENRE_EMERGING_ARTISTS -> 4
            CatalogShelfRole.GENRE_ALBUMS, CatalogShelfRole.GENRE_SINGLES_EPS,
            CatalogShelfRole.GENRE_OTHER_RELEASES, CatalogShelfRole.GENRE_STYLE_ALBUMS,
            CatalogShelfRole.GENRE_PLAYLIST_ALBUMS, CatalogShelfRole.GENRE_LIVE_ALBUMS,
            CatalogShelfRole.GENRE_DECADE_HITS, CatalogShelfRole.GENRE_YEAR_HITS,
            CatalogShelfRole.GENRE_COMING_SOON -> 5
            CatalogShelfRole.GENRE_DISCOVERY, CatalogShelfRole.GENRE_COMMUNITY_SONGS -> 6
            CatalogShelfRole.GENRE_MORE, CatalogShelfRole.GENRE_CONTINUATION -> 8
            CatalogShelfRole.GENRE_RELATIONS -> 9
            else -> 7
        }
    }

/** Keep the admitted editorial owner separate from the mixed display shelves. */
internal data class CatalogGenreDisplay(
    val state: UiState<List<HomeShelf>>,
    val editorialProvider: ProviderKey?,
)

internal fun projectCanonicalGenreDisplay(
    tag: String?,
    genrePlaylists: List<ListenBrainzPublicPlaylist>,
    playlistHeading: String,
    appleByTag: Map<String, UiState<List<ItunesEditorialRelease>>>,
    musicBrainzRows: UiState<List<CanonicalCatalogSearchRow>>,
    ordered: List<ProviderKey>,
    releasesHeading: String,
    /** The exact requested tag, never inferred from an old MBID row. */
    musicBrainzResultTag: String? = tag,
    genreArtists: CanonicalGenreArtistSnapshot? = null,
    genrePopular: CanonicalGenrePopularSnapshot? = null,
    genrePopularityAuthorized: Boolean = false,
    todayIsoDate: String = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString(),
    discogsByTag: Map<String, UiState<List<HomeShelf>>> = emptyMap(),
    musicBrainzPaging: CanonicalGenrePageSnapshot = CanonicalGenrePageSnapshot(),
    discogsPaging: DiscogsGenrePageSnapshot = DiscogsGenrePageSnapshot(),
    appleVisibleCount: Int = 24,
    amsByTag: Map<String, UiState<List<HomeShelf>>> = emptyMap(),
    amsPagingByTag: Map<String?,AmsEditorialPaging> = emptyMap(),
    nativePopularity: NativeGenrePopularitySnapshot? = null,
    nativeRecordingEvidence: List<NativeGenreRecordingEvidence> = emptyList(),
    amsPopularity: NativeGenrePopularitySnapshot? = null,
    amsRecordingEvidence: List<NativeGenreRecordingEvidence> = emptyList(),
    discogsPopularity: DiscogsGenrePopularitySnapshot? = null,
    discogsRecordingEvidence: List<DiscogsGenreRecordingProof> = emptyList(),
    communityLabel: String? = null,
    itunesCommunity: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>? = null,
    amsCommunity: LastFmGenreDiscoverySnapshot<NativeGenreRecordingEvidence>? = null,
    discogsCommunity: LastFmGenreDiscoverySnapshot<DiscogsGenreRecordingProof>? = null,
    mbCommunityRows: List<CanonicalCatalogSearchRow> = emptyList(),
    communityAuthorized: Set<ProviderKey> = emptySet(),
    mbIndexResolution: com.music.aria.data.catalog.metadata.MusicBrainzShardResolution? = null,
): CatalogGenreDisplay {
    val playlistShelf = canonicalPublicPlaylistShelf(playlistHeading, genrePlaylists)
        ?.copy(catalogRole = CatalogShelfRole.GENRE_PUBLIC_PLAYLISTS)
    if (tag == null) return CatalogGenreDisplay(UiState.Success(emptyList()), null)
    // Do not leave the page forever Loading when Apple's genre contract
    // does not recognize the tag. Only permitted providers can fill releases.
    val appleSupported = AppleExploreGenrePolicy.supports(tag)
    val appleState: UiState<List<HomeShelf>> = if (!appleSupported) {
        UiState.Success(emptyList())
    } else when (
        val source = appleByTag[tag] ?: UiState.Loading
    ) {
        is UiState.Success -> UiState.Success(
            appleFirstGenreShelves(
                tag, source.data, publicPlaylists = null,
                releaseHeading = releasesHeading,
                todayIsoDate = todayIsoDate,
            ),
        )
        UiState.Loading -> UiState.Loading
        is UiState.Error -> source
    }
    val mbState: UiState<List<HomeShelf>> = when (
        val source = if (musicBrainzResultTag == tag) musicBrainzRows else UiState.Loading
    ) {
        is UiState.Success -> UiState.Success(
            projectedMusicBrainzGenreShelves(tag, source.data, releasesHeading, todayIsoDate),
        )
        UiState.Loading -> UiState.Loading
        is UiState.Error -> source
    }
    val eligibleProviders = ordered.filter {
        com.music.aria.data.catalog.metadata.nativeGenreRouteProvider(tag)?.let { owner -> owner == it } ?: true
    }.filterNot {
        (it == BuiltInProviderKeys.ITUNES && !appleSupported) ||
            (it == BuiltInProviderKeys.APPLE_MUSIC_WEB && !appleMusicWebGenreSupported(tag))
    }
    val chosen = selectCatalogEditorial(eligibleProviders, mapOf(
        BuiltInProviderKeys.MUSICBRAINZ to mbState,
        BuiltInProviderKeys.ITUNES to appleState,
        BuiltInProviderKeys.DISCOGS to nonEmptyEditorialShelfState(discogsByTag[tag]),
        BuiltInProviderKeys.APPLE_MUSIC_WEB to nonEmptyEditorialShelfState(amsByTag[tag]),
    ), surface = CatalogEditorialSurface.GENRE, scope = tag)
    val initialReleases = (chosen.state as? UiState.Success)?.data.orEmpty()
    val releases = if (chosen.admittedProvider == BuiltInProviderKeys.APPLE_MUSIC_WEB)
        amsGenreWithPlaylistContinuation(initialReleases,amsPagingByTag[tag]) else initialReleases
    val continuation = canonicalGenreContinuationShelf(
        tag = tag,
        selectedProviderIsMusicBrainz = chosen.admittedProvider == BuiltInProviderKeys.MUSICBRAINZ,
        original = releases,
        paging = musicBrainzPaging,
    )
    val discogsContinuation = discogsGenreContinuationShelf(
        tag = tag,
        selectedProviderIsDiscogs = chosen.admittedProvider == BuiltInProviderKeys.DISCOGS,
        original = releases,
        paging = discogsPaging,
    )
    val appleContinuation = appleGenreContinuationShelf(
        tag = tag,
        selectedProviderIsApple = chosen.admittedProvider == BuiltInProviderKeys.ITUNES,
        original = releases,
        sourceRows = (appleByTag[tag] as? UiState.Success)?.data.orEmpty(),
        revealedCount = appleVisibleCount,
        todayIsoDate = todayIsoDate,
    )
    // Direct style membership and explicit native member artists already
    // fulfill the artist-discovery function. Curated playlist credits and
    // artist essentials do not establish that same direct genre membership.
    // Never merge artist IDs across providers by displayed name.
    val hasDirectMemberArtists = releases.any { shelf ->
        shelf.items.isNotEmpty() && (
            shelf.catalogRole == CatalogShelfRole.GENRE_MEMBER_ARTISTS ||
                (chosen.admittedProvider == BuiltInProviderKeys.APPLE_MUSIC_WEB &&
                    shelf.catalogRole == CatalogShelfRole.GENRE_STYLE_ARTISTS)
            )
    }
    val nativeArtists = if (!hasDirectMemberArtists && chosen.admittedProvider == BuiltInProviderKeys.ITUNES)
        appleEditorialMemberArtists(releases, appleSourceGenreCandidates(
            tag, (appleByTag[tag] as? UiState.Success)?.data.orEmpty(), todayIsoDate,
        ), CatalogEditorialSurface.GENRE) else null
    val knownArtists = if (hasDirectMemberArtists) null else nativeArtists ?: genreArtists?.takeIf {
        it.tag == tag && BuiltInProviderKeys.MUSICBRAINZ in eligibleProviders
    }?.let(::canonicalGenreArtistsShelf)
    val nativePopular = if (chosen.admittedProvider == BuiltInProviderKeys.ITUNES &&
        chosen.state is UiState.Success && releases.isNotEmpty())
        nativeItunesGenrePopularityShelf(currentNativeItunesGenreRanking(
            tag, nativePopularity, nativeRecordingEvidence, genrePopularityAuthorized,
        )) else null
    val amsPopular = if (chosen.admittedProvider == BuiltInProviderKeys.APPLE_MUSIC_WEB &&
        chosen.state is UiState.Success && genrePopularityAuthorized && amsPopularity?.tag == tag)
        amsGenrePopularityShelf(releases, rankNativeGenreRecordings(
            amsPopularity.requested, amsRecordingEvidence, BuiltInProviderKeys.APPLE_MUSIC_WEB,
            amsPopularity.observations,
        )) else null
    val discogsPopular = if (chosen.admittedProvider == BuiltInProviderKeys.DISCOGS &&
        chosen.state is UiState.Success && releases.isNotEmpty())
        discogsGenrePopularityShelf(currentDiscogsGenreRanking(
            tag, discogsPopularity, discogsRecordingEvidence, genrePopularityAuthorized,
        )) else null
    val popular = nativePopular ?: amsPopular ?: discogsPopular ?: genrePopular?.takeIf {
        genrePopularityAuthorized && it.tag == tag &&
            BuiltInProviderKeys.MUSICBRAINZ in ordered &&
            (com.music.aria.data.catalog.metadata.nativeGenreRouteProvider(tag) == null ||
                chosen.admittedProvider == BuiltInProviderKeys.MUSICBRAINZ)
    }?.let(::canonicalGenrePopularShelf)
    // Append the continuation AFTER every pre-existing shelf. HomeScreen's
    // native LazyColumn keys include each shelf's index; inserting a new rail
    // earlier would remount the existing artists/playlists and jump the scroll.
    val all = releases + listOfNotNull(popular) +
        listOfNotNull(knownArtists) +
        listOfNotNull(playlistShelf?.takeIf { it.items.isNotEmpty() &&
            releases.none { shelf -> shelf.matchesCatalogRole(CatalogShelfRole.GENRE_PLAYLISTS, "Playlists") ||
                shelf.catalogRole == CatalogShelfRole.GENRE_PUBLIC_PLAYLISTS } }) +
        listOfNotNull(continuation, discogsContinuation, appleContinuation)
    val amsContinuation = if (chosen.admittedProvider == BuiltInProviderKeys.APPLE_MUSIC_WEB)
        amsEditorialContinuationShelf(all,amsPagingByTag[tag],true) else null
    val base = all + listOfNotNull(amsContinuation)
    // The signed index keeps snapshot vote tiers; Last.fm remains an
    // independent alternative, never a second ranker over index candidates.
    val indexForPrimary = chosen.admittedProvider == BuiltInProviderKeys.MUSICBRAINZ &&
        musicBrainzResultTag == tag
    val indexForAms = chosen.admittedProvider == BuiltInProviderKeys.APPLE_MUSIC_WEB &&
        shouldSupplementAmsWithSignedIndex(tag, ordered, amsByTag[tag])
    val signedIndex = if ((indexForPrimary || indexForAms) &&
        chosen.state is UiState.Success && mbIndexResolution != null)
        musicBrainzShardCommunityShelf(mbIndexResolution, base,
            visibleGenreRecordingMbids(base, nativeRecordingEvidence + amsRecordingEvidence, discogsRecordingEvidence),
            tag.orEmpty())
    else null
    val community = signedIndex ?: if (chosen.state is UiState.Success && chosen.admittedProvider in communityAuthorized)
        projectGenreCommunityShelf(
            tag, communityLabel, chosen.admittedProvider, releases, base,
            itunesCommunity, nativeRecordingEvidence, amsCommunity, amsRecordingEvidence,
            discogsCommunity, discogsRecordingEvidence,
            mbCommunityRows.takeIf { musicBrainzResultTag == tag }.orEmpty(),
        ) else null
    // For native song rails, community evidence usually names songs already
    // visible. Apply it as a bounded ordering signal, not a duplicate rail.
    val enrichedBase = if (community == null && communityLabel != null &&
        chosen.admittedProvider == BuiltInProviderKeys.APPLE_MUSIC_WEB &&
        chosen.admittedProvider in communityAuthorized && chosen.state is UiState.Success) {
        val selected = selectAppleGenreDiscovery(tag, communityLabel,
            BuiltInProviderKeys.APPLE_MUSIC_WEB, amsCommunity, amsRecordingEvidence, true)
        orderGenreStyleSongsWithCommunity(
            base, amsGenreDiscoveryCards(releases, selected),
            popular?.items.orEmpty().mapNotNull { it.browseId }.toSet(),
            visibleGenreRecordingMbids(
                base.filterNot { it.catalogRole == CatalogShelfRole.GENRE_STYLE_SONGS },
                amsRecordingEvidence, emptyList(),
            ),
        )
    } else base
    val displayed = orderGenreEditorialShelves(enrichedBase + listOfNotNull(community))
    val diagnostic = CatalogDecisionTrace.begin(chosen.admittedProvider, CatalogEditorialSurface.GENRE, "genre_supplements", tag)
    diagnostic?.event("supplement", if (hasDirectMemberArtists) "native_artists_already_present"
        else if (knownArtists != null) "artist_rail_admitted" else "artist_rail_unavailable",
        output = knownArtists?.items?.size ?: 0)
    diagnostic?.event("supplement", if (!genrePopularityAuthorized) "popularity_not_authorized"
        else if (popular == null) "popularity_no_verified_cards" else "popularity_rail_admitted",
        output = popular?.items?.size ?: 0)
    diagnostic?.event("supplement", if (signedIndex != null) "signed_index_admitted"
        else if (community != null) "community_rail_admitted"
        else if (enrichedBase != base) "community_reordered_existing" else "community_no_new_rail",
        output = community?.items?.size ?: 0)
    diagnostic?.snapshot("genre_display", "projected", displayed)
    val state = when {
        displayed.isNotEmpty() -> UiState.Success(displayed)
        chosen.state is UiState.Loading -> UiState.Loading
        chosen.state is UiState.Error -> chosen.state
        else -> UiState.Error("Nenhum lançamento disponível nas fontes editoriais habilitadas.")
    }
    // Optional artist, community and playlist rails are not ownership
    // evidence. Use exactly the selection that composed the visible landing.
    return CatalogGenreDisplay(state, chosen.admittedProvider)
}

internal fun homePersonalAccessAllowed(enabled: Boolean, token: String, fresh: Boolean): Boolean =
    enabled && token.isNotBlank() && fresh

internal fun homePersonalTapAllowed(
    enabled: Boolean,
    token: String,
    fresh: Boolean,
    visible: List<HomeShelf>,
    heading: String?,
    item: com.music.aria.data.model.ShelfItem,
): Boolean = homePersonalAccessAllowed(enabled, token, fresh) &&
    visible.any { it.title == heading && item in it.items }
