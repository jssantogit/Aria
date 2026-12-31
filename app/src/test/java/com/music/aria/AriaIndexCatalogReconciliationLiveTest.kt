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
import java.util.UUID

/** Phase 6 study only: MB evidence is pre-resolved; AMS lookups stay in the test harness. */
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
    private fun JsonObject.long(key: String) = (get(key) as? JsonPrimitive)?.longOrNull
    private fun <T> outcome(result: ProviderCallResult<AppleMusicWebEditorialResult<T>>) =
        (result as? ProviderCallResult.Success)?.value?.outcome
    private fun resultLabel(result: ProviderCallResult<*>): String = when (result) {
        is ProviderCallResult.Success<*> -> when ((result.value as? AppleMusicWebEditorialResult<*>)?.outcome) {
            is AppleMusicWebOutcome.Complete<*> -> "complete"
            is AppleMusicWebOutcome.Partial<*> -> "partial"
            is AppleMusicWebOutcome.Unavailable -> "unavailable"
            else -> "success"
        }
        is ProviderCallResult.Failed -> {
            val cause = result.cause
            if (cause is AppleMusicWebHttpException) "failed:http_${cause.status}"
            else "failed:${cause.javaClass.simpleName}"
        }
        ProviderCallResult.Denied -> "denied"
        ProviderCallResult.Stale -> "stale"
    }
    private suspend fun pace() = delay(1_200L)

    private suspend fun <T> retryCall(
        block: suspend () -> ProviderCallResult<AppleMusicWebEditorialResult<T>>,
    ): Pair<ProviderCallResult<AppleMusicWebEditorialResult<T>>, String> {
        pace()
        var last = block()
        var label = resultLabel(last)
        var attempt = 0
        while (outcome(last) !is AppleMusicWebOutcome.Complete && attempt < 4) {
            attempt += 1
            val status = ((last as? ProviderCallResult.Failed)?.cause as? AppleMusicWebHttpException)?.status
            // A 429 means the study is over quota. Short retries prolong the block.
            val wait = when (status) {
                403, 429 -> 90_000L * attempt
                500, 502, 503, 504 -> 8_000L * attempt
                else -> 2_000L * attempt
            }
            delay(wait + (0..1_000).random())
            last = block()
            label = resultLabel(last)
        }
        return last to label
    }
    private fun <T> value(result: ProviderCallResult<AppleMusicWebEditorialResult<T>>): T? =
        when (val o = outcome(result)) {
            is AppleMusicWebOutcome.Complete -> o.value
            is AppleMusicWebOutcome.Partial -> o.value
            else -> null
        }

    private fun primaryCredit(credit: String) =
        credit.split(Regex("(?i)\\s+(?:feat\\.?|ft\\.?|featuring)\\s+"), limit = 2).first().trim()

    private fun queries(title: String, credit: String, isrcs: List<String>): List<String> {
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
        put("storefront", row.storefront)
        put("genre_names", JsonArray(row.genreNames.map { JsonPrimitive(it) }))
        put("source", source)
    }

    private suspend fun lookupSong(gateway: AppleMusicWebEditorialGateway, id: String, storefront: String): AppleMusicWebItem? {
        repeat(3) { attempt ->
            pace()
            val song = runCatching { value(gateway.songCollections(id, storefront))?.song?.takeIf { it.id == id } }.getOrNull()
            if (song != null) return song
            if (attempt < 2) delay(30_000L * (attempt + 1))
        }
        return null
    }

    @Test fun reconcileStratifiedCatalogDepth() = runBlocking {
        assumeTrue(System.getenv("ARIA_CATALOG_DEPTH_VALIDATE") == "1")
        val input = File(requireNotNull(System.getenv("ARIA_CATALOG_DEPTH_SAMPLE")))
        val evidenceFile = File(requireNotNull(System.getenv("ARIA_CATALOG_DEPTH_MB_EVIDENCE")))
        val output = File(requireNotNull(System.getenv("ARIA_CATALOG_DEPTH_OUTPUT"))).apply { mkdirs() }
        val corpus = Json.parseToJsonElement(input.readText()).jsonObject
        val mb = Json.parseToJsonElement(evidenceFile.readText()).jsonObject
        require(corpus.str("snapshot") == "20261216-002810")
        val samples = corpus.arr("sample").map { it.jsonObject }
        require(samples.size in 1..204)
        val resolved = mb["resolved"]!!.jsonObject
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
            val evidence = resolved[mbid]?.jsonObject
            var searchComplete = false
            var amsMs = 0L
            val candidates = mutableListOf<JsonObject>()
            val linkedRows = mutableListOf<JsonObject>()
            val usedQueries = mutableListOf<String>()
            val queryOutcomes = mutableListOf<String>()
            val linkNotes = mutableListOf<String>()
            if (evidence != null) {
                val title = requireNotNull(evidence.str("title"))
                val credit = requireNotNull(evidence.str("credit"))
                val isrcs = evidence.arr("isrcs").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                val linked = evidence.arr("linked_songs").map { it.jsonObject }
                val begin = System.nanoTime()
                searchComplete = true
                val mbIsrcs = isrcs.mapNotNull { normalizedRecordingIsrc(it) }.toSet()
                var brHasIsrc = false
                for (query in queries(title, credit, isrcs)) {
                    val (extra, label) = retryCall {
                        gateway.search(AppleMusicWebKind.SONG, query, "br", limit = 25)
                    }
                    if (outcome(extra) !is AppleMusicWebOutcome.Complete) searchComplete = false
                    usedQueries += query
                    queryOutcomes += label
                    candidates += value(extra)?.items.orEmpty().map { candidate(it, "search") }
                    brHasIsrc = mbIsrcs.isNotEmpty() && candidates.any {
                        normalizedRecordingIsrc(it.str("isrc").orEmpty()) in mbIsrcs
                    }
                    // Exact ISRC is already strong proof; further title queries only spend quota.
                    if (brHasIsrc || !searchComplete) break
                }
                // Extra storefronts are recovery only. A foreign lookup failure must not
                // erase a finished BR search, and it must not start while BR is incomplete.
                if (searchComplete && !brHasIsrc) {
                    val extraStores = if (route == "v-pop") listOf("vn", "us") else listOf("us")
                    val followed = mutableSetOf<String>()
                    for (storefront in extraStores) {
                        for (query in queries(title, credit, isrcs).take(2)) {
                            val (extra, label) = retryCall {
                                gateway.search(AppleMusicWebKind.SONG, query, storefront, limit = 10)
                            }
                            usedQueries += "$storefront:$query"
                            queryOutcomes += label
                            val hits = value(extra)?.items.orEmpty()
                            candidates += hits.map { candidate(it, "search-$storefront") }
                            if (mbIsrcs.isEmpty()) continue
                            for (hit in hits) {
                                val isrc = normalizedRecordingIsrc(hit.isrc.orEmpty()) ?: continue
                                if (isrc !in mbIsrcs || !followed.add(isrc)) continue
                                val (byIsrc, isrcLabel) = retryCall {
                                    gateway.search(AppleMusicWebKind.SONG, isrc, "br", limit = 10)
                                }
                                if (outcome(byIsrc) !is AppleMusicWebOutcome.Complete) searchComplete = false
                                usedQueries += "br:$isrc"
                                queryOutcomes += isrcLabel
                                candidates += value(byIsrc)?.items.orEmpty().map { candidate(it, "isrc-br") }
                            }
                        }
                    }
                }
                for (link in linked.take(4)) {
                    val id = link.str("id") ?: continue
                    val origin = link.str("storefront") ?: "br"
                    val br = lookupSong(gateway, id, "br")
                    if (br != null) {
                        linkedRows += candidate(br, "link-br")
                        linkNotes += "br:$id"
                        continue
                    }
                    val foreign = if (origin != "br") lookupSong(gateway, id, origin) else null
                        ?: lookupSong(gateway, id, "us")
                    if (foreign != null) {
                        linkNotes += "foreign:${foreign.storefront}:$id"
                        val isrc = normalizedRecordingIsrc(foreign.isrc.orEmpty())
                        if (isrc != null) {
                            val (byIsrc, label) = retryCall {
                                gateway.search(AppleMusicWebKind.SONG, isrc, "br", limit = 25)
                            }
                            if (outcome(byIsrc) !is AppleMusicWebOutcome.Complete) searchComplete = false
                            usedQueries += isrc
                            queryOutcomes += label
                            val hits = value(byIsrc)?.items.orEmpty()
                            candidates += hits.map { candidate(it, "isrc-fallback") }
                            hits.filter { normalizedRecordingIsrc(it.isrc.orEmpty()) == isrc }
                                .forEach { linkedRows += candidate(it, "link-isrc") }
                        }
                    } else {
                        linkNotes += "unresolved:$origin:$id"
                    }
                }
                amsMs = (System.nanoTime() - begin) / 1_000_000
            }
            reports += buildJsonObject {
                put("sample_id", sid)
                put("route", route)
                put("tier", tier)
                put("mbid", mbid)
                put("baseline_status", sample.str("baseline_status") ?: "")
                put("mb_http", evidence?.str("mb_http") ?: "missing")
                put("mb_retries", evidence?.long("mb_retries") ?: 0)
                put("mb_source", evidence?.str("source") ?: "")
                put("search_complete", searchComplete)
                put("ams_ms", amsMs)
                evidence?.let {
                    put("title", it.str("title").orEmpty())
                    put("credit", it.str("credit").orEmpty())
                    put("isrcs", it["isrcs"] ?: JsonArray(emptyList()))
                    it.long("duration_ms")?.let { ms -> put("duration_ms", ms) }
                    put("release_titles", it["release_titles"] ?: JsonArray(emptyList()))
                    put("linked_song_ids", JsonArray(it.arr("linked_song_ids").mapNotNull { id ->
                        (id as? JsonPrimitive)?.contentOrNull?.let(::JsonPrimitive)
                    }))
                }
                put("queries", JsonArray(usedQueries.map { JsonPrimitive(it) }))
                put("query_outcomes", JsonArray(queryOutcomes.map { JsonPrimitive(it) }))
                put("link_notes", JsonArray(linkNotes.map { JsonPrimitive(it) }))
                put("candidates", JsonArray(candidates.distinctBy { it.str("id") }))
                put("linked_rows", JsonArray(linkedRows.distinctBy { it.str("id") }))
            }
            save()
            if (!searchComplete) delay(120_000L)
        }
        assertTrue("Sample accounting mismatch", reports.size == samples.size)
        val incomplete = reports.count { it["search_complete"]?.jsonPrimitive?.booleanOrNull != true }
        save()
        assertTrue("AMS BR search incomplete for $incomplete samples", incomplete == 0)
    }
}
