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

    private fun exactYtDuration(seed:YouTubeMusicItem,detail:YouTubeMusicItem,artist:String):Boolean =
        seed.kind==YouTubeMusicKind.SONG && detail.kind==YouTubeMusicKind.SONG &&
        seed.musicVideoType=="MUSIC_VIDEO_TYPE_ATV" && detail.musicVideoType=="MUSIC_VIDEO_TYPE_ATV" &&
        seed.id==detail.id && seed.market==detail.market &&
        seed.title.trim().equals(detail.title.trim(),true) &&
        detail.artists.size==1 && detail.artists.single().browseId==artist &&
        (seed.artists.isEmpty() || (seed.artists.size==1 && seed.artists.single().browseId==artist)) &&
        (detail.durationMs?:0L)>0L

    @Test fun recoveredDurationRejectsVideoWrongCreditAndVersion(){
        val seed=YouTubeMusicItem(YouTubeMusicKind.SONG,"exact","BR","Example",
            musicVideoType="MUSIC_VIDEO_TYPE_ATV")
        val good=seed.copy(durationMs=180000,artists=listOf(YouTubeMusicArtistRef("Artist","A")))
        assertTrue(exactYtDuration(seed,good,"A"))
        for(bad in listOf(good.copy(id="other"),good.copy(market="US"),
            good.copy(musicVideoType="MUSIC_VIDEO_TYPE_OMV"),good.copy(title="Example (Live)"),
            good.copy(artists=listOf(YouTubeMusicArtistRef("Artist","B"))),good.copy(durationMs=null)))
            assertFalse(exactYtDuration(seed,bad,"A"))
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
        val recovered=mutableListOf<JsonObject>()
        val amsMissing=mutableListOf<Triple<String,AppleMusicWebItem,Pair<Int,Int>>>()
        val alreadyLinked=input["ams_linked"]?.jsonArray?.map{it.jsonPrimitive.content}?.toSet().orEmpty()
        fun observeArtist(src:String,artist:String,id:String,title:String,duration:Long?,pos:Int,size:Int,
                          extra:MutableList<JsonObject> = relative, isrc:String?=null, credit:String?=null){
            if(duration==null || duration<=0 || size<2)return
            extra+=buildJsonObject{
                isrc?.let{put("isrc",it)}
                credit?.let{put("credit",it)}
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
            top.forEachIndexed{i,r->
                observeArtist("ams",id,r.id,r.title,r.durationMillis,i+1,top.size)
                if(r.id !in alreadyLinked && r.kind==AppleMusicWebKind.SONG && top.size>=2)
                    amsMissing+=Triple(id,r,(i+1) to top.size)
            }
        }
        val diagnostics=mutableMapOf<String,Int>()
        fun count(reason:String){diagnostics[reason]=(diagnostics[reason]?:0)+1}
        val market=YouTubeMusicMarket("BR","en-US")
        val pendingYt=mutableListOf<Triple<String,YouTubeMusicItem,Pair<Int,Int>>>()
        val ytNames=mutableMapOf<String,String>()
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
            ytNames[id]=artist.name
            val top=artist.topSongs
            count(if(top.isEmpty()) "empty" else "has_songs")
            top.forEachIndexed{i,r->
                when {
                    r.kind!=YouTubeMusicKind.SONG -> count("not_song")
                    r.musicVideoType!="MUSIC_VIDEO_TYPE_ATV" -> count("not_atv")
                    (r.durationMs?:0L)<=0L -> {
                        count("no_duration")
                        if(top.size>=2)pendingYt+=Triple(id,r,(i+1) to top.size)
                    }
                    top.size<2 -> count("singleton")
                    else -> observeArtist("youtube_music",id,r.id,r.title,r.durationMs,i+1,top.size)
                }
            }
        }
        val amsById=mutableMapOf<String,AppleMusicWebItem>()
        for(batch in amsMissing.map{it.second.id}.distinct().take(200).chunked(25)){
            val page=withTimeoutOrNull(20000){
                (ams.linkedSongMetadata(batch,emptyList(),"br") as? ProviderCallResult.Success)?.value?.outcome
            }
            if(page is AppleMusicWebOutcome.Complete)
                page.value.rows.forEach{amsById[it.id]=it}
        }
        for((artist,original,rank) in amsMissing){
            val detail=amsById[original.id]?:continue
            if(detail.artistId!=artist || !detail.title.trim().equals(original.title.trim(),true) ||
                detail.isrc.isNullOrBlank() || detail.artistName.isNullOrBlank())continue
            val oldDuration=original.durationMillis
            val duration=detail.durationMillis
            if(oldDuration!=null && duration!=null && kotlin.math.abs(oldDuration-duration)>2000)continue
            observeArtist("ams",artist,detail.id,detail.title,duration,rank.first,rank.second,
                recovered,detail.isrc,detail.artistName)
        }
        // Catalog metadata only; retain the original ranked position, not the search order.
        for((artist,original,rank) in pendingYt.take(100)){
            fun confirmed(rows:List<YouTubeMusicItem>)=rows.filter{it.id==original.id}.singleOrNull()?.takeIf{
                exactYtDuration(original,it,artist)
            }
            val albumId=original.album?.browseId
            var detail:YouTubeMusicItem?=null
            if(!albumId.isNullOrBlank()){
                val album=withTimeoutOrNull(12000){
                    (yt.album(albumId,market) as? ProviderCallResult.Success)?.value?.outcome
                }
                if(album is YouTubeMusicOutcome.Complete && album.value.id==albumId)
                    detail=confirmed(album.value.tracks)
                if(detail!=null)count("recovered_album")
            }
            if(detail==null){
                val query=original.title+" "+ytNames[artist].orEmpty()
                val found=withTimeoutOrNull(12000){
                    (yt.search(YouTubeMusicSearchFilter.SONGS,query,market) as? ProviderCallResult.Success)?.value?.outcome
                }
                if(found is YouTubeMusicOutcome.Complete)detail=confirmed(found.value.items)
                if(detail!=null)count("recovered_search")
            }
            if(detail==null){count("duration_unresolved");continue}
            observeArtist("youtube_music",artist,detail.id,detail.title,detail.durationMs,
                rank.first,rank.second,recovered)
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
            put("recovered_rows",JsonArray(recovered));put("artist_rows",JsonArray(relative));put("rows",JsonArray(output));put("spotify_attempts",attempts)
            put("yt_inventory",JsonArray(shelves.map{JsonPrimitive(it.title.take(64)+" "+it.items.groupingBy{row->row.kind.name}.eachCount().toString())}));
            put("yt_shelves",shelves.size);put("yt_song_rows",songs?.items?.size?:0)
        }.toString())
    }
}
