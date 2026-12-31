package com.music.aria.data.catalog.provider.youtubemusic

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Pure, zero-network InnerTube JSON parser for public YouTube Music catalog
 * endpoints. Strictly excludes music videos (OMV/UGC) and preserves explicit
 * release classifications when stated by InnerTube.
 */
internal object YouTubeMusicParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val DURATION_REGEX = Regex("^(\\d+):(\\d{2})(?::(\\d{2}))?$")
    private val YEAR_REGEX = Regex("\\b(19\\d{2}|20\\d{2})\\b")

    fun parseSearchPage(
        rawJson: String,
        filter: YouTubeMusicSearchFilter,
        market: YouTubeMusicMarket,
        page: Int,
    ): YouTubeMusicPage {
        val root = parseObject(rawJson)
        val shelf = root.obj("continuationContents")?.obj("musicShelfContinuation")
            ?: findFirstShelf(root, "musicShelfRenderer")
        val sectionList = findObjectByKey(root, "sectionListRenderer")
        val continuation = shelf?.let(::extractContinuation)
            ?: sectionList?.let(::extractContinuation)

        val contents = shelf?.get("contents") as? JsonArray
            ?: extractAppendContinuationItems(root)
            ?: JsonArray(emptyList())
        var filteredVideos = 0
        val items = buildList {
            contents.forEachIndexed { index, element ->
                val renderer = (element as? JsonObject)
                    ?.get("musicResponsiveListItemRenderer") as? JsonObject ?: return@forEachIndexed
                val parsed = parseResponsiveListItem(
                    renderer = renderer,
                    market = market,
                    expectedKind = filter.expectedKind,
                    sourcePosition = index + 1,
                )
                if (parsed == null) {
                    if (isExplicitlyExcludedVideoRenderer(renderer)) filteredVideos++
                } else {
                    add(parsed)
                }
            }
        }
        return YouTubeMusicPage(
            items = deduplicateByScopedId(items),
            page = page,
            hasMore = continuation != null,
            nextCursor = continuation,
            filteredVideoCount = filteredVideos,
        )
    }

    fun parseSearchSuggestions(rawJson: String): List<YouTubeMusicSearchSuggestion> {
        val root = parseObject(rawJson)
        val contents = root["contents"] as? JsonArray ?: return emptyList()
        return buildList {
            for (section in contents) {
                val sectionContents = (section as? JsonObject)
                    ?.obj("searchSuggestionsSectionRenderer")
                    ?.get("contents") as? JsonArray ?: continue
                for (entry in sectionContents) {
                    val renderer = (entry as? JsonObject)?.obj("searchSuggestionRenderer") ?: continue
                    val text = extractRunsText(renderer.obj("suggestion")) ?: continue
                    val query = renderer.obj("navigationEndpoint")?.obj("searchEndpoint")?.str("query")
                        ?.trim().takeUnless { it.isNullOrEmpty() } ?: text
                    add(YouTubeMusicSearchSuggestion(text = text, query = query))
                }
            }
        }.distinctBy { it.query.lowercase(Locale.ROOT) }
    }

    fun parseHomePage(
        rawJson: String,
        market: YouTubeMusicMarket,
    ): YouTubeMusicHomePage {
        val root = parseObject(rawJson)
        val sectionList = root.obj("continuationContents")?.obj("sectionListContinuation")
            ?: findSectionList(root)
            ?: return YouTubeMusicHomePage(emptyList(), null)
        val shelves = parseShelves(sectionList, market)
        return YouTubeMusicHomePage(
            shelves = shelves,
            continuation = extractContinuation(sectionList),
        )
    }

    fun parseArtistDiscographyPage(
        rawJson: String,
        market: YouTubeMusicMarket,
    ): YouTubeMusicPage {
        val root = parseObject(rawJson)
        val grid = findObjectByKey(root, "gridRenderer")
        val itemsArray = grid?.get("items") as? JsonArray
            ?: extractAppendContinuationItems(root)
            ?: JsonArray(emptyList())
        var filteredVideos = 0
        val items = buildList {
            itemsArray.forEachIndexed { index, element ->
                val twoRow = (element as? JsonObject)?.obj("musicTwoRowItemRenderer")
                    ?: return@forEachIndexed
                val parsed = parseTwoRowItem(twoRow, market, index + 1)
                if (parsed != null) {
                    add(parsed)
                } else if (isExplicitlyExcludedTwoRowVideo(twoRow)) {
                    filteredVideos++
                }
            }
        }
        val continuation = grid?.let(::extractContinuation)
        return YouTubeMusicPage(
            items = deduplicateByScopedId(items),
            page = 1,
            hasMore = continuation != null,
            nextCursor = continuation,
            filteredVideoCount = filteredVideos,
        )
    }

    fun deduplicateByScopedId(items: List<YouTubeMusicItem>): List<YouTubeMusicItem> {
        val seen = HashSet<String>(items.size)
        return items.filter { seen.add(it.scopedId) }
    }

    fun parseChartsPage(
        rawJson: String,
        market: YouTubeMusicMarket,
    ): List<YouTubeMusicShelf> {
        val root = parseObject(rawJson)
        val sectionList = findSectionList(root) ?: return emptyList()
        return parseShelves(sectionList, market)
            .filterNot { shelf ->
                val lower = shelf.title.lowercase(Locale.ROOT)
                lower.contains("music video") || lower.contains("vídeos") || lower.contains("videos")
            }
    }

    fun parseMoodCategories(rawJson: String): List<YouTubeMusicMoodCategory> {
        val root = parseObject(rawJson)
        val sectionList = findSectionList(root) ?: return emptyList()
        val contents = sectionList["contents"] as? JsonArray ?: return emptyList()
        return buildList {
            for (section in contents) {
                val grid = (section as? JsonObject)?.get("gridRenderer") as? JsonObject ?: continue
                val sectionTitle = extractRunsText(grid.obj("header")?.obj("gridHeaderRenderer")?.obj("title"))
                    ?: continue
                val items = grid["items"] as? JsonArray ?: continue
                for (item in items) {
                    val button = (item as? JsonObject)?.get("musicNavigationButtonRenderer") as? JsonObject
                        ?: continue
                    val title = extractRunsText(button.obj("buttonText")) ?: continue
                    val params = button.obj("clickCommand")?.obj("browseEndpoint")?.str("params")
                        ?: continue
                    val stripeColor = button.obj("solid")?.get("leftStripeColor")
                        ?.jsonPrimitive?.longOrNull
                    add(
                        YouTubeMusicMoodCategory(
                            sectionTitle = sectionTitle,
                            title = title,
                            params = params,
                            stripeColor = stripeColor,
                        ),
                    )
                }
            }
        }
    }

    fun parseArtistPage(
        rawJson: String,
        artistId: String,
        market: YouTubeMusicMarket,
    ): YouTubeMusicArtistPage {
        val root = parseObject(rawJson)
        val header = root.obj("header")?.obj("musicImmersiveHeaderRenderer")
            ?: root.obj("header")?.obj("musicVisualHeaderRenderer")
        val name = extractRunsText(header?.obj("title"))
            ?: throw YouTubeMusicProtocolException("Missing YouTube Music artist title")
        val description = extractRunsText(header?.obj("description"))
        val artworkUrl = YouTubeMusicArtwork.sanitizeAndResize(extractBestThumbnail(header))
        val subscribersText = extractRunsText(
            header?.obj("subscriptionButton")?.obj("subscribeButtonRenderer")?.obj("subscriberCountText"),
        )
        val sectionList = findSectionList(root)
        val shelves = sectionList?.let { parseShelves(it, market) }.orEmpty()

        val topSongs = mutableListOf<YouTubeMusicItem>()
        val albums = mutableListOf<YouTubeMusicItem>()
        val singlesAndEps = mutableListOf<YouTubeMusicItem>()
        val relatedArtists = mutableListOf<YouTubeMusicItem>()
        var allSongsLink: YouTubeMusicBrowseLink? = null
        var allAlbumsLink: YouTubeMusicBrowseLink? = null
        var allSinglesLink: YouTubeMusicBrowseLink? = null

        for (shelf in shelves) {
            val lower = shelf.title.lowercase(Locale.ROOT)
            val link = shelf.browseId?.let { YouTubeMusicBrowseLink(it, shelf.params) }
            when {
                lower.contains("song") || lower.contains("música") || lower.contains("musica") -> {
                    topSongs += shelf.items.filter { it.kind == YouTubeMusicKind.SONG }
                    if (allSongsLink == null) allSongsLink = link
                }
                lower.contains("single") || lower.contains("ep") -> {
                    singlesAndEps += shelf.items.filter { it.kind == YouTubeMusicKind.ALBUM }
                    if (allSinglesLink == null) allSinglesLink = link
                }
                lower.contains("album") || lower.contains("álbun") || lower.contains("albun") ||
                    lower.contains("álbum") -> {
                    albums += shelf.items.filter { it.kind == YouTubeMusicKind.ALBUM }
                    if (allAlbumsLink == null) allAlbumsLink = link
                }
                lower.contains("fan") || lower.contains("also like") || lower.contains("também") ||
                    lower.contains("semelhante") || lower.contains("related") ->
                    relatedArtists += shelf.items.filter { it.kind == YouTubeMusicKind.ARTIST }
            }
        }

        return YouTubeMusicArtistPage(
            id = artistId,
            market = market.storefront,
            name = name,
            description = description,
            artworkUrl = artworkUrl,
            subscribersText = subscribersText,
            topSongs = deduplicateByScopedId(topSongs),
            albums = deduplicateByScopedId(albums),
            singlesAndEps = deduplicateByScopedId(singlesAndEps),
            relatedArtists = deduplicateByScopedId(relatedArtists),
            shelves = shelves,
            allSongsLink = allSongsLink,
            allAlbumsLink = allAlbumsLink,
            allSinglesLink = allSinglesLink,
        )
    }

    fun parseCollectionPage(
        rawJson: String,
        kind: YouTubeMusicKind,
        id: String,
        market: YouTubeMusicMarket,
    ): YouTubeMusicCollectionPage {
        val root = parseObject(rawJson)
        // The modern desktop catalog places album metadata in the selected
        // tab and tracks in its sibling secondaryContents. Never borrow a
        // header or tracklist recursively from a recommendations carousel.
        val twoColumn = root.obj("contents")?.obj("twoColumnBrowseResultsRenderer")
        val singleColumn = root.obj("contents")?.obj("singleColumnBrowseResultsRenderer")
        val primary = selectedCollectionSection(twoColumn ?: singleColumn)
        val secondary = twoColumn?.obj("secondaryContents")?.obj("sectionListRenderer")
        val header = root.obj("header")?.obj("musicResponsiveHeaderRenderer")
            ?: root.obj("header")?.obj("musicDetailHeaderRenderer")
            ?: directCollectionHeader(primary)
        val title = extractRunsText(header?.obj("title"))
            ?: throw YouTubeMusicProtocolException("Missing YouTube Music collection title")
        val subtitle = extractRunsText(header?.obj("subtitle"))
        val artworkUrl = YouTubeMusicArtwork.sanitizeAndResize(extractBestThumbnail(header))
        val releaseType = classifyReleaseType(subtitle)
        val releaseYear = extractYear(subtitle)
        val artists = extractArtistRefs(header?.obj("straplineTextOne"))
            .ifEmpty { extractArtistRefs(header?.obj("subtitle")) }

        val shelf = if (twoColumn != null) {
            directCollectionShelf(secondary)
                ?: throw YouTubeMusicProtocolException("Missing or ambiguous YouTube Music secondary tracklist")
        } else {
            root.obj("continuationContents")?.obj("musicPlaylistShelfContinuation")
                ?: root.obj("continuationContents")?.obj("musicShelfContinuation")
                ?: directCollectionShelf(primary)
                ?: if (singleColumn == null) findFirstShelf(root, "musicShelfRenderer")
                    ?: findFirstShelf(root, "musicPlaylistShelfRenderer") else null
        }
        val contents = shelf?.get("contents") as? JsonArray
            ?: extractAppendContinuationItems(root)
            ?: if (kind == YouTubeMusicKind.ALBUM)
                throw YouTubeMusicProtocolException("Missing YouTube Music album tracklist")
            else JsonArray(emptyList())
        var filteredVideos = 0
        var rawPositions = 0
        val tracks = buildList {
            contents.forEachIndexed { _, element ->
                val renderer = (element as? JsonObject)
                    ?.get("musicResponsiveListItemRenderer") as? JsonObject ?: return@forEachIndexed
                rawPositions++
                val track = parseResponsiveListItem(
                    renderer = renderer,
                    market = market,
                    expectedKind = YouTubeMusicKind.SONG,
                    sourcePosition = rawPositions,
                )
                if (track == null) {
                    if (isExplicitlyExcludedVideoRenderer(renderer)) filteredVideos++
                } else {
                    add(
                        if (kind == YouTubeMusicKind.ALBUM && track.album == null) {
                            track.copy(album = YouTubeMusicAlbumRef(title = title, browseId = id))
                        } else {
                            track
                        },
                    )
                }
            }
        }
        return YouTubeMusicCollectionPage(
            kind = kind,
            id = id,
            market = market.storefront,
            title = title,
            subtitle = subtitle,
            artworkUrl = artworkUrl,
            releaseType = releaseType,
            releaseYear = releaseYear,
            artists = artists,
            tracks = tracks, // collection positions are occurrences, not recording identity
            continuation = shelf?.let(::extractContinuation),
            filteredVideoCount = filteredVideos,
            rawPositionCount = rawPositions,
        )
    }

    private fun selectedCollectionSection(container: JsonObject?): JsonObject? {
        val tabs = (container?.get("tabs") as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonObject)?.obj("tabRenderer")
        }
        val selected = tabs.filter { it.str("selected") == "true" }
        val tab = if (selected.isEmpty()) tabs.singleOrNull() else selected.singleOrNull()
        return tab?.obj("content")?.obj("sectionListRenderer")
    }

    private fun collectionSectionRows(section: JsonObject?): List<JsonObject> =
        (section?.get("contents") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    private fun directCollectionHeader(section: JsonObject?): JsonObject? =
        collectionSectionRows(section).flatMap { row ->
            listOfNotNull(row.obj("musicResponsiveHeaderRenderer"),row.obj("musicDetailHeaderRenderer"))
        }.distinct().singleOrNull()

    private fun directCollectionShelf(section: JsonObject?): JsonObject? =
        collectionSectionRows(section).flatMap { row ->
            listOfNotNull(row.obj("musicShelfRenderer"),row.obj("musicPlaylistShelfRenderer"))
        }.distinct().singleOrNull()

    fun parseCollectionContinuationPage(
        rawJson: String,
        market: YouTubeMusicMarket,
        page: Int,
    ): YouTubeMusicPage {
        val root = parseObject(rawJson)
        val shelf = root.obj("continuationContents")?.obj("musicPlaylistShelfContinuation")
            ?: root.obj("continuationContents")?.obj("musicShelfContinuation")
            ?: findFirstShelf(root, "musicPlaylistShelfRenderer")
            ?: findFirstShelf(root, "musicShelfRenderer")
        val contents = shelf?.get("contents") as? JsonArray
            ?: extractAppendContinuationItems(root)
            ?: JsonArray(emptyList())
        var filteredVideos = 0
        var rawPositions = 0
        val tracks = buildList {
            contents.forEachIndexed { _, element ->
                val renderer = (element as? JsonObject)
                    ?.get("musicResponsiveListItemRenderer") as? JsonObject ?: return@forEachIndexed
                rawPositions++
                val track = parseResponsiveListItem(
                    renderer = renderer,
                    market = market,
                    expectedKind = YouTubeMusicKind.SONG,
                    sourcePosition = rawPositions,
                )
                if (track == null) {
                    if (isExplicitlyExcludedVideoRenderer(renderer)) filteredVideos++
                } else {
                    add(track)
                }
            }
        }
        val continuation = shelf?.let(::extractContinuation)
        return YouTubeMusicPage(
            items = tracks, // a repeated recording can be intentional
            page = page,
            hasMore = continuation != null,
            nextCursor = continuation,
            filteredVideoCount = filteredVideos,
            rawPositionCount = rawPositions,
        )
    }

    fun parseWatchPlaylist(
        rawJson: String,
        playlistId: String,
        seedVideoId: String?,
        market: YouTubeMusicMarket,
    ): YouTubeMusicWatchPlaylist {
        val root = parseObject(rawJson)
        val queue = root.obj("continuationContents")?.obj("playlistPanelContinuation")
            ?: findObjectByKey(root, "playlistPanelRenderer")
            ?: return YouTubeMusicWatchPlaylist(playlistId, seedVideoId, emptyList())
        val contents = queue["contents"] as? JsonArray ?: JsonArray(emptyList())
        var filteredVideos = 0
        val tracks = buildList {
            contents.forEachIndexed { index, element ->
                val wrapper = (element as? JsonObject)
                    ?.get("playlistPanelVideoWrapperRenderer") as? JsonObject
                val renderer = wrapper?.obj("primaryRenderer")?.obj("playlistPanelVideoRenderer")
                    ?: (element as? JsonObject)?.get("playlistPanelVideoRenderer") as? JsonObject
                    ?: return@forEachIndexed
                val videoType = renderer.obj("navigationEndpoint")
                    ?.obj("watchEndpoint")
                    ?.obj("watchEndpointMusicSupportedConfigs")
                    ?.obj("watchEndpointMusicConfig")
                    ?.str("musicVideoType")
                if (YouTubeMusicVideoFilter.isExplicitlyVideo(videoType)) {
                    filteredVideos++
                    return@forEachIndexed
                }
                val videoId = renderer.str("videoId") ?: return@forEachIndexed
                val title = extractRunsText(renderer.obj("title")) ?: return@forEachIndexed
                val byline = renderer.obj("longBylineText") ?: renderer.obj("shortBylineText")
                val artists = extractArtistRefs(byline)
                val album = extractAlbumRef(byline)
                val durationMs = parseDurationMs(extractRunsText(renderer.obj("lengthText")))
                val artworkUrl = YouTubeMusicArtwork.sanitizeAndResize(extractBestThumbnail(renderer))
                add(
                    YouTubeMusicItem(
                        kind = YouTubeMusicKind.SONG,
                        id = videoId,
                        market = market.storefront,
                        title = title,
                        artists = artists,
                        album = album,
                        durationMs = durationMs,
                        artworkUrl = artworkUrl,
                        sourcePosition = index + 1,
                        musicVideoType = videoType,
                    ),
                )
            }
        }
        val tabs = findObjectByKey(root, "watchNextTabbedResultsRenderer")
            ?.get("tabs") as? JsonArray
            ?: findObjectByKey(root, "tabbedContentRenderer")
                ?.get("tabs") as? JsonArray
            ?: findObjectByKey(root, "musicQueueRenderer")
                ?.get("tabs") as? JsonArray
        val lyricsBrowseId = findTabBrowseId(tabs, listOf("lyrics", "letras"))
        val relatedBrowseId = findTabBrowseId(tabs, listOf("related", "relacionadas", "relacionados"))

        return YouTubeMusicWatchPlaylist(
            playlistId = playlistId,
            seedVideoId = seedVideoId,
            tracks = deduplicateByScopedId(tracks),
            continuation = extractContinuation(queue),
            lyricsBrowseId = lyricsBrowseId,
            relatedBrowseId = relatedBrowseId,
            filteredVideoCount = filteredVideos,
        )
    }

    private fun findTabBrowseId(tabs: JsonArray?, titleTokens: List<String>): String? {
        if (tabs == null) return null
        for (tab in tabs) {
            val renderer = (tab as? JsonObject)?.obj("tabRenderer") ?: continue
            val title = renderer.str("title")?.lowercase(Locale.ROOT) ?: continue
            if (titleTokens.any { title.contains(it) }) {
                val browseId = renderer.obj("endpoint")?.obj("browseEndpoint")?.str("browseId")
                if (!browseId.isNullOrBlank()) return browseId
            }
        }
        return null
    }

    internal fun classifyReleaseType(label: String?): YouTubeMusicReleaseType {
        if (label.isNullOrBlank()) return YouTubeMusicReleaseType.UNKNOWN
        val lower = label.lowercase(Locale.ROOT)
        return when {
            lower.contains("live") || lower.contains("ao vivo") -> YouTubeMusicReleaseType.LIVE
            lower.contains("remix") -> YouTubeMusicReleaseType.REMIX
            lower.contains("reissue") || lower.contains("reedição") || lower.contains("remaster") ->
                YouTubeMusicReleaseType.REISSUE
            lower.contains("compilation") || lower.contains("coletânea") || lower.contains("coletanea") ->
                YouTubeMusicReleaseType.COMPILATION
            lower.contains("single") -> YouTubeMusicReleaseType.SINGLE
            Regex("\\bep\\b").containsMatchIn(lower) -> YouTubeMusicReleaseType.EP
            lower.contains("album") || lower.contains("álbum") -> YouTubeMusicReleaseType.ALBUM
            else -> YouTubeMusicReleaseType.UNKNOWN
        }
    }

    private fun parseShelves(
        sectionList: JsonObject,
        market: YouTubeMusicMarket,
    ): List<YouTubeMusicShelf> {
        val contents = sectionList["contents"] as? JsonArray ?: return emptyList()
        return buildList {
            for (element in contents) {
                val obj = element as? JsonObject ?: continue
                val carousel = obj.obj("musicCarouselShelfRenderer")
                if (carousel != null) {
                    val header = carousel.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")
                    val title = extractRunsText(header?.obj("title")) ?: continue
                    val browseEndpoint = header?.obj("moreContentButton")
                        ?.obj("buttonRenderer")?.obj("navigationEndpoint")?.obj("browseEndpoint")
                        ?: header?.obj("title")?.get("runs")?.jsonArray?.firstOrNull()
                            ?.let { (it as? JsonObject)?.obj("navigationEndpoint")?.obj("browseEndpoint") }
                    var filteredVideos = 0
                    val items = buildList {
                        val rawItems = carousel["contents"] as? JsonArray ?: JsonArray(emptyList())
                        rawItems.forEachIndexed { index, rawItem ->
                            val itemObj = rawItem as? JsonObject ?: return@forEachIndexed
                            val twoRow = itemObj.obj("musicTwoRowItemRenderer")
                            val listItem = itemObj.obj("musicResponsiveListItemRenderer")
                            val parsed = when {
                                twoRow != null -> parseTwoRowItem(twoRow, market, index + 1)
                                listItem != null -> parseResponsiveListItem(listItem, market, null, index + 1)
                                else -> null
                            }
                            if (parsed != null) {
                                add(parsed)
                            } else if (
                                (twoRow != null && isExplicitlyExcludedTwoRowVideo(twoRow)) ||
                                (listItem != null && isExplicitlyExcludedVideoRenderer(listItem))
                            ) {
                                filteredVideos++
                            }
                        }
                    }
                    if (items.isNotEmpty() || browseEndpoint != null) {
                        add(
                            YouTubeMusicShelf(
                                title = title,
                                items = items,
                                browseId = browseEndpoint?.str("browseId"),
                                params = browseEndpoint?.str("params"),
                                filteredVideoCount = filteredVideos,
                            ),
                        )
                    }
                    continue
                }

                val musicShelf = obj.obj("musicShelfRenderer")
                if (musicShelf != null) {
                    val title = extractRunsText(musicShelf.obj("title")) ?: "Songs"
                    var filteredVideos = 0
                    val items = buildList {
                        val rawItems = musicShelf["contents"] as? JsonArray ?: JsonArray(emptyList())
                        rawItems.forEachIndexed { index, rawItem ->
                            val renderer = (rawItem as? JsonObject)
                                ?.get("musicResponsiveListItemRenderer") as? JsonObject ?: return@forEachIndexed
                            val parsed = parseResponsiveListItem(renderer, market, null, index + 1)
                            if (parsed != null) {
                                add(parsed)
                            } else if (isExplicitlyExcludedVideoRenderer(renderer)) {
                                filteredVideos++
                            }
                        }
                    }
                    val bottomEndpoint = musicShelf.obj("bottomEndpoint")?.obj("browseEndpoint")
                    if (items.isNotEmpty() || bottomEndpoint != null) {
                        add(
                            YouTubeMusicShelf(
                                title = title,
                                items = items,
                                browseId = bottomEndpoint?.str("browseId"),
                                params = bottomEndpoint?.str("params"),
                                continuation = extractContinuation(musicShelf),
                                filteredVideoCount = filteredVideos,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun parseTwoRowItem(
        renderer: JsonObject,
        market: YouTubeMusicMarket,
        sourcePosition: Int,
    ): YouTubeMusicItem? {
        val nav = renderer.obj("navigationEndpoint")
        val watchEndpoint = nav?.obj("watchEndpoint")
        val browseEndpoint = nav?.obj("browseEndpoint")
        val videoType = watchEndpoint?.obj("watchEndpointMusicSupportedConfigs")
            ?.obj("watchEndpointMusicConfig")?.str("musicVideoType")
        if (YouTubeMusicVideoFilter.isExplicitlyVideo(videoType)) return null

        val title = extractRunsText(renderer.obj("title")) ?: return null
        val subtitleObj = renderer.obj("subtitle")
        val subtitle = extractRunsText(subtitleObj)
        val artworkUrl = YouTubeMusicArtwork.sanitizeAndResize(extractBestThumbnail(renderer))
        val explicit = hasExplicitBadge(renderer)

        val browseId = browseEndpoint?.str("browseId")
        val pageType = browseEndpoint?.obj("browseEndpointContextSupportedConfigs")
            ?.obj("browseEndpointContextMusicConfig")?.str("pageType")

        return when {
            watchEndpoint?.str("videoId") != null -> {
                val videoId = watchEndpoint.str("videoId")!!
                YouTubeMusicItem(
                    kind = YouTubeMusicKind.SONG,
                    id = videoId,
                    market = market.storefront,
                    title = title,
                    artists = extractArtistRefs(subtitleObj),
                    artworkUrl = artworkUrl,
                    explicit = explicit,
                    subtitle = subtitle,
                    sourcePosition = sourcePosition,
                    musicVideoType = videoType,
                )
            }
            browseId != null -> {
                val kind = classifyBrowseKind(browseId, pageType) ?: return null
                YouTubeMusicItem(
                    kind = kind,
                    id = browseId,
                    market = market.storefront,
                    title = title,
                    artists = if (kind == YouTubeMusicKind.ALBUM) extractArtistRefs(subtitleObj) else emptyList(),
                    releaseType = if (kind == YouTubeMusicKind.ALBUM) classifyReleaseType(subtitle)
                    else YouTubeMusicReleaseType.UNKNOWN,
                    releaseYear = if (kind == YouTubeMusicKind.ALBUM) extractYear(subtitle) else null,
                    artworkUrl = artworkUrl,
                    explicit = explicit,
                    subtitle = subtitle,
                    sourcePosition = sourcePosition,
                )
            }
            else -> null
        }
    }

    private fun parseResponsiveListItem(
        renderer: JsonObject,
        market: YouTubeMusicMarket,
        expectedKind: YouTubeMusicKind?,
        sourcePosition: Int,
    ): YouTubeMusicItem? {
        val watchEndpoint = renderer.obj("playlistItemData")?.str("videoId")?.let { videoId ->
            renderer.obj("overlay")?.obj("musicItemThumbnailOverlayRenderer")
                ?.obj("content")?.obj("musicPlayButtonRenderer")?.obj("playNavigationEndpoint")
                ?.obj("watchEndpoint")
                ?.let { videoId to it }
        }
        val flexColumns = renderer["flexColumns"] as? JsonArray ?: JsonArray(emptyList())
        val firstCol = (flexColumns.getOrNull(0) as? JsonObject)
            ?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")
        val secondCol = (flexColumns.getOrNull(1) as? JsonObject)
            ?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")
        val title = extractRunsText(firstCol) ?: return null
        val subtitle = extractRunsText(secondCol)
        val sourceVideoId = renderer.obj("playlistItemData")?.str("videoId")
        val firstRunWatch = (firstCol?.get("runs") as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonObject)?.obj("navigationEndpoint")?.obj("watchEndpoint")
        }
        val watchVariants = listOfNotNull(watchEndpoint?.second,renderer.obj("navigationEndpoint")?.obj("watchEndpoint")) + firstRunWatch
        if (sourceVideoId != null && watchVariants.any { it.str("videoId")?.let { video -> video != sourceVideoId } == true }) return null
        val videoTypes=watchVariants.mapNotNull{
            it.obj("watchEndpointMusicSupportedConfigs")?.obj("watchEndpointMusicConfig")?.str("musicVideoType")
        }.distinct()
        if(videoTypes.size>1||videoTypes.any(YouTubeMusicVideoFilter::isExplicitlyVideo))return null
        val videoType=videoTypes.singleOrNull()

        val navBrowse = renderer.obj("navigationEndpoint")?.obj("browseEndpoint")
        val browseId = navBrowse?.str("browseId")
        val pageType = navBrowse?.obj("browseEndpointContextSupportedConfigs")
            ?.obj("browseEndpointContextMusicConfig")?.str("pageType")

        val videoId = watchEndpoint?.first ?: renderer.obj("playlistItemData")?.str("videoId")
        val inferredKind = when {
            videoId != null && (expectedKind == null || expectedKind == YouTubeMusicKind.SONG) ->
                YouTubeMusicKind.SONG
            browseId != null -> classifyBrowseKind(browseId, pageType)
            else -> null
        } ?: return null

        if (expectedKind != null && inferredKind != expectedKind) return null
        val nativeId = if (inferredKind == YouTubeMusicKind.SONG) videoId else browseId
        if (nativeId.isNullOrBlank()) return null

        return YouTubeMusicItem(
            kind = inferredKind,
            id = nativeId,
            market = market.storefront,
            title = title,
            artists = extractArtistRefs(secondCol),
            album = if (inferredKind == YouTubeMusicKind.SONG) extractAlbumRef(secondCol) else null,
            releaseType = if (inferredKind == YouTubeMusicKind.ALBUM) classifyReleaseType(subtitle)
            else YouTubeMusicReleaseType.UNKNOWN,
            releaseYear = extractYear(subtitle),
            durationMs = if (inferredKind == YouTubeMusicKind.SONG) responsiveDuration(renderer,subtitle) else null,
            artworkUrl = YouTubeMusicArtwork.sanitizeAndResize(extractBestThumbnail(renderer)),
            explicit = hasExplicitBadge(renderer),
            subtitle = subtitle,
            sourcePosition = sourcePosition,
            musicVideoType = videoType,
        )
    }

    private fun responsiveDuration(renderer:JsonObject,subtitle:String?):Long? {
        val fixed=(renderer["fixedColumns"] as? JsonArray).orEmpty().mapNotNull{
            val text=(it as? JsonObject)?.obj("musicResponsiveListItemFixedColumnRenderer")?.obj("text")
            parseDurationMs(extractRunsText(text))
        }
        return (fixed+listOfNotNull(parseDurationMs(subtitle))).distinct().singleOrNull()
    }

    private fun classifyBrowseKind(browseId: String, pageType: String?): YouTubeMusicKind? = when {
        pageType == "MUSIC_PAGE_TYPE_ARTIST" || browseId.startsWith("UC") -> YouTubeMusicKind.ARTIST
        pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPREb_") -> YouTubeMusicKind.ALBUM
        pageType == "MUSIC_PAGE_TYPE_PLAYLIST" || browseId.startsWith("PL") ||
            browseId.startsWith("VL") || browseId.startsWith("RDCLAK") -> YouTubeMusicKind.PLAYLIST
        browseId.startsWith("RDAMVM") || browseId.startsWith("RD") -> YouTubeMusicKind.RADIO
        else -> null
    }

    private fun isExplicitlyExcludedVideoRenderer(renderer: JsonObject): Boolean {
        val videoType = extractNestedMusicVideoType(renderer)
        if (YouTubeMusicVideoFilter.isExplicitlyVideo(videoType)) return true
        val firstCol=(renderer["flexColumns"] as? JsonArray)?.getOrNull(0)
            ?.let{(it as? JsonObject)?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")}
        val directWatches=(firstCol?.get("runs") as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonObject)?.obj("navigationEndpoint")?.obj("watchEndpoint")
        }+listOfNotNull(renderer.obj("navigationEndpoint")?.obj("watchEndpoint"))
        if(directWatches.any{
            YouTubeMusicVideoFilter.isExplicitlyVideo(it.obj("watchEndpointMusicSupportedConfigs")
                ?.obj("watchEndpointMusicConfig")?.str("musicVideoType"))
        })return true
        val secondCol = (renderer["flexColumns"] as? JsonArray)?.getOrNull(1)
            ?.let { (it as? JsonObject)?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text") }
        val text = extractRunsText(secondCol)?.lowercase(Locale.ROOT) ?: return false
        return text.startsWith("video •") || text.startsWith("vídeo •")
    }

    private fun isExplicitlyExcludedTwoRowVideo(renderer: JsonObject): Boolean {
        val videoType = renderer.obj("navigationEndpoint")?.obj("watchEndpoint")
            ?.obj("watchEndpointMusicSupportedConfigs")?.obj("watchEndpointMusicConfig")
            ?.str("musicVideoType")
        return YouTubeMusicVideoFilter.isExplicitlyVideo(videoType)
    }

    private fun extractNestedMusicVideoType(renderer: JsonObject): String? =
        renderer.obj("overlay")?.obj("musicItemThumbnailOverlayRenderer")
            ?.obj("content")?.obj("musicPlayButtonRenderer")
            ?.obj("playNavigationEndpoint")?.obj("watchEndpoint")
            ?.obj("watchEndpointMusicSupportedConfigs")
            ?.obj("watchEndpointMusicConfig")
            ?.str("musicVideoType")

    private fun extractArtistRefs(textObj: JsonObject?): List<YouTubeMusicArtistRef> {
        val runs = textObj?.get("runs") as? JsonArray ?: return emptyList()
        return runs.mapNotNull { runEl ->
            val run = runEl as? JsonObject ?: return@mapNotNull null
            val browse = run.obj("navigationEndpoint")?.obj("browseEndpoint")
            val pageType = browse?.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
            val browseId = browse?.str("browseId")
            if (pageType == "MUSIC_PAGE_TYPE_ARTIST" || (browseId != null && browseId.startsWith("UC"))) {
                val name = run.str("text")?.trim().orEmpty()
                if (name.isEmpty()) null else YouTubeMusicArtistRef(name = name, browseId = browseId)
            } else {
                null
            }
        }
    }

    private fun extractAlbumRef(textObj: JsonObject?): YouTubeMusicAlbumRef? {
        val runs = textObj?.get("runs") as? JsonArray ?: return null
        for (runEl in runs) {
            val run = runEl as? JsonObject ?: continue
            val browse = run.obj("navigationEndpoint")?.obj("browseEndpoint") ?: continue
            val pageType = browse.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
            val browseId = browse.str("browseId") ?: continue
            if (pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPREb_")) {
                val title = run.str("text")?.trim().orEmpty()
                if (title.isNotEmpty()) return YouTubeMusicAlbumRef(title = title, browseId = browseId)
            }
        }
        return null
    }

    private fun extractBestThumbnail(renderer: JsonObject?): String? {
        val thumbList = renderer?.obj("thumbnail")?.obj("musicThumbnailRenderer")
            ?.obj("thumbnail")?.get("thumbnails") as? JsonArray
            ?: renderer?.obj("thumbnail")?.obj("croppedSquareThumbnailRenderer")
                ?.obj("thumbnail")?.get("thumbnails") as? JsonArray
            ?: renderer?.obj("thumbnail")?.get("thumbnails") as? JsonArray
            ?: return null
        return thumbList
            .mapNotNull { it as? JsonObject }
            .maxByOrNull { (it["width"] as? JsonPrimitive)?.longOrNull ?: 0L }
            ?.str("url")
    }

    private fun hasExplicitBadge(renderer: JsonObject): Boolean {
        val badges = renderer["badges"] as? JsonArray
            ?: renderer["subtitleBadges"] as? JsonArray
            ?: return false
        return badges.any { badge ->
            (badge as? JsonObject)?.obj("musicInlineBadgeRenderer")
                ?.obj("icon")?.str("iconType") == "MUSIC_EXPLICIT_BADGE"
        }
    }

    private fun extractContinuation(container: JsonObject): String? {
        val continuations = container["continuations"] as? JsonArray ?: return null
        for (element in continuations) {
            val next = (element as? JsonObject)?.obj("nextContinuationData")?.str("continuation")
                ?: (element as? JsonObject)?.obj("nextRadioContinuationData")?.str("continuation")
            if (!next.isNullOrBlank()) return next
        }
        return null
    }

    private fun extractRunsText(obj: JsonObject?): String? {
        val runs = obj?.get("runs") as? JsonArray
        if (runs != null && runs.isNotEmpty()) {
            return runs.mapNotNull { (it as? JsonObject)?.str("text") }
                .joinToString("")
                .trim()
                .ifEmpty { null }
        }
        return obj?.str("simpleText")?.trim()?.ifEmpty { null }
    }

    internal fun parseDurationMs(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val token = text.split('•').map(String::trim).lastOrNull { DURATION_REGEX.matches(it) } ?: return null
        val match = DURATION_REGEX.matchEntire(token) ?: return null
        val first = match.groupValues[1].toLong()
        val second = match.groupValues[2].toLong()
        val third = match.groupValues[3].takeIf(String::isNotEmpty)?.toLong()
        val totalSeconds = if (third != null) first * 3600 + second * 60 + third else first * 60 + second
        return totalSeconds * 1000L
    }

    private fun extractYear(text: String?): Int? =
        text?.let { YEAR_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    private fun extractAppendContinuationItems(root: JsonObject): JsonArray? {
        val actions = root["onResponseReceivedActions"] as? JsonArray ?: return null
        for (action in actions) {
            val items = (action as? JsonObject)
                ?.obj("appendContinuationItemsAction")
                ?.get("continuationItems") as? JsonArray
            if (items != null) return items
        }
        return null
    }

    private fun parseObject(rawJson: String): JsonObject = try {
        json.parseToJsonElement(rawJson).jsonObject
    } catch (e: Exception) {
        throw YouTubeMusicProtocolException("Invalid YouTube Music JSON response", e)
    }

    private fun findSectionList(root: JsonObject): JsonObject? =
        findObjectByKey(root, "sectionListRenderer")

    private fun findFirstShelf(root: JsonObject, key: String): JsonObject? =
        findObjectByKey(root, key)

    private fun findObjectByKey(element: JsonElement, targetKey: String): JsonObject? {
        when (element) {
            is JsonObject -> {
                val direct = element[targetKey]
                if (direct is JsonObject) return direct
                for ((_, value) in element) {
                    findObjectByKey(value, targetKey)?.let { return it }
                }
            }
            is JsonArray -> {
                for (item in element) {
                    findObjectByKey(item, targetKey)?.let { return it }
                }
            }
            else -> Unit
        }
        return null
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
