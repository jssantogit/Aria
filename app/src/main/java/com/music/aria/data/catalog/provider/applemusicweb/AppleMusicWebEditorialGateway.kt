package com.music.aria.data.catalog.provider.applemusicweb

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCallResult
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderQueryExecutor
import java.util.Locale

/**
 * Public Apple Music Web editorial read boundary. Its data cannot be silently
 * substituted for the independent iTunes commercial catalog or a MusicBrainz
 * identity, and cannot be converted into a playable MediaAsset.
 *
 * Canonical callers receive an exact source/capability/storefront provenance
 * plus an explicit completeness outcome. No UI or Room models are constructed.
 */
internal data class AppleMusicWebEditorialResult<T>(
    val provider: ProviderKey,
    val capability: ProviderCapability,
    val storefront: String,
    val outcome: AppleMusicWebOutcome<T>,
)

/**
 * Two admission boundaries are intentional:
 * - the ProviderQueryExecutor owns the *whole* read, including transformations,
 *   ensuring mid-flight revocation cannot publish stale results;
 * - the AppleMusicWebPolicyTransport owns each physical HTTP dispatch.
 *
 * The production inventory still marks this provider BLOCKED; only explicitly
 * authorized test gates can exercise it before integration/readiness review.
 */
internal class AppleMusicWebEditorialGateway(
    private val catalog: AppleMusicWebCatalog,
    gate: ProviderPolicyGate,
    private val landingCache: AppleMusicWebLandingCache? = null,
) {
    private val executor = ProviderQueryExecutor(gate)
    private val key = BuiltInProviderKeys.APPLE_MUSIC_WEB

    private fun market(raw: String): String =
        raw.lowercase(Locale.ROOT).also {
            require(Regex("[a-z]{2}").matches(it)) { "Invalid Apple storefront" }
        }

    private fun validateItems(
        actual: List<AppleMusicWebItem>,
        storefront: String,
        allowedKinds: Set<AppleMusicWebKind>,
    ) {
        val seen = HashSet<String>()
        actual.forEach { item ->
            if (item.storefront != storefront || item.kind !in allowedKinds ||
                item.id.isBlank() || !seen.add(item.scopedId)
            ) throw AppleMusicWebProtocolException("Wrong, duplicated or foreign Apple resource")
        }
    }

    private suspend fun <T> guarded(
        capability: ProviderCapability,
        country: String,
        operation: suspend (storefront: String) -> AppleMusicWebOutcome<T>,
    ): ProviderCallResult<AppleMusicWebEditorialResult<T>> =
        executor.execute(capability, key) {
            val storefront = market(country)
            AppleMusicWebEditorialResult(
                provider = key,
                capability = capability,
                storefront = storefront,
                outcome = operation(storefront),
            )
        }

    /**
     * A complete *page* is not a claim that the whole search collection is
     * complete. Page.hasMore remains authoritative for pagination.
     */
    suspend fun search(
        kind: AppleMusicWebKind,
        query: String,
        country: String,
        page: Int = 1,
        limit: Int = 25,
        continuation: String? = null,
    ): ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebPage>> =
        guarded(ProviderCapability.CATALOG_SEARCH, country) { storefront ->
            val result = catalog.search(kind, query, storefront, page, limit, continuation)
            validateItems(result.items, storefront, setOf(kind))
            AppleMusicWebOutcome.Complete(result)
        }

    suspend fun genres(country: String): ProviderCallResult<AppleMusicWebEditorialResult<List<AppleMusicWebGenre>>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            AppleMusicWebOutcome.Complete(catalog.genres(storefront))
        }

    suspend fun albumGenres(id: String, country: String):
        ProviderCallResult<AppleMusicWebEditorialResult<List<AppleMusicWebGenre>>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            AppleMusicWebOutcome.Complete(catalog.albumGenres(id, storefront))
        }

    suspend fun browseRooms(country: String, genreId: String? = null):
        ProviderCallResult<AppleMusicWebEditorialResult<List<AppleMusicWebRoomRef>>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            AppleMusicWebOutcome.Complete(catalog.browseRooms(storefront, genreId))
        }

    suspend fun searchAppleCurators(query: String, country: String):
        ProviderCallResult<AppleMusicWebEditorialResult<List<AppleMusicWebCuratorRef>>> =
        guarded(ProviderCapability.CATALOG_SEARCH, country) { storefront ->
            AppleMusicWebOutcome.Complete(catalog.searchAppleCurators(query, storefront))
        }

    suspend fun appleCurator(id: String, country: String):
        ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebCurator>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            catalog.appleCurator(id, storefront)
        }

    /** Reusable bounded editorial landing, not just a live-test projection.
     * Search nominations use the independent search capability; exact public
     * references can be resolved with editorial permission alone. All room
     * reads and the final aggregate remain under one editorial ticket.
     */
    suspend fun curatedGenreLanding(tag: String, country: String, refresh: Boolean = false):
        ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebCuratorLanding>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            require(amsSupportsEditorialTag(tag)) { "Unknown AMS genre" }
            val cacheFields = com.music.aria.ui.CatalogDecisionTrace.currentFields()
            fun observeCache(reason: String) {
                if (cacheFields.isNotEmpty()) com.music.aria.ui.CatalogDecisionTrace.recordAggregate(
                    cacheFields + mapOf("catalogProvider" to "ams", "operation" to "curator_cache",
                        "stage" to "cache", "reason" to reason),
                )
            }
            if (!refresh) landingCache?.read(storefront, tag)?.let {
                observeCache("hit")
                return@guarded AppleMusicWebOutcome.Complete(it)
            }
            observeCache(if (refresh) "forced_refresh" else if (landingCache == null) "unconfigured" else "miss")
            val candidates = mutableListOf<AppleMusicWebCuratorRef>()
            var searchReads = 0
            var nominated: AppleMusicWebCuratorRef? = null
            var searchReason = "not_attempted"
            for (query in appleMusicWebCuratorQueries(tag)) {
                searchReads++
                when (val read = searchAppleCurators(query, storefront)) {
                    is ProviderCallResult.Success -> {
                        val rows = (read.value.outcome as? AppleMusicWebOutcome.Complete)?.value
                            ?: break
                        searchReason = "success"
                        candidates += rows
                        nominated = resolveAppleMusicWebGenreCurator(candidates, storefront, tag)
                        if (nominated != null) break
                    }
                    ProviderCallResult.Denied -> { searchReason = "denied"; break }
                    ProviderCallResult.Stale -> { searchReason = "stale"; break }
                    is ProviderCallResult.Failed -> {
                        val cause = read.cause
                        if (cause is AppleMusicWebHttpException && cause.status in setOf(401,403,429))
                            throw cause
                        searchReason = "failed"
                        break
                    }
                }
            }
            val publicId = appleMusicWebPublicCuratorReference(storefront, tag)
            val parentId = amsEditorialStyleParents[tag]?.let { appleMusicWebPublicCuratorReference(storefront,it) }
            val id = nominated?.id ?: publicId ?: parentId
                ?: return@guarded AppleMusicWebOutcome.Unavailable("No verified curator nomination")
            val provenance = if (nominated != null) "search" else "public_reference"
            val curator = (catalog.appleCurator(id, storefront) as? AppleMusicWebOutcome.Complete)?.value
                ?: return@guarded AppleMusicWebOutcome.Unavailable("Curator grouping unavailable")
            if (curator.identity.id != id || !appleMusicWebCuratorMatches(curator.identity, storefront, tag))
                return@guarded AppleMusicWebOutcome.Unavailable("Unverified curator identity")
            val shared = appleMusicWebCuratorIsSharedForTag(curator.identity, tag)
            val releaseRooms = curator.rooms.filter(::isAppleMusicWebCuratorReleaseRoom)
            val all = linkedSetOf<String>()
            val accepted = linkedMapOf<String, AppleMusicWebCuratedAlbum>()
            val rejected = linkedSetOf<String>()
            val rejectedReasonById = linkedMapOf<String, AppleMusicWebCuratedAlbumRejectionReason>()
            var sourceRows = 0
            var parsedRows = 0
            var reads = 0
            var parsedPages = 0
            var failures = 0
            var httpFailures = 0
            var ioFailures = 0
            var unresolvedFailures = 0
            var protocolFailures = 0
            var pagesWithYield = 0
            var pagesWithoutYield = 0
            var roomsWithYield = 0
            var roomsRead = 0
            var newAlbumsTotal = 0
            var bounded = releaseRooms.size > 3
            var deferredRooms = (releaseRooms.size - 3).coerceAtLeast(0)
            val continuations = mutableListOf<AppleMusicWebRoomContinuation>()
            val pageBudget = if (tag == "soul" && shared) 5 else if (shared) 3 else 1

            fun roomTraceAttributes(
                room: AppleMusicWebRoomRef, roomIndex: Int, pageIndex: Int,
                values: Map<String, String> = emptyMap(),
                cursor: String? = null, nextCursor: String? = null,
            ): Map<String, String> = linkedMapOf(
                "count_room_index" to roomIndex.toString(),
                "count_page_index" to pageIndex.toString(),
            ).apply {
                putAll(values)
                if (com.music.aria.ui.CatalogDecisionTrace.observationEpoch().detailed) {
                    put("roomRef", com.music.aria.ui.CatalogDecisionTrace.scopeRef(room.id))
                    cursor?.let { put("cursorRef",com.music.aria.ui.CatalogDecisionTrace.scopeRef(it)) }
                    nextCursor?.let { put("nextCursorRef",com.music.aria.ui.CatalogDecisionTrace.scopeRef(it)) }
                }
            }

            fun traceRoomPage(
                room: AppleMusicWebRoomRef, roomIndex: Int, pageIndex: Int,
                reason: String, values: Map<String, String> = emptyMap(),
                cursor: String? = null, nextCursor: String? = null,
            ) {
                com.music.aria.ui.CatalogDecisionTrace.observeCurrent(
                    "ams_curator_page", reason,
                    roomTraceAttributes(room,roomIndex,pageIndex,values,cursor,nextCursor),
                )
            }

            for ((roomIndex, room) in releaseRooms.take(3).withIndex()) {
                roomsRead++
                if (room.curatorId != id || room.storefront != storefront || room.genreId != null) {
                    failures++
                    protocolFailures++
                    traceRoomPage(room,roomIndex,0,"room_identity_rejected",mapOf(
                        "count_curator_match" to (room.curatorId == id).toString(),
                        "count_storefront_match" to (room.storefront == storefront).toString(),
                        "count_genre_scoped" to (room.genreId != null).toString(),
                    ))
                    throw AppleMusicWebProtocolException("Foreign curator room")
                }
                var cursor: String? = null
                val visited = hashSetOf<String>()
                var consecutiveEmpty = 0
                var roomYielded = false
                for (index in 1..pageBudget) {
                    reads++
                    val page = try {
                        catalog.roomContents(room, AppleMusicWebKind.ALBUM, cursor = cursor)
                    } catch (failure: AppleMusicWebHttpException) {
                        failures++
                        httpFailures++
                        traceRoomPage(room,roomIndex,index,when(failure.status) {
                            401,403 -> "authorization_denied"
                            429 -> "rate_limited"
                            else -> "http_failure"
                        },mapOf("count_http_status" to failure.status.toString()),cursor=cursor)
                        if (failure.status in setOf(401,403,429)) throw failure
                        break
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        traceRoomPage(room,roomIndex,index,"cancelled",cursor=cursor)
                        throw cancelled
                    } catch (failure: java.io.IOException) {
                        failures++
                        ioFailures++
                        traceRoomPage(room,roomIndex,index,"transport_failure",cursor=cursor)
                        break
                    } catch (failure: AppleMusicWebProtocolException) {
                        failures++
                        protocolFailures++
                        traceRoomPage(room,roomIndex,index,"protocol_failure",cursor=cursor)
                        throw failure
                    } catch (failure: Exception) {
                        failures++
                        protocolFailures++
                        traceRoomPage(room,roomIndex,index,"unexpected_failure",cursor=cursor)
                        throw failure
                    }
                    try {
                        validateItems(page.items, storefront, setOf(AppleMusicWebKind.ALBUM))
                    } catch (failure: AppleMusicWebProtocolException) {
                        failures++
                        protocolFailures++
                        traceRoomPage(room,roomIndex,index,"protocol_rejected",mapOf(
                            "count_source_rows" to page.sourceRows.toString(),
                            "count_parsed_rows" to page.items.size.toString(),
                        ),cursor=cursor)
                        throw failure
                    }
                    sourceRows += page.sourceRows
                    parsedRows += page.items.size
                    parsedPages++
                    if (page.unresolvedReferences > 0) {
                        failures++
                        unresolvedFailures++
                        pagesWithoutYield++
                        traceRoomPage(room,roomIndex,index,"unresolved_references",mapOf(
                            "count_source_rows" to page.sourceRows.toString(),
                            "count_excluded_rows" to page.excludedRows.toString(),
                            "count_parsed_rows" to page.items.size.toString(),
                            "count_new_albums" to "0",
                            "count_yield_evaluated" to "false",
                            "count_unresolved_references" to page.unresolvedReferences.toString(),
                            "count_has_next" to (page.nextCursor != null).toString(),
                        ),cursor=cursor,nextCursor=page.nextCursor)
                        break
                    }
                    val before = accepted.size
                    var pageVerifiedRows = 0
                    var pageRejectedRows = 0
                    var pageDuplicateRows = 0
                    for (album in page.items) {
                        all += album.scopedId
                        val evidence = appleMusicWebCuratedAlbumEvidence(curator.identity, tag, album, room)
                        if (evidence == AppleMusicWebCuratedAlbumEvidence.REJECTED) {
                            pageRejectedRows++
                            rejected += album.scopedId
                            if (album.scopedId !in accepted) {
                                val reason = appleMusicWebCuratedAlbumRejection(curator.identity,tag,album,room)
                                    ?: AppleMusicWebCuratedAlbumRejectionReason.UNKNOWN
                                rejectedReasonById.putIfAbsent(album.scopedId,reason)
                            }
                            continue
                        }
                        pageVerifiedRows++
                        val previous = accepted[album.scopedId]
                        if (previous == null ||
                            (evidence == AppleMusicWebCuratedAlbumEvidence.EXACT_GENRE_LABEL &&
                                previous.evidence == AppleMusicWebCuratedAlbumEvidence.SOUL_COMBINED_LABEL)) {
                            if (previous == null) {
                                accepted[album.scopedId] = AppleMusicWebCuratedAlbum(album, evidence, room)
                            } else {
                                pageDuplicateRows++
                                accepted[album.scopedId] = AppleMusicWebCuratedAlbum(album, evidence, room)
                            }
                        } else {
                            pageDuplicateRows++
                        }
                        rejectedReasonById.remove(album.scopedId)
                    }
                    val novel = accepted.size - before
                    newAlbumsTotal += novel
                    if (novel > 0) {
                        pagesWithYield++
                        roomYielded = true
                    } else {
                        pagesWithoutYield++
                    }
                    consecutiveEmpty = if (novel == 0) consecutiveEmpty + 1 else 0
                    val next = page.nextCursor
                    traceRoomPage(room,roomIndex,index,
                        if (novel == 0) "no_new_verified_albums" else "verified_albums",
                        mapOf(
                            "count_source_rows" to page.sourceRows.toString(),
                            "count_excluded_rows" to page.excludedRows.toString(),
                            "count_parsed_rows" to page.items.size.toString(),
                            "count_verified_rows" to pageVerifiedRows.toString(),
                            "count_rejected_rows" to pageRejectedRows.toString(),
                            "count_duplicate_rows" to pageDuplicateRows.toString(),
                            "count_new_albums" to novel.toString(),
                            "count_consecutive_empty" to consecutiveEmpty.toString(),
                            "count_has_next" to (next != null).toString(),
                        ),cursor=cursor,nextCursor=next)
                    if (next == null) break
                    if (!visited.add(next)) {
                        failures++
                        protocolFailures++
                        traceRoomPage(room,roomIndex,index,"cyclic_cursor",mapOf(
                            "count_cursor_reused" to "1",
                            "count_consecutive_empty" to consecutiveEmpty.toString(),
                        ),cursor=cursor,nextCursor=next)
                        throw AppleMusicWebProtocolException("Cyclic curator room cursor")
                    }
                    val deferReason = when {
                        index == pageBudget -> "page_budget_reached"
                        shared && consecutiveEmpty >= 2 -> "sparse_room_deferred"
                        else -> null
                    }
                    if (deferReason != null) {
                        bounded = true
                        deferredRooms++
                        continuations += AppleMusicWebRoomContinuation(room,next,visited - next)
                        traceRoomPage(room,roomIndex,index,deferReason,mapOf(
                            "count_consecutive_empty" to consecutiveEmpty.toString(),
                            "count_cursor_preserved" to "true",
                            "count_visited_cursors" to (visited.size - 1).coerceAtLeast(0).toString(),
                        ),cursor=cursor,nextCursor=next)
                        break
                    }
                    cursor = next
                }
                if (roomYielded) roomsWithYield++
            }
            continuations += releaseRooms.drop(3).map { AppleMusicWebRoomContinuation(it,null) }
            val rejectionCounts = rejectedReasonById.values.groupingBy { it }.eachCount()
            val rejectionAttributes = linkedMapOf(
                "count_unique_rejected" to rejectedReasonById.size.toString(),
                "count_ever_rejected" to rejected.size.toString(),
            )
            AppleMusicWebCuratedAlbumRejectionReason.values().forEach { reason ->
                rejectionAttributes["count_${reason.name.lowercase(java.util.Locale.ROOT)}"] =
                    (rejectionCounts[reason] ?: 0).toString()
            }
            com.music.aria.ui.CatalogDecisionTrace.observeCurrent(
                "ams_curator_rejections","aggregated",rejectionAttributes)
            val result = AppleMusicWebCuratorLanding(
                tag = tag, curator = curator, albums = accepted.values.toList(), shared = shared,
                provenance = provenance, searchCandidates = candidates.size, searchReads = searchReads,
                searchReason = searchReason, sourceRows = sourceRows, distinctCandidates = all.size,
                rejectedDistinct = (all - accepted.keys).size, rejectedObserved = rejected.size,
                roomReads = reads, roomFailures = failures, bounded = bounded,
                continuations = continuations,
            )
            com.music.aria.ui.CatalogDecisionTrace.observeCurrent("ams_curator", "projected", mapOf(
                "inputCount" to sourceRows.toString(), "outputCount" to accepted.size.toString(),
                "distinctCandidates" to all.size.toString(), "rejectedCount" to (all - accepted.keys).size.toString(),
                "attempts" to reads.toString(), "roomFailures" to failures.toString(),
                "count_rooms_available" to releaseRooms.size.toString(),
                "count_rooms_read" to roomsRead.toString(),
                "count_rooms_with_yield" to roomsWithYield.toString(),
                "count_rooms_without_yield" to (roomsRead - roomsWithYield).coerceAtLeast(0).toString(),
                "count_rooms_deferred" to deferredRooms.toString(),
                "count_pages_parsed" to parsedPages.toString(),
                "count_pages_with_yield" to pagesWithYield.toString(),
                "count_pages_without_yield" to pagesWithoutYield.toString(),
                "count_parsed_rows" to parsedRows.toString(),
                "count_new_albums" to newAlbumsTotal.toString(),
                "count_http_failures" to httpFailures.toString(),
                "count_io_failures" to ioFailures.toString(),
                "count_unresolved_failures" to unresolvedFailures.toString(),
                "count_protocol_failures" to protocolFailures.toString(),
                "count_continuations" to continuations.size.toString(),
            ))
            if (failures > 0) AppleMusicWebOutcome.Partial(result, AppleMusicWebCompleteness.UPSTREAM_INTERRUPTED)
            else {
                landingCache?.writeComplete(storefront, tag, result)
                observeCache(if (landingCache == null) "unconfigured" else "complete_write_returned")
                AppleMusicWebOutcome.Complete(result)
            }
        }

    suspend fun roomContents(room: AppleMusicWebRoomRef, kind: AppleMusicWebKind, limit: Int = 25, cursor: String? = null):
        ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebRoomPage>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, room.storefront) { storefront ->
            val page = catalog.roomContents(room, kind, limit, cursor)
            validateItems(page.items, storefront, setOf(kind))
            if (page.unresolvedReferences > 0)
                AppleMusicWebOutcome.Partial(page, AppleMusicWebCompleteness.UNRESOLVED_EDITORIAL_REFERENCES)
            else AppleMusicWebOutcome.Complete(page)
        }

    suspend fun mixedRoomContents(room:AppleMusicWebRoomRef,kinds:Set<AppleMusicWebKind>,limit:Int=25,cursor:String?=null):
        ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebMixedRoomPage>> = guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY,room.storefront){storefront->
            val page=catalog.mixedRoomContents(room,kinds,limit,cursor)
            validateItems(page.items,storefront,kinds)
            if(page.unresolvedReferences>0)AppleMusicWebOutcome.Partial(page,AppleMusicWebCompleteness.UNRESOLVED_EDITORIAL_REFERENCES)
            else AppleMusicWebOutcome.Complete(page)
        }

    suspend fun mostPlayedChart(
        kind: AppleMusicWebKind, country: String, genreId: String? = null,
        limit: Int = 25, cursor: String? = null,
    ): ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebChartPage>> =
        guarded(ProviderCapability.CHART_MOST_PLAYED, country) { storefront ->
            val page = catalog.mostPlayedChart(kind, storefront, genreId, limit, cursor)
            validateItems(page.items, storefront, setOf(kind))
            AppleMusicWebOutcome.Complete(page)
        }

    suspend fun dailyChartDirectory():
        ProviderCallResult<AppleMusicWebEditorialResult<List<AppleMusicWebDailyChartRef>>> =
        guarded(ProviderCapability.CHART_MOST_PLAYED, "us") {
            AppleMusicWebOutcome.Complete(catalog.dailyChartDirectory())
        }

    suspend fun dailyChart(region: String, entry: AppleMusicWebDailyChartRef):
        ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebDailyChart>> =
        guarded(ProviderCapability.CHART_MOST_PLAYED, if (region == "global") "us" else region) { storefront ->
            val outcome = catalog.dailyChart(region, entry)
            when (outcome) {
                is AppleMusicWebOutcome.Complete -> validateItems(outcome.value.songs, storefront, setOf(AppleMusicWebKind.SONG))
                is AppleMusicWebOutcome.Partial -> validateItems(outcome.value.songs, storefront, setOf(AppleMusicWebKind.SONG))
                is AppleMusicWebOutcome.Unavailable -> Unit
            }
            outcome
        }

    /** Search evidence only: exact genre label, no claim to editorial rank.
     * Search permission remains independent of discography and charts. */
    suspend fun genreAlbumSearchPage(tag: String, country: String, cursor: String? = null):
        ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebGenreAlbumPage>> =
        guarded(ProviderCapability.CATALOG_SEARCH, country) { storefront ->
            val page = catalog.search(AppleMusicWebKind.ALBUM, tag, storefront,
                page = if (cursor == null) 1 else 2, limit = 25, continuation = cursor)
            validateItems(page.items, storefront, setOf(AppleMusicWebKind.ALBUM))
            AppleMusicWebOutcome.Complete(AppleMusicWebGenreAlbumPage(
                page.items.filter { item -> item.genreNames.any { appleMusicWebGenreNameMatches(it, tag) } },
                page.items.size, page.nextCursor,
            ))
        }

    suspend fun artist(
        id: String,
        country: String,
        editorialOnly: Boolean = false,
    ): ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebArtist>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            val result = try {
                catalog.artist(id, storefront, editorialOnly)
            } catch (unavailable: AppleMusicWebArtistUnavailableException) {
                if (!editorialOnly) throw unavailable
                return@guarded AppleMusicWebOutcome.Unavailable("Artist unavailable in storefront")
            }
            if (result.identity.kind != AppleMusicWebKind.ARTIST ||
                result.identity.id != id || result.identity.storefront != storefront
            ) throw AppleMusicWebProtocolException("Wrong Apple artist identity")
            validateItems(result.topSongs, storefront, setOf(AppleMusicWebKind.SONG))
            validateItems(result.albums, storefront, setOf(AppleMusicWebKind.ALBUM))
            validateItems(result.singlesAndEps, storefront, setOf(AppleMusicWebKind.ALBUM))
            validateItems(result.featuredAlbums, storefront, setOf(AppleMusicWebKind.ALBUM))
            validateItems(result.similarArtists, storefront, setOf(AppleMusicWebKind.ARTIST))
            validateItems(result.artistPlaylists, storefront, setOf(AppleMusicWebKind.PLAYLIST))
            if (result.unresolvedShelves.isEmpty()) AppleMusicWebOutcome.Complete(result)
            else AppleMusicWebOutcome.Partial(result, AppleMusicWebCompleteness.UNRESOLVED_EDITORIAL_REFERENCES)
        }

    /** Resolve source evidence through the existing revocable read boundary.
     * The returned sample still needs separate media admission before playback. */
    suspend fun songPreview(scopedId: String):
        ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebItem>> {
        val match = Regex("^apple_music_web:([a-z]{2}):song:([1-9][0-9]{0,11})$")
            .matchEntire(scopedId)
            ?: return ProviderCallResult.Failed(IllegalArgumentException("Invalid Apple song route"))
        return guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, match.groupValues[1]) { storefront ->
            val item = catalog.songPreview(scopedId)
            if (item == null) AppleMusicWebOutcome.Unavailable("No verified audio preview")
            else {
                if (item.storefront != storefront || item.scopedId != scopedId ||
                    item.kind != AppleMusicWebKind.SONG || appleMusicWebAudioPreviewUrl(item.previewUrl) == null)
                    throw AppleMusicWebProtocolException("Wrong Apple preview evidence")
                AppleMusicWebOutcome.Complete(item)
            }
        }
    }

    suspend fun songCollections(
        id: String,
        country: String,
    ): ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebSongCollections>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            val record = catalog.songCollections(id, storefront)
            if (record.song.id != id || record.song.kind != AppleMusicWebKind.SONG ||
                record.song.storefront != storefront)
                throw AppleMusicWebProtocolException("Wrong Apple song identity")
            if (record.hasMore) AppleMusicWebOutcome.Partial(record, AppleMusicWebCompleteness.PAGE_LIMIT)
            else AppleMusicWebOutcome.Complete(record)
        }

    suspend fun playlist(id: String, country: String):
        ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebPlaylist>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY,country) { storefront ->
            val outcome = catalog.playlist(id,storefront)
            val record = when (outcome) {
                is AppleMusicWebOutcome.Complete -> outcome.value
                is AppleMusicWebOutcome.Partial -> outcome.value
                is AppleMusicWebOutcome.Unavailable -> return@guarded outcome
            }
            if (record.identity.id != id || record.identity.kind != AppleMusicWebKind.PLAYLIST ||
                record.identity.storefront != storefront ||
                record.tracks.any { it.kind != AppleMusicWebKind.SONG || it.storefront != storefront })
                throw AppleMusicWebProtocolException("Wrong playlist identity")
            outcome
        }

    suspend fun filteredIdentityMetadata(kind: AppleMusicWebKind, filter: String, requested: List<String>, country: String,positiveArtworkOnly:Boolean=false):
        ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebIdentityBatch>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY,country) { storefront ->
            val batch=catalog.filteredIdentityMetadata(kind,filter,requested,storefront,positiveArtworkOnly)
            validateItems(batch.rows.map { it.item },storefront,setOf(kind))
            AppleMusicWebOutcome.Complete(batch)
        }

    suspend fun linkedIdentityMetadata(kind: AppleMusicWebKind, ids: List<String>, country: String):
        ProviderCallResult<AppleMusicWebEditorialResult<List<AppleMusicWebIdentityRow>>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY,country) { storefront ->
            val rows=catalog.linkedIdentityMetadata(kind,ids,storefront)
            validateItems(rows.map { it.item },storefront,setOf(kind))
            AppleMusicWebOutcome.Complete(rows)
        }

    suspend fun linkedArtistMetadata(ids: List<String>, country: String):
        ProviderCallResult<AppleMusicWebEditorialResult<List<AppleMusicWebItem>>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            val rows = catalog.linkedArtistMetadata(ids, storefront)
            validateItems(rows, storefront, setOf(AppleMusicWebKind.ARTIST))
            AppleMusicWebOutcome.Complete(rows)
        }

    suspend fun linkedSongMetadata(ids: List<String>, isrcs: List<String>, country: String):
        ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebBatchSongs>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            val batch = catalog.linkedSongMetadata(ids, isrcs, storefront)
            validateItems(batch.rows, storefront, setOf(AppleMusicWebKind.SONG))
            // A returned page is positive evidence only; truncated=true forbids an absence claim.
            AppleMusicWebOutcome.Complete(batch)
        }

    suspend fun linkedAlbumMetadata(ids: List<String>, country: String):
        ProviderCallResult<AppleMusicWebEditorialResult<List<AppleMusicWebItem>>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY,country) { storefront ->
            val rows = catalog.linkedAlbumMetadata(ids,storefront)
            validateItems(rows,storefront,setOf(AppleMusicWebKind.ALBUM))
            AppleMusicWebOutcome.Complete(rows)
        }

    suspend fun album(
        id: String,
        country: String,
    ): ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebAlbum>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            val outcome = catalog.albumOutcome(id, storefront)
            fun validate(record: AppleMusicWebAlbum) {
                if (record.identity.kind != AppleMusicWebKind.ALBUM ||
                    record.identity.id != id || record.identity.storefront != storefront
                ) throw AppleMusicWebProtocolException("Wrong Apple album identity")
                validateItems(record.tracks, storefront, setOf(
                    AppleMusicWebKind.SONG, AppleMusicWebKind.MUSIC_VIDEO,
                ))
                validateItems(record.artists, storefront, setOf(AppleMusicWebKind.ARTIST))
            }
            when (outcome) {
                is AppleMusicWebOutcome.Complete -> validate(outcome.value)
                is AppleMusicWebOutcome.Partial -> validate(outcome.value)
                is AppleMusicWebOutcome.Unavailable -> Unit
            }
            outcome
        }

    suspend fun artistCollection(
        id: String,
        country: String,
        shelf: AppleMusicWebArtistShelf,
        page: Int = 1,
        limit: Int = 20,
        continuation: String? = null,
    ): ProviderCallResult<AppleMusicWebEditorialResult<AppleMusicWebPage>> =
        guarded(ProviderCapability.EDITORIAL_DISCOGRAPHY, country) { storefront ->
            val result = catalog.artistCollection(id, storefront, shelf, page, limit, continuation)
            val kind = when (shelf) {
                AppleMusicWebArtistShelf.TOP_SONGS -> setOf(AppleMusicWebKind.SONG)
                AppleMusicWebArtistShelf.SIMILAR_ARTISTS -> setOf(AppleMusicWebKind.ARTIST)
                AppleMusicWebArtistShelf.MUSIC_VIDEOS -> setOf(AppleMusicWebKind.MUSIC_VIDEO)
                AppleMusicWebArtistShelf.ARTIST_PLAYLISTS,
                AppleMusicWebArtistShelf.FEATURED_PLAYLISTS -> setOf(AppleMusicWebKind.PLAYLIST)
                else -> setOf(AppleMusicWebKind.ALBUM)
            }
            validateItems(result.items, storefront, kind)
            if (result.unresolvedReferences == 0) AppleMusicWebOutcome.Complete(result)
            else AppleMusicWebOutcome.Partial(result, AppleMusicWebCompleteness.UNRESOLVED_EDITORIAL_REFERENCES)
        }
}
