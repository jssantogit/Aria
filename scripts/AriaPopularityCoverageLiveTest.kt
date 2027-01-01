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
        val titles=setOf("top songs","top songs - brazil","top songs brazil","top 100 songs brazil",
            "top 100 songs - brazil","top songs: brazil","top songs – brazil","top 100 songs – brazil")
        val songs=shelves.singleOrNull{it.title.trim().lowercase(java.util.Locale.ROOT) in titles &&
            it.items.any{item->item.kind==YouTubeMusicKind.SONG}}
        val chart=shelves.flatMap{it.items}.singleOrNull{it.kind==YouTubeMusicKind.PLAYLIST &&
            it.title.trim().lowercase(java.util.Locale.ROOT) in titles.minus("top songs")}
        if(songs==null && chart!=null){
            val result=withTimeoutOrNull(60000){
                (yt.playlist(chart.id,YouTubeMusicMarket("BR","en-US")) as? ProviderCallResult.Success)?.value?.outcome
            }
            if(result is YouTubeMusicOutcome.Complete){
                val page=result.value
                if(page.continuation==null && page.rawPositionCount in 2..200 &&
                    page.title.trim().equals(chart.title.trim(),true)){
                    for(r in page.tracks){
                        val pos=r.sourcePosition?:continue
                        if(r.musicVideoType=="MUSIC_VIDEO_TYPE_ATV" && r.kind==YouTubeMusicKind.SONG)
                            add("youtube_music",r.id,r.title,r.durationMs,pos,page.rawPositionCount)
                    }
                }
            }
        }
        if(songs!=null && songs.filteredVideoCount==0)songs.items.forEachIndexed{i,r->
            if(r.kind==YouTubeMusicKind.SONG && r.musicVideoType=="MUSIC_VIDEO_TYPE_ATV")
                add("youtube_music",r.id,r.title,r.durationMs,i+1,songs.items.size)
        }
        val relative=mutableListOf<JsonObject>()
        fun observeArtist(src:String,artist:String,id:String,title:String,duration:Long?,pos:Int,size:Int){
            if(duration==null || duration<=0 || size<2)return
            relative+=buildJsonObject{
                put("provider",src);put("artist",artist);put("id",id);put("title",title)
                put("duration",duration);put("position",pos);put("size",size)
            }
        }
        for(key in input.getValue("ams").jsonArray){
            val id=key.jsonPrimitive.content
            val page=withTimeoutOrNull(15000){(ams.artist(id,"br") as? ProviderCallResult.Success)?.value?.outcome}
            val top=when(page){
                is AppleMusicWebOutcome.Complete->page.value.topSongs
                is AppleMusicWebOutcome.Partial->page.value.topSongs
                else->emptyList()
            }
            top.forEachIndexed{i,r->observeArtist("ams",id,r.id,r.title,r.durationMillis,i+1,top.size)}
        }
        val diagnostics=mutableMapOf<String,Int>()
        fun count(reason:String){diagnostics[reason]=(diagnostics[reason]?:0)+1}
        for(key in input.getValue("youtube_music").jsonArray){
            val id=key.jsonPrimitive.content
            val response=withTimeoutOrNull(15000){yt.artist(id,YouTubeMusicMarket("BR","en-US"))}
            if(response==null){count("timeout");continue}
            val page=(response as? ProviderCallResult.Success)?.value?.outcome
            if(page==null){count("call_failed");continue}
            val artist=when(page){
                is YouTubeMusicOutcome.Complete->page.value
                is YouTubeMusicOutcome.Partial->page.value
                else->null
            }
            if(artist==null){count("no_page");continue}
            if(artist.id!=id){count("id_mismatch");continue}
            val top=artist.topSongs
            count(if(top.isEmpty()) "empty" else "has_songs")
            top.forEachIndexed{i,r->
                when {
                    r.kind!=YouTubeMusicKind.SONG -> count("not_song")
                    r.musicVideoType!="MUSIC_VIDEO_TYPE_ATV" -> count("not_atv")
                    (r.durationMs?:0L)<=0L -> count("no_duration")
                    top.size<2 -> count("singleton")
                    else -> observeArtist("youtube_music",id,r.id,r.title,r.durationMs,i+1,top.size)
                }
            }
        }
        val spGate=gate(BuiltInProviderKeys.SPOTIFY)
        val active={spGate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.SPOTIFY)!=null}
        val sp=Discovery(SpotifyAnonymousCatalogHttp({active()}),active)
        var attempts=0
        var failures=0
        for(id in input.getValue("spotify").jsonArray.map{it.jsonPrimitive.content}.take(1000)){
            if(failures>=3)break
            attempts++
            val outcome=withTimeoutOrNull(15000){sp.load(Query(Operation.TRACK,id))}
            val track=(outcome as? Outcome.Ready)?.page?.subject
            if(track==null || track.key.id!=id || track.key.kind!=Kind.TRACK){failures++;continue}
            failures=0
            add("spotify",id,track.title,track.durationMs,null,null,track.plays)
        }
        File(dir,"native-output.json").writeText(buildJsonObject{
            put("yt_diagnostics",buildJsonObject{diagnostics.forEach{(key,n)->put(key,n)}})
            put("artist_rows",JsonArray(relative));put("rows",JsonArray(output));put("spotify_attempts",attempts)
            put("yt_inventory",JsonArray(shelves.map{JsonPrimitive(it.title.take(64)+" "+it.items.groupingBy{row->row.kind.name}.eachCount().toString())}));
            put("yt_shelves",shelves.size);put("yt_song_rows",songs?.items?.size?:0)
        }.toString())
    }
}
