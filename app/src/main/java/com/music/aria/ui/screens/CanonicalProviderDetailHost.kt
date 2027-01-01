package com.music.aria.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.Song
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.DiscogsAppleArtworkResolver
import com.music.aria.data.catalog.metadata.DiscogsVerifiedAppleArtwork
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebArtistShelf
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState
import com.music.aria.data.settings.SongSort
import com.music.aria.ui.DiscogsNativePage
import com.music.aria.ui.DiscogsNativeRoute
import com.music.aria.ui.discogsNativeDetailRouteKey
import com.music.aria.ui.discogsNativeArtistCanContinue
import com.music.aria.ui.discogsNativePageDisplayAllowed
import com.music.aria.ui.MainViewModel
import com.music.aria.ui.AppleCatalogBrowseRoute
import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.ui.components.MessageState

/**
 * The ONE first-party provider adapter host for the canonical DetailScreen.
 *
 * This function only selects source-owned DetailPage metadata and remembers
 * the outgoing animation snapshot. It does not implement another artist or
 * album screen, navigation stack, painter, or alternate layout. MusicBrainz
 * already feeds DetailScreen directly; Apple/Discogs use the same compositor.
 *
 * Kept outside AriaApp to avoid Kotlin's 64 KiB method code limit for the
 * huge Compose activity, especially in independently compiled TV/Wear variants.
 */
@Composable
internal fun CanonicalProviderDetailHost(
    routeKey: String,
    appleSharedVisual: AppleSharedDetail?,
    appleArtistDetail: UiState<AppleEditorialArtistDetailPage>?,
    appleAlbumDetail: UiState<AppleEditorialAlbumDetailPage>?,
    appleReadAllowed: Boolean,
    discogsNativeVisual: DiscogsNativePage?,
    discogsDetail: UiState<DiscogsNativePage>?,
    discogsReadAllowed: Boolean,
    discogsRoute: DiscogsNativeRoute?,
    listState: LazyListState,
    contentPadding: PaddingValues,
    activeShelf: HomeShelf?,
    onActiveShelfChange: (HomeShelf?) -> Unit,
    searching: Boolean,
    onSearchingChange: (Boolean) -> Unit,
    songSort: SongSort,
    viewModel: MainViewModel,
    onSectionItemLongPress: ((ShelfItem) -> Unit)? = null,
    onMetadataTrackHold: ((NativeMetadataTrack) -> Unit)? = null,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    onPlayMetadataSongs: ((List<Song>, Int) -> Unit)? = null,
    onShuffleMetadataSongs: ((List<Song>) -> Unit)? = null,
    onCatalogLibraryCollection: ((String, List<NativeMetadataTrack>, Int?, Boolean, () -> Unit) -> Unit)? = null,
    detailMotionVisible: Boolean = true,
) {
    val isDiscogs = routeKey.startsWith("discogs:")
    val isAms = routeKey.startsWith("apple_music_web:")
    val artistState = appleArtistDetail as? UiState.Success
    val policySnapshot = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val gate = ProviderRuntime.gateOrNull()
    // AMS has its own route lease (including chart-only roots).
    val detailTicket = if (!isAms && policySnapshot != null) gate?.open(
        ProviderCapability.EDITORIAL_DISCOGRAPHY,
        if (isDiscogs) BuiltInProviderKeys.DISCOGS else BuiltInProviderKeys.ITUNES,
    ) else null
    val detailAuthorized = detailTicket != null && gate?.accept(detailTicket) == true
    val searchAuthorized = !isAms && policySnapshot != null && gate?.open(
        ProviderCapability.CATALOG_SEARCH,
        if (isDiscogs) BuiltInProviderKeys.DISCOGS else BuiltInProviderKeys.ITUNES,
    ) != null
    val liveApplePage = if (!isDiscogs && (!isAms || appleReadAllowed)) appleSharedVisual?.takeIf {
        it.page.browseId == routeKey &&
            (isAms || appleNativeDetailDisplayAllowed(it, detailAuthorized, searchAuthorized))
    } else null
    val previousApplePage = remember(routeKey, gate, detailTicket, appleReadAllowed) {
        mutableStateOf<AppleSharedDetail?>(null)
    }
    if (!isAms && liveApplePage != null && appleReadAllowed && detailTicket != null)
        previousApplePage.value = liveApplePage
    val applePage = liveApplePage ?: previousApplePage.value.takeIf {
        !isDiscogs && !isAms && appleReadAllowed && detailTicket != null &&
            gate?.accept(detailTicket) == true
    }

    val liveDiscogsPage = if (isDiscogs) discogsNativeVisual?.takeIf {
        it.page.browseId == routeKey &&
            discogsNativePageDisplayAllowed(it, detailAuthorized, searchAuthorized)
    } else null
    val previousDiscogsPage = remember(routeKey, gate, detailTicket, discogsReadAllowed) {
        mutableStateOf<DiscogsNativePage?>(null)
    }
    if (liveDiscogsPage != null && discogsReadAllowed && detailTicket != null)
        previousDiscogsPage.value = liveDiscogsPage
    val discogsPage = liveDiscogsPage ?: previousDiscogsPage.value.takeIf {
        isDiscogs && discogsReadAllowed && discogsRoute != null &&
            detailTicket != null && gate?.accept(detailTicket) == true
    }

    // The live exact Discogs edition supplies metadata, not artwork authority.
    // Key state by the release and artwork lease so toggling Capas removes the
    // old image immediately and starts a new lookup when re-enabled.
    val artTicket = if (policySnapshot != null && discogsReadAllowed)
        gate?.open(ProviderCapability.RELEASE_ARTWORK, BuiltInProviderKeys.ITUNES)
    else null
    val artworkRecord = liveDiscogsPage?.artworkEvidence?.takeIf {
        discogsReadAllowed && routeKey == "discogs:release:${it.link.id}"
    }
    val artworkResolver = remember { DiscogsAppleArtworkResolver() }
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val artworkDimensions = remember(appContext) {
        com.music.aria.data.catalog.metadata.AppleHighResolutionArtwork(
            persistence = com.music.aria.data.catalog.metadata
                .AndroidAppleArtworkProbePersistence(appContext),
        )
    }
    var coverProof by remember(routeKey, artworkRecord, gate, artTicket, detailTicket) {
        mutableStateOf<DiscogsVerifiedAppleArtwork?>(null)
    }
    LaunchedEffect(routeKey, artworkRecord, gate, artTicket, detailTicket) {
        if (artworkRecord == null || artTicket == null || detailTicket == null)
            return@LaunchedEffect
        fun current() = ProviderRuntime.gateOrNull() === gate &&
            gate != null && gate.accept(artTicket) && gate.accept(detailTicket)
        coverProof = try {
            withContext(Dispatchers.IO) {
                val proof = withTimeoutOrNull(12_000L) {
                    artworkResolver.resolve(artworkRecord)
                }?.takeIf { current() && it.discogsReleaseId == artworkRecord.link.id }
                    ?: return@withContext null
                val upgraded = withTimeoutOrNull(12_000L) {
                    artworkDimensions.upgrade(proof.artworkUrl, 1024)
                }
                if (!current()) return@withContext null
                proof.copy(artworkUrl = upgraded ?: proof.artworkUrl)
            }?.takeIf { current() }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { null }
    }
    val verifiedCover = coverProof?.takeIf {
        artTicket != null && detailTicket != null &&
            ProviderRuntime.gateOrNull() === gate &&
            gate != null && gate.accept(artTicket) && gate.accept(detailTicket) &&
            artworkRecord?.link?.id == it.discogsReleaseId
    }
    val page = discogsPage?.page?.let {
        if (verifiedCover != null) it.copy(thumbnailUrl = verifiedCover.artworkUrl) else it
    } ?: applePage?.page
    if (page == null) {
        MessageState(
            if ((if (isDiscogs) discogsDetail
                else if (routeKey.contains(":album:") || routeKey.contains(":playlist:")) appleAlbumDetail
                else appleArtistDetail) is UiState.Error
            ) "Não foi possível carregar os detalhes." else "Carregando…",
        )
        return
    }

    if (amsReleaseAwaitingHeader(page)) {
        androidx.compose.foundation.layout.Box(
            modifier=androidx.compose.ui.Modifier.fillMaxSize(),
            contentAlignment=androidx.compose.ui.Alignment.Center,
        ) { NativeLoadingSpinner() }
        return
    }
    val uriHandler = LocalUriHandler.current
    // One bounded continuation per deliberate scroll to the end. Never
    // eagerly drain the entire Apple catalog merely because a short first
    // page happens to fit the screen; navigation cancels this collector.
    val appleArtist = if (!isDiscogs && !isAms && appleReadAllowed && detailAuthorized) artistState?.data?.takeIf {
        it.artist.browseId == routeKey
    } else null
    val canContinueApple = appleArtist?.hasMore == true &&
        appleArtist.loadingMore == false && !searching
    LaunchedEffect(routeKey, canContinueApple, appleArtist?.albums?.size) {
        if (canContinueApple) {
            snapshotFlow {
                val layout = listState.layoutInfo
                listState.isScrollInProgress &&
                    layout.totalItemsCount > 0 &&
                    (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >=
                    layout.totalItemsCount - 3
            }.first { it }
            viewModel.loadMoreAppleEditorialArtist()
        }
    }
    // Discogs artist pagination uses the exact same native shelf scroll as
    // Apple, rather than a second provider-specific footer navigation.
    val canContinueDiscogs = isDiscogs && detailAuthorized &&
        discogsNativeArtistCanContinue(discogsPage, searching)
    LaunchedEffect(routeKey, canContinueDiscogs, discogsPage?.page?.sections) {
        if (canContinueDiscogs) {
            snapshotFlow {
                val layout = listState.layoutInfo
                listState.isScrollInProgress &&
                    layout.totalItemsCount > 0 &&
                    (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >=
                    layout.totalItemsCount - 3
            }.first { it }
            viewModel.discogsNativeCatalog.loadNextArtistPage()
        }
    }
    val amsStack by viewModel.appleMusicWebDetailNavigation.stack.collectAsStateWithLifecycle()
    val amsEntry = amsStack.lastOrNull()?.takeIf { isAms && it.route.browseId == routeKey }
    val amsPaging = applePage?.amsArtistPaging
    val canContinueAms = amsEntry != null && appleReadAllowed &&
        amsPaging?.hasMore == true && !searching
    fun amsShelfView(title:String?)=when (title) {
        "Álbuns" -> AppleMusicWebArtistShelf.STUDIO_ALBUMS
        "Singles e EPs" -> AppleMusicWebArtistShelf.SINGLES_AND_EPS
        "Álbuns essenciais" -> AppleMusicWebArtistShelf.ESSENTIAL_ALBUMS
        "Álbuns ao vivo" -> AppleMusicWebArtistShelf.LIVE_ALBUMS
        "Coletâneas" -> AppleMusicWebArtistShelf.COMPILATIONS
        "Playlists" -> AppleMusicWebArtistShelf.ARTIST_PLAYLISTS
        "Com participação em" -> AppleMusicWebArtistShelf.APPEARS_ON
        "Artistas semelhantes" -> AppleMusicWebArtistShelf.SIMILAR_ARTISTS
        else -> null
    }
    val neighbors=com.music.aria.ui.rememberNeighborShelf(page,viewModel.ariaContributionUi)
    val activeAmsView=amsShelfView(activeShelf?.title)
    var amsVisibleLimits by remember(routeKey){mutableStateOf<Map<String,Int>>(emptyMap())}
    fun amsLimit(title:String)=amsVisibleLimits[title]?:com.music.aria.ui.ARIA_VISIBLE_PAGE_SIZE
    fun amsMore(shelf:HomeShelf):Boolean{
        val view=amsShelfView(shelf.title)?:return false
        val raw=neighbors.page.sections.firstOrNull{it.title==shelf.title}?.items?.size?:0
        return isAms&&!searching&&(raw>amsLimit(shelf.title)||canContinueAms&&amsPaging?.pending?.any{it.view==view}==true)
    }
    fun loadAmsShelf(shelf:HomeShelf){
        val view=amsShelfView(shelf.title)?:return
        if(!amsMore(shelf)||amsEntry?.pagingLoading==true)return
        val next=com.music.aria.ui.ariaAdvanceVisibleLimit(amsLimit(shelf.title))
        amsVisibleLimits=amsVisibleLimits+(shelf.title to next)
        val raw=neighbors.page.sections.firstOrNull{it.title==shelf.title}?.items?.size?:0
        if(raw<next&&canContinueAms&&amsPaging?.pending?.any{it.view==view}==true)
            viewModel.appleMusicWebDetailNavigation.loadNextArtist(routeKey,view)
    }
    val visiblePage=if(isAms&&amsPaging!=null)neighbors.page.copy(sections=neighbors.page.sections.map{shelf->
        if(amsShelfView(shelf.title)!=null)shelf.copy(items=shelf.items.take(amsLimit(shelf.title)))else shelf
    })else neighbors.page
    com.music.aria.ui.CanonicalGenreGranularPagingEffect(
        tag=routeKey,enabled=canContinueAms && activeShelf == null,
        hasMore=amsPaging?.hasMore == true,loading=amsEntry?.pagingLoading == true,
        listState=listState,onLoadMore={ viewModel.appleMusicWebDetailNavigation.loadNextArtist(routeKey) },
    )
    val metadata = discogsPage?.tracks ?: applePage?.metadataTracks.orEmpty()
    val previewAllowed = isAms && appleReadAllowed && policySnapshot != null &&
        amsPreviewPlaybackAllowed(gate) && onPlayMetadataSongs != null && onShuffleMetadataSongs != null
    val previewSongs = if (previewAllowed) amsDetailPreviewSongs(page,metadata) else emptyMap()
    DetailScreen(
        page = visiblePage,
        currentSong = currentSong,
        isPlaying = isPlaying,
        listState = listState,
        activeShelf = activeShelf,
        onActiveShelfChange = onActiveShelfChange,
        onSongClick = { songs,index ->
            if (appleReadAllowed && amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull()))
                onPlayMetadataSongs?.invoke(songs,index)
        },
        onSongLongPress = {},
        onSongSwipe = {},
        onShuffle = { songs ->
            if (appleReadAllowed && amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull()))
                onShuffleMetadataSongs?.invoke(songs)
        },
        onArtistClick = { targetId, artistName ->
            // Only an exact provider-owned credit ID can open an artist page.
            // Do not search by a similar title or cast to a MusicBrainz ID.
            if (isDiscogs) {
                val artistId = discogsNativeDetailRouteKey(
                    DiscogsNativeRoute.ARTIST, targetId,
                )?.removePrefix("discogs:artist:")?.toLongOrNull()
                if (targetId == discogsPage?.albumArtistBrowseId &&
                    artistId != null && artistName.isNotBlank()
                ) {
                    viewModel.discogsNativeCatalog.openArtist(
                        DiscogsNativeArtistSearchRow(artistId, artistName),
                    )
                }
            } else if (isAms) {
                if (targetId == applePage?.albumArtistBrowseId && artistName.isNotBlank() &&
                    viewModel.appleMusicWebDetailNavigation.openRelated(targetId)) {
                    onActiveShelfChange(null)
                }
            } else {
                val route = AppleCatalogBrowseRoute.parse(targetId)
                if (targetId == applePage?.albumArtistBrowseId &&
                    route?.kind == ItunesCatalogItemType.ARTIST &&
                    artistName.isNotBlank()
                ) {
                    viewModel.openAppleEditorialEntry(
                        AppleEditorialSearchRow(
                            browseId = targetId,
                            title = artistName,
                            artistName = artistName,
                            artworkUri = null,
                            releaseDate = null,
                            kind = AppleEditorialSearchKind.ARTIST,
                        ),
                    )
                }
            }
        },
        onAddSuggested = {},
        sourceFeaturedRelease = applePage?.featuredRelease,
        onArtistSourceTracksLoadMore = if(canContinueAms&&amsEntry?.pagingLoading!=true&&amsPaging?.pending?.any{it.view==AppleMusicWebArtistShelf.TOP_SONGS}==true)
            ({viewModel.appleMusicWebDetailNavigation.loadNextArtist(routeKey,AppleMusicWebArtistShelf.TOP_SONGS)})else null,
        onArtistReleaseSearch = if (appleArtist != null)
            viewModel::searchMoreAppleEditorialArtist else null,
        onArtistReleaseLoadMore = when {
            canContinueApple -> viewModel::loadMoreAppleEditorialArtist
            activeShelf!=null&&activeAmsView!=null&&amsMore(activeShelf)&&amsEntry?.pagingLoading!=true -> ({loadAmsShelf(activeShelf)})
            canContinueDiscogs&&activeShelf!=null -> ({viewModel.discogsNativeCatalog.loadNextArtistPage()})
            else -> null
        },
        artistShelfCanContinue={shelf->amsMore(shelf)||canContinueApple||canContinueDiscogs},
        onSectionItemLongPress = onSectionItemLongPress,
        onCanonicalFeaturedReleaseOpen = if (isDiscogs || isAms) null
            else viewModel::openCanonicalNativeDetail,
        onSectionItemClick = { item ->
            if (isDiscogs) {
                item.browseId?.takeIf { it.startsWith("discogs:release:") }
                    ?.let { releaseId ->
                        onActiveShelfChange(null)
                        viewModel.discogsNativeCatalog.openRelease(releaseId)
                    }
            } else if (isAms) {
                if (neighbors.openExtra(item) || viewModel.appleMusicWebDetailNavigation.openRelated(item.browseId)) {
                    onActiveShelfChange(null)
                }
            } else {
                val matched = appleNativeShelfEntryForRoute(
                    routeKey, item.browseId, appleReadAllowed && detailAuthorized,
                    artistState?.data, (appleAlbumDetail as? UiState.Success)?.data,
                )
                if (matched != null) {
                    onActiveShelfChange(null)
                    viewModel.openAppleEditorialEntry(matched)
                }
            }
        },
        searching = searching,
        onSearchingChange = onSearchingChange,
        metadataTracks = metadata,
        metadataPlayableSongs = previewSongs,
        onMetadataLibraryPlay = if (onCatalogLibraryCollection != null &&
            ((isAms && appleReadAllowed && amsEntry?.lease?.isCurrent() == true) ||
                (isDiscogs && detailAuthorized && discogsPage?.page?.browseId == routeKey &&
                    page.type == com.music.aria.data.model.BrowseType.ALBUM) ||
                (!isDiscogs && !isAms && detailAuthorized && liveApplePage != null &&
                    page.type == com.music.aria.data.model.BrowseType.ALBUM))) ({ tracks, selectedIndex, shuffle ->
            onCatalogLibraryCollection(routeKey, tracks, selectedIndex, shuffle) {
                // The tapped track must not silently become another preview.
                val selected = selectedIndex?.let(tracks::getOrNull)
                val samples = amsDetailPreviewSongs(page, tracks)
                val playableIndices = tracks.indices.filter { it in samples }
                val ordered = playableIndices.mapNotNull(samples::get)
                val previewStart = selectedIndex?.let(playableIndices::indexOf) ?: 0
                if (isAms && appleReadAllowed && amsPreviewPlaybackAllowed(ProviderRuntime.gateOrNull()) &&
                    ordered.isNotEmpty() && previewStart >= 0) {
                    if (shuffle) onShuffleMetadataSongs?.invoke(ordered)
                    else onPlayMetadataSongs?.invoke(ordered, previewStart)
                } else if (isAms && selectedIndex != null && selected != null &&
                    (page.type == com.music.aria.data.model.BrowseType.ARTIST ||
                        page.type == com.music.aria.data.model.BrowseType.PLAYLIST)) {
                    viewModel.appleMusicWebDetailNavigation.openTrackAlbum(selected) {
                        android.widget.Toast.makeText(appContext, "Faixa indisponível na biblioteca.",
                            android.widget.Toast.LENGTH_SHORT).show()
                    }
                } else android.widget.Toast.makeText(appContext, "Nenhuma faixa disponível na biblioteca.",
                    android.widget.Toast.LENGTH_SHORT).show()
            }
        }) else null,
        sourceAlbumArtistBrowseId = discogsPage?.albumArtistBrowseId
            ?: applePage?.albumArtistBrowseId,
        sourceAlbumArtistDisplayName = discogsPage?.albumArtistDisplayName
            ?: applePage?.albumArtistDisplayName,
        appleArtistTracks = applePage?.artistTracks.orEmpty(),
        onAppleArtistTrackPlay = if (onCatalogLibraryCollection != null &&
            page.type == com.music.aria.data.model.BrowseType.ARTIST &&
            applePage?.page?.browseId == routeKey &&
            ((isAms && appleReadAllowed && amsEntry?.lease?.isCurrent() == true) ||
                (!isDiscogs && !isAms && detailAuthorized))) ({ track ->
            val nativeTrack = appleArtistNativeMetadataTrack(track)
            onCatalogLibraryCollection(routeKey, listOf(nativeTrack), 0, false) {
                if (isAms) {
                    viewModel.appleMusicWebDetailNavigation.openTrackAlbum(nativeTrack) {
                        android.widget.Toast.makeText(appContext, "Faixa indisponível na biblioteca.",
                            android.widget.Toast.LENGTH_SHORT).show()
                    }
                } else viewModel.openAppleEditorialTrackAlbum(track)
            }
        }) else null,
        sourceArtistTracksRanked = applePage?.sourceArtistTracksRanked == true,
        onMetadataTrackHold = if ((isAms && appleReadAllowed && amsEntry?.lease?.isCurrent() == true) ||
            (!isDiscogs && !isAms && detailAuthorized && liveApplePage != null))
            onMetadataTrackHold else null,
        onMetadataTrackOpenAlbum = if (isAms && appleReadAllowed &&
            (page.type == com.music.aria.data.model.BrowseType.ARTIST ||
                page.type == com.music.aria.data.model.BrowseType.PLAYLIST)) ({ track ->
            viewModel.appleMusicWebDetailNavigation.openTrackAlbum(track) {
                android.widget.Toast.makeText(viewModel.getApplication<android.app.Application>(),
                    "Não foi possível identificar o álbum.",android.widget.Toast.LENGTH_SHORT).show()
            }
        }) else null,
        sourceAlbumMetadata = if (isAms) applePage?.sourceAlbumMetadata else null,
        sourceDeclaredTrackCount = if (isAms) applePage?.sourceDeclaredTrackCount else null,
        verifiedAppleArtistMbid = applePage?.verifiedArtistMbid,
        artistHeroOverride = applePage?.artistHeroUrl,
        sourceArtistStoreUrl = applePage?.sourceStoreUrl.takeIf { isAms },
        releaseHeroOverride = applePage?.releaseHeroUrl.takeIf { isAms },
        releaseMotionOverride = applePage?.releaseMotion.takeIf { isAms },
        detailMotionVisible = !isAms || detailMotionVisible,
        sourceArtworkStoreUrl = verifiedCover?.storeUrl,
        songSort = songSort,
        footerContent = { palette ->
            if (isDiscogs) {
                discogsPage?.let { detail ->
                    discogsNativeDetailExtras(
                        page = detail,
                        onOpenSource = uriHandler::openUri,
                    )
                }
            } else if (routeKey.startsWith("itunes:") &&
                routeKey.contains(":artist:")
            ) {
                appleArtist?.let { artistPage ->
                    item(key = "apple:source:paging") {
                        AppleArtistCatalogExtras(
                            state = artistPage,
                            palette = palette,
                        )
                    }
                }
            } else if (applePage != null &&
                ((!isAms && applePage.notice != null) || applePage.attribution != null)
            ) {
                item(key = "apple:source:notes") {
                    NativeCatalogDetailNotes(
                        notice = applePage.notice.takeUnless { isAms },
                        attribution = applePage.attribution,
                        palette = palette,
                    )
                }
            }
        },
        contentPadding = contentPadding,
    )
}
