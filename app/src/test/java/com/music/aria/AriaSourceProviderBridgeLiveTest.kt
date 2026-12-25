package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.ui.screens.appleMusicWebVerifiedStoreUrl
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Bounded, metadata-only reconciliation of independently identified candidates. */
class AriaSourceProviderBridgeLiveTest {
    private fun JsonObject.str(k:String)=(this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.arr(k:String)=(this[k] as? JsonArray).orEmpty()
    private fun JsonObject.long(k:String)=(this[k] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.strings(k:String)=arr(k).map { it.jsonPrimitive.content }
    private fun key(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    private fun strong(seed:JsonObject,item:AppleMusicWebItem):Boolean {
        if(item.kind!=AppleMusicWebKind.SONG || item.storefront!="br" || appleMusicWebVerifiedStoreUrl(item)==null)return false
        val linked=item.id in seed.strings("linked_song_ids")
        val ids=seed.strings("isrcs")
        val isrc=item.isrc
        if(ids.isNotEmpty() && !isrc.isNullOrBlank() && isrc !in ids)return false
        if(!linked && (isrc.isNullOrBlank() || isrc !in ids))return false
        val length=seed.long("duration_ms")?:return false
        val measured=item.durationMillis?:return false
        return length>0 && measured>0 && abs(length-measured)<=3000 &&
            key(seed.str("title")).isNotBlank() && key(seed.str("title"))==key(item.title) &&
            key(seed.str("credit")).isNotBlank() && key(seed.str("credit"))==key(item.artistName.orEmpty())
    }
    @Test fun exactIdentityNotTitleOnly() {
        val seed=Json.parseToJsonElement("""{"title":"Track","credit":"Artist","duration_ms":180000,"isrcs":["USAAA1234567"],"linked_song_ids":["123"]}""").jsonObject
        val row=AppleMusicWebItem("123",AppleMusicWebKind.SONG,"br","Track",artistName="Artist",isrc="USAAA1234567",durationMillis=180000,storeUrl="https://music.apple.com/br/album/track/456?i=123")
        assertTrue(strong(seed,row))
        assertFalse(strong(seed,row.copy(id="999",isrc=null)))
        assertFalse(strong(seed,row.copy(isrc="USAAA1234568")))
        assertFalse(strong(seed,row.copy(durationMillis=185000)))
        assertFalse(strong(seed,row.copy(artistName="Different")))
        assertFalse(strong(seed,row.copy(storefront="us")))
    }
    @Test fun reconcilePrecomputedSourceHints() = runBlocking {
        assumeTrue(System.getenv("ARIA_SOURCE_BRIDGE_LIVE")=="1")
        val input=Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_SOURCE_BRIDGE_INPUT"))).readText()).jsonObject
        require(input.str("snapshot")=="20261216-002810" && input.str("scope")=="typed_offline_provider_identity_hints_not_availability")
        val recs=input.arr("recordings").map{it.jsonObject}
        val artists=input.arr("artists").map{it.jsonObject}
        require(recs.size<=15821 && artists.size<=7425 && recs.map{it.str("mbid")}.distinct().size==recs.size)
        val byCode=recs.flatMap{r->r.strings("isrcs").map{it to r}}.groupBy({it.first},{it.second})
            .filterValues{v->v.distinctBy{it.str("mbid")}.size==1}.mapValues{it.value.first()}
        val byId=recs.flatMap{r->r.strings("linked_song_ids").map{it to r}}.groupBy({it.first},{it.second})
            .filterValues{v->v.distinctBy{it.str("mbid")}.size==1}.mapValues{it.value.first()}
        val byArtist=artists.groupBy{it.str("apple_id")}.filterValues{it.size==1}.mapValues{it.value.single()}
        val provider=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val cap=ProviderCapability.EDITORIAL_DISCOGRAPHY
        val policy=ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(provider,setOf(cap),ProviderReadiness.READY)),
            mapOf(cap to listOf(ProviderChoice(provider,true,0))),
        ))
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport{policy})),policy)
        val output=File(requireNotNull(System.getenv("ARIA_SOURCE_BRIDGE_OUTPUT")))
        val budget=(System.getenv("ARIA_SOURCE_BRIDGE_BUDGET")?.toIntOrNull()?:600).coerceIn(1,1000)
        val matches=linkedMapOf<Pair<String,String>,JsonObject>()
        val artistMatches=linkedMapOf<String,JsonObject>()
        val outcomes=linkedMapOf<String,Int>()
        var calls=0;var failedConsecutive=0;var stopped=false;var truncated=0
        var idsAttempted=0;var isrcAttempted=0;var artistsAttempted=0
        fun count(k:String){outcomes[k]=(outcomes[k]?:0)+1}
        fun record(seed:JsonObject,item:AppleMusicWebItem){
            if(!strong(seed,item))return
            val row=buildJsonObject{
                put("mbid",seed.str("mbid"));put("apple_id",item.id);put("storefront","br")
                put("title",item.title);put("credit",item.artistName.orEmpty())
                put("duration_ms",item.durationMillis!!);put("isrc",item.isrc.orEmpty())
                put("proof",if(item.id in seed.strings("linked_song_ids"))"direct_link_and_metadata" else "isrc_and_metadata")
            }
            matches[seed.str("mbid") to item.id]=row
        }
        fun save(){
            val colliding=matches.values.groupBy{it.str("apple_id")}.filterValues{v->v.map{it.str("mbid")}.distinct().size>1}.keys
            val safe=matches.values.filter{it.str("apple_id") !in colliding}
            output.writeText(buildJsonObject{
                put("schema",1);put("scope","br_metadata_identity_only_no_playback")
                put("snapshot",input.str("snapshot"));put("source_index_sha256",input.str("source_index_sha256"))
                put("queue_sha256",input.str("queue_sha256"))
                put("summary",buildJsonObject{
                    put("calls",calls);put("budget",budget);put("stopped",stopped);put("truncated_batches",truncated)
                    put("song_ids_attempted",idsAttempted);put("song_ids_total",byId.size)
                    put("isrcs_attempted",isrcAttempted);put("isrcs_total",byCode.size)
                    put("artists_attempted",artistsAttempted);put("artists_total",byArtist.size)
                    put("verified_distinct_recordings",safe.map{it.str("mbid")}.distinct().size)
                    put("verified_apple_pairs",safe.size);put("verified_artists",artistMatches.size)
                    put("conflicting_apple_ids",colliding.size);put("outcomes",JsonObject(outcomes.mapValues{JsonPrimitive(it.value)}))
                });put("recordings",JsonArray(safe));put("artists",JsonArray(artistMatches.values.toList()))
            }.toString())
        }
        fun failure(r:ProviderCallResult<*>){
            val status=((r as? ProviderCallResult.Failed)?.cause as? AppleMusicWebHttpException)?.status
            count(if(status!=null)"http_"+status else if(r==ProviderCallResult.Denied)"denied" else if(r==ProviderCallResult.Stale)"stale" else "infra_or_protocol")
            failedConsecutive++
            if(status in setOf(401,403,429) || r==ProviderCallResult.Denied || r==ProviderCallResult.Stale || failedConsecutive>=3)stopped=true
        }
        // Artist identity/context and exact direct song IDs first, then ISRC batches.
        for(batch in byArtist.keys.sorted().chunked(12)){
            if(stopped || calls>=budget)break
            delay(1500);calls++;artistsAttempted+=batch.size
            val r=gateway.linkedArtistMetadata(batch,"br")
            val rows=( (r as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete)?.value
            if(rows==null)failure(r) else {
                count("artist_ok");failedConsecutive=0
                for(item in rows){
                    val seed=byArtist[item.id]?:continue
                    if(item.kind==AppleMusicWebKind.ARTIST && item.storefront=="br" && key(item.title)==key(seed.str("name"))){
                        artistMatches[item.id]=buildJsonObject{put("mbid",seed.str("mbid"));put("apple_id",item.id);put("name",item.title);put("storefront","br");put("artwork_declared",!item.artworkUrl.isNullOrBlank())}
                    }
                }
            }
            if(calls%25==0 || stopped)save()
        }
        for(mode in listOf("id","isrc")){
            val keys=if(mode=="id")byId.keys.sorted() else byCode.keys.sorted()
            for(batch in keys.chunked(if(mode=="id")25 else 20)){
                if(stopped || calls>=budget)break
                delay(1500);calls++
                if(mode=="id")idsAttempted+=batch.size else isrcAttempted+=batch.size
                val r=gateway.linkedSongMetadata(if(mode=="id")batch else emptyList(),if(mode=="isrc")batch else emptyList(),"br")
                val data=((r as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete)?.value
                if(data==null)failure(r) else {
                    count(mode+"_ok");failedConsecutive=0
                    if(data.truncated)truncated++
                    for(item in data.rows){
                        val seed=if(mode=="id")byId[item.id] else item.isrc?.let(byCode::get)
                        if(seed!=null)record(seed,item)
                    }
                }
                if(calls%25==0 || stopped)save()
            }
        }
        save()
        println("ARIA_SOURCE_AMS_BRIDGE "+Json.parseToJsonElement(output.readText()).jsonObject["summary"])
        assertTrue("No provider batch yielded verified identity; inspect report",matches.isNotEmpty() || artistMatches.isNotEmpty())
    }
}
