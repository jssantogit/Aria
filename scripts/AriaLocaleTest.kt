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

class AriaLocaleTest {
    private fun gate(key:ProviderKey):ProviderPolicyGate {
        val caps=setOf(ProviderCapability.CHART_MOST_PLAYED,ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        return ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(key,true,0))}))
    }

    @Test fun observe():Unit=runBlocking {
        val dir=File(checkNotNull(System.getenv("RUNNER_TEMP")))

        fun read(name:String)=Json.parseToJsonElement(File(dir,name).readText())
        fun JsonObject.field(name:String)=getValue(name).jsonPrimitive.content
        val report=read("previous.json").jsonObject
        val pending=report.getValue("rows").jsonArray.map{it.jsonObject}
            .filter{it.field("status")=="unconfirmed"}
            .map{it.field("market") to it.getValue("providers").jsonObject.field("ams")}.toSet()
        val input=read("charts.json").jsonArray.map{it.jsonObject}
            .filter{it.field("market") to it.field("id") in pending}
        assertEquals(75,pending.size)
        assertEquals(pending.size,input.size)
        val ytGate=gate(BuiltInProviderKeys.YOUTUBE_MUSIC)
        val yt=YouTubeMusicCatalogGateway(YouTubeMusicTransport(guardedTransport=RateLimitedProviderTransport{ytGate}),ytGate)
        val spGate=gate(BuiltInProviderKeys.SPOTIFY)
        val active={spGate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.SPOTIFY)!=null}
        val sp=Discovery(SpotifyAnonymousCatalogHttp({active()}),active)
        val output=mutableListOf<JsonObject>()
        val failures=mutableMapOf<String,Int>()
        fun hit(id:String,title:String,artist:String?,duration:Long?,album:String?,isrc:String?)=buildJsonObject{
            put("id",id);put("title",title);put("credit",artist.orEmpty())
            put("duration_ms",duration?:0L);put("album",album.orEmpty());put("isrc",isrc.orEmpty())
        }
        val appleGate=gate(BuiltInProviderKeys.APPLE_MUSIC_WEB)
        val catalog=AppleMusicWebCatalog(AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{appleGate}))
        val versions=mutableListOf<JsonObject>()
        var failedBatches=0
        for(sf in listOf("us","jp","kr","br")){
            for(batch in input.map{it.field("id")}.distinct().chunked(25)){
                val rows=try{withTimeoutOrNull(35000){catalog.linkedSongMetadata(batch,emptyList(),sf).rows}}
                    catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:Exception){null}
                if(rows==null){failedBatches++;continue}
                for(r in rows){
                    if(r.storefront!=sf || r.id !in batch)continue
                    versions+=JsonObject(hit(r.id,r.title,r.artistName,r.durationMillis,r.albumName,r.isrc)+("storefront" to JsonPrimitive(sf)))
                }
            }
        }
        File(dir,"locales.json").writeText(buildJsonObject{
            put("rows",JsonArray(versions));put("failed_batches",failedBatches)
        }.toString())
        for(x in input){
            val market=x.field("market")
            val lang=when(market){"kr"->"ko-KR";"jp"->"ja-JP";"br"->"pt-BR";else->"en-US"}
            val alt=versions.firstOrNull{v->v.field("id")==x.field("id") && v.field("isrc")==x.field("isrc") &&
                v.field("credit").isNotBlank() && v.field("title").isNotBlank() &&
                kotlin.math.abs(v.field("duration_ms").toLong()-x.field("duration_ms").toLong())<=1000 &&
                (v.field("credit")!=x.field("credit") || v.field("title")!=x.field("title"))}
            val q=if(alt==null)x.field("title").take(200) else (alt.field("title")+" "+alt.field("credit")).take(200)
            for(source in listOf("spotify","youtube_music")){
                val skipped=(failures[source]?:0)>=3
                val hits=if(skipped)null else try{
                    withTimeoutOrNull(15000){
                        if(source=="spotify"){
                            val query=Query(Operation.SEARCH,q,0,10)
                            val page=(sp.load(query) as? Outcome.Ready)?.page
                            if(page==null || page.request!=query || page.searchSlices[Section.TRACKS]?.incomplete!=false)null
                            else page.groups[Section.TRACKS].orEmpty().filter{it.key.kind==Kind.TRACK}
                                .map{hit(it.key.id,it.title,it.credit,it.durationMs,null,it.recordingIsrc)}
                        }else{
                            val response=yt.search(YouTubeMusicSearchFilter.SONGS,q,YouTubeMusicMarket(market.uppercase(java.util.Locale.ROOT),lang))
                            val result=(response as? ProviderCallResult.Success)?.value?.outcome
                            (result as? YouTubeMusicOutcome.Complete)?.value?.items
                                ?.filter{it.kind==YouTubeMusicKind.SONG && it.musicVideoType=="MUSIC_VIDEO_TYPE_ATV"}
                                ?.take(15)?.map{hit(it.id,it.title,it.artists.joinToString(", "){a->a.name},it.durationMs,it.album?.title,null)}
                        }
                    }
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(_:Exception){null}
                failures[source]=if(hits==null)(failures[source]?:0)+1 else 0
                output+=buildJsonObject{
                    put("market",market);put("ams",x.field("id"));put("provider",source)
                    put("state",when{skipped->"skipped";hits==null->"failed";hits.isEmpty()->"empty";else->"ok"})
                    put("hits",JsonArray(hits.orEmpty()))
                }
                if(!skipped)kotlinx.coroutines.delay(300)
            }
        }
        File(dir,"local-search.json").writeText(JsonArray(output).toString())
        assertEquals(pending.size*2,output.size)
    }
}
