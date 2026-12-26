package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Resolve exact native artists for previously observed song IDs.
 * No downloads, search fanout, or genre admission. */
class AriaAmsSongArtistBridgeLiveTest {
    private fun JsonObject.s(k:String)=(this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.a(k:String)=(this[k] as? JsonArray).orEmpty()
    private fun norm(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    @Test fun resolvePreviouslyObservedSongs()=runBlocking {
        assumeTrue(System.getenv("ARIA_AMS_SONG_BRIDGE_LIVE")=="1")
        val report=Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_AMS_SONG_BRIDGE_REPORT"))).readText()).jsonObject
        val verified=Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_AMS_SONG_BRIDGE_VERIFIED"))).readText()).jsonObject
        require(report.s("scope")=="ams_br_discography_metadata_coverage_only" &&
            report.s("snapshot")==verified.s("snapshot") && report.s("source_index_sha256")==verified.s("source_index_sha256") &&
            report.s("queue_sha256")==verified.s("queue_sha256"))
        val known=verified.a("artists").map{it.jsonObject}.associateBy{it.s("apple_id")}
        val originals=report.a("tracks").map{it.jsonObject}
        val groups=originals.groupBy{it.s("apple_id")}
        val eligible=groups.filterValues{items->items.map{listOf(it.s("title"),it.s("credit"),it.s("isrc"),it.s("duration_ms"))}.distinct().size==1}
        val descriptors=eligible.mapValues{it.value.first()}
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val cap=ProviderCapability.EDITORIAL_DISCOGRAPHY
        val policy=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(key,setOf(cap),ProviderReadiness.READY)),mapOf(cap to listOf(ProviderChoice(key,true,0)))))
        val transport=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{policy})
        val budget=200
        var calls=0;var stopped=false;var consecutive=0
        val gate=AppleMusicWebTransport { capability,path,params ->
            if(stopped||calls>=budget)throw IOException("Song relationship budget exhausted")
            delay(1500);calls++;transport.get(capability,path,params)
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(gate),policy)
        val resolved=linkedMapOf<String,String>()
        val receipts=mutableListOf<JsonObject>();val failures=linkedMapOf<String,Int>()
        val output=File(requireNotNull(System.getenv("ARIA_AMS_SONG_BRIDGE_OUTPUT")))
        fun save(){
            val counts=receipts.groupingBy{it.s("status")}.eachCount()
            val summary=buildJsonObject{
                put("calls",calls);put("stopped",stopped);put("prior_song_ids",groups.size);put("eligible_song_ids",eligible.size);put("audited_song_ids",receipts.size);put("known_native_artist_ids",resolved.values.distinct().size)
                put("status_counts",JsonObject(counts.mapValues{JsonPrimitive(it.value)}));put("failures",JsonObject(failures.mapValues{JsonPrimitive(it.value)}))
            }
            val updated=originals.map{t->resolved[t.s("apple_id")]?.let{id->JsonObject(t+("artist_id" to JsonPrimitive(id)))}?:t}
            val doc=JsonObject(report+mapOf("tracks" to JsonArray(updated),"song_artist_bridge" to buildJsonObject{
                put("scope","exact_song_native_artist_relationships_metadata_only");put("summary",summary);put("receipts",JsonArray(receipts))
            }))
            val tmp=File(output.parentFile,output.name+".tmp");tmp.writeText(doc.toString());require(tmp.renameTo(output))
        }
        for(ids in eligible.keys.sortedBy{it.toLong()}.chunked(25)){
            if(stopped||calls>=budget)break
            val result=gateway.linkedSongMetadata(ids,emptyList(),"br")
            val outcome=(result as? ProviderCallResult.Success)?.value?.outcome
            if(outcome !is AppleMusicWebOutcome.Complete){
                val status=((result as? ProviderCallResult.Failed)?.cause as? AppleMusicWebHttpException)?.status
                val reason=status?.let{"http_$it"}?:when(result){ProviderCallResult.Denied->"denied";ProviderCallResult.Stale->"stale";else->"infra_or_protocol"}
                failures[reason]=(failures[reason]?:0)+1;consecutive=if(status==404)0 else consecutive+1
                if(status in setOf(401,403,429)||result==ProviderCallResult.Denied||result==ProviderCallResult.Stale||consecutive>=3)stopped=true
                continue
            }
            consecutive=0
            val batch=outcome.value;val rows=batch.rows.associateBy{it.id}
            for(id in ids){
                val row=rows[id];val old=descriptors.getValue(id);val artist=row?.artistId
                val duration=old.s("duration_ms").toLongOrNull()
                val actual=row?.durationMillis?.toLong()
                val consistent=row!=null && norm(old.s("title"))==norm(row.title) &&
                    norm(old.s("credit"))==norm(row.artistName.orEmpty()) && duration!=null && actual!=null && abs(duration-actual)<=1000 &&
                    (old.s("isrc").isBlank()||row.isrc.isNullOrBlank()||old.s("isrc").equals(row.isrc,true))
                val status=when{row==null->if(batch.truncated)"incomplete" else "not_returned";!consistent->"metadata_changed";artist==null->"no_unique_native_artist";artist !in known->"native_artist_not_preverified";else->"exact_song_known_native_artist"}
                if(status=="exact_song_known_native_artist")resolved[id]=requireNotNull(artist)
                receipts+=buildJsonObject{put("apple_id",id);put("status",status);artist?.let{put("native_artist_id",it)}}
            }
            if(calls%20==0)save()
        }
        save()
    }
}
