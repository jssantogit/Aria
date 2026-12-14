package com.music.aria.ui

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearch
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchResult
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit
import com.music.aria.ui.screens.CanonicalCatalogSearchRow

/**
 * Shared, bounded source-cursor scanner for MusicBrainz Home discovery and its
 * live CI observation. Counts *raw* source positions even when the editorial
 * filter rejects a page, while keeping only distinct source-owned identities.
 * No ranking, cover or artist popularity is inferred from search order.
 */
internal data class MusicBrainzRecentEditorialScan(
    val rows: List<CanonicalCatalogSearchRow>,
    val attempts: Int,
    val sourcePositions: Int,
    val parsedRows: Int,
    val cursorRemaining: Boolean,
    val sourceFailure: Boolean,
    /** Exact source-owned cursor to resume, including the failed offset on retry. */
    val nextOffset: Int?,
)

internal suspend fun scanMusicBrainzRecentEditorial(
    source: MusicBrainzCatalogSearch,
    fromIsoDate: String,
    throughIsoDate: String,
    maxPages: Int = 3,
    pageSize: Int = 100,
    /** Supports one-page scroll loads without treating filtered item counts as offsets. */
    startOffset: Int = 0,
    onSourcePage: (List<MusicBrainzReleaseGroupHit>) -> Unit = {},
    /** Extra unranked Home rail only; never the recent-release landing. */
    includeCoarseDatesForUnrankedHome: Boolean = false,
): MusicBrainzRecentEditorialScan {
    require(maxPages in 1..5 && pageSize in 1..100 && startOffset >= 0)
    val flow = CatalogDecisionTrace.begin(com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ,
        CatalogEditorialSurface.HOME, "mb_home_scan")
    val admitted = LinkedHashMap<String, CanonicalCatalogSearchRow>()
    var offset = startOffset
    var resumeOffset: Int? = null
    var attempts = 0
    var sourcePositions = 0
    var parsedRows = 0
    var cursorRemaining = false
    var sourceFailure = false
    for (batch in 0 until maxPages) {
        attempts++
        val result = CatalogDecisionTrace.within(flow) {
            source.searchRecentReleaseGroups(fromIsoDate, throughIsoDate, limit = pageSize, offset = offset)
        }
        val page = (result as?
            MusicBrainzCatalogSearchResult.Success<MusicBrainzReleaseGroupHit>)
            ?.page
        if (page == null || !canonicalGenreRawPageValid(page, offset, pageSize)) {
            // An interrupted/invalid page is NOT proof of a completed feed.
            // Retry exactly the last requested raw offset, never items.size.
            sourceFailure = true
            resumeOffset = offset
            break
        }
        sourcePositions += page.consumedCount
        parsedRows += page.items.size
        onSourcePage(page.items)
        val selected = CatalogDecisionTrace.within(flow) { if (includeCoarseDatesForUnrankedHome) {
            // The original Home continues to demand day-precise dates.
            // Only an explicitly unranked supplemental catalogue rail may
            // show source-owned year/month/unknown dates without inventing a
            // day, chart rank or a source relationship.
            if (page.items.isEmpty()) emptyList()
            else canonicalPublicGenreRows(
                page.items, throughIsoDate, maxItems = page.items.size,
            )
        } else canonicalPublicReleaseRows(page.items, fromIsoDate, throughIsoDate) }
        val before = admitted.size
        selected.forEach { row -> admitted.putIfAbsent(row.musicBrainzId, row) }

        flow?.event("home_page", "admitted", page.consumedCount, admitted.size - before,
            counts = mapOf("parsedRows" to page.items.size, "selectedRows" to selected.size, "offset" to offset))
        val next = page.nextOffset
        cursorRemaining = next != null && next > offset
        resumeOffset = next?.takeIf { it > offset }
        if (!canonicalPublicNeedsMoreEditorialRows(admitted.values.toList()) ||
            !cursorRemaining
        ) break
        offset = requireNotNull(next)
    }
    flow?.event("home_scan", if (sourceFailure) "partial" else "settled", sourcePositions, admitted.size,
        counts = mapOf("parsedRows" to parsedRows, "attempts" to attempts, "hasNext" to if (resumeOffset != null) 1 else 0))
    return MusicBrainzRecentEditorialScan(
        admitted.values.toList(), attempts, sourcePositions,
        parsedRows, cursorRemaining, sourceFailure, resumeOffset,
    )
}

/** Conservative positive genre evidence for the Home parity audit. Only
 * displayed, source-owned ReleaseGroup IDs count. A single cross-tagged
 * release cannot satisfy several diversity slots. */
internal fun musicBrainzHomeVerifiedGenreCount(
    sourceTagsByMbid: Map<String, Set<String>>,
    displayedBrowseIds: Set<String>,
): Int {
    val aliases = musicBrainzHomeGenreAliases.values.toList()
    val visible = sourceTagsByMbid.filterKeys {
        "catalog:RELEASE_GROUP:$it" in displayedBrowseIds
    }
    // Maximum bipartite matching: each genre needs a distinct release.
    val matched = mutableMapOf<String, Int>()
    fun assign(genre: Int, visited: MutableSet<String>): Boolean {
        for ((id, tags) in visible) {
            if (tags.none { it in aliases[genre] } || !visited.add(id)) continue
            val previous = matched[id]
            if (previous == null || assign(previous, visited)) {
                matched[id] = genre
                return true
            }
        }
        return false
    }
    return aliases.indices.count { assign(it, mutableSetOf()) }
}


/** Same conservative taxonomy in the landing sampler and the live audit. */
private val musicBrainzHomeGenreAliases = linkedMapOf(
    "pop" to setOf("pop"), "rock" to setOf("rock"),
    "hip-hop" to setOf("hip hop", "hip-hop"),
    "electronic" to setOf("electronic", "electronica"), "jazz" to setOf("jazz"),
    "k-pop" to setOf("k-pop", "kpop"), "metal" to setOf("metal", "heavy metal"),
    "rnb" to setOf("r&b", "rhythm and blues", "rnb"),
    "folk" to setOf("folk"), "classical" to setOf("classical"),
)

/** Match distinct releases to distinct positively evidenced genres. The
 * augmenting path avoids wasting a multi-tagged release on a genre which
 * has another candidate. Source order is the deterministic tie-breaker. */
internal fun musicBrainzHomeGenreAnchors(
    rows: List<CanonicalCatalogSearchRow>,
): List<CanonicalCatalogSearchRow> {
    val candidates = rows.distinctBy { it.musicBrainzId }
    val aliases = musicBrainzHomeGenreAliases.values.toList()
    val matched = mutableMapOf<String, Int>()
    fun assign(genre: Int, visited: MutableSet<String>): Boolean {
        for (row in candidates) {
            if (row.editorialGenreTags.none { it in aliases[genre] } ||
                !visited.add(row.musicBrainzId)) continue
            val previous = matched[row.musicBrainzId]
            if (previous == null || assign(previous, visited)) {
                matched[row.musicBrainzId] = genre
                return true
            }
        }
        return false
    }
    aliases.indices.forEach { assign(it, mutableSetOf()) }
    return candidates.filter { it.musicBrainzId in matched }
}

internal data class MusicBrainzHomeGenreSupplement(
    val rows: List<CanonicalCatalogSearchRow>,
    val attempts: Int,
    val sourcePositions: Int,
    val parsedRows: Int,
    val sourceFailure: Boolean,
)

/** The worldwide date index often has no positive tags. A bounded, independent
 * historical tag query can supply honest discovery, but never manufacture
 * genre membership from the query alone or count a repeated identity twice.
 * It leaves every chronological pagination cursor untouched. */
internal suspend fun supplementMusicBrainzHomeGenres(
    source: MusicBrainzCatalogSearch,
    existing: List<CanonicalCatalogSearchRow>,
    todayIsoDate: String,
    onSourcePage: (List<MusicBrainzReleaseGroupHit>) -> Unit = {},
): MusicBrainzHomeGenreSupplement {
    val known = existing.associateByTo(linkedMapOf()) { it.musicBrainzId }
    var attempts = 0
    var positions = 0
    var parsed = 0
    var failed = false
    for ((tag, aliases) in musicBrainzHomeGenreAliases) {
        if (musicBrainzHomeGenreAnchors(known.values.toList()).size >= 5 ||
            attempts >= 6 || existing.isEmpty()) break
        // A multi-tagged release can only satisfy one diversity slot.
        // Skip this tag only if the remaining distinct releases can already
        // represent every positively evidenced genre, including this one.
        val current = known.values.toList()
        val evidenceGroups = musicBrainzHomeGenreAliases.values.count { group ->
            current.any { row -> row.editorialGenreTags.any { it in group } }
        }
        if (musicBrainzHomeGenreAnchors(current).size == evidenceGroups &&
            current.any { row -> row.editorialGenreTags.any { it in aliases } }
        ) continue
        attempts++
        val result = try {
            source.searchReleaseGroupsForTag(tag, limit = 20)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
            break
        }
        val page = (result as?
            MusicBrainzCatalogSearchResult.Success<MusicBrainzReleaseGroupHit>)?.page
        if (page == null || !canonicalGenreRawPageValid(page, 0, 20)) {
            failed = true
            break
        }
        positions += page.consumedCount
        parsed += page.items.size
        onSourcePage(page.items)
        if (page.items.isEmpty()) continue
        val eligible = canonicalPublicGenreRows(page.items, todayIsoDate, maxItems = 20)
            .filter { row -> row.editorialGenreTags.any { it in aliases } }
        // Keep a small number of distinct choices for the existing discovery
        // rail; the rest of this tag index is not the worldwide scroll cursor.
        eligible.filterNot { it.musicBrainzId in known }.take(2).forEach {
            known[it.musicBrainzId] = it
        }
    }
    return MusicBrainzHomeGenreSupplement(
        known.values.toList(), attempts, positions, parsed, failed,
    )
}

/** One bounded Home acquisition shared by Android and CI. A cold preview
 * contains only admitted source rows; its cursor stays private until settled.
 * A failed source window is not a completed six-hour landing. */
internal data class MusicBrainzHomeLanding(
    val rows: List<CanonicalCatalogSearchRow>,
    val paging: CanonicalHomePageSnapshot,
    val partial: Boolean,
)

internal suspend fun scanMusicBrainzHomeLanding(
    source: MusicBrainzCatalogSearch,
    date: java.time.LocalDate,
    onProgress: (List<CanonicalCatalogSearchRow>) -> Unit = {},
): MusicBrainzHomeLanding {
    val until = date.toString()
    val narrow = scanMusicBrainzRecentEditorial(source, date.minusDays(30).toString(),
        until, maxPages = 3)
    if (narrow.rows.isNotEmpty()) onProgress(narrow.rows)
    val wide = if (canonicalPublicNeedsMoreEditorialRows(narrow.rows))
        scanMusicBrainzRecentEditorial(source, date.minusDays(90).toString(),
            until, maxPages = 2) else null
    val combined = (narrow.rows + wide?.rows.orEmpty()).distinctBy { it.musicBrainzId }
    if (combined.isNotEmpty() && combined != narrow.rows) onProgress(combined)
    val historical = if (canonicalPublicNeedsMoreEditorialRows(combined))
        scanMusicBrainzRecentEditorial(source, date.minusDays(365).toString(),
            date.minusDays(91).toString(), maxPages = 1) else null
    val landing = (combined + historical?.rows.orEmpty()).distinctBy { it.musicBrainzId }
    if (landing.isNotEmpty() && landing != combined) onProgress(landing)
    val interrupted = listOfNotNull(narrow, wide, historical).any { it.sourceFailure }
    val supplemental = if (!interrupted) supplementMusicBrainzHomeGenres(source, landing, until) else null
    val rows = supplemental?.rows ?: landing
    val partial = interrupted || supplemental?.sourceFailure == true
    return MusicBrainzHomeLanding(rows,
        initialCanonicalHomePageSnapshot(until, narrow, wide, historical).copy(rows=rows, failed=partial),
        partial)
}

/** Original snapshot age, never the last failed attempt's time. */
/** A retained valid landing suppresses normal reloads, but not an explicitly
 * scheduled retry of an interrupted refresh. */
internal fun musicBrainzHomeShouldRefresh(now: Long, retryAt: Long, retainedFresh: Boolean): Boolean =
    if (retryAt > 0L) now >= retryAt else !retainedFresh

internal fun musicBrainzHomeLandingFresh(fetchedAt: Long, now: Long, originalLeaseCurrent: Boolean): Boolean =
    originalLeaseCurrent && fetchedAt > 0L && now >= fetchedAt &&
        now - fetchedAt < 6L * 60L * 60L * 1000L
