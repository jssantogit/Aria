package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.safeAppleArtwork
import com.music.aria.data.catalog.metadata.nativeGenreRouteProvider
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderRuntime

/** Independent, lease-bound metadata projection, not native editorial ownership.
 * Aliases are exact typed MBIDs, never name-based merging or playback authority. */
internal data class AriaSourceGenreProjection(
    val tag:String,
    val shelves:List<HomeShelf>,
    val mbAliases:Map<String,String>,
)

internal fun ariaSourceSupplementTag(tag:String?,visible:Boolean,ordered:List<ProviderKey>,base:CatalogGenreDisplay):String? =
    tag?.takeIf { visible && canonicalAllExploreGenres.any{g->g.tag==it} &&
        nativeGenreRouteProvider(it)==null &&
        BuiltInProviderKeys.APPLE_MUSIC_WEB in ordered &&
        BuiltInProviderKeys.MUSICBRAINZ in ordered &&
        (base.editorialProvider==BuiltInProviderKeys.MUSICBRAINZ ||
            (base.editorialProvider==null && base.state is UiState.Error)) }

/** Keep only exact, noncontradictory source IDs within this route, irrespective
 * of the order in which native and MB pages became available. */
internal fun ariaSourceGenreProjection(tag:String,market:String,shelves:List<HomeShelf>,
    artists:List<AriaSourceArtistSeed>,tracks:List<AriaSourceTrackSeed>):AriaSourceGenreProjection {
    val aliases=buildList<Pair<String,String>> {
        artists.filter{it.route==tag && it.storefront==market && sourceCanonicalMbid(it.mbid)}.forEach {
            add("apple_music_web:$market:artist:${it.id}" to "catalog:ARTIST:${it.mbid}")
        }
        tracks.filter{it.route==tag && it.storefront==market}.forEach {
            add("apple_music_web:$market:song:${it.id}" to "catalog:RECORDING:${it.mbid}")
        }
    }.groupBy({it.first},{it.second}).mapNotNull{(id,ids)->ids.distinct().singleOrNull()?.let{id to it}}.toMap()
    val cards=shelves.flatMap{it.items}.mapNotNull{it.browseId}.toSet()
    return AriaSourceGenreProjection(tag,shelves,aliases.filterKeys{it in cards})
}

private fun sourceProjectionMatches(card:ShelfItem,source:ShelfItem):Boolean =
    sourceNameKey(card.title)==sourceNameKey(source.title) &&
        (card.browseId.orEmpty().startsWith("catalog:ARTIST:") ||
            (sourceNameKey(card.subtitle)==sourceNameKey(source.subtitle) &&
                (card.recordingIsrc==null || card.recordingIsrc==source.recordingIsrc) &&
                (card.recordingDurationMs==null || source.recordingDurationMs?.let {
                    kotlin.math.abs(it-card.recordingDurationMs!!)<=3000
                }==true)))

/** The primary shelf and its MB action remain unchanged except for independently
 * proven artwork. Duplicate exact identities are not appended a second time. */
internal fun withAriaSourceGenreProjection(base:CatalogGenreDisplay,source:AriaSourceGenreProjection?):CatalogGenreDisplay {
    if(source==null || source.shelves.isEmpty() ||
        (base.editorialProvider!=BuiltInProviderKeys.MUSICBRAINZ &&
            !(base.editorialProvider==null && base.state is UiState.Error)))return base
    if(base.state is UiState.Loading)return base
    val original=(base.state as? UiState.Success)?.data.orEmpty()
    val indexed=source.shelves.flatMap{it.items}.mapNotNull { card ->
        val alias=source.mbAliases[card.browseId]?:return@mapNotNull null
        alias to card
    }.groupBy({it.first},{it.second}).mapNotNull{(id,rows)->rows.distinct().singleOrNull()?.let{id to it}}.toMap()
    val enriched=original.map{rail->rail.copy(items=rail.items.map{card->
        val verified=indexed[card.browseId]?.takeIf{sourceProjectionMatches(card,it)}
        val art=safeAppleArtwork(verified?.thumbnailUrl)
        if(art==null || safeAppleArtwork(card.thumbnailUrl)!=null)card else card.copy(thumbnailUrl=art)
    })}
    val seen=enriched.flatMap{it.items}.mapNotNull{it.browseId}.toHashSet()
    val isrcs=enriched.flatMap{it.items}.mapNotNull{it.recordingIsrc}.toHashSet()
    var page=AmsEditorialPage(enriched)
    for(shelf in source.shelves) {
        val extra=shelf.items.filter{card->
            val id=card.browseId?:return@filter false
            id !in seen && source.mbAliases[id] !in seen &&
                (card.recordingIsrc==null || card.recordingIsrc !in isrcs)
        }
        if(extra.isEmpty())continue
        page=when(shelf.catalogRole){
            CatalogShelfRole.GENRE_STYLE_SONGS->withAriaSourceTracks(page,shelf.copy(items=extra))
            CatalogShelfRole.GENRE_FEATURED_ARTISTS->withAriaSourceArtists(page,shelf.copy(items=extra))
            else->page
        }
        seen.addAll(extra.mapNotNull{it.browseId})
        isrcs.addAll(extra.mapNotNull{it.recordingIsrc})
    }
    if(page.shelves.isEmpty())return base
    val result=orderGenreEditorialShelves(page.shelves)
    if(result==original)return base
    CatalogDecisionTrace.begin(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogEditorialSurface.GENRE,
        "aria_source_supplement",source.tag)?.snapshot("mixed_projection","published",result)
    return base.copy(state=UiState.Success(result))
}

@Composable
internal fun rememberAriaSourceGenreDisplay(session:AppleMusicWebEditorialUiSession,
    tag:String?,visible:Boolean,ordered:List<ProviderKey>,base:CatalogGenreDisplay,
    observed:AriaSourceGenreProjection?):CatalogGenreDisplay {
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val sourceTag=ariaSourceSupplementTag(tag,visible,ordered,base)
    LaunchedEffect(session,sourceTag,ordered,policy) { session.loadSourceGenre(sourceTag) }
    DisposableEffect(session) { onDispose { session.loadSourceGenre(null) } }
    return withAriaSourceGenreProjection(base,observed?.takeIf {
        it===session.currentSourceGenre(sourceTag)
    })
}
