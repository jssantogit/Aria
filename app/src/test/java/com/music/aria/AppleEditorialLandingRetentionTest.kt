package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.appleEditorialProbeInterrupted
import com.music.aria.ui.appleRetainInterruptedEditorialLanding
import org.junit.Assert.*
import org.junit.Test

class AppleEditorialLandingRetentionTest {
    private val album = ItunesEditorialRelease(
        appleScopedId="itunes:br:album:1",appleCollectionId=1L,storefront="br",
        title="Album",artistName="Artist",artistId=10L,releaseDate="2026-11-01",
        genre="Rock",format=ItunesEditorialReleaseFormat.ALBUM,artworkUrl=null,
        trackCount=8,tracks=emptyList(),musicBrainzReleaseGroupId=null,
        musicBrainzArtistId=null,musicBrainzRecordingIds=emptyMap(),
    )
    private fun sample(failed: Int, rows: List<ItunesEditorialRelease> = listOf(album)) =
        AppleEditorialLoad.Success(rows,AppleEditorialReadState.POSSIBLY_TRUNCATED,
            AppleEditorialProbeReport(3,2,rows.size,0,failed,1,true))

    @Test fun interruptedNonemptyProbeKeepsPriorLandingButBoundedSuccessfulReadReplacesIt() {
        val partial=sample(1)
        val bounded=sample(0)
        assertTrue(appleEditorialProbeInterrupted(partial))
        assertFalse(appleEditorialProbeInterrupted(bounded))
        fun retain(result: AppleEditorialLoad, now: Long = 2000L, lease: Boolean = true) =
            appleRetainInterruptedEditorialLanding(result,listOf(album),1000L,now,lease)
        assertTrue(retain(partial))
        assertTrue(retain(sample(1,emptyList())))
        assertFalse(retain(bounded))
        assertFalse(retain(partial,lease=false))
        assertFalse(retain(partial,now=1000L+6L*60L*60L*1000L))
        assertFalse(retain(partial,now=999L))
        assertFalse(retain(sample(1,listOf(album.copy(artistId=11L)))))
        assertFalse(retain(sample(1,listOf(album.copy(genre="Pop")))))
        assertTrue(retain(sample(1,listOf(album.copy(artworkUrl="https://is1-ssl.mzstatic.com/art.jpg")))))
    }
}
