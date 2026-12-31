package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.URI
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** Bounded study only; never writes app caches, publishes identifiers to the index or authorizes playback. */
class AriaIndexCatalogDepthLiveTest {
    private fun gateway(): AppleMusicWebEditorialGateway {
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH,ProviderCapability.CHART_MOST_PLAYED)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(key,true,0)) },
        ))
        return AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport { gate })),gate)
    }
    private fun JsonObject.str(key:String) = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.arr(key:String) = (get(key) as? JsonArray).orEmpty()
    private fun <T> outcome(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>) =
        (result as? ProviderCallResult.Success)?.value?.outcome
    private fun <T> value(result:ProviderCallResult<AppleMusicWebEditorialResult<T>>):T? =
        when(val o=outcome(result)) {
            is AppleMusicWebOutcome.Complete -> o.value
            is AppleMusicWebOutcome.Partial -> o.value
            else -> null
        }
    private fun norm(s:String?)=amsIndexedArtworkName(s).replace(Regex("[^\\p{L}\\p{N}]"),"")
    private fun genreMatch(route:String, tags:List<String>):Boolean {
        val labels=if(route=="rnb") setOf("rnb","randb") else setOf(norm(route))
        return tags.any { norm(it) in labels }
    }
    private fun isrcMatch(e:AmsMbArtworkEvidence,row:AppleMusicWebItem) =
        normalizedRecordingIsrc(row.isrc.orEmpty()) in e.isrcs
    private fun safeUrl(row:AppleMusicWebItem?):String? = runCatching {
        val url=row?.storeUrl ?: return null
        val u=URI(url)
        url.takeIf { u.scheme=="https" && u.host=="music.apple.com" &&
            u.userInfo==null && u.port==-1 && u.path.startsWith("/br/") }
    }.getOrNull()
    private data class MbRead(val status:String,val body:JsonObject?)
    private fun read(mbid:String):MbRead = runCatching {
        val url="https://musicbrainz.org/ws/2/recording/$mbid?fmt=json&inc=isrcs+artist-credits+url-rels+releases"
        val c=URI(url).toURL().openConnection() as HttpsURLConnection
        try {
            c.instanceFollowRedirects=false
            c.connectTimeout=8_000
            c.readTimeout=12_000
            c.setRequestProperty("User-Agent","AriaCatalogDepthStudy/1.0 (https://github.com/jssantogit/Aria)")
            c.setRequestProperty("Accept","application/json")
            val status=c.responseCode
            if(status!=200) return MbRead("http$status",null)
            val bytes=c.inputStream.use { it.readNBytes(2_097_153) }
            if(bytes.size>2_097_152) return MbRead("oversize",null)
            MbRead("http200",Json.parseToJsonElement(String(bytes,Charsets.UTF_8)) as? JsonObject)
        } finally { c.disconnect() }
    }.getOrElse { MbRead("transport_or_decode_error",null) }

    @Test fun compareStratifiedCatalogDepth() = runBlocking {
        assumeTrue(System.getenv("ARIA_CATALOG_DEPTH_VALIDATE")=="1")
        val input=File(requireNotNull(System.getenv("ARIA_CATALOG_DEPTH_SAMPLE")))
        val output=File(requireNotNull(System.getenv("ARIA_CATALOG_DEPTH_OUTPUT"))).apply { mkdirs() }
        val corpus=Json.parseToJsonElement(input.readText()).jsonObject
        require(corpus.str("snapshot")=="20261216-002810")
        val samples=corpus.arr("sample").map { it.jsonObject }
        require(samples.size in 1..204)
        require(samples.map { it.str("sample_id") }.distinct().size==samples.size)
        val gateway=gateway()
        val reports=mutableListOf<JsonObject>()
        val blind=mutableListOf<JsonObject>()
        fun save() {
            File(output,"validation.json").writeText(buildJsonObject {
                put("snapshot",corpus.str("snapshot")!!)
                put("population",corpus["populations"]!!)
                put("samples",JsonArray(reports))
                put("semantic_precision","UNREVIEWED")
            }.toString())
            File(output,"blind-review.json").writeText(JsonArray(blind.sortedBy{it.str("sample_id")}).toString())
        }
        for(sample in samples) {
            val route=requireNotNull(sample.str("route"))
            val tier=requireNotNull(sample.str("tier"))
            val mbid=requireNotNull(sample.str("mbid"))
            val sid=requireNotNull(sample.str("sample_id"))
            require(tier in setOf("A","B","C") && UUID.fromString(mbid).toString()==mbid)
            delay(1250)
            val mbStart=System.nanoTime()
            val mb=read(mbid)
            val mbMs=(System.nanoTime()-mbStart)/1_000_000
            val raw=mb.body?.takeIf { it.str("id")==mbid }
            val evidence=raw?.let { parseAmsMbArtworkEvidence(it.toString(),mbid,"recording") }
            var status="MB_INCONCLUSIVE"
            var searchComplete=false
            var amsMs=0L
            var matched:AppleMusicWebItem?=null
            var labels:List<String> = emptyList()
            if(evidence!=null) {
                val begin=System.nanoTime()
                val search=gateway.search(AppleMusicWebKind.SONG,
                    "${evidence.title} ${evidence.credit}".take(120),"br",limit=25)
                searchComplete=outcome(search) is AppleMusicWebOutcome.Complete
                val textRows=amsIdentityArtworkRows(evidence,value(search)?.items.orEmpty(),AppleMusicWebKind.SONG)
                val exact=textRows.filter { isrcMatch(evidence,it) }
                matched=exact.firstOrNull()
                if(matched!=null) {
                    status="AMS_ISRC_MATCH"
                    labels=exact.flatMap { it.genreNames }.distinct()
                } else {
                    val links=evidence.linkedSongIds.take(2)
                    val direct=links.mapNotNull { id ->
                        value(gateway.songCollections(id,"br"))?.song?.takeIf { it.id==id }
                    }
                    val checked=amsIdentityArtworkRows(evidence,direct,AppleMusicWebKind.SONG)
                    matched=checked.firstOrNull()
                    if(matched!=null) {
                        status=if(isrcMatch(evidence,matched)) "AMS_ISRC_MATCH" else "AMS_EXPLICIT_LINK_MATCH"
                        labels=checked.flatMap { it.genreNames }.distinct()
                    } else if(textRows.isNotEmpty()) {
                        // No exact identifier or direct relation: never count this as proven.
                        status="AMS_METADATA_ONLY"
                    } else {
                        status=if(searchComplete && links.isEmpty()) "AMS_NO_PROOF" else "AMS_INCONCLUSIVE"
                    }
                }
                amsMs=(System.nanoTime()-begin)/1_000_000
            }
            val exactLabel=genreMatch(route,labels)
            reports+=buildJsonObject {
                put("sample_id",sid);put("route",route);put("tier",tier)
                put("identity_status",status);put("mb_http",mb.status);put("search_complete",searchComplete)
                put("mb_ms",mbMs);put("ams_ms",amsMs);put("ams_exact_label",exactLabel)
                put("ams_labels",JsonArray(labels.map { JsonPrimitive(it) }))
            }
            blind+=buildJsonObject {
                put("sample_id",sid);put("route",route)
                put("musicbrainz_url","https://musicbrainz.org/recording/$mbid")
                evidence?.let { put("title",it.title);put("artist",it.credit) }
                safeUrl(matched)?.let { put("ams_url",it) }
                put("verdict","UNREVIEWED");put("independent_source","");put("notes","")
            }
            save()
        }
        assertTrue("Sample accounting mismatch",reports.size==samples.size)
        println("PHASE4 | Route | Tier | Sample | Strong AMS | Metadata only | No proof | Inconclusive | Exact AMS label | Median AMS ms |")
        for((key,rows) in reports.groupBy { it.str("route")!! to it.str("tier")!! }.toSortedMap(compareBy<Pair<String,String>>{it.first}.thenBy{it.second})) {
            fun count(vararg status:String)=rows.count { it.str("identity_status") in status }
            val times=rows.mapNotNull { it.str("ams_ms")?.toLongOrNull() }.filter { it>0 }.sorted()
            val median=if(times.isEmpty()) 0 else times[times.size/2]
            println("PHASE4 | ${key.first} | ${key.second} | ${rows.size} | ${count("AMS_ISRC_MATCH","AMS_EXPLICIT_LINK_MATCH")} | ${count("AMS_METADATA_ONLY")} | ${count("AMS_NO_PROOF")} | ${count("AMS_INCONCLUSIVE","MB_INCONCLUSIVE")} | ${rows.count{it.str("ams_exact_label")=="true"}} | $median |")
        }
        save()
    }
}
