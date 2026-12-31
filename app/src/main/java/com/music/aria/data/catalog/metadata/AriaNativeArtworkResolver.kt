package com.music.aria.data.catalog.metadata

import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.providers.*
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*

internal enum class NativeArtEntity(val path:String){ARTIST("artist"),RELEASE("release"),RECORDING("recording"),GROUP("release-group")}
internal data class NativeArtTarget(val kind:NativeArtEntity,val mbid:String,val inheritedRelease:String?=null)
internal data class NativeArtLink(val provider:ProviderKey,val kind:NativeArtEntity,val nativeId:String,val ytPlaylist:Boolean=false)
private fun exactUuid(v:String?)=v?.takeIf{runCatching{UUID.fromString(it).toString()==it}.getOrDefault(false)}
private fun JsonObject.str(k:String)=(get(k) as? JsonPrimitive)?.takeIf{it.isString}?.content

internal fun nativeArtTarget(browseId:String?):NativeArtTarget?{
    val p=browseId.orEmpty().split(':');if(p.firstOrNull()!="catalog")return null
    val id=exactUuid(p.getOrNull(2))?:return null
    if(p.getOrNull(1)=="RECORDING_ARTWORK"&&p.size==4)return exactUuid(p[3])?.let{NativeArtTarget(NativeArtEntity.RECORDING,id,it)}
    if(p.size!=3)return null
    val kind=when(p[1]){
        "ARTIST"->NativeArtEntity.ARTIST;"RELEASE"->NativeArtEntity.RELEASE
        "RELEASE_GROUP"->NativeArtEntity.GROUP;"RECORDING"->NativeArtEntity.RECORDING;else->return null
    }
    return NativeArtTarget(kind,id)
}
/** Official MB relationship type UUIDs, not text-search guesses. No
 * video attribute, ended link, unrelated URL, ambiguous source ID, or
 * edition-to-sibling promotion. */
private val artistSpotify=setOf("769085a1-c2f7-4c24-a532-2375a77693bd","63cc5d1f-f096-4c94-a43f-ecb32ea94161")
private const val artistYtm="631712a0-7525-42ba-b7a3-605aa7a238c4"
private val releaseStreaming=setOf("08445ccf-7b99-4438-9f9a-fb9ac18099ee","320adf26-96fa-4183-9045-1f5f32f833cb")
private val recordingStreaming=setOf("7e41ef12-a124-4324-afdb-fdbae687a89c","b5f3058a-666c-406f-aafb-f9249fc7b122")
private const val videoAttr="112054d5-e706-4dd8-99ea-09aabee36cd6"
private fun link(kind:NativeArtEntity,type:String,url:String):NativeArtLink?{
    val u=runCatching{URI(url)}.getOrNull()?:return null
    if(u.scheme!="https"||u.port!=-1||u.rawUserInfo!=null||u.rawFragment!=null||u.rawPath?.contains('%')!=false)return null
    val path=u.rawPath.trim('/').split('/')
    val allowed=when(kind){NativeArtEntity.ARTIST->artistSpotify;NativeArtEntity.RELEASE->releaseStreaming;NativeArtEntity.RECORDING->recordingStreaming;else->return null}
    if(u.host=="music.apple.com" && u.rawQuery==null && path.size in 3..4 &&
        path[0]=="br" && path.last().matches(Regex("[1-9][0-9]{0,17}")) &&
        ((kind==NativeArtEntity.RELEASE && type in releaseStreaming && path[1]=="album") ||
         (kind==NativeArtEntity.ARTIST && type in artistSpotify && path[1]=="artist"))){
        return NativeArtLink(BuiltInProviderKeys.APPLE_MUSIC_WEB,kind,path.last())
    }
    if(u.host=="open.spotify.com"&&type in allowed&&u.rawQuery==null){
        val k=when(kind){NativeArtEntity.ARTIST->Kind.ARTIST;NativeArtEntity.RELEASE->Kind.ALBUM;else->Kind.TRACK}
        if(path.size!=2||path[0]!=k.wire||!path[1].matches(Regex("[A-Za-z0-9]{22}")))return null
        return NativeArtLink(BuiltInProviderKeys.SPOTIFY,kind,path[1])
    }
    if(u.host!="music.youtube.com")return null
    if(kind==NativeArtEntity.ARTIST){
        if(type!=artistYtm||u.rawQuery!=null||path.size!=2||path[0]!="channel"||!path[1].matches(Regex("UC[A-Za-z0-9_-]{22}")))return null
        return NativeArtLink(BuiltInProviderKeys.YOUTUBE_MUSIC,kind,path[1])
    }
    if(type !in allowed)return null
    if(kind==NativeArtEntity.RELEASE){
        if(u.rawQuery==null&&path.size==2&&path[0]=="browse"&&path[1].matches(Regex("MPREb_[A-Za-z0-9_-]{2,100}")))
            return NativeArtLink(BuiltInProviderKeys.YOUTUBE_MUSIC,kind,path[1])
        val id=u.rawQuery?.takeIf{it.matches(Regex("list=OLAK5uy_[A-Za-z0-9_-]{10,100}"))}?.removePrefix("list=")
        if(path==listOf("playlist")&&id!=null)return NativeArtLink(BuiltInProviderKeys.YOUTUBE_MUSIC,kind,"VL$id",true)
    }
    if(kind==NativeArtEntity.RECORDING&&path==listOf("watch")){
        val id=u.rawQuery?.takeIf{it.matches(Regex("v=[A-Za-z0-9_-]{11}"))}?.removePrefix("v=")?:return null
        return NativeArtLink(BuiltInProviderKeys.YOUTUBE_MUSIC,kind,id)
    }
    return null
}
internal fun parseNativeArtLinks(kind:NativeArtEntity,mbid:String,raw:String,group:String?=null):List<NativeArtLink>?{
    if(exactUuid(mbid)==null||raw.length>2_000_000)return null
    val root=runCatching{Json.parseToJsonElement(raw) as? JsonObject}.getOrNull()?:return null
    if(root.str("id")!=mbid)return null
    if(group!=null&&(root["release-group"] as? JsonObject)?.str("id")!=group)return null
    val rows=root["relations"] as? JsonArray?:return null
    if(rows.size>250)return null
    val refs=rows.mapNotNull{element->
        val r=element as? JsonObject?:return@mapNotNull null
        if(r.str("target-type")!="url"||r.str("direction")!="forward"||(r["ended"] as? JsonPrimitive)?.booleanOrNull==true)return@mapNotNull null
        val attrs=(r["attributes"] as? JsonArray).orEmpty()
        val ids=(r["attribute-ids"] as? JsonObject)
        if(attrs.any{(it as? JsonPrimitive)?.contentOrNull?.equals("video",true)==true}||
            ids?.values?.any{(it as? JsonPrimitive)?.contentOrNull==videoAttr}==true)return@mapNotNull null
        val type=r.str("type-id")?:return@mapNotNull null;val url=(r["url"] as? JsonObject)?.str("resource")?:return@mapNotNull null
        if(url.length>2048||url.any(Char::isISOControl))return@mapNotNull null
        link(kind,type,url)
    }.distinct()
    // Multiple different IDs for one provider are unresolved, not a choice.
    val spotifyKind=when(kind){NativeArtEntity.ARTIST->Kind.ARTIST;NativeArtEntity.RELEASE->Kind.ALBUM;NativeArtEntity.RECORDING->Kind.TRACK;else->null}
    val spotifyProof=spotifyKind?.let{parseSpotifyMbLink(SpotifyMbSubject(kind.path,mbid,it),raw)?.key}
    return refs.groupBy{it.provider}.values.mapNotNull{it.singleOrNull()}
        .filter{it.provider!=BuiltInProviderKeys.SPOTIFY||spotifyProof?.id==it.nativeId}
}

internal data class ResolvedNativeArtwork(val link:NativeArtLink,val url:String)
private val nativeArtworkWorkers=Semaphore(2)
internal class AriaNativeArtworkResolver(
    private val gate:ProviderPolicyGate,
    private val clock:()->Long={System.currentTimeMillis()},
){
    private data class Memo(val value:ResolvedNativeArtwork,val at:Long)
    private val cache=LinkedHashMap<String,Memo>(128,.75f,true)
    private val mb=MusicBrainzClient()
    private val graph=MusicBrainzCatalogGraph(mb)
    private val apple by lazy { AppleMusicWebEditorialGateway(
        AppleMusicWebCatalog(AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{gate})),gate) }
    private fun <T> appleValue(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T? =
        when(val outcome=(result as? ProviderCallResult.Success)?.value?.outcome){
            is AppleMusicWebOutcome.Complete->outcome.value
            is AppleMusicWebOutcome.Partial->outcome.value
            else->null
        }
    private suspend fun appleImage(ref:NativeArtLink):String? {
        val row=when(ref.kind){
            NativeArtEntity.RELEASE->appleValue(apple.album(ref.nativeId,"br"))?.identity
            NativeArtEntity.ARTIST->appleValue(apple.artist(ref.nativeId,"br"))?.identity
            else->null
        }
        return appleMusicWebArtworkUrl(row?.takeIf{it.id==ref.nativeId&&it.storefront=="br"}?.artworkUrl)
    }
    private val ytm by lazy{YouTubeMusicCatalogGateway(YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{gate}),gate)}
    private fun spotifyArtworkAllowed(capability:ProviderCapability)=
        ProviderRuntime.gateOrNull()===gate&&gate.open(capability,BuiltInProviderKeys.SPOTIFY)!=null&&
            gate.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,BuiltInProviderKeys.SPOTIFY)!=null&&
            gate.open(ProviderCapability.IDENTITY,BuiltInProviderKeys.MUSICBRAINZ)!=null&&
            gate.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,BuiltInProviderKeys.MUSICBRAINZ)!=null
    private val spotifyArtist by lazy {
        val active={spotifyArtworkAllowed(ProviderCapability.ARTIST_ARTWORK)}
        Discovery(SpotifyAnonymousCatalogHttp({op->op==Operation.ARTIST&&active()}),active)
    }
    private val spotifyRelease by lazy {
        val active={spotifyArtworkAllowed(ProviderCapability.RELEASE_ARTWORK)}
        Discovery(SpotifyAnonymousCatalogHttp({op->op in setOf(Operation.ALBUM,Operation.TRACK)&&active()}),active)
    }
    private fun capability(target:NativeArtTarget)=if(target.kind==NativeArtEntity.ARTIST)ProviderCapability.ARTIST_ARTWORK else ProviderCapability.RELEASE_ARTWORK
    private fun lease(target:NativeArtTarget,provider:ProviderKey)=ProviderReadLease.acquire(gate,listOf(
        ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
        ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
        capability(target) to provider,ProviderCapability.EDITORIAL_DISCOGRAPHY to provider))
    fun eligible(target:NativeArtTarget)=gate.ordered(capability(target)).map{it.key}
        .filter{it in setOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC)&&lease(target,it)!=null}
    suspend fun resolve(target:NativeArtTarget,providers:List<ProviderKey> = eligible(target),accept:suspend(String)->Boolean={true}):String?=nativeArtworkWorkers.withPermit {
        var identityLinks:List<NativeArtLink>?=null
        for(provider in providers.filter{it in eligible(target)}){
            val proof=lease(target,provider)?:continue
            fun allowed()=ProviderRuntime.gateOrNull()===gate&&proof.isCurrent()
            if(!allowed())continue
            val key=target.toString()+"|"+provider.providerId
            val memo=synchronized(cache){cache[key]}?.takeIf{clock()-it.at in 0L until 900_000L}
            if(memo!=null&&allowed()){
                if(accept(memo.value.url)&&allowed())return@withPermit memo.value.url
                continue
            }
            try{
                val links=identityLinks?:links(target,::allowed).also{if(allowed())identityLinks=it}
                for(ref in links.filter{it.provider==provider}){
                    if(!allowed())break
                    val image=if(provider==BuiltInProviderKeys.APPLE_MUSIC_WEB)appleImage(ref) else if(provider==BuiltInProviderKeys.SPOTIFY){
                        spotify(ref,if(target.kind==NativeArtEntity.ARTIST)spotifyArtist else spotifyRelease)
                    }else youtube(ref)
                    if(image!=null&&allowed()&&accept(image)&&allowed()){
                        synchronized(cache){cache[key]=Memo(ResolvedNativeArtwork(ref,image),clock());while(cache.size>128)cache.remove(cache.keys.first())}
                        return@withPermit image
                    }
                }
            }catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){}
        }
        null
    }
    private suspend fun links(target:NativeArtTarget,allowed:()->Boolean):List<NativeArtLink>{
        suspend fun exact(kind:NativeArtEntity,id:String,group:String?=null):List<NativeArtLink>{
            if(!allowed())return emptyList()
            val raw=mb.get("${kind.path}/$id",mapOf("fmt" to "json","inc" to if(group==null)"url-rels" else "url-rels+release-groups"),capability=ProviderCapability.IDENTITY)
            return if(allowed())parseNativeArtLinks(kind,id,raw,group).orEmpty()else emptyList()
        }
        if(target.kind==NativeArtEntity.GROUP){
            if(!allowed())return emptyList()
            val result=graph.browseGroupReleases(target.mbid,limit=8)
            val page=(result as? MusicBrainzCatalogGraphResult.Success)?.value?:return emptyList()
            // The representative is an actual official member of this exact
            // group, never the cover of a merely similar album.
            val ids=page.items.filter{it.status.equals("Official",true)&&it.isVideoOnlyMedia!=true&&it.releaseGroupMbid==target.mbid}
                .sortedWith(compareBy({it.releaseDate.orEmpty().ifBlank{"9999"}},{it.musicBrainzId})).take(3)
            return ids.flatMap{exact(NativeArtEntity.RELEASE,it.musicBrainzId,target.mbid)}.distinct()
        }
        val direct=exact(target.kind,target.mbid)
        if(target.kind==NativeArtEntity.RECORDING&&target.inheritedRelease!=null&&allowed()){
            // The signed hint alone cannot turn another edition's cover into
            // this recording. Verify exact occurrence before inheriting it.
            val release=graph.lookupRelease(target.inheritedRelease,identityOnly=true)
            val detail=(release as? MusicBrainzCatalogGraphResult.Success)?.value
            if(detail?.musicBrainzId==target.inheritedRelease&&detail.tracks.any{it.recordingMbid==target.mbid})
                return direct+exact(NativeArtEntity.RELEASE,target.inheritedRelease)
        }
        return direct
    }
    private fun safeSpotify(raw:String?):String?{
        val u=runCatching{URI(raw?:return null)}.getOrNull()?:return null
        return raw.takeIf{u.scheme=="https"&&u.rawUserInfo==null&&u.port==-1&&
            (u.host?.endsWith(".scdn.co")==true||u.host?.endsWith(".spotifycdn.com")==true)}
    }
    private suspend fun spotify(ref:NativeArtLink,source:Discovery):String?{
        val kind=when(ref.kind){NativeArtEntity.ARTIST->Kind.ARTIST;NativeArtEntity.RELEASE->Kind.ALBUM;NativeArtEntity.RECORDING->Kind.TRACK;else->return null}
        val key=Key(kind,ref.nativeId)
        val page=(source.load(Query.forKey(key)) as? Outcome.Ready)?.page?:return null
        val subject=page.subject?.takeIf{it.key==key}?:return null
        return safeSpotify(subject.image)?:if(kind==Kind.TRACK)safeSpotify(page.groups[Section.ALBUMS]?.singleOrNull()?.image)else null
    }
    private fun <T> response(r:ProviderCallResult<YouTubeMusicCatalogResponse<T>>):T?{
        val v=(r as? ProviderCallResult.Success)?.value?:return null
        if(v.provider!=BuiltInProviderKeys.YOUTUBE_MUSIC||v.capability!=ProviderCapability.EDITORIAL_DISCOGRAPHY||v.storefront!="br")return null
        return when(val o=v.outcome){is YouTubeMusicOutcome.Complete->o.value;is YouTubeMusicOutcome.Partial->o.value;is YouTubeMusicOutcome.Unavailable->null}
    }
    private suspend fun youtube(ref:NativeArtLink):String?{
        val market=YouTubeMusicMarket("BR","pt-BR")
        val image=when(ref.kind){
            NativeArtEntity.ARTIST->response(ytm.artist(ref.nativeId,market))?.takeIf{it.id==ref.nativeId&&it.market=="br"}?.artworkUrl
            NativeArtEntity.RELEASE->{
                val result=if(ref.ytPlaylist)response(ytm.playlist(ref.nativeId,market))else response(ytm.album(ref.nativeId,market))
                result?.takeIf{it.id==ref.nativeId&&it.market=="br"&&it.kind==(if(ref.ytPlaylist)YouTubeMusicKind.PLAYLIST else YouTubeMusicKind.ALBUM)}?.artworkUrl
            }
            NativeArtEntity.RECORDING->response(ytm.watchPlaylist(seedVideoId=ref.nativeId,market=market))?.tracks
                ?.singleOrNull{it.id==ref.nativeId&&it.market=="br"&&it.kind==YouTubeMusicKind.SONG&&YouTubeMusicVideoFilter.isAllowedAudioTrack(it.musicVideoType)}?.artworkUrl
            else->null
        }
        return YouTubeMusicArtwork.sanitizeAndResize(image,if(ref.kind==NativeArtEntity.ARTIST)1200 else 600)
    }
}
