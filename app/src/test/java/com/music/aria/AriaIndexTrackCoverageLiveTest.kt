package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.URI
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** Stratified, signed-MBID experiment. Never publish Labs cache or relax playback proof. */
class AriaIndexTrackCoverageLiveTest {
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

    private val counts = mutableMapOf<String,Int>()
    private fun count(key: String) { counts[key] = (counts[key] ?: 0) + 1 }
    private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.array(key: String) = (get(key) as? JsonArray).orEmpty()
    private fun rows(value: JsonElement?): List<JsonObject> = when (value) {
        is JsonArray -> value.mapNotNull { it as? JsonObject }
        is JsonObject -> if (value["data"] is JsonArray) rows(value["data"]) else listOf(value)
        else -> emptyList()
    }
    private fun read(url:String, source:String): JsonElement? = runCatching {
        val connection = URI(url).toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects=false
            connection.connectTimeout=8_000
            connection.readTimeout=12_000
            connection.setRequestProperty("User-Agent","AriaIndexTrackCoverage/1.0 (https://github.com/jssantogit/Aria)")
            connection.setRequestProperty("Accept","application/json")
            val status = connection.responseCode
            count("$source.http$status")
            if (status != 200) return null
            val bytes=connection.inputStream.use { it.readNBytes(524_289) }
            if (bytes.size > 524_288) return null
            Json.parseToJsonElement(String(bytes, Charsets.UTF_8))
        } finally { connection.disconnect() }
    }.getOrElse { count("$source.error"); null }

    private fun <T> value(result: ProviderCallResult<AppleMusicWebEditorialResult<T>>): T? =
        when (val outcome = (result as? ProviderCallResult.Success)?.value?.outcome) {
            is AppleMusicWebOutcome.Complete -> outcome.value
            is AppleMusicWebOutcome.Partial -> outcome.value
            else -> null
        }

    private fun image(row: AppleMusicWebItem): String? = runCatching {
        val url=safeAppleArtwork(appleMusicWebArtworkUrl(row.artworkUrl)) ?: return null
        val uri=URI(url)
        val host=uri.host ?: return null
        if (uri.scheme!="https" || !(host=="mzstatic.com" || host.endsWith(".mzstatic.com")) || uri.userInfo!=null) return null
        val connection=uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects=false
            connection.connectTimeout=8_000
            connection.readTimeout=8_000
            url.takeIf { connection.responseCode==200 && connection.contentType.orEmpty().startsWith("image/") &&
                connection.inputStream.use { it.readNBytes(16).size==16 } }
        } finally { connection.disconnect() }
    }.getOrNull()

    private fun labsEvidence(value: JsonElement?, candidate: MusicBrainzCompactCandidate, exactTag: String): AmsMbArtworkEvidence? {
        // A redirect, changed artist credit, tag absence or ambiguous response is not proof.
        val r = rows(value).filter { it.str("recording_mbid")==candidate.recordingMbid.toString() }.distinct().singleOrNull()
            ?: return null
        val artists = r.array("artist_credit_mbids").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        if (artists != candidate.orderedArtistMbids.map(UUID::toString)) return null
        if (r.array("tags").none { it is JsonObject && it.str("tag")==exactTag && (it.str("count")?.toIntOrNull() ?: 0)>0 }) return null
        val name=r.str("recording_name")?.takeIf { it.isNotBlank() && it.length<=240 } ?: return null
        val credit=r.str("artist_credit_name")?.takeIf { it.isNotBlank() && it.length<=512 } ?: return null
        val length=r.str("length")?.toLongOrNull()?.takeIf { it>0 } ?: return null
        return AmsMbArtworkEvidence(name,credit,emptySet(),length,setOfNotNull(r.str("release_name")),emptySet())
    }

    private fun labsIds(value: JsonElement?): List<String> {
        val keys=setOf("apple_music_id","apple_music_ids","apple_music_track_id","apple_music_track_ids","apple_track_ids","apple_id","track_id","trackId")
        fun descend(v: JsonElement?): List<String> = when(v) {
            is JsonArray -> v.flatMap(::descend)
            is JsonObject -> v.entries.flatMap { (key,item) ->
                if (key in keys) when(item) {
                    is JsonArray -> item.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    is JsonPrimitive -> listOfNotNull(item.contentOrNull)
                    else -> emptyList()
                } else descend(item)
            }
            else -> emptyList()
        }
        return descend(value).filter { it.matches(Regex("[1-9][0-9]{0,11}")) }.distinct().take(3)
    }

    @Test fun compareExactSignedRecordings() = runBlocking {
        assumeTrue(System.getenv("ARIA_INDEX_TRACK_PILOT")=="1")
        val bundle=File(requireNotNull(System.getenv("AMS_PORTRAIT_BUNDLE")))
        val publicKey=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(
            File(requireNotNull(System.getenv("AMS_PORTRAIT_TRUST_KEY"))).readBytes()))
        val now=System.currentTimeMillis()/1000L
        val age=365L*24*3600
        val manifest=(MusicBrainzCompactManifestVerifier.verify(
            File(bundle,"manifest.bin").readBytes(),File(bundle,"signature.der").readBytes(),
            publicKey,null,now,age,{true}) as MusicBrainzManifestRead.Available).manifest
        val desired=setOf("progressive metal","thrash metal","djent","v-pop","k-pop")
        val samples=linkedMapOf<String,List<MusicBrainzCompactCandidate>>()
        manifest.entries.forEachIndexed { i,entry ->
            val d=entry.descriptor
            if (d.exactTag !in desired || d.exactTag in samples) return@forEachIndexed
            val bytes=File(bundle,"shard-$i.bin").readBytes()
            require(bytes.size==entry.sizeBytes)
            val shard=(MusicBrainzCompactShardReader.read(bytes,d,now,age,{true}) as MusicBrainzCompactShardRead.Available).shard
            samples[d.exactTag]=shard.candidates.sortedByDescending { it.netVotes }.distinctBy { it.orderedArtistMbids.firstOrNull() }.take(8)
        }
        val gateway=gateway()
        val output=File(requireNotNull(System.getenv("ARIA_INDEX_TRACK_OUTPUT"))).apply{mkdirs()}
        fun report() { File(output,"coverage.json").writeText(buildJsonObject { counts.toSortedMap().forEach { (k,v)->put(k,v) } }.toString()) }
        for ((tag,candidates) in samples) for (candidate in candidates) {
            count("sample"); count("sample.$tag")
            val mbid=candidate.recordingMbid.toString()
            delay(500)
            val lab=read("https://labs.api.listenbrainz.org/recording-mbid-lookup/json?recording_mbid=$mbid","lb_metadata")
            val lb=labsEvidence(lab,candidate,tag)
            if (lb!=null) count("lb_metadata.verified")
            delay(1250)
            val raw=read("https://musicbrainz.org/ws/2/recording/$mbid?fmt=json&inc=isrcs+artist-credits+url-rels+tags+releases","mb")
            val mb=(raw as? JsonObject)?.takeIf { row ->
                row.str("id")==mbid && row.array("artist-credit").mapNotNull { c ->
                    (c as? JsonObject)?.get("artist")?.let { (it as? JsonObject)?.str("id") }
                }==candidate.orderedArtistMbids.map(UUID::toString) &&
                    row.array("tags").any { it is JsonObject && it.str("name")==tag && (it.str("count")?.toIntOrNull()?:0)>0 }
            }?.let { parseAmsMbArtworkEvidence(it.toString(),mbid,"recording") }
            if (mb!=null) count("mb_metadata.verified")
            if (mb!=null && lb!=null) count("both_metadata.verified")
            val metadata=mb ?: lb
            if (metadata==null) { report(); continue }
            count("metadata.union")
            val search=value(gateway.search(AppleMusicWebKind.SONG,"${metadata.title} ${metadata.credit}".take(120),"br",limit=25))?.items.orEmpty()
            val baseline=amsIdentityArtworkRows(metadata,search,AppleMusicWebKind.SONG).firstNotNullOfOrNull(::image)
            if (baseline!=null) count("ams_text.verified_artwork")
            val linked=mb?.linkedSongIds.orEmpty().take(3).mapNotNull { id -> value(gateway.songCollections(id,"br"))?.song?.takeIf { it.id==id } }
            val direct=amsIdentityArtworkRows(metadata,linked,AppleMusicWebKind.SONG).firstNotNullOfOrNull(::image)
            if (direct!=null) { count("mb_link.verified_artwork"); if (baseline==null) count("mb_link.incremental") }
            delay(500)
            val suggested=labsIds(read("https://labs.api.listenbrainz.org/apple-music-id-from-mbid/json?recording_mbid=$mbid","labs_id"))
            if (suggested.isNotEmpty()) count("labs_id.nominated")
            val labRows=suggested.mapNotNull { id -> value(gateway.songCollections(id,"br"))?.song?.takeIf { it.id==id } }
            val matched=amsIdentityArtworkRows(metadata,labRows,AppleMusicWebKind.SONG).firstNotNullOfOrNull(::image)
            if (matched!=null) { count("labs_id.verified_artwork"); if (baseline==null && direct==null) count("labs_id.incremental") }
            report()
        }
        report()
        assertTrue("No signed genre recordings found",samples.values.any { it.isNotEmpty() })
    }
}
