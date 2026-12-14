package com.music.aria

import com.music.aria.data.catalog.metadata.AriaIndexReleaseClient
import com.music.aria.data.catalog.metadata.isAllowedAriaIndexUri
import com.music.aria.data.catalog.metadata.isValidAriaIndexReaderToken
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URL
import java.net.HttpURLConnection
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import com.music.aria.data.catalog.metadata.MusicBrainzPackedIndex

class AriaIndexReleaseClientTest {
    @Test fun transportAllowsOnlyExactPrivateRepoAndTokenlessAssetRedirects() {
        val api = "https://api.github.com/repos/jssantogit/Aria-Index/releases/"
        assertTrue(isAllowedAriaIndexUri(URI.create(api + "latest"), true))
        assertTrue(isAllowedAriaIndexUri(URI.create(api + "assets/42"), true))
        for (url in listOf(api + "assets/0", api + "latest?x=1",
            api.replace("Aria-Index", "Aria") + "latest",
            "https://api.github.com.evil.example/repos/jssantogit/Aria-Index/releases/latest",
            "https://api.github.com:444/repos/jssantogit/Aria-Index/releases/latest",
            "http://api.github.com/repos/jssantogit/Aria-Index/releases/latest",
            "https://x@api.github.com/repos/jssantogit/Aria-Index/releases/latest")) {
            assertFalse(url, isAllowedAriaIndexUri(URI.create(url), true))
        }
        assertTrue(isAllowedAriaIndexUri(URI.create("https://release-assets.githubusercontent.com/a?sig=x"), false))
        assertFalse(isAllowedAriaIndexUri(URI.create(api + "latest"), false))
        assertFalse(isAllowedAriaIndexUri(URI.create("https://release-assets.githubusercontent.com.evil.example/a"), false))
    }
    @Test fun packedTransportSupportsExpandedBundleAndRejectsMalformedFraming() {
        val count = 294
        val bytes = ByteBuffer.allocate(20 + 3 + 2 + count * 5)
            .put("ARIAMBPK".toByteArray(Charsets.US_ASCII))
            .putShort(1.toShort()).putShort(count.toShort())
            .putInt(3).putInt(2).put(byteArrayOf(1, 2, 3)).put(byteArrayOf(4, 5))
            .apply { repeat(count) { putInt(1); put((it % 127).toByte()) } }.array()
        val source = requireNotNull(MusicBrainzPackedIndex.parse(bytes, count))
        assertArrayEquals(byteArrayOf(1,2,3), source.open("manifest.bin")!!.readBytes())
        assertArrayEquals(byteArrayOf((293 % 127).toByte()), source.open("shard-293.bin")!!.readBytes())
        assertNull(source.open("shard-294.bin"))
        assertNull(MusicBrainzPackedIndex.parse(bytes, count-1))
        assertNull(MusicBrainzPackedIndex.parse(bytes.copyOf(bytes.size-1), count))
        assertNull(MusicBrainzPackedIndex.parse(bytes + byteArrayOf(0), count))
        assertNull(MusicBrainzPackedIndex.parse(bytes.copyOf().apply { this[0]=0 }, count))
        assertEquals(count, MusicBrainzPackedIndex.count("bundle-294.bin"))
        assertNull(MusicBrainzPackedIndex.count("bundle-0294.bin"))
        assertNull(MusicBrainzPackedIndex.count("bundle-8193.bin"))
    }

    private class FakeConnection(
        url: URL,
        private val status: Int,
        private val body: ByteArray = byteArrayOf(),
        private val redirect: String? = null,
    ) : HttpURLConnection(url) {
        private val requestHeaders = mutableMapOf<String,String>()
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun connect() {}
        override fun getResponseCode() = status
        override fun getContentLengthLong() = body.size.toLong()
        override fun getInputStream(): InputStream = ByteArrayInputStream(body)
        override fun getHeaderField(name: String): String? =
            if (name.equals("Location", ignoreCase = true)) redirect else null
        override fun setRequestProperty(key: String, value: String) { requestHeaders[key] = value }
        override fun getRequestProperty(key: String): String? = requestHeaders[key]
    }

    @Test fun packedReleaseClientDownloadsOneAssetAndNeverForwardsTokenToRedirect() {
        val count=2
        val manifest=byteArrayOf(1,2,3)
        val signature=byteArrayOf(4,5)
        val shards=listOf(byteArrayOf(6),byteArrayOf(7))
        val packed=ByteBuffer.allocate(20+manifest.size+signature.size+count*5)
            .put("ARIAMBPK".toByteArray(Charsets.US_ASCII))
            .putShort(1.toShort()).putShort(count.toShort())
            .putInt(manifest.size).putInt(signature.size)
            .put(manifest).put(signature)
            .apply { shards.forEach { putInt(it.size); put(it) } }.array()
        val metadata="""{"draft":false,"prerelease":false,"tag_name":"musicbrainz-1800000000","assets":[{"name":"bundle-2.bin","id":42,"size":${packed.size},"state":"uploaded"}]}"""
        val connections=mutableListOf<FakeConnection>()
        val token="github_pat_"+"A".repeat(80)
        val client=AriaIndexReleaseClient(token,{true},openConnection={ url ->
            val connection=when {
                url.path.endsWith("/latest") -> FakeConnection(url,200,metadata.toByteArray())
                url.path.endsWith("/assets/42") -> FakeConnection(url,302,redirect="https://release-assets.githubusercontent.com/packed.bin?sig=test")
                url.host=="release-assets.githubusercontent.com" -> FakeConnection(url,200,packed)
                else -> throw AssertionError("unexpected release URL: $url")
            }
            connections+=connection
            connection
        })
        val release=requireNotNull(client.latest())
        assertEquals(1_800_000_000L,release.generation)
        assertEquals(count,release.entryCount)
        assertArrayEquals(manifest,release.source.open("manifest.bin")!!.readBytes())
        assertArrayEquals(signature,release.source.open("signature.der")!!.readBytes())
        shards.forEachIndexed { index, bytes ->
            assertArrayEquals(bytes,release.source.open("shard-$index.bin")!!.readBytes())
        }
        assertEquals("one metadata request, one asset request, one tokenless redirect",3,connections.size)
        assertEquals("Bearer $token",connections[0].getRequestProperty("Authorization"))
        assertEquals("Bearer $token",connections[1].getRequestProperty("Authorization"))
        assertNull(connections[2].getRequestProperty("Authorization"))
    }


    @Test fun legacyMultiAssetReleaseRemainsReadableByTheNewClient() {
        val manifest=byteArrayOf(11,12,13)
        val signature=byteArrayOf(14,15)
        val shard=byteArrayOf(16,17)
        val assets=mapOf(1 to manifest,2 to signature,3 to shard)
        val metadata="""{"draft":false,"prerelease":false,"tag_name":"musicbrainz-1800000000","assets":[{"name":"manifest.bin","id":1,"size":${manifest.size},"state":"uploaded"},{"name":"signature.der","id":2,"size":${signature.size},"state":"uploaded"},{"name":"shard-0.bin","id":3,"size":${shard.size},"state":"uploaded"}]}"""
        val connections=mutableListOf<FakeConnection>()
        val token="github_pat_"+"B".repeat(80)
        val client=AriaIndexReleaseClient(token,{true},openConnection={ url ->
            val connection=when {
                url.path.endsWith("/latest") -> FakeConnection(url,200,metadata.toByteArray())
                url.path.contains("/assets/") -> {
                    val id=url.path.substringAfterLast("/").toInt()
                    FakeConnection(url,302,redirect="https://release-assets.githubusercontent.com/$id.bin?sig=legacy")
                }
                url.host=="release-assets.githubusercontent.com" -> {
                    val id=url.path.substringAfterLast("/").removeSuffix(".bin").toInt()
                    FakeConnection(url,200,requireNotNull(assets[id]))
                }
                else -> throw AssertionError("unexpected legacy release URL: $url")
            }
            connections+=connection
            connection
        })
        val release=requireNotNull(client.latest())
        assertEquals(1_800_000_000L,release.generation)
        assertEquals(1,release.entryCount)
        assertArrayEquals(manifest,release.source.open("manifest.bin")!!.readBytes())
        assertArrayEquals(signature,release.source.open("signature.der")!!.readBytes())
        assertArrayEquals(shard,release.source.open("shard-0.bin")!!.readBytes())
        assertNull(release.source.open("shard-1.bin"))
        assertEquals(7,connections.size)
        for (index in listOf(0,1,3,5)) {
            assertEquals("Bearer $token",connections[index].getRequestProperty("Authorization"))
        }
        for (index in listOf(2,4,6)) assertNull(connections[index].getRequestProperty("Authorization"))
    }

    @Test fun deviceCredentialRejectsClassicOrMalformedTokens() {
        assertTrue(isValidAriaIndexReaderToken("github_pat_" + "A".repeat(80)))
        assertFalse(isValidAriaIndexReaderToken("ghp_" + "A".repeat(80)))
        assertFalse(isValidAriaIndexReaderToken("github_pat_short"))
        assertFalse(isValidAriaIndexReaderToken("github_pat_" + "A".repeat(50) + "\n"))
    }
}
