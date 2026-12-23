package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.catalog.metadata.safeAppleArtwork
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.Assert.assertTrue
import java.io.File
import java.net.URI
import java.text.Normalizer
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/** Compare independently nominated IDs against actual AMS metadata and CDN.
 * Do not emit crosswalk rows or make them playback authority. */
class AriaGenreSourceComparisonLiveTest {
    private fun gateway(): AppleMusicWebEditorialGateway {
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CHART_MOST_PLAYED,ProviderCapability.CATALOG_SEARCH)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(key,true,0)) },
        ))
        return AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport { gate })),gate)
    }

    private fun <T> value(result: ProviderCallResult<AppleMusicWebEditorialResult<T>>): T? =
        when(val outcome=(result as? ProviderCallResult.Success)?.value?.outcome) {
            is AppleMusicWebOutcome.Complete -> outcome.value
            is AppleMusicWebOutcome.Partial -> outcome.value
            else -> null
        }

    private fun key(value: String?) = Normalizer.normalize(value.orEmpty().trim(),Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("\\s+")," ")

    private fun imageExists(row: AppleMusicWebItem): Boolean = runCatching {
        val url = safeAppleArtwork(appleMusicWebArtworkUrl(row.artworkUrl)) ?: return false
        val uri = URI(url)
        val host = uri.host ?: return false
        if (uri.scheme != "https" || !(host == "mzstatic.com" || host.endsWith(".mzstatic.com")) || uri.userInfo != null) return false
        val conn = uri.toURL().openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects=false
            conn.connectTimeout=8_000
            conn.readTimeout=8_000
            conn.responseCode == 200 && conn.contentType.orEmpty().startsWith("image/") &&
                conn.inputStream.use { it.readNBytes(16).size == 16 }
        } finally { conn.disconnect() }
    }.getOrDefault(false)

    @Test fun compareLiveSources() = runBlocking {
        val output = System.getenv("ARIA_GENRE_PROBE_OUT")
        assumeTrue(output != null)
        val file = File(requireNotNull(output),"nominations.json")
        val nominations = Json.parseToJsonElement(file.readText()).jsonArray.map { it.jsonObject }
        val gateway = gateway()
        val checked = mutableMapOf<String,MutableSet<String>>()
        val accepted = mutableMapOf<String,MutableSet<String>>()
        val rejected = mutableMapOf<String,Int>()
        val imageMemo = mutableMapOf<String,Boolean>()
        fun write() {
            val result = (checked.keys + accepted.keys).associateWith { source ->
                buildJsonObject {
                    put("entities",checked[source]?.size ?: 0)
                    put("verified_artwork",accepted[source]?.size ?: 0)
                    put("rejected_candidates",rejected[source] ?: 0)
                }
            }
            File(output,"ams-validation.json").writeText(JsonObject(result).toString())
        }
        for (nomination in nominations) {
            fun field(name: String) = nomination[name]?.jsonPrimitive?.contentOrNull.orEmpty()
            val source = field("source")
            val id = field("id")
            val mbid = field("mbid")
            val title = field("title")
            val artist = field("artist")
            val isrc = field("isrc")
            val duration = field("duration").toLongOrNull() ?: 0L
            val kind = when(field("kind")) {
                "song" -> AppleMusicWebKind.SONG
                "album" -> AppleMusicWebKind.ALBUM
                "artist" -> AppleMusicWebKind.ARTIST
                else -> continue
            }
            val identity = "${kind.name}:$mbid"
            checked.getOrPut(source) { mutableSetOf() }.add(identity)
            val candidates = if (source == "baseline") {
                value(gateway.search(kind,"$title $artist".take(120),"br",limit=25))?.items.orEmpty()
            } else when (kind) {
                AppleMusicWebKind.SONG -> listOfNotNull(value(gateway.songCollections(id,"br"))?.song)
                AppleMusicWebKind.ALBUM -> value(gateway.linkedAlbumMetadata(listOf(id),"br")).orEmpty()
                AppleMusicWebKind.ARTIST -> value(gateway.linkedArtistMetadata(listOf(id),"br")).orEmpty()
                else -> emptyList()
            }
            val matching = candidates.filter { row ->
                row.kind == kind && row.storefront == "br" && (source == "baseline" || row.id == id) &&
                    key(row.title) == key(title) && (kind == AppleMusicWebKind.ARTIST || key(row.artistName) == key(artist)) &&
                    (kind != AppleMusicWebKind.SONG || (
                        (isrc.isBlank() || row.isrc.equals(isrc,true)) &&
                        (duration <= 0 || row.durationMillis?.let { kotlin.math.abs(it-duration) <= 3000 } == true)
                    ))
            }
            if (matching.any { row -> imageMemo.getOrPut(row.scopedId) { imageExists(row) } })
                accepted.getOrPut(source) { mutableSetOf() }.add(identity)
            else rejected[source] = (rejected[source] ?: 0) + 1
            write()
        }
        write()
        assertTrue("No sample identity could be evaluated",checked.isNotEmpty())
    }
}
