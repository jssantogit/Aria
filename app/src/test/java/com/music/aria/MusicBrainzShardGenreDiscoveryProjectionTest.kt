package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.musicBrainzShardGenreDiscoveryRows
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class MusicBrainzShardGenreDiscoveryProjectionTest {
    private fun id(n: Long)=UUID(0x4000L,Long.MIN_VALUE+n)
    private fun candidate(n:Long)=MusicBrainzCompactCandidate(id(n),10,listOf(id(n+100)))
    private fun verified(n:Long)=MusicBrainzShardRevalidatedCandidate(
        candidate(n),"Track $n","Artist $n",8,id(999),
    )

    @Test fun preservesResolverOrderAndCanonicalRecordingIdentity() {
        val result=MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.TARGET_REACHED,
            listOf(verified(1),verified(2)),2,0,0,
        )
        val rows=musicBrainzShardGenreDiscoveryRows(result)
        assertEquals(listOf(id(1).toString(),id(2).toString()),rows.map { it.musicBrainzId })
        assertEquals(listOf("Track 1","Track 2"),rows.map { it.title })
        assertEquals(listOf("Artist 1","Artist 2"),rows.map { it.subtitle })
        assertTrue(rows.all { it.kind==CanonicalSearchKind.RECORDING && it.artworkUri==null })
    }

    @Test fun unauthorizedOrExpiredResolutionCannotBecomeUiRows() {
        for(status in listOf(MusicBrainzShardResolutionStatus.NOT_AUTHORIZED,
            MusicBrainzShardResolutionStatus.STALE_OR_FUTURE)) {
            val result=MusicBrainzShardResolution(status,listOf(verified(1)),1,0,0)
            assertTrue(musicBrainzShardGenreDiscoveryRows(result).isEmpty())
        }
    }

    @Test fun partialSourceMayExposeOnlyItsAlreadyRevalidatedRows() {
        val result=MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.PARTIAL_SOURCE,listOf(verified(1)),2,1,0,
        )
        assertEquals(listOf(id(1).toString()),
            musicBrainzShardGenreDiscoveryRows(result).map { it.musicBrainzId })
    }
}
