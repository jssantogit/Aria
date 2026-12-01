package com.music.aria.data.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntheticListeningScenarioTest {
    @Test
    fun splitSeedsAreDisjointAndReproducible() {
        val seedSets = LabSplit.values().map { split -> (0..999).map(split::seed).toSet() }
        assertEquals(3000, seedSets.flatten().toSet().size)
        val a = SyntheticListeningScenario.generate(LabSplit.CALIBRATION, 42, LabProfile.MULTI_CLUSTER)
        val b = SyntheticListeningScenario.generate(LabSplit.CALIBRATION, 42, LabProfile.MULTI_CLUSTER)
        assertEquals(a.catalog, b.catalog)
        assertEquals(a.observedBefore(SyntheticListeningScenario.END), b.observedBefore(SyntheticListeningScenario.END))
        assertEquals(a.relevantAt(SyntheticListeningScenario.END), b.relevantAt(SyntheticListeningScenario.END))
        val c = SyntheticListeningScenario.generate(LabSplit.HOLDOUT, 42, LabProfile.MULTI_CLUSTER)
        assertFalse(a.catalog == c.catalog)
    }

    @Test
    fun everyProfileIsChronologicalAndExcludesUnfinishedInteractions() {
        for (profile in LabProfile.values()) {
            val scenario = SyntheticListeningScenario.generate(LabSplit.VALIDATION, 7, profile)
            val all = scenario.observedBefore(SyntheticListeningScenario.END)
            assertEquals(48, scenario.catalog.map { it.recordingId }.toSet().size)
            assertEquals(112, all.size)
            assertTrue(all.zipWithNext().all { (a, b) -> a.endedAt < b.startedAt })
            assertTrue(all.all { it.endedAt > it.startedAt && it.recordingId in scenario.catalog.map { t -> t.recordingId } })
            assertTrue(scenario.observedBefore(SyntheticListeningScenario.START).isEmpty())
            val first = all.first()
            assertTrue(scenario.observedBefore(first.endedAt).isEmpty())
            assertEquals(listOf(first), scenario.observedBefore(first.endedAt + 1))
            val history = scenario.observedBefore(SyntheticListeningScenario.DRIFT_AT)
            assertEquals(56, history.size)
            assertEquals(history, all.take(history.size))
        }
    }

    @Test
    fun hiddenOracleRepresentsSeparatedTasteClustersAndRealDrift() {
        val multi = SyntheticListeningScenario.generate(LabSplit.HOLDOUT, 0, LabProfile.MULTI_CLUSTER)
        val multiRelevant = multi.relevantAt(SyntheticListeningScenario.START)
        assertEquals(setOf(0, 2), multi.catalog.filter { it.recordingId in multiRelevant }.map { it.style }.toSet())
        val drift = SyntheticListeningScenario.generate(LabSplit.HOLDOUT, 0, LabProfile.DRIFT)
        val before = drift.relevantAt(SyntheticListeningScenario.DRIFT_AT - 1)
        val after = drift.relevantAt(SyntheticListeningScenario.DRIFT_AT)
        assertTrue(before.isNotEmpty() && after.isNotEmpty())
        assertTrue(before.intersect(after).isEmpty())
        assertEquals(setOf(0), drift.catalog.filter { it.recordingId in before }.map { it.style }.toSet())
        assertEquals(setOf(1), drift.catalog.filter { it.recordingId in after }.map { it.style }.toSet())
        // The oracle can change without manufacturing an observed event at that instant.
        assertEquals(drift.observedBefore(SyntheticListeningScenario.DRIFT_AT - 1),
            drift.observedBefore(SyntheticListeningScenario.DRIFT_AT))
    }
}
