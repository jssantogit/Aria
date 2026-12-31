package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Source edition context is evidence only; no title-only identity or provider grant. */
class AriaAmsEditionUpcLiveTest {
    private fun JsonObject.s(k:String)=(this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.n(k:String)=(this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.a(k:String)=(this[k] as? JsonArray).orEmpty()
    private fun key(s:String)=Normalizer.normalize(s,Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    private fun same(a:String,b:String)=key(a).isNotEmpty()&&key(a)==key(b)
    private fun editionItem(source:JsonObject,item:AppleMusicWebItem)=
        appleMusicWebGtin(source.s("gtin"))!=null&&appleMusicWebGtin(source.s("gtin"))==appleMusicWebGtin(item.upc)&&
        same(source.s("title"),item.title)&&same(source.s("credit"),item.artistName.orEmpty())&&item.trackCount==source.a("tracks").size
    private fun position(source:JsonObject,item:AppleMusicWebItem)=source.n("disc")==item.discNumber&&source.n("pos")==item.trackNumber
    private fun trackEvidence(source:JsonObject,item:AppleMusicWebItem):String {
        val known=source.a("unique_isrcs").map{it.jsonPrimitive.content}.toSet()
        val all=source.a("source_isrcs").map{it.jsonPrimitive.content}.toSet()
        val duration=source.n("duration");val actual=item.durationMillis
        if(item.kind!=AppleMusicWebKind.SONG||!position(source,item)||
            !(same(source.s("title"),item.title)||same(source.s("canonical_title"),item.title))||
            !same(source.s("credit"),item.artistName.orEmpty())||duration==null||actual==null||abs(duration.toLong()-actual)>2000L)return "position_title_credit_duration_mismatch"
        if(known.isNotEmpty())return if(item.isrc!=null&&item.isrc in known)"unique_isrc_and_edition_context" else "known_unique_isrc_mismatch"
        if(all.isNotEmpty()&&(item.isrc==null||item.isrc !in all))return "source_isrc_mismatch"
        return "edition_context_without_unique_isrc"
    }
    @Test fun strictEditionTrackEvidence(){
        val t=Json.parseToJsonElement("""{"disc":1,"pos":2,"title":"Song (Live)","canonical_title":"Song (Live)","credit":"Artist","duration":180000,"unique_isrcs":["USAAA1234567"],"source_isrcs":["USAAA1234567"]}""").jsonObject
        val item=AppleMusicWebItem("10",AppleMusicWebKind.SONG,"br","Song (Live)",artistName="Artist",durationMillis=180100,discNumber=1,trackNumber=2,isrc="USAAA1234567")
        assertEquals("unique_isrc_and_edition_context",trackEvidence(t,item))
        assertEquals("position_title_credit_duration_mismatch",trackEvidence(t,item.copy(title="Song")))
        assertEquals("known_unique_isrc_mismatch",trackEvidence(t,item.copy(isrc="USAAA1234568")))
        assertEquals("position_title_credit_duration_mismatch",trackEvidence(t,item.copy(trackNumber=3)))
        val noCode=JsonObject(t+mapOf("unique_isrcs" to JsonArray(emptyList()),"source_isrcs" to JsonArray(emptyList())))
        assertEquals("edition_context_without_unique_isrc",trackEvidence(noCode,item))
    }
    @Test fun boundedOpenEditionAudit()=runBlocking{
        assumeTrue(System.getenv("ARIA_UPC_EDITION_LIVE")=="1")
        val input=Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_UPC_EDITION_SAMPLE"))).readText()).jsonObject
        require(input.s("scope")=="bounded_open_musicbrainz_upc_edition_sample")
        val rows=input.a("rows").map{it.jsonObject};require(rows.size in 1..18&&rows.map{it.s("gtin")}.distinct().size==rows.size)
        val provider=BuiltInProviderKeys.APPLE_MUSIC_WEB;val cap=ProviderCapability.EDITORIAL_DISCOGRAPHY
        val policy=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(provider,setOf(cap),ProviderReadiness.READY)),mapOf(cap to listOf(ProviderChoice(provider,true,0)))))
        val transport=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{policy})
        var calls=0;var stopped=false;val budget=90;var lastReason=""
        val gated=AppleMusicWebTransport{ capability,path,params ->
            if(stopped||calls>=budget)throw IOException("UPC verification budget exhausted")
            delay(1500);calls++;transport.get(capability,path,params)
        }
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(gated),policy)
        val receipts=mutableListOf<JsonObject>();val trackReceipts=mutableListOf<JsonObject>()
        fun <T> take(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T?{
            val out=(result as? ProviderCallResult.Success)?.value?.outcome
            if(out is AppleMusicWebOutcome.Complete){lastReason="";return out.value}
            val cause=(result as? ProviderCallResult.Failed)?.cause
            val chain=generateSequence<Throwable>(cause){it.cause}.take(8).toList()
            val status=chain.filterIsInstance<AppleMusicWebHttpException>().firstOrNull()?.status
            lastReason=when {
                chain.any{it.message=="UPC mismatch in linked album"}->"upc_payload_mismatch"
                status!=null->"http_$status"
                result==ProviderCallResult.Denied->"denied"
                result==ProviderCallResult.Stale->"stale"
                else->"incomplete_or_protocol"
            }
            if(status in setOf(401,403,429)||result==ProviderCallResult.Denied||result==ProviderCallResult.Stale||calls>=budget||lastReason=="incomplete_or_protocol")stopped=true
            return null
        }
        for(source in rows){
            if(stopped||calls>=budget)break
            val gtin=source.s("gtin");val edition=source.s("edition");val tracks=source.a("tracks").map{it.jsonObject}
            var status="not_returned";var albumId="";var verified=0;var contextual=0
            val batch=take(gateway.filteredIdentityMetadata(AppleMusicWebKind.ALBUM,"upc",listOf(gtin),"br"))
            if(batch==null)status=lastReason
            else if(batch.truncated)status="incomplete_filter"
            else {
                val linked=batch.requestedLinks[gtin].orEmpty().toSet()
                val candidates=batch.rows.filter{it.item.id in linked&&editionItem(source,it.item)&&it.completeArtistIds?.size==source.n("credit_count")}
                if(candidates.size!=1)status=if(candidates.isEmpty()){if(linked.isEmpty())"not_returned" else "edition_metadata_mismatch"}else "multiple_edition_candidates"
                else {
                    val id=candidates.single().item.id;albumId=id
                    val album=take(gateway.album(id,"br"))
                    if(album==null)status=lastReason
                    else if(!editionItem(source,album.identity)||album.possiblyTruncated||album.tracks.size!=tracks.size||album.tracks.any{it.kind!=AppleMusicWebKind.SONG}||album.tracks.map{it.discNumber to it.trackNumber}.distinct().size!=tracks.size)status="tracklist_shape_mismatch"
                    else {
                        val aligned=tracks.mapNotNull{t->album.tracks.singleOrNull{position(t,it)}?.let{t to it}}
                        val evidence=aligned.map{(t,item)->trackEvidence(t,item)}
                        if(aligned.size!=tracks.size||evidence.any{it.endsWith("mismatch")})status="tracklist_evidence_mismatch"
                        else {
                            val native=linkedMapOf<String,AppleMusicWebIdentityRow>()
                            for(ids in aligned.map{it.second.id}.distinct().chunked(12)){
                                if(stopped||calls>=budget)break
                                take(gateway.linkedIdentityMetadata(AppleMusicWebKind.SONG,ids,"br")).orEmpty().forEach{native[it.item.id]=it}
                            }
                            val complete=aligned.all{(t,item)->native[item.id]?.let{it.completeArtistIds?.size==t.n("credit_count")&&trackEvidence(t,it.item.copy(discNumber=item.discNumber,trackNumber=item.trackNumber))==trackEvidence(t,item)}==true}
                            if(!complete)status="incomplete_native_credits"
                            else {
                                status="full_edition_context_candidate"
                                aligned.forEach{(t,item)->
                                    val e=trackEvidence(t,item)
                                    if(e=="unique_isrc_and_edition_context")verified++ else contextual++
                                    trackReceipts+=buildJsonObject{put("edition",edition);put("recording",t.s("mbid"));put("apple_id",item.id);put("status",e)}
                                }
                            }
                        }
                    }
                }
            }
            receipts+=buildJsonObject{put("edition",edition);put("gtin",gtin);put("stratum",source.s("stratum"));put("status",status);if(albumId.isNotEmpty())put("candidate_album_id",albumId);put("tracks_with_unique_isrc_evidence",verified);put("tracks_context_only",contextual)}
        }
        val report=buildJsonObject{
            put("scope","bounded_open_upc_edition_candidate_evidence_only");put("calls",calls);put("stopped",stopped);put("planned_editions",rows.size);put("attempted_editions",receipts.size)
            put("status_counts",JsonObject(receipts.groupingBy{it.s("status")}.eachCount().mapValues{JsonPrimitive(it.value)}))
            put("track_status_counts",JsonObject(trackReceipts.groupingBy{it.s("status")}.eachCount().mapValues{JsonPrimitive(it.value)}))
            put("receipts",JsonArray(receipts));put("track_receipts",JsonArray(trackReceipts))
        }
        File(requireNotNull(System.getenv("ARIA_UPC_EDITION_OUTPUT"))).writeText(report.toString())
    }
}
