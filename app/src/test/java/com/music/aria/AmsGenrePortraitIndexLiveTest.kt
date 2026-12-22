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
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

class AmsGenrePortraitIndexLiveTest {
    private fun session(): AppleMusicWebNativeCatalogSession {
        assumeTrue(System.getenv("AMS_PORTRAIT_INDEX_LIVE") == "1")
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CHART_MOST_PLAYED,ProviderCapability.CATALOG_SEARCH)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(key,true,0)) },
        ))
        return AppleMusicWebNativeCatalogSession({gate}) { owner ->
            AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
                admission=RateLimitedProviderTransport { gate })),owner)
        }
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
        manifest.entries.forEachIndexed { i, entry ->
            val d = entry.descriptor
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
        val catalog = session()
        val names = mutableMapOf<UUID, String>()
        val output = File(requireNotNull(System.getenv("AMS_PORTRAIT_OUTPUT"))).apply { mkdirs() }
        val rows = mutableListOf<String>()
        val missing = mutableListOf<String>()
        for (category in categories) {
            val found = withTimeoutOrNull(45_000L) {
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
            if (found != null) rows += "${category.tag}\t$found" else missing += category.tag
            // Persist incremental results so an interrupted run still exposes coverage.
            File(output,"ams-genre-portraits.tsv").writeText(rows.joinToString("\n",postfix="\n"))
            File(output,"coverage.txt").writeText("Resolved: ${rows.size}/${categories.size}\nMissing so far:\n" + missing.joinToString("\n"))
        }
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
