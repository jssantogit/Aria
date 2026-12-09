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
        val nativeDiscogs: List<HomeShelf> = emptyList())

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
    ): Pair<ProviderKey?,List<HomeShelf>> {
        val base = canonicalCuratedHomeShelves(emptyList(),rows,emptyList(),
            trendingRecordingMbids=emptyList(),releasesHeading="Lançamentos",
            picksHeading="Descobrir",trendingHeading="Em alta",todayIsoDate=date)
        val selection = projectCanonicalHomeEditorial(base,UiState.Success(appleResult),listOf(provider),
            false,"Lançamentos","Descobrir",date,musicBrainzRows=rows,
            discogsEditorial=UiState.Success(discogsShelves))
        return selection.admittedProvider to projectCanonicalHomeDisplay(base,selection,null,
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

    private fun report(name: String, provider: ProviderKey, surface: String, data: Observation?, elapsedMs: Long) {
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
            (if (provider==mb) "native_with_public_popularity" else "native_only") +
            "|styleTarget=${quality.meetsStyleTarget}|ms=$elapsedMs|${quality.summary()}")
    }

    private suspend fun observeMusicBrainzGenre(
        tag: String, source: MusicBrainzCatalogSearch, popularity: ListenBrainzPopularityClient,
        ordered: List<ProviderKey>,
    ): Observation {
        val historic=(source.searchReleaseGroupsForTag(tag,60) as? MusicBrainzCatalogSearchResult.Success)
            ?.page?.takeIf { canonicalGenreRawPageValid(it,0,60) }
        val recent=(source.searchRecentReleaseGroupsForTag(tag,today.minusDays(180).toString(),date,40)
            as? MusicBrainzCatalogSearchResult.Success)?.page?.takeIf { canonicalGenreRawPageValid(it,0,40) }
        val hits=(historic?.items.orEmpty()+recent?.items.orEmpty()).distinctBy {it.musicBrainzId}
        var rows=canonicalPublicGenreRows(hits,date)
        if(rows.isNotEmpty() && rows.none {canonicalEditorialReleaseType(it)=="Album"}) {
            val albums=(source.searchAlbumReleaseGroupsForTag(tag,24)
                as? MusicBrainzCatalogSearchResult.Success)?.page
            rows=canonicalPublicGenreRows(hits+albums?.items.orEmpty(),date)
        }
        val artistPage=(source.searchArtistsForTag(tag,18) as? MusicBrainzCatalogSearchResult.Success)?.page
            ?.takeIf { canonicalGenreRawPageValid(it,0,18) }
        val artists=artistPage?.items.orEmpty().map {CanonicalCatalogSearchRow(it.musicBrainzId,CanonicalSearchKind.ARTIST,
                it.name,it.disambiguation ?: it.country)}
        val recordingPage=(source.searchRecordingsForTag(tag,40) as? MusicBrainzCatalogSearchResult.Success)?.page
            ?.takeIf { canonicalGenreRawPageValid(it,0,40) }
        val recordings=recordingPage?.items.orEmpty().filter(::isCuratedMusicBrainzRecording).distinctBy {it.musicBrainzId}.map {
                CanonicalCatalogSearchRow(it.musicBrainzId,CanonicalSearchKind.RECORDING,it.title,it.artistDisplay)
            }
        val rank=if(recordings.isEmpty()) null else popularity.recordingPopularity(recordings.map {it.musicBrainzId})
            as? ListenBrainzPopularityFetchResult.Success
        val (owner,shelves)=genre(mb,tag,rows=rows,artists=CanonicalGenreArtistSnapshot(tag,artists),
            popular=rank?.let {CanonicalGenrePopularSnapshot(tag,recordings,it.observations)},
            ordered=ordered)
        return Observation(if(historic==null || recent==null || artistPage==null ||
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
                    CanonicalCatalogSearchRow(it.musicBrainzId,CanonicalSearchKind.RECORDING,it.title,it.artistDisplay)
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
        val homeSample=observe {
            when(provider) {
                mb -> {
                    val narrow=scanMusicBrainzRecentEditorial(mbSource,today.minusDays(30).toString(),date,maxPages=3)
                    val wide=if (canonicalPublicNeedsMoreEditorialRows(narrow.rows))
                        scanMusicBrainzRecentEditorial(mbSource,today.minusDays(90).toString(),date,maxPages=2) else null
                    val current=(narrow.rows+wide?.rows.orEmpty()).distinctBy {it.musicBrainzId}
                    val historic=if(canonicalPublicNeedsMoreEditorialRows(current))
                        scanMusicBrainzRecentEditorial(mbSource,today.minusDays(365).toString(),
                            today.minusDays(91).toString(),maxPages=1) else null
                    val initial=(current+historic?.rows.orEmpty()).distinctBy {it.musicBrainzId}
                    val interrupted=listOfNotNull(narrow,wide,historic).any {it.sourceFailure}
                    val supplemental=if (!interrupted) supplementMusicBrainzHomeGenres(mbSource,initial,date) else null
                    val rows=supplemental?.rows ?: initial
                    val (owner,shelves)=home(mb,rows=rows)
                    Observation(if(interrupted || supplemental?.sourceFailure==true) "partial" else "sampled",
                        shelves,owner,rows.size)
                }
                apple -> {
                    var pool=emptyList<ItunesEditorialRelease>()
                    val result=AppleNativeHomeDiscovery(AppleNativeHomeGenreSource {tag, market ->
                        appleSource.discoverNative(tag,market)
                    }).discover("br",date,onVerifiedPool={pool=it})
                    val rows=(result as? AppleEditorialLoad.Success)?.releases.orEmpty()
                    val (owner,shelves)=home(apple,appleResult=rows,applePool=pool)
                    Observation(if(result is AppleEditorialLoad.Failure) "unavailable"
                        else if(appleEditorialProbeInterrupted(result)) "partial" else "sampled",shelves,owner,pool.size)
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
                            val result=discogsSource.discoverDistinct(query,
                                discogsMultiStylePageBudget(known.size,later,10).coerceAtMost(2),known,
                                landingBudget=acquisition,laterPredicates=later)
                            if(result is DiscogsEditorialResult.Verified) rows+=result.releases
                            val failure=if(result is DiscogsEditorialResult.Verified) result.interruption else result
                            if(failure!=null) interrupted=true
                            if(failure==DiscogsEditorialResult.Unauthorized || failure==DiscogsEditorialResult.Disabled) {
                                rows.clear();break
                            }
                            if(failure is DiscogsEditorialResult.Throttled) break
                        }
                        val (owner,shelves)=home(discogs,discogsShelves=discogsEditorialShelves(rows,home=true))
                        Observation(if(interrupted) "partial" else "sampled",shelves,owner,rows.size)
                    }
                }
            }
        }
        report(name,provider,"home",homeSample,(System.nanoTime()-homeStart)/1_000_000L)
        for(tag in styles) {
            val started=System.nanoTime()
            val sample=observe {
                when(provider) {
                    mb -> observeMusicBrainzGenre(tag,mbSource,popularity,listOf(mb))
                    apple -> {
                        if(!AppleExploreGenrePolicy.supports(tag)) Observation("no_source_mapping") else {
                            val result=appleSource.discoverNative(tag,"br",expandSparseCapacity=true)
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
                            val landing=scanDiscogsGenreLanding(queries,discogsSource,recentDate=today)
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
            report(name,provider,tag,sample,(System.nanoTime()-started)/1_000_000L)
            if(hybrid) observeSupplement(provider,tag,sample,mbSource,popularity)
        }
        println("CATALOG_COMPOSED_SUMMARY|provider=$name|scenarios=${styles.size+1}")
    }
}
