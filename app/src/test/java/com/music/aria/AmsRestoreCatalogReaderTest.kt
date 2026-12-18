package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import java.net.ConnectException
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AmsRestoreCatalogReaderTest {
    private val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val search = ProviderCapability.CATALOG_SEARCH
    private val editorial = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private fun policy(searchOn: Boolean = true, editorialOn: Boolean = true) = ProviderCapabilityPolicy(
        listOf(ProviderDescriptor(key, setOf(search, editorial), ProviderReadiness.READY)),
        mapOf(
            search to listOf(ProviderChoice(key, searchOn, 0)),
            editorial to listOf(ProviderChoice(key, editorialOn, 0)),
        ),
    )
    private fun response(body: String, status: Int = 200) = AppleMusicWebHttpResponse(status, body)
    private fun fixtureExchange(
        calls: MutableList<String>,
        api: suspend (String, Map<String, String>) -> AppleMusicWebHttpResponse,
    ) = AppleMusicWebExchange { host, path, args, _, _ ->
        calls += path
        if (host == AppleMusicWebHost.API) api(path, args)
        else if (path == "/us/404")
            response("""<script src="/assets/index~fixture.js"></script>""", 404)
        else {
            assertEquals("/assets/index~fixture.js", path)
            val body = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("""{"iss":"AMPWebPlay","exp":9999999999}""".toByteArray())
            response("eyJhbGciOiJub25lIn0.$body.abcdefghijklmnopqrstuvwxyz")
        }
    }
    private suspend fun <T> read(
        current: () -> Boolean = { true },
        gate: () -> ProviderPolicyGate?,
        exchange: AppleMusicWebExchange,
        block: suspend (AmsRestoreCatalogReader) -> T,
    ): T? = withAmsRestoreCatalogReader(current, gate, exchange, AppleMusicWebRateLimiter(0), 32, block)

    @Test fun `only first album search and exact first album detail are sent`() = runBlocking {
        val gate = ProviderPolicyGate(policy())
        val calls = mutableListOf<String>()
        val transport = fixtureExchange(calls) { path, args ->
            when (path) {
                "/v1/catalog/br/search" -> {
                    assertEquals(mapOf("term" to "Fixture Artist Fixture Album", "types" to "albums", "limit" to "12"), args)
                    response("""{"results":{"albums":{"data":[{"id":"19","type":"albums","attributes":{"name":"Fixture Album","artistName":"Fixture Artist"}}],
                        "next":"/v1/catalog/br/search?term=Fixture+Artist+Fixture+Album&offset=12"}}}""")
                }
                "/v1/catalog/br/albums/19" -> {
                    assertTrue(args["include"].orEmpty().startsWith("tracks"))
                    response(albumJson())
                }
                else -> error("Unexpected route $path")
            }
        }
        val result = read(gate = { gate }, exchange = transport) { reader ->
            val page = requireNotNull(reader.search("Fixture Artist Fixture Album"))
            assertEquals("19", page.items.single().id)
            assertTrue(page.hasMore)
            assertNull(page.nextCursor)
            val album = requireNotNull(reader.album("19"))
            assertEquals(listOf("20"), album.tracks.map { it.id })
            album.identity.scopedId
        }
        assertEquals("apple_music_web:br:album:19", result)
        assertEquals(listOf("/us/404", "/assets/index~fixture.js", "/v1/catalog/br/search", "/v1/catalog/br/albums/19"), calls)
    }

    @Test fun `bootstrap and catalog share 500 ms physical dispatch pacing`() = runBlocking {
        val gate = ProviderPolicyGate(policy())
        var clock = 10_000L
        val starts = mutableListOf<Long>()
        val sample = fixtureExchange(mutableListOf()) { path, _ ->
            if (path.endsWith("/search")) response("""{"results":{"albums":{"data":[]}}}""")
            else response(albumJson())
        }
        val timed = AppleMusicWebExchange { host, path, params, headers, maxBytes ->
            starts += clock
            sample.get(host, path, params, headers, maxBytes)
        }
        val limiter = AppleMusicWebRateLimiter(500, clockMs = { clock }, sleep = { clock += it })
        withAmsRestoreCatalogReader({ true }, { gate }, timed, limiter, 8) { reader ->
            reader.search("Fixture Artist Fixture Album")
            reader.album("19")
        }
        assertEquals(listOf(10_000L, 10_500L, 11_000L, 11_500L), starts)
    }

    @Test fun `bad album pages and invalid search items fail closed without paging`() = runBlocking {
        val gate = ProviderPolicyGate(policy())
        val calls = mutableListOf<String>()
        var body = albumJson()
        val exchange = fixtureExchange(calls) { path, _ ->
            when (path) {
                "/v1/catalog/br/search" -> response("""{"results":{"albums":{"data":[{"id":"20","type":"songs","attributes":{"name":"Fixture"}}]}}}""")
                "/v1/catalog/br/albums/19" -> response(body)
                else -> error("Unexpected continuation $path")
            }
        }
        read(gate = { gate }, exchange = exchange) { reader ->
            assertNull(reader.search("Fixture"))
            assertNull(reader.search("x".repeat(121)))
            assertNull(reader.album("019"))
            body = albumJson(next = "/v1/catalog/br/albums/19/tracks?offset=1")
            assertNull(reader.album("19"))
            body = albumJson(count = "null")
            assertNull(reader.album("19"))
            body = albumJson(count = "2", songs = listOf(20, 20))
            assertNull(reader.album("19"))
            body = albumJson(albumId = "93")
            assertNull(reader.album("19"))
            body = albumJson(songUrl = "https://music.apple.com/us/album/fixture/19?i=20")
            assertNull(reader.album("19"))
            body = "not json"
            assertNull(reader.album("19"))
        }
        assertEquals(9, calls.size)
        Unit
    }

    @Test fun `local rejection and terminal network conditions differ without leaking details`() = runBlocking {
        val gate = ProviderPolicyGate(policy())
        val calls = mutableListOf<String>()
        var status = 404
        val exchange = fixtureExchange(calls) { _, _ ->
            if (status == 0) throw ConnectException("private synthetic exception data")
            response("""{"private":"fixture"}""", status)
        }
        read(gate = { gate }, exchange = exchange) { assertNull(it.search("Fixture artist album")) }
        for ((code, expected) in listOf(401 to AmsRestoreCatalogStopReason.UNAVAILABLE,
            403 to AmsRestoreCatalogStopReason.UNAVAILABLE, 429 to AmsRestoreCatalogStopReason.RATE_LIMITED,
            0 to AmsRestoreCatalogStopReason.OFFLINE)) {
            status = code
            val e = runCatching { read(gate = { gate }, exchange = exchange) { it.search("Fixture artist album") } }.exceptionOrNull()
            assertEquals(expected, (e as AmsRestoreCatalogStopped).reason)
            assertFalse(e.toString().contains("Fixture") || e.toString().contains("private"))
            assertNull(e.cause)
        }
    }

    @Test fun `a terminal stop is sticky even when the caller catches the exception`() = runBlocking {
        val gate = ProviderPolicyGate(policy())
        val calls = mutableListOf<String>()
        val exchange = fixtureExchange(calls) { _, _ -> response("{}", 429) }
        read(gate = { gate }, exchange = exchange) { reader ->
            repeat(2) {
                val e = runCatching { reader.search("Fixture") }.exceptionOrNull() as AmsRestoreCatalogStopped
                assertEquals(AmsRestoreCatalogStopReason.RATE_LIMITED, e.reason)
            }
        }
        assertEquals(3, calls.size)
    }

    @Test fun `bootstrap retries and a token refresh consume the same physical allowance as content`() = runBlocking {
        val gate = ProviderPolicyGate(policy())
        val calls = mutableListOf<String>()
        var issued = 0
        val exchange = fixtureExchange(calls) { _, _ ->
            issued++
            when (issued) {
                1 -> response("{}", 401)
                2 -> response("{}", 503)
                else -> response("""{"results":{}}""")
            }
        }
        val ex = runCatching {
            read(gate = { gate }, exchange = exchange) { reader -> repeat(40) { reader.search("Fixture") } }
        }.exceptionOrNull()
        assertEquals(AmsRestoreCatalogStopReason.REQUEST_LIMIT, (ex as AmsRestoreCatalogStopped).reason)
        assertEquals(32, calls.size)
        assertEquals(2, calls.count { it == "/us/404" })
        assertEquals(2, calls.count { it == "/assets/index~fixture.js" })
    }

    @Test fun `either missing capability prevents bootstrap and revoking the other capability cancels an in flight search`() = runBlocking {
        val gate = ProviderPolicyGate(policy(editorialOn = false))
        val calls = mutableListOf<String>()
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val exchange = fixtureExchange(calls) { _, _ ->
            entered.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        assertNull(read(gate = { gate }, exchange = exchange) { it.search("Fixture") })
        assertTrue(calls.isEmpty())
        gate.replace(policy())
        assertNull(read(current = { false }, gate = { gate }, exchange = exchange) { it.search("Fixture") })
        assertTrue(calls.isEmpty())
        val child = async {
            runCatching { read(gate = { gate }, exchange = exchange) { it.search("Fixture") } }.exceptionOrNull()
        }
        entered.await()
        gate.replace(policy(editorialOn = false))
        assertEquals(AmsRestoreCatalogStopReason.REVOKED, (child.await() as AmsRestoreCatalogStopped).reason)
        assertTrue(cancelled.isCompleted)
        assertEquals(3, calls.size)
    }

    @Test fun `caller cancellation is not converted into a catalog error`() = runBlocking {
        val gate = ProviderPolicyGate(policy())
        val calls = mutableListOf<String>()
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val exchange = fixtureExchange(calls) { _, _ ->
            entered.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        val child = async { read(gate = { gate }, exchange = exchange) { it.search("Fixture") } }
        entered.await()
        child.cancelAndJoin()
        assertTrue(child.isCancelled && cancelled.isCompleted)
    }

    private fun albumJson(
        albumId: String = "19", count: String = "1", songs: List<Int> = listOf(20),
        next: String? = null, songUrl: String? = null,
    ): String {
        val url = songUrl?.let { ""","url":"$it"""" }.orEmpty()
        val rows = songs.joinToString(",") { id ->
            """{"id":"$id","type":"songs","attributes":{"name":"Fixture Song","trackNumber":1,"discNumber":1$url}}"""
        }
        val cursor = next?.let { ""","next":"$it"""" }.orEmpty()
        return """{"data":[{"id":"$albumId","type":"albums","attributes":{"name":"Fixture Album","trackCount":$count},
           "relationships":{"tracks":{"data":[$rows]$cursor}}}]}"""
    }
}
