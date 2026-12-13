package com.music.aria

import com.music.aria.data.catalog.metadata.isAllowedAriaIndexUri
import com.music.aria.data.catalog.metadata.isValidAriaIndexReaderToken
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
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

    @Test fun deviceCredentialRejectsClassicOrMalformedTokens() {
        assertTrue(isValidAriaIndexReaderToken("github_pat_" + "A".repeat(80)))
        assertFalse(isValidAriaIndexReaderToken("ghp_" + "A".repeat(80)))
        assertFalse(isValidAriaIndexReaderToken("github_pat_short"))
        assertFalse(isValidAriaIndexReaderToken("github_pat_" + "A".repeat(50) + "\n"))
    }
}
