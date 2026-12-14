package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.ui.amsStyleSongAlbumId
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Discovery only: measure exact track labels, never infer a genre from search ranking.
 * Artwork inventory logs field names and counts, not credentials or signed URLs. */
class AmsTrackGenreAndHeroLiveTest {
    private fun transport(): AppleMusicWebPolicyTransport {
        assumeTrue(System.getenv("AMS_TRACK_HERO_LIVE") == "1")
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.CATALOG_SEARCH,
            ProviderCapability.CHART_MOST_PLAYED)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(key,true,0)) },
        ))
        return AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport { gate })
    }

    /** Real application producer, not a raw search-count proxy. */
    @Test fun deathMetalNativeStyleLandingHasContent(): Unit = runBlocking {
        assumeTrue(System.getenv("AMS_STYLE_LANDING_LIVE") == "1")
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.CATALOG_SEARCH,
            ProviderCapability.CHART_MOST_PLAYED)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(key,true,0)) },
        ))
        val session = com.music.aria.ui.AppleMusicWebNativeCatalogSession({ gate }) { policy ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
                admission = RateLimitedProviderTransport { gate })),policy)
        }
        val tag="death metal"
        assertTrue(tag in amsEditorialStyleParents)
        val result=withTimeout(360_000) { session.genre(tag,"br",refresh=true) }
        val outcome=(result as? ProviderCallResult.Success)?.value
        val page=when(outcome) {
            is AppleMusicWebOutcome.Complete -> outcome.value
            is AppleMusicWebOutcome.Partial -> outcome.value
            else -> error("Native style landing unavailable: "+result.javaClass.simpleName)
        }
        val shelves=page.shelves
        shelves.forEach { println("AMS_STYLE_LANDING|tag=$tag|section=${it.title}|items=${it.items.size}") }
        val songs=shelves.flatMap { it.items }.mapNotNull { it.browseId }
            .filter { com.music.aria.ui.amsSongStorefront(it) == "br" }.distinct()
        val albums=shelves.flatMap { it.items }.mapNotNull { com.music.aria.ui.AppleMusicWebNativeRoute.parse(it.browseId) }
            .filter { it.storefront=="br" && it.kind==AppleMusicWebKind.ALBUM }.distinct()
        println("AMS_STYLE_LANDING|tag=$tag|songs=${songs.size}|albums=${albums.size}|sections=${shelves.size}")
        assertTrue("At least 6 verified songs on native style page",songs.size>=6)
        assertTrue("At least 6 verified albums on native style page",albums.size>=6)
        assertTrue("Native style page still lacks sections",shelves.size>=4)
        assertTrue("Native style page lacks recent releases",shelves.any {
            it.title in setOf("Lançamentos","Lançamentos das playlists","Lançamentos dos artistas") && it.items.isNotEmpty()
        })
        assertTrue("Native style page lacks artists",shelves.any {
            it.title in setOf("Artistas do estilo","Artistas das playlists") && it.items.isNotEmpty()
        })
    }

    /** Audit every selected style even after a failure; report evidence and timing
     * rather than stopping at the first sparse page. */
    @Test fun nativeStyleRichnessCorpus(): Unit = runBlocking {
        assumeTrue(System.getenv("AMS_STYLE_RICHNESS_LIVE") == "1")
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH,
            ProviderCapability.CHART_MOST_PLAYED)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(key,true,0)) }))
        val session=com.music.aria.ui.AppleMusicWebNativeCatalogSession({ gate }) { policy ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
                admission=RateLimitedProviderTransport { gate })),policy)
        }
        val aggregateOnly = System.getenv("ARIA_CATALOG_QUALITY_AGGREGATE_ONLY") == "1"
        if (!aggregateOnly) session.styleAudit = { println("AMS_STYLE_DISCOVERY|"+it) }
        session.styleQualityAudit = { println("AMS_STYLE_STAGE|"+it) }
        val tags=System.getenv("AMS_STYLE_RICHNESS_TAGS")?.split("|")?.filter { it.isNotBlank() }
            ?: amsEditorialStyleParents.keys.sorted()
        assertEquals("Baseline style count changed",40,amsEditorialBaselineStyleParents.size)
        assertTrue(amsEditorialBaselineStyleParents.keys.intersect(amsEditorialExpandedStyleParents.keys).isEmpty())
        assertEquals(amsEditorialBaselineStyleParents.size+amsEditorialExpandedStyleParents.size,amsEditorialStyleParents.size)
        assertTrue(tags.isNotEmpty() && tags.distinct().size==tags.size && tags.all { it in amsEditorialStyleParents })
        if (System.getenv("AMS_STYLE_RICHNESS_TAGS").isNullOrBlank())
            assertEquals(amsEditorialStyleParents.keys,tags.toSet())
        val gaps=mutableListOf<String>()
        val observedIds=linkedMapOf<String,Set<String>>()
        for (tag in tags) {
            val start=System.nanoTime()
            var attempts=0
            val result=try { withTimeout(150_000) {
                attempts++
                val first=session.genre(tag,"br",refresh=true)
                val firstOutcome=(first as? ProviderCallResult.Success)?.value
                if (firstOutcome is AppleMusicWebOutcome.Partial) {
                    // A second complete generation may recover an interrupted
                    // upstream read. Never merge the two or upgrade a partial
                    // result merely because its coverage already meets target.
                    println("AMS_STYLE_RETRY|tag=$tag|reason=${firstOutcome.reason}")
                    attempts++
                    session.genre(tag,"br",refresh=true)
                } else first
            } } catch (timeout:kotlinx.coroutines.TimeoutCancellationException) {
                    val elapsed=(System.nanoTime()-start)/1_000_000
                    println("AMS_STYLE_RICHNESS|tag=$tag|status=timeout|read=unavailable|attempts=$attempts|ms=$elapsed")
                    gaps += tag; continue
                }
            val outcome=(result as? ProviderCallResult.Success)?.value
            val page=when(outcome) {
                is AppleMusicWebOutcome.Complete -> outcome.value
                is AppleMusicWebOutcome.Partial -> outcome.value
                else -> null
            }
            val source = page?.shelves.orEmpty().map { shelf ->
                shelf.copy(items=shelf.items.filterNot { it.browseId in page?.rejectedIds.orEmpty() })
            }.filter { it.items.isNotEmpty() }
            val display = com.music.aria.ui.projectCanonicalGenreDisplay(
                tag=tag, genrePlaylists=emptyList(), playlistHeading="Playlists",
                appleByTag=emptyMap(), musicBrainzRows=com.music.aria.data.model.UiState.Loading,
                ordered=listOf(key), releasesHeading="Lançamentos",
                amsByTag=mapOf(tag to com.music.aria.data.model.UiState.Success(source)),
            )
            val shelves=(display.state as? com.music.aria.data.model.UiState.Success)?.data.orEmpty()
            val cards=shelves.flatMap { it.items }
            val quality=measureCatalogSurface(shelves,::amsQualityKind)
            val elapsed=(System.nanoTime()-start)/1_000_000
            val passed=outcome is AppleMusicWebOutcome.Complete &&
                display.editorialProvider == key && quality.meetsStyleTarget
            val readState=when(outcome) {
                is AppleMusicWebOutcome.Complete -> "complete"
                is AppleMusicWebOutcome.Partial -> "partial"
                else -> "unavailable"
            }
            if (!aggregateOnly) shelves.forEach { shelf ->
                println("AMS_STYLE_RICHNESS|tag=$tag|section=${shelf.title}|items=${shelf.items.size}")
                println("AMS_STYLE_IDS|tag=$tag|section=${shelf.title}|ids=${shelf.items.mapNotNull { it.browseId }.joinToString(",")}")
            }
            observedIds[tag]=cards.mapNotNull { it.browseId }.toSet()
            println("AMS_STYLE_RICHNESS|tag=$tag|status=${if(passed) "rich" else "sparse"}|read=$readState|attempts=$attempts|sourceSections=${source.size}|${quality.summary()}|ms=$elapsed")
            if(!passed) gaps += tag
        }
        for ((index,entry) in observedIds.entries.withIndex()) {
            if (entry.value.isEmpty()) continue
            for (other in observedIds.entries.drop(index+1)) {
                val union=(entry.value+other.value).size
                val overlap=entry.value.intersect(other.value).size
                if (union>0 && overlap*100>=union*50)
                    println("AMS_STYLE_OVERLAP|first=${entry.key}|second=${other.key}|shared=$overlap|union=$union")
            }
        }
        println("AMS_STYLE_RICHNESS|summary|styles=${tags.size}|passed=${tags.size-gaps.size}|gaps=${gaps.joinToString(",")}")
        assertTrue("Sparse style pages: "+gaps.joinToString(),gaps.isEmpty())
    }

    /** Route readiness is not live coverage. Inventory every canonical route
     * without spending a network request, including the newly added shortcuts. */
    @Test fun editorialRouteReadinessInventory() {
        val categories = com.music.aria.ui.canonicalAllExploreGenres
        assertEquals(categories.size, categories.map { it.tag }.distinct().size)
        val supported = categories.count { com.music.aria.ui.appleMusicWebGenreSupported(it.tag) }
        categories.forEach { genre ->
            val mode = when {
                genre.tag in amsEditorialStyleParents -> "style"
                com.music.aria.ui.appleMusicWebGenreSupported(genre.tag) -> "curator"
                else -> "not_configured"
            }
            println("AMS_EDITORIAL_ROUTE|tag=${genre.tag}|mode=$mode")
        }
        println("AMS_EDITORIAL_ROUTE|summary|total=${categories.size}|configured=$supported|notConfigured=${categories.size-supported}")
    }

    private fun editorialCoverageStatus(
        role: String, read: String, admitted: Boolean, meetsStyleTarget: Boolean,
    ): String = when {
        read == "partial" -> "partial"
        read != "complete" -> "unavailable"
        !admitted -> "not_admitted"
        role == "style" && meetsStyleTarget -> "rich"
        role == "style" -> "below_target"
        else -> "observed"
    }

    @Test fun primaryCuratorsAreNotJudgedByTheSubgenreTarget() {
        assertEquals("observed", editorialCoverageStatus("curator","complete",true,false))
        assertEquals("rich", editorialCoverageStatus("style","complete",true,true))
        assertEquals("below_target", editorialCoverageStatus("style","complete",true,false))
        assertEquals("partial", editorialCoverageStatus("style","partial",true,true))
        assertEquals("not_admitted", editorialCoverageStatus("style","complete",false,true))
    }

    /** Bounded explicit batches. Unsupported, failed, partial and complete
     * routes have distinct outcomes; only a real landing supplies counts. */
    @Test fun editorialCoverageBatch(): Unit = runBlocking {
        assumeTrue(System.getenv("AMS_EDITORIAL_AUDIT_LIVE") == "1")
        val tags = requireNotNull(System.getenv("AMS_EDITORIAL_AUDIT_TAGS"))
            .split("|").map(String::trim).filter(String::isNotEmpty)
        require(tags.size in 1..8 && tags.distinct().size == tags.size)
        val known = com.music.aria.ui.canonicalAllExploreGenres.map { it.tag }.toSet()
        require(tags.all { it in known })
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.CATALOG_SEARCH,
            ProviderCapability.CHART_MOST_PLAYED)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(key,true,0)) }))
        val session = com.music.aria.ui.AppleMusicWebNativeCatalogSession({ gate }) { policy ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
                admission = RateLimitedProviderTransport { gate })),policy)
        }
        // Aggregate-only stage diagnostics. Attempt labels keep a recovered
        // second generation separate from the original partial snapshot.
        var attempt = 1
        session.styleQualityAudit = { println("AMS_STYLE_STAGE|attempt=$attempt|$it") }
        session.styleAudit = { observation ->
            if (observation.startsWith("playlist-rejected") ||
                observation.startsWith("playlist-admitted")) {
                println("AMS_STYLE_PLAYLIST|attempt=$attempt|" +
                    observation.replace(Regex("\\bid=[^ |]+"), "id=redacted"))
            }
        }
        for (tag in tags) {
            if (!com.music.aria.ui.appleMusicWebGenreSupported(tag)) {
                println("AMS_EDITORIAL_AUDIT|tag=$tag|read=not_configured|coverage=unknown")
                continue
            }
            val start = System.nanoTime()
            var result = kotlinx.coroutines.withTimeoutOrNull(150_000L) {
                session.genre(tag,"br",refresh=true)
            }
            var attempts = 1
            val firstOutcome = (result as? ProviderCallResult.Success)?.value
            if (firstOutcome is AppleMusicWebOutcome.Partial &&
                System.getenv("AMS_EDITORIAL_AUDIT_RETRY_PARTIAL") == "1") {
                attempts = 2
                attempt = 2
                val retry = kotlinx.coroutines.withTimeoutOrNull(150_000L) {
                    session.genre(tag,"br",refresh=true)
                }
                val retryOutcome = (retry as? ProviderCallResult.Success)?.value
                if (retryOutcome is AppleMusicWebOutcome.Complete) {
                    result = retry
                    println("AMS_EDITORIAL_RETRY|tag=$tag|status=recovered|attempts=2")
                } else {
                    val retryStatus = when {
                        retry == null -> "timeout"
                        retry is ProviderCallResult.Denied -> "denied"
                        retry is ProviderCallResult.Stale -> "stale"
                        retry is ProviderCallResult.Failed -> "failed"
                        retryOutcome is AppleMusicWebOutcome.Partial -> "partial"
                        else -> "unavailable"
                    }
                    println("AMS_EDITORIAL_RETRY|tag=$tag|status=$retryStatus|attempts=2")
                }
                attempt = 1
            }
            val outcome = (result as? ProviderCallResult.Success)?.value
            val page = when (outcome) {
                is AppleMusicWebOutcome.Complete -> outcome.value
                is AppleMusicWebOutcome.Partial -> outcome.value
                else -> null
            }
            val elapsed = (System.nanoTime()-start)/1_000_000
            if (page == null) {
                val read = if (result == null) "timeout" else when (result) {
                    ProviderCallResult.Denied -> "denied"
                    ProviderCallResult.Stale -> "stale"
                    is ProviderCallResult.Failed -> "failed"
                    else -> "unavailable"
                }
                println("AMS_EDITORIAL_AUDIT|tag=$tag|read=$read|coverage=unknown|ms=$elapsed")
                continue
            }
            val source = page.shelves.map { shelf ->
                shelf.copy(items=shelf.items.filterNot { it.browseId in page.rejectedIds })
            }.filter { it.items.isNotEmpty() }
            val display = com.music.aria.ui.projectCanonicalGenreDisplay(
                tag=tag, genrePlaylists=emptyList(), playlistHeading="Playlists",
                appleByTag=emptyMap(), musicBrainzRows=com.music.aria.data.model.UiState.Loading,
                ordered=listOf(key), releasesHeading="Lançamentos",
                amsByTag=mapOf(tag to com.music.aria.data.model.UiState.Success(source)),
            )
            val shelves = (display.state as? com.music.aria.data.model.UiState.Success)?.data.orEmpty()
            val quality = measureCatalogSurface(shelves,::amsQualityKind)
            val read = if (outcome is AppleMusicWebOutcome.Complete) "complete" else "partial"
            val role = if (com.music.aria.ui.canonicalExploreSubgenres.any { it.tag == tag }) "style" else "curator"
            val status = editorialCoverageStatus(
                role=role, read=read, admitted=display.editorialProvider==key,
                meetsStyleTarget=quality.meetsStyleTarget,
            )
            println("AMS_EDITORIAL_AUDIT|tag=$tag|role=$role|read=$read|status=$status|admitted=${display.editorialProvider==key}|attempts=$attempts|sourceSections=${source.size}|${quality.summary()}|ms=$elapsed")
            // Aggregate exact native route overlaps by section and semantic role.
            // Distinct evidence roles can overlap legitimately; measure before
            // removing any card. Do not emit native IDs or artwork URLs.
            val routeSets = shelves.map { shelf ->
                shelf.items.mapNotNull { card ->
                    card.browseId?.takeIf { amsQualityKind(card) != null }
                }.toSet()
            }
            for ((index, shelf) in shelves.withIndex()) {
                val identified = shelf.items.count { it.browseId != null && amsQualityKind(it) != null }
                val distinct = routeSets[index].size
                println("AMS_EDITORIAL_SECTION|tag=$tag|index=$index|heading=${shelf.title}|role=${shelf.catalogRole}|identified=$identified|distinct=$distinct|withinDuplicates=${identified-distinct}")
            }
            for ((first, second, shared) in editorialSectionOverlaps(routeSets)) {
                println("AMS_EDITORIAL_OVERLAP|tag=$tag|first=$first|firstHeading=${shelves[first].title}|firstRole=${shelves[first].catalogRole}|second=$second|secondHeading=${shelves[second].title}|secondRole=${shelves[second].catalogRole}|shared=$shared|union=${(routeSets[first]+routeSets[second]).size}")
            }
        }
        println("AMS_EDITORIAL_AUDIT|summary|requested=${tags.size}")
    }


    private fun editorialSectionOverlaps(routes: List<Set<String>>): List<Triple<Int, Int, Int>> =
        routes.flatMapIndexed { first, ids ->
            ((first + 1) until routes.size).mapNotNull { second ->
                val shared = ids.intersect(routes[second]).size
                if (shared == 0) null else Triple(first, second, shared)
            }
        }

    @Test fun editorialOverlapAuditUsesDistinctExactRoutesAndStablePairs() {
        val routes = listOf(setOf("album:1", "album:2"), setOf("album:2", "song:1"),
            emptySet(), setOf("album:2", "song:1", "album:3"), setOf("artist:2"))
        assertEquals(listOf(Triple(0, 1, 1), Triple(0, 3, 1), Triple(1, 3, 2)),
            editorialSectionOverlaps(routes))
        assertTrue(editorialSectionOverlaps(emptyList()).isEmpty())
    }

    private fun amsQualityKind(card: com.music.aria.data.model.ShelfItem): CatalogQualityKind? {
        if (com.music.aria.ui.amsSongStorefront(card.browseId) == "br" &&
            com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(card.appleStoreUrl,card.browseId) != null)
            return CatalogQualityKind.SONG
        val route = com.music.aria.ui.AppleMusicWebNativeRoute.parse(card.browseId)
            ?.takeIf { it.storefront == "br" } ?: return null
        return when (route.kind) {
            AppleMusicWebKind.ALBUM -> CatalogQualityKind.ALBUM
            AppleMusicWebKind.ARTIST -> CatalogQualityKind.ARTIST
            AppleMusicWebKind.PLAYLIST -> CatalogQualityKind.PLAYLIST
            else -> null
        }
    }

    /** A source-owned Home test; no personal or community signals invented. */
    @Test fun composedNativeHomeQuality(): Unit = runBlocking {
        assumeTrue(System.getenv("AMS_STYLE_RICHNESS_LIVE") == "1")
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.CATALOG_SEARCH,
            ProviderCapability.CHART_MOST_PLAYED)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(key,true,0)) }))
        val session = com.music.aria.ui.AppleMusicWebNativeCatalogSession({ gate }) { policy ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
                admission=RateLimitedProviderTransport { gate })),policy)
        }
        session.homeArtistAudit = { println("AMS_HOME_ARTISTS|$it") }
        val start = System.nanoTime()
        // A timeout is still an observed unavailable scenario. Emit its
        // zero coverage and elapsed time before the admission assertion fails.
        val result = kotlinx.coroutines.withTimeoutOrNull(180_000L) { session.home("br") }
        val outcome = (result as? ProviderCallResult.Success)?.value
        val page = when(outcome) {
            is AppleMusicWebOutcome.Complete -> outcome.value
            is AppleMusicWebOutcome.Partial -> outcome.value
            else -> null
        }
        val source = page?.shelves.orEmpty().map { shelf ->
            shelf.copy(items=shelf.items.filterNot { it.browseId in page?.rejectedIds.orEmpty() })
        }.filter { it.items.isNotEmpty() }
        val selected = com.music.aria.ui.projectCanonicalHomeEditorial(
            canonicalHomeShelves=emptyList(), appleHomeReleases=com.music.aria.data.model.UiState.Loading,
            catalogEditorialOrder=listOf(key), canonicalWorldwideLoading=false,
            releasesHeading="Lançamentos", discoveryHeading="Descobrir",
            todayIsoDate=java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString(),
            amsEditorial=com.music.aria.data.model.UiState.Success(source),
        )
        val displayed = com.music.aria.ui.projectCanonicalHomeDisplay(emptyList(),selected,null)
        val quality = measureCatalogSurface(displayed,::amsQualityKind)
        val elapsed = (System.nanoTime()-start)/1_000_000
        val readState = if (result == null) "timeout" else when(outcome) {
            is AppleMusicWebOutcome.Complete -> "complete"
            is AppleMusicWebOutcome.Partial -> "partial"
            else -> "unavailable"
        }
        println("AMS_COMPOSED_HOME|read=$readState|admitted=${selected.admittedProvider==key}|sourceSections=${source.size}|${quality.summary()}|ms=$elapsed")
        assertEquals(key,selected.admittedProvider)
        assertTrue("Home must contain a verified native editorial landing",quality.distinctRoutes > 0)
    }

    @Test fun allRegisteredStylesFromSongMetadata(): Unit = runBlocking {
        val catalog = AppleMusicWebCatalog(transport())
        val styles = amsEditorialStyleParents.keys.toList()
        assertTrue(styles.isNotEmpty())
        val gaps = mutableListOf<String>()
        for (tag in styles) {
            val first = withTimeout(120_000) { catalog.search(AppleMusicWebKind.SONG,tag,"br",limit=25) }
            val second = first.nextCursor?.let { cursor ->
                withTimeout(120_000) { catalog.search(AppleMusicWebKind.SONG,tag,"br",page=2,limit=25,continuation=cursor) }
            }
            val songs = (first.items + second?.items.orEmpty()).distinctBy { it.scopedId }
            val exact = songs.filter { it.kind == AppleMusicWebKind.SONG && it.storefront == "br" &&
                it.genreNames.any { genre -> appleMusicWebGenreNameMatches(genre,tag) } }
            val ids = exact.mapNotNull { amsStyleSongAlbumId(it,"br") }.distinct()
            val albums = ids.chunked(25).flatMap { batch ->
                withTimeout(120_000) { catalog.linkedAlbumMetadata(batch,"br") }
            }.filter { it.kind == AppleMusicWebKind.ALBUM && it.storefront == "br" && it.id in ids }
                .distinctBy { it.id }
            val labels = songs.flatMap { it.genreNames }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(12)
            println("AMS_TRACK_GENRE|tag=$tag|songs=${songs.size}|exact=${exact.size}|links=${ids.size}|albums=${albums.size}|labels=${labels.joinToString { it.key + ":" + it.value }}")
            if (albums.size < 6) gaps += tag
        }
        println("AMS_TRACK_GENRE|scope=summary|styles=${styles.size}|gaps=${gaps.size}")
        assertTrue("Insufficient track-label coverage: " + gaps.joinToString(),gaps.isEmpty())
    }

    private fun inventory(raw: String, id: String, type: String, label: String) {
        val root = Json.parseToJsonElement(raw).jsonObject
        val data = root["data"]?.jsonArray?.singleOrNull()?.jsonObject
            ?: error("Missing exact editorial resource")
        assertEquals(id,data["id"]?.jsonPrimitive?.content)
        assertEquals(type,data["type"]?.jsonPrimitive?.content)
        val attr = data["attributes"]?.jsonObject ?: error("Missing attributes")
        val art = attr["editorialArtwork"]
        fun fields(value: JsonElement?, path: String): List<String> = when(value) {
            is JsonObject -> value.entries.flatMap { (key,child) -> fields(child,"$path.$key") }
            is JsonArray -> value.flatMap { fields(it,"$path[]") }
            is JsonPrimitive -> listOf(path)
            else -> emptyList()
        }
        val keys = fields(art,"editorialArtwork").distinct().sorted()
        println("AMS_HERO|scope=$label|attributes=${attr.keys.sorted().joinToString(",")}|editorialFields=${keys.joinToString(",")}")
    }

    @Test fun officialEditorialArtworkFields(): Unit = runBlocking {
        val transport = transport()
        // Public BR artist identity verified at music.apple.com/br/artist/illit/1734551937.
        val artistId = "1734551937"
        inventory(withTimeout(120_000) { transport.get(ProviderCapability.EDITORIAL_DISCOGRAPHY,
            "/v1/catalog/br/artists/$artistId",mapOf("extend" to "editorialArtwork")) },
            artistId,"artists","illit")
    }

    @Test fun officialPlaylistArtworkFields(): Unit = runBlocking {
        val transport = transport()
        val catalog = AppleMusicWebCatalog(transport)
        val chart = requireNotNull(resolveAppleMusicWebDailyChart(catalog.dailyChartDirectory(),"br"))
        inventory(withTimeout(120_000) { transport.get(ProviderCapability.EDITORIAL_DISCOGRAPHY,
            "/v1/catalog/br/playlists/${chart.id}",mapOf("include" to "tracks","extend" to "editorialArtwork")) },
            chart.id,"playlists","top100_br")
    }
    @Test fun nativeChartHeroReturnsActualImage(): Unit = runBlocking {
        val catalog = AppleMusicWebCatalog(transport())
        val ref = requireNotNull(resolveAppleMusicWebDailyChart(catalog.dailyChartDirectory(),"br"))
        val chart = (withTimeout(120_000) { catalog.dailyChart("br",ref) } as AppleMusicWebOutcome.Complete).value
        val url = requireNotNull(chart.playlist.editorialTallHeroUrl)
        val uri = java.net.URI(url)
        assertTrue(uri.scheme == "https" && uri.host.endsWith(".mzstatic.com"))
        val conn = uri.toURL().openConnection() as javax.net.ssl.HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            assertEquals(200,conn.responseCode)
            assertTrue(conn.contentType.orEmpty().startsWith("image/"))
            val bytes = conn.inputStream.use { it.readNBytes(12) }
            assertTrue(bytes.size >= 12 && (bytes[0].toInt() and 255) == 255 && (bytes[1].toInt() and 255) == 216)
            println("AMS_HERO|scope=native_top100_br|http=200|jpeg=true")
        } finally { conn.disconnect() }
    }

    @Test fun artistWebMotionEvidence(): Unit = runBlocking {
        assumeTrue(System.getenv("AMS_TRACK_HERO_LIVE") == "1")
        val response = withTimeout(60_000) {
            KtorAppleMusicWebExchange().get(AppleMusicWebHost.MUSIC,
                "/br/artist/illit/1734551937",emptyMap(),
                mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"),
                8_000_000)
        }
        assertEquals(200,response.status)
        val html = response.body
        val marker = html.indexOf("id=\"serialized-server-data\"")
        assertTrue("Missing artist hydration",marker >= 0)
        val start = html.indexOf('>',marker) + 1
        val end = html.indexOf("</script>",start)
        assertTrue(start > 0 && end > start)
        val payload = Json.parseToJsonElement(html.substring(start,end))
        fun header(value: JsonElement): JsonObject? = when(value) {
            is JsonObject -> if ("artistLogo" in value) value else value.values.firstNotNullOfOrNull(::header)
            is JsonArray -> value.firstNotNullOfOrNull(::header)
            else -> null
        }
        val artist = requireNotNull(header(payload))
        val dictionary = (artist["videoArtwork"] as? JsonObject)?.get("dictionary") as? JsonObject
        val keys = dictionary?.keys.orEmpty()
        val motion = (dictionary?.get("motionArtistSquare1x1") as? JsonObject)?.get("video") as? JsonPrimitive
        val uri = motion?.contentOrNull?.let { runCatching { java.net.URI(it) }.getOrNull() }
        val url = com.music.aria.data.canvas.appleEditorialMotionUrl(motion?.contentOrNull)
        val fields = (dictionary?.get("motionArtistSquare1x1") as? JsonObject)?.keys.orEmpty()
        println("AMS_HERO|scope=illit_web|motionKeys=${keys.sorted().joinToString(",")}|clipFields=${fields.sorted().joinToString(",")}|host=${uri?.host}|extension=${uri?.path?.substringAfterLast('.')}|nativeMotion=${url != null}")
        assertNotNull("No compatible official artist motion",url)
        val conn = java.net.URI(requireNotNull(url)).toURL().openConnection() as javax.net.ssl.HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            assertEquals(200,conn.responseCode)
            val prefix = conn.inputStream.use { it.readNBytes(128) }
            val hls = String(prefix,Charsets.UTF_8).trimStart().startsWith("#EXTM3U")
            val mp4 = prefix.size >= 8 && String(prefix.copyOfRange(4,8),Charsets.US_ASCII) == "ftyp"
            assertTrue("Invalid official motion response",hls || mp4)
            println("AMS_HERO|scope=illit_motion_bytes|http=200|hls=$hls|mp4=$mp4")
        } finally { conn.disconnect() }
    }

    private fun assertMotionBytes(url: String) {
        assertEquals(url,com.music.aria.data.canvas.appleEditorialMotionUrl(url))
        val conn = java.net.URI(url).toURL().openConnection() as javax.net.ssl.HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            assertEquals(200,conn.responseCode)
            val bytes = conn.inputStream.use { it.readNBytes(128) }
            val hls = String(bytes,Charsets.UTF_8).trimStart().startsWith("#EXTM3U")
            val mp4 = bytes.size >= 8 && String(bytes.copyOfRange(4,8),Charsets.US_ASCII) == "ftyp"
            assertTrue("Invalid editorial motion payload",hls || mp4)
        } finally { conn.disconnect() }
    }

    @Test fun exactAlbumMotionFromCatalog(): Unit = runBlocking {
        val catalog = AppleMusicWebCatalog(transport())
        val samples = listOf("SUPER REAL ME" to "ILLIT", "HIT ME HARD AND SOFT" to "Billie Eilish",
            "Midnights" to "Taylor Swift")
        var verified = 0
        for ((title,artist) in samples) {
            val hits = withTimeout(120_000) { catalog.search(AppleMusicWebKind.ALBUM,"$artist $title","br") }
            val exact = hits.items.filter { it.title.equals(title,true) && it.artistName.equals(artist,true) &&
                it.storefront == "br" && it.kind == AppleMusicWebKind.ALBUM }.distinctBy { it.id }.singleOrNull()
            if (exact == null) {
                println("AMS_HERO|scope=album|title=$title|exactIdentity=false")
                continue
            }
            val album = when(val outcome = withTimeout(120_000) { catalog.albumOutcome(exact.id,"br") }) {
                is AppleMusicWebOutcome.Complete -> outcome.value
                is AppleMusicWebOutcome.Partial -> outcome.value
                else -> continue
            }
            assertEquals(exact.scopedId,album.identity.scopedId)
            val url = album.identity.editorialMotionUrl
            if (url != null) {
                assertMotionBytes(url)
                verified++
            }
            println("AMS_HERO|scope=album|title=$title|id=${exact.id}|motion=${url != null}|tall=${album.identity.editorialTallHeroUrl != null}")
        }
        assertTrue("No exact album with valid editorial motion in sample",verified > 0)
    }

    @Test fun playlistMotionFieldInventory(): Unit = runBlocking {
        val transport = transport()
        val catalog = AppleMusicWebCatalog(transport)
        val chart = requireNotNull(resolveAppleMusicWebDailyChart(catalog.dailyChartDirectory(),"br"))
        val raw = withTimeout(120_000) { transport.get(ProviderCapability.EDITORIAL_DISCOGRAPHY,
            "/v1/catalog/br/playlists/${chart.id}",
            mapOf("include" to "tracks","extend" to "editorialArtwork,editorialVideo")) }
        val identity = Json.parseToJsonElement(raw).jsonObject["data"]?.jsonArray?.singleOrNull()?.jsonObject
            ?: error("Missing exact playlist")
        assertEquals(chart.id,identity["id"]?.jsonPrimitive?.content)
        assertEquals("playlists",identity["type"]?.jsonPrimitive?.content)
        val attr = identity["attributes"]?.jsonObject ?: error("Missing attributes")
        val video = attr["editorialVideo"] as? JsonObject
        println("AMS_HERO|scope=playlist_motion_api|id=${chart.id}|fields=${video?.keys.orEmpty().sorted().joinToString(",")}")
        val url = appleMusicWebAlbumMotion(video,true)?.first
        if (url != null) assertMotionBytes(url)
        println("AMS_HERO|scope=playlist_motion_api|motion=${url != null}")
    }

    @Test fun nativeChartMotionReachesSharedDetail(): Unit = runBlocking {
        val catalog = AppleMusicWebCatalog(transport())
        val ref = requireNotNull(resolveAppleMusicWebDailyChart(catalog.dailyChartDirectory(),"br"))
        val chart = (withTimeout(120_000) { catalog.dailyChart("br",ref) } as AppleMusicWebOutcome.Complete).value
        val identity = chart.playlist
        val detail = requireNotNull(com.music.aria.ui.screens.appleMusicWebAsSharedDetail(
            identity.scopedId,com.music.aria.ui.AppleMusicWebNativeDetail.Playlist(
                AppleMusicWebPlaylist(identity,chart.songs))))
        val url = requireNotNull(detail.releaseMotion?.url)
        assertMotionBytes(url)
        assertNotNull(detail.releaseHeroUrl)
        println("AMS_HERO|scope=chart_native_motion|id=${identity.id}|hero=true|motion=true")
    }

    @Test fun remainingStyleTaxonomyAndEditorialInventory(): Unit = runBlocking {
        val catalog = AppleMusicWebCatalog(transport())
        val tags = listOf("alternative rock","trap","ambient techno","drill","art pop",
            "progressive rock","boom bap","dark ambient","post-punk","post-rock","drone")
        val genres = withTimeout(120_000) { catalog.genres("br") }
        assertTrue(genres.isNotEmpty())
        for (tag in tags) {
            val exact = genres.filter { appleMusicWebGenreNameMatches(it.title,tag) }
            println("AMS_STYLE_DISCOVERY|tag=$tag|native=${exact.joinToString { it.id + ":" + it.title }}")
            for (query in amsStyleDiscoveryQueries(tag)) {
                val page = withTimeout(120_000) { catalog.search(AppleMusicWebKind.PLAYLIST,query,"br",limit=50) }
                val rows = page.items.filter { it.playlistType == "editorial" && it.storefront == "br" }
                println("AMS_STYLE_DISCOVERY|tag=$tag|query=$query|editorial=${rows.size}")
                for (row in rows.take(20)) {
                    println("AMS_STYLE_DISCOVERY|tag=$tag|id=${row.id}|title=${row.title}|credit=${row.artistName}|accepted=${amsVerifiedSearchedStylePlaylist(row,tag,"br")}")
                }
            }
        }
    }

    /** Public BR album pages are exact fixtures; identically titled editions
     * remain separate IDs. Distinguish absent data from an unsupported field
     * shape or a failed aggregate extension request. */
    @Test fun exactAlbumMotionFieldInventory(): Unit = runBlocking {
        val transport = transport()
        val catalog = AppleMusicWebCatalog(transport)
        val samples = listOf(
            Triple("1734500886","SUPER REAL ME - EP","ILLIT"),
            Triple("1645937249","Midnights","Taylor Swift"),
            Triple("1645937456","Midnights","Taylor Swift"),
            Triple("1739659134","HIT ME HARD AND SOFT","Billie Eilish"),
        )
        var verified = 0
        for ((id,title,artist) in samples) {
            val raw = withTimeout(120_000) {
                transport.get(ProviderCapability.EDITORIAL_DISCOGRAPHY,
                    "/v1/catalog/br/albums/$id",mapOf("extend" to "editorialVideo"))
            }
            val resource = Json.parseToJsonElement(raw).jsonObject["data"]?.jsonArray?.singleOrNull()?.jsonObject
                ?: error("Missing exact album $id")
            assertEquals(id,resource["id"]?.jsonPrimitive?.content)
            assertEquals("albums",resource["type"]?.jsonPrimitive?.content)
            val attr = resource["attributes"]?.jsonObject ?: error("Missing attributes")
            assertEquals(title,attr["name"]?.jsonPrimitive?.content)
            assertEquals(artist,attr["artistName"]?.jsonPrimitive?.content)
            val video = attr["editorialVideo"] as? JsonObject
            val fields = video?.entries.orEmpty().joinToString(",") { (key,value) ->
                key + ":" + (value as? JsonObject)?.keys.orEmpty().sorted().joinToString("+")
            }
            val direct = appleMusicWebAlbumMotion(video,false)?.first
            val album = when(val outcome = withTimeout(120_000) { catalog.albumOutcome(id,"br") }) {
                is AppleMusicWebOutcome.Complete -> outcome.value
                is AppleMusicWebOutcome.Partial -> outcome.value
                else -> error("Exact album unavailable $id")
            }
            assertEquals(id,album.identity.id)
            assertEquals("br",album.identity.storefront)
            val aggregate = album.identity.editorialMotionUrl
            if (direct != null) assertMotionBytes(direct)
            if (aggregate != null) assertMotionBytes(aggregate)
            if (direct != null || aggregate != null) verified++
            println("AMS_HERO|scope=album_inventory|id=$id|title=$title|fields=$fields|direct=${direct != null}|aggregate=${aggregate != null}|hero=${album.identity.editorialTallHeroUrl != null}")
        }
        println("AMS_HERO|scope=album_inventory_summary|verified=$verified|sample=${samples.size}")
        assertTrue("No exact BR album motion verified",verified > 0)
    }

    /** Diagnostic only. Search terms and textual mentions do not admit a style.
     * Exact US public examples are probes for BR availability, not runtime seeds.
     * A known negative (It Was Written) mentions an earlier boom-bap record. */
    @Test fun editorialStyleNotesAvailability(): Unit = runBlocking {
        val transport = transport()
        val catalog = AppleMusicWebCatalog(transport)
        val probes = mapOf(
            "art pop" to listOf("6773848999","1814969020"),
            "ambient techno" to listOf("1753966586","1679051624","1614357726"),
            "boom bap" to listOf("1485466984","505493917","1396290965","211507540","1724856762")
        )
        fun noteText(value: JsonElement?): String = when (value) {
            is JsonObject -> value.values.joinToString(" ") { noteText(it) }
            is JsonPrimitive -> if (value.isString) value.content else ""
            else -> ""
        }
        for ((tag, fixtures) in probes) {
            val search = withTimeout(120_000) {
                catalog.search(AppleMusicWebKind.ALBUM,tag,"br",limit=25)
            }
            val ids = (fixtures + search.items.filter { it.kind == AppleMusicWebKind.ALBUM &&
                it.storefront == "br" }.map { it.id }).distinct()
            val phrase = Regex(tag.split(" ").joinToString("[-\\\\s]+") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
            var returned = 0
            for (batch in ids.chunked(25)) {
                val raw = withTimeout(120_000) {
                    transport.get(ProviderCapability.EDITORIAL_DISCOGRAPHY,"/v1/catalog/br/albums",
                        mapOf("ids" to batch.joinToString(","),"extend" to "plainEditorialNotes"))
                }
                val root = Json.parseToJsonElement(raw).jsonObject
                assertFalse("Catalog error envelope", "errors" in root)
                val rows = root["data"]?.jsonArray ?: error("Missing album batch")
                val seen = hashSetOf<String>()
                for (entry in rows) {
                    val row = entry.jsonObject
                    val id = requireNotNull(row["id"]?.jsonPrimitive?.contentOrNull)
                    assertTrue(id in batch && seen.add(id))
                    assertEquals("albums",row["type"]?.jsonPrimitive?.content)
                    val attr = row["attributes"]?.jsonObject ?: error("Missing attributes")
                    val notes = noteText(attr["plainEditorialNotes"]) + " " + noteText(attr["editorialNotes"])
                    val labels = (attr["genreNames"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    val exact = labels.any { appleMusicWebGenreNameMatches(it,tag) }
                    println("AMS_STYLE_NOTES|tag=$tag|id=$id|fixture=${id in fixtures}|plain=${attr["plainEditorialNotes"] != null}|editorial=${attr["editorialNotes"] != null}|mention=${phrase.containsMatchIn(notes)}|exactLabel=$exact")
                    returned++
                }
                println("AMS_STYLE_NOTES|tag=$tag|requested=${batch.size}|returned=${rows.size}|missingFixtures=${fixtures.filter { it in batch && it !in seen }.joinToString(",")}")
            }
            assertTrue("No BR album rows for $tag",returned > 0)
        }
    }

    /** Compare materialized genre relationships against the album's own labels.
     * The fixed examples are diagnostic controls, never production candidates.
     * Search ranking, bare relationship IDs and parent labels are not evidence. */
    @Test fun structuredStyleRelationshipInventory(): Unit = runBlocking {
        val transport = transport()
        val catalog = AppleMusicWebCatalog(transport)
        val probes = linkedMapOf(
            "art pop" to listOf("6773848999","1814969020"),
            "ambient techno" to listOf("1753966586","1679051624","1614357726"),
            "boom bap" to listOf("1485466984","505493917","1396290965","211507540","1724856762"),
            "jazz fusion" to emptyList<String>()
        )
        val nativeGenres = withTimeout(120_000) { catalog.genres("br") }
        assertTrue(nativeGenres.isNotEmpty())
        val nativeById = nativeGenres.associateBy { it.id }
        for ((tag, fixtures) in probes) {
            val search = withTimeout(120_000) {
                catalog.search(AppleMusicWebKind.ALBUM,tag,"br",limit=25)
            }
            val ids = (fixtures + search.items.filter { it.kind == AppleMusicWebKind.ALBUM &&
                it.storefront == "br" }.map { it.id }).distinct().take(25)
            assertTrue(ids.isNotEmpty())
            val raw = withTimeout(120_000) {
                transport.get(ProviderCapability.EDITORIAL_DISCOGRAPHY,"/v1/catalog/br/albums",
                    mapOf("ids" to ids.joinToString(","),"include" to "genres"))
            }
            val root = Json.parseToJsonElement(raw).jsonObject
            assertFalse("Catalog error envelope", "errors" in root)
            val rows = root["data"]?.jsonArray ?: error("Missing album batch")
            assertTrue("No rows for $tag",rows.isNotEmpty())
            val seen = hashSetOf<String>()
            var exactAttributes = 0
            var exactRelationships = 0
            var additional = 0
            var unresolved = 0
            for (entry in rows) {
                val row = entry.jsonObject
                val id = requireNotNull(row["id"]?.jsonPrimitive?.contentOrNull)
                assertTrue(id in ids && seen.add(id))
                assertEquals("albums",row["type"]?.jsonPrimitive?.content)
                val attr = row["attributes"]?.jsonObject ?: error("Missing attributes")
                val labels = (attr["genreNames"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                val block = ((row["relationships"] as? JsonObject)?.get("genres") as? JsonObject)
                val links = (block?.get("data") as? JsonArray).orEmpty()
                val names = mutableListOf<String>()
                val linkedIds = hashSetOf<String>()
                for (link in links) {
                    val genre = link.jsonObject
                    val genreId = requireNotNull(genre["id"]?.jsonPrimitive?.contentOrNull)
                    assertTrue(genreId.matches(Regex("[0-9]{1,12}")) && linkedIds.add(genreId))
                    assertEquals("genres",genre["type"]?.jsonPrimitive?.content)
                    val name = (genre["attributes"] as? JsonObject)?.get("name")
                        ?.let { (it as? JsonPrimitive)?.contentOrNull }
                    if (name == null) unresolved++
                    else names += name
                }
                val attrExact = labels.any { appleMusicWebGenreNameMatches(it,tag) }
                val relExact = names.any { appleMusicWebGenreNameMatches(it,tag) }
                if (attrExact) exactAttributes++
                if (relExact) exactRelationships++
                if (relExact && !attrExact) additional++
                val taxonomyExact = linkedIds.any { genreId ->
                    nativeById[genreId]?.let { appleMusicWebGenreNameMatches(it.title,tag) } == true
                }
                println("AMS_STYLE_REL|tag=$tag|id=$id|fixture=${id in fixtures}|labels=${labels.joinToString(",")}|linked=${linkedIds.size}|materialized=${names.joinToString(",")}|attrExact=$attrExact|relExact=$relExact|taxonomyExact=$taxonomyExact")
            }
            println("AMS_STYLE_REL|tag=$tag|scope=batch|requested=${ids.size}|returned=${rows.size}|attrExact=$exactAttributes|relExact=$exactRelationships|additional=$additional|unresolved=$unresolved")
            // Compare exact detail on a bounded subset including the controls.
            for (id in (fixtures + ids.take(3)).distinct().filter { it in seen }.take(6)) {
                val detail = withTimeout(120_000) { catalog.albumGenres(id,"br") }
                assertTrue(detail.all { it.storefront == "br" })
                println("AMS_STYLE_REL|tag=$tag|scope=detail|id=$id|names=${detail.joinToString(",") { it.title }}|exact=${detail.any { appleMusicWebGenreNameMatches(it.title,tag) }}")
            }
        }
    }

    /** Diagnostic: an album's explicit track relationship may expose a
     * narrower genre than the album or the search preview. Never infer
     * membership from the search term, title or a broad parent label. */
    @Test fun albumTrackStyleEvidenceInventory(): Unit = runBlocking {
        val transport = transport()
        val catalog = AppleMusicWebCatalog(transport)
        val probes = linkedMapOf(
            "art pop" to listOf("6773848999","1814969020"),
            "ambient techno" to listOf("1753966586","1679051624","1614357726"),
            "boom bap" to listOf("1485466984","505493917","1396290965","211507540","1724856762"),
            "jazz fusion" to emptyList<String>()
        )
        for ((tag, controls) in probes) {
            val albums = withTimeout(120_000) {
                catalog.search(AppleMusicWebKind.ALBUM,tag,"br",limit=25)
            }.items
            val songs = withTimeout(120_000) {
                catalog.search(AppleMusicWebKind.SONG,tag,"br",limit=25)
            }.items
            val ids = (controls + com.music.aria.ui.amsStyleSupplementalAlbumIds(
                songs,albums,"br",emptySet())).distinct().take(25)
            assertTrue(ids.isNotEmpty())
            val searchEvidence = com.music.aria.ui.amsStyleTrackAlbumIds(songs,"br",tag).toSet()
            var returned = 0
            var linked = 0
            var extra = 0
            var exact = 0
            var unresolved = 0
            for (batch in ids.chunked(10)) {
                val body = withTimeout(120_000) {
                    transport.get(ProviderCapability.EDITORIAL_DISCOGRAPHY,"/v1/catalog/br/albums",
                        mapOf("ids" to batch.joinToString(","),"include" to "tracks"))
                }
                val root = Json.parseToJsonElement(body).jsonObject
                assertFalse("Catalog error envelope", "errors" in root)
                val rows = root["data"]?.jsonArray ?: error("Missing album batch")
                val seen = hashSetOf<String>()
                for (entry in rows) {
                    val row = entry.jsonObject
                    val id = requireNotNull(row["id"]?.jsonPrimitive?.contentOrNull)
                    assertTrue(id in batch && seen.add(id))
                    assertEquals("albums",row["type"]?.jsonPrimitive?.content)
                    val attr = row["attributes"]?.jsonObject ?: error("Missing album attributes")
                    val albumLabels = (attr["genreNames"] as? JsonArray).orEmpty()
                        .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    val albumExact = albumLabels.any { appleMusicWebGenreNameMatches(it,tag) }
                    val tracks = (row["relationships"] as? JsonObject)?.get("tracks") as? JsonObject
                    val trackRows = (tracks?.get("data") as? JsonArray).orEmpty()
                    if (trackRows.isNotEmpty()) linked++
                    var matches = 0
                    var contradictory = 0
                    val trackIds = hashSetOf<String>()
                    for (trackEntry in trackRows) {
                        val track = trackEntry.jsonObject
                        val trackId = requireNotNull(track["id"]?.jsonPrimitive?.contentOrNull)
                        if (track["type"]?.jsonPrimitive?.contentOrNull != "songs") continue
                        assertTrue(trackId.matches(Regex("[1-9][0-9]{0,11}")) && trackIds.add(trackId))
                        val fields = track["attributes"] as? JsonObject
                        if (fields == null) { unresolved++; continue }
                        val labels = (fields["genreNames"] as? JsonArray).orEmpty()
                            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        val song = AppleMusicWebItem(trackId,AppleMusicWebKind.SONG,"br",
                            fields["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            albumId=fields["albumId"]?.jsonPrimitive?.contentOrNull,
                            storeUrl=fields["url"]?.jsonPrimitive?.contentOrNull,
                            genreNames=labels)
                        val urlAlbum = amsStyleSongAlbumId(song,"br")
                        if ((song.albumId != null && song.albumId != id) ||
                            (urlAlbum != null && urlAlbum != id)) { contradictory++; continue }
                        if (labels.any { appleMusicWebGenreNameMatches(it,tag) }) matches++
                    }
                    if (matches > 0 && contradictory == 0) {
                        exact++
                        if (!albumExact && id !in searchEvidence) extra++
                    }
                    returned++
                    println("AMS_ALBUM_TRACK_STYLE|tag=$tag|id=$id|control=${id in controls}|albumExact=$albumExact|searchExact=${id in searchEvidence}|tracks=${trackRows.size}|exactTracks=$matches|conflicts=$contradictory|hasNext=${tracks?.get("next") != null}")
                }
            }
            assertTrue("No BR album rows for $tag",returned > 0)
            println("AMS_ALBUM_TRACK_STYLE|tag=$tag|scope=summary|requested=${ids.size}|returned=$returned|withTracks=$linked|exact=$exact|additional=$extra|unresolved=$unresolved")
        }
    }

}
