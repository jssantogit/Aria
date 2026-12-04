package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class LabPersonalDiscoveryLaneTest {
    @Test fun excludesKnownRatedAndUnsupportedItemsWithoutReorderingEligibleItems() {
        val rows = listOf(
            LabPersonalDiscoveryCandidate("known", true, null, 12.0),
            LabPersonalDiscoveryCandidate("negative", false, 1.0, 12.0),
            LabPersonalDiscoveryCandidate("zero", false, null, 0.0),
            LabPersonalDiscoveryCandidate("fresh-b", false, null, 2.0),
            LabPersonalDiscoveryCandidate("favorite", false, 5.0, 12.0),
            LabPersonalDiscoveryCandidate("neutral", false, 3.0, 12.0),
            LabPersonalDiscoveryCandidate("fresh-a", false, null, 10.0),
            LabPersonalDiscoveryCandidate("disliked", false, null, -2.0),
        )
        assertEquals(listOf("fresh-b", "fresh-a"), labPersonalDiscoveryLane(rows))
        assertEquals(emptyList<String>(), labPersonalDiscoveryLane(rows.map { it.copy(personalAdjustment = 0.0) }))
        assertEquals(emptyList<String>(), labPersonalDiscoveryLane(emptyList()))
    }

    @Test fun priorityRetainsUnknownAndNegativeCandidatesWithoutOverwritingExplicitPreferences() {
        val rows = listOf(
            LabPersonalDiscoveryCandidate("negative-a", false, null, -2.0),
            LabPersonalDiscoveryCandidate("unknown-a", false, null, 0.0),
            LabPersonalDiscoveryCandidate("known", true, null, 8.0),
            LabPersonalDiscoveryCandidate("positive-a", false, null, 1.0),
            LabPersonalDiscoveryCandidate("rated", false, 5.0, 12.0),
            LabPersonalDiscoveryCandidate("unknown-b", false, null, -0.0),
            LabPersonalDiscoveryCandidate("positive-b", false, null, 12.0),
            LabPersonalDiscoveryCandidate("negative-b", false, null, -1.0),
        )
        assertEquals(listOf("positive-a", "positive-b", "unknown-a", "unknown-b", "negative-a", "negative-b"),
            labPersonalDiscoveryPriority(rows))
        assertEquals(rows.filter { !it.observed && it.stars == null }.map { it.recordingId },
            labPersonalDiscoveryPriority(rows.map { it.copy(personalAdjustment = 0.0) }))
        assertEquals(emptyList<String>(), labPersonalDiscoveryPriority(rows.map { it.copy(observed = true) }))
        val random = Random(403)
        repeat(100) {
            val input = (0 until 80).map { i ->
                LabPersonalDiscoveryCandidate("id-$i", random.nextBoolean(),
                    listOf(null, 1.0, 3.0, 5.0).random(random), listOf(-2.0, 0.0, 3.0).random(random))
            }.shuffled(random)
            val eligible = input.filter { !it.observed && it.stars == null }
            val expected = eligible.sortedByDescending { it.personalAdjustment.compareTo(0.0) }.map { it.recordingId }
            assertEquals(expected, labPersonalDiscoveryPriority(input))
        }
    }

    @Test fun deterministicProjectionRejectsDuplicateAndNonfiniteEvidence() {
        val random = Random(397)
        repeat(100) {
            val rows = (0 until 80).map { i ->
                LabPersonalDiscoveryCandidate("id-$i", random.nextBoolean(),
                    listOf(null, 1.0, 3.0, 5.0).random(random), listOf(-2.0, 0.0, 3.0).random(random))
            }.shuffled(random)
            val result = labPersonalDiscoveryLane(rows)
            val expected = rows.filter { !it.observed && it.stars == null && it.personalAdjustment > 0.0 }.map { it.recordingId }
            assertEquals(expected, result)
            assertEquals(rows.filter { it.recordingId in result }.map { it.recordingId }, result)
        }
        val row = LabPersonalDiscoveryCandidate("a", false, null, 1.0)
        for (bad in listOf(listOf(row, row), listOf(row.copy(personalAdjustment = Double.NaN)),
            listOf(row.copy(stars = Double.POSITIVE_INFINITY)))) {
            try {
                labPersonalDiscoveryLane(bad)
                fail("Invalid discovery evidence accepted")
            } catch (_: IllegalArgumentException) { }
        }
    }
}
