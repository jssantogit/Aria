package com.music.aria.ui

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Explicitly labelled video-only playlists are not audio collections.
 * Do not reject a mixed playlist, an album title, or a song containing "video".
 * This conservative label rule is supplemental to native resource-kind admission. */
private val amsPlaylistCombiningMarks = Regex("\\p{M}+")

internal fun amsExplicitVideoPlaylist(item: ShelfItem): Boolean {
    if (AppleMusicWebNativeRoute.parse(item.browseId)?.kind != AppleMusicWebKind.PLAYLIST) return false
    val title = java.text.Normalizer.normalize(item.title, java.text.Normalizer.Form.NFD)
        .replace(amsPlaylistCombiningMarks, "").trim().lowercase(java.util.Locale.ROOT)
    return title == "videos essenciais" || title.endsWith(": videos essenciais") ||
        title == "essential videos" || title.endsWith(": essential videos")
}

internal fun amsEditorialAudioShelves(shelves: List<HomeShelf>, excluded: Set<String> = emptySet()): List<HomeShelf> {
    // Collect exclusions once across the full landing. A duplicate playlist
    // route inherits its explicit video-only rejection, even in another room.
    // Native route parsing and Unicode normalization are not repeated on the
    // second pass; a positive video classification necessarily has a route.
    val rejected = excluded.toMutableSet()
    for (shelf in shelves) for (item in shelf.items) {
        val route = item.browseId ?: continue
        if (route !in rejected && amsExplicitVideoPlaylist(item)) rejected += route
    }
    return shelves.map { shelf -> shelf.copy(items = shelf.items.filterNot {
        it.browseId in rejected
    }) }.filter { it.items.isNotEmpty() }
}

internal sealed interface AmsEditorialRequest {
    data class Room(
        val position: AppleMusicWebRoomContinuation,
        val homeKind: AppleMusicWebHomeShelf? = null,
        val curator: AppleMusicWebCuratorRef? = null,
        val tag: String? = null,
        val resourceKind: AppleMusicWebKind = AppleMusicWebKind.ALBUM,
        val homeEssentials:Boolean=false,
    ) : AmsEditorialRequest
    data class MixedRoom(val position:AppleMusicWebRoomContinuation,val curator:AppleMusicWebCuratorRef,val tag:String):AmsEditorialRequest
    data class SearchGenre(val tag:String,val nativeId:String?,val label:String,val market:String,
        val kind:AppleMusicWebKind,val cursor:String,val visited:Set<String> = emptySet()) : AmsEditorialRequest
    data class RefreshGenre(val tag: String,val curator: AppleMusicWebCuratorRef) : AmsEditorialRequest
}

/** Every verified Home room owns its native semantic continuation. */
private fun AmsEditorialRequest.homeContinuationRole(): CatalogShelfRole? {
    val r=this as? AmsEditorialRequest.Room?:return null
    if(r.homeEssentials)return CatalogShelfRole.HOME_ESSENTIAL_ALBUMS
    return when (r.homeKind) {
        AppleMusicWebHomeShelf.RECENT_RELEASES -> CatalogShelfRole.HOME_RELEASES
        AppleMusicWebHomeShelf.NEW_THIS_WEEK -> CatalogShelfRole.HOME_NEW_THIS_WEEK
        AppleMusicWebHomeShelf.TRENDING_SONGS -> CatalogShelfRole.HOME_TRENDING_SONGS
        AppleMusicWebHomeShelf.BEST_NEW_SONGS -> CatalogShelfRole.HOME_BEST_NEW_SONGS
        AppleMusicWebHomeShelf.UPDATED_PLAYLISTS -> CatalogShelfRole.HOME_UPDATED_PLAYLISTS
        AppleMusicWebHomeShelf.CITY_CHARTS -> CatalogShelfRole.HOME_CITY_CHARTS
        AppleMusicWebHomeShelf.ON_TOUR -> CatalogShelfRole.HOME_ON_TOUR
        AppleMusicWebHomeShelf.COMING_SOON -> CatalogShelfRole.HOME_COMING_SOON
        AppleMusicWebHomeShelf.DJ_MIXES -> CatalogShelfRole.HOME_DJ_MIXES
        AppleMusicWebHomeShelf.RADIO_LIVE,AppleMusicWebHomeShelf.RADIO_CATALOG -> CatalogShelfRole.HOME_STATIONS
        AppleMusicWebHomeShelf.SEASON_SUMMER -> CatalogShelfRole.HOME_SEASONAL_PLAYLISTS
        AppleMusicWebHomeShelf.YEAR_REVIEW -> CatalogShelfRole.HOME_YEAR_REVIEW
        else -> null
    }
}

/** Only exact curator room requests may target a genre module.
 * Whole-curator refresh remains a separate supplemental request. */
private fun AmsEditorialRequest.genreContinuationRole(): CatalogShelfRole? {
    if(this is AmsEditorialRequest.MixedRoom)return CatalogShelfRole.GENRE_SPATIAL_COLLECTIONS
    if(this is AmsEditorialRequest.SearchGenre)return if(nativeId==null)CatalogShelfRole.GENRE_RELEASES else when(kind){
        AppleMusicWebKind.ALBUM->CatalogShelfRole.GENRE_ALBUMS
        AppleMusicWebKind.SONG->CatalogShelfRole.GENRE_STYLE_SONGS
        AppleMusicWebKind.ARTIST->CatalogShelfRole.GENRE_STYLE_ARTISTS
        else->null
    }
    val request = this as? AmsEditorialRequest.Room ?: return null
    if (request.homeKind != null || request.homeEssentials || request.curator == null || request.tag == null) return null
    val extra = amsCuratorExtraShelf(request.position.room)
    return if (extra != null) amsGenreModuleRole(extra.heading)
        else if (request.resourceKind == AppleMusicWebKind.PLAYLIST) CatalogShelfRole.GENRE_PLAYLISTS
        else if (request.resourceKind == AppleMusicWebKind.ALBUM) CatalogShelfRole.GENRE_RELEASES
        else null
}

private fun AmsEditorialRequest.continuationRole(tag: String?): CatalogShelfRole? =
    if (tag == null) homeContinuationRole() else if((this is AmsEditorialRequest.SearchGenre&&this.tag!=tag)||(this is AmsEditorialRequest.MixedRoom&&this.tag!=tag))null else genreContinuationRole()

private fun sameEditorialLineage(old:AmsEditorialRequest,next:AmsEditorialRequest):Boolean=when{
    old is AmsEditorialRequest.Room&&next is AmsEditorialRequest.Room->old.position.room==next.position.room&&next.copy(position=old.position)==old
    old is AmsEditorialRequest.MixedRoom&&next is AmsEditorialRequest.MixedRoom->old.position.room==next.position.room&&next.copy(position=old.position)==old
    old is AmsEditorialRequest.SearchGenre&&next is AmsEditorialRequest.SearchGenre->next.copy(cursor=old.cursor,visited=old.visited)==old
    else->false
}

internal data class AmsEditorialPage(
    val shelves: List<HomeShelf>,
    val pending: List<AmsEditorialRequest> = emptyList(),
    val curator: AppleMusicWebCuratorRef? = null,
    /** Generation-scoped exclusions; never persist across a fresh load. */
    val rejectedIds: Set<String> = emptySet(),
)

internal data class AmsEditorialPaging(
    val pending: List<AmsEditorialRequest> = emptyList(),
    val additional: List<ShelfItem> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
    val pages: Int = 0,
    /** Preserve source rail provenance for song continuations. */
    val additionalByHeading: Map<String,List<ShelfItem>> = emptyMap(),
    val rejectedIds: Set<String> = emptySet(),
    /** Track failures and completed requests per generation, not per title. */
    val failedRequests: Set<AmsEditorialRequest> = emptySet(),
    val completedRequests: Set<AmsEditorialRequest> = emptySet(),
    val activeRequest: AmsEditorialRequest? = null,
    /** Requests selected while transport is busy are queued by semantic role. */
    val queuedRoles: Set<CatalogShelfRole> = emptySet(),
    /** Empty but complete pages are not failures or proof of exhaustion.
     * Deprioritize their next cursor without deleting the traversal. */
    val zeroYieldStreaks: Map<AmsEditorialRequest, Int> = emptyMap(),
    /** Home raw source pages are not the visible 20-item windows. */
    val homeVisibleLimits:Map<CatalogShelfRole,Int> = emptyMap(),
    val homeBufferedRoles:Set<CatalogShelfRole> = emptySet(),
) {
    val hasMore: Boolean get() = pending.isNotEmpty()||homeBufferedRoles.isNotEmpty()
    fun moduleRoles(tag: String?): Set<CatalogShelfRole> =
        pending.mapNotNull { it.continuationRole(tag) }.toSet() + (if(tag==null)homeBufferedRoles else emptySet())
    val homeModuleRoles: Set<CatalogShelfRole> get() = moduleRoles(null)
    fun moduleFailed(tag: String?, role: CatalogShelfRole): Boolean =
        failedRequests.any { it.continuationRole(tag) == role }
    fun moduleLoading(tag: String?, role: CatalogShelfRole): Boolean =
        activeRequest?.continuationRole(tag) == role || role in queuedRoles
}

/** Keep original rails and their scroll keys intact, as in the MB feed. */
internal fun amsEditorialContinuationShelf(
    original: List<HomeShelf>, paging: AmsEditorialPaging?, genre: Boolean,
): HomeShelf? {
    val seen = original.flatMap { it.items }.mapNotNull { it.browseId }.toHashSet()
    // Only recognized, unambiguous module pages belong to a 20-item
    // window. An ambiguous legacy heading remains in its existing generic
    // verified-album fallback rather than losing its contents altogether.
    val namedHome=if(genre)emptySet()else paging?.additionalByHeading.orEmpty().filter{(heading,_)->
        val role=amsHomeRoleForHeading(heading)
        role!=null&&original.count{it.matchesCatalogRole(role,heading)&&
            (role!=CatalogShelfRole.HOME_YEAR_REVIEW||it.title==heading)}<=1
    }.values.flatten().mapNotNull{it.browseId}.toSet()
    val cards = paging?.additional.orEmpty().filter { card ->
        card.browseId !in namedHome&&AppleMusicWebNativeRoute.parse(card.browseId)?.kind == AppleMusicWebKind.ALBUM &&
            card.browseId?.let(seen::add) == true
    }
    return cards.takeIf { it.isNotEmpty() }?.let {
        HomeShelf(if (genre) "Mais do gênero" else "Mais do catálogo",it,
            catalogRole = CatalogShelfRole.GENRE_CONTINUATION.takeIf { genre })
    }
}

private val amsHomeRoleByHeading = linkedMapOf(
        "Lançamentos recentes" to CatalogShelfRole.HOME_RELEASES,
        "Novidades da semana" to CatalogShelfRole.HOME_NEW_THIS_WEEK,
        "Músicas em alta" to CatalogShelfRole.HOME_TRENDING_SONGS,
        "Novas músicas em destaque" to CatalogShelfRole.HOME_BEST_NEW_SONGS,
        "Playlists atualizadas" to CatalogShelfRole.HOME_UPDATED_PLAYLISTS,
        "Mais tocadas por cidade" to CatalogShelfRole.HOME_CITY_CHARTS,
        "Agora em turnê" to CatalogShelfRole.HOME_ON_TOUR,
        "Em breve" to CatalogShelfRole.HOME_COMING_SOON,
        "DJ mixes" to CatalogShelfRole.HOME_DJ_MIXES,
        "Estações de rádio" to CatalogShelfRole.HOME_STATIONS,
        "Álbuns essenciais" to CatalogShelfRole.HOME_ESSENTIAL_ALBUMS,
        "Sons do verão" to CatalogShelfRole.HOME_SEASONAL_PLAYLISTS,
    )
private fun amsHomeRoleForHeading(heading:String):CatalogShelfRole? =
    amsHomeRoleByHeading[heading]?:Regex("Retrospectiva de ([0-9]{4})").matchEntire(heading)?.groupValues?.get(1)?.toIntOrNull()
        ?.takeIf{it in java.time.LocalDate.now().year-1..java.time.LocalDate.now().year}?.let{CatalogShelfRole.HOME_YEAR_REVIEW}

/** The source role, exact market and native resource kind must survive both
 * publication filters. A collection need not have an external URL because
 * its native detail action is itself verified by identity; songs do. */
internal fun amsHomeContinuationCardAdmitted(heading:String,role:CatalogShelfRole?,card:ShelfItem):Boolean{
    if(card.videoId!=null||card.title.isBlank()||amsExplicitVideoPlaylist(card))return false
    val semantic=role?:amsHomeRoleForHeading(heading)
    val route=AppleMusicWebNativeRoute.parse(card.browseId)
    return when(semantic){
        CatalogShelfRole.HOME_TRENDING_SONGS,CatalogShelfRole.HOME_BEST_NEW_SONGS->
            amsSongStorefront(card.browseId)=="br"&&com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(card.appleStoreUrl,card.browseId)!=null
        CatalogShelfRole.HOME_RELEASES,CatalogShelfRole.HOME_NEW_THIS_WEEK,CatalogShelfRole.HOME_COMING_SOON,CatalogShelfRole.HOME_DJ_MIXES,CatalogShelfRole.HOME_ESSENTIAL_ALBUMS->
            route?.storefront=="br"&&route.kind==AppleMusicWebKind.ALBUM
        CatalogShelfRole.HOME_UPDATED_PLAYLISTS,CatalogShelfRole.HOME_CITY_CHARTS,CatalogShelfRole.HOME_ON_TOUR,CatalogShelfRole.HOME_SEASONAL_PLAYLISTS,CatalogShelfRole.HOME_YEAR_REVIEW->
            route?.storefront=="br"&&route.kind==AppleMusicWebKind.PLAYLIST
        CatalogShelfRole.HOME_STATIONS->card.browseId.orEmpty().startsWith("apple_music_web:br:station:")&&
            com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(card.appleStoreUrl,card.browseId)!=null
        else->false
    }
}

internal fun amsHomeRawWithContinuation(
    initial: List<HomeShelf>, paging: AmsEditorialPaging?,
): List<HomeShelf> {
    val explicit=paging?.additionalByHeading.orEmpty()
    val seen=initial.flatMap{it.items}.mapNotNull{it.browseId}.toHashSet()
    var result=initial
    val dynamic=explicit.keys.mapNotNull{heading->amsHomeRoleForHeading(heading)?.takeIf{it==CatalogShelfRole.HOME_YEAR_REVIEW}?.let{heading to it}}.toMap()
    for((heading,role) in amsHomeRoleByHeading+dynamic){
        val extra=explicit[heading].orEmpty().filter{card->
            amsHomeContinuationCardAdmitted(heading,role,card)&&card.browseId !in paging?.rejectedIds.orEmpty()&&card.browseId !in seen
        }
        if(extra.isEmpty())continue
        val matches = result.indices.filter { result[it].matchesCatalogRole(role, heading)&&
            (role!=CatalogShelfRole.HOME_YEAR_REVIEW||result[it].title==heading) }
        // The legacy continuation carries a role/heading, not a room identity.
        // Never append its contents arbitrarily to the first ambiguous room.
        if (matches.size > 1) continue
        val index = matches.singleOrNull() ?: -1
        if(index<0&&role in setOf(CatalogShelfRole.HOME_DJ_MIXES,CatalogShelfRole.HOME_STATIONS,CatalogShelfRole.HOME_ESSENTIAL_ALBUMS,CatalogShelfRole.HOME_SEASONAL_PLAYLISTS,CatalogShelfRole.HOME_YEAR_REVIEW)){
            result=amsHomeOptionalProjection(result,HomeShelf(heading,extra,catalogRole=role))
            seen+=result.flatMap{it.items}.mapNotNull{it.browseId}
            continue
        }
        seen+=extra.mapNotNull{it.browseId}
        result = if (index < 0) result + HomeShelf(heading,extra.distinctBy { it.browseId }, catalogRole = role)
        else result.mapIndexed { i,shelf ->
            if (i == index) shelf.copy(items=(shelf.items + extra).distinctBy { it.browseId }, catalogRole = role) else shelf
        }
    }
    return result
}

/** Limit presentation, never the authenticated source. Home expansions
 * expose 20 at a time even when the upstream returns a larger page. */
internal const val AMS_HOME_VISIBLE_PAGE=20
private fun amsHomeRole(shelf:HomeShelf):CatalogShelfRole? =
    if(shelf.catalogRole!=null)shelf.catalogRole.takeIf{it in amsHomeRoleByHeading.values||
        it==CatalogShelfRole.HOME_YEAR_REVIEW&&amsHomeRoleForHeading(shelf.title)==it}else amsHomeRoleForHeading(shelf.title)
internal fun amsHomeVisibleLimit(paging:AmsEditorialPaging?,role:CatalogShelfRole)=
    paging?.homeVisibleLimits?.get(role)?.coerceAtLeast(AMS_HOME_VISIBLE_PAGE)?:AMS_HOME_VISIBLE_PAGE
internal fun amsHomeWithTrendingContinuation(initial:List<HomeShelf>,paging:AmsEditorialPaging?):List<HomeShelf> =
    amsHomeRawWithContinuation(initial,paging).map{shelf->
        val role=amsHomeRole(shelf)
        if(role==null)shelf else shelf.copy(items=shelf.items.take(amsHomeVisibleLimit(paging,role)))
    }
internal fun amsHomeRawCount(initial:List<HomeShelf>,paging:AmsEditorialPaging,role:CatalogShelfRole)=
    amsHomeRawWithContinuation(initial,paging).singleOrNull{amsHomeRole(it)==role}?.items?.size?:0
internal fun amsHomeWindowPaging(initial:List<HomeShelf>,paging:AmsEditorialPaging):AmsEditorialPaging{
    val raw=amsHomeRawWithContinuation(initial,paging)
    val buffered=raw.mapNotNull{shelf->
        amsHomeRole(shelf)?.takeIf{role->raw.count{amsHomeRole(it)==role}==1&&shelf.items.size>amsHomeVisibleLimit(paging,role)}
    }.toSet()
    return paging.copy(homeBufferedRoles=buffered)
}
internal fun amsHomeWindowTarget(paging:AmsEditorialPaging,role:CatalogShelfRole,rawCount:Int):Int{
    val limit=amsHomeVisibleLimit(paging,role)
    // A sparse previous source page left this target unfilled. Continue
    // filling that window, rather than skipping 20 positions again.
    return if(rawCount<limit&&paging.pending.any{it.homeContinuationRole()==role})limit
        else (limit.toLong()+AMS_HOME_VISIBLE_PAGE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/** One identity/type/market fence for both ingestion and merging of pages. */
internal fun amsGenreContinuationCardAdmitted(heading:String,role:CatalogShelfRole?,card:ShelfItem):Boolean{
    if(card.videoId!=null||card.title.isBlank())return false
    val semantic=role?:amsGenreModuleRole(heading)
    val route=AppleMusicWebNativeRoute.parse(card.browseId)
    val url=com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(card.appleStoreUrl,card.browseId)
    val song=amsSongStorefront(card.browseId)=="br"&&url!=null
    val station=card.browseId.orEmpty().startsWith("apple_music_web:br:station:")&&url!=null
    val collection=route?.storefront=="br"&&route.kind in setOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.PLAYLIST,AppleMusicWebKind.ARTIST)
    return when(semantic){
        CatalogShelfRole.GENRE_STATIONS->station
        CatalogShelfRole.GENRE_SPATIAL_COLLECTIONS->collection&&route?.kind in setOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.PLAYLIST)
        CatalogShelfRole.GENRE_STYLE_SONGS,CatalogShelfRole.GENRE_PLAYLIST_SONGS,
        CatalogShelfRole.GENRE_STYLE_ALBUM_SONGS,CatalogShelfRole.GENRE_FEATURED_SONGS,
        CatalogShelfRole.GENRE_NEW_SONGS,CatalogShelfRole.GENRE_POPULAR_SONGS->song
        CatalogShelfRole.GENRE_PLAYLISTS,CatalogShelfRole.GENRE_ARTIST_PLAYLISTS,
        CatalogShelfRole.GENRE_YEAR_HITS,CatalogShelfRole.GENRE_DECADE_HITS,
        CatalogShelfRole.GENRE_DEEP_PLAYLISTS,CatalogShelfRole.GENRE_SETLISTS,
        CatalogShelfRole.GENRE_WORLD_PLAYLISTS->collection&&route?.kind==AppleMusicWebKind.PLAYLIST
        CatalogShelfRole.GENRE_RELEASES,CatalogShelfRole.GENRE_LIVE_ALBUMS,CatalogShelfRole.GENRE_COMING_SOON,
        CatalogShelfRole.GENRE_ALBUMS,CatalogShelfRole.GENRE_SINGLES_EPS,CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS,
        CatalogShelfRole.GENRE_EDITORIAL_ALBUMS,CatalogShelfRole.GENRE_ARTIST_ESSENTIALS,CatalogShelfRole.GENRE_STYLE_ALBUMS,
        CatalogShelfRole.GENRE_PLAYLIST_ALBUMS,CatalogShelfRole.GENRE_PLAYLIST_RELEASES,CatalogShelfRole.GENRE_ARTIST_RELEASES->collection&&route?.kind==AppleMusicWebKind.ALBUM
        CatalogShelfRole.GENRE_FEATURED_ARTISTS,CatalogShelfRole.GENRE_STYLE_ARTISTS,
        CatalogShelfRole.GENRE_PLAYLIST_ARTISTS,CatalogShelfRole.GENRE_STYLE_ALBUM_ARTISTS,
        CatalogShelfRole.GENRE_EMERGING_ARTISTS->collection&&route?.kind==AppleMusicWebKind.ARTIST
        else->collection // legacy collection only; never admit unexplained song/station
    }
}

internal fun amsGenreWithPlaylistContinuation(
    initial: List<HomeShelf>,paging: AmsEditorialPaging?,
): List<HomeShelf> {
    var result = initial
    val explicit = paging?.additionalByHeading.orEmpty()
    val named = explicit
    val alreadyNamed = named.values.flatten().mapNotNull { it.browseId }.toSet()
    val generic = paging?.additional.orEmpty().filter {
        AppleMusicWebNativeRoute.parse(it.browseId)?.kind == AppleMusicWebKind.PLAYLIST &&
            it.browseId !in alreadyNamed
    }
    val extras = named + ("Playlists" to (named["Playlists"].orEmpty() + generic))
    for ((heading,items) in extras) {
        val role = if (heading == "Lançamentos") CatalogShelfRole.GENRE_RELEASES else amsGenreModuleRole(heading)
        val valid = items.filter { amsGenreContinuationCardAdmitted(heading,role,it) }
        if (valid.isEmpty()) continue
        val matches = result.indices.filter { index ->
            val shelf = result[index]
            if (role != null) shelf.matchesCatalogRole(role, heading)
            else shelf.catalogRole == null && shelf.title == heading
        }
        if (matches.size > 1) continue
        val index = matches.singleOrNull() ?: -1
        result = if (index < 0) result + HomeShelf(heading,valid.distinctBy { it.browseId }, catalogRole = role)
            else result.mapIndexed { i,shelf ->
                if (i == index) shelf.copy(items=(shelf.items + valid).distinctBy { it.browseId }, catalogRole = role) else shelf
            }
    }
    return result
}

internal fun canonicalGenreShowsAmsStylePlaylist(state: UiState<List<HomeShelf>>,tag: String?): Boolean =
    tag != null && tag in amsEditorialStyleParents && (state as? UiState.Success)?.data.orEmpty().any { shelf ->
        shelf.items.any { card ->
            val kind = AppleMusicWebNativeRoute.parse(card.browseId)?.kind
            kind == AppleMusicWebKind.PLAYLIST || (shelf.matchesCatalogRole(CatalogShelfRole.GENRE_STYLE_ALBUMS, "Álbuns do estilo") && kind == AppleMusicWebKind.ALBUM)
        }
    }

internal fun canonicalGenreShowsAmsReleases(state: UiState<List<HomeShelf>>): Boolean =
    (state as? UiState.Success)?.data.orEmpty().any { shelf ->
        shelf.matchesCatalogRole(CatalogShelfRole.GENRE_RELEASES, "Lançamentos") && shelf.items.any {
            AppleMusicWebNativeRoute.parse(it.browseId)?.kind == AppleMusicWebKind.ALBUM
        }
    }

internal data class AppleMusicWebEditorialUiState(
    val home: UiState<List<HomeShelf>> = UiState.Loading,
    val genres: Map<String, UiState<List<HomeShelf>>> = emptyMap(),
    val paging: Map<String?,AmsEditorialPaging> = emptyMap(),
    val nativeGenres: List<AppleMusicWebGenre> = emptyList(),
    val genreArtwork: Map<String, String> = emptyMap(),
    val sourceGenre: AriaSourceGenreProjection? = null,
)

/** ViewModel-owned state for existing Home/Explore. The BR storefront matches
 * the existing native editorial default; cache reads still require admission.
 */
internal class AppleMusicWebEditorialUiSession(
    private val scope: CoroutineScope,
    private val gate: () -> ProviderPolicyGate?,
    private val readHome: suspend (String) -> ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>>,
    private val readGenre: suspend (String, String, Boolean) -> ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>>,
    private val now: () -> Long = System::currentTimeMillis,
    private val readNext: suspend (AmsEditorialRequest) -> ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>> =
        { ProviderCallResult.Denied },
    private val readTaxonomy: suspend (String) -> ProviderCallResult<List<AppleMusicWebGenre>> =
        { ProviderCallResult.Denied },
    private val readGenreArtwork: suspend (CanonicalExploreGenre) -> ProviderCallResult<String?> =
        { ProviderCallResult.Denied },
    private val readSourceGenre: suspend (String,String) -> ProviderCallResult<AriaSourceGenreProjection> =
        { _,_ -> ProviderCallResult.Denied },
    private val readHomeProgressive:(suspend(String,suspend(AmsEditorialPage)->Unit)->ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>>)?=null,
) {
    private data class Read(
        val owner: ProviderPolicyGate, val lease: ProviderReadLease,
        val started: Long, val job: Job,
        val completeLanding: Boolean = false,
        // Age of published proof is independent of the last retry attempt.
        val snapshotStarted: Long = started,
    )
    private val reads = mutableMapOf<String?, Read>()
    private var taxonomyRead: Read? = null
    private var sourceRead: Read? = null
    private var sourceTag: String? = null
    private var coverLease: ProviderReadLease? = null
    private var coverOwner: ProviderPolicyGate? = null
    private val coverAttempts = mutableMapOf<String, Long>()
    private val _state = MutableStateFlow(AppleMusicWebEditorialUiState())
    val state = _state.asStateFlow()

    /** Held actions must still belong to the exact currently admitted feed. */
    fun containsCard(tag: String?, item: com.music.aria.data.model.ShelfItem): Boolean {
        val read = reads[tag] ?: return false
        if (read.owner !== gate() || !read.lease.isCurrent()) return false
        if (item.browseId in _state.value.paging[tag]?.rejectedIds.orEmpty()) return false
        val state = if (tag == null) _state.value.home else _state.value.genres[tag]
        return (state as? UiState.Success)?.data.orEmpty().any { item in it.items } ||
            item in _state.value.paging[tag]?.additional.orEmpty()
    }

    fun loadTaxonomy(force: Boolean = false) {
        purgeRevoked()
        val owner = gate() ?: return
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val lease = ProviderReadLease.acquire(owner,listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to key,
            ProviderCapability.CATALOG_SEARCH to key,
        )) ?: return
        val started = now()
        val prior = taxonomyRead
        if (!force && prior != null && (prior.job.isActive || started - prior.started in 0L until 15L*60L*1000L)) return
        prior?.job?.cancel()
        val job = scope.launch(start=CoroutineStart.LAZY) {
            val result = try { readTaxonomy("br") }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (taxonomyRead?.lease !== lease) return@launch
            if (gate() !== owner || !lease.isCurrent() ||
                result == ProviderCallResult.Denied || result == ProviderCallResult.Stale) {
                taxonomyRead = null
                _state.value = _state.value.copy(nativeGenres=emptyList())
                return@launch
            }
            if (result is ProviderCallResult.Success)
                _state.value = _state.value.copy(nativeGenres=result.value)
        }
        taxonomyRead = Read(owner,lease,started,job)
        val unregister = lease.cancelJobOnRevoke(job)
        job.invokeOnCompletion { unregister() }
        job.start()
    }

    fun currentGenreArtwork(): Map<String, String> =
        if (coverOwner === gate() && coverLease?.isCurrent() == true) _state.value.genreArtwork else emptyMap()

    /** Called by the visible category surface. Serial requests, negative TTL,
     * and independent cache avoid warming whole native editorial landings. */
    suspend fun loadGenreArtwork(categories: List<CanonicalExploreGenre>) {
        purgeRevoked()
        val owner = gate() ?: return
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val optionalMb = (musicBrainzIndexGenreDiscoveryCapabilities() + listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to mb,
            ProviderCapability.IDENTITY to mb,
        )).filter { (capability, provider) -> owner.open(capability, provider) != null }
        val lease = coverLease ?: ProviderReadLease.acquire(owner, listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to key,
            ProviderCapability.CATALOG_SEARCH to key,
        ) + optionalMb)?.also { coverLease = it; coverOwner = owner } ?: return
        // Independent workers prevent a sparse/slow genre from blocking all
        // the cards behind it. The transport still owns provider rate limits.
        coroutineScope {
            val pending = categories.distinctBy { it.tag }
            var next = 0
            var stopped = false
            repeat(minOf(3, pending.size)) {
                launch {
                    while (!stopped && next < pending.size) {
                        if (gate() !== owner || !lease.isCurrent() || coverLease !== lease) break
                        val category = pending[next++]
                        if (category.tag in _state.value.genreArtwork ||
                            coverAttempts[category.tag]?.let { now() - it in 0L until 30L*1000L } == true) continue
                        val result = try { readGenreArtwork(category) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                        if (gate() !== owner || !lease.isCurrent() || coverLease !== lease) break
                        when (result) {
                            is ProviderCallResult.Success -> {
                                coverAttempts[category.tag] = now()
                                result.value?.let { url ->
                                    _state.value = _state.value.copy(genreArtwork = _state.value.genreArtwork + (category.tag to url))
                                }
                            }
                            ProviderCallResult.Denied, ProviderCallResult.Stale -> stopped = true
                            is ProviderCallResult.Failed -> if ((result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))
                                stopped = true
                            null -> Unit
                        }
                        kotlinx.coroutines.delay(250)
                    }
                }
            }
        }
    }

    fun loadHome(force: Boolean = false) = load(null, force)
    fun loadGenre(tag: String, force: Boolean = false) {
        val id = com.music.aria.data.catalog.metadata.amsNativeGenreId(tag)
        if (id != null) {
            purgeRevoked()
            if (taxonomyRead?.lease?.isCurrent() != true ||
                com.music.aria.data.catalog.metadata.observedAmsGenres(_state.value.nativeGenres,"br")
                    .none { it.key.nativeId == id }) return
        }
        if (appleMusicWebGenreSupported(tag)) load(tag, force)
    }

    /** One mounted shared canonical route. A source result is not native genre ownership. */
    fun loadSourceGenre(tag:String?) {
        purgeRevoked()
        val owner=gate()
        if(tag!=null && sourceTag==tag && sourceRead?.let{it.owner===owner && it.lease.isCurrent()}==true) return
        sourceRead?.job?.cancel()
        sourceRead=null
        sourceTag=null
        _state.value=_state.value.copy(sourceGenre=null)
        if(tag==null || owner==null || canonicalAllExploreGenres.none{it.tag==tag})return
        val lease=ProviderReadLease.acquire(owner,listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
        ))?:return
        val trace=trace(tag,"aria_source_supplement")
        val job=scope.launch(start=CoroutineStart.LAZY) {
            val result=try { CatalogDecisionTrace.within(trace){readSourceGenre(tag,"br")} }
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){null}
            if(sourceRead?.lease!==lease || sourceTag!=tag || gate()!==owner || !lease.isCurrent())return@launch
            val projection=(result as? ProviderCallResult.Success)?.value?.takeIf{it.tag==tag}
            _state.value=_state.value.copy(sourceGenre=projection)
            trace?.snapshot("source_display",if(projection==null)"unavailable" else "published",projection?.shelves.orEmpty())
        }
        sourceTag=tag
        sourceRead=Read(owner,lease,now(),job)
        val unregister=lease.cancelJobOnRevoke(job)
        job.invokeOnCompletion{unregister()}
        job.start()
    }

    fun currentSourceGenre(tag:String?):AriaSourceGenreProjection? =
        _state.value.sourceGenre?.takeIf{it.tag==tag && sourceTag==tag &&
            sourceRead?.let{read->read.owner===gate() && read.lease.isCurrent()}==true}

    fun containsSourceCard(tag:String?,card:ShelfItem):Boolean =
        currentSourceGenre(tag)?.shelves?.any{card in it.items}==true

    fun clear() {
        val old = reads.values.toList() + listOfNotNull(taxonomyRead,sourceRead)
        sourceRead=null
        sourceTag=null
        taxonomyRead = null
        coverLease = null
        coverOwner = null
        coverAttempts.clear()
        reads.clear()
        _state.value = AppleMusicWebEditorialUiState()
        old.forEach { it.job.cancel() }
    }

    fun purgeRevoked() {
        val current = gate()
        sourceRead?.takeIf{it.owner!==current || !it.lease.isCurrent()}?.let{
            sourceRead=null
            sourceTag=null
            it.job.cancel()
            _state.value=_state.value.copy(sourceGenre=null)
        }
        if (coverLease != null && (coverOwner !== current || coverLease?.isCurrent() != true)) {
            coverLease = null
            coverOwner = null
            coverAttempts.clear()
            _state.value = _state.value.copy(genreArtwork = emptyMap())
        }
        taxonomyRead?.takeIf { it.owner !== current || !it.lease.isCurrent() }?.let {
            taxonomyRead = null
            it.job.cancel()
            _state.value = _state.value.copy(nativeGenres=emptyList())
        }
        val revoked = reads.filterValues { it.owner !== current || !it.lease.isCurrent() }.keys.toList()
        for (key in revoked) {
            reads.remove(key)?.job?.cancel()
            publishLanding(key, null, null)
        }
    }

    /** Landing and its cursor generation are one observable transaction. */
    private fun publishLanding(
        tag: String?, value: UiState<List<HomeShelf>>?, paging: AmsEditorialPaging?,
    ) {
        val previous = _state.value
        val landing = (value as? UiState.Success)?.data
        val rejected = landing.orEmpty().flatMap { it.items }
            .filter(::amsExplicitVideoPlaylist).mapNotNull { it.browseId }.toSet()
        var safePaging = paging?.copy(rejectedIds = paging.rejectedIds + rejected)
        val safeValue = if (landing != null) UiState.Success(
            amsEditorialAudioShelves(landing, safePaging?.rejectedIds.orEmpty())
        ) else value
        if(tag==null&&safePaging!=null)safePaging=amsHomeWindowPaging((safeValue as? UiState.Success)?.data.orEmpty(),safePaging)
        val updated = if (tag == null) previous.copy(home = safeValue ?: UiState.Loading)
        else previous.copy(genres = if (safeValue == null) previous.genres - tag
            else previous.genres + (tag to safeValue))
        _state.value = updated.copy(paging = if (safePaging == null) previous.paging - tag
            else previous.paging + (tag to safePaging))
    }

    private fun publishPaging(tag: String?, paging: AmsEditorialPaging?) {
        val previous = _state.value
        val bounded=if(tag==null&&paging!=null)amsHomeWindowPaging((previous.home as? UiState.Success)?.data.orEmpty(),paging)else paging
        _state.value = previous.copy(paging = if (bounded == null) previous.paging - tag
            else previous.paging + (tag to bounded))
    }

    /** Withdraw newly contradicted IDs from the whole generation in one
     * state publication, including held actions and already paged rails. */
    private fun publishContinuation(tag: String?, shown: List<HomeShelf>, paging: AmsEditorialPaging) {
        val rejected = paging.rejectedIds +
            (shown.flatMap { it.items } + paging.additional + paging.additionalByHeading.values.flatten())
                .filter(::amsExplicitVideoPlaylist).mapNotNull { it.browseId }
        val safeShelves = amsEditorialAudioShelves(shown, rejected)
        var safePaging = paging.copy(
            rejectedIds = rejected,
            additional=paging.additional.filterNot { it.browseId in rejected || amsExplicitVideoPlaylist(it) },
            additionalByHeading=paging.additionalByHeading.mapValues { (_,items) ->
                items.filterNot { it.browseId in rejected || amsExplicitVideoPlaylist(it) }
            }.filterValues { it.isNotEmpty() },
        )
        if(tag==null)safePaging=amsHomeWindowPaging(safeShelves,safePaging)
        val previous = _state.value
        val updated = if (tag == null) previous.copy(home=UiState.Success(safeShelves))
            else previous.copy(genres=previous.genres + (tag to UiState.Success(safeShelves)))
        _state.value = updated.copy(paging=updated.paging + (tag to safePaging))
    }

    /** One request per user scroll edge. Keep failed cursors retryable but
     * rotate them behind other independent requests; do not block the feed.
     * Refresh or revoked permission cancels the entire generation. */
    fun loadNext(tag: String?) = loadNext(tag, null)

    fun loadHomeModuleNext(role: CatalogShelfRole) = loadNext(null, role)

    fun loadGenreModuleNext(tag: String, role: CatalogShelfRole) = loadNext(tag, role)

    private fun trace(tag: String?, operation: String) = CatalogDecisionTrace.begin(
        BuiltInProviderKeys.APPLE_MUSIC_WEB,
        if (tag == null) CatalogEditorialSurface.HOME else CatalogEditorialSurface.GENRE,
        operation, tag,
    )

    private fun tracePage(flow: CatalogDecisionTrace.Flow?, result: ProviderCallResult<AppleMusicWebOutcome<AmsEditorialPage>>?) {
        if (flow == null) return
        val outcome = (result as? ProviderCallResult.Success)?.value
        val page = when (outcome) {
            is AppleMusicWebOutcome.Complete -> outcome.value
            is AppleMusicWebOutcome.Partial -> outcome.value
            else -> null
        }
        val reason = when (result) {
            ProviderCallResult.Denied -> "denied"
            ProviderCallResult.Stale -> "stale"
            is ProviderCallResult.Failed -> "failed"
            is ProviderCallResult.Success -> when (outcome) {
                is AppleMusicWebOutcome.Complete -> "complete"
                is AppleMusicWebOutcome.Partial -> outcome.reason.name
                else -> "unavailable"
            }
            null -> "exception"
        }
        flow.event("acquisition", reason, output = page?.shelves?.sumOf { it.items.size },
            counts = if (page == null) emptyMap() else mapOf("pendingCount" to page.pending.size,
                "rejectedCount" to page.rejectedIds.size, "moduleCount" to page.shelves.size))
        page?.let { flow.snapshot("acquired_snapshot", reason, it.shelves) }
    }

    private fun loadNext(tag: String?, role: CatalogShelfRole?,homeBudget:Int=3) {
        val observation = trace(tag, "ams_paging")
        purgeRevoked()
        val prior = reads[tag] ?: run { observation?.event("dispatch", "no_landing"); return }
        val paging = _state.value.paging[tag] ?: run { observation?.event("dispatch", "no_paging_state"); return }
        if (!paging.hasMore) { observation?.event("dispatch", "exhausted_or_page_limit"); return }
        val homeShown=(_state.value.home as? UiState.Success)?.data.orEmpty()
        // A fully buffered page does not require transport, even when the
        // provider has no remaining cursor. Explicit module demand wins.
        if(tag==null){
            val bufferedRole=role?:paging.homeBufferedRoles.firstOrNull()
            if(bufferedRole!=null){
                val rawCount=amsHomeRawCount(homeShown,paging,bufferedRole)
                val limit=amsHomeVisibleLimit(paging,bufferedRole)
                val target=amsHomeWindowTarget(paging,bufferedRole,rawCount)
                val mayRead=paging.pending.any{it.homeContinuationRole()==bufferedRole}
                if(rawCount>limit&&(rawCount>=target||!mayRead)){
                    publishPaging(tag,paging.copy(homeVisibleLimits=paging.homeVisibleLimits+(bufferedRole to target),
                        queuedRoles=paging.queuedRoles-bufferedRole))
                    return
                }
            }
        }
        if (prior.job.isActive || paging.loading) {
            observation?.event("dispatch", "already_running", counts = mapOf("pendingCount" to paging.pending.size))
            if (role != null && role != paging.activeRequest?.continuationRole(tag) &&
                paging.pending.any { it.continuationRole(tag) == role })
                publishPaging(tag,paging.copy(queuedRoles=paging.queuedRoles + role))
            return
        }
        // Healthy streams come first; empty-but-valid cursors remain
        // accessible, including explicit module demand. Stable ties preserve
        // source order. A failed stream cannot starve a healthy one.
        val index = paging.pending.indices
            .filter { role == null || paging.pending[it].continuationRole(tag) == role }
            .minWithOrNull(compareBy<Int> {
                if (paging.pending[it] in paging.failedRequests) 1 else 0
            }.thenBy { paging.zeroYieldStreaks[paging.pending[it]] ?: 0 }
                .thenBy { if (role == null && paging.pending[it].continuationRole(tag) == null) 0 else 1 })
            ?: -1
        if (index < 0) { observation?.event("dispatch", "no_matching_cursor"); return }
        observation?.event("dispatch", "requested", counts = mapOf("pendingCount" to paging.pending.size, "pageCount" to paging.pages))
        val request = paging.pending[index]
        val remaining = paging.pending.filterIndexed { i, _ -> i != index }
        val initial = if (tag == null) _state.value.home else _state.value.genres[tag]
        val shown = (initial as? UiState.Success)?.data ?: return
        val homeRole=if(tag==null)request.homeContinuationRole() else null
        val homeTarget=homeRole?.let{amsHomeWindowTarget(paging,it,amsHomeRawCount(shown,paging,it))}
        val newLimits=if(homeRole!=null&&homeTarget!=null)paging.homeVisibleLimits+(homeRole to homeTarget)else paging.homeVisibleLimits
        var fillSucceeded=false
        publishPaging(tag,paging.copy(loading=true,failed=false,activeRequest=request,
            homeVisibleLimits=newLimits,
            queuedRoles=paging.queuedRoles - listOfNotNull(role,homeRole).toSet()))
        val job = scope.launch(start=CoroutineStart.LAZY) {
            val result = try { CatalogDecisionTrace.within(observation) { readNext(request) } }
                catch (cancelled: CancellationException) { observation?.event("acquisition", "cancelled"); throw cancelled }
                catch (_: Exception) { null }
            tracePage(observation, result)
            if (reads[tag]?.lease !== prior.lease) { observation?.event("publication", "superseded"); return@launch }
            if (gate() !== prior.owner || !prior.lease.isCurrent() ||
                result == ProviderCallResult.Denied || result == ProviderCallResult.Stale) {
                reads.remove(tag)
                publishLanding(tag, null, null)
                return@launch
            }
            val currentPaging = _state.value.paging[tag] ?: return@launch
            val outcome = (result as? ProviderCallResult.Success)?.value
            val safePage=when(outcome){
                is AppleMusicWebOutcome.Complete->outcome.value
                is AppleMusicWebOutcome.Partial->outcome.value.takeIf{candidate->
                    outcome.reason==com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCompleteness.UNRESOLVED_EDITORIAL_REFERENCES&&
                        candidate.pending.any{next->next!=request&&sameEditorialLineage(request,next)}
                }
                else->null
            }
            val page = safePage?.takeIf { page ->
                role == null || (page.shelves.all { it.catalogRole == role } &&
                    page.pending.all { it.continuationRole(tag) == role })
            }
            val observedRejections = when (outcome) {
                is AppleMusicWebOutcome.Complete -> outcome.value.rejectedIds
                is AppleMusicWebOutcome.Partial -> outcome.value.rejectedIds
                else -> emptySet()
            }
            val pageVideoRejections = when (outcome) {
                is AppleMusicWebOutcome.Complete -> outcome.value.shelves
                is AppleMusicWebOutcome.Partial -> outcome.value.shelves
                else -> emptyList()
            }.flatMap { it.items }.filter(::amsExplicitVideoPlaylist).mapNotNull { it.browseId }
            val rejectedIds = paging.rejectedIds + observedRejections + pageVideoRejections
            // A partial refresh cannot prove the cursor was consumed, but
            // its verified identity exclusions still invalidate old cards.
            if (page == null) {
                observation?.event("paging", "cursor_retained_partial_or_role_mismatch")
                publishContinuation(tag,shown,currentPaging.copy(
                    pending=(remaining + request).distinct(),
                    rejectedIds=rejectedIds,
                    loading=false,failed=true,activeRequest=null,
                    failedRequests=paging.failedRequests + request,
                ))
                return@launch
            }
            val additional = mutableListOf<ShelfItem>()
            val byHeading = paging.additionalByHeading.toMutableMap()
            for (shelf in page.shelves) {
                // Typed editorial roles can legitimately overlap; only
                // untyped legacy pages retain the global deduplication rule.
                val shelfRole = if(tag==null)shelf.catalogRole?:amsHomeRoleForHeading(shelf.title) else shelf.catalogRole
                if(tag==null&&shelfRole!=request.homeContinuationRole())continue
                val relatedRoles = if (tag != null) amsGenreRelatedOverlapRoles(shelfRole) else emptySet()
                val sameRoleExisting = if (shelfRole == null) emptyList() else
                    shown.filter { it.matchesCatalogRole(shelfRole, shelf.title) }
                        .flatMap { it.items } + byHeading[shelf.title].orEmpty()
                val relatedRoleExisting = if (relatedRoles.isEmpty()) emptyList() else {
                    val visible = shown.filter { existingShelf ->
                        val role = existingShelf.catalogRole ?: amsGenreModuleRole(existingShelf.title)
                        role != null && role in relatedRoles && role != shelfRole
                    }.flatMap { it.items }
                    val paged = byHeading.filter { (heading, _) ->
                        amsGenreModuleRole(heading)?.let { it in relatedRoles && it != shelfRole } == true
                    }.values.flatten()
                    visible + paged
                }
                val existing = if (tag==null||shelfRole == null)
                    shown.flatMap { it.items } + paging.additional + additional + byHeading.values.flatten()
                else sameRoleExisting + relatedRoleExisting
                val relatedIds = relatedRoleExisting.mapNotNull { it.browseId }.toHashSet()
                val sameRoleIds = sameRoleExisting.mapNotNull { it.browseId }.toHashSet()
                val seen = existing.mapNotNull { it.browseId }.toHashSet().apply { addAll(rejectedIds) }
                val accepted = shelf.items.filter { card ->
                    val admitted=if(tag==null)amsHomeContinuationCardAdmitted(shelf.title,shelfRole,card)
                        else amsGenreContinuationCardAdmitted(shelf.title,shelfRole,card)
                    admitted&&card.browseId?.let(seen::add)==true
                }
                observation?.event("paging_filter", "admitted", shelf.items.size, accepted.size, shelf,
                    counts = mapOf(
                        "countRelatedRoleDuplicates" to shelf.items.count {
                            it.browseId?.let(relatedIds::contains) == true
                        },
                        "countSameRoleDuplicates" to shelf.items.count {
                            it.browseId?.let(sameRoleIds::contains) == true
                        },
                    ))
                additional += accepted
                if (accepted.isNotEmpty()) byHeading[shelf.title] =
                    (byHeading[shelf.title].orEmpty() + accepted).distinctBy { it.browseId }
            }
            val streak = if (additional.isEmpty())
                (paging.zeroYieldStreaks[request] ?: 0) + 1 else 0
            val completed = paging.completedRequests + request
            val pending = (remaining + page.pending).distinct().filterNot { it in completed }
            val streaks = paging.zeroYieldStreaks.filterKeys { it in pending }.toMutableMap()
            // Only the same native room/resource lineage inherits a streak.
            // A whole-curator refresh or independent room is not equivalent.
            for(next in page.pending){
                if(next in pending&&next!=request&&sameEditorialLineage(request,next)){
                    if(streak==0)streaks.remove(next)else streaks[next]=streak
                }
            }
            observation?.event("paging", if (additional.isEmpty()) "cursor_consumed_zero_yield"
                else "cursor_consumed", page.shelves.sumOf { it.items.size }, additional.size,
                counts = mapOf("consecutiveEmpty" to streak, "pendingCount" to pending.size,
                    "count_sparseCursors" to streaks.size, "count_videoExcluded" to pageVideoRejections.size))
            fillSucceeded=homeRole!=null&&pending.any{it.homeContinuationRole()==homeRole}
            publishContinuation(tag,shown,currentPaging.copy(
                pending=pending,
                completedRequests=completed,
                zeroYieldStreaks=streaks,
                failedRequests=(paging.failedRequests - request).intersect(pending.toSet()),
                additional=(paging.additional + additional).distinct(),
                additionalByHeading=byHeading,
                rejectedIds=rejectedIds,
                loading=false,failed=false,pages=paging.pages+1,activeRequest=null,
            ))
        }
        reads[tag] = prior.copy(job=job)
        val unregister = prior.lease.cancelJobOnRevoke(job)
        job.invokeOnCompletion {
            unregister()
            // Serialize transport while honoring independent user demand.
            // Re-read the current generation before dispatching queued work.
            scope.launch {
                if (reads[tag]?.lease !== prior.lease || !prior.lease.isCurrent()) return@launch
                val latest = _state.value.paging[tag] ?: return@launch
                val nextRole = latest.queuedRoles.firstOrNull { it in latest.moduleRoles(tag) }
                if (nextRole != null) loadNext(tag,nextRole)
                else if(tag==null&&role!=null&&fillSucceeded&&homeRole!=null&&homeTarget!=null&&homeBudget>1&&
                    amsHomeRawCount((_state.value.home as? UiState.Success)?.data.orEmpty(),latest,homeRole)<homeTarget)
                    loadNext(tag,homeRole,homeBudget-1)
                else if (latest.queuedRoles.isNotEmpty())
                    publishPaging(tag,latest.copy(queuedRoles=emptySet()))
            }
        }
        job.start()
    }

    private fun load(tag: String?, force: Boolean) {
        val observation = trace(tag, "ams_landing")
        purgeRevoked()
        val owner = gate() ?: run { observation?.event("dispatch", "no_gate"); return }
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val requirements = buildList {
            add(ProviderCapability.EDITORIAL_DISCOGRAPHY to key)
            if (tag != null && (com.music.aria.data.catalog.metadata.amsNativeGenreId(tag) != null ||
                tag in amsEditorialStyleParents && owner.open(ProviderCapability.CATALOG_SEARCH,key) != null))
                add(ProviderCapability.CATALOG_SEARCH to key)
        }
        val lease = ProviderReadLease.acquire(owner, requirements) ?: run { observation?.event("dispatch", "lease_denied"); return }
        val started = now()
        val prior = reads[tag]
        // Incomplete cold starts remain displayable, but use a short retry
        // window instead of claiming a complete fifteen-minute landing.
        if (!force && prior != null &&
            (prior.job.isActive || (if (prior.completeLanding)
                started - prior.snapshotStarted in 0L until 15L * 60L * 1000L
            else started - prior.started in 0L until 30_000L))) {
            observation?.event("dispatch", if (prior.job.isActive) "already_running" else "fresh_snapshot_reused")
            return
        }
        observation?.event("dispatch", if (force) "forced_refresh" else "requested")
        // Retain only an already admitted, still-fresh snapshot in this exact
        // route and gate. A new authorization generation never inherits it.
        val previous = (if (tag == null) _state.value.home else _state.value.genres[tag])
            as? UiState.Success<List<HomeShelf>>
        val retained = previous?.takeIf {
            it.data.isNotEmpty() && prior != null && prior.owner === owner && prior.lease.isCurrent() &&
                started - prior.snapshotStarted in 0L until 15L * 60L * 1000L
        }
        val retainedPaging = if (retained != null)
            _state.value.paging[tag]?.copy(loading=false, activeRequest=null, queuedRoles=emptySet()) else null
        reads.remove(tag)?.job?.cancel()
        if (retained == null) {
            publishLanding(tag, UiState.Loading, null)
        } else publishPaging(tag,retainedPaging)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var publishedProgress=false
            val progressive=readHomeProgressive
            val result = try {
                CatalogDecisionTrace.within(observation) {
                    if(tag==null&&progressive!=null)progressive("br"){partial->
                        // Native transport runs on IO. Read leases and observable
                        // state belong to the ViewModel's original dispatcher.
                        withContext(scope.coroutineContext.minusKey(Job)){
                            if(retained==null&&reads[tag]?.lease===lease&&gate()===owner&&lease.isCurrent()&&partial.shelves.isNotEmpty()){
                                val oldPaging=_state.value.paging[tag]
                                val pending=partial.pending.distinct()
                                val queue=oldPaging?.queuedRoles.orEmpty().filter{r->pending.any{it.homeContinuationRole()==r}}.toSet()
                                publishLanding(tag,UiState.Success(partial.shelves),
                                    AmsEditorialPaging(pending=pending,loading=true,queuedRoles=queue,
                                        homeVisibleLimits=oldPaging?.homeVisibleLimits.orEmpty(),
                                        rejectedIds=oldPaging?.rejectedIds.orEmpty()+partial.rejectedIds))
                                if(!publishedProgress)observation?.event("publication","first_home_room",output=partial.shelves.sumOf{it.items.size})
                                publishedProgress=true
                            }
                        }
                    }else if (tag == null) readHome("br") else readGenre(tag, "br", force)
                }
            } catch (cancelled: CancellationException) {
                observation?.event("acquisition", "cancelled")
                throw cancelled
            } catch (_: Exception) { null }
            tracePage(observation, result)
            if (reads[tag]?.lease !== lease) { observation?.event("publication", "superseded"); return@launch }
            if (gate() !== owner || !lease.isCurrent() ||
                result == ProviderCallResult.Denied || result == ProviderCallResult.Stale) {
                reads.remove(tag)
                publishLanding(tag, null, null)
                return@launch
            }
            val outcome = (result as? ProviderCallResult.Success)?.value
            val page = when (outcome) {
                is AppleMusicWebOutcome.Complete -> outcome.value
                is AppleMusicWebOutcome.Partial -> outcome.value.takeIf { it.shelves.isNotEmpty() }
                else -> null
            }
            // A nonempty partial response still cannot establish that missing
            // modules disappeared or that the previous cursor was exhausted.
            if (outcome !is AppleMusicWebOutcome.Complete && retained != null && prior != null &&
                now() - prior.snapshotStarted in 0L until 15L * 60L * 1000L) {
                observation?.event("publication", "retained_previous_snapshot")
                // Failure must not extend the old snapshot's age or consume its
                // cursors. Explicit contradictions still remove old cards.
                reads[tag]?.let { reads[tag] = it.copy(snapshotStarted=prior.snapshotStarted,completeLanding=prior.completeLanding) }
                val rejected = (outcome as? AppleMusicWebOutcome.Partial)?.value?.rejectedIds.orEmpty()
                publishContinuation(tag,retained.data,(retainedPaging ?: AmsEditorialPaging()).let {
                    it.copy(rejectedIds=it.rejectedIds + rejected,failed=true)
                })
                return@launch
            }
            val terminal=(result as? ProviderCallResult.Failed)?.cause.let{(it as? AppleMusicWebHttpException)?.status in setOf(401,403,429)}
            if(tag==null&&publishedProgress&&page==null&&!terminal){
                val partial=(_state.value.home as? UiState.Success)?.data.orEmpty()
                val p=_state.value.paging[tag]
                if(partial.isNotEmpty()&&p!=null){
                    publishContinuation(tag,partial,p.copy(loading=false,failed=true))
                    observation?.event("publication","retained_cold_home_progress")
                    return@launch
                }
            }
            reads[tag]?.let {
                reads[tag] = it.copy(completeLanding=outcome is AppleMusicWebOutcome.Complete)
            }
            val queuedHome=if(tag==null)_state.value.paging[tag]?.queuedRoles.orEmpty()else emptySet()
            publishLanding(tag, if (page == null) UiState.Error("Catálogo editorial indisponível.")
                else UiState.Success(page.shelves.map { shelf ->
                    shelf.copy(items=shelf.items.filterNot { it.browseId in page.rejectedIds })
                }.filter { it.items.isNotEmpty() }),
                page?.let { AmsEditorialPaging(pending=it.pending,rejectedIds=it.rejectedIds+(if(tag==null&&publishedProgress)_state.value.paging[tag]?.rejectedIds.orEmpty()else emptySet()),
                    queuedRoles=queuedHome.filter{role->it.pending.any{p->p.homeContinuationRole()==role}}.toSet(),
                    homeVisibleLimits=if(tag==null)_state.value.paging[tag]?.homeVisibleLimits.orEmpty()else emptyMap(),
                    failed=outcome is AppleMusicWebOutcome.Partial) })
            val published = if (tag == null) _state.value.home else _state.value.genres[tag]
            val finalShelves = (published as? UiState.Success)?.data.orEmpty()
            observation?.snapshot("landing_snapshot", if (published is UiState.Success) "published" else "error", finalShelves)
            if (page != null) observation?.event("landing_filter", "identity_and_video_exclusions", page.shelves.sumOf { it.items.size }, finalShelves.sumOf { it.items.size })
        }
        reads[tag] = Read(owner, lease, started, job)
        val unregister = lease.cancelJobOnRevoke(job)
        job.invokeOnCompletion {
            unregister()
            if(tag==null)scope.launch{
                if(reads[tag]?.lease!==lease||!lease.isCurrent())return@launch
                val latest=_state.value.paging[tag]?:return@launch
                val nextRole=latest.queuedRoles.firstOrNull{it in latest.homeModuleRoles}
                if(nextRole!=null)loadNext(tag,nextRole)
            }
        }
        job.start()
    }
}
