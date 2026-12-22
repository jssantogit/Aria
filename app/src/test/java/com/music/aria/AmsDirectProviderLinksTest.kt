package com.music.aria

import com.music.aria.ui.parseAmsMbArtworkEvidence
import org.junit.Assert.*
import org.junit.Test

class AmsDirectProviderLinksTest {
    private val mbid = "12345678-1234-1234-1234-123456789abc"
    private fun relation(url: String, type: String="streaming", ended: Boolean=false) =
        """{"type":"$type","target-type":"url","ended":$ended,"url":{"resource":"$url"}}"""
    private fun evidence(type: String, vararg links: String) = parseAmsMbArtworkEvidence(
        """{"id":"$mbid","title":"Song","artist-credit":[{"name":"Artist"}],"relations":[${links.joinToString(",")}]}""",
        mbid,type,
    )!!

    @Test fun recordingUsesOnlyExplicitSongRelationships() {
        val data = evidence("recording",
            relation("https://music.apple.com/us/album/example/100?i=200"),
            relation("https://music.apple.com/br/song/example/300"),
            relation("https://music.apple.com/br/album/example/100"),
            relation("https://music.apple.com.evil.test/br/song/example/400"),
            relation("https://music.apple.com/br/album/example/100?i=500&i=600"),
            relation("https://music.apple.com/br/song/example/700","other"),
            relation("https://music.apple.com/br/song/example/800",ended=true))
        assertEquals(listOf("200","300"),data.linkedSongIds)
        assertTrue(data.linkedAlbumIds.isEmpty())
    }
    @Test fun onlyAnExactReleaseCanNominateAlbumIds() {
        val valid = relation("https://music.apple.com/br/album/example/100")
        val recording = relation("https://music.apple.com/br/album/example/100?i=200")
        assertEquals(listOf("100"),evidence("release",valid,recording).linkedAlbumIds)
        assertTrue(evidence("release-group",valid).linkedAlbumIds.isEmpty())
        assertTrue(evidence("recording",valid).linkedAlbumIds.isEmpty())
        assertTrue(evidence("release",relation("https://music.apple.com/br/album/example/100",ended=true)).linkedAlbumIds.isEmpty())
    }
}
