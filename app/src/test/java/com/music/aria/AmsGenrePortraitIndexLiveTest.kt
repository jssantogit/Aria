package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.*
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

class AmsGenrePortraitIndexLiveTest {
    private fun session(): Pair<AppleMusicWebNativeCatalogSession,AppleMusicWebEditorialGateway> {
        assumeTrue(System.getenv("AMS_PORTRAIT_INDEX_LIVE") == "1")
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CHART_MOST_PLAYED,ProviderCapability.CATALOG_SEARCH)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(key,true,0)) },
        ))
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission=RateLimitedProviderTransport { gate })),gate)
        return AppleMusicWebNativeCatalogSession({gate}) { gateway } to gateway
    }

    private fun imageExists(url: String): Boolean = runCatching {
        val uri = URI(url)
        if (uri.scheme != "https" || uri.userInfo != null ||
            !(uri.host == "mzstatic.com" || uri.host.endsWith(".mzstatic.com"))) return false
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.responseCode == 200 && connection.contentType.orEmpty().startsWith("image/") &&
                connection.inputStream.use { it.readNBytes(16).size == 16 }
        } finally { connection.disconnect() }
    }.getOrDefault(false)

    private suspend fun artistName(id: UUID): String? {
        delay(1_250) // Respect the public MB rate cap; never query MB in parallel here.
        return runCatching {
            val connection = URI("https://musicbrainz.org/ws/2/artist/$id?fmt=json").toURL()
                .openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8_000
                connection.readTimeout = 8_000
                connection.setRequestProperty("User-Agent", "AriaIndexPortraitBuild/1.0 (https://github.com/jssantogit/Aria)")
                if (connection.responseCode != 200) null
                else parseAmsIndexArtistName(connection.inputStream.use {
                    String(it.readNBytes(262_144), Charsets.UTF_8)
                }, id.toString())
            } finally { connection.disconnect() }
        }.getOrNull()
    }

    private data class WikidataArtist(val mbid: UUID, val appleId: String, val name: String)
    private fun normalizeName(s: String) = Normalizer.normalize(s.trim(),Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("\\s+")," ")
    private fun wikidataRows(query: String): List<WikidataArtist> = runCatching {
        val endpoint = "https://query.wikidata.org/sparql?format=json&query=" +
            URLEncoder.encode(query,Charsets.UTF_8.name())
        val connection = URI(endpoint).toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.setRequestProperty("User-Agent","AriaIndexPortraitBuild/1.1 (https://github.com/jssantogit/Aria)")
            connection.setRequestProperty("Accept","application/sparql-results+json")
            if (connection.responseCode != 200) return emptyList()
            val bytes = connection.inputStream.use { it.readNBytes(512_001) }
            if (bytes.size > 512_000) return emptyList()
            val bindings = Json.parseToJsonElement(String(bytes,Charsets.UTF_8)).jsonObject
                .get("results")?.jsonObject?.get("bindings")?.jsonArray.orEmpty()
            bindings.mapNotNull { node ->
                fun field(name: String) = node.jsonObject[name]?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull
                val id = runCatching { UUID.fromString(field("mbid")) }.getOrNull() ?: return@mapNotNull null
                val apple = field("apple")?.takeIf { it.matches(Regex("[1-9][0-9]{0,11}")) } ?: return@mapNotNull null
                val name = field("label")?.takeIf { it.isNotBlank() && it.length <= 240 && it.none(Char::isISOControl) }
                    ?: return@mapNotNull null
                WikidataArtist(id,apple,name)
            }.distinct().groupBy { it.mbid }.values.mapNotNull { rows -> rows.singleOrNull() }
        } finally { connection.disconnect() }
    }.getOrDefault(emptyList())

    private suspend fun indexArtistCrosswalk(ids: List<UUID>): Map<UUID,WikidataArtist> {
        val results = mutableMapOf<UUID,WikidataArtist>()
        for (batch in ids.distinct().chunked(30)) {
            delay(1000)
            val values = batch.joinToString(" ") { "\"$it\"" }
            val query = "SELECT DISTINCT ?mbid ?apple ?label WHERE { VALUES ?mbid { $values } " +
                "?artist wdt:P434 ?mbid; wdt:P2850 ?apple; rdfs:label ?label. FILTER(LANG(?label)=\"en\") }"
            wikidataRows(query).filter { it.mbid in batch }.forEach { results[it.mbid] = it }
        }
        return results
    }

    private suspend fun wikidataGenreArtists(genreMbid: UUID): List<WikidataArtist> {
        delay(1000)
        val query = "SELECT DISTINCT ?mbid ?apple ?label WHERE { " +
            "?genre wdt:P8052 \"$genreMbid\". ?artist wdt:P136 ?genre; wdt:P434 ?mbid; " +
            "wdt:P2850 ?apple; rdfs:label ?label. FILTER(LANG(?label)=\"en\") } LIMIT 16"
        return wikidataRows(query)
    }

    private suspend fun verifiedWikidataPortrait(gateway: AppleMusicWebEditorialGateway, candidates: List<WikidataArtist>): String? {
        // Only exact MB/Wikidata membership provides nominations. Actual artwork is from AMS BR.
        for (batch in candidates.distinct().take(12).chunked(12)) {
            val ids = batch.map { it.appleId }.distinct()
            val result = gateway.linkedArtistMetadata(ids,"br")
            val rows = ((result as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
            for (candidate in batch) {
                val artist = rows.filter { it.id == candidate.appleId && it.storefront == "br" &&
                    it.kind == AppleMusicWebKind.ARTIST && normalizeName(it.title) == normalizeName(candidate.name) }
                    .distinct().singleOrNull() ?: continue
                val url = safeAppleArtwork(appleMusicWebArtworkUrl(artist.artworkUrl)) ?: continue
                if (imageExists(url)) return url
            }
        }
        return null
    }

    @Test fun indexContainsArtistPortraitsOnly() = runBlocking {
        assumeTrue(System.getenv("AMS_PORTRAIT_INDEX_LIVE") == "1")
        val bundle = File(requireNotNull(System.getenv("AMS_PORTRAIT_BUNDLE")))
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(
            File(requireNotNull(System.getenv("AMS_PORTRAIT_TRUST_KEY"))).readBytes()))
        val now = System.currentTimeMillis() / 1000L
        val maxAge = 365L * 24 * 3600
        val manifest = (MusicBrainzCompactManifestVerifier.verify(
            File(bundle,"manifest.bin").readBytes(), File(bundle,"signature.der").readBytes(),
            publicKey, null, now, maxAge, { true }
        ) as MusicBrainzManifestRead.Available).manifest
        val byTag = mutableMapOf<String, List<UUID>>()
        val genreIds = mutableMapOf<String,UUID>()
        manifest.entries.forEachIndexed { i, entry ->
            val d = entry.descriptor
            genreIds[d.exactTag] = d.genreMbid
            val bytes = File(bundle,"shard-$i.bin").readBytes()
            require(bytes.size == entry.sizeBytes)
            val shard = (MusicBrainzCompactShardReader.read(bytes,d,now,maxAge,{ true })
                as MusicBrainzCompactShardRead.Available).shard
            val ranked = shard.candidates.sortedByDescending { it.netVotes }
                .mapNotNull { it.orderedArtistMbids.singleOrNull() }.distinct()
            byTag[d.exactTag] = (byTag[d.exactTag].orEmpty() + ranked).distinct().take(8)
        }
        val categories = (canonicalAllExploreGenres + byTag.keys.sorted().map { CanonicalExploreGenre(it,it) })
            .distinctBy { it.tag }
        val (catalog,gateway) = session()
        val names = mutableMapOf<UUID, String>()
        val output = File(requireNotNull(System.getenv("AMS_PORTRAIT_OUTPUT"))).apply { mkdirs() }
        val baseline = System.getenv("AMS_PORTRAIT_BASELINE")?.let { File(it) }?.takeIf { it.isFile }
            ?.let { parseAmsGenrePortraitIndex(it.readText()) }.orEmpty()
        val pending = categories.filterNot { it.tag in baseline }
        val crosswalk = indexArtistCrosswalk(pending.flatMap { byTag[it.tag].orEmpty() })
        val counts = mutableMapOf("baseline" to categories.count { it.tag in baseline })
        fun count(source: String) { counts[source] = (counts[source] ?: 0) + 1 }
        val rows = categories.mapNotNull { category -> baseline[category.tag]?.let { "${category.tag}\t$it" } }.toMutableList()
        val missing = mutableListOf<String>()
        for (category in pending) {
            var source = "existing_resolver"
            val found = withTimeoutOrNull(70_000L) {
                val linked = verifiedWikidataPortrait(gateway,byTag[category.tag].orEmpty().mapNotNull(crosswalk::get))
                if (linked != null) { source = "wikidata_signed_artist"; return@withTimeoutOrNull linked }
                genreIds[category.tag]?.let { id ->
                    verifiedWikidataPortrait(gateway,wikidataGenreArtists(id))?.let {
                        source = "wikidata_exact_genre"; return@withTimeoutOrNull it
                    }
                }
                suspend fun nominated(name: String): String? {
                    val value = (catalog.namedArtistArtwork(name,category) as? ProviderCallResult.Success)?.value
                    return value?.takeIf(::imageExists)
                }
                for (name in amsGenrePortraitNominations(category.tag)) {
                    nominated(name)?.let { return@withTimeoutOrNull it }
                }
                val direct = (catalog.genreArtwork(category,listOf(AppleMusicWebKind.ARTIST))
                    as? ProviderCallResult.Success)?.value
                if (direct?.portrait == true && imageExists(direct.url)) return@withTimeoutOrNull direct.url
                for (id in byTag[category.tag].orEmpty().take(5)) {
                    val name = names[id] ?: artistName(id)?.also { names[id] = it } ?: continue
                    nominated(name)?.let { return@withTimeoutOrNull it }
                }
                val fallback = (catalog.genreArtwork(category,listOf(AppleMusicWebKind.ALBUM,AppleMusicWebKind.SONG))
                    as? ProviderCallResult.Success)?.value
                fallback?.takeIf { it.portrait && imageExists(it.url) }?.url
            }
            if (found != null) { rows += "${category.tag}\t$found"; count(source) } else missing += category.tag
            // Persist incremental results so an interrupted run still exposes coverage.
            File(output,"ams-genre-portraits.tsv").writeText(rows.joinToString("\n",postfix="\n"))
            File(output,"coverage.txt").writeText("Resolved: ${rows.size}/${categories.size}\nSources: $counts\nMissing so far:\n" + missing.joinToString("\n"))
        }
        File(output,"ams-genre-portraits.tsv").writeText(rows.joinToString("\n",postfix="\n"))
        File(output,"coverage.txt").writeText("Resolved: ${rows.size}/${categories.size}\nSources: $counts\nMissing:\n" + missing.joinToString("\n"))
        assertTrue("No artist portraits generated",rows.isNotEmpty())
        assertEquals(rows.size,parseAmsGenrePortraitIndex(rows.joinToString("\n")).size)
    }

    @Test fun conflictingOrUnsafeEntriesAreRejected() {
        val a = "https://is1-ssl.mzstatic.com/image/thumb/a/400x400bb.jpg"
        val b = "https://is1-ssl.mzstatic.com/image/thumb/b/400x400bb.jpg"
        assertEquals(mapOf("jazz" to a), parseAmsGenrePortraitIndex(
            "jazz\t$a\nmetal\t$a\nmetal\t$b\nfolk\thttp://example.com/a.jpg"))
    }
}
