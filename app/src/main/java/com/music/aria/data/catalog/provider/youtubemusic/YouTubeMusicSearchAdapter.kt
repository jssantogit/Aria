package com.music.aria.data.catalog.provider.youtubemusic

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.CatalogNativeIdentity
import com.music.aria.data.providers.CatalogSearchAdapter
import com.music.aria.data.providers.CatalogSearchContinuation
import com.music.aria.data.providers.CatalogSearchItem
import com.music.aria.data.providers.CatalogSearchKind
import com.music.aria.data.providers.CatalogSearchPage
import com.music.aria.data.providers.CatalogSearchRequest
import com.music.aria.data.providers.ProviderCallResult
import com.music.aria.data.providers.ProviderCapability

/**
 * Adapter plugging YouTube Music into Aria's shared #219 catalog search router.
 *
 * Mirrors [com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebSearchAdapter]:
 * preserves native scoped IDs, never creates MBIDs or playable media assets,
 * and skips up to three entirely repeated upstream pages while preventing cycles.
 */
internal class YouTubeMusicSearchAdapter(
    private val gateway: YouTubeMusicCatalogGateway,
    private val language: String = "pt-BR",
) : CatalogSearchAdapter {
    override val key = BuiltInProviderKeys.YOUTUBE_MUSIC
    override val kinds: Set<CatalogSearchKind> = CatalogSearchKind.entries.toSet()

    override suspend fun search(
        request: CatalogSearchRequest,
    ): ProviderCallResult<CatalogSearchPage> {
        if (request.continuation?.matches(key, request) == false) {
            return ProviderCallResult.Failed(IllegalArgumentException("Foreign YouTube Music continuation"))
        }
        val filter = when (request.kind) {
            CatalogSearchKind.ARTIST -> YouTubeMusicSearchFilter.ARTISTS
            CatalogSearchKind.ALBUM -> YouTubeMusicSearchFilter.ALBUMS
            CatalogSearchKind.TRACK -> YouTubeMusicSearchFilter.SONGS
        }
        val market = YouTubeMusicMarket(
            country = request.storefront.uppercase(),
            language = language,
        )
        val previous = request.continuation
        val seen = previous?.seenNativeIds.orEmpty().toMutableSet()
        val visited = previous?.visitedTokens.orEmpty().toMutableSet()
        var cursor = previous?.token
        var overlaps = 0

        repeat(3) {
            if (cursor != null && !visited.add(requireNotNull(cursor))) {
                return ProviderCallResult.Failed(YouTubeMusicProtocolException("Cyclic YouTube Music cursor"))
            }
            val response = gateway.search(filter, request.query, market, request.page, cursor)
            val raw = when (response) {
                ProviderCallResult.Denied -> return ProviderCallResult.Denied
                ProviderCallResult.Stale -> return ProviderCallResult.Stale
                is ProviderCallResult.Failed -> return ProviderCallResult.Failed(response.cause)
                is ProviderCallResult.Success -> {
                    val source = response.value
                    if (source.provider != key || source.capability != ProviderCapability.CATALOG_SEARCH) {
                        return ProviderCallResult.Failed(
                            YouTubeMusicProtocolException("Wrong YouTube Music catalog provenance"),
                        )
                    }
                    when (val outcome = source.outcome) {
                        is YouTubeMusicOutcome.Complete -> project(request, source.storefront, outcome.value, false)
                        is YouTubeMusicOutcome.Partial ->
                            return ProviderCallResult.Failed(
                                YouTubeMusicProtocolException("Partial YouTube Music search page"),
                            )
                        is YouTubeMusicOutcome.Unavailable ->
                            return ProviderCallResult.Failed(
                                YouTubeMusicProtocolException("YouTube Music catalog unavailable"),
                            )
                    }
                }
            }
            val unique = raw.items.filter { seen.add(it.identity.nativeId) }
            overlaps += raw.items.size - unique.size
            val next = raw.continuation?.token
            if (next != null && next in visited) {
                return ProviderCallResult.Failed(YouTubeMusicProtocolException("Cyclic YouTube Music cursor"))
            }
            if (unique.isNotEmpty() || !raw.hasMore) {
                return ProviderCallResult.Success(
                    raw.copy(
                        items = unique,
                        sourceOverlapCount = overlaps,
                        continuation = raw.continuation?.copy(
                            seenNativeIds = seen.toSet(),
                            visitedTokens = visited.toSet(),
                        ),
                    ),
                )
            }
            if (next == null) {
                return ProviderCallResult.Failed(
                    YouTubeMusicProtocolException("Missing YouTube Music continuation"),
                )
            }
            cursor = next
        }
        return ProviderCallResult.Failed(YouTubeMusicProtocolException("No unique YouTube Music search progress"))
    }

    private fun project(
        request: CatalogSearchRequest,
        storefront: String,
        source: YouTubeMusicPage,
        partial: Boolean,
    ): CatalogSearchPage = CatalogSearchPage(
        provider = key,
        capability = ProviderCapability.CATALOG_SEARCH,
        storefront = storefront,
        kind = request.kind,
        items = source.items.mapIndexed { index, item ->
            val mappedKind = when (item.kind) {
                YouTubeMusicKind.ARTIST -> CatalogSearchKind.ARTIST
                YouTubeMusicKind.ALBUM -> CatalogSearchKind.ALBUM
                YouTubeMusicKind.SONG -> CatalogSearchKind.TRACK
                else -> throw YouTubeMusicProtocolException("Wrong YouTube Music catalog type")
            }
            if (mappedKind != request.kind || item.market != storefront) {
                throw YouTubeMusicProtocolException("Cross-source YouTube Music catalog item")
            }
            val subtitle = when (mappedKind) {
                CatalogSearchKind.ARTIST -> item.subtitle
                CatalogSearchKind.ALBUM, CatalogSearchKind.TRACK ->
                    item.artists.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name } ?: item.subtitle
            }
            CatalogSearchItem(
                identity = CatalogNativeIdentity(
                    provider = key,
                    kind = request.kind,
                    nativeId = item.id,
                    storefront = item.market,
                ),
                title = item.title,
                subtitle = subtitle,
                artworkUrl = item.artworkUrl,
                storeUrl = item.storeUrl,
                sourcePosition = item.sourcePosition ?: (index + 1),
                artistNativeId = item.artists.firstOrNull()?.browseId,
                albumNativeId = item.album?.browseId,
                releaseDate = item.releaseYear?.toString(),
                durationMs = item.durationMs,
                hasAudioPreview = false,
                recordingIsrc = null,
            )
        },
        page = source.page,
        hasMore = source.hasMore,
        partial = partial,
        continuation = source.nextCursor?.let {
            CatalogSearchContinuation(
                provider = key,
                kind = request.kind,
                query = request.query,
                storefront = storefront,
                page = source.page + 1,
                limit = request.limit,
                token = it,
            )
        },
    )
}
