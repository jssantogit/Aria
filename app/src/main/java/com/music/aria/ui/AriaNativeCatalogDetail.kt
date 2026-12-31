package com.music.aria.ui

import com.music.aria.data.catalog.provider.spotify.Key as SpotifyKey
import com.music.aria.data.catalog.provider.spotify.Kind as SpotifyKind
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicKind
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicScopedId
import com.music.aria.data.model.*
import com.music.aria.data.providers.*
import com.music.aria.ui.screens.NativeMetadataTrack

/** An exact catalog-native route. No video ID or fabricated canonical identity. */
internal data class AriaNativeDetailRoute(
    val provider:ProviderKey,val kind:BrowseType,val nativeId:String,val market:String?,val key:String,
) {
    companion object {
        fun parse(raw:String?):AriaNativeDetailRoute? {
            val y=YouTubeMusicScopedId.parse(raw)
            if(y!=null) {
                val kind=when(y.kind){
                    YouTubeMusicKind.ARTIST->BrowseType.ARTIST
                    YouTubeMusicKind.ALBUM->BrowseType.ALBUM
                    YouTubeMusicKind.PLAYLIST->BrowseType.PLAYLIST
                    else->return null
                }
                return AriaNativeDetailRoute(BuiltInProviderKeys.YOUTUBE_MUSIC,kind,y.nativeId,y.market,y.toString())
            }
            val s=SpotifyKey.parse(raw) ?: return null
            if(raw!=s.uri)return null // canonical native route, not an external URL
            val kind=when(s.kind){
                SpotifyKind.ARTIST->BrowseType.ARTIST
                SpotifyKind.ALBUM->BrowseType.ALBUM
                SpotifyKind.PLAYLIST->BrowseType.PLAYLIST
                else->return null
            }
            return AriaNativeDetailRoute(BuiltInProviderKeys.SPOTIFY,kind,s.id,null,s.uri)
        }
    }
}

/** Source-owned opaque continuation, not a user-facing route or a media URL. */
internal data class AriaNativeDetailCursor(
    val route:AriaNativeDetailRoute,val slot:String,val page:Int,val token:String,
    val offset:Int=0,val target:String?=null,val params:String?=null,
) {
    init { require(page>=2&&offset>=0&&token.isNotBlank()&&token.length<=4096) }
}

internal data class AriaNativeDetailSnapshot(
    val route:AriaNativeDetailRoute,val page:DetailPage,val tracks:List<NativeMetadataTrack>,
    val continuations:Map<String,AriaNativeDetailCursor> = emptyMap(),
    val rawPositions:Int=0,val visited:Set<AriaNativeDetailCursor> = emptySet(),
) {
    /** The presentation exposes windows; transport may buffer more. */
    fun visibleTracks(limit:Int=20)=tracks.take(limit.coerceAtLeast(0))
}

internal data class AriaNativeDetailChunk(
    val route:AriaNativeDetailRoute,val tracks:List<NativeMetadataTrack> = emptyList(),
    val sections:List<HomeShelf> = emptyList(),val next:AriaNativeDetailCursor?=null,
    val rawPositions:Int=0,
)

internal interface AriaNativeDetailSource {
    val provider:ProviderKey
    suspend fun first(route:AriaNativeDetailRoute):ProviderCallResult<AriaNativeDetailSnapshot>
    suspend fun next(cursor:AriaNativeDetailCursor):ProviderCallResult<AriaNativeDetailChunk>
}

/** Same DetailPage/metadata track model used by the existing DetailScreen.
 * Never create Song objects from native identifiers. Retain repeated
 * collection recordings at different physical positions. */
internal fun appendAriaNativeDetail(
    before:AriaNativeDetailSnapshot,cursor:AriaNativeDetailCursor,chunk:AriaNativeDetailChunk,
):AriaNativeDetailSnapshot? {
    if(before.route!=chunk.route||cursor.route!=before.route||
        before.continuations[cursor.slot]!=cursor||cursor in before.visited)return null
    val next=chunk.next
    if(next!=null&&(next.route!=cursor.route||next.slot!=cursor.slot||
        next.page!=cursor.page+1||next in before.visited||next.token==cursor.token))return null
    if(cursor.slot=="tracks"){
        if(cursor.offset!=before.rawPositions||chunk.rawPositions<cursor.offset)return null
        val positions=chunk.tracks.map{it.sourcePosition?.toIntOrNull()?:return null}
        if(positions.zipWithNext().any{it.first>=it.second}||
            positions.any{it<=cursor.offset||it>chunk.rawPositions})return null
        if(next!=null&&(next.offset!=chunk.rawPositions||chunk.rawPositions<=cursor.offset))return null
    }
    val merged=linkedMapOf<String,HomeShelf>()
    for(s in before.page.sections+chunk.sections){
        val old=merged[s.title]
        merged[s.title]=if(old==null)s else old.copy(
            items=(old.items+s.items).distinctBy{it.browseId})
    }
    val cursors=before.continuations-cursor.slot+
        (next?.let{mapOf(it.slot to it)}?:emptyMap())
    return before.copy(page=before.page.copy(sections=merged.values.toList()),
        tracks=before.tracks+chunk.tracks,continuations=cursors,
        rawPositions=if(cursor.slot=="tracks")chunk.rawPositions else before.rawPositions,
        visited=before.visited+cursor)
}

/** Gate-bound detail access. Callers can only navigate from current admitted
 * roots or exact related cards. Each page has a single source and cursor. */
internal class AriaNativeDetailReader(
    private val gate:()->ProviderPolicyGate?,sources:List<AriaNativeDetailSource>,
) {
    private val adapters=sources.associateBy{it.provider}.also{require(it.size==sources.size)}
    private var current:AriaNativeDetailSnapshot?=null
    private var generation=0L
    private var lease:ProviderReadLease?=null
    fun clear(){generation++;current=null;lease=null}
    fun visible():AriaNativeDetailSnapshot?=current?.takeIf{lease?.isCurrent()==true}
    private suspend fun <T> read(route:AriaNativeDetailRoute,
        block:suspend(AriaNativeDetailSource)->ProviderCallResult<T>):ProviderCallResult<T> {
        val owner=gate()?:return ProviderCallResult.Denied
        val source=adapters[route.provider]?:return ProviderCallResult.Denied
        val result=ProviderQueryExecutor(owner).execute(ProviderCapability.EDITORIAL_DISCOGRAPHY,route.provider){block(source)}
        if(gate()!==owner)return ProviderCallResult.Stale
        return when(result){
            is ProviderCallResult.Success->result.value
            is ProviderCallResult.Failed->result
            ProviderCallResult.Denied->ProviderCallResult.Denied
            ProviderCallResult.Stale->ProviderCallResult.Stale
        }
    }
    suspend fun open(card:ShelfItem,allowVerifiedCardArtwork:Boolean=false,admitted:(ShelfItem)->Boolean):ProviderCallResult<AriaNativeDetailSnapshot> {
        if(!admitted(card)||card.videoId!=null)return ProviderCallResult.Denied
        val route=AriaNativeDetailRoute.parse(card.browseId)?:return ProviderCallResult.Denied
        clear()
        val epoch=generation
        val ticket=ProviderReadLease.acquire(gate(),listOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to route.provider))
            ?:return ProviderCallResult.Denied
        val result=read(route){it.first(route)}
        if(epoch!=generation||!admitted(card)||!ticket.isCurrent())return ProviderCallResult.Stale
        return when(result){
            is ProviderCallResult.Success->if(result.value.route==route&&result.value.page.browseId==route.key&&
                result.value.page.type==route.kind){
                    val native=result.value
                    val fallback=card.thumbnailUrl?.takeIf{allowVerifiedCardArtwork&&native.page.thumbnailUrl.isNullOrBlank()&&
                        route.kind in setOf(BrowseType.ARTIST,BrowseType.ALBUM)&&it.startsWith("https://")}
                    val accepted=if(fallback==null)native else native.copy(page=native.page.copy(thumbnailUrl=fallback))
                    current=accepted;lease=ticket;ProviderCallResult.Success(accepted)
                }else ProviderCallResult.Failed(IllegalStateException("Wrong catalog detail"))
            else->result
        }
    }

    suspend fun loadMore(before:AriaNativeDetailSnapshot,slot:String):ProviderCallResult<AriaNativeDetailSnapshot> {
        if(visible()!==before)return ProviderCallResult.Denied
        val cursor=before.continuations[slot]?:return ProviderCallResult.Denied
        if(cursor.route!=before.route||cursor in before.visited)return ProviderCallResult.Denied
        val result=read(before.route){it.next(cursor)}
        if(visible()!==before)return ProviderCallResult.Stale
        return when(result){
            is ProviderCallResult.Success->appendAriaNativeDetail(before,cursor,result.value)?.let{
                current=it;ProviderCallResult.Success(it)
            }?:ProviderCallResult.Failed(IllegalStateException("Invalid catalog continuation"))
            is ProviderCallResult.Failed->result
            ProviderCallResult.Denied->ProviderCallResult.Denied
            ProviderCallResult.Stale->ProviderCallResult.Stale
        }
    }
}

/** Never reinterpret a title, recording ID or foreign storefront as an entity. */
internal fun linkedCatalogEntity(id:String?,type:BrowseType,recording:String?):String?{
    if(id.isNullOrBlank() || type !in setOf(BrowseType.ARTIST,BrowseType.ALBUM))return null
    val artist=type==BrowseType.ARTIST
    val kind=if(artist)"artist" else "album"
    val native=AriaNativeDetailRoute.parse(id)
    val scope=when{
        native!=null && native.kind==type -> if(native.provider==BuiltInProviderKeys.SPOTIFY)
            "spotify:track:" else "youtube_music:${native.market}:song:"
        id.startsWith("apple_music_web:") && AppleMusicWebNativeRoute.parse(id)?.kind?.name==kind.uppercase() ->
            id.substringBefore(":$kind:")+":song:"
        id.matches(Regex("itunes:[a-z]{2}:$kind:[1-9][0-9]{0,11}")) ->
            id.substringBefore(":$kind:")+":track:"
        (if(artist)id.startsWith("catalog:ARTIST:") else
            id.startsWith("catalog:RELEASE:")||id.startsWith("catalog:RELEASE_GROUP:")) &&
            id.count{it==':'}==2 &&
            com.music.aria.ui.screens.isVerifiedCatalogRecordingId(id.substringAfterLast(':'))->"catalog:RECORDING:"
        else->return null
    }
    return id.takeIf{recording.isNullOrBlank() || recording.startsWith(scope)}
}
