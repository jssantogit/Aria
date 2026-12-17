package com.music.aria.download

import com.music.aria.data.model.Song
import org.junit.Assert.*
import org.junit.Test

class A4AcquiredCatalogMetadataTest {
    @Test fun catalogNormalizesBibliographyWithoutReplacingTechnicalAudioFacts() {
        val local=Song(videoId="content://media/audio/42",title="02 - Magnetic 320kbps",
            artist="Unknown Artist",thumbnailUrl=null,durationText="2:40",
            localUri="content://media/audio/42",localMimeType="audio/flac",
            localSizeBytes=123456L,localBitrateBps=950000L)
        val catalog=A4CatalogAcquisitionReference("Magnetic","ILLIT","SUPER REAL ME","ILLIT",
            162000,2,1,false,"EP","2024","https://example.com/cover.jpg")
        val result=A4AcquiredCatalogMetadata.project(local,catalog,"a4-receipt:"+"a".repeat(64))
        assertEquals("Magnetic",result.title)
        assertEquals("ILLIT",result.artist)
        assertEquals("SUPER REAL ME",result.albumName)
        assertEquals(2,result.trackNumber)
        assertEquals(catalog.artworkUri,result.thumbnailUrl)
        assertEquals(local.durationText,result.durationText)
        assertEquals(local.localMimeType,result.localMimeType)
        assertEquals(local.localSizeBytes,result.localSizeBytes)
        assertEquals(local.localBitrateBps,result.localBitrateBps)
        assertEquals(local.localUri,result.localUri)
    }
}
