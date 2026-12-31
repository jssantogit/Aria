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

class AriaEditionTest {
    private fun gate(key:ProviderKey):ProviderPolicyGate {
        val caps=setOf(ProviderCapability.CHART_MOST_PLAYED,ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        return ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(key,true,0))}))
    }

    @Test fun observe():Unit=runBlocking {
        val dir=File(checkNotNull(System.getenv("RUNNER_TEMP")))

        val ids=Json.parseToJsonElement(File(dir,"edition-ids.json").readText()).jsonArray
        val spGate=gate(BuiltInProviderKeys.SPOTIFY)
        val active={spGate.open(ProviderCapability.CATALOG_SEARCH,BuiltInProviderKeys.SPOTIFY)!=null}
        val sp=Discovery(SpotifyAnonymousCatalogHttp({active()}),active)
        val result=mutableListOf<JsonObject>()
        var failures=0
        for(element in ids){
            if(failures>=3)break
            val id=element.jsonPrimitive.content
            val page=try{
                withTimeoutOrNull(15000){(sp.load(Query(Operation.TRACK,id)) as? Outcome.Ready)?.page}
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){null}
            val r=page?.subject
            if(page==null || r==null || r.key.id!=id || r.key.kind!=Kind.TRACK){failures++;continue}
            failures=0
            val album=page.groups[Section.ALBUMS].orEmpty().singleOrNull{it.key.kind==Kind.ALBUM && it.key.id==r.albumNativeId}
            result+=buildJsonObject{
                put("id",id);put("title",r.title);put("credit",r.credit.orEmpty())
                put("isrc",r.recordingIsrc.orEmpty());put("duration_ms",r.durationMs?:0L)
                put("album",album?.title.orEmpty());put("album_id",r.albumNativeId.orEmpty())
                put("explicit",r.explicit);put("date",r.date.orEmpty())
            }
            kotlinx.coroutines.delay(350)
        }
        File(dir,"editions.json").writeText(JsonArray(result).toString())
    }
}
