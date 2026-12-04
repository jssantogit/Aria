package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class LabPersonalSeedSelectorTest {
    @Test fun streamingSelectionMatchesFullSortAcross100SeededInputs() {
        val order = compareByDescending<LabPersonalEvidenceSeed> { it.explicit }
            .thenByDescending { abs(it.target) * it.weight }.thenBy { it.recordingId }
        repeat(100) { seed ->
            val random = Random(seed)
            val input = (0 until random.nextInt(1, 1_000)).map { i ->
                LabPersonalEvidenceSeed("r$i", listOf(-1.0, -0.5, 0.5, 1.0)[random.nextInt(4)],
                    listOf(0.2, 0.5, 1.0)[random.nextInt(3)], random.nextBoolean())
            }
            val capacity = random.nextInt(1, 129)
            val selector = LabPersonalSeedSelector(capacity)
            input.shuffled(random).forEach(selector::add)
            assertEquals(input.size, selector.available)
            assertEquals(input.sortedWith(order).take(capacity), selector.selected())
            val reversed = LabPersonalSeedSelector(capacity)
            input.reversed().forEach(reversed::add)
            assertEquals(selector.selected(), reversed.selected())
        }
    }

    @Test fun reserveMatchesIndependentFullSortAndOnlyChangesSaturatedSelection() {
        val order = compareByDescending<LabPersonalEvidenceSeed> { it.explicit }
            .thenByDescending { abs(it.target) * it.weight }.thenBy { it.recordingId }
        repeat(200) { seed ->
            val random = Random(10_000 + seed)
            val capacity = random.nextInt(4, 129)
            val input = (0 until random.nextInt(0, 900)).map { i ->
                LabPersonalEvidenceSeed("id-$i",
                    if (random.nextInt(100) < seed % 100) -0.5 else 1.0,
                    listOf(0.2, 0.5, 1.0)[random.nextInt(3)], random.nextBoolean())
            }
            val reference = input.sortedWith(order).take(capacity)
            val reserved = input.filter { it.target > 0 }.sortedWith(order).take(2) +
                input.filter { it.target < 0 }.sortedWith(order).take(2)
            val expected = (reserved + input.sortedWith(order)
                .filterNot { it in reserved }.take(capacity - reserved.size)).sortedWith(order)
            for (ordered in listOf(input, input.reversed(), input.shuffled(random))) {
                val selector = LabPersonalSeedSelector(capacity, reservePerPolarity = 2)
                ordered.forEach(selector::add)
                val actual = selector.selected()
                assertEquals(input.size, selector.available)
                assertEquals(expected, actual)
                assertTrue(actual.all { it in input })
                assertTrue((reference.toSet() - actual.toSet()).size <= 2)
                if (input.size <= capacity || input.map { it.target > 0 }.distinct().size <= 1) {
                    assertEquals(reference, actual)
                }
            }
        }
    }

    @Test fun twoNegativeDonorsCanSurviveSaturatedPositiveHistory() {
        val positives = (0 until 160).map { LabPersonalEvidenceSeed("p-$it", 1.0, 1.0, true) }
        val negatives = listOf(
            LabPersonalEvidenceSeed("n-rated-1", -0.8, 1.0, true),
            LabPersonalEvidenceSeed("n-rated-2", -0.7, 1.0, true),
            LabPersonalEvidenceSeed("n-inferred", -1.0, 1.0, false),
        )
        val reference = LabPersonalSeedSelector()
        val alternative = LabPersonalSeedSelector(reservePerPolarity = 2)
        (positives + negatives).forEach { reference.add(it); alternative.add(it) }
        assertEquals(128, reference.selected().size)
        assertTrue(reference.selected().all { it.target > 0 })
        assertEquals(128, alternative.selected().size)
        assertEquals(negatives.take(2).toSet(), alternative.selected().filter { it.target < 0 }.toSet())
        assertEquals(163, alternative.available)
        assertEquals(126, alternative.selected().count { it.target > 0 })
    }

    @Test(expected = IllegalArgumentException::class)
    fun reserveCannotExceedCapacity() {
        LabPersonalSeedSelector(capacity = 3, reservePerPolarity = 2)
    }

    @Test fun windowTargetsMatchNativeStarPrecedenceAndCausalBoundaries() {
        val cutoff = SyntheticListeningScenario.END
        val boundary = cutoff - 7 * SyntheticListeningScenario.DAY
        val history = TasteWindowEvidence(3, 1, 2)
        val older = labPersonalWindowSeed("a", cutoff, false, history, null)!!
        assertEquals(1.0 / 8.0, older.target, 0.0)
        assertEquals(0.6, older.weight, 0.0)
        val rated = MusicTasteDirectRating("a", 5.0, boundary)
        assertNull(labPersonalWindowSeed("a", cutoff, false, history, rated))
        assertEquals(LabPersonalEvidenceSeed("a", 1.0, 1.0, true),
            labPersonalWindowSeed("a", cutoff, true, history, rated))
        val neutral = rated.copy(stars = 3.0)
        assertNull(labPersonalWindowSeed("a", cutoff, true, history, neutral))
        assertNull(labPersonalWindowSeed("a", cutoff, false, history, neutral))
        assertEquals(older, labPersonalWindowSeed("a", cutoff, false, history, rated.copy(stars = null)))
        assertNull(labPersonalWindowSeed("a", cutoff, false, TasteWindowEvidence(1, 0, 0), null))
        assertNull(labPersonalWindowSeed("a", cutoff, false, TasteWindowEvidence(2, 2, 0), null))
        try {
            labPersonalWindowSeed("a", cutoff, true, history, rated.copy(changedAtEpochMs = cutoff))
            fail("Future rating accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun saturatedSelectionCapsPerArtistWithoutLosingIndependentNegativeArtists() {
        val selector = LabPersonalSeedSelector(capacity = 128)
        repeat(160) { index ->
            val id = "a-positive-${index.toString().padStart(3, '0')}"
            selector.add(LabPersonalEvidenceSeed(id, 1.0, 1.0, true), "artist-a")
        }
        selector.add(LabPersonalEvidenceSeed("z-negative-b", -1.0, 1.0, true), "artist-b")
        selector.add(LabPersonalEvidenceSeed("z-negative-c", -1.0, 1.0, true), "artist-c")
        val selected = selector.selected()
        assertEquals(162, selector.available)
        assertEquals(4, selected.size)
        assertEquals(2, selected.count { it.recordingId.startsWith("a-positive-") })
        assertEquals(setOf("z-negative-b", "z-negative-c"),
            selected.filter { it.target < 0.0 }.map { it.recordingId }.toSet())
    }

    @Test fun missingArtistIdentityIsCountedButNeverPromotedToIndependentEvidence() {
        val selector = LabPersonalSeedSelector(capacity = 8)
        selector.add(LabPersonalEvidenceSeed("unknown-a", 1.0, 1.0, true), null)
        selector.add(LabPersonalEvidenceSeed("known-b", 1.0, 1.0, true), "artist-b")
        assertEquals(2, selector.available)
        assertEquals(listOf("known-b"), selector.selected().map { it.recordingId })
    }

    @Test fun saturatedArtistSelectionMatchesIndependentFullSortOracleAcrossSeededInputs() {
        val order = compareByDescending<LabPersonalEvidenceSeed> { it.explicit }
            .thenByDescending { abs(it.target) * it.weight }.thenBy { it.recordingId }
        repeat(200) { seed ->
            val random = Random(30_000 + seed)
            val capacity = random.nextInt(1, 129)
            val input = (0 until random.nextInt(0, 900)).map { index ->
                LabPersonalEvidenceSeed("artist-track-$index",
                    listOf(-1.0, -0.5, 0.5, 1.0)[random.nextInt(4)],
                    listOf(0.2, 0.5, 1.0)[random.nextInt(3)], random.nextBoolean())
            }
            val artistById = input.associate { it.recordingId to "artist-${random.nextInt(0, 60)}" }
            val sorted = input.sortedWith(order)
            val expected = if (input.size <= capacity) sorted else {
                val counts = mutableMapOf<Pair<String, Int>, Int>()
                sorted.filter { row ->
                    val key = artistById.getValue(row.recordingId) to if (row.target > 0.0) 1 else -1
                    val count = counts.getOrDefault(key, 0)
                    if (count >= 2) false else {
                        counts[key] = count + 1
                        true
                    }
                }.take(capacity)
            }
            for (ordered in listOf(input, input.reversed(), input.shuffled(random))) {
                val selector = LabPersonalSeedSelector(capacity)
                ordered.forEach { selector.add(it, artistById.getValue(it.recordingId)) }
                assertEquals(input.size, selector.available)
                assertEquals(expected, selector.selected())
                assertTrue(selector.selected().groupingBy {
                    artistById.getValue(it.recordingId) to if (it.target > 0.0) 1 else -1
                }.eachCount().values.all { it <= if (input.size <= capacity) input.size else 2 })
            }
        }
    }

    @Test fun polarityReserveKeepsDistinctArtistsRatherThanMultipleTracksFromOneArtist() {
        val selector = LabPersonalSeedSelector(capacity = 128, reservePerPolarity = 2)
        repeat(160) { index ->
            selector.add(LabPersonalEvidenceSeed("a-positive-${index.toString().padStart(3, '0')}",
                1.0, 1.0, true), "artist-a")
        }
        selector.add(LabPersonalEvidenceSeed("b-positive", 0.8, 1.0, true), "artist-b")
        selector.add(LabPersonalEvidenceSeed("c-negative", -0.8, 1.0, true), "artist-c")
        selector.add(LabPersonalEvidenceSeed("d-negative", -0.7, 1.0, true), "artist-d")
        val selected = selector.selected()
        assertEquals(5, selected.size)
        assertEquals(2, selected.count { it.recordingId.startsWith("a-positive-") })
        assertTrue("b-positive" in selected.map { it.recordingId })
        assertEquals(setOf("c-negative", "d-negative"),
            selected.filter { it.target < 0.0 }.map { it.recordingId }.toSet())
    }

    @Test fun saturatedSelectionRetainsBothPolaritiesFromTheSameArtist() {
        val selector = LabPersonalSeedSelector(capacity = 128)
        repeat(160) { index ->
            selector.add(LabPersonalEvidenceSeed("a-positive-${index.toString().padStart(3, '0')}",
                1.0, 1.0, true), "artist-a")
            selector.add(LabPersonalEvidenceSeed("z-negative-${index.toString().padStart(3, '0')}",
                -1.0, 1.0, true), "artist-a")
        }
        selector.add(LabPersonalEvidenceSeed("b-positive", 1.0, 1.0, true), "artist-b")
        selector.add(LabPersonalEvidenceSeed("c-positive", 1.0, 1.0, true), "artist-c")
        val selected = selector.selected()
        assertEquals(6, selected.size)
        assertEquals(2, selected.count { it.recordingId.startsWith("a-positive-") })
        assertEquals(2, selected.count { it.recordingId.startsWith("z-negative-") })
        assertTrue("b-positive" in selected.map { it.recordingId })
        assertTrue("c-positive" in selected.map { it.recordingId })
    }
}
