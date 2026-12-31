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

/** Exact native relationship checks for previously observed IDs. No media,
 * genre grants, artist-name resolution or repeated artist collection traversal. */
class AriaAmsDiscographyOwnershipLiveTest {
    private fun JsonObject.s(k:String)=(this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.a(k:String)=(this[k] as? JsonArray).orEmpty()
    private fun norm(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    @Test fun auditPriorAlbumOwnership()=runBlocking {
        assumeTrue(System.getenv("ARIA_AMS_OWNERSHIP_LIVE")=="1")
        val previous=Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_AMS_OWNERSHIP_REPORT"))).readText()).jsonObject
        val verified=Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_AMS_OWNERSHIP_VERIFIED"))).readText()).jsonObject
        require(previous.s("scope")=="ams_br_discography_metadata_coverage_only" &&
            previous.s("snapshot")==verified.s("snapshot") && previous.s("source_index_sha256")==verified.s("source_index_sha256") &&
            previous.s("queue_sha256")==verified.s("queue_sha256"))
        val seeds=verified.a("artists").map{it.jsonObject}.associateBy{it.s("apple_id")}
        val albums=previous.a("albums").map{it.jsonObject}.associateBy{it.s("apple_id")}
        val nominations=linkedMapOf<String,MutableSet<String>>()
        for(page in previous.a("artist_pages").map{it.jsonObject}){
            val artist=page.s("artist_id");require(artist in seeds)
            for(id in page.a("album_ids").map{it.jsonPrimitive.content}){
                require(id in albums);nominations.getOrPut(id){linkedSetOf()}.add(artist)
            }
        }
        val matched=nominations.filter{(id,artists)->artists.any{norm(seeds.getValue(it).s("name"))==norm(albums.getValue(id).s("credit"))}}.keys
        fun diverse(ids:Set<String>):List<String>{
            val queues=linkedMapOf<String,ArrayDeque<String>>()
            for(id in ids.sortedBy{it.toLong()})for(artist in nominations.getValue(id))queues.getOrPut(artist){ArrayDeque()}.add(id)
            val ordered=linkedSetOf<String>()
            while(queues.values.any{it.isNotEmpty()}) for(q in queues.values)while(q.isNotEmpty())if(ordered.add(q.removeFirst()))break
            return ordered.toList()
        }
        val plan=diverse(matched)+diverse(nominations.keys-matched)
        require(plan.distinct().size==nominations.size)
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val cap=ProviderCapability.EDITORIAL_DISCOGRAPHY
        val policy=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(key,setOf(cap),ProviderReadiness.READY)),mapOf(cap to listOf(ProviderChoice(key,true,0)))))
        val transport=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{policy})
        val budget=400
        var calls=0;var stopped=false;var consecutive=0
        val gate=AppleMusicWebTransport { capability,path,params ->
            if(stopped||calls>=budget)throw IOException("Ownership budget exhausted")
            delay(1500);calls++;transport.get(capability,path,params)
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(gate),policy)
        val output=File(requireNotNull(System.getenv("ARIA_AMS_OWNERSHIP_OUTPUT")))
        val results=mutableListOf<JsonObject>();val failures=linkedMapOf<String,Int>()
        fun save(){
            val counts=results.groupingBy{it.s("status")}.eachCount()
            val summary=buildJsonObject{
                put("calls",calls);put("stopped",stopped);put("planned_album_ids",plan.size);put("audited_album_ids",results.size)
                put("status_counts",JsonObject(counts.mapValues{JsonPrimitive(it.value)}));put("failures",JsonObject(failures.mapValues{JsonPrimitive(it.value)}))
            }
            val doc=buildJsonObject{
                put("schema",1);put("scope","exact_native_album_artist_relationship_audit_only");put("snapshot",verified.s("snapshot"))
                put("source_index_sha256",verified.s("source_index_sha256"));put("queue_sha256",verified.s("queue_sha256"))
                put("summary",summary);put("rows",JsonArray(results))
            }
            val tmp=File(output.parentFile,output.name+".tmp");tmp.writeText(doc.toString());require(tmp.renameTo(output))
        }
        for(ids in plan.chunked(25)){
            if(stopped||calls>=budget)break
            val result=gateway.linkedAlbumMetadata(ids,"br")
            val outcome=(result as? ProviderCallResult.Success)?.value?.outcome
            if(outcome !is AppleMusicWebOutcome.Complete){
                val status=((result as? ProviderCallResult.Failed)?.cause as? AppleMusicWebHttpException)?.status
                val reason=status?.let{"http_$it"}?:when(result){ProviderCallResult.Denied->"denied";ProviderCallResult.Stale->"stale";else->"infra_or_protocol"}
                failures[reason]=(failures[reason]?:0)+1
                consecutive=if(status==404)0 else consecutive+1
                if(status in setOf(401,403,429)||result==ProviderCallResult.Denied||result==ProviderCallResult.Stale||consecutive>=3)stopped=true
                continue
            }
            consecutive=0
            val rows=outcome.value.associateBy{it.id}
            for(id in ids){
                val row=rows[id];val artist=row?.artistId;val expected=nominations.getValue(id)
                val status=when{row==null->"unavailable";artist==null->"no_unique_native_artist";artist in expected->"exact_native_artist";else->"different_native_artist"}
                results+=buildJsonObject{
                    put("album_id",id);put("status",status);artist?.let{put("native_artist_id",it)}
                    put("nominated_artist_ids",JsonArray(expected.sorted().map{JsonPrimitive(it)}))
                }
            }
            if(calls%20==0)save()
        }
        save()
    }
}
