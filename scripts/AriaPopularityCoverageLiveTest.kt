package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.youtubemusic.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.File
import java.security.MessageDigest

class AriaPopularityCoverageLiveTest {
    private fun gate(key:ProviderKey):ProviderPolicyGate {
        val caps=setOf(ProviderCapability.CHART_MOST_PLAYED,ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        return ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(key,true,0))}))
    }

    @Test fun observe():Unit=runBlocking {
        val dir=File(checkNotNull(System.getenv("RUNNER_TEMP")))
        val input=Json.parseToJsonElement(File(dir,"native-input.json").readText()).jsonObject
        val output=mutableListOf<JsonObject>()
        fun add(source:String,id:String,title:String,duration:Long?,rank:Int?,size:Int?,plays:Long?=null){
            output+=buildJsonObject{
                put("provider",source);put("id",id);put("title",title)
                duration?.let{put("duration",it)}
                rank?.let{put("position",it)};size?.let{put("size",it)}
                plays?.let{put("plays",it)}
            }
        }
        val amsGate=gate(BuiltInProviderKeys.APPLE_MUSIC_WEB)
        val ams=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport{amsGate})),amsGate)
        val apple=withTimeoutOrNull(60000){
            (ams.mostPlayedChart(AppleMusicWebKind.SONG,"br",limit=100) as? ProviderCallResult.Success)?.value?.outcome
        }
        if(apple is AppleMusicWebOutcome.Complete){
            val rows=apple.value.items
            rows.forEachIndexed{i,r->add("ams",r.id,r.title,r.durationMillis,i+1,rows.size)}
        }
        val ytGate=gate(BuiltInProviderKeys.YOUTUBE_MUSIC)
        val yt=YouTubeMusicCatalogGateway(YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{ytGate}),ytGate)
        val y=withTimeoutOrNull(60000){
            (yt.charts(YouTubeMusicMarket("BR","en-US")) as? ProviderCallResult.Success)?.value?.outcome
        }
        val shelves=when(y){
            is YouTubeMusicOutcome.Complete->y.value
            is YouTubeMusicOutcome.Partial->y.value
            else->emptyList()
        }
        val songs=shelves.singleOrNull{it.title.trim().equals("Top songs",true)}
        if(songs!=null && songs.filteredVideoCount==0)songs.items.forEachIndexed{i,r->
            if(r.kind==YouTubeMusicKind.SONG && r.musicVideoType=="MUSIC_VIDEO_TYPE_ATV")
                add("youtube_music",r.id,r.title,r.durationMs,i+1,songs.items.size)
        }
        val spGate=gate(BuiltInProviderKeys.SPOTIFY)
        val active={spGate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.SPOTIFY)!=null}
        val sp=Discovery(SpotifyAnonymousCatalogHttp({active()}),active)
        var attempts=0
        var failures=0
        for(id in input.getValue("spotify").jsonArray.map{it.jsonPrimitive.content}.take(60)){
            if(failures>=3)break
            attempts++
            val outcome=withTimeoutOrNull(15000){sp.load(Query(Operation.TRACK,id))}
            val track=(outcome as? Outcome.Ready)?.page?.subject
            if(track==null || track.key.id!=id || track.key.kind!=Kind.TRACK){failures++;continue}
            failures=0
            add("spotify",id,track.title,track.durationMs,null,null,track.plays)
        }
        File(dir,"native-output.json").writeText(buildJsonObject{
            put("rows",JsonArray(output));put("spotify_attempts",attempts)
            put("yt_shelves",shelves.size);put("yt_song_rows",songs?.items?.size?:0)
        }.toString())
    }
}
