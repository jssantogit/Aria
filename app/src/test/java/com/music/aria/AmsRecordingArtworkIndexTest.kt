package com.music.aria

import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test

class AmsRecordingArtworkIndexTest {
    private val id="12345678-1234-1234-1234-123456789abc"
    private val url="https://is1-ssl.mzstatic.com/image/thumb/a/400x400bb.jpg"
    private val line="$id\tSong\tArtist\t100000\tUSABC1200001\t$url"
    private val card=ShelfItem("Song","Artist",null,null,"catalog:RECORDING:$id",
        recordingDurationMs=100000,recordingIsrc="USABC1200001")
    @Test fun exactRecordingOnly() {
        val index=parseAmsRecordingArtworkIndex(line)
        assertEquals(url,indexedAmsRecordingArtwork(card,index))
        assertNull(indexedAmsRecordingArtwork(card.copy(title="Song live"),index))
        assertNull(indexedAmsRecordingArtwork(card.copy(subtitle="Other artist"),index))
        assertNull(indexedAmsRecordingArtwork(card.copy(recordingDurationMs=103000),index))
        assertNull(indexedAmsRecordingArtwork(card.copy(recordingIsrc="USABC1200002"),index))
        assertNull(indexedAmsRecordingArtwork(card.copy(browseId="catalog:RELEASE:$id"),index))
        assertNull(indexedAmsRecordingArtwork(card.copy(videoId="video"),index))
    }
    @Test fun conflictsAndInvalidUrlsRejected() {
        assertTrue(parseAmsRecordingArtworkIndex(line+"\n"+line.replace("/a/","/b/")).isEmpty())
        assertTrue(parseAmsRecordingArtworkIndex(line.replace(url,"https://example.com/a.jpg")).isEmpty())
        assertTrue(parseAmsRecordingArtworkIndex(line.replace("100000","0")).isEmpty())
    }
}
