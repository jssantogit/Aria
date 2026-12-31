package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Bounded, globally unique ISRC lookups against existing revocable gateway.
 * A strong metadata identity receipt does not establish playback authority. */
class AriaGlobalIsrcBridgeLiveTest {
    private fun JsonObject.s(k:String)=(this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun fold(s:String)=Normalizer.normalize(s,Normalizer.Form.NFKD).lowercase(Locale.ROOT)
        .replace(Regex("\\p{M}+"),"").replace(Regex("[^\\p{L}\\p{N}]+")," ").trim().replace(Regex("\\s+")," ")
    private fun title(s:String,credit:String):String{
        var value=fold(s);val by=fold(credit)
        while(by.isNotBlank()&&value.startsWith("$by ")){
            val next=value.removePrefix("$by ").trim();if(next.isBlank())break;value=next
        }
        return value
    }
    @Test fun repeatedArtistPrefixDoesNotEraseVersion(){
        assertEquals("get up",title("NewJeans NewJeans Get Up","NewJeans"))
        assertEquals("newjeans",title("NewJeans - NewJeans","NewJeans"))
        assertNotEquals(title("Get Up (Live)","NewJeans"),title("Get Up","NewJeans"))
    }
    @Test fun resolveGlobalIsrcBatch()=runBlocking{
        assumeTrue(System.getenv("ARIA_GLOBAL_ISRC_LIVE")=="1")
        val manifest=Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_GLOBAL_ISRC_MANIFEST"))).readText()).jsonObject
        require(manifest.s("scope")=="globally_unique_musicbrainz_isrc_query_plan_not_provider_verified")
        val start=(System.getenv("ARIA_GLOBAL_ISRC_START")?.toIntOrNull()?:0).coerceAtLeast(0)
        val budget=600
        val batchSize=12
        val rows=File(requireNotNull(System.getenv("ARIA_GLOBAL_ISRC_PLAN"))).useLines{lines->
            lines.drop(start).take(budget*batchSize).map{Json.parseToJsonElement(it).jsonObject}.toList()
        }
        require(rows.isNotEmpty()&&rows.map{it.s("isrc")}.distinct().size==rows.size&&rows.all{
            it.s("isrc_scope")=="unique_across_complete_musicbrainz_snapshot" && it.s("isrc").matches(Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}"))
        })
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val cap=ProviderCapability.EDITORIAL_DISCOGRAPHY
        val policy=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(key,setOf(cap),ProviderReadiness.READY)),mapOf(cap to listOf(ProviderChoice(key,true,0)))))
        val transport=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{policy})
        var calls=0;var stopped=false;var consecutive=0;var cursor=start
        val gate=AppleMusicWebTransport { capability,path,params ->
            if(stopped||calls>=budget)throw IOException("ISRC budget exhausted")
            delay(1500);calls++;transport.get(capability,path,params)
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(gate),policy)
        val output=File(requireNotNull(System.getenv("ARIA_GLOBAL_ISRC_OUTPUT")))
        val receipts=mutableListOf<JsonObject>();val failures=linkedMapOf<String,Int>()
        fun save(){
            val statuses=receipts.groupingBy{it.s("status")}.eachCount()
            val summary=buildJsonObject{
                put("calls",calls);put("stopped",stopped);put("start_index",start);put("next_index",cursor);put("recordings_observed",receipts.size)
                put("status_counts",JsonObject(statuses.mapValues{JsonPrimitive(it.value)}));put("failures",JsonObject(failures.mapValues{JsonPrimitive(it.value)}))
                put("confirmed_distinct_mbids",receipts.filter{it.s("status").startsWith("exact_global_isrc_")}.map{it.s("mbid")}.distinct().size)
                put("confirmed_distinct_apple_ids",receipts.flatMap{(it["confirmed_apple_ids"] as? JsonArray).orEmpty().map{j->j.jsonPrimitive.content}}.distinct().size)
            }
            val doc=buildJsonObject{
                put("schema",1);put("scope","globally_unique_isrc_metadata_identity_evidence_no_playback")
                put("snapshot",manifest.s("snapshot"));put("plan_sha256",manifest.s("plan_sha256"));put("source_database_sha256",manifest.s("source_database_sha256"))
                put("summary",summary);put("rows",JsonArray(receipts))
            }
            val tmp=File(output.parentFile,output.name+".tmp");tmp.writeText(doc.toString());require(tmp.renameTo(output))
        }
        fun classify(seed:JsonObject,candidates:List<AppleMusicWebItem>,truncated:Boolean):JsonObject{
            val expected=seed.s("expected_apple_artist_id")
            val artist=seed.s("credit")
            val duration=seed.s("duration_ms").toLongOrNull()
            val matches=candidates.filter{r->
                val actual=r.durationMillis?.toLong()
                val native=r.artistId
                r.isrc==seed.s("isrc") && title(r.title,artist)==title(seed.s("title"),artist) &&
                    fold(r.artistName.orEmpty())==fold(artist) &&
                    duration!=null&&actual!=null&&duration>0&&actual>0&&abs(duration-actual)<=2000 &&
                    (expected.isBlank()||native==null||native==expected)
            }
            val withArtist=matches.filter{expected.isNotBlank()&&it.artistId==expected}
            val status=when{
                withArtist.isNotEmpty()->"exact_global_isrc_native_artist"
                matches.isNotEmpty()->"exact_global_isrc_credit_text"
                candidates.isNotEmpty()->"metadata_conflict"
                truncated->"truncated_unresolved"
                else->"not_returned"
            }
            return buildJsonObject{
                put("mbid",seed.s("mbid"));put("isrc",seed.s("isrc"));put("route",seed.s("route"));put("status",status)
                put("returned_count",candidates.size);put("truncated",truncated)
                put("confirmed_apple_ids",JsonArray(matches.map{JsonPrimitive(it.id)}))
                put("native_artist_confirmed_ids",JsonArray(withArtist.map{JsonPrimitive(it.id)}))
            }
        }
        suspend fun fetch(group:List<JsonObject>):Boolean{
            if(stopped||calls>=budget)return false
            val result=gateway.linkedSongMetadata(emptyList(),group.map{it.s("isrc")},"br")
            val outcome=(result as? ProviderCallResult.Success)?.value?.outcome
            if(outcome !is AppleMusicWebOutcome.Complete){
                val status=((result as? ProviderCallResult.Failed)?.cause as? AppleMusicWebHttpException)?.status
                val reason=status?.let{"http_$it"}?:when(result){ProviderCallResult.Denied->"denied";ProviderCallResult.Stale->"stale";else->"infra_or_protocol"}
                failures[reason]=(failures[reason]?:0)+1;consecutive=if(status==404)0 else consecutive+1
                if(status in setOf(401,403,429)||result==ProviderCallResult.Denied||result==ProviderCallResult.Stale||consecutive>=3)stopped=true
                return false
            }
            consecutive=0
            val batch=outcome.value
            val byCode=batch.rows.groupBy{it.isrc}
            // On a truncated page, split the exact same requested group; a
            // not-returned code never proves absence. If budget runs out do
            // not advance through the unsatisfied group.
            if(batch.truncated&&group.size>1){
                return fetch(group.take(group.size/2))&&fetch(group.drop(group.size/2))
            }
            group.forEach{seed->receipts+=classify(seed,byCode[seed.s("isrc")].orEmpty(),batch.truncated)}
            return true
        }
        for(group in rows.chunked(batchSize)){
            if(stopped||calls>=budget)break
            val before=receipts.size
            if(!fetch(group)){
                // retain no partial group in this sequential checkpoint, so a
                // resume does not skip records that weren't fully examined.
                while(receipts.size>before)receipts.removeAt(receipts.lastIndex)
                if(stopped||calls>=budget)break
                // transient error: stop this batch and leave cursor intact
                break
            }
            cursor+=group.size
            if(calls%20==0)save()
        }
        save()
    }
}
