package com.music.aria.data.listening

import org.junit.Assert.assertEquals
import org.junit.Test

class LabSparseRankDepthTest {
    private val ids = (1..200).map { "r$it" }
    private fun target(at: Long) = LabObservation("r150", at, at + 180_000L, true, LabOutcome.COMPLETED)
    private fun at(position: Int): List<String> =
        ids.filterNot { it == "r150" }.toMutableList().apply { add(position - 1, "r150") }

    @Test fun movementOutsideTopTenRemainsVisible() {
        val result = labSparseRankDepth(
            listOf(target(1), target(2), target(3)),
            ids.toSet(),
            mapOf(1L to at(150), 2L to at(20), 3L to at(10)),
            mapOf(1L to at(50), 2L to at(120), 3L to at(10)),
        )
        assertEquals(LabSparseRankDepth(3, 180L, 180L, 1, 1, 2, 2, 1, 1, 1), result)
    }

    @Test(expected = IllegalArgumentException::class)
    fun incompleteRankingIsRejected() {
        labSparseRankDepth(listOf(target(1)), ids.toSet(),
            mapOf(1L to ids), mapOf(1L to ids.dropLast(1)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicatedIdentityIsRejected() {
        labSparseRankDepth(listOf(target(1)), ids.toSet(),
            mapOf(1L to ids), mapOf(1L to (ids.dropLast(1) + ids.first())))
    }

    @Test(expected = IllegalArgumentException::class)
    fun repeatedDecisionIsRejected() {
        labSparseRankDepth(listOf(target(1), target(1)), ids.toSet(),
            mapOf(1L to ids), mapOf(1L to ids))
    }
}
