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

/** Off-device V-pop metadata audit; no audio, previews or artwork retrieved. */
class AriaVpopRegionalIdentityLiveTest {
    private fun key(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    private fun JsonObject.str(k: String) = (get(k) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.values(k: String) = (get(k) as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
    private fun JsonObject.flag(k: String) = (get(k) as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonObject.num(k: String) = (get(k) as? JsonPrimitive)?.longOrNull
    private fun sid(s: JsonObject) = s.str("entity") + ":" + s.str("apple_id")
    private fun <T> outcome(r: ProviderCallResult<AppleMusicWebEditorialResult<T>>) =
        (r as? ProviderCallResult.Success)?.value?.outcome
    private fun <T> value(o: AppleMusicWebOutcome<T>?): T? = when (o) {
        is AppleMusicWebOutcome.Complete -> o.value
        is AppleMusicWebOutcome.Partial -> o.value
        else -> null
    }
    private fun label(o: AppleMusicWebOutcome<*>?) = when (o) {
        is AppleMusicWebOutcome.Complete -> "complete"
        is AppleMusicWebOutcome.Partial -> "partial"
        is AppleMusicWebOutcome.Unavailable -> "unavailable"
        else -> "infra_or_denied"
    }
    private fun compactIsrc(s: String?) = s.orEmpty().trim().uppercase(Locale.ROOT)
    private fun item(row: AppleMusicWebItem) = buildJsonObject {
        put("apple_id", row.id); put("storefront", row.storefront)
        put("title", row.title); put("credit", row.artistName.orEmpty())
        row.artistId?.let { put("artist_id", it) }
        row.albumId?.let { put("album_id", it) }
        row.isrc?.let { put("isrc", it) }
        row.durationMillis?.let { put("duration_ms", it) }
        row.releaseDate?.let { put("release_date", it) }
        put("artwork_declared", !row.artworkUrl.isNullOrBlank())
    }
    private fun verdict(s: JsonObject, row: AppleMusicWebItem?, store: String, state: String): String {
        val expectedKind = when (s.str("entity")) {
            "artist" -> AppleMusicWebKind.ARTIST
            "recording" -> AppleMusicWebKind.SONG
            else -> AppleMusicWebKind.ALBUM
        }
        if (row == null) return if (state=="complete") "id_not_returned" else state
        if (row.id != s.str("apple_id") || row.storefront != store || row.kind != expectedKind) return "scope_conflict"
        if (key(row.title) !in s.values("names").map(::key)) return "name_conflict"
        if (expectedKind==AppleMusicWebKind.ARTIST) return "exact_id_and_name"
        val names = s.values("credit_names").map(::key).filter { it.isNotBlank() }
        if (names.isEmpty() || key(row.artistName.orEmpty()) !in names) return "credit_unconfirmed_or_conflict"
        val ids = s.values("credit_apple_ids")
        if (ids.isNotEmpty() && row.artistId != null && row.artistId !in ids) return "artist_id_conflict"
        if (expectedKind==AppleMusicWebKind.ALBUM) return "exact_id_title_credit"
        val expectedIsrc = s.values("isrcs").map(::compactIsrc)
        if (expectedIsrc.isNotEmpty() && compactIsrc(row.isrc) !in expectedIsrc) return "isrc_unconfirmed_or_conflict"
        val duration = s.num("duration_ms")
        val observedDuration = row.durationMillis
        if (duration != null && (observedDuration == null || kotlin.math.abs(duration-observedDuration)>3000L))
            return "duration_unconfirmed_or_conflict"
        return "exact_id_title_credit"
    }

    @Test fun verifyRegionalMetadata() = runBlocking {
        assumeTrue(System.getenv("ARIA_VPOP_REGIONAL") == "1")
        val input = File(requireNotNull(System.getenv("ARIA_VPOP_INPUT")))
        val output = File(requireNotNull(System.getenv("ARIA_VPOP_OUTPUT")))
        val seeds = Json.parseToJsonElement(input.readText()).jsonObject["seeds"]!!.jsonArray.map { it.jsonObject }
        require(seeds.size <= 80 && seeds.map(::sid).distinct().size==seeds.size)
        require(seeds.all { it.str("apple_id").matches(Regex("[1-9][0-9]{0,19}")) })
        val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.CATALOG_SEARCH)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(provider, caps, ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(provider, true, 0)) },
        ))
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission = RateLimitedProviderTransport { gate })), gate)
        val rows = mutableListOf<JsonObject>()
        val discs = mutableListOf<JsonObject>()
        fun save() {
            output.writeText(buildJsonObject {
                put("observations", JsonArray(rows));put("discographies", JsonArray(discs))
            }.toString())
        }
        fun observe(s: JsonObject, store: String, row: AppleMusicWebItem?, state: String) {
            rows += buildJsonObject {
                put("qid",s.str("qid"));put("entity",s.str("entity"));put("apple_id",s.str("apple_id"))
                put("storefront",store);put("status",verdict(s,row,store,state));put("outcome",state)
                row?.let { put("metadata",item(it)) }
            }
            save()
        }
        for (store in listOf("vn","br")) {
            for (kind in listOf("artist","release_group")) {
                for (batch in seeds.filter { it.str("entity")==kind }.chunked(12)) {
                    val ids=batch.map { it.str("apple_id") }
                    val o=if(kind=="artist") outcome(gateway.linkedArtistMetadata(ids,store))
                          else outcome(gateway.linkedAlbumMetadata(ids,store))
                    val available=value(o).orEmpty()
                    for(s in batch) observe(s,store,available.filter { it.id==s.str("apple_id") }.distinct().singleOrNull(),label(o))
                    delay(1400)
                }
            }
            for(s in seeds.filter { it.str("entity")=="recording" }) {
                val o=outcome(gateway.songCollections(s.str("apple_id"),store))
                observe(s,store,value(o)?.song,label(o))
                delay(1400)
            }
        }
        // Only use the recovery storefront when both country lookups had no returned item,
        // never to disguise a conflict or service outage.
        val recover=seeds.filter { s ->
            val pair=rows.filter { sid(it)==sid(s) }
            pair.size==2 && pair.all { it.str("status") in setOf("id_not_returned","unavailable") }
        }
        for (kind in listOf("artist","release_group")) {
            for(batch in recover.filter { it.str("entity")==kind }.chunked(12)) {
                val ids=batch.map { it.str("apple_id") }
                val o=if(kind=="artist") outcome(gateway.linkedArtistMetadata(ids,"us"))
                      else outcome(gateway.linkedAlbumMetadata(ids,"us"))
                val available=value(o).orEmpty()
                for(s in batch) observe(s,"us",available.filter { it.id==s.str("apple_id") }.distinct().singleOrNull(),label(o))
                delay(1400)
            }
        }
        for(s in recover.filter { it.str("entity")=="recording" }) {
            val o=outcome(gateway.songCollections(s.str("apple_id"),"us"))
            observe(s,"us",value(o)?.song,label(o));delay(1400)
        }
        // Bounded editorial expansion, prioritizing Apple-only artists. Keep regional
        // observations separate; no claim all titles inherit the artist genre.
        val artistSeeds=seeds.filter { it.str("entity")=="artist" }
            .sortedWith(compareByDescending<JsonObject> { it.flag("apple_only") }.thenBy { it.str("qid") })
            .filter { s -> rows.any { sid(it)==sid(s) && it.str("status")=="exact_id_and_name" } }
            .take(20)
        for(s in artistSeeds) {
            val matched=rows.filter { sid(it)==sid(s) && it.str("status")=="exact_id_and_name" }
            val store=listOf("vn","br","us").first { candidate -> matched.any { it.str("storefront")==candidate } }
            val o=outcome(gateway.artist(s.str("apple_id"),store,editorialOnly=true))
            val a=value(o)
            val verified=a?.takeIf { verdict(s,it.identity,store,label(o))=="exact_id_and_name" }
            discs+=buildJsonObject {
                put("qid",s.str("qid"));put("apple_id",s.str("apple_id"));put("storefront",store);put("outcome",label(o))
                put("identity_verified",verified!=null)
                val releases=(verified?.albums.orEmpty()+verified?.singlesAndEps.orEmpty()).distinctBy { it.id }
                val tracks=verified?.topSongs.orEmpty().distinctBy { it.id }
                put("released_ids_observed",releases.size);put("top_tracks_observed",tracks.size)
                put("releases",JsonArray(releases.take(30).map(::item)))
                put("top_tracks",JsonArray(tracks.take(10).map(::item)))
            }
            save();delay(1400)
        }
        save()
        println("VPOP_AMS_OBSERVATIONS " + rows.size + " " + rows.groupingBy { it.str("storefront")+":"+it.str("status") }.eachCount())
        assertTrue("regional observation count mismatch", rows.count{it.str("storefront")=="vn"}==seeds.size && rows.count{it.str("storefront")=="br"}==seeds.size)
    }
}
