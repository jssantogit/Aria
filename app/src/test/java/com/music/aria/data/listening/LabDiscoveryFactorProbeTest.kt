package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabDiscoveryFactorProbeTest {
    @Test fun supportControlAndFactorsUseIdenticalUnseenCandidatesAndAbstainWithoutHistory() {
        val catalog = LabSharedCatalogKey(12345L)
        val cutoff = SyntheticListeningScenario.DRIFT_AT
        val model = LabLatentFactorModel(catalog, cutoff, LabLatentFactorPolicy(dimensions = 2),
            mapOf("seed" to listOf(1.0, 0.0), "similar" to listOf(1.0, 0.0), "different" to listOf(-1.0, 0.0)),
            mapOf("seed" to 2, "similar" to 2, "different" to 3), 7, null, null)
        val ids = model.itemFactors.keys + "unsupported"
        val probe = LabDiscoveryFactorProbe(model)
        val at = cutoff + SyntheticListeningScenario.DAY
        val empty = probe.rank(LabDecisionRequest(at, ids, emptyList()))
        assertEquals(4, empty.unseenCount)
        assertTrue(empty.factorOrder.isEmpty())
        assertTrue(empty.supportOrder.isEmpty())
        val first = LabObservation("seed", cutoff - 2000, cutoff - 1000, true, LabOutcome.COMPLETED)
        val request = LabDecisionRequest(at, ids, listOf(first), listOf(LabRatingAction("seed", first.endedAt, 5.0)))
        val result = probe.rank(request)
        assertEquals(3, result.unseenCount)
        assertEquals(listOf("different", "similar"), result.supportOrder)
        assertEquals(listOf("similar", "different"), result.factorOrder)
        assertEquals(result, probe.rank(request.copy(eligible = ids.reversed().toSet())))
        assertEquals(2, probe.rank(request.copy(ratingActions = request.ratingActions +
            LabRatingAction("similar", cutoff, 4.0))).unseenCount)
    }

    @Test fun supportAndConditionalMetricsPreserveAbstentionsAndMissingTargets() {
        val start = SyntheticListeningScenario.START
        val ids = setOf("a", "b", "c", "d")
        val events = listOf("a", "b", "c", "d").mapIndexed { i, id ->
            LabObservation(id, start + i * 1_000_000L, start + i * 1_000_000L + 180_000L, true, LabOutcome.COMPLETED)
        }
        val result = labDiscoveryFactorReplay(events, emptyList(), ids, start, events.last().endedAt + 1, k = 1) { req ->
            assertTrue(req.observed.all { it.endedAt < req.cutoff })
            val remaining = req.eligible - req.observed.map { it.recordingId }.toSet()
            val order = when (req.observed.size) {
                0 -> emptyList()
                1 -> listOf("c", "d")
                2 -> listOf("d", "c")
                else -> listOf("d")
            }
            LabDiscoveryFactorRanking(remaining.size, order, order.reversed())
        }
        assertEquals(4, result.unseenTargets)
        assertEquals(2, result.supportedTargets)
        assertEquals(1, result.noSupportedPool)
        assertEquals(1, result.unsupportedTarget)
        assertEquals(0.5, requireNotNull(result.matched.referenceHitAtK), 0.0)
        assertEquals(1.0, requireNotNull(result.matched.challengerHitAtK), 0.0)
        assertEquals(0.75, requireNotNull(result.matched.uniformHitAtK), 0.0)
        try {
            labDiscoveryFactorReplay(events, emptyList(), ids, start, events.last().endedAt + 1) {
                LabDiscoveryFactorRanking(4, listOf("a"), listOf("b"))
            }
            fail("Unmatched support accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun frozenFactorProbeAcrossTwoCalibrationWorlds() {
        val cutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val start = cutoff + 7 * SyntheticListeningScenario.DAY
        val end = SyntheticListeningScenario.END
        var cells = 0
        for ((world, ordinals) in listOf(12345L to listOf(380, 381), 67890L to listOf(382, 383))) {
            val catalog = LabSharedCatalogKey(world)
            val model = LabLatentFactorTrainer().train(buildLabCollaborativeTrainingCorpus(catalog, specs, cutoff))
            val frozen = LabFactorArtifactCodec.encode(model)
            val probe = LabDiscoveryFactorProbe(model)
            for (key in LabMatrixPlan(LabSplit.CALIBRATION, ordinals).keys()) {
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val ids = scenario.catalog.mapTo(hashSetOf()) { it.recordingId }
                val events = scenario.observedBefore(end)
                val ratings = mutableListOf<LabRatingAction>()
                events.forEachIndexed { i, event ->
                    scenario.ratingAfter(event, events.take(i), ratings, key.ratingMode)?.let(ratings::add)
                }
                val result = labDiscoveryFactorReplay(events, ratings, ids, start, end, rank = probe::rank)
                assertEquals(result.unseenTargets, result.supportedTargets + result.noSupportedPool + result.unsupportedTarget)
                val d = result.matched
                assertEquals(result.supportedTargets, d.choices)
                val t = d.transitions
                println(listOf("ARIA_DISCOVERY_FACTOR_V1", world, key.ordinal, key.profile, key.ratingMode,
                    result.unseenTargets, result.supportedTargets, result.noSupportedPool, result.unsupportedTarget,
                    result.meanUnseenPool, d.meanPoolSize, d.poolsAtMostK,
                    d.uniformHitAtK, d.uniformMrrAtK, d.uniformDiscountedHitAtK,
                    d.referenceHitAtK, d.challengerHitAtK, d.referenceMrrAtK, d.challengerMrrAtK,
                    d.referenceDiscountedHitAtK, d.challengerDiscountedHitAtK,
                    t.bothHit, t.gainedHit, t.lostHit, t.bothMiss, t.rankWins, t.rankTies, t.rankLosses)
                    .joinToString(",") { it?.toString() ?: "" })
                cells++
            }
            assertArrayEquals(frozen, LabFactorArtifactCodec.encode(model))
        }
        assertEquals(60, cells)
    }
}
