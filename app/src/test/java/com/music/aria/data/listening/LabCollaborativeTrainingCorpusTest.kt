package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabCollaborativeTrainingCorpusTest {
    @Test
    fun sharedCatalogIdentityIsStableAcrossIndependentListenersAndSplits() {
        val key = LabSharedCatalogKey(12345L)
        val a = SyntheticListeningScenario.generateSharedCatalog(LabSplit.CALIBRATION, 200, LabProfile.FOCUSED, key)
        val b = SyntheticListeningScenario.generateSharedCatalog(LabSplit.VALIDATION, 200, LabProfile.MULTI_CLUSTER, key)
        val c = SyntheticListeningScenario.generateSharedCatalog(LabSplit.HOLDOUT, 200, LabProfile.DRIFT, key)
        assertEquals(a.catalog, b.catalog)
        assertEquals(a.catalog, c.catalog)
        assertEquals(48, a.catalog.size)
        assertNotEquals(a.observedBefore(SyntheticListeningScenario.END),
            b.observedBefore(SyntheticListeningScenario.END))
        assertNotEquals(a.observedBefore(SyntheticListeningScenario.END),
            c.observedBefore(SyntheticListeningScenario.END))
        val repeat = SyntheticListeningScenario.generateSharedCatalog(LabSplit.CALIBRATION, 200, LabProfile.FOCUSED, key)
        assertEquals(a.observedBefore(SyntheticListeningScenario.END), repeat.observedBefore(SyntheticListeningScenario.END))
        val other = SyntheticListeningScenario.generateSharedCatalog(
            LabSplit.CALIBRATION, 200, LabProfile.FOCUSED, LabSharedCatalogKey(12346L))
        assertTrue(a.catalog.map { it.recordingId }.toSet().intersect(other.catalog.map { it.recordingId }.toSet()).isEmpty())
        assertTrue(a.catalog.map { it.artistId }.toSet().intersect(other.catalog.map { it.artistId }.toSet()).isEmpty())
        assertTrue(a.catalog.map { it.releaseId }.toSet().intersect(other.catalog.map { it.releaseId }.toSet()).isEmpty())
        val legacy = SyntheticListeningScenario.generate(LabSplit.CALIBRATION, 200, LabProfile.FOCUSED)
        assertTrue(legacy.catalog.all { it.recordingId.startsWith("lab-recording-") })
        assertTrue(a.catalog.map { it.recordingId }.toSet().intersect(legacy.catalog.map { it.recordingId }.toSet()).isEmpty())
    }

    @Test
    fun trainingCorpusContainsOnlyCausalObservedHistoriesAndVoluntaryRatings() {
        val key = LabSharedCatalogKey(12345L)
        val specs = (0 until 15).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val cutoff = SyntheticListeningScenario.DRIFT_AT
        val corpus = buildLabCollaborativeTrainingCorpus(key, specs, cutoff)
        assertEquals(48, corpus.recordingIds.size)
        assertEquals(15, corpus.listeners.size)
        assertEquals(840, corpus.listeners.sumOf { it.observations.size })
        assertEquals(corpus, buildLabCollaborativeTrainingCorpus(key, specs.reversed(), cutoff))
        corpus.listeners.zip(specs).forEach { (history, spec) ->
            assertTrue(history.observations.all { it.endedAt < cutoff && it.recordingId in corpus.recordingIds })
            assertTrue(history.ratings.all { action ->
                action.at < cutoff && history.observations.any { it.recordingId == action.recordingId && it.endedAt == action.at }
            })
            if (spec.ratingMode == LabRatingMode.NONE) assertTrue(history.ratings.isEmpty())
        }
        assertTrue(corpus.listeners.any { it.ratings.isNotEmpty() })
        val later = buildLabCollaborativeTrainingCorpus(key, specs, SyntheticListeningScenario.END)
        for ((before, after) in corpus.listeners.zip(later.listeners)) {
            assertEquals(before.observations, after.observations.take(before.observations.size))
            assertEquals(before.ratings, after.ratings.take(before.ratings.size))
        }
    }

    @Test
    fun trainingRejectsEvaluationSplitsAndRepeatedListenerSeeds() {
        val key = LabSharedCatalogKey(1)
        val spec = LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 201, LabProfile.FOCUSED, LabRatingMode.ACTIVE)
        val cutoff = SyntheticListeningScenario.DRIFT_AT
        for (bad in listOf(listOf(spec, spec.copy(profile = LabProfile.DRIFT)),
            listOf(spec.copy(split = LabSplit.VALIDATION)), listOf(spec.copy(split = LabSplit.HOLDOUT)))) {
            try {
                buildLabCollaborativeTrainingCorpus(key, bad, cutoff)
                fail("Training admitted repeated or evaluation-only listener")
            } catch (_: IllegalArgumentException) { }
        }
    }
}
