package com.music.aria.download

import com.music.aria.data.catalog.RecordingEntity
import org.junit.Assert.*
import org.junit.Test

class A4AcquiredProviderIdentityTest {
    private val mbid="11111111-1111-4111-8111-111111111111"
    private val artist="22222222-2222-4222-8222-222222222222"
    private val release="33333333-3333-4333-8333-333333333333"
    private val local=RecordingEntity("local","Song","Artist",180000)
    private val raw="""{"id":"$mbid","title":"Song","video":false,"length":180100,
        "artist-credit":[{"name":"Artist","artist":{"id":"$artist"},"joinphrase":""}],
        "isrcs":["USABC2412345"],
        "releases":[{"id":"$release","title":"Album","status":"Official"}]}"""

    @Test fun exactNativeAudioAndStrongTagsAreRequired() {
        val anchor=acquiredRecordingAnchor(raw,mbid,local,"USABC2412345","Album")!!
        assertEquals(mbid,anchor.musicBrainzId)
        assertEquals(listOf(artist),anchor.musicBrainzArtistIds)
        assertEquals(listOf(release),anchor.releaseCandidates)
        assertEquals("USABC2412345",anchor.isrc)
        assertNull(acquiredRecordingAnchor(raw,mbid,local,"GBABC2412345","Album"))
        assertNull(acquiredRecordingAnchor(raw.replace("false","true"),mbid,local,null,"Album"))
        assertNull(acquiredRecordingAnchor(raw,mbid,local.copy(title="Song (Live)"),null,"Album"))
        assertNull(acquiredRecordingAnchor(raw,mbid,local.copy(durationMs=183000),null,"Album"))
        assertNull(acquiredRecordingAnchor(raw,artist,local,null,"Album"))
        assertTrue(acquiredRecordingAnchor(raw,mbid,local,null,"Other")!!.releaseCandidates.isEmpty())
    }
}
