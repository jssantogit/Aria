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

/** Bounded audit over previously observed native IDs, never a catalog mirror.
 * UPC and equivalent results are candidate evidence; no automatic MBID or playback grant. */
class AriaAmsIdentityFiltersLiveTest {
    private fun JsonObject.s(k:String)=(this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.a(k:String)=(this[k] as? JsonArray).orEmpty()
    private fun norm(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFKD).lowercase(Locale.ROOT)
        .replace(Regex("\\p{M}+"),"").replace(Regex("[^\\p{L}\\p{N}]+")," ").trim().replace(Regex("\\s+")," ")
    private fun sameSong(a:AppleMusicWebIdentityRow,b:AppleMusicWebIdentityRow):Boolean{
        val x=a.item;val y=b.item;val d=x.durationMillis;val e=y.durationMillis
        return !x.isrc.isNullOrBlank()&&x.isrc==y.isrc&&norm(x.title)==norm(y.title)&&
            norm(x.artistName.orEmpty()).isNotBlank()&&norm(x.artistName.orEmpty())==norm(y.artistName.orEmpty())&&
            d!=null&&e!=null&&abs(d-e)<=2000
    }
    @Test fun auditNewIdentityOperations()=runBlocking{
        assumeTrue(System.getenv("ARIA_AMS_IDENTITY_FILTERS_LIVE")=="1")
        fun read(key:String)=Json.parseToJsonElement(File(requireNotNull(System.getenv(key))).readText()).jsonObject
        val isrc=read("ARIA_AMS_FILTER_ISRC");val owners=read("ARIA_AMS_FILTER_ALBUMS");val songs=read("ARIA_AMS_FILTER_SONGS")
        require(isrc.s("scope")=="globally_unique_isrc_metadata_identity_evidence_no_playback" &&
            owners.s("scope")=="exact_native_album_artist_relationship_audit_only" &&
            songs["song_artist_bridge"]?.jsonObject?.s("scope")=="exact_song_native_artist_relationships_metadata_only")
        val exactSongIds=isrc.a("rows").map{it.jsonObject}.filter{it.s("status").startsWith("exact_global_isrc_")}
            .groupBy{it.s("route")}.values.mapNotNull{group->group.first().a("confirmed_apple_ids").firstOrNull()?.jsonPrimitive?.contentOrNull}.distinct().take(24)
        val unresolvedSongIds=songs["song_artist_bridge"]!!.jsonObject.a("receipts").map{it.jsonObject}
            .filter{it.s("status")=="no_unique_native_artist"}.map{it.s("apple_id")}.distinct().take(24)
        val albumIds=owners.a("rows").map{it.jsonObject}.filter{it.s("status")=="exact_native_artist"}
            .groupBy{it.s("native_artist_id")}.values.map{it.first().s("album_id")}.distinct().take(24)
        require(exactSongIds.isNotEmpty()&&albumIds.isNotEmpty())
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB;val cap=ProviderCapability.EDITORIAL_DISCOGRAPHY
        val policy=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(key,setOf(cap),ProviderReadiness.READY)),mapOf(cap to listOf(ProviderChoice(key,true,0)))))
        val transport=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{policy})
        var calls=0;var stopped=false;var consecutive=0;val budget=100
        val gate=AppleMusicWebTransport{ capability,path,params ->
            if(stopped||calls>=budget)throw IOException("Identity filter budget exhausted")
            delay(1500);calls++;transport.get(capability,path,params)
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(gate),policy)
        val receipts=mutableListOf<JsonObject>();val failures=linkedMapOf<String,Int>();val blockedOperations=linkedSetOf<String>()
        fun <T> take(operation:String,result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T?{
            val out=(result as? ProviderCallResult.Success)?.value?.outcome
            if(out is AppleMusicWebOutcome.Complete){consecutive=0;return out.value}
            val cause=(result as? ProviderCallResult.Failed)?.cause
            val status=generateSequence<Throwable>(cause){it.cause}.take(8).filterIsInstance<AppleMusicWebHttpException>().firstOrNull()?.status
            // Only static protocol and argument error messages from our own code.
            // Never print URLs, response bodies, tokens or provider metadata.
            val known=cause?.message?.takeIf { msg -> msg in setOf(
                "Invalid filtered identity envelope","Missing filtered identity","Wrong filtered identity",
                "Invalid filtered metadata","Missing requested filter linkage","Unexpected filter key",
                "Invalid filter linkage","Invalid filter link","Missing filtered link ID",
                "Wrong filter link type or storefront","UPC mismatch in linked album","Duplicate filter link","Conflicting equivalent GTIN linkages",
                "Unlinked metadata returned","Unsupported linked album filter","Unsupported linked song metadata lookup",
                "Invalid linked identity envelope","Missing linked identity","Wrong linked identity","Invalid metadata"
            ) }
            val reason=status?.let{"http_$it"}?:known?:when(result){
                ProviderCallResult.Denied->"denied";ProviderCallResult.Stale->"stale";else->cause?.javaClass?.simpleName?:"partial_or_protocol"
            }
            val failureKey="$operation:$reason";failures[failureKey]=(failures[failureKey]?:0)+1
            // A malformed response blocks this operation rather than repeating
            // its request. Other read-only operations can still be validated.
            blockedOperations+=operation
            if(status in setOf(401,403,429)||result==ProviderCallResult.Denied||result==ProviderCallResult.Stale)stopped=true
            return null
        }
        val sourceSongs=linkedMapOf<String,AppleMusicWebIdentityRow>()
        for(ids in (exactSongIds+unresolvedSongIds).distinct().chunked(12)){
            if(stopped||"song_credits" in blockedOperations)break
            val rows=take("song_credits",gateway.linkedIdentityMetadata(AppleMusicWebKind.SONG,ids,"br")).orEmpty()
            for(row in rows){sourceSongs[row.item.id]=row;receipts+=buildJsonObject{
                put("operation","song_credits");put("source_id",row.item.id)
                put("prior_unresolved",row.item.id in unresolvedSongIds)
                put("status",when{row.completeArtistIds==null->"incomplete_credits";row.completeArtistIds.size>1->"complete_multiple_credits";else->"complete_single_credit"})
                row.completeArtistIds?.let{put("native_artist_ids",JsonArray(it.map{JsonPrimitive(it)}))}
            }}
        }
        val sourceAlbums=linkedMapOf<String,AppleMusicWebIdentityRow>()
        for(ids in albumIds.chunked(12)){
            if(stopped||"album_credits" in blockedOperations)break
            take("album_credits",gateway.linkedIdentityMetadata(AppleMusicWebKind.ALBUM,ids,"br")).orEmpty().forEach{row->sourceAlbums[row.item.id]=row;receipts+=buildJsonObject{put("operation","album_credits");put("source_id",row.item.id);put("status",if(row.completeArtistIds==null)"incomplete_credits" else "complete_credits");put("valid_upc",appleMusicWebGtin(row.item.upc)!=null)}}
        }
        val upcs=sourceAlbums.values.mapNotNull{it.item.upc?.takeIf{c->appleMusicWebGtin(c)!=null}}.distinctBy(::appleMusicWebGtin)
        for(codes in upcs.take(8).chunked(1)){
            if(stopped||"album_upc" in blockedOperations)break
            val batch=take("album_upc",gateway.filteredIdentityMetadata(AppleMusicWebKind.ALBUM,"upc",codes,"br"))?:continue
            val items=batch.rows.associateBy{it.item.id}
            for(code in codes){
                val ids=batch.requestedLinks[code].orEmpty()
                val known=sourceAlbums.values.filter{appleMusicWebGtin(it.item.upc)==appleMusicWebGtin(code)}.map{it.item.id}
                receipts+=buildJsonObject{
                    put("operation","album_upc");put("upc",code);put("status",if(ids.any{it in known && it in items})"known_edition_returned" else if(ids.isNotEmpty())"alternate_edition_candidates" else "not_returned")
                    put("truncated",batch.truncated);put("source_album_ids",JsonArray(known.map{JsonPrimitive(it)}));put("candidate_ids",JsonArray(ids.filter{it in items}.map{JsonPrimitive(it)}))
                }
            }
        }
        for(market in listOf("jp","kr","us")){
            for(ids in exactSongIds.filter{it in sourceSongs}.chunked(4)){
                if(stopped||"song_equivalents" in blockedOperations)break
                val batch=take("song_equivalents",gateway.filteredIdentityMetadata(AppleMusicWebKind.SONG,"equivalents",ids,market))?:continue
                val items=batch.rows.associateBy{it.item.id}
                for(id in ids){
                    val candidates=batch.requestedLinks[id].orEmpty().mapNotNull{items[it]}
                    val exact=candidates.filter{sameSong(sourceSongs.getValue(id),it)}
                    receipts+=buildJsonObject{
                        put("operation","song_equivalents");put("source_id",id);put("market",market);put("truncated",batch.truncated)
                        put("status",if(exact.isNotEmpty())"same_isrc_title_credit_duration" else if(candidates.isNotEmpty())"provider_equivalent_unconfirmed" else "not_returned")
                        put("candidate_ids",JsonArray(candidates.map{JsonPrimitive(it.item.id)}));put("corroborated_ids",JsonArray(exact.map{JsonPrimitive(it.item.id)}))
                    }
                }
            }
        }
        for(ids in sourceAlbums.keys.take(12).chunked(4)){
            if(stopped||"album_equivalents" in blockedOperations)break
            val batch=take("album_equivalents",gateway.filteredIdentityMetadata(AppleMusicWebKind.ALBUM,"equivalents",ids,"jp"))?:continue
            val items=batch.rows.associateBy{it.item.id}
            for(id in ids){
                val a=sourceAlbums.getValue(id);val candidates=batch.requestedLinks[id].orEmpty().mapNotNull{items[it]}
                val exact=candidates.filter{b->appleMusicWebGtin(a.item.upc)!=null&&appleMusicWebGtin(a.item.upc)==appleMusicWebGtin(b.item.upc)&&
                    norm(a.item.title)==norm(b.item.title)&&norm(a.item.artistName.orEmpty())==norm(b.item.artistName.orEmpty())&&
                    a.item.trackCount!=null&&a.item.trackCount==b.item.trackCount}
                receipts+=buildJsonObject{
                    put("operation","album_equivalents");put("source_id",id);put("market","jp");put("truncated",batch.truncated)
                    put("status",if(exact.isNotEmpty())"same_upc_title_credit_track_count" else if(candidates.isNotEmpty())"provider_equivalent_unconfirmed" else "not_returned")
                    put("candidate_ids",JsonArray(candidates.map{JsonPrimitive(it.item.id)}));put("corroborated_ids",JsonArray(exact.map{JsonPrimitive(it.item.id)}))
                }
            }
        }
        for(id in sourceAlbums.keys.take(4)){
            if(stopped||calls>=budget||"album_tracklist" in blockedOperations)break
            val a=take("album_tracklist",gateway.album(id,"br"))?:continue
            receipts+=buildJsonObject{
                put("operation","album_tracklist");put("source_id",id);put("status","complete_provider_album_tracklist");put("tracks",a.tracks.count{it.kind==AppleMusicWebKind.SONG});put("isrc_tracks",a.tracks.count{it.kind==AppleMusicWebKind.SONG&&!it.isrc.isNullOrBlank()})
            }
        }
        val report=buildJsonObject{
            put("scope","bounded_ams_native_identity_filter_evidence_only");put("calls",calls);put("stopped",stopped)
            put("failures",JsonObject(failures.mapValues{JsonPrimitive(it.value)}));put("blocked_operations",JsonArray(blockedOperations.map{JsonPrimitive(it)}))
            put("status_counts",JsonObject(receipts.groupingBy{it.s("operation")+":"+it.s("status")}.eachCount().mapValues{JsonPrimitive(it.value)}))
            put("receipts",JsonArray(receipts))
        }
        File(requireNotNull(System.getenv("ARIA_AMS_FILTER_OUTPUT"))).writeText(report.toString())
    }
}
