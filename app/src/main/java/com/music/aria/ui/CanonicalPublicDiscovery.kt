package com.music.aria.ui

import com.music.aria.data.catalog.metadata.isDescriptivePublicPlaylistTitle
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist
import com.music.aria.data.catalog.metadata.canonicalStreamingTitleIsSafe
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import java.time.LocalDate
import java.util.Locale

/**
 * Public release discovery is independent of the user's indexed recordings.
 * MusicBrainz is metadata only; these entries never create Song or MediaAsset.
 */
internal fun canonicalPublicReleaseRows(
    hits: List<MusicBrainzReleaseGroupHit>,
    fromIsoDate: String,
    throughIsoDate: String,
): List<CanonicalCatalogSearchRow> {
    // A MusicBrainz source page can hold 100 raw records. Its first 40
    // verified rows may all be Singles even when the final row is the only
    // real Album. Reserve both exact source-typed formats before clipping
    // the *viewport sample*. The offset still advances by all raw rows.
    val flow = CatalogDecisionTrace.begin(com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ,
        CatalogEditorialSurface.HOME, "mb_home_filter")
    val eligible = canonicalPublicTypedReleaseRows(hits, { date ->
        date != null && date.length == 10 && date >= fromIsoDate &&
            date <= throughIsoDate && runCatching { LocalDate.parse(date) }.isSuccess
    }, maxItems = hits.size, observation = flow)
    val anchors = listOfNotNull(
        eligible.firstOrNull { canonicalEditorialReleaseType(it) == "Album" },
        eligible.firstOrNull {
            canonicalEditorialReleaseType(it) in setOf("Single", "EP")
        },
    ).plus(musicBrainzHomeGenreAnchors(eligible)).distinctBy { it.musicBrainzId }
    val reserved = anchors.map { it.musicBrainzId }.toSet()
    val output = (anchors + eligible.asSequence()
        .filterNot { it.musicBrainzId in reserved }
        .take((40 - anchors.size).coerceAtLeast(0))
        .toList())
        .sortedWith(compareByDescending<CanonicalCatalogSearchRow> {
            it.releaseDate.orEmpty()
        }.thenBy { it.musicBrainzId })
    flow?.event("editorial_budget", "home_sample", eligible.size, output.size)
    return output
}

/**
 * An unknown or coarse source date is valid *catalogue* evidence, but an
 * invalid calendar value or known future month/day is not. This deliberately
 * does NOT upgrade a year/month to a day for "Lançamentos" or popularity.
 */
internal fun canonicalCatalogReleaseDateNotFuture(
    releaseDate: String?, todayIsoDate: String,
): Boolean {
    val today = runCatching { LocalDate.parse(todayIsoDate) }.getOrNull()
        ?: return false
    return canonicalCatalogReleaseDateNotFuture(releaseDate, today)
}

private fun canonicalCatalogReleaseDateNotFuture(
    releaseDate: String?, today: LocalDate,
): Boolean = when (releaseDate?.length) {
    null, 0 -> true
    4 -> runCatching { java.time.Year.parse(releaseDate).value <= today.year }
        .getOrDefault(false)
    7 -> runCatching {
        java.time.YearMonth.parse(releaseDate) <= java.time.YearMonth.from(today)
    }.getOrDefault(false)
    10 -> runCatching { LocalDate.parse(releaseDate) <= today }
        .getOrDefault(false)
    else -> false
}

/**
 * A genre is a historical browse category, NOT a world new-release chart.
 * MusicBrainz can know a real ReleaseGroup and artist credit while only knowing
 * its year/month, or no release date at all. Keep that incomplete evidence
 * unchanged instead of hiding the album or inventing a day of release.
 */
internal fun canonicalPublicGenreRows(
    hits: List<MusicBrainzReleaseGroupHit>,
    throughIsoDate: String,
    /** Initial genre viewport stays at 40; scroll continuations retain their full page. */
    maxItems: Int = 40,
): List<CanonicalCatalogSearchRow> {
    require(maxItems in 1..100)
    val today = runCatching { LocalDate.parse(throughIsoDate) }.getOrNull()
        ?: return emptyList()
    // Keep the entire bounded source response until format-aware sampling.
    // A pre-emptive 120-item cap can hide the only Album behind 120 Singles
    // even though the final genre viewport displays at most forty cards.
    val flow = CatalogDecisionTrace.begin(com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ,
        CatalogEditorialSurface.GENRE, "mb_genre_filter")
    val valid = canonicalPublicTypedReleaseRows(hits, { date ->
        canonicalCatalogReleaseDateNotFuture(date, today)
    }, maxItems = hits.size, observation = flow)
    // The world-news feed can simply lead with newest releases. A historical
    // genre page must NOT let 40 recent Singles crowd every Album out before
    // the editorial composer ever receives it.
    // The landing needs twelve distinct Album cards AFTER reserving up to
    // four real launches. Keep that headroom when the bounded sample permits;
    // never enlarge the network page or remove the independent Single/EP quota.
    val albumReserve = if (maxItems >= 28) 16 else 12
    val albumIds = valid.filter { canonicalEditorialReleaseType(it) == "Album" }
        .take(albumReserve).map { it.musicBrainzId }.toSet()
    val singleIds = valid.filter {
        canonicalEditorialReleaseType(it) in setOf("Single", "EP")
    }.take(12).map { it.musicBrainzId }.toSet()
    val selected = albumIds + singleIds
    val output = (valid.filter { it.musicBrainzId in selected } +
        valid.filterNot { it.musicBrainzId in selected }.take((maxItems - selected.size).coerceAtLeast(0)))
        .sortedWith(compareByDescending<CanonicalCatalogSearchRow> {
            it.releaseDate.orEmpty()
        }.thenBy { it.musicBrainzId })
        .take(maxItems)
    flow?.event("editorial_budget", "genre_sample", valid.size, output.size)
    return output
}

/** Common type, identity and credit gate for world and genre discovery. */
private fun canonicalPublicTypedReleaseRows(
    hits: List<MusicBrainzReleaseGroupHit>,
    acceptsDate: (String?) -> Boolean,
    maxItems: Int = 40,
    observation: CatalogDecisionTrace.Flow? = null,
): List<CanonicalCatalogSearchRow> {
    val seen = hashSetOf<String>()
    val reasons = if (observation != null) linkedMapOf<String, Int>() else null
    val output = hits.asSequence().filter { hit ->
        val reason = when {
            !acceptsDate(hit.firstReleaseDate) -> "date_outside_policy"
            hit.artistDisplay.isNullOrBlank() -> "missing_credit"
            !canonicalStreamingTitleIsSafe(hit.title) -> "title_outside_policy"
            !CanonicalEditorialDiscography.classify(hit.primaryType, hit.secondaryTypes).isPublishable -> "release_type_outside_policy"
            !seen.add(hit.musicBrainzId.lowercase(Locale.ROOT)) -> "duplicate_identity"
            else -> "eligible"
        }
        reasons?.let { it[reason] = (it[reason] ?: 0) + 1 }
        reason == "eligible"
    }
    .sortedWith(compareByDescending<MusicBrainzReleaseGroupHit> {
        it.firstReleaseDate.orEmpty()
    }.thenBy { it.musicBrainzId })
    .map { hit ->
        CanonicalCatalogSearchRow(
            musicBrainzId = hit.musicBrainzId.lowercase(Locale.ROOT),
            kind = CanonicalSearchKind.RELEASE_GROUP,
            title = hit.title,
            subtitle = hit.artistDisplay,
            releaseDate = hit.firstReleaseDate,
            releaseKind = hit.primaryType,
            secondaryTypes = hit.secondaryTypes,
            artworkUri = hit.artworkUri,
            editorialGenreTags = hit.editorialGenreTags,
        )
    }
    .take(maxItems)
    .toList()
    observation?.event("release_filter", "projected", hits.size, output.size)
    reasons?.forEach { (reason, count) -> observation?.event("release_decision", reason, input = count) }
    return output
}

/**
 * Editorial variety is a daily rotation of actual public releases, not a
 * fabricated recommendation or a claim about listeners' popularity.
 */
internal fun canonicalDailyPublicPicks(
    releases: List<CanonicalCatalogSearchRow>,
    todayIsoDate: String,
    limit: Int = 12,
): List<ShelfItem> =
    releases.asSequence()
        .filter { it.kind == CanonicalSearchKind.RELEASE_GROUP &&
            canonicalEditorialReleaseType(it) != null }
        .sortedWith(compareBy<CanonicalCatalogSearchRow> {
            (it.musicBrainzId + todayIsoDate).hashCode()
        }.thenBy { it.musicBrainzId })
        .take(limit.coerceIn(0, 24))
        .map {
            ShelfItem(it.title, it.subtitle.orEmpty(), it.artworkUri,
                null, canonicalNativeBrowseId(it))
        }.toList()

/** Static taxonomy is navigation, not invented audio, release, or chart rows. */
internal data class CanonicalExploreGenre(
    val tag: String,
    val title: String,
    val parentTag: String? = null,
    /** Unclassified native styles remain searchable but are not main genres. */
    val rootEligible: Boolean = true,
)

internal val canonicalExploreGenres = listOf(
    CanonicalExploreGenre("pop", "Pop"),
    CanonicalExploreGenre("rock", "Rock"),
    CanonicalExploreGenre("hip-hop", "Hip-hop"),
    CanonicalExploreGenre("electronic", "Eletrônica"),
    CanonicalExploreGenre("k-pop", "K-pop", "pop"),
    CanonicalExploreGenre("rnb", "R&B"),
    CanonicalExploreGenre("jazz", "Jazz"),
    // Promoted Explore shortcut, also a direct child of Rock.
    CanonicalExploreGenre("metal", "Metal", "rock"),
    CanonicalExploreGenre("classical", "Clássica"),
    CanonicalExploreGenre("folk", "Folk"),
    CanonicalExploreGenre("ambient", "Ambient"),
    CanonicalExploreGenre("punk", "Punk", "rock"),
    CanonicalExploreGenre("blues", "Blues"),
    CanonicalExploreGenre("country", "Country"),
    CanonicalExploreGenre("reggae", "Reggae"),
    CanonicalExploreGenre("soul", "Soul"),
    CanonicalExploreGenre("funk", "Funk"),
    CanonicalExploreGenre("disco", "Disco"),
    CanonicalExploreGenre("gospel", "Gospel"),
    CanonicalExploreGenre("mpb", "MPB"),
    CanonicalExploreGenre("samba", "Samba"),
    CanonicalExploreGenre("sertanejo", "Sertanejo"),
    CanonicalExploreGenre("forró", "Forró"),
    CanonicalExploreGenre("funk carioca", "Funk brasileiro"),
    CanonicalExploreGenre("bossa nova", "Bossa Nova"),
    CanonicalExploreGenre("salsa", "Salsa"),
    CanonicalExploreGenre("reggaeton", "Reggaeton"),
    CanonicalExploreGenre("j-pop", "J-pop", "pop"),
    CanonicalExploreGenre("c-pop", "C-pop", "pop"),
    CanonicalExploreGenre("t-pop", "T-pop", "pop"),
    CanonicalExploreGenre("v-pop", "V-pop", "pop"),
    CanonicalExploreGenre("j-rock", "J-rock", "rock"),
    CanonicalExploreGenre("filmi", "Filmi"),
    CanonicalExploreGenre("bhangra", "Bhangra"),
    CanonicalExploreGenre("dangdut", "Dangdut"),
    CanonicalExploreGenre("indian classical", "Clássica indiana"),
    CanonicalExploreGenre("afrobeats", "Afrobeats"),
    CanonicalExploreGenre("afrobeat", "Afrobeat"),
    CanonicalExploreGenre("amapiano", "Amapiano"),
    CanonicalExploreGenre("highlife", "Highlife"),
    CanonicalExploreGenre("latin pop", "Pop latino", "pop"),
    CanonicalExploreGenre("regional mexican", "Música regional mexicana"),
    CanonicalExploreGenre("bachata", "Bachata"),
    CanonicalExploreGenre("merengue", "Merengue"),
    CanonicalExploreGenre("cumbia", "Cumbia"),
    CanonicalExploreGenre("tango", "Tango"),
    CanonicalExploreGenre("axé", "Axé"),
    CanonicalExploreGenre("choro", "Choro"),
    CanonicalExploreGenre("frevo", "Frevo"),
    CanonicalExploreGenre("brega", "Brega"),
    CanonicalExploreGenre("carimbó", "Carimbó"),
    CanonicalExploreGenre("fado", "Fado"),
    CanonicalExploreGenre("flamenco", "Flamenco"),
    CanonicalExploreGenre("new age", "New Age"),
    CanonicalExploreGenre("experimental", "Experimental"),
    CanonicalExploreGenre("ska", "Ska"),
    CanonicalExploreGenre("arabic pop", "Pop árabe", "pop"),
    CanonicalExploreGenre("turkish pop", "Pop turco", "pop"),
    CanonicalExploreGenre("indian pop", "Pop indiano", "pop"),
    CanonicalExploreGenre("p-pop", "P-pop", "pop"),
    CanonicalExploreGenre("calypso", "Calypso"),
    CanonicalExploreGenre("soca", "Soca"),
    CanonicalExploreGenre("zouk", "Zouk"),
    CanonicalExploreGenre("kizomba", "Kizomba"),
    CanonicalExploreGenre("kuduro", "Kuduro"),
)

internal fun canonicalExploreGenreForBrowseId(
    browseId: String?, discovered: List<CanonicalExploreGenre> = emptyList(),
): CanonicalExploreGenre? =
    (canonicalAllExploreGenres + discovered).firstOrNull { browseId == canonicalGenreBrowseId(it) }

internal fun canonicalExploreGenreShelf(
    heading: String,
    verifiedCovers: Map<String, String> = emptyMap(),
    discovered: List<CanonicalExploreGenre> = emptyList(),
): HomeShelf =
    HomeShelf(heading, (canonicalExploreGenres + discovered.filter { it.parentTag == null && it.rootEligible }).distinctBy { it.tag }.map { genre ->
        ShelfItem(
            title = genre.title,
            subtitle = "",
            thumbnailUrl = verifiedCovers[genre.tag],
            videoId = null,
            browseId = "catalog:GENRE:${genre.tag}",
        )
    })

/** A valid public playlist can have a one-word title, but these are too
 * generic to fill a recommendation shelf. Keep them searchable by name.
 */
internal fun canonicalPublicPlaylistTitleIsDescriptive(title: String): Boolean =
    isDescriptivePublicPlaylistTitle(title)

/** Public playlists use their own ListenBrainz MBID, never ReleaseGroup identity. */
internal fun canonicalPublicPlaylistShelf(
    heading: String,
    playlists: List<ListenBrainzPublicPlaylist>,
): HomeShelf? = playlists.takeIf { it.isNotEmpty() }?.let { entries ->
    val curated = entries.asSequence()
        .filter { canonicalPublicPlaylistTitleIsDescriptive(it.title) }
        .distinctBy { it.title.trim().lowercase(java.util.Locale.ROOT) }
        .take(20).toList()
    if (curated.isEmpty()) return@let null
    HomeShelf(heading, curated.map { row ->
        ShelfItem(
            title = row.title,
            subtitle = row.creator,
            thumbnailUrl = row.artworkUrl,
            videoId = null,
            browseId = row.browseId,
        )
    })
}

internal fun canonicalPublicGenreReleaseShelf(
    genre: CanonicalExploreGenre,
    rows: List<CanonicalCatalogSearchRow>,
): HomeShelf? = rows.takeIf { it.isNotEmpty() }?.let { available ->
    HomeShelf("Lançamentos", available.map { row ->
        ShelfItem(row.title, row.subtitle.orEmpty(), row.artworkUri, null,
            canonicalNativeBrowseId(row))
    })
}

/**
 * Apple's genre editorial rhythm on the existing native HomeScreen, but only
 * using real MusicBrainz ReleaseGroup identities. No playlists, stations,
 * top-songs or popularity rankings can be inferred from genre tags alone.
 *
 * Each card occurs in exactly one shelf. A deterministic daily highlight order
 * provides variety without telling the listener it is a measured chart.
 */
internal fun canonicalGenreRecentCount(rows: List<CanonicalCatalogSearchRow>, todayIsoDate: String): Int =
    rows.asSequence().filter { it.kind == CanonicalSearchKind.RELEASE_GROUP &&
        canonicalEditorialReleaseType(it) != null &&
        canonicalHomeReleaseIsRecent(it.releaseDate, todayIsoDate, maxAgeDays = 180L) }
        .distinctBy { it.musicBrainzId.lowercase(Locale.ROOT) }.count()

/** The repair trigger measures the actual dedicated album rail, not the raw
 * count of Album rows that may be consumed by other editorial functions. */
internal fun canonicalGenreNeedsAlbumRepair(
    genre: CanonicalExploreGenre,
    rows: List<CanonicalCatalogSearchRow>,
    todayIsoDate: String,
): Boolean = canonicalGenreAlbumCoverage(genre, rows, todayIsoDate) < 12

private fun canonicalGenreAlbumCoverage(
    genre: CanonicalExploreGenre,
    rows: List<CanonicalCatalogSearchRow>,
    todayIsoDate: String,
): Int = canonicalGenreEditorialShelves(genre, rows, todayIsoDate)
    .firstOrNull { it.catalogRole == CatalogShelfRole.GENRE_ALBUMS }?.items?.size ?: 0

/** A bounded Album-only follow-up may improve coverage but cannot erase the
 * verified recent-release floor or lower the prior dedicated singles floor.
 * Used by both Android and the live diagnostic. */
internal fun canonicalGenreImprovedAlbumRows(
    genre: CanonicalExploreGenre,
    previous: List<CanonicalCatalogSearchRow>,
    hits: List<MusicBrainzReleaseGroupHit>,
    albumHits: List<MusicBrainzReleaseGroupHit>,
    todayIsoDate: String,
): List<CanonicalCatalogSearchRow>? {
    val enriched = canonicalPublicGenreRows(hits + albumHits.filter {
        CanonicalEditorialDiscography.classify(it.primaryType, it.secondaryTypes).isPublishable &&
            it.primaryType == "Album"
    }, todayIsoDate)
    val before = canonicalGenreEditorialShelves(genre, previous, todayIsoDate)
        .associate { it.catalogRole to it.items.size }
    val after = canonicalGenreEditorialShelves(genre, enriched, todayIsoDate)
        .associate { it.catalogRole to it.items.size }
    fun count(counts: Map<CatalogShelfRole?, Int>, role: CatalogShelfRole): Int = counts[role] ?: 0
    if (count(after, CatalogShelfRole.GENRE_ALBUMS) <= count(before, CatalogShelfRole.GENRE_ALBUMS)) return null
    for ((role, floor) in listOf(CatalogShelfRole.GENRE_RELEASES to 4,
        CatalogShelfRole.GENRE_SINGLES_EPS to 4)) {
        if (count(after, role) < minOf(floor, count(before, role))) return null
    }
    return enriched
}

internal fun canonicalGenreEditorialShelves(
    genre: CanonicalExploreGenre,
    rows: List<CanonicalCatalogSearchRow>,
    todayIsoDate: String,
    playlists: List<ListenBrainzPublicPlaylist> = emptyList(),
    releasesHeading: String = "Lançamentos",
): List<HomeShelf> {
    val playlistShelf = canonicalPublicPlaylistShelf("Playlists", playlists)
        ?.copy(catalogRole = CatalogShelfRole.GENRE_PUBLIC_PLAYLISTS)
    val eligible = rows.asSequence()
        .filter { it.kind == CanonicalSearchKind.RELEASE_GROUP &&
            canonicalEditorialReleaseType(it) != null &&
            !it.subtitle.isNullOrBlank() &&
            canonicalStreamingTitleIsSafe(it.title) &&
            // This composer also receives cached rows directly. Never
            // trust lexical year/month comparisons to validate calendars.
            canonicalCatalogReleaseDateNotFuture(it.releaseDate, todayIsoDate) }
        .distinctBy { it.musicBrainzId.lowercase(Locale.ROOT) }
        .sortedWith(compareByDescending<CanonicalCatalogSearchRow> { it.releaseDate.orEmpty() }
            .thenBy { it.musicBrainzId })
        .toList()
    if (eligible.isEmpty()) return listOfNotNull(playlistShelf)
    // Reserve at least one genuine entry for each evidence-backed category
    // before the hero uses all the limited results from a sparse tag search.
    // Every MusicBrainz ReleaseGroup still appears in at most one section.
    val assigned = mutableSetOf<String>()
    fun take(candidates: List<CanonicalCatalogSearchRow>, limit: Int, diverse: Boolean = false): List<CanonicalCatalogSearchRow> {
        val available = candidates.filter { it.musicBrainzId.lowercase(Locale.ROOT) !in assigned }
        val picked = if (diverse) editorialDiversePrefix(available, limit) { editorialCreditKey(it.subtitle) }
            else available.take(limit)
        picked.forEach { assigned += it.musicBrainzId.lowercase(Locale.ROOT) }
        return picked
    }
    fun shelf(title: String, rows: List<CanonicalCatalogSearchRow>, role: CatalogShelfRole): HomeShelf? =
        rows.takeIf { it.isNotEmpty() }?.let { available ->
            HomeShelf(title, available.map { row ->
                ShelfItem(row.title, row.subtitle.orEmpty(), row.artworkUri, null,
                    canonicalNativeBrowseId(row))
            }, catalogRole = role)
        }

    val freshSince = runCatching {
        LocalDate.parse(todayIsoDate).minusDays(180).toString()
    }.getOrDefault(todayIsoDate)
    val fresh = eligible.filter { row ->
        row.releaseDate?.let { it.length == 10 && it >= freshSince } == true
    }
    val albums = eligible.filter { canonicalEditorialReleaseType(it) == "Album" }
    val singles = eligible.filter {
        canonicalEditorialReleaseType(it) in setOf("Single", "EP")
    }
    val featured = eligible.sortedWith(
        compareByDescending<CanonicalCatalogSearchRow> { !it.artworkUri.isNullOrBlank() }
            .thenBy { (it.musicBrainzId + todayIsoDate).hashCode() }
            .thenBy { it.musicBrainzId },
    )
    // Reserve the explicit four-release target before discovery consumes
    // date-verified launches. Never substitute an old release for a recent one.
    val launchSeed = take(fresh, if (eligible.size >= 12) 4 else 1)
    // A full landing must not spend its album budget on the launch/discovery
    // rails first. With at least 24 distinct releases there is room for four
    // launches, twelve albums, four singles/EPs and four discovery cards.
    // Sparse landings retain the original one-per-format reservation.
    val fullLanding = eligible.size >= 24
    val albumSeed = take(albums, if (fullLanding) 12 else 1, diverse = fullLanding)
    val singleSeed = take(singles, if (fullLanding) 4 else 1, diverse = fullLanding)
    val discoveries = take(featured, if (eligible.size >= 12) 4 else 2, diverse = true)
    val launches = launchSeed + take(fresh, 12 - launchSeed.size)
    val albumShelf = albumSeed + take(albums, 16 - albumSeed.size, diverse = true)
    val singleShelf = singleSeed + take(singles, 16 - singleSeed.size, diverse = true)
    val more = take(eligible, 16, diverse = true)
    // The detail heading already names the genre: don't append ' · Rock'
    // to each shelf. Missing evidence omits that shelf, not a fake release.
    return listOfNotNull(
        shelf("Para descobrir", discoveries, CatalogShelfRole.GENRE_DISCOVERY),
        shelf(releasesHeading, launches, CatalogShelfRole.GENRE_RELEASES),
        playlistShelf,
        shelf("Álbuns", albumShelf, CatalogShelfRole.GENRE_ALBUMS),
        shelf("Singles e EPs", singleShelf, CatalogShelfRole.GENRE_SINGLES_EPS),
        shelf("Mais para explorar", more, CatalogShelfRole.GENRE_MORE),
    )
}

/**
 * Keep the historical MusicBrainz shelves and independent ListenBrainz
 * playlists together without inflating AriaApp's Compose method.
 * Failure of one remote source cannot blank verified rows from the other.
 */
internal fun canonicalGenreDisplayState(
    genre: CanonicalExploreGenre?,
    current: com.music.aria.data.model.UiState<List<CanonicalCatalogSearchRow>>,
    playlists: List<ListenBrainzPublicPlaylist>,
    todayIsoDate: String,
): com.music.aria.data.model.UiState<List<HomeShelf>> {
    val playlist = canonicalPublicPlaylistShelf("Playlists", playlists)
    return when (current) {
        com.music.aria.data.model.UiState.Loading ->
            if (playlist != null) com.music.aria.data.model.UiState.Success(listOf(playlist))
            else com.music.aria.data.model.UiState.Loading
        is com.music.aria.data.model.UiState.Error ->
            if (playlist != null) com.music.aria.data.model.UiState.Success(listOf(playlist))
            else current
        is com.music.aria.data.model.UiState.Success -> {
            val shelves = genre?.let {
                canonicalGenreEditorialShelves(it, current.data, todayIsoDate, playlists)
            }.orEmpty()
            if (shelves.isEmpty()) {
                com.music.aria.data.model.UiState.Error(
                    "Não encontramos lançamentos verificados para este gênero.",
                )
            } else com.music.aria.data.model.UiState.Success(shelves)
        }
    }
}

/** One small release page is not enough to populate a diverse public Home.
 * Prefer broadening the real MusicBrainz query before claiming the feed is complete. */
internal fun canonicalPublicNeedsMoreEditorialRows(
    rows: List<CanonicalCatalogSearchRow>,
): Boolean {
    val typed = rows.filter {
        it.kind == CanonicalSearchKind.RELEASE_GROUP &&
            canonicalEditorialReleaseType(it) != null
    }
    return typed.size < 30 ||
        typed.none { canonicalEditorialReleaseType(it) == "Album" } ||
        typed.none { canonicalEditorialReleaseType(it) in setOf("Single", "EP") }
}

/**
 * Only a source-owned, day-precise date within the last 90 days can enter
 * the global Home's chronological Launches shelf. Year-only/month-only
 * MusicBrainz metadata remains valid for search, genres and archive discovery,
 * but claiming a specific recent launch from it would fabricate precision.
 * This is NOT a popularity or chart ranking.
 */
internal fun canonicalHomeReleaseIsRecent(
    releaseDate: String?, todayIsoDate: String, maxAgeDays: Long = 90L,
): Boolean {
    if (maxAgeDays < 0L || releaseDate?.length != 10) return false
    val date = runCatching { LocalDate.parse(releaseDate) }.getOrNull() ?: return false
    val today = runCatching { LocalDate.parse(todayIsoDate) }.getOrNull() ?: return false
    return !date.isAfter(today) && !date.isBefore(today.minusDays(maxAgeDays))
}

/** Independent public metadata never becomes a playable song without an asset. */
internal fun canonicalHomeWithWorldwideEditorial(
    localShelves: List<HomeShelf>,
    worldwideReleases: List<CanonicalCatalogSearchRow>,
    releasesHeading: String,
    picksHeading: String,
    trendingHeading: String,
    worldwideTrending: HomeShelf?,
    todayIsoDate: String,
    albumsHeading: String = "Álbuns",
    singlesHeading: String = "Singles e EPs",
    moreHeading: String = "Mais",
    community: HomeShelf? = null,
    personal: HomeShelf? = null,
    publicPlaylists: HomeShelf? = null,
    /** Home worldwide discovery does not repeat the genre discography grid. */
    globalDiscoveryHeading: String? = null,
): List<HomeShelf> {
    val shelves = localShelves.toMutableList()
    // Remove visual duplicates from an editorial feed, not from the canonical
    // catalog. Different MusicBrainz editions keep their real MBIDs in search.
    val publicRows = worldwideReleases.asSequence()
        .filter { it.kind == CanonicalSearchKind.RELEASE_GROUP &&
            canonicalEditorialReleaseType(it) != null &&
            canonicalCatalogReleaseDateNotFuture(it.releaseDate, todayIsoDate) }
        .distinctBy { it.musicBrainzId.lowercase(Locale.ROOT) }
        .sortedWith(
            compareByDescending<CanonicalCatalogSearchRow> { it.releaseDate.orEmpty() }
                .thenByDescending { !it.artworkUri.isNullOrBlank() }
                .thenBy { it.musicBrainzId },
        )
        .distinctBy { (it.title.trim() + "|" + it.subtitle.orEmpty().trim()).lowercase(Locale.ROOT) }
        .toList()
    val selected = mutableSetOf<String>()
    fun item(row: CanonicalCatalogSearchRow): ShelfItem =
        ShelfItem(row.title, row.subtitle.orEmpty(), row.artworkUri,
            null, canonicalNativeBrowseId(row))
    fun unique(cards: List<ShelfItem>): List<ShelfItem> = cards.filter { card ->
        val id = card.browseId ?: return@filter false
        selected.add(id)
    }
    // Reserve real album and single evidence even for a sparse historical
    // archive. Otherwise daily rotation consumes the only two archived
    // releases before their proper format shelves can present them.
    val genuinelyRecent = publicRows.filter {
        canonicalHomeReleaseIsRecent(it.releaseDate, todayIsoDate)
    }
    // With enough releases reserve distinct formats for a full Home, but do
    // not force an invented fresh-launch shelf to fill a section quota.
    // A single verified recent ReleaseGroup must not disappear from the
    // Launches shelf just because the Home reserves format diversity and a
    // generic More card from a much larger *historical* source snapshot.
    // The protected row remains one source-owned, exact-dated identity;
    // it is not popularity evidence and cannot be shown twice.
    val launchOrder = compareByDescending<CanonicalCatalogSearchRow> {
        !it.artworkUri.isNullOrBlank()
    }.thenByDescending { it.releaseDate.orEmpty() }
        .thenBy { it.musicBrainzId }
    val protectedLaunch = genuinelyRecent.sortedWith(launchOrder).firstOrNull()
    val protectedId = protectedLaunch?.musicBrainzId
    val supportsFive = publicRows.size >= 5 || genuinelyRecent.isEmpty()
    // Reserving the oldest identity as the FIRST Album/Single card was
    // technically diverse but visually weak: an ancient, coverless record
    // could lead a category despite newer, source-owned cover evidence.
    // This is presentation quality, NOT a claim of popularity or a chart.
    val formatAnchorOrder = compareByDescending<CanonicalCatalogSearchRow> {
        !it.artworkUri.isNullOrBlank()
    }.thenByDescending { it.releaseDate.orEmpty() }
        .thenBy { it.musicBrainzId }
    val reservable = publicRows.filterNot { it.musicBrainzId == protectedId }
        .sortedWith(formatAnchorOrder)
    val reservedAlbum = if (supportsFive) reservable.firstOrNull {
        canonicalEditorialReleaseType(it) == "Album"
    } else null
    val reservedSingle = if (supportsFive) reservable.firstOrNull {
        canonicalEditorialReleaseType(it) in setOf("Single", "EP")
    } else null
    val hasRealChartOrCommunity = worldwideTrending?.items?.isNotEmpty() == true ||
        community?.items?.isNotEmpty() == true
    val reservedMore = if (supportsFive && !hasRealChartOrCommunity) {
        reservable.firstOrNull {
            it.musicBrainzId != reservedAlbum?.musicBrainzId &&
                it.musicBrainzId != reservedSingle?.musicBrainzId
        }
    } else null
    val reservedIds = listOfNotNull(reservedAlbum, reservedSingle, reservedMore)
        .map(::canonicalNativeBrowseId).toSet()
    val launchCandidates = genuinelyRecent.filterNot {
        canonicalNativeBrowseId(it) in reservedIds
    }.sortedWith(launchOrder)
    if (launchCandidates.isNotEmpty()) {
        // Reserve independently verified Albums and Singles, but never fill
        // "Lançamentos" with historic works merely to complete a carousel.
        val launchCount = if (launchCandidates.size <= 10)
            maxOf(1, launchCandidates.size / 2)
        else minOf(10, launchCandidates.size / 3)
        val launches = unique(launchCandidates.take(launchCount).map(::item))
        val index = shelves.indexOfFirst { it.matchesCatalogRole(CatalogShelfRole.HOME_RELEASES, releasesHeading) }
        if (index >= 0) shelves[index] = shelves[index].copy(items = launches, catalogRole = CatalogShelfRole.HOME_RELEASES)
        else shelves.add(0, HomeShelf(releasesHeading, launches, catalogRole = CatalogShelfRole.HOME_RELEASES))
    } else {
        // No verified recent album: keep personal offline cards but discard
        // an old source group accidentally labeled as a fresh global launch.
        val index = shelves.indexOfFirst { it.matchesCatalogRole(CatalogShelfRole.HOME_RELEASES, releasesHeading) }
        if (index >= 0) {
            val personal = shelves[index].items.filter { card ->
                val id = card.browseId.orEmpty()
                id.startsWith("local:") || id.startsWith("server:") ||
                    id.startsWith("downloads:")
            }
            if (personal.isEmpty()) shelves.removeAt(index)
            else shelves[index] = shelves[index].copy(items = personal)
            personal.mapNotNull { it.browseId }.forEach(selected::add)
        }
    }

    val picksIndex = shelves.indexOfFirst { it.title == picksHeading }
    val existingPicks = shelves.getOrNull(picksIndex).takeIf { picksIndex >= 0 }?.items.orEmpty()
    // "Escolha a dedo" may contain genuine user-selected local/server
    // assets. It must never silently absorb a deterministic public-release
    // hash rotation and imply human curation or listening popularity.
    val actualPicks = unique(existingPicks.distinctBy { it.browseId }.take(16))
    if (picksIndex >= 0) {
        if (actualPicks.isNotEmpty()) shelves[picksIndex] =
            shelves[picksIndex].copy(items = actualPicks)
        else shelves.removeAt(picksIndex)
    }
    // Unknown but verified catalog records belong to an explicitly named
    // discovery rail, not a faux handpicked recommendation. Keep this
    // sampling small so source-typed Album and Single shelves have room.
    val discoveryCandidates = publicRows.filterNot {
        canonicalNativeBrowseId(it) in selected ||
            canonicalNativeBrowseId(it) in reservedIds
    }
    val genreAnchors = musicBrainzHomeGenreAnchors(discoveryCandidates).take(5)
    val genreAnchorIds = genreAnchors.map { it.musicBrainzId }.toSet()
    val availableDiscovery = (genreAnchors.map(::item) + canonicalDailyPublicPicks(
        discoveryCandidates.filterNot { it.musicBrainzId in genreAnchorIds },
        todayIsoDate, limit = 8 - genreAnchors.size,
    )).sortedWith(compareByDescending<ShelfItem> { !it.thumbnailUrl.isNullOrBlank() })
    val discovery = unique(availableDiscovery.distinctBy { it.browseId })
    if (discovery.isNotEmpty())
        shelves.add(minOf(1, shelves.size), HomeShelf("Para descobrir", discovery, catalogRole = CatalogShelfRole.HOME_DISCOVERY))

    // "Em alta" is ONLY upstream ListenBrainz evidence or verified local
    // listening evidence already present. Recent release dates are not charts.
    if (worldwideTrending != null && worldwideTrending.items.isNotEmpty()) {
        val index = shelves.indexOfFirst { it.title == trendingHeading }
        if (index >= 0) shelves[index] = worldwideTrending
        else shelves.add(minOf(2, shelves.size), worldwideTrending)
    }
    // All-time community observations remain useful discovery evidence, but
    // must NEVER masquerade as a current weekly "Em alta" chart. If a fresh
    // weekly chart is available, don't render the same ranked songs twice.
    if (worldwideTrending == null && community?.items?.isNotEmpty() == true &&
        community.title.isNotBlank()
    ) shelves.add(minOf(2, shelves.size), community)
    // Home is a global discovery feed; public playlists have their own
    // provenance and must not suppress separately verified Singles and EPs.
    publicPlaylists?.takeIf { it.items.isNotEmpty() }?.let { shelf ->
        shelves.add(minOf(3, shelves.size), shelf)
    }
    fun appendPublic(heading: String, rows: List<CanonicalCatalogSearchRow>, role: CatalogShelfRole? = null) {
        // Pagination may supply hundreds of valid releases, but earlier
        // Home shelves already consumed a leading prefix. Take twelve
        // *unassigned* source IDs, not twelve raw candidates followed by
        // deduplication, or a well-stocked catalog can render a nearly
        // empty Album/Single carousel.
        val available = rows.asSequence().map(::item)
            .filter { card ->
                val id = card.browseId
                id != null && id !in selected
            }
            .distinctBy { it.browseId }
            .take(36)
            .toList()
        // Discovery and format rails are not observed charts. Keep the
        // reserved lead but prefer different credits inside a bounded window.
        val cards = unique(editorialDiversePrefix(available, 12) {
            editorialCreditKey(it.subtitle)
        })
        if (cards.isNotEmpty()) shelves.add(HomeShelf(heading, cards, catalogRole = role))
    }
    val unused = publicRows.filterNot {
        canonicalNativeBrowseId(it) in selected ||
            it.musicBrainzId == reservedMore?.musicBrainzId
    }
    if (globalDiscoveryHeading != null) {
        // Unlike genre detail, Home mixes verified release types in a single
        // worldwide discovery shelf. Reserve one album and one single when
        // available, and never reuse the dedicated More item.
        appendPublic(globalDiscoveryHeading,
            listOfNotNull(reservedAlbum, reservedSingle) + unused)
    } else {
        appendPublic(albumsHeading,
            listOfNotNull(reservedAlbum) + unused.filter {
                canonicalEditorialReleaseType(it) == "Album"
            }, CatalogShelfRole.HOME_ALBUMS)
        val unusedSingles = publicRows.filterNot {
            canonicalNativeBrowseId(it) in selected ||
                it.musicBrainzId == reservedMore?.musicBrainzId
        }
        appendPublic(singlesHeading,
            listOfNotNull(reservedSingle) + unusedSingles.filter {
                canonicalEditorialReleaseType(it) in setOf("EP", "Single")
            }, CatalogShelfRole.HOME_SINGLES_EPS)
    }
    appendPublic(moreHeading,
        listOfNotNull(reservedMore) + publicRows.filterNot { canonicalNativeBrowseId(it) in selected }, CatalogShelfRole.HOME_MORE)
    // A personal, account-verified ListenBrainz recommendation is not a genre
    // or public popularity claim. Never put it in Explore's taxonomy grid.
    personal?.takeIf { it.title.isNotBlank() && it.items.isNotEmpty() }?.let { personalShelf ->
        selected.addAll(shelves.flatMap { shelf -> shelf.items.mapNotNull { it.browseId } })
        val uniquePersonal = personalShelf.items.filter { item ->
            val id = item.browseId ?: return@filter false
            selected.add(id)
        }
        if (uniquePersonal.isNotEmpty()) {
            shelves.add(personalShelf.copy(items = uniquePersonal))
        }
    }

    return if (publicRows.isEmpty() && worldwideTrending == null) shelves
        else shelves.filter { it.items.isNotEmpty() }
}


/**
 * Genres belong to Explore's first viewport, not beyond the community and
 * personal feeds. Keep releases first when genuinely public; otherwise make
 * categories the first shelf. The existing native HomeScreen renders all cards.
 */
internal fun canonicalExploreDiscoveryShelves(
    editorial: List<HomeShelf>,
    releasesHeading: String,
    genres: HomeShelf,
    personal: HomeShelf?,
): List<HomeShelf> {
    val lead = editorial.firstOrNull()
    val hasPublicReleaseLead = lead != null && lead.title == releasesHeading &&
        lead.items.isNotEmpty() && lead.items.all { item ->
            val id = item.browseId.orEmpty()
            id.startsWith("catalog:RELEASE_GROUP:") ||
                id.startsWith("catalog:RELEASE:")
        }
    return buildList {
        if (hasPublicReleaseLead && lead != null) add(lead)
        add(genres)
        addAll(if (hasPublicReleaseLead) editorial.drop(1) else editorial)
        personal?.takeIf { it.items.isNotEmpty() }?.let(::add)
    }
}
