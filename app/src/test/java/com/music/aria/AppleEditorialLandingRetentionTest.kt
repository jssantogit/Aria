package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.appleEditorialProbeInterrupted
import com.music.aria.ui.appleEditorialRequestReusable
import com.music.aria.ui.appleEditorialSnapshotTimestamp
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
    private fun sample(
        failed: Int = 0,
        incomplete: Int = 0,
        conflicts: Int = 0,
        budgetLimited: Boolean = false,
        rows: List<ItunesEditorialRelease> = listOf(album),
        state: AppleEditorialReadState = if (failed + incomplete + conflicts > 0)
            AppleEditorialReadState.POSSIBLY_TRUNCATED else AppleEditorialReadState.COMPLETE,
    ) = AppleEditorialLoad.Success(rows,state,
        AppleEditorialProbeReport(3,2,rows.size,0,failed,incomplete,budgetLimited,conflicts))

    @Test fun actualFailuresTruncationAndConflictsAreNotFreshSnapshots() {
        val failed=sample(failed=1)
        val truncated=sample(incomplete=1)
        val conflicted=sample(conflicts=1)
        val bounded=sample(budgetLimited=true)
        val complete=sample()
        assertTrue(appleEditorialProbeInterrupted(failed))
        assertTrue(appleEditorialProbeInterrupted(truncated))
        assertTrue(appleEditorialProbeInterrupted(conflicted))
        assertFalse(appleEditorialProbeInterrupted(bounded))
        assertFalse(appleEditorialProbeInterrupted(complete))
        assertEquals(null,appleEditorialSnapshotTimestamp(failed,2000L))
        assertEquals(null,appleEditorialSnapshotTimestamp(truncated,2000L))
        assertEquals(null,appleEditorialSnapshotTimestamp(conflicted,2000L))
        assertEquals(2000L,appleEditorialSnapshotTimestamp(bounded,2000L))
        assertEquals(2000L,appleEditorialSnapshotTimestamp(complete,2000L))
        assertTrue(appleEditorialProbeInterrupted(AppleEditorialLoad.Failure(
            ItunesCatalogFailure.UNAVAILABLE)))
        assertTrue(appleEditorialProbeInterrupted(AppleEditorialLoad.Success(
            listOf(album),AppleEditorialReadState.POSSIBLY_TRUNCATED)))
        assertTrue(appleEditorialProbeInterrupted(AppleEditorialLoad.Success(
            listOf(album),AppleEditorialReadState.PARTIAL_TRACKLIST)))
    }

    @Test fun interruptedRefreshRetainsOnlyFreshAuthorizedPriorGeneration() {
        val partial=sample(failed=1)
        fun retain(
            result: AppleEditorialLoad = partial,
            now: Long = 2000L,
            lease: Boolean = true,
            previous: List<ItunesEditorialRelease> = listOf(album),
            at: Long = 1000L,
        ) = appleRetainInterruptedEditorialLanding(result,previous,at,now,lease)
        assertTrue(retain())
        assertTrue(retain(result=sample(incomplete=1)))
        assertTrue(retain(result=sample(conflicts=1)))
        assertFalse(retain(result=sample()))
        assertFalse(retain(lease=false))
        assertFalse(retain(now=1000L+6L*60L*60L*1000L))
        assertFalse(retain(now=999L))
        assertFalse(retain(previous=emptyList()))
        // New descriptive metadata is not merged into a previous generation
        // while the overall acquisition remains interrupted.
        assertTrue(retain(result=sample(failed=1,rows=listOf(album.copy(
            title="Changed title",genre="Pop",artworkUrl="https://is1-ssl.mzstatic.com/art.jpg")))))
    }

    @Test fun retryAndCacheCannotCrossOriginalAuthorizationOrScope() {
        fun reuse(scope: Boolean = true, lease: Boolean = true, active: Boolean = false,
            retryAt: Long = 0L, snapshotAt: Long = 1000L, snapshotCurrent: Boolean = true,
            now: Long = 2000L) = appleEditorialRequestReusable(
            scope,lease,active,retryAt,snapshotAt,snapshotCurrent,now,
        )
        assertTrue(reuse())
        assertTrue(reuse(active=true,snapshotCurrent=false))
        assertTrue(reuse(retryAt=3000L,snapshotCurrent=false))
        assertFalse(reuse(lease=false,active=true))
        assertFalse(reuse(lease=false,retryAt=3000L))
        assertFalse(reuse(lease=false))
        assertFalse(reuse(scope=false))
        assertFalse(reuse(snapshotAt=0L))
        assertFalse(reuse(now=1000L+6L*60L*60L*1000L))
        assertFalse(reuse(retryAt=1500L))
    }

}
