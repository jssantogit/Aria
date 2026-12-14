package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.metadata.discogs.*
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in observations of the actual final projection, not a synthetic
 * popularity grant. The same frozen styles run for every source. iTunes and
 * Discogs are source-only here: native track crosswalk and community evidence
 * are validated in their separate contracts, not silently assumed present.
 * Only aggregate counts leave the process. */
class CatalogProviderComposedQualityLiveTest {
    private val mb = BuiltInProviderKeys.MUSICBRAINZ
    private val apple = BuiltInProviderKeys.ITUNES
    private val discogs = BuiltInProviderKeys.DISCOGS
    private val lb = BuiltInProviderKeys.LISTENBRAINZ
    private val caps = setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY)
    private val styles = listOf("indie pop","alternative rock","trap","house","neo soul","jazz fusion",
        "death metal","black metal","baroque","indie folk","dark ambient","post-punk")
    private val today = LocalDate.now(ZoneOffset.UTC)
    private val date = today.toString()

    private fun gate(provider: ProviderKey, capabilities: Set<ProviderCapability>) =
        ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(provider,capabilities,ProviderReadiness.READY)),
            capabilities.associateWith { listOf(ProviderChoice(provider,true,0)) },
        ))

    private data class Observation(val status: String, val shelves: List<HomeShelf> = emptyList(),
        val owner: ProviderKey? = null, val inputCount: Int = 0,
        val nativeApple: List<ItunesEditorialRelease> = emptyList(),
        val nativeDiscogs: List<HomeShelf> = emptyList(),
        val homeRows: List<CanonicalCatalogSearchRow> = emptyList(),
        val homeApplePool: List<ItunesEditorialRelease> = emptyList())

    /** Time until a source-owned, projected editorial card is available;
     * navigation tiles and chart-only cards are not native landing content.
     * This is not a Compose rendering or physical-device measurement. */
    private class FirstEditorialCard(private val started: Long) {
        var ms: Long? = null
            private set
        fun observe(provider: ProviderKey, projection: Pair<ProviderKey?, List<HomeShelf>>) {
            if (ms == null && projection.first == provider && projection.second.any { shelf ->
                shelf.items.any { catalogProviderQualityKind(provider, it) == CatalogQualityKind.ALBUM &&
                    it.videoId == null && it.title.isNotBlank() }
            }) ms = (System.nanoTime() - started) / 1_000_000L
        }
    }

    private suspend fun <T> observe(block: suspend () -> T): T? =
        try { withTimeoutOrNull(110_000L) { block() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }

    private fun home(
        provider: ProviderKey,
        rows: List<CanonicalCatalogSearchRow> = emptyList(),
        appleResult: List<ItunesEditorialRelease> = emptyList(),
        applePool: List<ItunesEditorialRelease> = emptyList(),
        discogsShelves: List<HomeShelf> = emptyList(),
        community: CanonicalHomeCommunityShelves? = null,
    ): Pair<ProviderKey?,List<HomeShelf>> {
        val base = canonicalCuratedHomeShelves(emptyList(),rows,emptyList(),
            trendingRecordingMbids=emptyList(),releasesHeading="Lançamentos",
            picksHeading="Descobrir",trendingHeading="Em alta",todayIsoDate=date)
        val selection = projectCanonicalHomeEditorial(base,UiState.Success(appleResult),listOf(provider),
            false,"Lançamentos","Descobrir",date,musicBrainzRows=rows,
            discogsEditorial=UiState.Success(discogsShelves))
        return selection.admittedProvider to projectCanonicalHomeDisplay(base,selection,null,
            communityShelf=community?.community, chartArtistsShelf=community?.weeklyArtists,
            appleHomePool=applePool,todayIsoDate=date)
    }

    private fun genre(
        provider: ProviderKey, tag: String,
        rows: List<CanonicalCatalogSearchRow> = emptyList(),
        appleRows: List<ItunesEditorialRelease> = emptyList(),
        discogsShelves: List<HomeShelf> = emptyList(),
        artists: CanonicalGenreArtistSnapshot? = null,
        popular: CanonicalGenrePopularSnapshot? = null,
        ordered: List<ProviderKey> = listOf(provider),
    ): Pair<ProviderKey?,List<HomeShelf>> {
        val display = projectCanonicalGenreDisplay(tag,emptyList(),"Playlists",
            mapOf(tag to UiState.Success(appleRows)),UiState.Success(rows),ordered,
            "Lançamentos",todayIsoDate=date,genreArtists=artists,genrePopular=popular,
            genrePopularityAuthorized=popular != null,
            discogsByTag=mapOf(tag to UiState.Success(discogsShelves)))
        return display.editorialProvider to (display.state as? UiState.Success)?.data.orEmpty()
    }

    private fun report(name: String, provider: ProviderKey, surface: String, data: Observation?,
        elapsedMs: Long, firstEditorialMs: Long?) {
        val sample = data ?: Observation("timeout_or_unavailable")
        assertTrue("Wrong editorial owner",sample.owner == null || sample.owner == provider)
        val quality = measureCatalogSurface(sample.shelves) { catalogProviderQualityKind(provider,it) }
        // The only unmatched routes in this source-only observation may be
        // actual navigation tiles, not leaked provider-owned music.
        assertTrue("Unexpected foreign or malformed source card",sample.shelves.flatMap { it.items }.all {
            it.browseId.orEmpty().startsWith("catalog:GENRE:") ||
                catalogProviderQualityKind(provider,it) != null && it.videoId == null
        })
        println("CATALOG_COMPOSED|provider=$name|surface=$surface|status=${sample.status}" +
            "|admitted=${sample.owner==provider}|input=${sample.inputCount}|scope=" +
            (if (provider==mb && surface!="home") "native_with_public_popularity" else "native_only") +
            "|signedIndex=not_sampled|styleTarget=${quality.meetsStyleTarget}|ms=$elapsedMs|firstEditorialMs=${firstEditorialMs ?: "none"}|${quality.summary()}")
    }

    private suspend fun observeMusicBrainzGenre(
        tag: String, source: MusicBrainzCatalogSearch, popularity: ListenBrainzPopularityClient,
        ordered: List<ProviderKey>,
        onReleaseLanding: (List<CanonicalCatalogSearchRow>) -> Unit = {},
    ): Observation {
        val historic=(source.searchReleaseGroupsForTag(tag,60) as? MusicBrainzCatalogSearchResult.Success)
            ?.page?.takeIf { canonicalGenreRawPageValid(it,0,60) }
        // Same progressive publication as Android: first admitted tag page
        // need not wait for the subsequent recent-window read.
        val firstRows = canonicalPublicGenreRows(historic?.items.orEmpty(), date)
        if (firstRows.isNotEmpty()) onReleaseLanding(firstRows)
        val recent=(source.searchRecentReleaseGroupsForTag(tag,today.minusDays(180).toString(),date,40)
            as? MusicBrainzCatalogSearchResult.Success)?.page?.takeIf { canonicalGenreRawPageValid(it,0,40) }
        var hits=(historic?.items.orEmpty()+recent?.items.orEmpty()).distinctBy {it.musicBrainzId}
        var rows=canonicalPublicGenreRows(hits,date)
        onReleaseLanding(rows)
        val recentOffset = recent?.nextOffset
        if (recentOffset != null && canonicalGenreRecentCount(rows, date) < 4) {
            val extra=(source.searchRecentReleaseGroupsForTag(tag,today.minusDays(180).toString(),date,
                limit=40,offset=recentOffset) as? MusicBrainzCatalogSearchResult.Success)
                ?.page?.takeIf { canonicalGenreRawPageValid(it,recentOffset,40) }
            if (extra != null) {
                val combined=(hits+extra.items).distinctBy {it.musicBrainzId}
                val enriched=canonicalPublicGenreRows(combined,date)
                if (canonicalGenreRecentCount(enriched,date)>canonicalGenreRecentCount(rows,date)) {
                    hits=combined
                    rows=enriched
                    onReleaseLanding(rows)
                }
            }
        }
        val selected = canonicalAllExploreGenres.firstOrNull { it.tag == tag }
            ?: CanonicalExploreGenre(tag, tag)
        var repairFailed = false
        if ((historic != null || recent != null) && canonicalGenreNeedsAlbumRepair(selected, rows, date)) {
            val albums=(source.searchAlbumReleaseGroupsForTag(tag,24)
                as? MusicBrainzCatalogSearchResult.Success)?.page
                ?.takeIf { canonicalGenreRawPageValid(it,0,24) }
            repairFailed = albums == null
            val enriched = albums?.let {
                canonicalGenreImprovedAlbumRows(selected, rows, hits, it.items, date)
            }
            if (enriched != null) {
                rows = enriched
                onReleaseLanding(rows)
            }
        }
        val artistPage=(source.searchArtistsForTag(tag,18) as? MusicBrainzCatalogSearchResult.Success)?.page
            ?.takeIf { canonicalGenreRawPageValid(it,0,18) }
        val artists=artistPage?.items.orEmpty().map {CanonicalCatalogSearchRow(it.musicBrainzId,CanonicalSearchKind.ARTIST,
                it.name,it.disambiguation ?: it.country)}
        val recordingPage=(source.searchRecordingsForTag(tag,40) as? MusicBrainzCatalogSearchResult.Success)?.page
            ?.takeIf { canonicalGenreRawPageValid(it,0,40) }
        val recordings=recordingPage?.items.orEmpty().filter(::isCuratedMusicBrainzRecording).distinctBy {it.musicBrainzId}.map {
                CanonicalCatalogSearchRow(it.musicBrainzId,CanonicalSearchKind.RECORDING,it.title,it.artistDisplay,
                        coverReleaseMbid=it.coverReleaseMbid,coverGroupMbid=it.coverGroupMbid)
            }
        val rank=if(recordings.isEmpty()) null else popularity.recordingPopularity(recordings.map {it.musicBrainzId})
            as? ListenBrainzPopularityFetchResult.Success
        val (owner,shelves)=genre(mb,tag,rows=rows,artists=CanonicalGenreArtistSnapshot(tag,artists),
            popular=rank?.let {CanonicalGenrePopularSnapshot(tag,recordings,it.observations)},
            ordered=ordered)
        return Observation(if(historic==null || recent==null || repairFailed || artistPage==null ||
            recordingPage==null || (recordings.isNotEmpty() && rank==null)) "partial" else "sampled",
            shelves,owner,rows.size)
    }

    // This intentionally reports the independent MB/LB supplement, not
    // cross-provider recording equivalence, playback or signed-index coverage.
    private suspend fun observeSupplement(
        provider: ProviderKey, tag: String, sample: Observation?,
        source: MusicBrainzCatalogSearch, popularity: ListenBrainzPopularityClient,
    ) {
        val started=System.nanoTime()
        val native=sample?.takeIf { it.owner==provider }
        if(native==null) {
            // Distinguish a missing provider mapping from the actual
            // authorized fallback surface. Never claim fallback is native.
            val fallback=observe { observeMusicBrainzGenre(tag,source,popularity,listOf(provider,mb)) }
            assertTrue(fallback?.owner==null || fallback.owner==mb)
            val quality=measureCatalogSurface(fallback?.shelves.orEmpty()) {catalogProviderQualityKind(mb,it)}
            assertTrue(fallback?.shelves.orEmpty().flatMap { it.items }.all {
                catalogProviderQualityKind(mb,it)!=null && it.videoId==null
            })
            println("CATALOG_HYBRID|surface=$tag|mode=fallback|status=${fallback?.status ?: "timeout_or_unavailable"}" +
                "|admitted=${fallback?.owner==mb}|ms=${(System.nanoTime()-started)/1_000_000L}|styleTarget=${quality.meetsStyleTarget}|${quality.summary()}")
            return
        }
        val result=observe {
            val artistPage=(source.searchArtistsForTag(tag,18) as? MusicBrainzCatalogSearchResult.Success)
                ?.page?.takeIf { canonicalGenreRawPageValid(it,0,18) }
            val artists=artistPage?.items.orEmpty().map {
                CanonicalCatalogSearchRow(it.musicBrainzId,CanonicalSearchKind.ARTIST,it.name,it.disambiguation ?: it.country)
            }
            val recordingPage=(source.searchRecordingsForTag(tag,40) as? MusicBrainzCatalogSearchResult.Success)
                ?.page?.takeIf { canonicalGenreRawPageValid(it,0,40) }
            val recordings=recordingPage?.items.orEmpty().filter(::isCuratedMusicBrainzRecording)
                .distinctBy { it.musicBrainzId }.map {
                    CanonicalCatalogSearchRow(it.musicBrainzId,CanonicalSearchKind.RECORDING,it.title,it.artistDisplay,
                        coverReleaseMbid=it.coverReleaseMbid,coverGroupMbid=it.coverGroupMbid)
                }
            val rank=if(recordings.isEmpty()) null else popularity.recordingPopularity(recordings.map {it.musicBrainzId})
                as? ListenBrainzPopularityFetchResult.Success
            val artistSnapshot=artistPage?.let { CanonicalGenreArtistSnapshot(tag,artists) }
            val popularSnapshot=rank?.let { CanonicalGenrePopularSnapshot(tag,recordings,it.observations) }
            val (owner,shelves)=genre(provider,tag,appleRows=native.nativeApple,
                discogsShelves=native.nativeDiscogs,artists=artistSnapshot,popular=popularSnapshot,
                ordered=listOf(provider,mb))
            assertEquals("Independent supplements must not replace release owner",provider,owner)
            val admittedMbIds=(artists.map { "catalog:ARTIST:${it.musicBrainzId}" } +
                recordings.map { "catalog:RECORDING:${it.musicBrainzId}" }).toSet()
            assertTrue("Foreign or unproved supplement card",shelves.all { shelf ->
                shelf.items.all { card ->
                    val mbKind=catalogProviderQualityKind(mb,card)
                    card.videoId==null && (catalogProviderQualityKind(provider,card)!=null ||
                        (card.browseId in admittedMbIds &&
                            ((mbKind==CatalogQualityKind.ARTIST && shelf.catalogRole==CatalogShelfRole.GENRE_MEMBER_ARTISTS) ||
                             (mbKind==CatalogQualityKind.SONG && shelf.catalogRole==CatalogShelfRole.GENRE_POPULAR_SONGS))))
                }
            })
            // Native releases remain an independent invariant, not inferred from
            // an aggregate target reached with unrelated recordings.
            val nativeQuality=measureCatalogSurface(native.shelves) {catalogProviderQualityKind(provider,it)}
            val hybridNative=measureCatalogSurface(shelves) {catalogProviderQualityKind(provider,it)}
            assertEquals(nativeQuality.releases,hybridNative.releases)
            val quality=measureCatalogSurface(shelves) {catalogProviderQualityKind(provider,it) ?: catalogProviderQualityKind(mb,it)}
            val mbQuality=measureCatalogSurface(shelves) {catalogProviderQualityKind(mb,it)}
            val status=if(artistPage==null || recordingPage==null ||
                (recordings.isNotEmpty() && rank==null)) "partial" else "sampled"
            "mode=supplement|status=$status|nativeSongs=${hybridNative.songs}|nativeAlbums=${hybridNative.albums}|mbArtists=${mbQuality.artists}|mbSongs=${mbQuality.songs}|styleTarget=${quality.meetsStyleTarget}|${quality.summary()}"
        }
        println("CATALOG_HYBRID|surface=$tag|ms=${(System.nanoTime()-started)/1_000_000L}|${result ?: "status=timeout_or_unavailable"}")
    }

    /** Independently authorized public chart, not an Apple/Discogs recording
     * crosswalk. Empty local catalog, no personal data and no playback grant.
     * Its acquisition clock starts separately from the native landing. */
    private suspend fun observeHomeCommunity(provider: ProviderKey, name: String,
        native: Observation?, popularity: ListenBrainzPopularityClient) {
        val started = System.nanoTime()
        val identityGate = gate(mb, setOf(ProviderCapability.IDENTITY))
        val metadataProvider = MusicBrainzMetadataEnrichmentProvider(MusicBrainzClient(admission={identityGate}))
        var firstChartMs: Long? = null
        var status = "timeout_or_unavailable"
        var weekStatus = "not_read"
        var cumulativeStatus = "not_read"
        var chartState = CanonicalSitewideDiscoveryState()
        val result = observe {
            val read=popularity.homeSitewideRecordings(count=25)
            weekStatus=read.weekly.auditStatus()
            cumulativeStatus=read.cumulative?.auditStatus() ?: "not_requested"
            val chart=read.selected as? ListenBrainzSitewideFetchResult.Success
            if (chart == null) { status=read.selected.auditStatus(); return@observe }
            if (chart.recordings.isEmpty()) { status="empty"; return@observe }
            val snapshot = CanonicalSitewideDiscoveryState(range=chart.range,
                recordings=chart.recordings, fetchedAtMs=chart.fetchedAtMs,
                upstreamUpdatedAtSeconds=chart.lastUpdatedSeconds)
            if (!canonicalSitewideDiscoveryIsFresh(snapshot,System.currentTimeMillis())) {
                status="stale_or_undated"
                return@observe
            }
            val scan=scanCanonicalSitewideMetadata(chart.recordings,emptySet(),
                lookup={ mbid -> (metadataProvider.lookupOfficialAudioRecording(mbid) as? MetadataLookupResult.Success)?.value },
                onProgress={ verified ->
                    chartState = snapshot.copy(verifiedRows=canonicalVerifiedSitewideRows(chart.recordings,verified),
                        verifiedArtistRows=canonicalVerifiedSitewideArtistRows(chart.recordings,verified))
                    val projected = projectCanonicalHomeCommunityShelves(emptyList(),emptyList(),chartState,
                        System.currentTimeMillis(),true,"Comunidade","Em alta")
                    if (firstChartMs==null && projected.community!=null)
                        firstChartMs=(System.nanoTime()-started)/1_000_000L
                })
            status=if(scan.verified.size==scan.requested) "sampled" else "partial"
            val artistChart=popularity.weeklySitewideArtists()?.takeIf { it.isFresh(System.currentTimeMillis()) }
            if (artistChart!=null) {
                val artists=scanCanonicalWeeklyArtists(artistChart) { mbid ->
                    (metadataProvider.lookupArtist(mbid) as? MetadataLookupResult.Success)?.value
                }
                chartState=chartState.copy(independentArtists=artistChart,independentArtistRows=artists)
            }
        }
        val community=projectCanonicalHomeCommunityShelves(emptyList(),emptyList(),chartState,
            System.currentTimeMillis(),true,"Comunidade","Em alta")
        val (owner,shelves)=home(provider, rows=native?.homeRows.orEmpty(),
            appleResult=native?.nativeApple.orEmpty(),applePool=native?.homeApplePool.orEmpty(),
            discogsShelves=native?.nativeDiscogs.orEmpty(),community=community)
        assertEquals("Community must not change editorial owner",native?.owner,owner)
        val proved=(chartState.verifiedRows+chartState.verifiedArtistRows+chartState.independentArtistRows).map { canonicalNativeBrowseId(it) }.toSet()
        val communityCards=listOfNotNull(community.community,community.weeklyArtists).flatMap { it.items }
        assertTrue(communityCards.all { it.browseId in proved && it.videoId==null })
        val chartQuality=measureCatalogSurface(listOfNotNull(community.community,community.weeklyArtists)) {
            catalogProviderQualityKind(mb,it)
        }
        val combined=measureCatalogSurface(shelves) { catalogProviderQualityKind(provider,it) ?: catalogProviderQualityKind(mb,it) }
        println("CATALOG_HOME_COMMUNITY|provider=$name|status=${if(result==null && firstChartMs!=null) "partial_timeout" else status}" +
            "|week=$weekStatus|allTime=$cumulativeStatus|range=${if(chartState.fetchedAtMs!=null) chartState.range.apiValue else "none"}" +
            "|independentArtistCandidates=${chartState.independentArtists?.artists?.size ?: 0}|independentArtists=${chartState.independentArtistRows.size}" +
            "|chartSongs=${chartQuality.songs}|chartArtists=${chartQuality.artists}|chartEditionArtwork=${chartQuality.recordingEditionArtworkRoutes}|firstChartMs=${firstChartMs ?: "none"}" +
            "|ms=${(System.nanoTime()-started)/1_000_000L}|${combined.summary()}")
    }

    /** Focused live verification without repeating the already approved style corpus. */
    @Test fun observeColdHomeCommunity(): Unit = runBlocking {
        assumeTrue(System.getenv("ARIA_CATALOG_HOME_COMMUNITY_LIVE")=="1")
        val chartGate=gate(lb,setOf(ProviderCapability.CHART_MOST_PLAYED))
        val client=ListenBrainzPopularityClient(
            transport=KtorListenBrainzPopularityTransport(admission=RateLimitedProviderTransport {chartGate}),
            cacheRead=ProviderCachedReadAccess {chartGate})
        observeHomeCommunity(mb,"musicbrainz",null,client)
    }

    /** Re-observe the one failing MusicBrainz style without replaying all twelve. */
    @Test fun observeHouseReleaseWindow(): Unit = runBlocking {
        assumeTrue(System.getenv("ARIA_CATALOG_HOUSE_RELEASE_LIVE") == "1")
        val sourceGate = gate(mb, caps)
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(admission = { sourceGate }),
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY)
        val chartGate = gate(lb, setOf(ProviderCapability.CHART_MOST_PLAYED))
        val popularity = ListenBrainzPopularityClient(
            transport = KtorListenBrainzPopularityTransport(admission = RateLimitedProviderTransport { chartGate }),
            cacheRead = ProviderCachedReadAccess { chartGate },
        )
        val started = System.nanoTime()
        val first = FirstEditorialCard(started)
        val result = observe {
            observeMusicBrainzGenre("house", source, popularity, listOf(mb)) { rows ->
                first.observe(mb, genre(mb, "house", rows = rows))
            }
        }
        report("musicbrainz", mb, "house", result, (System.nanoTime() - started) / 1_000_000L, first.ms)
    }

    @Test fun observeFixedCorpus(): Unit = runBlocking {
        assumeTrue(System.getenv("ARIA_CATALOG_COMPOSED_NATIVE_LIVE") == "1")
        val name = requireNotNull(System.getenv("ARIA_CATALOG_COMPOSED_PROVIDER"))
        val provider = when(name) {
            "musicbrainz" -> mb
            "itunes" -> apple
            "discogs" -> discogs
            else -> error("Unknown configured provider")
        }
        val sourceGate = gate(provider,caps)
        val guard = RateLimitedProviderTransport { sourceGate }
        val hybrid=System.getenv("ARIA_CATALOG_COMPOSED_HYBRID")=="1" && provider!=mb
        val mbGate=if(hybrid) gate(mb,caps) else sourceGate
        val mbSource = MusicBrainzCatalogSearch(MusicBrainzClient(admission={mbGate}),
            capability=ProviderCapability.EDITORIAL_DISCOGRAPHY)
        val repo = AppleEditorialCatalogRepository(ItunesCatalogClient(
            transport=KtorItunesCatalogTransport(admission=guard)))
        val appleSource = AppleExploreGenreDiscovery(nativeSource=ItunesNativeGenreSearchSource(repo))
        val token = if (provider==discogs) System.getenv("IDM_CATALOG_DISCOGS_TOKEN")?.trim()?.takeIf(String::isNotBlank)
            else null
        val discogsSource = DiscogsNativeGenreEditorial(enabled=token!=null,tokenProvider={token},admission=guard,
            editions=DiscogsNativeEditionClient(DiscogsClient(enabled=token!=null,
                capability=ProviderCapability.EDITORIAL_DISCOGRAPHY,admission=guard,tokenProvider={token})))
        val chartGate = gate(lb,setOf(ProviderCapability.CHART_MOST_PLAYED))
        val popularity = ListenBrainzPopularityClient(
            transport=KtorListenBrainzPopularityTransport(admission=RateLimitedProviderTransport {chartGate}),
            cacheRead=ProviderCachedReadAccess {chartGate})
        val homeStart=System.nanoTime()
        val homeFirst=FirstEditorialCard(homeStart)
        var homeProgress: Observation? = null
        val homeSample=observe {
            when(provider) {
                mb -> {
                    val landing=scanMusicBrainzHomeLanding(mbSource,today) { rows ->
                        val projected = home(mb,rows=rows)
                        homeFirst.observe(mb,projected)
                        if (projected.first == mb) homeProgress = Observation(
                            "partial_timeout",projected.second,projected.first,rows.size,homeRows=rows)
                    }
                    val rows=landing.rows
                    val projection=home(mb,rows=rows)
                    homeFirst.observe(mb,projection)
                    val (owner,shelves)=projection
                    Observation(if(landing.partial) "partial" else "sampled",
                        shelves,owner,rows.size,homeRows=rows)
                }
                apple -> {
                    var pool=emptyList<ItunesEditorialRelease>()
                    val result=AppleNativeHomeDiscovery(AppleNativeHomeGenreSource {tag, market ->
                        appleSource.discoverNative(tag,market)
                    }).discover("br",date,onProgress={ rows ->
                        homeFirst.observe(apple,home(apple,appleResult=rows))
                    },onVerifiedPool={pool=it})
                    val rows=(result as? AppleEditorialLoad.Success)?.releases.orEmpty()
                    val (owner,shelves)=home(apple,appleResult=rows,applePool=pool)
                    Observation(if(result is AppleEditorialLoad.Failure) "unavailable"
                        else if(appleEditorialProbeInterrupted(result)) "partial" else "sampled",shelves,owner,pool.size,
                        nativeApple=rows,homeApplePool=pool)
                }
                else -> {
                    if(token==null) Observation("token_not_configured") else {
                        // The same bounded Home predicate and verification budget
                        // as the Android producer; no further source pages.
                        val acquisition=DiscogsLandingBudget()
                        val rows=mutableListOf<DiscogsEditorialCandidate>()
                        var interrupted=false
                        for((index,tag) in discogsHomeDiscoveryTags.withIndex()) {
                            val later=discogsHomeDiscoveryTags.size-index-1
                            val known=rows.map {it.masterId}.toSet()
                            if(known.size>=10 || !acquisition.canStart(later)) break
                            val query=discogsEditorialQueriesForTag(tag).firstOrNull() ?: continue
                            val inflight=mutableListOf<DiscogsEditorialCandidate>()
                            val result=discogsSource.discoverDistinct(query,
                                discogsMultiStylePageBudget(known.size,later,10).coerceAtMost(2),known,
                                landingBudget=acquisition,laterPredicates=later,onVerified={ candidate ->
                                    inflight+=candidate
                                    homeFirst.observe(discogs,home(discogs,discogsShelves=
                                        discogsEditorialShelves(rows+inflight,home=true)))
                                })
                            if(result is DiscogsEditorialResult.Verified) rows+=result.releases
                            val failure=if(result is DiscogsEditorialResult.Verified) result.interruption else result
                            if(failure!=null) interrupted=true
                            if(failure==DiscogsEditorialResult.Unauthorized || failure==DiscogsEditorialResult.Disabled) {
                                rows.clear();break
                            }
                            if(failure is DiscogsEditorialResult.Throttled) break
                        }
                        val nativeShelves=discogsEditorialShelves(rows,home=true)
                        val (owner,shelves)=home(discogs,discogsShelves=nativeShelves)
                        Observation(if(interrupted) "partial" else "sampled",shelves,owner,rows.size,
                            nativeDiscogs=nativeShelves)
                    }
                }
            }
        }
        val observedHome = homeSample ?: homeProgress
        report(name,provider,"home",observedHome,(System.nanoTime()-homeStart)/1_000_000L,homeFirst.ms)
        if(System.getenv("ARIA_CATALOG_HOME_COMMUNITY_LIVE")=="1")
            observeHomeCommunity(provider,name,observedHome,popularity)
        for(tag in styles) {
            val started=System.nanoTime()
            val first=FirstEditorialCard(started)
            var genreProgress: Observation? = null
            val sample=observe {
                when(provider) {
                    mb -> observeMusicBrainzGenre(tag,mbSource,popularity,listOf(mb)) { rows ->
                        val projected = genre(mb,tag,rows=rows)
                        first.observe(mb,projected)
                        if (projected.first == mb) genreProgress = Observation(
                            "partial_timeout",projected.second,projected.first,rows.size)
                    }
                    apple -> {
                        if(!AppleExploreGenrePolicy.supports(tag)) Observation("no_source_mapping") else {
                            val result=appleSource.discoverNative(tag,"br",expandSparseCapacity=true,
                                onProgress={ rows -> first.observe(apple,genre(apple,tag,appleRows=rows)) })
                            val rows=(result as? AppleEditorialLoad.Success)?.releases.orEmpty()
                            val (owner,shelves)=genre(apple,tag,appleRows=rows)
                            Observation(if(result is AppleEditorialLoad.Failure) "unavailable"
                                else if(appleEditorialProbeInterrupted(result)) "partial" else "sampled",shelves,owner,rows.size,
                                nativeApple=rows)
                        }
                    }
                    else -> {
                        val queries=discogsEditorialQueriesForTag(tag)
                        if(token==null) Observation("token_not_configured")
                        else if(queries.isEmpty()) Observation("no_source_mapping")
                        else {
                            val landing=scanDiscogsGenreLanding(queries,discogsSource,recentDate=today,
                                onProgress={ rows -> first.observe(discogs,genre(discogs,tag,
                                    discogsShelves=discogsEditorialShelves(rows))) })
                            val denied=landing?.failure==DiscogsEditorialResult.Unauthorized ||
                                landing?.failure==DiscogsEditorialResult.Disabled
                            val rows=if(denied) emptyList() else landing?.releases.orEmpty()
                            val nativeShelves=discogsEditorialShelves(rows)
                            val (owner,shelves)=genre(discogs,tag,discogsShelves=nativeShelves)
                            Observation(if(denied || landing==null) "unavailable"
                                else if(landing.failure!=null) "partial" else "sampled",shelves,owner,rows.size,
                                nativeDiscogs=nativeShelves)
                        }
                    }
                }
            }
            report(name,provider,tag,sample ?: genreProgress,(System.nanoTime()-started)/1_000_000L,first.ms)
            if(hybrid) observeSupplement(provider,tag,sample,mbSource,popularity)
        }
        println("CATALOG_COMPOSED_SUMMARY|provider=$name|scenarios=${styles.size+1}")
    }
}
