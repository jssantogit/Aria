package com.music.aria.data.listening

import org.junit.Assert.assertEquals
import org.junit.Test

class LabSparseExposureTest {
    private val tracks = (0 until 12).map { LabTrack("r$it", "a${it / 2}", it % 4, "release$it") }
    private val ids = tracks.map { it.recordingId }
    private val usable = setOf("r0", "r1", "r2", "r3", "r4")

    @Test fun countsOfferedSlotsWithoutConfusingRepeatedRecordingsAndArtists() {
        val result = labSparseExposure(
            mapOf(1L to ids, 2L to ids.reversed()), setOf(1L, 2L), tracks, usable, k = 4,
        )
        assertEquals(LabSparseExposure(listOf(2, 2, 2, 2), 8, 4, 4), result)
        val repeated = labSparseExposure(mapOf(1L to ids, 2L to ids),
            setOf(1L, 2L), tracks, usable, k = 4)
        assertEquals(LabSparseExposure(listOf(2, 2, 2, 2), 4, 2, 0), repeated)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMissingDecision() {
        labSparseExposure(mapOf(1L to ids), setOf(1L, 2L), tracks, usable)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDuplicatedCandidate() {
        labSparseExposure(mapOf(1L to (ids.dropLast(1) + ids.first())),
            setOf(1L), tracks, usable)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsForeignMetadata() {
        labSparseExposure(mapOf(1L to ids), setOf(1L), tracks, usable + "foreign")
    }
}
