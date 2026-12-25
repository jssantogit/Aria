package com.music.aria
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.text.Normalizer
import java.util.Locale

/** Individually observed factual source candidates; only metadata, no preview/artwork/media. */
class AriaRegionalExternalEvidenceLiveTest {
    private fun key(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    private fun JsonObject.str(k:String)=get(k)?.jsonPrimitive?.contentOrNull.orEmpty()
    private fun JsonObject.values(k:String)=(get(k) as? JsonArray).orEmpty().map{it.jsonPrimitive.content}
    @Test fun observeExactTrackAndAlbumLinkage()= runBlocking {
        assumeTrue(System.getenv("ARIA_EXTERNAL_EVIDENCE")=="1")
        val seeds=Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_EXTERNAL_INPUT"))).readText()).jsonObject["seeds"]!!.jsonArray.map{it.jsonObject}
        require(seeds.size<=20 && seeds.map{it.str("apple_id")}.distinct().size==seeds.size)
        val output=File(requireNotNull(System.getenv("ARIA_EXTERNAL_OUTPUT")))
        val provider=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(provider,caps,ProviderReadiness.READY)),
            caps.associateWith{listOf(ProviderChoice(provider,true,0))}))
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{gate})),gate)
        val rows=mutableListOf<JsonObject>()
        fun persist(){output.writeText(buildJsonObject{put("observations",JsonArray(rows))}.toString())}
        suspend fun observe(seed:JsonObject,store:String){
            val id=seed.str("apple_id");require(id.matches(Regex("[1-9][0-9]{0,19}")))
            val outcome=(gateway.songCollections(id,store) as? ProviderCallResult.Success)?.value?.outcome
            val value=when(outcome){is AppleMusicWebOutcome.Complete->outcome.value;is AppleMusicWebOutcome.Partial->outcome.value;else->null}
            val row=value?.song
            val status=when{
                row==null->if(outcome is AppleMusicWebOutcome.Unavailable)"unavailable" else "infra_or_denied"
                row.id!=id || row.storefront!=store || row.kind!=AppleMusicWebKind.SONG->"scope_conflict"
                key(row.title) !in seed.values("names").map(::key)->"name_conflict"
                key(row.artistName.orEmpty()) !in seed.values("credit_names").map(::key)->"credit_conflict"
                else->"exact_id_title_credit"
            }
            rows+=buildJsonObject{
                put("qid",seed.str("qid"));put("entity","recording");put("apple_id",id);put("storefront",store);put("status",status)
                if(row!=null && value!=null)put("metadata",buildJsonObject{
                    put("apple_id",row.id);put("storefront",row.storefront);put("title",row.title);put("credit",row.artistName.orEmpty())
                    row.artistId?.let{put("artist_id",it)};row.albumId?.let{put("album_id",it)}
                    put("album_ids",JsonArray(value.albumIds.map{JsonPrimitive(it)}))
                    put("album_relationship_partial",value.hasMore)
                    row.isrc?.let{put("isrc",it)};row.durationMillis?.let{put("duration_ms",it)}
                    put("genre_names",JsonArray(row.genreNames.map{JsonPrimitive(it)}))
                })
            }
            persist();delay(1400)
        }
        for(store in listOf("vn","br")) for(seed in seeds)observe(seed,store)
        for(seed in seeds){
            val pair=rows.filter{it.str("apple_id")==seed.str("apple_id")}
            if(pair.size==2 && pair.all{it.str("status")=="unavailable"})observe(seed,"us")
        }
        assertTrue(rows.count{it.str("storefront")=="br"}==seeds.size && rows.count{it.str("storefront")=="vn"}==seeds.size)
        persist()
        println("EXTERNAL_EVIDENCE_OBS "+rows.groupingBy{it.str("storefront")+":"+it.str("status")}.eachCount())
    }
}
