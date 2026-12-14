package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AppleTriSourceEditorialEntry
import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.data.catalog.metadata.safeAppleArtwork
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.catalog.metadata.appleApprovedBadgeForStoreUrl
import com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy
import java.time.LocalDate
import com.music.aria.data.catalog.metadata.ItunesEditorialReleaseFormat
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.screens.AppleEditorialSearchRow

/**
 * Explicit Apple storefront routing. A source ID must NEVER be interpreted
 * as a MusicBrainz MBID or a YouTube browse ID. MainActivity must route
 * these independently when the Apple-first UI cutover is implemented.
 */
internal data class AppleCatalogBrowseRoute(
    val storefront: String,
    val kind: ItunesCatalogItemType,
    val id: Long,
) {
    companion object {
        private val identity = Regex("^itunes:([a-z]{2}):(artist|album|track):([1-9][0-9]*)$")

        fun parse(value: String?): AppleCatalogBrowseRoute? {
            val match = value?.let { identity.matchEntire(it) } ?: return null
            val id = match.groupValues[3].toLongOrNull()?.takeIf { it > 0L }
                ?: return null
            val kind = when (match.groupValues[2]) {
                "artist" -> ItunesCatalogItemType.ARTIST
                "album" -> ItunesCatalogItemType.ALBUM
                "track" -> ItunesCatalogItemType.TRACK
                else -> return null
            }
            return AppleCatalogBrowseRoute(match.groupValues[1], kind, id)
        }
    }
}

/**
 * Apple-first editorial cards carry their own exact product attribution, not
 * a guessed URL constructed from a title or MusicBrainz relationship.
 */
private fun ItunesEditorialRelease.asAttributableShelfItem(): ShelfItem {
    val exactLink = com.music.aria.data.catalog.metadata
        .appleStoreLinkForExactProduct(
            storeUrl, ItunesCatalogItemType.ALBUM, appleCollectionId, storefront,
        )
    val badge = appleApprovedBadgeForStoreUrl(exactLink)
    return ShelfItem(
        title = title, subtitle = artistName,
        thumbnailUrl = artworkUrl, videoId = null, browseId = appleScopedId,
        appleStoreUrl = exactLink?.takeIf { badge != null },
        appleStoreBadgeUrl = badge,
    )
}

/**
 * iTunes Search provides no server offset. Retain the complete source-owned
 * genre pool from the three Home queries, then reveal candidates NOT already
 * visible in the immutable initial Home. A storefront title/genre alone never
 * grants a MusicBrainz ID, playback asset or popularity ranking.
 */
internal fun appleHomeUnshownVerified(
    sourcePool: List<ItunesEditorialRelease>,
    initialShelves: List<HomeShelf>,
    todayIsoDate: String = LocalDate.now(java.time.ZoneOffset.UTC).toString(),
): List<ItunesEditorialRelease> {
    val shownIds = initialShelves.flatMap { it.items }
        .mapNotNull { it.browseId }.toSet()
    return distinctAppleEditorialEditions(appleHomeEditorialCandidates(sourcePool, todayIsoDate), shownIds)
}

/** Only exact same-edition evidence can collapse two commercial products.
 * The raw catalog and direct product routes remain unchanged. No title-only,
 * release-group-only or UPC-only grouping. Editions with differing track
 * identities, dates, credits or formats remain individually accessible. */
private data class AppleEditorialEditionKey(
    val storefront: String,
    val artistId: Long,
    val title: String,
    val artist: String,
    val date: String?,
    val format: ItunesEditorialReleaseFormat,
    val upc: String?,
    val exactEdition: String?,
    val tracks: List<Triple<Int, Int, String>>,
)

private fun appleEditorialEditionKey(row: ItunesEditorialRelease): AppleEditorialEditionKey? {
    val artist = row.artistId?.takeIf { it > 0 } ?: return null
    val count = row.trackCount?.takeIf { it > 0 } ?: return null
    if (row.tracks.size != count) return null
    val upc = row.upc?.takeIf { it.matches(Regex("[0-9]{8,14}")) }
    val edition = row.musicBrainzReleaseId?.lowercase(java.util.Locale.ROOT)?.takeIf {
        it.matches(Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
    }
    if (upc == null && edition == null) return null
    val tracks = row.tracks.map { track ->
        if (track.type != ItunesCatalogItemType.TRACK || track.storefront != row.storefront ||
            track.collectionId != row.appleCollectionId || track.id <= 0
        ) return null
        val disc = track.discNumber?.takeIf { it > 0 } ?: return null
        val number = track.trackNumber?.takeIf { it > 0 } ?: return null
        val mbid = row.musicBrainzRecordingIds[track.scopedId]?.lowercase(java.util.Locale.ROOT)
            ?.takeIf { it.matches(Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) }
        Triple(disc, number, mbid?.let { "mb:$it" } ?: track.scopedId)
    }.sortedWith(compareBy<Triple<Int, Int, String>> { it.first }.thenBy { it.second })
    if (tracks.map { it.first to it.second }.distinct().size != count ||
        row.tracks.map { it.scopedId }.distinct().size != count) return null
    return AppleEditorialEditionKey(row.storefront, artist, row.title, row.artistName,
        row.releaseDate, row.displayFormat, upc, edition, tracks)
}

internal fun distinctAppleEditorialEditions(
    rows: List<ItunesEditorialRelease>,
    visibleIds: Set<String> = emptySet(),
): List<ItunesEditorialRelease> {
    val seen = rows.filter { it.appleScopedId in visibleIds }.mapNotNull(::appleEditorialEditionKey).toMutableSet()
    return rows.filter { row ->
        row.appleScopedId !in visibleIds && (appleEditorialEditionKey(row)?.let(seen::add) != false)
    }
}

/** One immutable additional rail; source pool is verified, not a new API page. */
internal fun appleHomeContinuationShelf(
    selectedProviderIsApple: Boolean,
    initialShelves: List<HomeShelf>,
    sourcePool: List<ItunesEditorialRelease>,
    revealedCount: Int,
    todayIsoDate: String = LocalDate.now(java.time.ZoneOffset.UTC).toString(),
): HomeShelf? {
    if (!selectedProviderIsApple || revealedCount <= 0) return null
    val items = appleHomeUnshownVerified(sourcePool, initialShelves, todayIsoDate).asSequence()
        .take(revealedCount)
        .map(ItunesEditorialRelease::asAttributableShelfItem)
        .toList()
    return items.takeIf { it.isNotEmpty() }?.let {
        HomeShelf("Mais do catálogo", it, catalogRole = CatalogShelfRole.HOME_CONTINUATION)
    }
}

/** Headings are provided by Android localized resources, never hardcoded here. */
internal data class AppleEditorialShelfHeadings(
    val albums: String,
    val eps: String,
    val singles: String,
    val unclassified: String,
)

/**
 * Native, source-typed cards: Apple owns the visible release list, titles,
 * artwork and separate edition IDs. Ratings/playback are NOT synthesized.
 * Only pass these cards into Home/Explore when a matching Apple browse route
 * is installed; otherwise click would be interpreted by the old MB renderer.
 */
internal fun appleEditorialShelves(
    entries: List<AppleTriSourceEditorialEntry>,
    headings: AppleEditorialShelfHeadings,
    maxPerShelf: Int = 12,
): List<HomeShelf> {
    if (maxPerShelf <= 0) return emptyList()
    val safe = entries.asSequence()
        .filter { row ->
            val route = AppleCatalogBrowseRoute.parse(row.release.appleScopedId)
            route != null && route.kind == ItunesCatalogItemType.ALBUM &&
                route.storefront == row.release.storefront &&
                route.id == row.release.appleCollectionId
        }
        .groupBy { it.release.appleScopedId }
        // Contradictory repeated snapshots must not make UI depend on the
        // accidental HTTP order of one source response.
        .values.mapNotNull { rows ->
            rows.firstOrNull()?.takeIf { first -> rows.all { it == first } }
        }
    val sections = listOf(
        ItunesEditorialReleaseFormat.ALBUM to headings.albums,
        ItunesEditorialReleaseFormat.EP to headings.eps,
        ItunesEditorialReleaseFormat.SINGLE to headings.singles,
        ItunesEditorialReleaseFormat.UNCLASSIFIED to headings.unclassified,
    )
    return sections.mapNotNull { (kind, label) ->
        val products = safe.filter { it.classification.format == kind }
            .take(maxPerShelf.coerceAtMost(24))
        if (products.isEmpty()) return@mapNotNull null
        HomeShelf(
            title = label,
            items = products.map { item ->
                val apple = item.release
                apple.asAttributableShelfItem()
            },
        )
    }
}


/**
 * Public Home release cards come exclusively from Apple storefront products.
 * MusicBrainz recent groups may *suggest search terms* upstream, but their
 * unverified metadata rows cannot be fallback cards in the Apple-first feed.
 * Local playback picks remain independently verified and are not Apple titles.
 */
/** Same verified native product pool for dispatch, landing and continuation. */
internal fun appleHomeEditorialCandidates(
    appleAlbums: List<ItunesEditorialRelease>,
    todayIsoDate: String = LocalDate.now(java.time.ZoneOffset.UTC).toString(),
): List<ItunesEditorialRelease> {
    val today = runCatching { LocalDate.parse(todayIsoDate) }.getOrNull()
        ?: return emptyList()
    // Resolve duplicate product observations before filtering malformed
    // records, so a bad duplicate cannot disappear and certify its rival.
    return appleAlbums.groupBy { it.appleScopedId }
        .values.mapNotNull { rows ->
            rows.firstOrNull()?.takeIf { first -> rows.all { it == first } }
        }.filter { album ->
            album.appleCollectionId > 0L && album.artistId?.let { it > 0L } == true &&
                album.appleScopedId ==
                    "itunes:${album.storefront}:album:${album.appleCollectionId}" &&
                AppleCatalogBrowseRoute.parse(album.appleScopedId)?.kind ==
                    ItunesCatalogItemType.ALBUM &&
                album.title.isNotBlank() && album.artistName.isNotBlank()
        }
        .filter { album ->
            val releaseDate = album.releaseDate?.takeIf(String::isNotBlank)
                ?: return@filter true
            val date = runCatching { LocalDate.parse(releaseDate.take(10)) }.getOrNull()
            date != null && date <= today
        }
}

internal fun appleFirstHomeShelves(
    appleAlbums: List<ItunesEditorialRelease>,
    existingLocalShelves: List<HomeShelf>,
    releasesHeading: String,
    discoveryHeading: String,
    todayIsoDate: String,
): List<HomeShelf> {
    val today = runCatching { LocalDate.parse(todayIsoDate) }.getOrNull()
        ?: return emptyList()
    val clean = distinctAppleEditorialEditions(appleHomeEditorialCandidates(appleAlbums, todayIsoDate))
        // Source-order is append-stable while public Apple probes complete.
        // Do not re-sort whole shelves every time a newly found album arrives.
    fun cards(releases: List<ItunesEditorialRelease>): List<ShelfItem> =
        releases.map { album -> album.asAttributableShelfItem() }

    val recentCutoff = today.minusDays(90)
    val recent = clean.filter { album ->
        album.releaseDate?.let { raw ->
            runCatching { LocalDate.parse(raw.take(10)) }.getOrNull()
                ?.let { it >= recentCutoff } == true
        } == true
    }
    // Source order is already stable. Reserve a genuine new release before
    // allocating the remaining distinct products to native discovery rails.
    // A format is source-typed or omitted: never infer Album from
    // collectionType=Album or label a sampled catalogue as "Em alta".
    val assigned = mutableSetOf<String>()
    fun takeUnique(
        rows: List<ItunesEditorialRelease>, limit: Int, diverse: Boolean = false,
    ): List<ItunesEditorialRelease> {
        val available = rows.filter { it.appleScopedId !in assigned }
        val selected = if (diverse) editorialDiversePrefix(available, limit) { row ->
            row.artistId?.takeIf { it > 0L }?.let { "${row.storefront}:$it" }
        } else available.take(limit)
        selected.forEach { assigned += it.appleScopedId }
        return selected
    }
    val launchSeed = takeUnique(recent, 1)
    val albumKind = clean.filter { it.format == ItunesEditorialReleaseFormat.ALBUM }
    val singlesKind = clean.filter {
        it.format == ItunesEditorialReleaseFormat.SINGLE ||
            it.format == ItunesEditorialReleaseFormat.EP
    }
    val otherKind = clean.filter { it.format == ItunesEditorialReleaseFormat.UNCLASSIFIED }
    val albumSeed = takeUnique(albumKind, 1)
    val singleSeed = takeUnique(singlesKind, 1)
    val otherSeed = takeUnique(otherKind, 1)
    val launches = launchSeed + takeUnique(recent, 11 - launchSeed.size)
    val discovery = takeUnique(clean, if (clean.size >= 12) 5 else 2, diverse = true)
    val albums = albumSeed + takeUnique(albumKind, 11)
    val singles = singleSeed + takeUnique(singlesKind, 11)
    val other = otherSeed + takeUnique(otherKind, 11)
    val more = takeUnique(clean, 16, diverse = true)

    val local = existingLocalShelves.mapNotNull { shelf ->
        val items = shelf.items.filter { item ->
            val id = item.browseId.orEmpty()
            id.startsWith("local:") || id.startsWith("server:") ||
                id.startsWith("downloads:")
        }
        if (items.isEmpty()) null else shelf.copy(items = items)
    }
    return buildList {
        if (launches.isNotEmpty()) add(HomeShelf(releasesHeading, cards(launches), catalogRole = CatalogShelfRole.HOME_RELEASES))
        if (discovery.isNotEmpty()) add(HomeShelf(discoveryHeading, cards(discovery), catalogRole = CatalogShelfRole.HOME_DISCOVERY))
        if (albums.isNotEmpty()) add(HomeShelf("Álbuns", cards(albums), catalogRole = CatalogShelfRole.HOME_ALBUMS))
        if (singles.isNotEmpty()) add(HomeShelf("Singles e EPs", cards(singles), catalogRole = CatalogShelfRole.HOME_SINGLES_EPS))
        if (other.isNotEmpty()) add(HomeShelf("Outros lançamentos", cards(other), catalogRole = CatalogShelfRole.HOME_OTHER_RELEASES))
        if (more.isNotEmpty()) add(HomeShelf("Mais para explorar", cards(more), catalogRole = CatalogShelfRole.HOME_MORE))
        addAll(local)
    }
}


/**
 * Explore's static category grid remains navigation. Opening a category
 * displays only Apple catalog albums whose independent primaryGenreName
 * agrees with that category; MB tag hits are never copied into these rows.
 */
/**
 * Exact Apple-sourced genre identities shared by the fixed first 24 cards
 * and subsequent in-memory reveals. No iTunes offset is fabricated.
 */
internal fun appleSourceGenreCandidates(
    tag: String,
    appleAlbums: List<ItunesEditorialRelease>,
    todayIsoDate: String = LocalDate.now(java.time.ZoneOffset.UTC).toString(),
): List<ItunesEditorialRelease> {
    // Genre and Home share identity, credit and release-date admission.
    // Resolve conflicting snapshots BEFORE filtering the genre: a second,
    // contradictory genre observation must not disappear behind the filter.
    return distinctAppleEditorialEditions(appleHomeEditorialCandidates(appleAlbums, todayIsoDate)
        .filter { album -> album.storefront == "br" && AppleExploreGenrePolicy.matches(tag, album.genre) })
}

/** Reveal additional verified Apple products, without moving existing shelves. */
internal fun appleGenreContinuationShelf(
    tag: String,
    selectedProviderIsApple: Boolean,
    original: List<HomeShelf>,
    sourceRows: List<ItunesEditorialRelease>,
    revealedCount: Int = 24,
    todayIsoDate: String = LocalDate.now(java.time.ZoneOffset.UTC).toString(),
): HomeShelf? {
    if (!selectedProviderIsApple || revealedCount <= 24) return null
    val shownIds = original.flatMap { it.items }
        .mapNotNull { it.browseId }.toMutableSet()
    val additional = appleSourceGenreCandidates(tag, sourceRows, todayIsoDate)
        .drop(24)
        .filter { it.appleScopedId !in shownIds }
        .take((revealedCount - 24).coerceIn(0, 176))
        .map(ItunesEditorialRelease::asAttributableShelfItem)
    return additional.takeIf { it.isNotEmpty() }?.let {
        HomeShelf("Mais do gênero", it, catalogRole = CatalogShelfRole.GENRE_CONTINUATION)
    }
}

internal fun appleFirstGenreShelves(
    tag: String,
    appleAlbums: List<ItunesEditorialRelease>,
    publicPlaylists: HomeShelf?,
    releaseHeading: String,
    todayIsoDate: String = LocalDate.now(java.time.ZoneOffset.UTC).toString(),
): List<HomeShelf> {
    // Keep the original curated landing viewport fixed as the source pool grows.
    val pool = appleSourceGenreCandidates(tag, appleAlbums, todayIsoDate)
    val releases = pool.take(24)
    val today = runCatching { LocalDate.parse(todayIsoDate) }.getOrNull()
    val recent = pool.filter { row ->
        today != null && com.music.aria.data.catalog.metadata.appleGenreEditorialRecentDate(row, today) != null
    }
    val visibleRecent = recent.filter { it in releases }
    val albums = releases.filter { it.format == ItunesEditorialReleaseFormat.ALBUM }
    val singles = releases.filter {
        it.format == ItunesEditorialReleaseFormat.SINGLE ||
            it.format == ItunesEditorialReleaseFormat.EP
    }
    val unclassified = releases.filter {
        it.format == ItunesEditorialReleaseFormat.UNCLASSIFIED
    }
    val assigned = mutableSetOf<String>()
    fun takeUnique(rows: List<ItunesEditorialRelease>, max: Int, diverse: Boolean = false): List<ItunesEditorialRelease> {
        val available = rows.filter { it.appleScopedId !in assigned }
        val selected = if (diverse) editorialDiversePrefix(available, max) { row ->
            row.artistId?.takeIf { it > 0L }?.let { "${row.storefront}:$it" }
        } else available.take(max)
        selected.forEach { assigned += it.appleScopedId }
        return selected
    }
    // Protect up to four independently dated releases from generic
    // discovery/format assignment, including fresh candidates past the
    // fixed prefix. Paging still uses the original source order and
    // excludes already displayed routes.
    val recentSeed = takeUnique(recent, 4)
    val albumSeed = takeUnique(albums, 1)
    val singlesSeed = takeUnique(singles, 1)
    val otherSeed = takeUnique(unclassified, 1)
    val discovery = takeUnique(releases, if (releases.size >= 12) 4 else 2, diverse = true)
    val launches = recentSeed + takeUnique(visibleRecent, 12 - recentSeed.size)
    val albumRail = albumSeed + takeUnique(albums, 11, diverse = true)
    val singleRail = singlesSeed + takeUnique(singles, 11, diverse = true)
    val otherRail = otherSeed + takeUnique(unclassified, 11, diverse = true)
    val more = takeUnique(releases, 16, diverse = true)
    fun shelf(title: String, items: List<ItunesEditorialRelease>, role: CatalogShelfRole): HomeShelf? =
        items.takeIf { it.isNotEmpty() }?.let {
            HomeShelf(title, it.map(ItunesEditorialRelease::asAttributableShelfItem), catalogRole = role)
        }
    return listOfNotNull(
        shelf("Para descobrir", discovery, CatalogShelfRole.GENRE_DISCOVERY),
        shelf(releaseHeading, launches, CatalogShelfRole.GENRE_RELEASES),
        publicPlaylists?.takeIf { it.items.isNotEmpty() },
        shelf("Álbuns", albumRail, CatalogShelfRole.GENRE_ALBUMS),
        shelf("Singles e EPs", singleRail, CatalogShelfRole.GENRE_SINGLES_EPS),
        shelf("Outros lançamentos", otherRail, CatalogShelfRole.GENRE_OTHER_RELEASES),
        shelf("Mais para explorar", more, CatalogShelfRole.GENRE_MORE),
    )
}


/** Never decorate Explore categories from an unrelated MB release sleeve. */
internal fun appleExploreGenreCoverMap(
    appleAlbums: List<ItunesEditorialRelease>,
    tags: List<String>,
    todayIsoDate: String = LocalDate.now(java.time.ZoneOffset.UTC).toString(),
): Map<String, String> {
    // A higher-resolution cover is not a conflicting product observation.
    // Compare the other fields first, then choose only actual safe Apple art.
    val verified = appleHomeEditorialCandidates(
        appleAlbums.map { it.copy(artworkUrl = null) }, todayIsoDate,
    ).filter { it.storefront == "br" }
    val byId = appleAlbums.groupBy { it.appleScopedId }
    // Keep the first verified cover for each distinct source label in
    // candidate order. Classification no longer scans every album per tag.
    val coversByLabel = linkedMapOf<String?, String>()
    for (row in verified) {
        if (coversByLabel.containsKey(row.genre)) continue
        val cover = byId[row.appleScopedId].orEmpty()
            .firstNotNullOfOrNull { safeAppleArtwork(it.artworkUrl) } ?: continue
        coversByLabel[row.genre] = cover
    }
    return tags.distinct().mapNotNull { tag ->
        coversByLabel.entries.firstOrNull { AppleExploreGenrePolicy.matches(tag, it.key) }
            ?.let { tag to it.value }
    }.toMap()
}

/**
 * A failed/empty MusicBrainz seed fetch does not imply an Apple catalog
 * request is pending. Avoid an endless spinner when there is no seed to
 * search, while retaining the legitimate loading state during source fetch.
 */
internal fun appleFirstHomeEditorialIsPending(
    appleStillLoading: Boolean,
    musicBrainzStillLoading: Boolean,
    hasCandidateSeeds: Boolean,
): Boolean = musicBrainzStillLoading || (appleStillLoading && hasCandidateSeeds)



/**
 * The image probe and the Apple release ID must both agree before refreshing
 * Home/Explore. This is presentation-only: never write CDN variants to Room.
 */
internal fun appleEditorialReleasesWithProbedArtwork(
    releases: List<ItunesEditorialRelease>,
    requestedAlbumId: String,
    original: String?,
    probed: String?,
): List<ItunesEditorialRelease> {
    val route = AppleCatalogBrowseRoute.parse(requestedAlbumId)
        ?.takeIf { it.kind == ItunesCatalogItemType.ALBUM } ?: return releases
    if (original.isNullOrBlank() || probed == original ||
        safeAppleArtwork(original) == null ||
        safeAppleArtwork(probed) == null
    ) return releases
    if (releases.count {
        it.appleScopedId == requestedAlbumId &&
            it.storefront == route.storefront && it.appleCollectionId == route.id
    } != 1) return releases
    return releases.map { release ->
        if (release.appleScopedId == requestedAlbumId &&
            release.storefront == route.storefront &&
            release.appleCollectionId == route.id &&
            release.artworkUrl == original
        ) release.copy(artworkUrl = probed) else release
    }
}


/**
 * Keep a single ordered queue over successive Apple artist pages. A page
 * contains 24 verified products: processing only the first 12 leaves the rest
 * at 100px forever when the native shelf refuses to upscale thumbnails.
 *
 * The exact storefront route is the dedupe key, never artist/title.
 */
internal fun appleArtistArtworkTasksForNewPages(
    candidates: List<AppleEditorialSearchRow>,
    alreadyQueued: MutableSet<String>,
    featuredCount: Int = 0,
): List<Pair<Int, AppleEditorialSearchRow>> = candidates.mapIndexedNotNull { index, album ->
    if (AppleCatalogBrowseRoute.parse(album.browseId)?.kind !=
            ItunesCatalogItemType.ALBUM ||
        !alreadyQueued.add(album.browseId)
    ) null else appleArtworkTargetPxForShelf(index, featuredCount) to album
}

/**
 * High-res covers are an image-quality concern, not a promotional badge
 * feature. The exact Apple album route and safe Apple CDN art are sufficient
 * to probe 1024px even when the UI deliberately shows zero store emblems.
 */
internal fun appleNativeAlbumMayProbeLargeCover(
    page: com.music.aria.ui.screens.AppleEditorialAlbumDetailPage?,
): Boolean {
    if (page == null) return false
    val route = AppleCatalogBrowseRoute.parse(page.album.browseId)
        ?.takeIf { it.kind == ItunesCatalogItemType.ALBUM } ?: return false
    return route.storefront.isNotBlank() &&
        safeAppleArtwork(page.album.artworkUri) != null
}

/** Artist discographies use typed Apple IDs, never a title/artist cover join. */
internal fun appleArtistAlbumRowsWithProbedArtwork(
    rows: List<AppleEditorialSearchRow>,
    albumBrowseId: String,
    original: String?,
    probed: String?,
): List<AppleEditorialSearchRow> {
    val route = AppleCatalogBrowseRoute.parse(albumBrowseId)
        ?.takeIf { it.kind == ItunesCatalogItemType.ALBUM } ?: return rows
    if (original.isNullOrBlank() || original == probed ||
        safeAppleArtwork(original) == null || safeAppleArtwork(probed) == null
    ) return rows
    if (rows.count { it.browseId == albumBrowseId } != 1) return rows
    return rows.map { row ->
        if (row.browseId == albumBrowseId &&
            AppleCatalogBrowseRoute.parse(row.browseId) == route &&
            row.artworkUri == original
        ) row.copy(artworkUri = probed) else row
    }
}


/**
 * UI artwork budget. Large featured cards and album detail heroes can use a
 * native 1024px Apple rendition; ordinary grids stay at 600px. Never schedule
 * more than four large thumbnails from a single page of shelf candidates.
 */
internal fun appleArtworkTargetPxForShelf(index: Int, featuredCount: Int): Int =
    if (index >= 0 && index < featuredCount.coerceIn(0, 4)) 1024 else 600


/**
 * The Apple artist pager reconstructs its rows from the raw 100px Search API
 * snapshots. Retain a previously verified 600/720/1024 variant ONLY when
 * both URLs share the identical CDN asset identity. Do not revert 1024px
 * covers during pagination, or borrow a sleeve by artist/title.
 */
internal fun appleKeepVerifiedArtworkAcrossPaging(
    currentFromApple: String?,
    previouslyDisplayed: String?,
): String? {
    if (previouslyDisplayed.isNullOrBlank() ||
        currentFromApple.isNullOrBlank() ||
        currentFromApple == previouslyDisplayed
    ) return currentFromApple
    return if (listOf(600, 720, 1024).any { target ->
        com.music.aria.data.catalog.metadata
            .appleHighResolutionArtworkCandidate(currentFromApple, target) ==
                previouslyDisplayed
    }) previouslyDisplayed else currentFromApple
}


/**
 * Network refreshes carry Apple's original 100px links. Preserve a previously
 * probed high-resolution URL for the same Apple store product AND the same
 * underlying CDN image asset. A newly changed sleeve is always allowed to
 * replace the old high-resolution image.
 */
internal fun appleReleasesPreservingVerifiedArtwork(
    fresh: List<ItunesEditorialRelease>,
    previous: List<ItunesEditorialRelease>,
): List<ItunesEditorialRelease> {
    if (fresh.isEmpty() || previous.isEmpty()) return fresh
    val indexed = previous.groupBy { it.appleScopedId }
    return fresh.map { album ->
        val old = indexed[album.appleScopedId]?.singleOrNull()?.takeIf {
            it.storefront == album.storefront &&
                it.appleCollectionId == album.appleCollectionId
        }
        val artwork = appleKeepVerifiedArtworkAcrossPaging(
            album.artworkUrl, old?.artworkUrl,
        )
        if (artwork != album.artworkUrl) album.copy(artworkUrl = artwork)
        else album
    }
}


/** An Apple Search page is appendable; refreshed pages must not downgrade
 * already verified artwork for the exact same storefront product. */
internal fun appleSearchRowsPreservingVerifiedArtwork(
    fresh: List<AppleEditorialSearchRow>,
    previous: List<AppleEditorialSearchRow>,
): List<AppleEditorialSearchRow> {
    if (fresh.isEmpty() || previous.isEmpty()) return fresh
    val oldById = previous.groupBy { it.browseId }
    return fresh.map { item ->
        val route = AppleCatalogBrowseRoute.parse(item.browseId)
        val old = oldById[item.browseId]?.singleOrNull()
        val artwork = if (route?.kind == ItunesCatalogItemType.ALBUM &&
            old?.browseId == item.browseId
        ) appleKeepVerifiedArtworkAcrossPaging(item.artworkUri, old.artworkUri)
        else item.artworkUri
        if (artwork != item.artworkUri) item.copy(artworkUri = artwork) else item
    }
}
