package com.music.aria.ui

import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.ProviderKey
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind

/** Presentation is selected by the policy; a shelf never changes owner/ID. */
internal data class CatalogEditorialSelection(
    val provider: ProviderKey?,
    val state: UiState<List<HomeShelf>>,
    val homeComplements: List<HomeEditorialContribution> = emptyList(),
) {
    /** Loading is dispatch priority, not permission to expose old page data. */
    val admittedProvider: ProviderKey? get() = provider.takeIf {
        (state as? UiState.Success)?.data.orEmpty().any { shelf -> shelf.items.isNotEmpty() }
    }

    /** Exact role ownership is separate from the legacy primary pager. */
    fun homeRoleOwner(role: CatalogShelfRole): ProviderKey? =
        if ((state as? UiState.Success)?.data.orEmpty().any { it.catalogRole == role && it.items.isNotEmpty() })
            admittedProvider
        else homeComplements.singleOrNull { it.shelf.catalogRole == role }?.provider

    fun hasHomeContributor(key: ProviderKey): Boolean =
        admittedProvider == key || homeComplements.any { it.provider == key }

    fun ownsHomeModule(key: ProviderKey, role: CatalogShelfRole): Boolean =
        homeRoleOwner(role) == key

    fun homeModulePagingRoles(key: ProviderKey, available: Set<CatalogShelfRole>): Set<CatalogShelfRole> =
        available.filterTo(mutableSetOf()) { ownsHomeModule(key,it) }
}

/** Every supplemental shelf keeps its verified native owner and original
 * route. No title matching, no borrowing the primary source's cursor. */
internal data class HomeEditorialContribution(val provider: ProviderKey, val shelf: HomeShelf)

/** The catalog owns these roles and names, regardless of who contributes.
 * Shared release/discovery roles will migrate when their per-source cursor
 * contract replaces the legacy primary pager. */
private val independentHomeTitles = mapOf(
    CatalogShelfRole.HOME_STATIONS to "Estações",
    CatalogShelfRole.HOME_DJ_MIXES to "DJ mixes",
    CatalogShelfRole.HOME_ESSENTIAL_ALBUMS to "Álbuns essenciais",
    CatalogShelfRole.HOME_SEASONAL_PLAYLISTS to "Playlists da estação",
    CatalogShelfRole.HOME_YEAR_REVIEW to "Retrospectiva",
    CatalogShelfRole.HOME_UPDATED_PLAYLISTS to "Playlists atualizadas",
    CatalogShelfRole.HOME_CITY_CHARTS to "Paradas por cidade",
    CatalogShelfRole.HOME_COUNTRY_CHARTS to "Paradas por país",
    CatalogShelfRole.HOME_NEW_THIS_WEEK to "Novidades da semana",
    CatalogShelfRole.HOME_BEST_NEW_SONGS to "Novas músicas em destaque",
    CatalogShelfRole.HOME_ON_TOUR to "Artistas em turnê",
    CatalogShelfRole.HOME_COMING_SOON to "Em breve",
    CatalogShelfRole.HOME_TRENDING_SONGS to "Em alta",
)

/** The adapter supplies its own exact action and type verification. A source
 * cannot manufacture a catalog role by matching its own heading. */
internal data class HomeEditorialSource(
    val provider: ProviderKey,
    val state: UiState<List<HomeShelf>>,
    val verifies: (CatalogShelfRole,ShelfItem) -> Boolean,
)

/** Independently typed contributions may be rendered while another release
 * source loads. Only currently admitted sources can contribute. The composer
 * defines the presentation; adapters keep their own identity and action. */
internal fun withIndependentHomeContributions(
    primary: CatalogEditorialSelection,
    ordered: List<ProviderKey>,
    sources: List<HomeEditorialSource>,
): CatalogEditorialSelection {
    require(sources.map { it.provider }.distinct().size == sources.size)
    val byProvider=sources.associateBy { it.provider }
    val occupied=(primary.state as? UiState.Success)?.data.orEmpty()
        .mapNotNullTo(hashSetOf()) { it.catalogRole }
    val committed=mutableListOf<HomeEditorialContribution>()
    for (provider in ordered.distinct()) {
        if (provider==primary.admittedProvider) continue
        val source=byProvider[provider] ?: continue
        val state=source.state as? UiState.Success ?: continue
        val candidates=composeCatalogEditorialModules(provider,CatalogEditorialSurface.HOME,state.data)
        for (shelf in candidates) {
            val role=shelf.catalogRole ?: continue
            val title=independentHomeTitles[role] ?: continue
            if (role in occupied) continue
            val valid=shelf.items.filter { source.verifies(role,it) }
            if (valid.isEmpty()) continue
            occupied.add(role)
            committed.add(HomeEditorialContribution(provider,shelf.copy(title=title,subtitle="",items=valid)))
        }
    }
    return primary.copy(homeComplements=committed)
}

/** Selection and dispatch must agree on the same projected content.
 * A successful transport containing only empty shelves is a settled miss. */
internal fun nonEmptyEditorialShelfState(state: UiState<List<HomeShelf>>?): UiState<List<HomeShelf>> =
    when (state) {
        is UiState.Success -> UiState.Success(state.data.filter { it.items.isNotEmpty() })
        is UiState.Error -> state
        else -> UiState.Loading
    }

/** Dispatch and selection must inspect the identical composed surface.
 * A wrong-surface or fully suppressed module is not an editorial hit. */
internal fun composedEditorialShelfState(
    provider: ProviderKey,
    surface: CatalogEditorialSurface,
    state: UiState<List<HomeShelf>>?,
): UiState<List<HomeShelf>> = when (state) {
    is UiState.Success -> UiState.Success(composeCatalogEditorialModules(provider, surface, state.data))
    is UiState.Error -> state
    else -> UiState.Loading
}

/** No backend is mandatory; a loading primary cannot be bypassed by stale secondary data. */
internal fun selectCatalogEditorial(
    ordered: List<ProviderKey>,
    byProvider: Map<ProviderKey, UiState<List<HomeShelf>>>,
    surface: CatalogEditorialSurface? = null,
    scope: String? = null,
): CatalogEditorialSelection {
    var lastError: String? = null
    for (provider in ordered) {
        val trace = CatalogDecisionTrace.begin(provider, surface, "select", scope)
        val result = byProvider[provider]
        if (result == null) {
            trace?.event("selection", "not_started")
            continue
        }
        when (result) {
            UiState.Loading -> {
                trace?.event("selection", "await_primary")
                return CatalogEditorialSelection(provider, UiState.Loading)
            }
            is UiState.Success -> {
                val shelves = if (surface == null) result.data.filter { it.items.isNotEmpty() }
                else composeCatalogEditorialModules(provider, surface, result.data, scope, trace)
                trace?.event("selection", if (shelves.isNotEmpty()) "admitted" else "empty_after_composition", result.data.size, shelves.size)
                if (shelves.isNotEmpty()) return CatalogEditorialSelection(provider, UiState.Success(shelves))
            }
            is UiState.Error -> {
                trace?.event("selection", "provider_error")
                lastError = result.message
            }
        }
    }
    return CatalogEditorialSelection(
        provider = null,
        state = if (lastError != null) UiState.Error(lastError)
            else UiState.Success(emptyList()),
    )
}

/**
 * An unstarted secondary source is EMPTY, never LOADING. For a composite
 * read the required evidence can itself still be loading. Preserve an
 * already-attributed success if authorized, but never invent a new request.
 */
internal fun compositeEditorialReadState(
    source: UiState<List<HomeShelf>>,
    requestCanStart: Boolean,
    evidenceAuthorized: Boolean = true,
): UiState<List<HomeShelf>> = when {
    !evidenceAuthorized -> UiState.Success(emptyList())
    source is UiState.Success && source.data.isNotEmpty() -> source
    !requestCanStart -> UiState.Success(emptyList())
    else -> source
}

/**
 * A primary provider may fall back only after an actual empty/error result.
 * Loading and unqueried are NOT evidence of an empty catalog.
 */
internal fun <T> editorialPrimaryMiss(
    state: UiState<List<T>>?,
): Boolean = when (state) {
    is UiState.Success -> state.data.isEmpty()
    is UiState.Error -> true
    UiState.Loading, null -> false
}

/** Personal files and authenticated server assets are independent of editorial ordering. */
internal fun personalHomeShelves(shelves: List<HomeShelf>): List<HomeShelf> =
    shelves.mapNotNull { shelf ->
        val own = shelf.items.filter { item ->
            val id = item.browseId.orEmpty()
            id.startsWith("local:") || id.startsWith("server:") ||
                id.startsWith("downloads:")
        }
        shelf.copy(items = own, catalogRole = null).takeIf { own.isNotEmpty() }
    }

/**
 * Legacy headings are accepted only for unmigrated shelves during rollout.
 * An explicit role always wins, even when a different slot shares the title.
 */
internal fun HomeShelf.matchesCatalogRole(role: CatalogShelfRole, legacyHeading: String): Boolean =
    catalogRole?.let { it == role } ?: (title == legacyHeading)

/** MusicBrainz-native public release groups; never turn them into iTunes IDs. */
internal fun musicBrainzHomeEditorialShelves(
    shelves: List<HomeShelf>,
    releasesHeading: String,
): List<HomeShelf> = shelves.filter { it.matchesCatalogRole(CatalogShelfRole.HOME_RELEASES, releasesHeading) }
    .mapNotNull { shelf ->
        val rows = shelf.items.filter { item ->
            item.browseId.orEmpty().startsWith("catalog:RELEASE_GROUP:") ||
                item.browseId.orEmpty().startsWith("catalog:RELEASE:")
        }
        shelf.copy(items = rows).takeIf { rows.isNotEmpty() }
    }

/** Historical typed shelves are valid editorial evidence even without a recent launch. */
internal fun musicBrainzHomeHistoricalShelves(shelves: List<HomeShelf>): List<HomeShelf> =
    shelves
        .filter {
            it.matchesCatalogRole(CatalogShelfRole.HOME_ALBUMS, "Álbuns para descobrir") ||
                it.matchesCatalogRole(CatalogShelfRole.HOME_SINGLES_EPS, "Singles e EPs")
        }
        .mapNotNull { shelf ->
            // These are independently typed MusicBrainz releases from the
            // same admitted source, never Apple, local, or server cards.
            val items = shelf.items.filter { item ->
                item.browseId.orEmpty().startsWith("catalog:RELEASE_GROUP:") ||
                    item.browseId.orEmpty().startsWith("catalog:RELEASE:")
            }
            shelf.copy(items = items).takeIf { items.isNotEmpty() }
        }

/** The same evidence boundary is used by dispatch and selection. */
internal fun musicBrainzHomeAdmittedShelves(
    shelves: List<HomeShelf>,
    releasesHeading: String,
): List<HomeShelf> =
    musicBrainzHomeEditorialShelves(shelves, releasesHeading) + musicBrainzHomeHistoricalShelves(shelves)

/** Genre membership comes from the typed MusicBrainz tag query, not a title guess. */
internal fun musicBrainzGenreEditorialShelves(
    rows: List<CanonicalCatalogSearchRow>,
    releasesHeading: String,
): List<HomeShelf> {
    val cards = rows.asSequence()
        .filter { it.kind == CanonicalSearchKind.RELEASE_GROUP }
        .filter { canonicalEditorialReleaseType(it) != null }
        .distinctBy { it.musicBrainzId }
        .take(24)
        .map { row ->
            ShelfItem(
                title = row.title,
                subtitle = row.subtitle.orEmpty(),
                thumbnailUrl = row.artworkUri,
                videoId = null,
                browseId = canonicalNativeBrowseId(row),
            )
        }.toList()
    return if (cards.isEmpty()) emptyList() else listOf(HomeShelf(releasesHeading, cards, catalogRole = CatalogShelfRole.GENRE_RELEASES))
}
