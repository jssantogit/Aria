package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Fixed public corpus, observational rather than a fabricated quality gate.
 * No secrets, raw responses, track titles or recording IDs are retained; only fixed genre labels and aggregate counts. */
class LastFmGenreLiveObservationTest {
    private class CountedTransport : LastFmPublicTagTransport {
        private val upstream = KtorLastFmPublicTagTransport()
        var requests = 0
        var rawRows: Int? = null
        var rowsWithMbid: Int? = null
        var status: Int? = null
        override suspend fun topTags(apiKey: String): LastFmPublicTagResponse =
            error("Unexpected taxonomy request")
        override suspend fun topTracks(apiKey: String, tag: String): LastFmPublicTagResponse {
            requests++
            status = null
            rawRows = null
            rowsWithMbid = null
            val response = upstream.topTracks(apiKey, tag)
            status = response.status
            if (response.status == 200) runCatching {
                val root = Json.parseToJsonElement(response.body).jsonObject
                val rows = (root["tracks"] ?: root["toptracks"])?.jsonObject
                    ?.get("track")?.jsonArray
                if (rows == null) {
                    rawRows = 0
                    rowsWithMbid = 0
                    return@runCatching
                }
                rawRows = rows.size
                rowsWithMbid = rows.count {
                    it.jsonObject["mbid"]?.jsonPrimitive?.contentOrNull
                        ?.matches(Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) == true
                }
            }
            return response
        }
    }

    @Test fun observePublicTagCoverageAgainstEditorialMembership() = runBlocking {
        assumeTrue("Dedicated live job only", System.getenv("ARIA_LASTFM_LIVE") == "1")
        val dir = File(System.getenv("ARIA_LASTFM_METRICS_DIR") ?: "build/lastfm-live")
        check(dir.exists() || dir.mkdirs())
        val key = System.getenv("ARIA_LASTFM_API_KEY").orEmpty()
        if (!isOfficialLastFmPublicConfiguration("", key)) {
            File(dir, "configuration.json").writeText("""{"status":"not_configured","source_payloads_retained":false}""")
            println("LASTFM_LIVE|status=not_configured")
            return@runBlocking
        }
        val lf = BuiltInProviderKeys.LASTFM
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val community = ProviderCapability.COMMUNITY_DISCOVERY
        val editorial = ProviderCapability.EDITORIAL_DISCOGRAPHY
        val identity = ProviderCapability.IDENTITY
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(lf, setOf(community), ProviderReadiness.READY),
                ProviderDescriptor(mb, setOf(editorial, identity), ProviderReadiness.READY)),
            mapOf(community to listOf(ProviderChoice(lf, true, 0)),
                editorial to listOf(ProviderChoice(mb, true, 0)),
                identity to listOf(ProviderChoice(mb, true, 0))),
        ))
        val transport = CountedTransport()
        val reader = AuthorizedLastFmPublicGenreReader(LastFmPublicGenreReader(transport),
            gate = { gate }, endpoint = { "" }, apiKey = { key },
            nowMillis = { System.nanoTime() / 1_000_000L })
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(admission = { gate }),
            capability = editorial)
        val tags = listOf("indie pop", "alternative rock", "trap", "house", "neo soul",
            "jazz fusion", "death metal", "black metal", "baroque", "indie folk",
            "dark ambient", "post-punk")
        for ((index, tag) in tags.withIndex()) {
            val before = transport.requests
            val result = withTimeoutOrNull(30_000L) { reader.readTopTracks(tag) }
            val status = when (result) {
                is LastFmGenreTrackRead.Success -> "success"
                LastFmGenreTrackRead.Denied -> "denied"
                LastFmGenreTrackRead.RateLimited -> "rate_limited"
                LastFmGenreTrackRead.Unavailable -> "unavailable"
                null -> "timeout"
            }
            val hints = (result as? LastFmGenreTrackRead.Success)?.hints.orEmpty()
            val response = if (hints.isNotEmpty()) withTimeoutOrNull(35_000L) {
                try {
                    source.searchRecordingsForTag(tag, 40)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            } else null
            val hits = (response as? MusicBrainzCatalogSearchResult.Success)?.page?.items.orEmpty()
            val rows = admittedMusicBrainzGenreDiscoveryProofs(hits.filter(::isCuratedMusicBrainzRecording).map {
                CanonicalCatalogSearchRow(it.musicBrainzId, CanonicalSearchKind.RECORDING,
                    it.title, it.artistDisplay, artworkUri = null)
            })
            // Exercise the production read boundary, not a manually trusted
            // snapshot. The same live response must be reused from the cache
            // without another public request.
            val snapshot = if (rows.isNotEmpty() && hints.isNotEmpty()) {
                val admitted = readLastFmGenreDiscovery(reader, tag, tag, mb, gate = { gate }) { rows }
                assertNotNull("Verified editorial membership must reuse the current live response", admitted)
                assertTrue(requireNotNull(admitted).isCurrent())
                assertEquals(hints, admitted.hints)
                admitted
            } else null
            val selected = selectMusicBrainzGenreDiscovery(tag, tag, snapshot, rows, true)
            val reads = transport.requests - before
            assertTrue(reads in 0..1)
            assertTrue(selected.all { it in rows })
            assertTrue(selected.all { row -> hints.any { it.recordingMbid == row.musicBrainzId } })
            assertTrue(selected.size <= 24)
            assertTrue(selectMusicBrainzGenreDiscovery(tag, tag, snapshot, rows, false).isEmpty())
            val report = buildJsonObject {
                put("schema", 1)
                put("scenario", index + 1)
                put("tag", tag)
                put("status", status)
                put("http_status", if (reads == 1) transport.status?.let(::JsonPrimitive) ?: JsonNull else JsonNull)
                put("raw_rows", if (reads == 1 && transport.status == 200) transport.rawRows?.let(::JsonPrimitive) ?: JsonNull else JsonPrimitive(0))
                put("rows_with_mbid", if (reads == 1 && transport.status == 200) transport.rowsWithMbid?.let(::JsonPrimitive) ?: JsonNull else JsonPrimitive(0))
                put("accepted_hints", hints.size)
                put("editorial_status", when {
                    hints.isEmpty() -> "not_requested"
                    response is MusicBrainzCatalogSearchResult.Success -> "success"
                    else -> "unavailable_or_timeout"
                })
                put("editorial_raw", hits.size)
                put("editorial_verified", rows.size)
                put("mbid_intersection", rows.count { row -> hints.any { it.recordingMbid == row.musicBrainzId } })
                put("selected", selected.size)
                put("requests", reads)
                put("source_payloads_retained", false)
            }
            File(dir, "scenario_${index + 1}.json").writeText(report.toString())
            println("LASTFM_LIVE|case=${index + 1}|status=$status|hints=${hints.size}|verified=${rows.size}|selected=${selected.size}")
        }
    }
}
