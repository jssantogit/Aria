package com.music.aria.ui

import com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialCandidate
import com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialQuery
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.ui.screens.discogsArtistDisplayName
import java.util.Locale

/**
 * Explicit UI taxonomy bridge. Discogs' Genre/Style membership is checked
 * against hydrated Master facts by the source adapter, not guessed from
 * app navigation labels or similar-sounding artist/release names.
 *
 * A partial category mapping is preferable to a false equivalence.
 */
internal fun discogsEditorialQueryForTag(tag: String): DiscogsEditorialQuery? {
    val genre = mapOf(
        "pop" to "Pop",
        "rock" to "Rock",
        "hip-hop" to "Hip Hop",
        "electronic" to "Electronic",
        "jazz" to "Jazz",
        "classical" to "Classical",
    )[tag]
    if (genre != null) return DiscogsEditorialQuery(genre, isStyle = false)
    val style = mapOf(
        "k-pop" to "K-Pop",
        "ambient" to "Ambient",
        "punk" to "Punk",
        "indie pop" to "Indie Pop",
        "dance-pop" to "Dance-pop",
        "art pop" to "Art Pop",
        "synthpop" to "Synth-pop",
        "alternative rock" to "Alternative Rock",
        "hard rock" to "Hard Rock",
        "progressive rock" to "Prog Rock",
        "post-rock" to "Post Rock",
        "trap" to "Trap",
        "drill" to "Drill",
        "boom bap" to "Boom Bap",
        "house" to "House",
        "techno" to "Techno",
        "trance" to "Trance",
        "drum and bass" to "Drum n Bass",
        "neo soul" to "Neo Soul",
        "contemporary r&b" to "Contemporary R&B",
        "bebop" to "Bop",
        "cool jazz" to "Cool Jazz",
        "jazz fusion" to "Fusion",
        "smooth jazz" to "Smooth Jazz",
        "heavy metal" to "Heavy Metal",
        "thrash metal" to "Thrash",
        "death metal" to "Death Metal",
        "black metal" to "Black Metal",
        "doom metal" to "Doom Metal",
        "baroque" to "Baroque",
        "chamber music" to "Chamber Music",
        "opera" to "Opera",
        "bluegrass" to "Bluegrass",
        "folk rock" to "Folk Rock",
        "dark ambient" to "Dark Ambient",
        "drone" to "Drone",
        "ambient techno" to "Ambient Techno",
        "hardcore punk" to "Hardcore",
        "post-punk" to "Post-Punk",
        "pop punk" to "Pop Punk",
    )[tag] ?: return null
    return DiscogsEditorialQuery(style, isStyle = true)
}


/**
 * A top-level app genre may span several *actual* Discogs Styles. Each
 * candidate is still checked against the hydrated Master's exact Styles
 * field; none of these labels is inferred from a release title or artist.
 *
 * In particular, Discogs has no umbrella Genre named Metal or R&B.
 * Never map Metal to its much broader Rock Genre or R&B to Funk / Soul.
 */
internal fun discogsEditorialQueriesForTag(tag: String): List<DiscogsEditorialQuery> {
    discogsEditorialQueryForTag(tag)?.let { return listOf(it) }
    if (tag == "conscious hip hop") return listOf(
        DiscogsEditorialQuery(
            sourceName = "Conscious", isStyle = true, requiredGenre = "Hip Hop",
        ),
    )
    val styles = when (tag) {
        "metal" -> listOf(
            "Heavy Metal", "Thrash", "Death Metal", "Black Metal", "Doom Metal",
        )
        "rnb" -> listOf(
            "Contemporary R&B", "Rhythm & Blues", "Neo Soul",
        )
        "folk" -> listOf("Folk", "Folk Rock", "Bluegrass")
        // These are direct source style names, not approximate genres.
        "indie folk" -> listOf("Indie Folk")
        "alternative r&b" -> listOf("Alternative R&B")
        else -> emptyList()
    }
    return styles.map { DiscogsEditorialQuery(it, isStyle = true) }
}

/**
 * The Discogs-only Home must be able to sample all of these real source
 * genres/styles before the earliest searches consume its limited shelf.
 * Top-level Metal / R&B / Folk are resolved to verified source Styles by
 * discogsEditorialQueriesForTag; a query result is still hydrated and checked.
 */
internal val discogsHomeDiscoveryTags = listOf(
    "pop", "rock", "hip-hop", "electronic", "jazz", "k-pop",
    "metal", "rnb", "folk",
)

/**
 * Reserve one discovery slot for each still-unqueried, independently
 * corroborated Discogs Style in an umbrella genre. Without this cap, the
 * first matching style (e.g. Heavy Metal) could fill all six slots and hide
 * Thrash, Death, Black and Doom Metal without ever consulting them.
 *
 * Empty styles surrender their reservation to later searches; no unknown
 * release or synthetic genre is added to fill the remaining slots.
 */
internal fun discogsMultiStylePageBudget(
    verifiedMasters: Int,
    remainingQueries: Int,
    totalSlots: Int = 6,
): Int {
    val available = (totalSlots - verifiedMasters).coerceAtLeast(0)
    if (available == 0) return 0
    return (available - remainingQueries.coerceAtLeast(0)).coerceIn(1, available)
}

internal fun discogsEditorialShelves(
    candidates: List<DiscogsEditorialCandidate>,
    home: Boolean = false,
    today: java.time.LocalDate = java.time.LocalDate.now(java.time.ZoneOffset.UTC),
): List<HomeShelf> {
    val unique = candidates
        .filter { it.releaseId in 1..999_999_999_999L &&
            it.masterId in 1..999_999_999_999L &&
            it.title.isNotBlank() && it.artist.isNotBlank()
        }
        .distinctBy { it.masterId }
        .sortedWith(compareByDescending<DiscogsEditorialCandidate> { it.year ?: 0 }
            .thenBy { it.masterId })
    // A release may legitimately occur both in discovery and the Album/EP
    // shelf, just as on the native Apple/MB UI. Only duplicate Masters inside
    // the *same* shelf are redundant. A global consumed-ID set silently
    // removes the Album shelf when its records appear in "Lançamentos" first.
    fun make(title: String, releases: List<DiscogsEditorialCandidate>, limit: Int, role: CatalogShelfRole): HomeShelf? {
        val items = releases.asSequence().distinctBy { it.masterId }
            .take(limit).map { release ->
            ShelfItem(
                title = release.title,
                subtitle = listOfNotNull(
                    discogsArtistDisplayName(release.artist),
                    release.year?.toString(),
                ).joinToString(" · "),
                thumbnailUrl = null, videoId = null, browseId = release.browseId,
            )
        }.toList()
        return items.takeIf { it.isNotEmpty() }?.let { HomeShelf(title, it, catalogRole = if (home) role else when (role) {
            CatalogShelfRole.HOME_RELEASES -> CatalogShelfRole.GENRE_RELEASES
            CatalogShelfRole.HOME_DISCOVERY -> CatalogShelfRole.GENRE_DISCOVERY
            CatalogShelfRole.HOME_ALBUMS -> CatalogShelfRole.GENRE_ALBUMS
            CatalogShelfRole.HOME_SINGLES_EPS -> CatalogShelfRole.GENRE_SINGLES_EPS
            CatalogShelfRole.HOME_MORE -> CatalogShelfRole.GENRE_MORE
            else -> null
        }) }
    }
    fun kind(release: DiscogsEditorialCandidate): Int {
        val tags = release.formats.map { it.lowercase(Locale.ROOT) }
        val album = "album" in tags
        val single = "single" in tags || "ep" in tags
        return when {
            album && !single -> 1
            single && !album -> 2
            else -> 0
        }
    }
    // Artist membership is the verified release's explicit artist ID,
    // NOT a claim of genre-wide popularity or a search by stage name.
    val artists = unique.asSequence()
        .flatMap { it.creditedArtists.asSequence() }
        .filter { (id, name) -> id in 1..999_999_999_999L && name.isNotBlank() }
        .distinctBy { it.first }
        // Distinct source artists may have the same visible Discogs stage
        // name after removing "(2)". Collapse duplicate cards in THIS
        // editorial shelf only; never merge or rewrite the source artist IDs.
        .distinctBy { (_, name) ->
            discogsArtistDisplayName(name).trim().lowercase(Locale.ROOT)
        }.take(12)
        .map { (id, name) ->
            ShelfItem(
                title = discogsArtistDisplayName(name),
                subtitle = "Artista",
                thumbnailUrl = null, videoId = null, browseId = "discogs:artist:$id",
            )
        }.toList()
    val artistShelf = artists.takeIf { it.isNotEmpty() }?.let {
        HomeShelf(if (home) "Artistas para descobrir" else "Artistas", it,
            catalogRole = if (home) CatalogShelfRole.HOME_MEMBER_ARTISTS else CatalogShelfRole.GENRE_MEMBER_ARTISTS)
    }
    // Keep the discovery hero even on a genuinely sparse landing, but
    // reserve the "more" rail for works not already represented above.
    // An extra section repeating the same Master IDs is not extra coverage.
    fun diverse(rows: List<DiscogsEditorialCandidate>, limit: Int) =
        editorialDiversePrefix(rows, limit) { release ->
            release.creditedArtists.firstOrNull()?.first?.takeIf { it > 0L }?.let { "id:$it" }
                ?: editorialCreditKey(release.artist)?.let { "credit:$it" }
        }
    val recent = unique.mapNotNull { candidate ->
        val date=candidate.mainEditionDate?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
        date?.takeIf { it >= today.minusDays(180) && it <= today }?.let { candidate to it }
    }.sortedByDescending { it.second }.map { it.first }
    val discovery = diverse(unique, 2)
    val albums = diverse(unique.filter { kind(it) == 1 }, 12)
    val singles = diverse(unique.filter { kind(it) == 2 }, 12)
    val shown = (discovery + albums + singles).map { it.masterId }.toSet()
    val more = unique.filterNot { it.masterId in shown }
    return listOfNotNull(
        // Full date evidence for the verified main edition only. Retain
        // distinct editorial roles, not a generic year-based recent claim.
        make("Edições recentes", recent, 12, CatalogShelfRole.HOME_RELEASES),
        make("Para descobrir", discovery, 2, CatalogShelfRole.HOME_DISCOVERY),
        make("Álbuns", albums, 12, CatalogShelfRole.HOME_ALBUMS),
        make("Singles e EPs", singles, 12, CatalogShelfRole.HOME_SINGLES_EPS),
        make("Mais para explorar", diverse(more, 12), 12, CatalogShelfRole.HOME_MORE),
        artistShelf,
    )
}

/** A failed refresh, even one with a few valid new records, cannot establish
 * that the previous landing disappeared. Retain its original lease and age;
 * a definitive authorization failure is never treated as a transient error. */
internal fun discogsRetainInterruptedLanding(
    authorizationFailed: Boolean,
    interrupted: Boolean,
    previousAt: Long,
    now: Long,
    previous: UiState<List<HomeShelf>>?,
    previousLeaseCurrent: Boolean,
): Boolean = !authorizationFailed && interrupted && previousLeaseCurrent &&
    (previous as? UiState.Success)?.data.orEmpty().isNotEmpty() &&
    discogsEditorialSnapshotReusable(previousAt, now, previous)
