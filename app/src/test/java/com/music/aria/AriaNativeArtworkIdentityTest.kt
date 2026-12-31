package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AriaNativeArtworkIdentityTest {
    private val mbid="49204a7a-ed85-407a-828f-6fd46f1d8126"
    private val group="49204a7a-ed85-407a-828f-6fd46f1d8127"
    private val spotify="A".repeat(22)
    private val channel="UC"+"a".repeat(22)
    private val artist="769085a1-c2f7-4c24-a532-2375a77693bd"
    private val ytm="631712a0-7525-42ba-b7a3-605aa7a238c4"
    private val release="08445ccf-7b99-4438-9f9a-fb9ac18099ee"
    private val recording="7e41ef12-a124-4324-afdb-fdbae687a89c"
    private fun row(type:String,url:String,ended:Boolean=false,video:Boolean=false)=buildJsonObject{
        put("target-type","url");put("direction","forward");put("type-id",type);put("ended",ended)
        putJsonObject("url"){put("resource",url)}
        putJsonArray("attributes"){if(video)add("video")}
    }
    private fun raw(vararg rows:JsonObject,id:String=mbid,groupId:String?=null)=buildJsonObject{
        put("id",id);put("relations",JsonArray(rows.toList()))
        if(groupId!=null)putJsonObject("release-group"){put("id",groupId)}
    }.toString()
    @Test fun nativeCoverExpandsBeforeCoilAndRejectsUnknownTokens(){
        val prefix="https://is1-ssl.mzstatic.com/image/thumb/Music/sample/"
        fun expand(url:String)=com.music.aria.data.catalog.provider.applemusicweb.appleMusicWebArtworkUrl(url,160)
        assertEquals(prefix+"160x160bb.jpg",expand(prefix+"{w}x{h}{c}.{f}"))
        assertNull(expand(prefix+"{w}x{h}{missing}.jpg"))
    }
    @Test fun backoffExpiresAndDoesNotSuppressOtherRenditions(){
        var now=0L
        val cache=com.music.aria.ui.CoverBackoff{now}
        cache.failed("one")
        assertTrue(cache.skip("one"))
        assertFalse(cache.skip("two"))
        now=30000
        assertFalse(cache.skip("one"))
    }
    @Test fun automaticCoverOrderAndDecodeFallback()=kotlinx.coroutines.runBlocking{
        val expected=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.SPOTIFY,
            BuiltInProviderKeys.YOUTUBE_MUSIC,BuiltInProviderKeys.ITUNES,BuiltInProviderKeys.COVER_ART_ARCHIVE)
        val reverse=expected.reversed().mapIndexed{i,key->ProviderChoice(key,true,i)}
        val order=musicOrder(ProviderCapability.RELEASE_ARTWORK,reverse,emptySet()).map{it.key}
        assertEquals(expected,order)
        assertEquals(reverse,musicOrder(ProviderCapability.RELEASE_ARTWORK,reverse,setOf(MusicFeature.AUTO)))
        val sources=expected.mapIndexed{i,key->SearchArtworkSource(key,"https://example.org/$i")}
        for(winner in expected.indices){
            val seen=mutableListOf<Int>()
            val result=com.music.aria.ui.firstDecodedCover(sources.reversed(),order,{true},{null}){url->
                val i=url.last().digitToInt()
                seen+=i
                if(i<winner)error("decoder rejected asset")
                i
            }
            assertEquals(winner,result)
            assertEquals((0..winner).toList(),seen)
        }
        var revoked=false
        val before=com.music.aria.ui.firstDecodedCover(sources,order,
            {it.provider!=expected[1] && (!revoked || it.provider!=expected[0])},{null}){url->revoked=true;url}
        assertEquals(sources[2].url,before)
        try{
            com.music.aria.ui.firstDecodedCover<String>(sources,order,{true},{null}){throw kotlinx.coroutines.CancellationException()}
            fail("cancelled image advanced to fallback")
        }catch(_:kotlinx.coroutines.CancellationException){}
    }
    @Test fun exactAppleEditionLinksOnly(){
        val good=row(release,"https://music.apple.com/br/album/title/12345")
        val wrong=row(release,"https://music.apple.com/br/album/title/12345?i=67")
        val parsed=parseNativeArtLinks(NativeArtEntity.RELEASE,mbid,raw(good,wrong))
        assertEquals("12345",parsed?.single()?.nativeId)
        assertTrue(parseNativeArtLinks(NativeArtEntity.RELEASE,mbid,raw(good,
            row(release,"https://music.apple.com/br/album/title/99")))!!.isEmpty())
    }
    @Test fun publicSpotifyArtworkNeedsChoiceNotPersonalLogin(){
        val registry=ProviderCapabilityRegistry.inventory(spotifyConfigured=false)
        val entries=registry.filter{it.key==BuiltInProviderKeys.SPOTIFY&&
            it.capability in setOf(ProviderCapability.ARTIST_ARTWORK,ProviderCapability.RELEASE_ARTWORK)}
        assertEquals(2,entries.size)
        assertTrue(entries.all{it.readiness==ProviderReadiness.READY})
        val descriptor=ProviderDescriptor(BuiltInProviderKeys.SPOTIFY,
            setOf(ProviderCapability.ARTIST_ARTWORK,ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(descriptor),mapOf(
            ProviderCapability.ARTIST_ARTWORK to listOf(ProviderChoice(BuiltInProviderKeys.SPOTIFY,false,0)),
            ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(ProviderChoice(BuiltInProviderKeys.SPOTIFY,true,0)))))
        assertNull(gate.open(ProviderCapability.ARTIST_ARTWORK,BuiltInProviderKeys.SPOTIFY))
    }
    @Test fun directArtistLinksMustBeExactAndUnambiguous(){
        val sp=row(artist,"https://open.spotify.com/artist/$spotify")
        val y=row(ytm,"https://music.youtube.com/channel/$channel")
        val good=parseNativeArtLinks(NativeArtEntity.ARTIST,mbid,raw(sp,y))!!
        assertEquals(setOf(BuiltInProviderKeys.SPOTIFY,BuiltInProviderKeys.YOUTUBE_MUSIC),good.map{it.provider}.toSet())
        assertEquals(listOf(NativeArtLink(BuiltInProviderKeys.YOUTUBE_MUSIC,NativeArtEntity.ARTIST,channel)),
            parseNativeArtLinks(NativeArtEntity.ARTIST,mbid,raw(sp,row(artist,"https://open.spotify.com/artist/"+"B".repeat(22)),y)))
        assertTrue(parseNativeArtLinks(NativeArtEntity.ARTIST,mbid,raw(row(ytm,"https://www.youtube.com/channel/$channel"),row(artist,"https://open.spotify.com/album/$spotify")) )!!.isEmpty())
        assertNull(parseNativeArtLinks(NativeArtEntity.ARTIST,mbid,raw(sp,id=group)))
    }
    @Test fun exactEditionAndRecordingNeverUseVideoOrWrongGroup(){
        val sp=row(release,"https://open.spotify.com/album/$spotify")
        val yt=row(release,"https://music.youtube.com/playlist?list=OLAK5uy_"+"x".repeat(18))
        val ok=parseNativeArtLinks(NativeArtEntity.RELEASE,mbid,raw(sp,yt,groupId=group),group)!!
        assertEquals(2,ok.size);assertTrue(ok.single{it.provider==BuiltInProviderKeys.YOUTUBE_MUSIC}.ytPlaylist)
        assertNull(parseNativeArtLinks(NativeArtEntity.RELEASE,mbid,raw(sp,groupId=mbid),group))
        val yTrack=row(recording,"https://music.youtube.com/watch?v=abcdefghijk",video=true)
        val ended=row(recording,"https://open.spotify.com/track/$spotify",ended=true)
        assertTrue(parseNativeArtLinks(NativeArtEntity.RECORDING,mbid,raw(yTrack,ended))!!.isEmpty())
        val audio=row(recording,"https://music.youtube.com/watch?v=abcdefghijk")
        assertEquals("abcdefghijk",parseNativeArtLinks(NativeArtEntity.RECORDING,mbid,raw(audio))!!.single().nativeId)
        assertEquals(NativeArtTarget(NativeArtEntity.RECORDING,mbid,group),nativeArtTarget("catalog:RECORDING_ARTWORK:$mbid:$group"))
        assertNull(nativeArtTarget("spotify:artist:$spotify"))
    }
}
