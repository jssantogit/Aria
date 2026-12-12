package com.music.aria.ui

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey
import java.util.Locale

internal enum class CatalogEditorialSurface(val rolePrefix: String) {
    HOME("home/"), GENRE("genre/"),
}

/** Coverage is a composition diagnostic, not a popularity or affinity score. */
internal data class CatalogModuleCoverage(
    val identifiedCards: Int,
    val distinctDisplayCredits: Int,
)

internal fun catalogModuleCoverage(shelf: HomeShelf): CatalogModuleCoverage = CatalogModuleCoverage(
    identifiedCards = shelf.items.mapNotNull { it.browseId?.takeIf(String::isNotBlank) }.distinct().size,
    distinctDisplayCredits = shelf.items.mapNotNull {
        it.subtitle.trim().lowercase(Locale.ROOT).takeIf(String::isNotBlank)
    }.distinct().size,
)

private val discoveryRoles = setOf(CatalogShelfRole.HOME_DISCOVERY, CatalogShelfRole.GENRE_DISCOVERY)
private val moreRoles = setOf(CatalogShelfRole.HOME_MORE, CatalogShelfRole.GENRE_MORE)

/** Exact fragment identity. A native destination permits translated headings;
 * anonymous rooms still require the same title. Untyped rooms never merge. */
private data class EditorialFragmentKey(
    val role: CatalogShelfRole,
    val destination: String?,
    val params: String?,
    val subtitle: String,
    val anonymousTitle: String?,
)

private fun HomeShelf.fragmentKey(): EditorialFragmentKey? = catalogRole?.let { role ->
    EditorialFragmentKey(
        role, moreBrowseId, moreParams, subtitle,
        title.takeUnless { moreBrowseId?.isNotBlank() == true },
    )
}

/** Accumulate each exact route once, retaining first metadata and unknown cards. */
private class EditorialFragment(private val first: HomeShelf) {
    private val seen = hashSetOf<String>()
    private val cards = mutableListOf<ShelfItem>()

    fun append(items: List<ShelfItem>, decision: ((ShelfItem, Boolean) -> Unit)? = null) {
        for (item in items) {
            val route = item.browseId?.takeIf(String::isNotBlank)
            val retained = route == null || seen.add(route)
            if (retained) cards += item
            decision?.invoke(item, retained)
        }
    }

    val size: Int get() = cards.size

    fun snapshot(): HomeShelf = first.copy(items = cards.toList())
}

private fun Iterable<HomeShelf>.nativeRoutes(): MutableSet<String> {
    val routes = hashSetOf<String>()
    for (shelf in this) {
        for (item in shelf.items) {
            item.browseId?.takeIf(String::isNotBlank)?.let(routes::add)
        }
    }
    return routes
}

/**
 * A few AMS genre rooms are alternate views of the same native resources,
 * not independent inventory. Suppress only the observed overlap pairs while
 * preserving the first room's order and all unrelated editorial roles.
 */
private val amsGenreOverlapPairs = listOf(
    setOf(CatalogShelfRole.GENRE_PLAYLISTS, CatalogShelfRole.GENRE_YEAR_HITS),
    setOf(CatalogShelfRole.GENRE_RELEASES, CatalogShelfRole.GENRE_LIVE_ALBUMS),
)

private fun deduplicateAmsGenreRoleOverlaps(
    shelves: List<HomeShelf>,
    trace: CatalogDecisionTrace.Flow?,
): List<HomeShelf> {
    val seenByPair = hashMapOf<Set<CatalogShelfRole>, MutableSet<String>>()
    return shelves.mapNotNull { shelf ->
        val role = shelf.catalogRole ?: return@mapNotNull shelf
        val pair = amsGenreOverlapPairs.firstOrNull { role in it }
            ?: return@mapNotNull shelf
        val seen = seenByPair.getOrPut(pair) { hashSetOf() }
        val kept = ArrayList<ShelfItem>(shelf.items.size)
        var removed = 0
        for (item in shelf.items) {
            val route = item.browseId?.takeIf(String::isNotBlank)
            if (route == null || seen.add(route)) kept += item
            else {
                removed++
                if (trace?.detailed == true)
                    trace.card("dedup_card", "related_role_duplicate", item, shelf)
            }
        }
        if (removed > 0) trace?.event(
            "dedup", "related_role_overlap", shelf.items.size, kept.size, shelf,
            counts = mapOf("countRelatedRoleDuplicates" to removed),
        )
        if (kept.isEmpty()) {
            trace?.event("dedup", "related_role_module_empty", shelf.items.size, 0, shelf)
            null
        } else if (kept.size == shelf.items.size) shelf
        else shelf.copy(items = kept)
    }
}

/**
 * The IDM chooses the admitted editorial owner BEFORE this compositor. It
 * never joins unrelated provider identities or turns a search result into a
 * chart. It operates on the landing snapshot, before append-only continuations
 * and personal/community shelves, so paging cannot remount existing modules.
 *
 * - Empty or wrong-surface typed modules cannot win provider selection.
 * - Same-role fragments may combine only when their actual navigation
 *   destination and semantic subtitle agree; ambiguous destinations survive
 *   separately rather than being silently redirected.
 * - Discovery never clones a whole stronger module; generic "more" adds only
 *   new exact routes. Distinct evidence roles may intentionally overlap.
 * - A sparse lead may yield to an actually richer discovery/release module.
 *   Native AMS room order and every source-provided card order are preserved.
 */
private fun composeCatalogEditorialModulesUncached(
    provider: ProviderKey?,
    surface: CatalogEditorialSurface,
    candidates: List<HomeShelf>,
    scope: String? = null,
    parentTrace: CatalogDecisionTrace.Flow? = null,
): List<HomeShelf> {
    val trace = CatalogDecisionTrace.begin(provider, surface, "compose", scope, parentTrace)
    trace?.snapshot("composition_input", "received", candidates)
    trace?.event("input", "candidate_modules", candidates.size)
    if (provider == null) {
        trace?.event("output", "no_admitted_provider", candidates.size, 0)
        return emptyList()
    }
    val fragments = mutableListOf<EditorialFragment>()
    val keyedFragments = hashMapOf<EditorialFragmentKey, EditorialFragment>()
    for (shelf in candidates) {
        val role = shelf.catalogRole
        if (role != null && !role.moduleId.startsWith(surface.rolePrefix)) {
            trace?.event("fragment", "wrong_surface", shelf.items.size, 0, shelf)
            if (trace?.detailed == true) shelf.items.forEach { trace.card("fragment_card", "wrong_surface", it, shelf) }
            continue
        }
        if (shelf.items.isEmpty()) {
            trace?.event("fragment", "empty", 0, 0, shelf)
            continue
        }
        val key = shelf.fragmentKey()
        val merged = key != null && keyedFragments.containsKey(key)
        val fragment = if (key == null) {
            EditorialFragment(shelf).also { fragments += it }
        } else {
            keyedFragments.getOrPut(key) { EditorialFragment(shelf).also { fragments += it } }
        }
        val before = if (trace != null) fragment.size else 0
        fragment.append(shelf.items, if (trace?.detailed == true) { item, retained ->
            trace.card("fragment_card", if (retained) "retained" else "duplicate_route", item, shelf)
        } else null)
        trace?.event("fragment", if (merged) "same_route_role_merge" else "new_fragment", shelf.items.size, fragment.size - before, shelf)
    }
    val modules = fragments.map { it.snapshot() }

    // Only anonymous discovery duplicates may be suppressed. Explicit
    // native destinations and semantically distinct ranked/curated sections
    // keep their original membership and order.
    val strongerRoutes = modules.filter {
        it.catalogRole != null && it.catalogRole !in discoveryRoles && it.catalogRole !in moreRoles
    }.nativeRoutes()
    val nonRedundant = modules.filterNot { shelf ->
        if (shelf.catalogRole !in discoveryRoles || shelf.moreBrowseId != null ||
            shelf.moreParams != null || shelf.items.any { it.browseId.isNullOrBlank() }) false
        else {
            (shelf.items.isNotEmpty() && shelf.items.all { item ->
                item.browseId?.let { it in strongerRoutes } == true
            }).also { redundant ->
                if (redundant) {
                    trace?.event("dedup", "discovery_covered_by_stronger_role", shelf.items.size, 0, shelf)
                    if (trace?.detailed == true) shelf.items.forEach { trace.card("dedup_card", "discovery_covered_by_stronger_role", it, shelf) }
                }
            }
        }
    }
    val known = nonRedundant.filter { it.catalogRole !in moreRoles }
        .nativeRoutes()
    val composed = nonRedundant.mapNotNull { shelf ->
        if (shelf.catalogRole !in moreRoles || shelf.moreBrowseId != null || shelf.moreParams != null) shelf
        else shelf.copy(items = shelf.items.filter {
            val retained = it.browseId?.takeIf(String::isNotBlank)?.let(known::add) != false
            if (trace?.detailed == true) trace.card("dedup_card", if (retained) "novel_route" else "already_visible_route", it, shelf)
            retained
        }).also { filtered ->
            trace?.event("dedup", "generic_more_unique_routes", shelf.items.size, filtered.items.size, shelf)
        }.takeIf { it.items.isNotEmpty() }
    }.toMutableList()

    fun finish(reason: String): List<HomeShelf> {
        if (trace != null) {
            composed.forEachIndexed { index, shelf ->
                trace.event("output_module", "retained", shelf = shelf, position = index)
                if (trace.detailed) shelf.items.forEachIndexed { cardIndex, item ->
                    trace.card("output_card", "retained", item, shelf, cardIndex)
                }
            }
            trace.snapshot("composition_output", reason, composed)
            trace.event("output", reason, candidates.size, composed.size)
            trace.event("output_cards", "card_occurrences", candidates.sumOf { it.items.size }, composed.sumOf { it.items.size })
        }
        return composed
    }
    if (provider == BuiltInProviderKeys.APPLE_MUSIC_WEB) {
        if (surface == CatalogEditorialSurface.GENRE) {
            val deduplicated = deduplicateAmsGenreRoleOverlaps(composed, trace)
            composed.clear()
            composed.addAll(deduplicated)
            return finish("native_order_preserved_with_related_role_dedup")
        }
        return finish("native_order_preserved")
    }
    val leadRoles = when (surface) {
        CatalogEditorialSurface.HOME -> setOf(CatalogShelfRole.HOME_RELEASES, CatalogShelfRole.HOME_DISCOVERY)
        CatalogEditorialSurface.GENRE -> setOf(CatalogShelfRole.GENRE_RELEASES, CatalogShelfRole.GENRE_DISCOVERY)
    }
    // Only a sparse leading role can be replaced. Consider all
    // eligible complementary modules, not exactly two shelves on the page.
    // Keep native charts and all non-lead positions untouched.
    val leadPositions = composed.indices.filter { composed[it].catalogRole in leadRoles }
    val lead = leadPositions.firstOrNull()
    if (lead != null && catalogModuleCoverage(composed[lead]).identifiedCards < 4) {
        val alternative = leadPositions.drop(1).firstOrNull { index ->
            val coverage = catalogModuleCoverage(composed[index])
            composed[index].catalogRole != composed[lead].catalogRole &&
                coverage.identifiedCards >= 4 && coverage.distinctDisplayCredits >= 2
        }
        if (alternative != null) {
            trace?.event("order", "replace_sparse_lead", shelf = composed[alternative], position = lead)
            val old = composed[lead]
            composed[lead] = composed[alternative]
            composed[alternative] = old
        }
    }
    return finish("semantic_order")
}


/** Bounded exact-value memo, not an editorial cache: no stale result can be
 * returned for different candidates, provider, surface, scope or capture epoch.
 * Full shelf equality includes artwork, labels, navigation and ordering. */
internal class CatalogCompositionMemo(private val capacity: Int = 8) {
    private data class Key(val provider: ProviderKey?, val surface: CatalogEditorialSurface, val scope: String?)
    private data class Entry(val epoch: CatalogDecisionTrace.ObservationEpoch,
        val input: List<HomeShelf>, val output: List<HomeShelf>)
    private val entries = LinkedHashMap<Key, Entry>(capacity, 0.75f, true)

    fun compose(provider: ProviderKey?, surface: CatalogEditorialSurface, scope: String?,
        candidates: List<HomeShelf>, parentTrace: CatalogDecisionTrace.Flow?,
        calculate: () -> List<HomeShelf>): List<HomeShelf> {
        if (candidates.size > 64 || candidates.sumOf { it.items.size } > 512) return calculate()
        val key = Key(provider, surface, scope)
        val epoch = CatalogDecisionTrace.observationEpoch()
        val previous = synchronized(entries) { entries[key] }
        if (previous != null && previous.epoch == epoch && previous.input == candidates) {
            parentTrace?.event("composition", "memoized_exact_input", candidates.size, previous.output.size)
            return previous.output
        }
        val result = calculate()
        val input = candidates.map { it.copy(items = it.items.toList()) }
        val output = result.map { it.copy(items = it.items.toList()) }
        synchronized(entries) {
            entries[key] = Entry(epoch, input, output)
            while (entries.size > capacity) entries.remove(entries.keys.first())
        }
        return output
    }
}

private val catalogCompositionMemo = CatalogCompositionMemo()

internal fun composeCatalogEditorialModules(
    provider: ProviderKey?,
    surface: CatalogEditorialSurface,
    candidates: List<HomeShelf>,
    scope: String? = null,
    parentTrace: CatalogDecisionTrace.Flow? = null,
): List<HomeShelf> = catalogCompositionMemo.compose(provider, surface, scope, candidates, parentTrace) {
    composeCatalogEditorialModulesUncached(provider, surface, candidates, scope, parentTrace)
}
