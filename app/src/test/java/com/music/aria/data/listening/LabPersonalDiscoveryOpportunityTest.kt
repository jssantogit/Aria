package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class LabPersonalDiscoveryOpportunityTest {
    private fun row(id: String, adjustment: Double = 8.0, score: Double = adjustment,
        observed: Boolean = false, stars: Double? = null) =
        LabPersonalOpportunityCandidate(id, observed, stars, adjustment, score)

    @Test fun concentratedPoolPromotesOnlyOneUnsignedCandidateAndRetainsAllIds() {
        val rows = (0 until 30).map { row("positive-$it") } +
            listOf(row("negative", -2.0), row("too-far", 0.0, -3.0),
                row("heard", 0.0, observed = true), row("rated", 0.0, stars = 3.0),
                row("unsigned", 0.0), row("later", 0.0))
        val result = labPersonalDiscoveryOpportunity(rows)
        assertEquals(33, result.promotedFromRank)
        assertEquals("unsigned", result.projected[4])
        assertEquals(result.original.take(4), result.projected.take(4))
        assertEquals(result.original.filterNot { it == "unsigned" },
            result.projected.filterNot { it == "unsigned" })
        assertFalse(result.projected.contains("heard"))
        assertFalse(result.projected.contains("rated"))
        assertEquals(result.original.toSet(), result.projected.toSet())
    }

    @Test fun noForcedPromotionWhenAnUnsignedOrNegativeOpportunityAlreadyExists() {
        val positive = (0 until 20).map { row("p$it") }
        for (adjustment in listOf(0.0, -1.0)) {
            val rows = positive.take(7) + row("existing", adjustment) +
                positive.drop(7) + row("unsigned", 0.0)
            val result = labPersonalDiscoveryOpportunity(rows)
            assertNull(result.promotedFromRank)
            assertEquals(result.original, result.projected)
        }
    }

    @Test fun abstainsWhenNoAffinityOrNoEligibleAlternativeExists() {
        val positive = (0 until 20).map { row("p$it") }
        val scenarios = listOf(emptyList(),
            positive.take(10), positive, positive.map { it.copy(personalAdjustment = 0.0) },
            positive + row("negative", -1.0), positive + row("outside", 0.0, -2.01),
            positive + row("heard", 0.0, observed = true), positive + row("rated", 0.0, stars = 5.0))
        for (rows in scenarios) {
            val result = labPersonalDiscoveryOpportunity(rows)
            assertEquals(result.original, result.projected)
            assertNull(result.promotedFromRank)
        }
        val boundary = labPersonalDiscoveryOpportunity(positive + row("boundary", 0.0, -2.0))
        assertEquals("boundary", boundary.projected[4])
    }

    @Test fun projectionMatchesIndependentOracleAcrossSeededPools() {
        repeat(2_000) { seed ->
            val random = Random(20_261_202 + seed)
            val rows = (0 until random.nextInt(0, 400)).map { i ->
                row("opaque-$i", if (random.nextInt(100) < 85) 8.0 else random.nextInt(-1, 1).toDouble(),
                    random.nextDouble(-15.0, 15.0), random.nextInt(10) == 0,
                    if (random.nextInt(10) == 0) 4.0 else null)
            }
            val pool = rows.filter { !it.observed && it.stars == null }
            val source = if (pool.size > 10 && pool.subList(0, 10).all { it.personalAdjustment > 0 }) {
                pool.drop(10).find { it.personalAdjustment == 0.0 && it.finalScore >= pool[4].finalScore - 10.0 }
            } else null
            val expected = if (source == null) pool else pool.take(4) + source +
                pool.drop(4).filterNot { it == source }
            val result = labPersonalDiscoveryOpportunity(rows)
            assertEquals(pool.map { it.recordingId }, result.original)
            assertEquals(expected.map { it.recordingId }, result.projected)
            assertEquals(source?.let { pool.indexOf(it) + 1 }, result.promotedFromRank)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateIdentityFailsClosed() {
        labPersonalDiscoveryOpportunity(listOf(row("same"), row("same", 0.0)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonfiniteScoreFailsClosed() {
        labPersonalDiscoveryOpportunity(listOf(row("invalid", score = Double.NaN)))
    }

    @Test fun previouslyProjectedRecordingIsSkippedInTheNextDecision() {
        val rows = (0 until 20).map { row("p$it") } +
            listOf(row("first-unsigned", 0.0), row("second-unsigned", 0.0))
        val first = labPersonalDiscoveryOpportunity(rows)
        assertEquals("first-unsigned", first.projected[4])
        val second = labPersonalDiscoveryOpportunity(rows, setOf("first-unsigned"))
        assertEquals("second-unsigned", second.projected[4])
        assertNotEquals(first.projected[4], second.projected[4])
        val exhausted = labPersonalDiscoveryOpportunity(rows,
            setOf("first-unsigned", "second-unsigned"))
        assertNull(exhausted.promotedFromRank)
        assertEquals(exhausted.original, exhausted.projected)
    }
}
