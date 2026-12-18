package com.music.aria.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmsSavedPlaylistCoverTest {
    @Test fun usesOnlyVerifiedMemberSleevesInPlaylistOrderWithoutPlaybackClaims() {
        val original = (1..6).map { number ->
            V2DisplayRow("apple_music_web:br:song:$number", "Track $number", "Artist",
                localArtworkUri = "https://is1-ssl.mzstatic.com/image/thumb/Music/$number/600x600bb.jpg",
                onlineRatingId = "explicit:$number")
        }
        val rows = listOf(
            original[0].copy(id = "not-ams"),
            original[0].copy(localArtworkUri = "https://example.test/cover.jpg"),
            original[0],
            original[1].copy(localArtworkUri = original[0].localArtworkUri),
        ) + original.drop(1)
        val selected = amsSavedPlaylistCoverRows(rows)
        assertEquals(original.take(4).map { it.id }, selected.map { it.id })
        assertEquals(original.take(4).map { it.localArtworkUri }, selected.map { it.localArtworkUri })
        assertTrue(selected.all { it.onlineRatingId == null && it.remoteMediaAssetId == null })
    }
}
