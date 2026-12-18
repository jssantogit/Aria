package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AmsEditorialSmartPlaylistSampleTest {
    private val cap = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private fun policy(enabled: Boolean) = ProviderCapabilityPolicy(
        listOf(ProviderDescriptor(key, setOf(cap), ProviderReadiness.READY)),
        mapOf(cap to listOf(ProviderChoice(key, enabled, 0))),
    )
    private fun gate() = ProviderPolicyGate(policy(true))
    private fun room(id: String, title: String) =
        """{"attributes":{"name":"$title"},"relationships":{"room":{"data":[{"id":"$id","type":"rooms"}]}}}"""
    private fun groupings(): String {
        val children = data(listOf(room("101","Trending Songs"), room("102","Best New Songs"), room("103","Updated Playlists")))
        val tabs = data(listOf("""{"relationships":{"children":$children}}"""))
        return data(listOf("""{"relationships":{"tabs":$tabs}}"""))
    }
    private fun data(rows: List<String>, next: String? = null): String {
        val nextField = next?.let { ""","next":"$it"""" }.orEmpty()
        return """{"data":[${rows.joinToString(",")}]$nextField}"""
    }
    private fun song(id: Int, name: String = "Track $id", url: String? = null): String {
        val urlField = url?.let { ""","url":"$it"""" }.orEmpty()
        return """{"id":"$id","type":"songs","attributes":{"name":"$name","artistName":"Fixture Artist",
            "genreNames":["Fixture Genre"],"durationInMillis":180000$urlField}}"""
    }
    private fun playlist(id: String, rows: List<String>? = null, next: String? = null, type: String = "editorial"): String {
        val tracks = rows?.let { ""","relationships":{"tracks":${data(it, next)}}""" }.orEmpty()
        return """{"id":"$id","type":"playlists","attributes":{"name":"Fixture $id",
            "curatorName":"Apple Music: Fixture","playlistType":"$type"}$tracks}"""
    }
    private fun plain(id: String, name: String = "Fixture") = AppleMusicWebItem(id, AppleMusicWebKind.SONG, "br", name)

    @Test fun `admits one thousand unique native songs from batched varied sources without album opens`() = runBlocking {
        val calls = mutableListOf<String>()
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { capability, path, args ->
            assertEquals(cap, capability)
            calls += path
            when {
                path.endsWith("/groupings") -> groupings()
                path.endsWith("/101/contents") -> data((1..100).map { song(it) })
                path.endsWith("/102/contents") -> data((91..190).map { song(it) })
                path.endsWith("/103/contents") -> data((1..6).map { playlist("pl.fixture$it") })
                path.contains("/playlists/pl.fixture") -> {
                    val index = path.substringAfter("pl.fixture").substringBefore("/").toInt()
                    val row = if (args["offset"] == null) 200 + index * 200 else 300 + index * 200
                    val songs = (row until row + 100).map { song(it) }
                    if (args["offset"] == null)
                        data(listOf(playlist("pl.fixture$index", songs, "$path/tracks?offset=100")))
                    else data(songs)
                }
                path.contains("/playlists/pl.") -> throw AppleMusicWebHttpException(404)
                else -> error("Unexpected acquisition $path")
            }
        })
        val rows = collectAmsEditorialSample(catalog, "br")
        assertEquals(1_190, rows.size)
        assertEquals(rows.size, rows.map { it.scopedId }.distinct().size)
        assertTrue(rows.all { it.storefront == "br" && it.genreNames == listOf("Fixture Genre") })
        assertEquals(6, calls.count { it.substringAfterLast('/').startsWith("pl.fixture") })
        assertEquals(20, calls.size)
        assertFalse(calls.any { it.contains("/albums/") || it.contains("/songs/") || it.endsWith("/playlists") })
    }

    @Test fun `foreign and conflicting songs wrong playlists and sibling cursors never enter a sample`() = runBlocking {
        val calls = mutableListOf<String>()
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { _, path, _ ->
            calls += path
            when {
                path.endsWith("/groupings") -> groupings()
                path.endsWith("/101/contents") -> data(listOf(song(7), song(9), song(15,
                    url = "https://music.apple.com/us/song/wrong/15")))
                path.endsWith("/102/contents") -> data(listOf(song(7, "Conflicting identity"), song(10)))
                path.endsWith("/103/contents") -> data((1..3).map { playlist("pl.fixture$it") })
                path.endsWith("pl.fixture1") -> data(listOf(playlist("pl.fixture2", listOf(song(11)))))
                path.endsWith("pl.fixture2") -> data(listOf(playlist("pl.fixture2", listOf(song(12)),
                    "/v1/catalog/br/playlists/pl.fixture7/tracks?offset=100")))
                path.endsWith("pl.fixture3") -> data(listOf(playlist("pl.fixture3", listOf(song(13)), type = "personal-mix")))
                path.contains("/playlists/pl.") -> throw AppleMusicWebHttpException(404)
                else -> error("Unexpected acquisition $path")
            }
        })
        assertEquals(listOf("9", "10"), collectAmsEditorialSample(catalog, "br").map { it.id })
        assertFalse(calls.any { it.contains("pl.fixture7") })
    }

    @Test fun `rate limited upstream returns only observed partial data and does not continue`() = runBlocking {
        val calls = mutableListOf<String>()
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { _, path, _ ->
            calls += path
            when {
                path.endsWith("/groupings") -> groupings()
                path.endsWith("/101/contents") -> data(listOf(song(7)))
                path.endsWith("/102/contents") -> throw AppleMusicWebHttpException(429)
                else -> error("No further source should run")
            }
        })
        assertEquals(listOf("7"), collectAmsEditorialSample(catalog, "br").map { it.id })
        assertEquals(3, calls.size)
    }

    @Test fun `physical exchange cap counts bootstrap as well as API requests`() = runBlocking {
        var requests = 0
        val exchange = AmsEditorialSampleExchange(AppleMusicWebExchange { _, _, _, _, _ ->
            requests++
            AppleMusicWebHttpResponse(200, "{}")
        })
        repeat(28) { index ->
            val host = if (index < 2) AppleMusicWebHost.MUSIC else AppleMusicWebHost.API
            exchange.get(host, "/fixture", emptyMap(), emptyMap(), 100)
        }
        try {
            exchange.get(AppleMusicWebHost.API, "/fixture", emptyMap(), emptyMap(), 100)
            fail("29th exchange should have failed before dispatch")
        } catch (_: IOException) { }
        assertEquals(28, requests)
    }

    @Test fun `simultaneous callers use one capture and keep it until expiry`() = runBlocking {
        var now = 10L
        val gate = gate()
        val cache = AmsEditorialSampleCache { now }
        var runs = 0
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        suspend fun read() = cache.read("br", { gate }) {
            runs++
            started.complete(Unit)
            finish.await()
            listOf(plain("7"))
        }
        val a = async { read() }
        started.await()
        val b = async { read() }
        finish.complete(Unit)
        assertEquals(a.await(), b.await())
        assertEquals(a.await(), read())
        assertEquals(1, runs)
        now += 600_000
        assertEquals(a.await(), read())
        assertEquals(2, runs)
    }

    @Test fun `revocation cancels acquisition and an invalidated or replaced cache owner cannot reuse it`() = runBlocking {
        var current = gate()
        val cache = AmsEditorialSampleCache { 10L }
        val started = CompletableDeferred<Unit>()
        val acquired = async {
            cache.read("br", { current }) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        current.replace(policy(false))
        assertTrue(acquired.await().isEmpty())
        assertTrue(cache.read("br", { current }) { error("Denied route called") }.isEmpty())
        assertTrue(cache.read("us", { current }) { error("Unsupported storefront called") }.isEmpty())
        current = gate()
        assertEquals("7", cache.read("br", { current }) { listOf(plain("7")) }.single().id)
        current.replace(policy(false))
        current.replace(policy(true))
        assertEquals("8", cache.read("br", { current }) { listOf(plain("8")) }.single().id)
        current = gate()
        assertEquals("9", cache.read("br", { current }) { listOf(plain("9")) }.single().id)
    }
}
