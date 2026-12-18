package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabExposureRotationTest {
    private val credits = mapOf("a" to "x", "b" to "x", "c" to "y", "d" to "z", "e" to "w")
    private val now = SyntheticListeningScenario.DRIFT_AT
    private fun row(id: String, score: Double = 10.0, stars: Double? = null, skip: Boolean = false) =
        LabExposureRotationCandidate(id, score, stars, skip)
    private fun recent(id: String, manual: Boolean = false, outcome: LabOutcome = LabOutcome.COMPLETED,
        age: Long = 1_000L) = LabObservation(id, now - age - 180_000, now - age, manual, outcome)

    @Test fun rotatesOnlyWithinNearbyNeutralPrefix() {
        val rows = listOf(row("a"), row("b"), row("c", 5.0), row("d"), row("e"))
        assertEquals(listOf("c", "a", "b", "d", "e"), LabExposureRotation.reorder(rows, credits, listOf(recent("b")), now))
        assertEquals(rows.map { it.recordingId }, LabExposureRotation.reorder(rows, credits, emptyList(), now))
        val protected = rows.toMutableList().also { it[1] = row("b", stars = 5.0) }
        assertEquals(protected.map { it.recordingId }, LabExposureRotation.reorder(protected, credits, listOf(recent("a")), now))
        val bad = listOf(row("a"), row("b"), row("c", 3.0), row("d", skip = true), row("e"))
        assertEquals(bad.map { it.recordingId }, LabExposureRotation.reorder(bad, credits, listOf(recent("a")), now))
        val favorite = rows.toMutableList().also { it[0] = row("a", stars = 5.0) }
        assertEquals(favorite.map { it.recordingId }, LabExposureRotation.reorder(favorite, credits, listOf(recent("a")), now))
    }

    @Test fun ignoresManualInterruptedAndExpiredExposureAndRejectsFuture() {
        val rows = listOf(row("a"), row("c"))
        for (history in listOf(listOf(recent("a", manual = true)), listOf(recent("a", outcome = LabOutcome.INTERRUPTED)),
            listOf(recent("a", age = 2 * SyntheticListeningScenario.DAY)))) {
            assertEquals(listOf("a", "c"), LabExposureRotation.reorder(rows, credits, history, now))
        }
        try {
            LabExposureRotation.reorder(rows, credits, listOf(recent("a", age = -1)), now)
            fail("Future observation accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
