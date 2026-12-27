package com.music.aria.ui

import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.model.*
import com.music.aria.data.providers.*
import com.music.aria.ui.screens.NativeMetadataTrack

private fun invalidDetail(message:String):ProviderCallResult.Failed=
    ProviderCallResult.Failed(IllegalStateException(message))

private fun detailHeader(route:AriaNativeDetailRoute,title:String,credit:String?,art:String?,
    sections:List<HomeShelf> = emptyList(),description:String?=null)=DetailPage(
    browseId=route.key,title=title,subtitle=credit.orEmpty(),thumbnailUrl=art,
    songs=UiState.Success(emptyList()),type=route.kind,sections=sections,description=description,
)

private fun sections(vararg rows:Pair<String,List<ShelfItem>>)=rows.mapNotNull{(name,items)->
    items.distinctBy{it.browseId}.takeIf{it.isNotEmpty()}?.let{HomeShelf(name,it)}
}

/** YTM metadata-only adapter to the existing neutral DetailPage. */
internal class YouTubeMusicAriaDetailSource(private val gateway:YouTubeMusicCatalogGateway):AriaNativeDetailSource {
    override val provider=BuiltInProviderKeys.YOUTUBE_MUSIC
    private fun market(route:AriaNativeDetailRoute)=YouTubeMusicMarket(route.market!!.uppercase(),"pt-BR")
    private fun valid(route:AriaNativeDetailRoute,item:YouTubeMusicItem,kind:YouTubeMusicKind)=
        item.market==route.market&&item.kind==kind&&YouTubeMusicScopedId.parse(item.scopedId)!=null&&item.title.isNotBlank()
    private fun cards(route:AriaNativeDetailRoute,values:List<YouTubeMusicItem>,kind:YouTubeMusicKind)=
        values.filter{valid(route,it,kind)}.map{item->ShelfItem(item.title,
            item.artists.joinToString(", "){it.name}.ifBlank{item.releaseYear?.toString().orEmpty()},
            YouTubeMusicArtwork.sanitizeAndResize(item.artworkUrl),null,item.scopedId)}
    private fun tracks(route:AriaNativeDetailRoute,values:List<YouTubeMusicItem>,offset:Int):List<NativeMetadataTrack> =
        values.filter{valid(route,it,YouTubeMusicKind.SONG)&&YouTubeMusicVideoFilter.isAllowedAudioTrack(it.musicVideoType)}
            .map{t->NativeMetadataTrack(t.scopedId,t.title,t.artists.joinToString(", "){it.name},null,null,
                sourcePosition=t.sourcePosition?.let{(offset+it).toString()},durationMs=t.durationMs,
                artworkUri=YouTubeMusicArtwork.sanitizeAndResize(t.artworkUrl),albumTitle=t.album?.title)}

    private fun <T> response(route:AriaNativeDetailRoute,value:ProviderCallResult<YouTubeMusicCatalogResponse<T>>):ProviderCallResult<T> =
        when(value){
            is ProviderCallResult.Success->{
                val r=value.value
                if(r.provider!=provider||r.capability!=ProviderCapability.EDITORIAL_DISCOGRAPHY||r.storefront!=route.market)
                    invalidDetail("Foreign native detail")
                else when(val outcome=r.outcome){
                    is YouTubeMusicOutcome.Complete->ProviderCallResult.Success(outcome.value)
                    is YouTubeMusicOutcome.Partial->ProviderCallResult.Success(outcome.value)
                    is YouTubeMusicOutcome.Unavailable->invalidDetail("Catalog unavailable")
                }
            }
            is ProviderCallResult.Failed->value
            ProviderCallResult.Denied->ProviderCallResult.Denied
            ProviderCallResult.Stale->ProviderCallResult.Stale
        }

    override suspend fun first(route:AriaNativeDetailRoute):ProviderCallResult<AriaNativeDetailSnapshot>{
        if(route.provider!=provider||route.market==null||!YouTubeMusicOperationRegistry.isSafePublicBrowseId(route.nativeId))
            return ProviderCallResult.Denied
        if(route.kind==BrowseType.ARTIST)return when(val result=response(route,gateway.artist(route.nativeId,market(route)))){
            is ProviderCallResult.Success->{
                val a=result.value
                if(a.id!=route.nativeId||a.market!=route.market||a.name.isBlank())return invalidDetail("Artist identity mismatch")
                val cursor=linkedMapOf<String,AriaNativeDetailCursor>()
                for((slot,link) in listOf("albums" to a.allAlbumsLink,"singles" to a.allSinglesLink)){
                    if(link!=null&&YouTubeMusicOperationRegistry.isSafePublicBrowseId(link.browseId))
                        cursor[slot]=AriaNativeDetailCursor(route,slot,2,"initial",target=link.browseId,params=link.params)
                }
                val shelves=sections("Álbuns" to cards(route,a.albums,YouTubeMusicKind.ALBUM),
                    "Singles e EPs" to cards(route,a.singlesAndEps,YouTubeMusicKind.ALBUM),
                    "Artistas semelhantes" to cards(route,a.relatedArtists,YouTubeMusicKind.ARTIST))
                ProviderCallResult.Success(AriaNativeDetailSnapshot(route,
                    detailHeader(route,a.name,"Artista",YouTubeMusicArtwork.sanitizeAndResize(a.artworkUrl),shelves,a.description),
                    tracks(route,a.topSongs,0),cursor))
            }
            is ProviderCallResult.Failed->result
            ProviderCallResult.Denied->ProviderCallResult.Denied
            ProviderCallResult.Stale->ProviderCallResult.Stale
        }
        val expected=when(route.kind){BrowseType.ALBUM->YouTubeMusicKind.ALBUM;BrowseType.PLAYLIST->YouTubeMusicKind.PLAYLIST;else->return ProviderCallResult.Denied}
        val read=if(expected==YouTubeMusicKind.ALBUM)gateway.album(route.nativeId,market(route)) else gateway.playlist(route.nativeId,market(route))
        return when(val result=response(route,read)){
            is ProviderCallResult.Success->{
                val a=result.value
                val expectedId=if(expected==YouTubeMusicKind.PLAYLIST&&!route.nativeId.startsWith("VL"))"VL"+route.nativeId else route.nativeId
                if(a.id!=expectedId||a.kind!=expected||a.market!=route.market||a.title.isBlank())
                    return invalidDetail("Collection identity mismatch")
                val next=a.continuation?.let{AriaNativeDetailCursor(route,"tracks",2,it,a.rawPositionCount)}
                ProviderCallResult.Success(AriaNativeDetailSnapshot(route,
                    detailHeader(route,a.title,a.subtitle,YouTubeMusicArtwork.sanitizeAndResize(a.artworkUrl)),
                    tracks(route,a.tracks,0),next?.let{mapOf("tracks" to it)}?:emptyMap(),a.rawPositionCount))
            }
            is ProviderCallResult.Failed->result
            ProviderCallResult.Denied->ProviderCallResult.Denied
            ProviderCallResult.Stale->ProviderCallResult.Stale
        }
    }

    override suspend fun next(cursor:AriaNativeDetailCursor):ProviderCallResult<AriaNativeDetailChunk>{
        val route=cursor.route
        if(route.provider!=provider||route.market==null)return ProviderCallResult.Denied
        val read=when(cursor.slot){
            "tracks"->{
                val kind=when(route.kind){BrowseType.ALBUM->YouTubeMusicKind.ALBUM;BrowseType.PLAYLIST->YouTubeMusicKind.PLAYLIST;else->return ProviderCallResult.Denied}
                gateway.collectionContinuation(kind,route.nativeId,cursor.token,market(route),cursor.page)
            }
            "albums","singles"->{
                if(route.kind!=BrowseType.ARTIST)return ProviderCallResult.Denied
                val target=cursor.target?.takeIf(YouTubeMusicOperationRegistry::isSafePublicBrowseId)?:return ProviderCallResult.Denied
                gateway.artistDiscography(YouTubeMusicBrowseLink(target,cursor.params),market(route),cursor.token.takeUnless{it=="initial"})
            }
            else->return ProviderCallResult.Denied
        }
        return when(val result=response(route,read)){
            is ProviderCallResult.Success->{
                val r=result.value
                if(cursor.slot=="tracks"&&r.page!=cursor.page)return invalidDetail("Wrong collection page")
                val raw=if(cursor.slot=="tracks")cursor.offset+r.rawPositionCount else 0
                val next=r.nextCursor?.let{cursor.copy(page=cursor.page+1,token=it,offset=raw)}
                if(r.hasMore!=(next!=null)||(next!=null&&cursor.slot=="tracks"&&raw<=cursor.offset))
                    return invalidDetail("No collection progress")
                val shelves=if(cursor.slot=="tracks")emptyList() else sections(
                    (if(cursor.slot=="albums")"Álbuns" else "Singles e EPs") to cards(route,r.items,YouTubeMusicKind.ALBUM))
                ProviderCallResult.Success(AriaNativeDetailChunk(route,
                    if(cursor.slot=="tracks")tracks(route,r.items,cursor.offset)else emptyList(),shelves,next,raw))
            }
            is ProviderCallResult.Failed->result
            ProviderCallResult.Denied->ProviderCallResult.Denied
            ProviderCallResult.Stale->ProviderCallResult.Stale
        }
    }
}

/** Spotify metadata-only adapter. Retain exact source occurrence positions,
 * including repeated playlist members, and never attach a playable asset. */
internal class SpotifyAriaDetailSource(private val load:suspend(Query)->Outcome):AriaNativeDetailSource {
    override val provider=BuiltInProviderKeys.SPOTIFY
    private fun key(route:AriaNativeDetailRoute)=Key.parse(route.key)
    private fun cards(values:List<Entry>,kind:Kind)=values.filter{it.key.kind==kind&&it.title.isNotBlank()}.map{
        ShelfItem(it.title,it.credit.orEmpty(),it.image,null,it.key.uri)
    }
    private fun tracks(values:List<Entry>)=values.filter{it.key.kind==Kind.TRACK&&it.title.isNotBlank()}.map{
        NativeMetadataTrack(it.key.uri,it.title,it.credit,it.number,it.disc,
            sourcePosition=it.position?.toString(),durationMs=it.durationMs,artworkUri=it.image)
    }
    private fun releases(values:List<Entry>):List<HomeShelf>{
        val by=values.groupBy{it.albumType?.lowercase()}
        return sections("Álbuns" to cards(by["album"].orEmpty(),Kind.ALBUM),
            "Singles e EPs" to cards(by["single"].orEmpty()+by["ep"].orEmpty(),Kind.ALBUM),
            "Coletâneas" to cards(by["compilation"].orEmpty(),Kind.ALBUM),
            "Discografia" to cards(values.filter{it.albumType?.lowercase() !in setOf("album","single","ep","compilation")},Kind.ALBUM))
    }
    private fun slotPage(route:AriaNativeDetailRoute,slot:String,query:Query,page:Page,number:Int):AriaNativeDetailCursor? =
        page.next?.takeIf{it.op==query.op&&it.value==query.value&&it.offset>query.offset}
            ?.let{AriaNativeDetailCursor(route,slot,number,it.offset.toString(),it.offset)}
    override suspend fun first(route:AriaNativeDetailRoute):ProviderCallResult<AriaNativeDetailSnapshot>{
        if(route.provider!=provider)return ProviderCallResult.Denied
        val k=key(route)?:return ProviderCallResult.Denied
        val q=Query.forKey(k)
        val p=when(val result=load(q)){is Outcome.Ready->result.page;is Outcome.Failed->return ProviderCallResult.Failed(Failure(result.problem,result.waitSeconds))}
        val subject=p.subject?.takeIf{it.key==k&&it.title.isNotBlank()}?:return invalidDetail("Missing source detail")
        if(p.request!=q)return invalidDetail("Wrong source request")
        val artist=route.kind==BrowseType.ARTIST
        val shelves=if(artist)sections("Álbuns" to cards(p.groups[Section.ALBUMS].orEmpty(),Kind.ALBUM),
            "Singles e EPs" to cards(p.groups[Section.SINGLES].orEmpty(),Kind.ALBUM),
            "Coletâneas" to cards(p.groups[Section.COMPILATIONS].orEmpty(),Kind.ALBUM),
            "Artistas semelhantes" to cards(p.groups[Section.RELATED].orEmpty(),Kind.ARTIST))
        else sections("Outras edições" to cards(p.groups[Section.EDITIONS].orEmpty(),Kind.ALBUM),
            "Mais álbuns" to cards(p.groups[Section.MORE_ALBUMS].orEmpty(),Kind.ALBUM))
        val cursor=if(artist)AriaNativeDetailCursor(route,"discography",2,"0")else slotPage(route,"tracks",q,p,2)
        if(!artist&&p.next!=null&&cursor==null)return invalidDetail("Wrong source cursor")
        return ProviderCallResult.Success(AriaNativeDetailSnapshot(route,
            detailHeader(route,subject.title,if(artist)"Artista"else subject.credit,subject.image,shelves,subject.description),
            tracks(p.groups[if(artist)Section.TOP else Section.MEMBERS].orEmpty()),
            cursor?.let{mapOf(it.slot to it)}?:emptyMap(),if(artist)0 else p.raw))
    }
    override suspend fun next(cursor:AriaNativeDetailCursor):ProviderCallResult<AriaNativeDetailChunk>{
        val route=cursor.route
        if(route.provider!=provider)return ProviderCallResult.Denied
        val k=key(route)?:return ProviderCallResult.Denied
        val offset=cursor.token.toIntOrNull()?.takeIf{it==cursor.offset&&it in 0..1_000_000}?:return ProviderCallResult.Denied
        val op=when(cursor.slot){
            "tracks"->when(route.kind){BrowseType.ALBUM->Operation.ALBUM;BrowseType.PLAYLIST->Operation.PLAYLIST;else->return ProviderCallResult.Denied}
            "discography"->if(route.kind==BrowseType.ARTIST)Operation.ARTIST_DISCOGRAPHY else return ProviderCallResult.Denied
            else->return ProviderCallResult.Denied
        }
        val q=Query(op,k.id,offset)
        val p=when(val result=load(q)){is Outcome.Ready->result.page;is Outcome.Failed->return ProviderCallResult.Failed(Failure(result.problem,result.waitSeconds))}
        if(p.request!=q||p.subject?.key?.let{it!=k}==true)return invalidDetail("Wrong source request")
        val next=slotPage(route,cursor.slot,q,p,cursor.page+1)
        if(p.next!=null&&next==null)return invalidDetail("Wrong source cursor")
        return ProviderCallResult.Success(AriaNativeDetailChunk(route,
            tracks=if(cursor.slot=="tracks")tracks(p.groups[Section.MEMBERS].orEmpty())else emptyList(),
            sections=if(cursor.slot=="discography")releases(p.groups[Section.DISCOGRAPHY].orEmpty())else emptyList(),
            next=next,rawPositions=if(cursor.slot=="tracks")offset+p.raw else 0))
    }
}
