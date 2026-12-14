package com.music.aria

import com.music.aria.data.catalog.metadata.AriaIndexReleaseClient
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

class AriaIndexReleaseTransportTest {
    private class Connection(url: URL, val code: Int, val bytes: ByteArray, val redirect: String? = null) :
        HttpURLConnection(url) {
        val headers = mutableMapOf<String, String>()
        override fun setRequestProperty(key: String, value: String) { headers[key] = value }
        override fun getResponseCode(): Int = code
        override fun getContentLengthLong(): Long = bytes.size.toLong()
        override fun getHeaderField(name: String): String? = if (name == "Location") redirect else null
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun connect() {}
    }
    private fun metadata() = """{"draft":false,"prerelease":false,"tag_name":"musicbrainz-2",
        "assets":[{"id":1,"name":"manifest.bin","size":3,"state":"uploaded"},
        {"id":2,"name":"signature.der","size":3,"state":"uploaded"},
        {"id":3,"name":"shard-0.bin","size":3,"state":"uploaded"}]}""".toByteArray()

    @Test fun redirectGetsNoCredentialAndRevocationPreventsMoreRequests() {
        var allowed = true
        val opened = mutableListOf<Connection>()
        val token = "github_pat_" + "A".repeat(80)
        val client = AriaIndexReleaseClient(token, { allowed }, { url ->
            val connection = when {
                url.path.endsWith("/latest") -> Connection(url, 200, metadata())
                url.path.endsWith("/assets/1") -> Connection(url, 302, byteArrayOf(), "https://release-assets.githubusercontent.com/signed")
                else -> Connection(url, 200, byteArrayOf(1,2,3))
            }
            opened += connection
            connection
        }, { 0L })
        val release = requireNotNull(client.latest())
        assertEquals(2L, release.generation)
        assertArrayEquals(byteArrayOf(1,2,3), release.source.open("manifest.bin")?.use { it.readBytes() })
        assertEquals(3, opened.size)
        assertEquals("Bearer $token", opened[0].headers["Authorization"])
        assertEquals("Bearer $token", opened[1].headers["Authorization"])
        assertFalse(opened[2].headers.containsKey("Authorization"))
        allowed = false
        assertNull(release.source.open("signature.der"))
        assertEquals(3, opened.size)
    }

    @Test fun malformedReleaseMetadataNeverCreatesAssetSource() {
        val valid = metadata().toString(Charsets.UTF_8)
        val invalid = listOf(
            valid.replace("\"draft\":false", "\"draft\":\"false\""),
            valid.replace("\"id\":1", "\"id\":\"1\""),
            valid.replace("\"size\":3", "\"size\":0"),
            valid.replace("\"id\":2", "\"id\":1"),
            valid.replace("shard-0.bin", "shard-1.bin"),
            valid.replace("\"state\":\"uploaded\"", "\"state\":\"new\""),
            valid.replace("musicbrainz-2", "musicbrainz-01"),
        )
        for (body in invalid) {
            var calls = 0
            val client = AriaIndexReleaseClient("github_pat_" + "A".repeat(80), { true }, { url ->
                calls++
                Connection(url, 200, body.toByteArray())
            }, { 0L })
            assertNull(body, client.latest())
            assertEquals(1, calls)
        }
    }

    @Test fun unexpectedRedirectIsRejectedWithoutConnecting() {
        val opened = mutableListOf<Connection>()
        val client = AriaIndexReleaseClient("github_pat_" + "A".repeat(80), { true }, { url ->
            val connection = if (url.path.endsWith("/latest")) Connection(url, 200, metadata())
            else Connection(url, 302, byteArrayOf(), "https://example.org/collect")
            opened += connection
            connection
        }, { 0L })
        val release = requireNotNull(client.latest())
        assertNull(release.source.open("manifest.bin"))
        assertEquals(2, opened.size)
    }
}
