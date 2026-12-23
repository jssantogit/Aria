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

/** Phase 5 study only: retry MB, collect AMS candidates, keep production proof unchanged. */
class AriaIndexCatalogReconciliationLiveTest {
    private fun gateway(): AppleMusicWebEditorialGateway {
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.CATALOG_SEARCH, ProviderCapability.CHART_MOST_PLAYED)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key, caps, ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(key, true, 0)) },
        ))
        return AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission = RateLimitedProviderTransport { gate })), gate)
    }

    private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.arr(key: String) = (get(key) as? JsonArray).orEmpty()
    private fun <T> outcome(result: ProviderCallResult<AppleMusicWebEditorialResult<T>>) =
        (result as? ProviderCallResult.Success)?.value?.outcome
    private fun <T> value(result: ProviderCallResult<AppleMusicWebEditorialResult<T>>): T? =
        when (val o = outcome(result)) {
            is AppleMusicWebOutcome.Complete -> o.value
            is AppleMusicWebOutcome.Partial -> o.value
            else -> null
        }

    private fun isrcMatch(e: AmsMbArtworkEvidence, row: AppleMusicWebItem) =
        normalizedRecordingIsrc(row.isrc.orEmpty()) in e.isrcs

    private data class MbRead(val status: String, val body: JsonObject?, val retries: Int)

    private fun readOnce(mbid: String): Pair<String, JsonObject?> = runCatching {
        val url = "https://musicbrainz.org/ws/2/recording/$mbid?fmt=json&inc=isrcs+artist-credits+url-rels+releases"
        val c = URI(url).toURL().openConnection() as HttpsURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 8_000
            c.readTimeout = 12_000
            c.setRequestProperty("User-Agent", "AriaCatalogDepthStudy/1.0 (https://github.com/jssantogit/Aria)")
            c.setRequestProperty("Accept", "application/json")
            val status = c.responseCode
            if (status != 200) return "http$status" to null
            val bytes = c.inputStream.use { it.readNBytes(2_097_153) }
            if (bytes.size > 2_097_152) return "oversize" to null
            "http200" to (Json.parseToJsonElement(String(bytes, Charsets.UTF_8)) as? JsonObject)
        } finally {
            c.disconnect()
        }
    }.getOrElse { "transport_or_decode_error" to null }

    private suspend fun read(mbid: String): MbRead {
        var retries = 0
        var last = readOnce(mbid)
        while (retries < 4 && last.first in setOf("http429", "http500", "http502", "http503", "http504", "transport_or_decode_error")) {
            retries += 1
            delay(2_000L * retries)
            last = readOnce(mbid)
        }
        return MbRead(last.first, last.second, retries)
    }

    private fun primaryCredit(credit: String) =
        credit.split(Regex("(?i)\\s+(?:feat\\.?|ft\\.?|featuring)\\s+"), limit = 2).first().trim()

    private fun queries(title: String, credit: String, isrcs: Set<String>): List<String> {
        val primary = primaryCredit(credit)
        return listOf("$title $credit", "$title $primary", title)
            .plus(isrcs.take(2))
            .map { it.trim().take(120) }
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun candidate(row: AppleMusicWebItem, source: String) = buildJsonObject {
        put("id", row.id)
        put("title", row.title)
        put("artist", row.artistName.orEmpty())
        put("isrc", row.isrc.orEmpty())
        row.durationMillis?.let { put("duration_ms", it) }
        put("album", row.albumName.orEmpty())
        put("store_url", row.storeUrl.orEmpty())
        put("genre_names", JsonArray(row.genreNames.map { JsonPrimitive(it) }))
        put("source", source)
    }

    @Test fun reconcileStratifiedCatalogDepth() = runBlocking {
        assumeTrue(System.getenv("ARIA_CATALOG_DEPTH_VALIDATE") == "1")
        val input = File(requireNotNull(System.getenv("ARIA_CATALOG_DEPTH_SAMPLE")))
        val output = File(requireNotNull(System.getenv("ARIA_CATALOG_DEPTH_OUTPUT"))).apply { mkdirs() }
        val corpus = Json.parseToJsonElement(input.readText()).jsonObject
        require(corpus.str("snapshot") == "20261216-002810")
        val samples = corpus.arr("sample").map { it.jsonObject }
        require(samples.size in 1..204)
        val gateway = gateway()
        val reports = mutableListOf<JsonObject>()
        fun save() {
            File(output, "live-evidence.json").writeText(buildJsonObject {
                put("snapshot", corpus.str("snapshot")!!)
                put("samples", JsonArray(reports))
            }.toString())
        }
        for (sample in samples) {
            val route = requireNotNull(sample.str("route"))
            val tier = requireNotNull(sample.str("tier"))
            val mbid = requireNotNull(sample.str("mbid"))
            val sid = requireNotNull(sample.str("sample_id"))
            require(tier in setOf("A", "B", "C") && UUID.fromString(mbid).toString() == mbid)
            delay(1250)
            val mbStart = System.nanoTime()
            val mb = read(mbid)
            val mbMs = (System.nanoTime() - mbStart) / 1_000_000
            val raw = mb.body?.takeIf { it.str("id") == mbid }
            val evidence = raw?.let { parseAmsMbArtworkEvidence(it.toString(), mbid, "recording") }
            var baseline = "MB_INCONCLUSIVE"
            var searchComplete = false
            var amsMs = 0L
            val candidates = mutableListOf<JsonObject>()
            val linkedRows = mutableListOf<JsonObject>()
            val usedQueries = mutableListOf<String>()
            if (evidence != null) {
                val begin = System.nanoTime()
                val firstQuery = "${evidence.title} ${evidence.credit}".take(120)
                val search = gateway.search(AppleMusicWebKind.SONG, firstQuery, "br", limit = 25)
                searchComplete = outcome(search) is AppleMusicWebOutcome.Complete
                usedQueries += firstQuery
                val firstItems = value(search)?.items.orEmpty()
                candidates += firstItems.map { candidate(it, "search") }
                val textRows = amsIdentityArtworkRows(evidence, firstItems, AppleMusicWebKind.SONG)
                val exact = textRows.filter { isrcMatch(evidence, it) }
                var matched = exact.firstOrNull()
                if (matched != null) {
                    baseline = "AMS_ISRC_MATCH"
                } else {
                    val links = evidence.linkedSongIds.take(4)
                    val direct = links.mapNotNull { id ->
                        value(gateway.songCollections(id, "br"))?.song?.takeIf { it.id == id }
                    }
                    linkedRows += direct.map { candidate(it, "link") }
                    val checked = amsIdentityArtworkRows(evidence, direct, AppleMusicWebKind.SONG)
                    matched = checked.firstOrNull()
                    if (matched != null) {
                        baseline = if (isrcMatch(evidence, matched)) "AMS_ISRC_MATCH" else "AMS_EXPLICIT_LINK_MATCH"
                    } else if (textRows.isNotEmpty()) {
                        baseline = "AMS_METADATA_ONLY"
                    } else {
                        baseline = if (searchComplete && evidence.linkedSongIds.isEmpty()) "AMS_NO_PROOF" else "AMS_INCONCLUSIVE"
                    }
                }
                if (baseline !in setOf("AMS_ISRC_MATCH", "AMS_EXPLICIT_LINK_MATCH")) {
                    for (query in queries(evidence.title, evidence.credit, evidence.isrcs).drop(1)) {
                        val extra = gateway.search(AppleMusicWebKind.SONG, query, "br", limit = 25)
                        if (outcome(extra) !is AppleMusicWebOutcome.Complete) searchComplete = false
                        usedQueries += query
                        candidates += value(extra)?.items.orEmpty().map { candidate(it, "search") }
                    }
                }
                amsMs = (System.nanoTime() - begin) / 1_000_000
            }
            reports += buildJsonObject {
                put("sample_id", sid)
                put("route", route)
                put("tier", tier)
                put("mbid", mbid)
                put("baseline_status", baseline)
                put("mb_http", mb.status)
                put("mb_retries", mb.retries)
                put("search_complete", searchComplete)
                put("mb_ms", mbMs)
                put("ams_ms", amsMs)
                evidence?.let {
                    put("title", it.title)
                    put("credit", it.credit)
                    put("isrcs", JsonArray(it.isrcs.map { code -> JsonPrimitive(code) }))
                    it.durationMs?.let { ms -> put("duration_ms", ms) }
                    put("release_titles", JsonArray(it.releaseTitles.map { title -> JsonPrimitive(title) }))
                    put("linked_song_ids", JsonArray(it.linkedSongIds.map { id -> JsonPrimitive(id) }))
                }
                put("queries", JsonArray(usedQueries.map { JsonPrimitive(it) }))
                put("candidates", JsonArray(candidates.distinctBy { it.str("id") }))
                put("linked_rows", JsonArray(linkedRows.distinctBy { it.str("id") }))
            }
            save()
        }
        assertTrue("Sample accounting mismatch", reports.size == samples.size)
        save()
    }
}
