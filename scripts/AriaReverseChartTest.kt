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

class AriaReverseChartTest {
    private fun gate(key:ProviderKey):ProviderPolicyGate {
        val caps=setOf(ProviderCapability.CHART_MOST_PLAYED,ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        return ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(key,true,0))}))
    }

    @Test fun collect():Unit=runBlocking {
        val gate=gate(BuiltInProviderKeys.APPLE_MUSIC_WEB)
        val catalog=AppleMusicWebCatalog(AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{gate}))
        val ams=AppleMusicWebEditorialGateway(catalog,gate)
        val output=mutableListOf<JsonObject>()
        for(market in listOf("br","us","jp","kr")){
            var chart=emptyList<AppleMusicWebItem>()
            for(attempt in 1..3){
                val result=withTimeoutOrNull(60000){
                    (ams.mostPlayedChart(AppleMusicWebKind.SONG,market,limit=100) as? ProviderCallResult.Success)?.value?.outcome
                }
                if(result is AppleMusicWebOutcome.Complete && result.value.storefront==market){
                    val received=result.value.items
                    if(received.size==100 && received.distinctBy{it.id}.size==100){
                        chart=received
                        break
                    }
                }
                kotlinx.coroutines.delay(2000)
            }
            val observedAt = System.currentTimeMillis() / 1000L
            val details=mutableMapOf<String,AppleMusicWebItem>()
            for(batch in chart.filter{it.isrc.isNullOrBlank() || it.albumName.isNullOrBlank() ||
                    it.durationMillis==null}.map{it.id}.chunked(25)){
                val rows=withTimeoutOrNull(35000){
                    try{catalog.linkedSongMetadata(batch,emptyList(),market).rows}
                    catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:Exception){emptyList()}
                }.orEmpty()
                for(row in rows)if(row.storefront==market && row.id in batch)details[row.id]=row
            }
            chart.forEachIndexed { index, song ->
                val more=details[song.id]
                output+=buildJsonObject{
                    put("position", index + 1)
                    put("observed_at", observedAt)
                    put("market",market);put("id",song.id);put("title",song.title)
                    put("credit",song.artistName?:more?.artistName.orEmpty())
                    put("album",song.albumName?:more?.albumName.orEmpty())
                    put("isrc",song.isrc?.takeIf{it.isNotBlank()}?:more?.isrc.orEmpty())
                    put("duration_ms",song.durationMillis?:more?.durationMillis?:0L)
                    put("release_date",song.releaseDate?:more?.releaseDate.orEmpty())
                }
            }
        }
        val file=File(checkNotNull(System.getenv("RUNNER_TEMP")),"charts.json")
        file.writeText(JsonArray(output.sortedBy{it["id"].toString()}).toString())
        assertEquals(400,output.size)
    }
}
