package com.music.aria.data.catalog.provider.youtubemusic

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCallResult
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderQueryExecutor
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Policy-gated public catalog gateway for YouTube Music.
 * Every outbound request runs through [ProviderQueryExecutor] so mid-flight
 * revocation cancels work and returns [ProviderCallResult.Stale].
 *
 * Includes TTL memory caching and single-flight request deduplication so
 * concurrent callers for the same public resource share one InnerTube call.
 */
internal class YouTubeMusicCatalogGateway(
    private val transport: YouTubeMusicTransport,
    private val gate: ProviderPolicyGate,
    private val defaultMarket: YouTubeMusicMarket = YouTubeMusicMarket.BRAZIL,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val key = BuiltInProviderKeys.YOUTUBE_MUSIC
    private val executor = ProviderQueryExecutor(gate)

    private data class CacheEntry(
        val value: Any,
        val expiresAtMs: Long,
    )

    private val memoryCache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlightMutex = Mutex()
    private val inFlight = mutableMapOf<String, CompletableDeferred<Any>>()

    suspend fun search(
        filter: YouTubeMusicSearchFilter,
        query: String,
        market: YouTubeMusicMarket = defaultMarket,
        page: Int = 1,
        continuation: String? = null,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<YouTubeMusicPage>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return ProviderCallResult.Failed(IllegalArgumentException("Search query must not be blank"))
        }
        val payload = buildJsonObject {
            put("query", trimmed)
            if (continuation != null) {
                put("continuation", continuation)
            } else {
                put("params", filter.params)
            }
        }
        return executeCached(
            capability = ProviderCapability.CATALOG_SEARCH,
            path = YouTubeMusicOperationRegistry.SEARCH_PATH,
            market = market,
            cacheParams = mapOf(
                "query" to trimmed,
                "filter" to filter.name,
                "page" to page.toString(),
                "continuation" to (continuation ?: ""),
            ),
            browseId = null,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.CATALOG_SEARCH,
                path = YouTubeMusicOperationRegistry.SEARCH_PATH,
                market = market,
                payload = payload,
            )
            YouTubeMusicParser.parseSearchPage(raw, filter, market, page)
        }
    }

    suspend fun searchSuggestions(
        input: String,
        market: YouTubeMusicMarket = defaultMarket,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<List<YouTubeMusicSearchSuggestion>>> {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) {
            return ProviderCallResult.Success(
                YouTubeMusicCatalogResponse(
                    provider = key,
                    capability = ProviderCapability.CATALOG_SEARCH,
                    storefront = market.storefront,
                    outcome = YouTubeMusicOutcome.Complete(emptyList()),
                ),
            )
        }
        val payload = buildJsonObject {
            put("input", trimmed)
        }
        return executeCached(
            capability = ProviderCapability.CATALOG_SEARCH,
            path = YouTubeMusicOperationRegistry.SEARCH_SUGGESTIONS_PATH,
            market = market,
            cacheParams = mapOf("input" to trimmed),
            browseId = null,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.CATALOG_SEARCH,
                path = YouTubeMusicOperationRegistry.SEARCH_SUGGESTIONS_PATH,
                market = market,
                payload = payload,
            )
            YouTubeMusicParser.parseSearchSuggestions(raw)
        }
    }

    suspend fun home(
        market: YouTubeMusicMarket = defaultMarket,
        continuation: String? = null,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<YouTubeMusicHomePage>> {
        val payload = buildJsonObject {
            put("browseId", YouTubeMusicBrowseIds.HOME)
            if (continuation != null) put("continuation", continuation)
        }
        return executeCached(
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
            path = YouTubeMusicOperationRegistry.BROWSE_PATH,
            market = market,
            cacheParams = mapOf("continuation" to (continuation ?: "")),
            browseId = YouTubeMusicBrowseIds.HOME,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                path = YouTubeMusicOperationRegistry.BROWSE_PATH,
                market = market,
                payload = payload,
                browseId = YouTubeMusicBrowseIds.HOME,
            )
            YouTubeMusicParser.parseHomePage(raw, market)
        }
    }

    suspend fun newReleases(
        market: YouTubeMusicMarket = defaultMarket,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<YouTubeMusicHomePage>> {
        val payload = buildJsonObject {
            put("browseId", YouTubeMusicBrowseIds.NEW_RELEASES)
        }
        return executeCached(
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
            path = YouTubeMusicOperationRegistry.BROWSE_PATH,
            market = market,
            cacheParams = emptyMap(),
            browseId = YouTubeMusicBrowseIds.NEW_RELEASES,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                path = YouTubeMusicOperationRegistry.BROWSE_PATH,
                market = market,
                payload = payload,
                browseId = YouTubeMusicBrowseIds.NEW_RELEASES,
            )
            YouTubeMusicParser.parseHomePage(raw, market)
        }
    }

    suspend fun moodCategories(
        market: YouTubeMusicMarket = defaultMarket,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<List<YouTubeMusicMoodCategory>>> {
        val payload = buildJsonObject {
            put("browseId", YouTubeMusicBrowseIds.MOODS_AND_GENRES)
        }
        return executeCached(
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
            path = YouTubeMusicOperationRegistry.BROWSE_PATH,
            market = market,
            cacheParams = emptyMap(),
            browseId = YouTubeMusicBrowseIds.MOODS_AND_GENRES,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                path = YouTubeMusicOperationRegistry.BROWSE_PATH,
                market = market,
                payload = payload,
                browseId = YouTubeMusicBrowseIds.MOODS_AND_GENRES,
            )
            YouTubeMusicParser.parseMoodCategories(raw)
        }
    }

    suspend fun moodPlaylists(
        params: String,
        market: YouTubeMusicMarket = defaultMarket,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<List<YouTubeMusicShelf>>> {
        val payload = buildJsonObject {
            put("browseId", YouTubeMusicBrowseIds.MOOD_CATEGORY)
            put("params", params)
        }
        return executeCached(
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
            path = YouTubeMusicOperationRegistry.BROWSE_PATH,
            market = market,
            cacheParams = mapOf("params" to params),
            browseId = YouTubeMusicBrowseIds.MOOD_CATEGORY,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                path = YouTubeMusicOperationRegistry.BROWSE_PATH,
                market = market,
                payload = payload,
                browseId = YouTubeMusicBrowseIds.MOOD_CATEGORY,
            )
            YouTubeMusicParser.parseHomePage(raw, market).shelves
        }
    }

    suspend fun charts(
        market: YouTubeMusicMarket = defaultMarket,
        countryParam: String? = null,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<List<YouTubeMusicShelf>>> {
        val payload = buildJsonObject {
            put("browseId", YouTubeMusicBrowseIds.CHARTS)
            if (!countryParam.isNullOrBlank()) put("params", countryParam)
        }
        return executeCached(
            capability = ProviderCapability.CHART_MOST_PLAYED,
            path = YouTubeMusicOperationRegistry.BROWSE_PATH,
            market = market,
            cacheParams = mapOf("countryParam" to (countryParam ?: "")),
            browseId = YouTubeMusicBrowseIds.CHARTS,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.CHART_MOST_PLAYED,
                path = YouTubeMusicOperationRegistry.BROWSE_PATH,
                market = market,
                payload = payload,
                browseId = YouTubeMusicBrowseIds.CHARTS,
            )
            YouTubeMusicParser.parseChartsPage(raw, market).also { shelves ->
                // A foreign country selector cannot be attributed to the request storefront.
                if(countryParam.isNullOrBlank() && market.normalizedCountry=="BR"){
                    val songs=shelves.singleOrNull{it.title.trim().lowercase(java.util.Locale.ROOT) in
                        setOf("top songs","top músicas","músicas mais ouvidas","principais músicas")}
                    if(songs!=null && songs.filteredVideoCount==0)
                        com.music.aria.data.catalog.metadata.AriaPopularityMemo.chart(com.music.aria.data.catalog.metadata.AriaPopularitySource.YTM,market.normalizedCountry,
                            songs.items.map{if(it.kind==YouTubeMusicKind.SONG &&
                                it.musicVideoType=="MUSIC_VIDEO_TYPE_ATV")it.id else null})
                }
            }
        }
    }

    suspend fun artist(
        artistId: String,
        market: YouTubeMusicMarket = defaultMarket,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<YouTubeMusicArtistPage>> {
        if (!YouTubeMusicOperationRegistry.isSafePublicBrowseId(artistId)) {
            return ProviderCallResult.Failed(IllegalArgumentException("Invalid YouTube Music artist ID"))
        }
        val payload = buildJsonObject {
            put("browseId", artistId)
        }
        return executeCached(
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
            path = YouTubeMusicOperationRegistry.BROWSE_PATH,
            market = market,
            cacheParams = emptyMap(),
            browseId = artistId,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                path = YouTubeMusicOperationRegistry.BROWSE_PATH,
                market = market,
                payload = payload,
                browseId = artistId,
            )
            YouTubeMusicParser.parseArtistPage(raw, artistId, market)
        }
    }

    suspend fun artistDiscography(
        link: YouTubeMusicBrowseLink,
        market: YouTubeMusicMarket = defaultMarket,
        continuation: String? = null,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<YouTubeMusicPage>> {
        if (!YouTubeMusicOperationRegistry.isSafePublicBrowseId(link.browseId)) {
            return ProviderCallResult.Failed(IllegalArgumentException("Invalid YouTube Music discography ID"))
        }
        val payload = buildJsonObject {
            put("browseId", link.browseId)
            if (!link.params.isNullOrBlank() && continuation == null) put("params", link.params)
            if (continuation != null) put("continuation", continuation)
        }
        return executeCached(
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
            path = YouTubeMusicOperationRegistry.BROWSE_PATH,
            market = market,
            cacheParams = mapOf(
                "params" to (link.params ?: ""),
                "continuation" to (continuation ?: ""),
            ),
            browseId = link.browseId,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                path = YouTubeMusicOperationRegistry.BROWSE_PATH,
                market = market,
                payload = payload,
                browseId = link.browseId,
            )
            YouTubeMusicParser.parseArtistDiscographyPage(raw, market)
        }
    }

    suspend fun album(
        albumId: String,
        market: YouTubeMusicMarket = defaultMarket,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<YouTubeMusicCollectionPage>> =
        collection(YouTubeMusicKind.ALBUM, albumId, market)

    suspend fun playlist(
        playlistId: String,
        market: YouTubeMusicMarket = defaultMarket,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<YouTubeMusicCollectionPage>> {
        val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        return collection(YouTubeMusicKind.PLAYLIST, browseId, market)
    }

    suspend fun collectionContinuation(
        kind: YouTubeMusicKind,
        id: String,
        continuation: String,
        market: YouTubeMusicMarket = defaultMarket,
        page: Int = 2,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<YouTubeMusicPage>> {
        if (continuation.isBlank()) {
            return ProviderCallResult.Failed(IllegalArgumentException("Continuation token must not be blank"))
        }
        val payload = buildJsonObject {
            put("continuation", continuation)
        }
        return executeCached(
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
            path = YouTubeMusicOperationRegistry.BROWSE_PATH,
            market = market,
            cacheParams = mapOf(
                "kind" to kind.identityType,
                "id" to id,
                "page" to page.toString(),
                "continuation" to continuation,
            ),
            browseId = null,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                path = YouTubeMusicOperationRegistry.BROWSE_PATH,
                market = market,
                payload = payload,
                browseId = null,
            )
            YouTubeMusicParser.parseCollectionContinuationPage(raw, market, page)
        }
    }

    suspend fun watchPlaylist(
        seedVideoId: String? = null,
        playlistId: String? = null,
        continuation: String? = null,
        market: YouTubeMusicMarket = defaultMarket,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<YouTubeMusicWatchPlaylist>> {
        if (seedVideoId.isNullOrBlank() && playlistId.isNullOrBlank()) {
            return ProviderCallResult.Failed(
                IllegalArgumentException("watchPlaylist requires videoId or playlistId"),
            )
        }
        val resolvedPlaylistId = playlistId ?: "RDAMVM$seedVideoId"
        val payload = buildJsonObject {
            if (!seedVideoId.isNullOrBlank()) put("videoId", seedVideoId)
            put("playlistId", resolvedPlaylistId)
            put("isAudioOnly", true)
            if (continuation != null) put("continuation", continuation)
        }
        return executor.execute(ProviderCapability.EDITORIAL_DISCOGRAPHY, key) {
            val raw = transport.post(
                capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                path = YouTubeMusicOperationRegistry.NEXT_PATH,
                market = market,
                payload = payload,
                browseId = null,
            )
            YouTubeMusicCatalogResponse(
                provider = key,
                capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                storefront = market.storefront,
                outcome = YouTubeMusicOutcome.Complete(
                    YouTubeMusicParser.parseWatchPlaylist(raw, resolvedPlaylistId, seedVideoId, market),
                ),
            )
        }
    }

    private suspend fun collection(
        kind: YouTubeMusicKind,
        browseId: String,
        market: YouTubeMusicMarket,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<YouTubeMusicCollectionPage>> {
        if (!YouTubeMusicOperationRegistry.isSafePublicBrowseId(browseId)) {
            return ProviderCallResult.Failed(IllegalArgumentException("Invalid YouTube Music browse ID"))
        }
        val payload = buildJsonObject {
            put("browseId", browseId)
        }
        return executeCached(
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
            path = YouTubeMusicOperationRegistry.BROWSE_PATH,
            market = market,
            cacheParams = mapOf("kind" to kind.identityType),
            browseId = browseId,
        ) {
            val raw = transport.post(
                capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                path = YouTubeMusicOperationRegistry.BROWSE_PATH,
                market = market,
                payload = payload,
                browseId = browseId,
            )
            YouTubeMusicParser.parseCollectionPage(raw, kind, browseId, market)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> executeCached(
        capability: ProviderCapability,
        path: String,
        market: YouTubeMusicMarket,
        cacheParams: Map<String, String>,
        browseId: String?,
        loader: suspend () -> T,
    ): ProviderCallResult<YouTubeMusicCatalogResponse<T>> {
        val cacheKey = YouTubeMusicCacheContract.key(capability, market, path, cacheParams, browseId)
        val maxAgeMs = YouTubeMusicCacheContract.maxAgeMs(capability, path, browseId)
        return executor.execute(capability, key) {
            if (cacheKey != null && maxAgeMs != null) {
                val cached = memoryCache[cacheKey]
                if (cached != null && clockMs() < cached.expiresAtMs) {
                    return@execute YouTubeMusicCatalogResponse(
                        provider = key,
                        capability = capability,
                        storefront = market.storefront,
                        outcome = YouTubeMusicOutcome.Complete(cached.value as T),
                    )
                }
            }

            if (cacheKey == null || maxAgeMs == null) {
                return@execute YouTubeMusicCatalogResponse(
                    provider = key,
                    capability = capability,
                    storefront = market.storefront,
                    outcome = YouTubeMusicOutcome.Complete(loader()),
                )
            }

            var owner = false
            val deferred = inFlightMutex.withLock {
                val existing = inFlight[cacheKey]
                if (existing != null) {
                    existing
                } else {
                    owner = true
                    CompletableDeferred<Any>().also { inFlight[cacheKey] = it }
                }
            }

            val value: T = if (owner) {
                try {
                    val loaded = loader()
                    memoryCache[cacheKey] = CacheEntry(loaded, clockMs() + maxAgeMs)
                    deferred.complete(loaded)
                    loaded
                } catch (t: Throwable) {
                    deferred.completeExceptionally(t)
                    throw t
                } finally {
                    inFlightMutex.withLock { inFlight.remove(cacheKey, deferred) }
                }
            } else {
                deferred.await() as T
            }

            YouTubeMusicCatalogResponse(
                provider = key,
                capability = capability,
                storefront = market.storefront,
                outcome = YouTubeMusicOutcome.Complete(value),
            )
        }
    }

    fun clearCache() {
        memoryCache.clear()
    }
}
