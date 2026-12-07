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

private fun uniqueCards(cards: List<ShelfItem>): List<ShelfItem> {
    val seen = hashSetOf<String>()
    return cards.filter { it.browseId?.takeIf(String::isNotBlank)?.let(seen::add) != false }
}

private fun HomeShelf.nativeRoutes(): Set<String> =
    items.mapNotNull { it.browseId?.takeIf(String::isNotBlank) }.toSet()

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
internal fun composeCatalogEditorialModules(
    provider: ProviderKey?,
    surface: CatalogEditorialSurface,
    candidates: List<HomeShelf>,
): List<HomeShelf> {
    if (provider == null) return emptyList()
    val normalized = candidates.mapNotNull { shelf ->
        val role = shelf.catalogRole
        if (role != null && !role.moduleId.startsWith(surface.rolePrefix)) return@mapNotNull null
        val items = uniqueCards(shelf.items)
        shelf.copy(items = items).takeIf { items.isNotEmpty() }
    }
    val modules = mutableListOf<HomeShelf>()
    for (shelf in normalized) {
        val role = shelf.catalogRole
        val index = if (role == null) -1 else modules.indexOfFirst {
            it.catalogRole == role && it.moreBrowseId == shelf.moreBrowseId &&
                it.moreParams == shelf.moreParams && it.subtitle == shelf.subtitle &&
                // With no actual destination, different named source rooms are
                // not fragments of one module. A translated heading may vary
                // only when the explicit native destination identifies it.
                (shelf.moreBrowseId?.isNotBlank() == true || it.title == shelf.title)
        }
        if (index < 0) modules += shelf
        else {
            val first = modules[index]
            modules[index] = first.copy(items = uniqueCards(first.items + shelf.items))
        }
    }

    // Only anonymous discovery duplicates may be suppressed. Explicit
    // native destinations and semantically distinct ranked/curated sections
    // keep their original membership and order.
    val strongerRoutes = modules.filter {
        it.catalogRole != null && it.catalogRole !in discoveryRoles && it.catalogRole !in moreRoles
    }.flatMap { it.nativeRoutes() }.toSet()
    val nonRedundant = modules.filterNot { shelf ->
        if (shelf.catalogRole !in discoveryRoles || shelf.moreBrowseId != null ||
            shelf.moreParams != null || shelf.items.any { it.browseId.isNullOrBlank() }) false
        else {
            val routes = shelf.nativeRoutes()
            routes.isNotEmpty() && strongerRoutes.containsAll(routes)
        }
    }
    val known = nonRedundant.filter { it.catalogRole !in moreRoles }
        .flatMap { it.nativeRoutes() }.toMutableSet()
    val composed = nonRedundant.mapNotNull { shelf ->
        if (shelf.catalogRole !in moreRoles || shelf.moreBrowseId != null || shelf.moreParams != null) shelf
        else shelf.copy(items = shelf.items.filter {
            it.browseId?.takeIf(String::isNotBlank)?.let(known::add) != false
        }).takeIf { it.items.isNotEmpty() }
    }.toMutableList()

    if (provider == BuiltInProviderKeys.APPLE_MUSIC_WEB) return composed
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
            val old = composed[lead]
            composed[lead] = composed[alternative]
            composed[alternative] = old
        }
    }
    return composed
}
