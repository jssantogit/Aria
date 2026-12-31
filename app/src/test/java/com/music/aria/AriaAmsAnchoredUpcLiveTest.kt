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

/** Bounded reverse lookup from independently observed album / artist IDs.
 * Only factual identity metadata is recorded; no media, previews, art or grants. */
class AriaAmsAnchoredUpcLiveTest {
    private fun JsonObject.s(k:String)=(this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.a(k:String)=(this[k] as? JsonArray).orEmpty()
    @Test fun captureAnchoredEditions()=runBlocking{
        assumeTrue(System.getenv("ARIA_ANCHORED_UPC_LIVE")=="1")
        fun read(key:String)=Json.parseToJsonElement(File(requireNotNull(System.getenv(key))).readText()).jsonObject
        val ownership=read("ARIA_ANCHORED_OWNERSHIP");val verified=read("ARIA_ANCHORED_VERIFIED")
        require(ownership.s("scope")=="exact_native_album_artist_relationship_audit_only"&&verified.s("scope")=="br_metadata_identity_only_no_playback")
        require(listOf("snapshot","source_index_sha256","queue_sha256").all{ownership.s(it)==verified.s(it)&&ownership.s(it).isNotEmpty()})
        val artistMap=verified.a("artists").map{it.jsonObject}.groupBy{it.s("apple_id")}
            .filterValues{v->v.map{it.s("mbid")}.distinct().size==1&&v.first().s("mbid").isNotBlank()}
            .mapValues{it.value.first().s("mbid")}
        val seeds=ownership.a("rows").map{it.jsonObject}.filter{it.s("status")=="exact_native_artist"&&it.s("native_artist_id") in artistMap}
            .groupBy{it.s("native_artist_id")}.toSortedMap().values.map{group->group.minBy{it.s("album_id").toLong()}}.take(24)
        require(seeds.isNotEmpty()&&seeds.map{it.s("album_id")}.distinct().size==seeds.size)
        val provider=BuiltInProviderKeys.APPLE_MUSIC_WEB;val cap=ProviderCapability.EDITORIAL_DISCOGRAPHY
        val policy=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(provider,setOf(cap),ProviderReadiness.READY)),mapOf(cap to listOf(ProviderChoice(provider,true,0)))))
        val transport=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{policy})
        var calls=0;var stopped=false;val budget=90;var reason=""
        val gate=AppleMusicWebTransport{ capability,path,params ->
            if(stopped||calls>=budget)throw IOException("Anchored UPC budget exhausted")
            delay(1500);calls++;transport.get(capability,path,params)
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(gate),policy)
        fun <T> take(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T?{
            val outcome=(result as? ProviderCallResult.Success)?.value?.outcome
            if(outcome is AppleMusicWebOutcome.Complete){reason="";return outcome.value}
            val e=(result as? ProviderCallResult.Failed)?.cause
            val status=generateSequence<Throwable>(e){it.cause}.take(8).filterIsInstance<AppleMusicWebHttpException>().firstOrNull()?.status
            reason=status?.let{"http_$it"}?:when(result){ProviderCallResult.Denied->"denied";ProviderCallResult.Stale->"stale";else->"incomplete_or_protocol"}
            if(status in setOf(401,403,429)||result==ProviderCallResult.Denied||result==ProviderCallResult.Stale||calls>=budget||reason=="incomplete_or_protocol")stopped=true
            return null
        }
        val metadata=linkedMapOf<String,AppleMusicWebIdentityRow>()
        for(ids in seeds.map{it.s("album_id")}.chunked(12)){
            if(stopped)break
            take(gateway.linkedIdentityMetadata(AppleMusicWebKind.ALBUM,ids,"br")).orEmpty().forEach{metadata[it.item.id]=it}
        }
        val results=mutableListOf<JsonObject>()
        for(seed in seeds){
            if(stopped||calls>=budget)break
            val id=seed.s("album_id");val owner=seed.s("native_artist_id");val row=metadata[id];val item=row?.item
            val code=appleMusicWebGtin(item?.upc)
            fun receipt(status:String,tracks:List<JsonObject> = emptyList())=buildJsonObject{
                put("album_id",id);put("owner_apple_id",owner);put("owner_mbid",artistMap.getValue(owner));put("status",status)
                if(code!=null)put("gtin",code)
                if(item!=null){put("title",item.title);put("credit",item.artistName.orEmpty());item.trackCount?.let{put("track_count",it)}}
                if(tracks.isNotEmpty())put("tracks",JsonArray(tracks))
            }
            if(row==null||item==null){results+=receipt("album_not_returned");continue}
            if(row.completeArtistIds!=listOf(owner)){results+=receipt("owner_relationship_mismatch");continue}
            if(code==null){results+=receipt("no_valid_gtin");continue}
            if(item.trackCount==null||item.trackCount !in 1..30){results+=receipt("outside_track_count_budget");continue}
            val album=take(gateway.album(id,"br"))
            if(album==null){results+=receipt(reason);continue}
            if(appleMusicWebGtin(album.identity.upc)!=code||album.identity.title!=item.title||album.identity.artistName!=item.artistName||
                album.possiblyTruncated||album.tracks.size!=item.trackCount||album.tracks.any{it.kind!=AppleMusicWebKind.SONG||it.discNumber==null||it.trackNumber==null}||
                album.tracks.map{it.discNumber to it.trackNumber}.distinct().size!=album.tracks.size){
                results+=receipt("inconsistent_or_incomplete_tracklist");continue
            }
            val native=linkedMapOf<String,AppleMusicWebIdentityRow>()
            for(ids in album.tracks.map{it.id}.distinct().chunked(12)){
                if(stopped||calls>=budget)break
                take(gateway.linkedIdentityMetadata(AppleMusicWebKind.SONG,ids,"br")).orEmpty().forEach{native[it.item.id]=it}
            }
            val trackRows=album.tracks.mapNotNull{t->
                val n=native[t.id]?:return@mapNotNull null
                val artists=n.completeArtistIds?:return@mapNotNull null
                if(t.title!=n.item.title||t.artistName!=n.item.artistName||t.durationMillis==null||t.durationMillis!=n.item.durationMillis||t.isrc!=n.item.isrc)return@mapNotNull null
                buildJsonObject{
                    put("apple_id",t.id);put("disc",requireNotNull(t.discNumber));put("pos",requireNotNull(t.trackNumber))
                    put("title",t.title);put("credit",t.artistName.orEmpty());put("duration",requireNotNull(t.durationMillis));put("isrc",t.isrc.orEmpty())
                    put("native_artist_ids",JsonArray(artists.map{JsonPrimitive(it)}))
                    put("verified_artist_mbids",JsonArray(artists.map{artistMap[it]?.let{m->JsonPrimitive(m)}?:JsonNull}))
                }
            }
            results+=if(trackRows.size==album.tracks.size)receipt("complete_anchored_tracklist",trackRows)else receipt("incomplete_or_conflicting_track_credits")
        }
        val report=buildJsonObject{
            put("scope","bounded_ams_anchored_upc_metadata_only");put("snapshot",ownership.s("snapshot"))
            put("calls",calls);put("stopped",stopped);put("planned_albums",seeds.size)
            put("status_counts",JsonObject(results.groupingBy{it.s("status")}.eachCount().mapValues{JsonPrimitive(it.value)}))
            put("rows",JsonArray(results))
        }
        File(requireNotNull(System.getenv("ARIA_ANCHORED_OUTPUT"))).writeText(report.toString())
    }
}
