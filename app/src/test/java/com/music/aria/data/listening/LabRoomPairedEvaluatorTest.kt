package com.music.aria.data.listening

import android.app.Application
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LabRoomPairedEvaluatorTest {
    @Test
    fun twoIndependentProductionArmsHaveIdenticalResultsIncludingStars() = runTest {
        val key = LabComparisonKey(LabSplit.VALIDATION, 31, LabProfile.DRIFT, LabRatingMode.ACTIVE)
        val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
        val credits = scenario.catalog.associate { it.recordingId to it.artistId }
        val context = RuntimeEnvironment.getApplication()
        val reference = LabRoomBaselineArm.open(context, credits)
        try {
            val challenger = LabRoomBaselineArm.open(context, credits)
            try {
                val result = LabPairedEvaluator().compare(
                    key, SyntheticListeningScenario.DRIFT_AT, 8,
                    reference = { reference::rank },
                    challenger = { challenger::rank },
                )
                assertEquals(result.reference, result.challenger)
                assertEquals(0.0, result.precisionDelta, 0.0)
                assertEquals(0.0, requireNotNull(result.ndcgDelta), 0.0)
                assertEquals(8, result.reference.exposures)
                assertEquals(8, result.reference.definedNdcgCount)
            } finally { challenger.close() }
        } finally { reference.close() }
    }

    @Test
    fun productionBaselineAndStarsOnlyControlCanBeComparedWithoutAssumingWinner() = runTest {
        val key = LabComparisonKey(LabSplit.VALIDATION, 32, LabProfile.MULTI_CLUSTER, LabRatingMode.SPARSE)
        val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
        val arm = LabRoomBaselineArm.open(
            RuntimeEnvironment.getApplication(),
            scenario.catalog.associate { it.recordingId to it.artistId },
        )
        try {
            val result = LabPairedEvaluator().compare(
                key, SyntheticListeningScenario.DRIFT_AT, 8,
                reference = LabControlPolicies::explicitStars,
                challenger = { arm::rank },
            )
            assertEquals(8, result.reference.exposures)
            assertEquals(8, result.challenger.exposures)
            assertTrue(result.precisionDelta in -1.0..1.0)
            assertTrue(requireNotNull(result.ndcgDelta) in -1.0..1.0)
            println("RecommendationLab paired profile=${key.profile} split=${key.split} " +
                "ordinal=${key.ordinal} ratingMode=${key.ratingMode} " +
                "reference=explicit-stars challenger=production-baseline " +
                "referenceSummary=${result.reference} challengerSummary=${result.challenger}")
        } finally { arm.close() }
    }

    @Test
    fun productionMatrixSmokeCoversAllProfilesAndRatingModes() = runTest {
        val plan = LabMatrixPlan(LabSplit.VALIDATION, listOf(43))
        val evaluator = LabPairedEvaluator()
        val report = LabMatrixEvaluator().run(plan) { key ->
            val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
            val arm = LabRoomBaselineArm.open(
                RuntimeEnvironment.getApplication(),
                scenario.catalog.associate { it.recordingId to it.artistId },
            )
            try {
                evaluator.compare(
                    key, SyntheticListeningScenario.DRIFT_AT, 2,
                    reference = LabControlPolicies::explicitStars,
                    challenger = { arm::rank },
                )
            } finally { arm.close() }
        }
        assertEquals(15, report.rows.size)
        assertEquals(15, report.strata.size)
        assertTrue(report.rows.all { it.reference.exposures == 2 && it.challenger.exposures == 2 })
        assertTrue(report.rows.filter { it.key.ratingMode == LabRatingMode.NONE }.all {
            it.reference.ratingActions == 0 && it.challenger.ratingActions == 0
        })
        // Diagnostic experiment: report outcomes without tuning on this run or asserting a winner.
        println("RecommendationLab matrix reference=explicit-stars challenger=production-baseline " +
            "start=${SyntheticListeningScenario.DRIFT_AT} steps=2 k=10")
        report.metricLines("stars-vs-production", SyntheticListeningScenario.DRIFT_AT, 2).forEach(::println)
    }

    @Test
    fun explicitEntityFeedbackIsReplayedThroughNativeDaoInBothIndependentArms() = runTest {
        val key = LabComparisonKey(LabSplit.VALIDATION, 51, LabProfile.DRIFT, LabRatingMode.ACTIVE, includeEntityRatings = true)
        val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
        val credits = scenario.catalog.associate { it.recordingId to it.artistId }
        val releases = scenario.catalog.associate { it.recordingId to it.releaseId }
        val context = RuntimeEnvironment.getApplication()
        val a = LabRoomBaselineArm.open(context, credits, releases)
        try {
            val b = LabRoomBaselineArm.open(context, credits, releases)
            try {
                var artistActions = 0
                var albumActions = 0
                val paired = LabPairedEvaluator().compare(
                    key, SyntheticListeningScenario.DRIFT_AT, 8,
                    reference = {
                        { request ->
                            artistActions = request.entityRatingActions.count { it.kind == LabEntityKind.ARTIST }
                            albumActions = request.entityRatingActions.count { it.kind == LabEntityKind.ALBUM }
                            a.rank(request)
                        }
                    },
                    challenger = { b::rank },
                )
                assertEquals(paired.reference, paired.challenger)
                assertEquals(8, paired.reference.exposures)
                assertTrue(artistActions > 0)
                assertTrue(albumActions > 0)
            } finally { b.close() }
        } finally { a.close() }
    }

    @Test
    fun relationshipPriorCalibrationIsPairedAgainstTheSameNativeStarsPolicy() = runTest {
        // Predeclared calibration seed; never tune using holdout or claim a winner here.
        val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(63), includeEntityRatings = true)
        val evaluator = LabPairedEvaluator()
        val context = RuntimeEnvironment.getApplication()
        val report = LabMatrixEvaluator().run(plan) { key ->
            val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
            val credits = scenario.catalog.associate { it.recordingId to it.artistId }
            val releases = scenario.catalog.associate { it.recordingId to it.releaseId }
            val base = LabRoomBaselineArm.open(context, credits, releases, LabRoomPolicy.NATIVE_STARS)
            try {
                val graph = LabRoomBaselineArm.open(context, credits, releases, LabRoomPolicy.NATIVE_STARS_WITH_RELATIONSHIPS)
                try {
                    evaluator.compare(
                        key, SyntheticListeningScenario.DRIFT_AT, 4,
                        reference = { base::rank },
                        challenger = { graph::rank },
                    )
                } finally { graph.close() }
            } finally { base.close() }
        }
        assertEquals(15, report.rows.size)
        assertTrue(report.rows.all { it.reference.exposures == 4 && it.challenger.exposures == 4 })
        assertTrue(report.rows.filter { it.key.ratingMode == LabRatingMode.NONE }.all {
            it.reference == it.challenger
        })
        report.metricLines("stars-vs-relationships", SyntheticListeningScenario.DRIFT_AT, 4).forEach(::println)
    }

    @Test
    fun longitudinalDriftCalibrationMeasuresAdaptationAcrossThreeIndependentSeeds() = runTest {
        val plan = LabMatrixPlan(
            LabSplit.CALIBRATION, listOf(70, 71, 72), profiles = listOf(LabProfile.DRIFT),
        )
        val evaluator = LabPairedEvaluator()
        val report = LabMatrixEvaluator().run(plan) { key ->
            val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
            val arm = LabRoomBaselineArm.open(
                RuntimeEnvironment.getApplication(),
                scenario.catalog.associate { it.recordingId to it.artistId },
            )
            try {
                evaluator.compare(key, SyntheticListeningScenario.DRIFT_AT, 16,
                    reference = LabControlPolicies::explicitStars, challenger = { arm::rank })
            } finally { arm.close() }
        }
        assertEquals(9, report.rows.size)
        assertTrue(report.rows.all { it.reference.exposures == 16 && it.challenger.exposures == 16 })
        report.metricLines("stars-vs-production-drift", SyntheticListeningScenario.DRIFT_AT, 16)
            .forEach(::println)
    }

    @Test
    fun isolatedArmRejectsRewrittenHistoryAndFutureRatingBeforeIngestion() = runTest {
        val scenario = SyntheticListeningScenario.generate(LabSplit.VALIDATION, 33, LabProfile.FOCUSED)
        val credits = scenario.catalog.associate { it.recordingId to it.artistId }
        val arm = LabRoomBaselineArm.open(RuntimeEnvironment.getApplication(), credits)
        try {
            val cutoff = SyntheticListeningScenario.START + SyntheticListeningScenario.DAY
            val observed = scenario.observedBefore(cutoff)
            val original = LabDecisionRequest(cutoff, credits.keys, observed)
            val ranking = arm.rank(original)
            assertEquals(ranking, arm.rank(original))
            try {
                arm.rank(original.copy(observed = observed.drop(1)))
                fail("History rewrite accepted")
            } catch (_: IllegalArgumentException) { }
            try {
                arm.rank(original.copy(ratingActions = listOf(LabRatingAction(credits.keys.first(), cutoff + 1, 5.0))))
                fail("Future rating accepted")
            } catch (_: IllegalArgumentException) { }
            assertEquals(ranking, arm.rank(original))
        } finally { arm.close() }
    }

    /** Same native Room stores, eligibility, catalog metadata and causal feedback in both arms.
     *  Only the multi-interest adjustment differs. No assumption of improvement.
     */
    @Test
    fun multiInterestRoomClosedLoopMeasuresAdaptationAcrossIndependentDriftSeeds() = runTest {
        val plan = LabMatrixPlan(
            split = LabSplit.CALIBRATION,
            ordinals = listOf(91, 92),
            profiles = listOf(LabProfile.DRIFT),
        )
        val evaluator = LabPairedEvaluator()
        val report = LabMatrixEvaluator().run(plan) { key ->
            val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
            val credits = scenario.catalog.associate { it.recordingId to it.artistId }
            val metadata = scenario.catalog.associate { it.recordingId to labSemanticEvidence(it) }
            val context = RuntimeEnvironment.getApplication()
            val reference = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.NATIVE_STARS, metadata = metadata)
            try {
                val challenger = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.NATIVE_STARS_WITH_TASTE_PROFILES, metadata = metadata)
                try {
                    evaluator.compare(key, SyntheticListeningScenario.DRIFT_AT, 32,
                        reference = { reference::rank }, challenger = { challenger::rank })
                } finally { challenger.close() }
            } finally { reference.close() }
        }
        assertEquals(6, report.rows.size)
        assertTrue(report.rows.all {
            it.reference.exposures == 32 && it.challenger.exposures == 32 &&
                it.reference.meanNdcg != null && it.challenger.meanNdcg != null
        })
        report.metricLines("stars-vs-taste-drift", SyntheticListeningScenario.DRIFT_AT, 32).forEach(::println)
    }


    @Test
    fun earlyPersonalDiscoveryStartsAfterFirstWeekOfHistory() = runTest {
        val start = SyntheticListeningScenario.START + 7 * SyntheticListeningScenario.DAY
        val end = SyntheticListeningScenario.DRIFT_AT
        var cells = 0
        for ((world, ordinal) in listOf(12345L to 391, 67890L to 392)) {
            val catalog = LabSharedCatalogKey(world)
            for (key in LabMatrixPlan(LabSplit.CALIBRATION, listOf(ordinal)).keys()) {
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.CLEAN)
                val observed = scenario.observedBefore(end)
                val actions = mutableListOf<LabRatingAction>()
                observed.forEachIndexed { index, event ->
                    scenario.ratingAfter(event, observed.take(index), actions, key.ratingMode)?.let(actions::add)
                }
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits, metadata = metadata)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_CONTENT, metadata = metadata)
                    try {
                        val pair = LabManualReplay.compare(observed, actions, credits.keys, start, end,
                            reference = reference::rank, challenger = challenger::rank)
                        val d = pair.discovery
                        val unseen = pair.familiarity.getValue(LabManualChoiceFamiliarity.NO_PRIOR_OBSERVATION)
                        assertEquals(d.choices, unseen.reference.choices)
                        assertEquals(d.choices, unseen.challenger.choices)
                        assertEquals(28, pair.reference.observedChoices + pair.reference.unselectedAutomatic +
                            pair.reference.unselectedIncomplete)
                        val t = d.transitions
                        println(listOf("ARIA_PERSONAL_DISCOVERY_V1", world, ordinal, key.profile, key.ratingMode,
                            d.choices, d.poolsAtMostK, d.meanPoolSize, d.uniformHitAtK, d.uniformMrrAtK,
                            d.uniformDiscountedHitAtK, d.referenceHitAtK, d.challengerHitAtK,
                            d.referenceMrrAtK, d.challengerMrrAtK, d.referenceDiscountedHitAtK,
                            d.challengerDiscountedHitAtK, t.bothHit, t.gainedHit, t.lostHit, t.bothMiss,
                            t.rankWins, t.rankTies, t.rankLosses, unseen.reference.hitRateAtK, unseen.challenger.hitRateAtK)
                            .joinToString(",") { it?.toString() ?: "" })
                        cells++
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
        }
        assertEquals(30, cells)
    }

    @Test
    fun prioritizedDiscoveryRetainsTheEntireUnratedUnseenPool() = runTest {
        val start = SyntheticListeningScenario.START + 7 * SyntheticListeningScenario.DAY
        val end = SyntheticListeningScenario.DRIFT_AT
        var cells = 0
        for ((world, ordinal) in listOf(12345L to 402, 67890L to 403)) {
            val catalog = LabSharedCatalogKey(world)
            for (key in LabMatrixPlan(LabSplit.CALIBRATION, listOf(ordinal)).keys()) {
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.CLEAN)
                val observed = scenario.observedBefore(end)
                val actions = mutableListOf<LabRatingAction>()
                observed.forEachIndexed { index, event ->
                    scenario.ratingAfter(event, observed.take(index), actions, key.ratingMode)?.let(actions::add)
                }
                val arm = LabRoomBaselineArm.open(RuntimeEnvironment.getApplication(), credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES, metadata = metadata,
                    captureDiscoveryLane = true)
                try {
                    var last: LabDecisionRequest? = null
                    var decisions = 0
                    var changed = 0
                    var empty = 0
                    var offered = 0
                    val pair = LabManualReplay.compare(observed, actions, credits.keys, start, end,
                        reference = { request ->
                            check(last == null)
                            val ranking = arm.rank(request)
                            val seen = request.observed.mapTo(hashSetOf()) { it.recordingId }
                            val current = request.ratingActions.associate { it.recordingId to it.value }
                            val full = ranking.filter { it !in seen && current[it] == null }
                            val priority = arm.personalDiscoveryPriority
                            assertEquals(full.size, priority.size)
                            assertEquals(full.toSet(), priority.toSet())
                            assertEquals(arm.personalDiscoveryLane, priority.take(arm.personalDiscoveryLane.size))
                            if (priority != full) changed++
                            if (priority.isEmpty()) empty++
                            offered += priority.size
                            decisions++
                            last = request
                            ranking
                        },
                        challenger = { request ->
                            assertEquals(last, request)
                            last = null
                            arm.personalDiscoveryPriority.toList()
                        })
                    assertNull(last)
                    assertEquals(pair.reference.observedChoices, decisions)
                    val unseen = pair.familiarity.getValue(LabManualChoiceFamiliarity.NO_PRIOR_OBSERVATION)
                    val d = pair.discovery
                    assertEquals(d.choices, unseen.reference.choices)
                    assertEquals(d.choices, unseen.challenger.choices)
                    assertEquals(d.choices, unseen.reference.rankedChoices)
                    // All current ratings in this fixture arise after observations.
                    assertEquals(d.choices, unseen.challenger.rankedChoices)
                    assertEquals(d.choices, pair.challenger.rankedChoices)
                    val t = d.transitions
                    println(listOf("ARIA_PERSONAL_PRIORITY_V1", world, ordinal, key.profile, key.ratingMode,
                        decisions, changed, empty, offered, d.choices, d.poolsAtMostK, d.meanPoolSize,
                        d.uniformHitAtK, d.uniformMrrAtK, d.uniformDiscountedHitAtK,
                        d.referenceHitAtK, d.challengerHitAtK, d.referenceMrrAtK, d.challengerMrrAtK,
                        d.referenceDiscountedHitAtK, d.challengerDiscountedHitAtK,
                        t.bothHit, t.gainedHit, t.lostHit, t.bothMiss, t.rankWins, t.rankTies, t.rankLosses)
                        .joinToString(",") { it?.toString() ?: "" })
                    cells++
                } finally { arm.close() }
            }
        }
        assertEquals(30, cells)
    }

    @Test
    fun evidenceQualifiedDiscoveryLaneUsesSameRankWithoutFutureFeedback() = runTest {
        val start = SyntheticListeningScenario.START + 7 * SyntheticListeningScenario.DAY
        val end = SyntheticListeningScenario.DRIFT_AT
        var cells = 0
        for ((world, ordinal) in listOf(12345L to 396, 67890L to 397)) {
            val catalog = LabSharedCatalogKey(world)
            for (key in LabMatrixPlan(LabSplit.CALIBRATION, listOf(ordinal)).keys()) {
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.CLEAN)
                val observed = scenario.observedBefore(end)
                val actions = mutableListOf<LabRatingAction>()
                observed.forEachIndexed { index, event ->
                    scenario.ratingAfter(event, observed.take(index), actions, key.ratingMode)?.let(actions::add)
                }
                val arm = LabRoomBaselineArm.open(RuntimeEnvironment.getApplication(), credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES, metadata = metadata,
                    captureDiscoveryLane = true)
                try {
                    var last: LabDecisionRequest? = null
                    var decisions = 0
                    var empty = 0
                    var offered = 0
                    val pair = LabManualReplay.compare(observed, actions, credits.keys, start, end,
                        reference = { request ->
                            check(last == null)
                            val ranking = arm.rank(request)
                            val lane = arm.personalDiscoveryLane
                            assertEquals(ranking.filter { it in lane.toSet() }, lane)
                            assertTrue(lane.none { id -> request.observed.any { it.recordingId == id } })
                            val current = request.ratingActions.associate { it.recordingId to it.value }
                            assertTrue(lane.all { current[it] == null })
                            last = request
                            decisions++
                            if (lane.isEmpty()) empty++
                            offered += lane.size
                            ranking
                        },
                        challenger = { request ->
                            // Pure projection of the same snapshot, not a second
                            // stateful policy call or counterfactual history.
                            assertEquals(last, request)
                            last = null
                            arm.personalDiscoveryLane.toList()
                        })
                    assertNull(last)
                    assertEquals(pair.reference.observedChoices, decisions)
                    val unseen = pair.familiarity.getValue(LabManualChoiceFamiliarity.NO_PRIOR_OBSERVATION)
                    val d = pair.discovery
                    assertEquals(d.choices, unseen.reference.choices)
                    assertEquals(d.choices, unseen.challenger.choices)
                    assertEquals(d.choices, unseen.reference.rankedChoices)
                    assertTrue(unseen.challenger.rankedChoices in 0..d.choices)
                    assertEquals(unseen.challenger.rankedChoices, pair.challenger.rankedChoices)
                    val t = d.transitions
                    println(listOf("ARIA_PERSONAL_LANE_V1", world, ordinal, key.profile, key.ratingMode,
                        decisions, empty, offered, d.choices, unseen.challenger.rankedChoices, d.poolsAtMostK,
                        d.meanPoolSize, d.uniformHitAtK, d.uniformMrrAtK, d.uniformDiscountedHitAtK,
                        d.referenceHitAtK, d.challengerHitAtK, d.referenceMrrAtK, d.challengerMrrAtK,
                        d.referenceDiscountedHitAtK, d.challengerDiscountedHitAtK,
                        t.bothHit, t.gainedHit, t.lostHit, t.bothMiss, t.rankWins, t.rankTies, t.rankLosses)
                        .joinToString(",") { it?.toString() ?: "" })
                    cells++
                } finally { arm.close() }
            }
        }
        assertEquals(30, cells)
    }

    @Test
    fun temporaryManualContextIsEvaluatedBeforeAndAfterNewObservedChoices() = runTest {
        val evaluator = LabPairedEvaluator()
        var cells = 0
        // Separate calibration listeners; no holdout or latent shift signal enters the policy.
        for ((world, ordinal, offset) in listOf(Triple(12345L, 398, 0), Triple(67890L, 399, 0),
            Triple(12345L, 400, 2), Triple(67890L, 401, 2))) {
            val start = SyntheticListeningScenario.DRIFT_AT + offset * SyntheticListeningScenario.DAY
            val catalog = LabSharedCatalogKey(world)
            val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(ordinal))
            val report = LabMatrixEvaluator().run(plan) { key ->
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.CLEAN)
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES, metadata = metadata)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES, metadata = metadata,
                        useManualContext = true)
                    try {
                        val result = evaluator.compareSharedCatalogWithPersonalDiagnostics(key, catalog, start, 8,
                            reference = { reference::rank }, challenger = { challenger::rank })
                        assertEquals(0, reference.personalContextSupportedDecisions)
                        assertEquals(0, reference.personalContextScoreChangedDecisions)
                        assertEquals(0, reference.personalContextOrderChangedDecisions)
                        val supported = challenger.personalContextSupportedDecisions
                        val scoreChanged = challenger.personalContextScoreChangedDecisions
                        val orderChanged = challenger.personalContextOrderChangedDecisions
                        assertTrue(supported in 0..8)
                        assertTrue(scoreChanged in 0..supported)
                        assertTrue(orderChanged in 0..scoreChanged)
                        if (orderChanged == 0) {
                            assertEquals(result.relevance.reference, result.relevance.challenger)
                            assertEquals(result.reference, result.challenger)
                        }
                        val a = result.reference
                        val b = result.challenger
                        val pair = result.relevance
                        println(listOf("ARIA_PERSONAL_CONTEXT_V1", world, ordinal, key.profile, key.ratingMode, 8,
                            offset, supported, scoreChanged, orderChanged,
                            pair.reference.meanNdcg, pair.challenger.meanNdcg, pair.ndcgDelta,
                            pair.reference.meanPrecision, pair.challenger.meanPrecision, pair.precisionDelta,
                            a.relevantExposures, b.relevantExposures,
                            a.firstHalfRelevant, b.firstHalfRelevant, a.secondHalfRelevant, b.secondHalfRelevant,
                            a.sustainedRelevantAt, b.sustainedRelevantAt, a.unseenExposures, b.unseenExposures,
                            a.unseenRelevantExposures, b.unseenRelevantExposures,
                            a.unseenRelevantCompletions, b.unseenRelevantCompletions)
                            .joinToString(",") { it?.toString() ?: "" })
                        cells++
                        result.relevance
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertEquals(15, report.rows.size)
            report.metricLines("personal-aggregate-vs-manual-context", start, 8).forEach(::println)
        }
        assertEquals(60, cells)
    }

    @Test
    fun boundedPersonalRecoveryUsesOnlyObservedAutomaticSkips() = runTest {
        val start = SyntheticListeningScenario.DRIFT_AT
        val evaluator = LabPairedEvaluator()
        var cells = 0
        for ((world, ordinal) in listOf(12345L to 394, 67890L to 395)) {
            val catalog = LabSharedCatalogKey(world)
            val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(ordinal))
            val report = LabMatrixEvaluator().run(plan) { key ->
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.CLEAN)
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES, metadata = metadata)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES, metadata = metadata,
                        recoverPersonalSession = true)
                    try {
                        val result = evaluator.compareSharedCatalogWithPersonalDiagnostics(key, catalog, start, 8,
                            reference = { reference::rank }, challenger = { challenger::rank })
                        assertEquals(0, reference.personalRecoveryPromotions)
                        val promotions = challenger.personalRecoveryPromotions
                        assertTrue(promotions in 0..8)
                        if (promotions == 0) {
                            assertEquals(result.relevance.reference, result.relevance.challenger)
                            assertEquals(result.reference, result.challenger)
                        }
                        val a = result.reference
                        val b = result.challenger
                        println(listOf("ARIA_PERSONAL_RECOVERY_V1", world, ordinal, key.profile, key.ratingMode, 8,
                            promotions, a.relevantExposures, b.relevantExposures,
                            a.firstHalfRelevant, b.firstHalfRelevant, a.secondHalfRelevant, b.secondHalfRelevant,
                            a.sustainedRelevantAt, b.sustainedRelevantAt, a.unseenExposures, b.unseenExposures,
                            a.unseenRelevantExposures, b.unseenRelevantExposures,
                            a.unseenRelevantCompletions, b.unseenRelevantCompletions)
                            .joinToString(",") { it?.toString() ?: "" })
                        cells++
                        result.relevance
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertEquals(15, report.rows.size)
            report.metricLines("personal-aggregate-vs-recovery", start, 8).forEach(::println)
        }
        assertEquals(30, cells)
    }

    @Test
    fun nativeAggregatePersonalModelMatchesRawReplayBelowSeedCap() = runTest {
        val catalog = LabSharedCatalogKey(12345L)
        val start = SyntheticListeningScenario.DRIFT_AT
        val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(393))
        val evaluator = LabPairedEvaluator()
        for (condition in listOf(
            LabMetadataCondition.CLEAN, LabMetadataCondition.SPARSE,
            LabMetadataCondition.NOISY, LabMetadataCondition.ABSENT,
        )) {
            val report = LabMatrixEvaluator().run(plan) { key ->
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, condition)
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_CONTENT, metadata = metadata)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES, metadata = metadata)
                    try {
                        val expected = mutableListOf<List<String>>()
                        var index = 0
                        val compared = evaluator.compareSharedCatalog(key, catalog, start, 8,
                            reference = { { request -> reference.rank(request).also { expected.add(it) } } },
                            challenger = { { request -> challenger.rank(request).also { ranking ->
                                assertEquals(expected[index++], ranking)
                            } } })
                        assertEquals(8, index)
                        compared
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertEquals(15, report.rows.size)
            assertTrue(report.rows.all { it.reference == it.challenger })
        }
    }

    @Test
    fun personalContentLearningWorksWithoutOtherListenersAcrossMetadataConditions() = runTest {
        val catalog = LabSharedCatalogKey(12345L)
        val start = SyntheticListeningScenario.DRIFT_AT
        val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(390))
        val evaluator = LabPairedEvaluator()
        for (condition in listOf(
            LabMetadataCondition.CLEAN, LabMetadataCondition.SPARSE,
            LabMetadataCondition.NOISY, LabMetadataCondition.ABSENT,
        )) {
            val report = LabMatrixEvaluator().run(plan) { key ->
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, condition)
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits, metadata = metadata)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_CONTENT, metadata = metadata)
                    try {
                        evaluator.compareSharedCatalogWithPersonalDiagnostics(key, catalog, start, 8,
                            reference = { reference::rank }, challenger = { challenger::rank }).let { result ->
                            println(result.metricLine(condition.name.lowercase(java.util.Locale.ROOT)))
                            result.relevance
                        }
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertEquals(15, report.rows.size)
            assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
            if (condition == LabMetadataCondition.ABSENT) assertTrue(report.rows.all { it.reference == it.challenger })
            val experiment = when (condition) {
                LabMetadataCondition.CLEAN -> "production-vs-personal-content-clean"
                LabMetadataCondition.SPARSE -> "production-vs-personal-content-sparse"
                LabMetadataCondition.NOISY -> "production-vs-personal-content-noisy"
                LabMetadataCondition.RANDOMIZED_NOISY -> "production-vs-personal-content-randomized-noisy"
                LabMetadataCondition.ABSENT -> "production-vs-personal-content-absent"
            }
            report.metricLines(experiment, start, 8).forEach(::println)
        }
        // Strong existing single-user profile comparator, independent Room stores.
        val report = LabMatrixEvaluator().run(plan) { key ->
            val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
            val credits = scenario.catalog.associate { it.recordingId to it.artistId }
            val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.CLEAN)
            val context = RuntimeEnvironment.getApplication()
            val reference = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_CONSENSUS_TASTE_PROFILES, metadata = metadata)
            try {
                val challenger = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_CONTENT, metadata = metadata)
                try {
                    evaluator.compareSharedCatalogWithPersonalDiagnostics(key, catalog, start, 8,
                        reference = { reference::rank }, challenger = { challenger::rank }).let { result ->
                        println(result.metricLine("taste"))
                        result.relevance
                    }
                } finally { challenger.close() }
            } finally { reference.close() }
        }
        assertEquals(15, report.rows.size)
        report.metricLines("taste-vs-personal-content-clean", start, 8).forEach(::println)
    }

    @Test
    fun fullPipelineTastePriorWithDegradedMetadataUsesMatchedIndependentArms() = runTest {
        val plan = LabMatrixPlan(
            split = LabSplit.CALIBRATION,
            ordinals = listOf(101),
            profiles = listOf(LabProfile.DRIFT, LabProfile.MULTI_CLUSTER),
        )
        val evaluator = LabPairedEvaluator()
        for (condition in listOf(
            LabMetadataCondition.CLEAN, LabMetadataCondition.SPARSE,
            LabMetadataCondition.NOISY, LabMetadataCondition.ABSENT,
        )) {
            val report = LabMatrixEvaluator().run(plan) { key ->
                val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, condition)
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_BASELINE, metadata = metadata)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_TASTE_PROFILES, metadata = metadata)
                    try {
                        evaluator.compare(key, SyntheticListeningScenario.DRIFT_AT, 8,
                            reference = { reference::rank }, challenger = { challenger::rank })
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertEquals(6, report.rows.size)
            assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
            if (condition == LabMetadataCondition.ABSENT) {
                assertTrue(report.rows.all { it.reference == it.challenger })
            }
            val experiment = when (condition) {
                LabMetadataCondition.CLEAN -> "production-vs-taste-clean"
                LabMetadataCondition.SPARSE -> "production-vs-taste-sparse"
                LabMetadataCondition.NOISY -> "production-vs-taste-noisy"
                LabMetadataCondition.RANDOMIZED_NOISY -> "production-vs-taste-randomized-noisy"
                LabMetadataCondition.ABSENT -> "production-vs-taste-absent"
            }
            report.metricLines(experiment, SyntheticListeningScenario.DRIFT_AT, 8).forEach(::println)
        }
    }


    @Test
    fun compareInclusiveAndLeaveOneOutProfilesInTheSameFullPipeline() = runTest {
        // Distinct calibration seed; do not modify frozen earlier experiments.
        val plan = LabMatrixPlan(
            LabSplit.CALIBRATION, listOf(102),
            profiles = listOf(LabProfile.DRIFT, LabProfile.MULTI_CLUSTER),
        )
        val evaluator = LabPairedEvaluator()
        val report = LabMatrixEvaluator().run(plan) { key ->
            val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
            val credits = scenario.catalog.associate { it.recordingId to it.artistId }
            val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.CLEAN)
            val context = RuntimeEnvironment.getApplication()
            val reference = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_TASTE_PROFILES, metadata = metadata)
            try {
                val challenger = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_INDEPENDENT_TASTE_PROFILES, metadata = metadata)
                try {
                    evaluator.compare(key, SyntheticListeningScenario.DRIFT_AT, 16,
                        reference = { reference::rank }, challenger = { challenger::rank })
                } finally { challenger.close() }
            } finally { reference.close() }
        }
        assertEquals(6, report.rows.size)
        assertTrue(report.rows.all { it.reference.exposures == 16 && it.challenger.exposures == 16 })
        report.metricLines("taste-inclusive-vs-independent", SyntheticListeningScenario.DRIFT_AT, 16)
            .forEach(::println)
    }


    @Test
    fun nativeStreamingMatchesBoundedIndependentArmOnIdenticalCatalog() = runTest {
        val key = LabComparisonKey(LabSplit.CALIBRATION, 103, LabProfile.DRIFT, LabRatingMode.ACTIVE)
        val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
        val credits = scenario.catalog.associate { it.recordingId to it.artistId }
        val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.CLEAN)
        val context = RuntimeEnvironment.getApplication()
        val reference = LabRoomBaselineArm.open(context, credits,
            policyMode = LabRoomPolicy.PRODUCTION_WITH_INDEPENDENT_TASTE_PROFILES, metadata = metadata)
        try {
            val challenger = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_STREAMING_TASTE_PROFILES, metadata = metadata)
            try {
                val paired = LabPairedEvaluator().compare(key, SyntheticListeningScenario.DRIFT_AT, 8,
                    reference = { reference::rank }, challenger = { challenger::rank })
                assertEquals(paired.reference, paired.challenger)
            } finally { challenger.close() }
        } finally { reference.close() }
    }

    @Test
    fun corroborationGuardAblationUnderDegradedMetadata() = runTest {
        val plan = LabMatrixPlan(
            LabSplit.CALIBRATION, listOf(104),
            profiles = listOf(LabProfile.DRIFT, LabProfile.MULTI_CLUSTER),
        )
        val evaluator = LabPairedEvaluator()
        for (condition in listOf(LabMetadataCondition.SPARSE, LabMetadataCondition.NOISY)) {
            val report = LabMatrixEvaluator().run(plan) { key ->
                val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val metadata = labCatalogMetadata(scenario.catalog, scenario.seed, condition)
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_STREAMING_TASTE_PROFILES, metadata = metadata)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_CORROBORATED_TASTE_PROFILES, metadata = metadata)
                    try {
                        evaluator.compare(key, SyntheticListeningScenario.DRIFT_AT, 8,
                            reference = { reference::rank }, challenger = { challenger::rank })
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertEquals(6, report.rows.size)
            assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
            val experiment = if (condition == LabMetadataCondition.SPARSE)
                "taste-guard-sparse" else "taste-guard-noisy"
            report.metricLines(experiment, SyntheticListeningScenario.DRIFT_AT, 8).forEach(::println)
        }
    }


    @Test
    fun conservativeCopyAgreementAblationUsesIdenticalNoisyCatalogCopies() = runTest {
        val plan = LabMatrixPlan(
            LabSplit.CALIBRATION, listOf(105),
            profiles = listOf(LabProfile.DRIFT, LabProfile.MULTI_CLUSTER),
        )
        val evaluator = LabPairedEvaluator()
        val report = LabMatrixEvaluator().run(plan) { key ->
            val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
            val credits = scenario.catalog.associate { it.recordingId to it.artistId }
            val primary = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.NOISY)
            val secondary = labCatalogMetadata(scenario.catalog, scenario.seed, LabMetadataCondition.NOISY, copyOrdinal = 1)
            val context = RuntimeEnvironment.getApplication()
            val reference = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_STREAMING_TASTE_PROFILES,
                metadata = primary, secondaryMetadata = secondary)
            try {
                val challenger = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_CONSENSUS_TASTE_PROFILES,
                    metadata = primary, secondaryMetadata = secondary)
                try {
                    evaluator.compare(key, SyntheticListeningScenario.DRIFT_AT, 8,
                        reference = { reference::rank }, challenger = { challenger::rank })
                } finally { challenger.close() }
            } finally { reference.close() }
        }
        assertEquals(6, report.rows.size)
        assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
        report.metricLines("taste-union-vs-consensus", SyntheticListeningScenario.DRIFT_AT, 8).forEach(::println)
    }


    @Test
    fun collaborativeAndTemporalFactorsAreComparedInsideFullPipelineOnSeparateCalibrationListeners() = runTest {
        val catalog = LabSharedCatalogKey(12345L)
        val trainingCutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val model = LabLatentFactorTrainer().train(
            buildLabCollaborativeTrainingCorpus(catalog, specs, trainingCutoff))
        val frozen = model.itemFactors.mapValues { it.value.toList() }
        val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(260, 261),
            profiles = listOf(LabProfile.DRIFT, LabProfile.MULTI_CLUSTER))
        val supportPlan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(280, 281))
        require((plan.ordinals + supportPlan.ordinals).distinct().size == plan.ordinals.size + supportPlan.ordinals.size)
        require((plan.ordinals + supportPlan.ordinals).none { ordinal -> specs.any { it.ordinal == ordinal } })
        val start = trainingCutoff + 7 * SyntheticListeningScenario.DAY
        val evaluator = LabPairedEvaluator()
        for ((referenceMode, challengerMode, label) in listOf(
            Triple(LabRoomPolicy.PRODUCTION_BASELINE, LabRoomPolicy.PRODUCTION_WITH_COLLABORATIVE_FACTORS,
                "production-vs-collaborative-factors"),
            Triple(LabRoomPolicy.PRODUCTION_WITH_COLLABORATIVE_FACTORS, LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS,
                "collaborative-vs-temporal-factors"),
            Triple(LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS,
                LabRoomPolicy.PRODUCTION_WITH_SUPPORT_WEIGHTED_TEMPORAL_FACTORS,
                "temporal-vs-support-weighted-factors"),
        )) {
            val experimentPlan = if (label == "temporal-vs-support-weighted-factors") supportPlan else plan
            val report = LabMatrixEvaluator().run(experimentPlan) { key ->
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits, policyMode = referenceMode,
                    factorModel = if (referenceMode == LabRoomPolicy.PRODUCTION_BASELINE) null else model)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits, policyMode = challengerMode,
                        factorModel = model)
                    try {
                        evaluator.compareSharedCatalog(key, catalog, start, 8,
                            reference = { reference::rank }, challenger = { challenger::rank })
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertEquals(experimentPlan.keys().size, report.rows.size)
            assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
            assertEquals(frozen, model.itemFactors)
            report.metricLines(label, start, 8).forEach(::println)
        }
    }


    @Test
    fun fixedTemporalArtifactIsComparedWithNativePipelineAcrossTwoValidationWorlds() = runTest {
        val trainingCutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        // Declared before running these validation worlds. Do not select parameters from this result.
        for ((world, ordinals, label) in listOf(
            Triple(12345L, listOf(300, 301), "production-vs-temporal-validation-world1"),
            Triple(67890L, listOf(302, 303), "production-vs-temporal-validation-world2"),
        )) {
            val catalog = LabSharedCatalogKey(world)
            val corpus = buildLabCollaborativeTrainingCorpus(catalog, specs, trainingCutoff)
            val trained = LabLatentFactorTrainer().train(corpus)
            val bytes = LabFactorArtifactCodec.encode(trained)
            val model = LabFactorArtifactCodec.decode(bytes, catalog, trainingCutoff, corpus.recordingIds)
            assertEquals(trained, model)
            val plan = LabMatrixPlan(LabSplit.VALIDATION, ordinals)
            val start = trainingCutoff + 7 * SyntheticListeningScenario.DAY
            val evaluator = LabPairedEvaluator()
            val report = LabMatrixEvaluator().run(plan) { key ->
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_BASELINE)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS, factorModel = model)
                    try {
                        evaluator.compareSharedCatalog(key, catalog, start, 8,
                            reference = { reference::rank }, challenger = { challenger::rank })
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertEquals(30, report.rows.size)
            assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
            assertArrayEquals(bytes, LabFactorArtifactCodec.encode(model))
            report.metricLines(label, start, 8).forEach(::println)
        }
    }

    @Test
    fun coldItemPriorIsComparedWithFrozenTemporalFactorsUnderMetadataCorruption() = runTest {
        val catalog = LabSharedCatalogKey(12345L)
        val trainingCutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val original = buildLabCollaborativeTrainingCorpus(catalog, specs, trainingCutoff)
        val withheld = original.recordingIds.sortedBy { id ->
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(("aria-cold-item-v1|" + id).toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }.take(12).toSet()
        val corpus = original.copy(listeners = original.listeners.map { history ->
            history.copy(observations = history.observations.filterNot { it.recordingId in withheld },
                ratings = history.ratings.filterNot { it.recordingId in withheld })
        })
        val trained = LabLatentFactorTrainer().train(corpus)
        assertTrue(withheld.none { it in trained.itemFactors })
        assertTrue(trained.itemFactors.isNotEmpty())
        val frozen = trained.itemFactors.mapValues { it.value.toList() }
        val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(310))
        val start = trainingCutoff + 7 * SyntheticListeningScenario.DAY
        val evaluator = LabPairedEvaluator()
        for ((condition, label) in listOf(
            LabMetadataCondition.CLEAN to "temporal-vs-cold-prior-clean",
            LabMetadataCondition.NOISY to "temporal-vs-cold-prior-noisy",
            LabMetadataCondition.ABSENT to "temporal-vs-cold-prior-absent",
        )) {
            val targetRows = mutableListOf<LabPairedComparison>()
            val report = LabMatrixEvaluator().run(plan) { key ->
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val metadata = labCatalogMetadata(scenario.catalog, 31337L, condition)
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS,
                    factorModel = trained, metadata = metadata)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_COLD_ITEM_PRIOR,
                        factorModel = trained, metadata = metadata)
                    try {
                        val (overall, target) = evaluator.compareSharedCatalogWithTarget(key, catalog, start, 8,
                            targetSubset = withheld, reference = { reference::rank }, challenger = { challenger::rank })
                        targetRows.add(target)
                        overall
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertEquals(15, report.rows.size)
            assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
            if (condition == LabMetadataCondition.ABSENT)
                assertTrue(report.rows.all { it.reference == it.challenger })
            assertEquals(frozen, trained.itemFactors)
            report.metricLines(label, start, 8).forEach(::println)
            val targeted = LabMatrixReport(plan, targetRows)
            if (condition == LabMetadataCondition.ABSENT)
                assertTrue(targeted.rows.all { it.reference == it.challenger })
            targeted.metricLines(label.replace("cold-prior", "cold-target"), start, 8).forEach(::println)
        }
    }

    @Test
    fun sparseManualCompletionIsComparedInClosedLoopAndFixedReplay() = runTest {
        val catalog = LabSharedCatalogKey(12345L)
        val trainingCutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val model = LabLatentFactorTrainer().train(buildLabCollaborativeTrainingCorpus(catalog, specs, trainingCutoff))
        val frozen = LabFactorArtifactCodec.encode(model)
        val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(360))
        val start = trainingCutoff + 7 * SyntheticListeningScenario.DAY
        val end = SyntheticListeningScenario.END
        val evaluator = LabPairedEvaluator()
        val report = LabMatrixEvaluator().run(plan) { key ->
            val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
            val credits = scenario.catalog.associate { it.recordingId to it.artistId }
            val context = RuntimeEnvironment.getApplication()
            val reference = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS, factorModel = model)
            try {
                val challenger = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS, factorModel = model,
                    supplementManualCompletion = true)
                try {
                    evaluator.compareSharedCatalog(key, catalog, start, 8,
                        reference = { reference::rank }, challenger = { challenger::rank })
                } finally { challenger.close() }
            } finally { reference.close() }
        }
        assertEquals(15, report.rows.size)
        assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
        report.metricLines("temporal-vs-manual-completion", start, 8).forEach(::println)
        // Fixed replay uses fresh databases, not the histories generated above.
        for (key in plan.keys()) {
            val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
            val credits = scenario.catalog.associate { it.recordingId to it.artistId }
            val observed = scenario.observedBefore(end)
            val actions = mutableListOf<LabRatingAction>()
            observed.forEachIndexed { index, event ->
                scenario.ratingAfter(event, observed.take(index), actions, key.ratingMode)?.let(actions::add)
            }
            val context = RuntimeEnvironment.getApplication()
            val reference = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS, factorModel = model)
            try {
                val challenger = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS, factorModel = model,
                    supplementManualCompletion = true)
                try {
                    val pair = LabManualReplay.compare(observed, actions, credits.keys, start, end,
                        reference = reference::rank, challenger = challenger::rank)
                    val a = pair.reference
                    val b = pair.challenger
                    val t = pair.transitions
                    assertEquals(a.observedChoices, b.observedChoices)
                    assertEquals(a.observedChoices, a.rankedChoices)
                    assertEquals(b.observedChoices, b.rankedChoices)
                    assertEquals(28, a.observedChoices + a.unselectedAutomatic + a.unselectedIncomplete)
                    println(listOf("ARIA_MANUAL_SIGNAL_V1", key.ordinal, key.profile, key.ratingMode,
                        a.observedChoices, a.rankedChoices, b.rankedChoices, a.hitRateAtK, b.hitRateAtK,
                        a.reciprocalRankAtK, b.reciprocalRankAtK, a.discountedHitAtK, b.discountedHitAtK,
                        t.bothHit, t.gainedHit, t.lostHit, t.bothMiss, t.rankWins, t.rankTies, t.rankLosses,
                        a.unselectedAutomatic, a.unselectedIncomplete).joinToString(",") { it?.toString() ?: "" })
                } finally { challenger.close() }
            } finally { reference.close() }
        }
        assertArrayEquals(frozen, LabFactorArtifactCodec.encode(model))
    }

    @Test
    fun discoveryOrderingIsComparedOnUnseenPoolsAcrossTwoCalibrationWorlds() = runTest {
        val trainingCutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val start = trainingCutoff + 7 * SyntheticListeningScenario.DAY
        val end = SyntheticListeningScenario.END
        var cells = 0
        for ((world, ordinals) in listOf(12345L to listOf(370, 371), 67890L to listOf(372, 373))) {
            val catalog = LabSharedCatalogKey(world)
            val model = LabLatentFactorTrainer().train(buildLabCollaborativeTrainingCorpus(catalog, specs, trainingCutoff))
            val frozen = LabFactorArtifactCodec.encode(model)
            for (key in LabMatrixPlan(LabSplit.CALIBRATION, ordinals).keys()) {
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val observed = scenario.observedBefore(end)
                val actions = mutableListOf<LabRatingAction>()
                observed.forEachIndexed { index, event ->
                    scenario.ratingAfter(event, observed.take(index), actions, key.ratingMode)?.let(actions::add)
                }
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS, factorModel = model)
                    try {
                        val result = LabManualReplay.compare(observed, actions, credits.keys, start, end,
                            reference = reference::rank, challenger = challenger::rank)
                        assertEquals(result.familiarity.getValue(LabManualChoiceFamiliarity.NO_PRIOR_OBSERVATION).reference.choices,
                            result.discovery.choices)
                        assertEquals(result.reference.observedChoices, result.reference.rankedChoices)
                        assertEquals(result.challenger.observedChoices, result.challenger.rankedChoices)
                        println(result.discovery.metricLine(key, catalog))
                        cells++
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertArrayEquals(frozen, LabFactorArtifactCodec.encode(model))
        }
        assertEquals(60, cells)
    }

    @Test
    fun nativeAndTemporalRankObservedManualChoicesWithoutCounterfactualFeedback() = runTest {
        val catalog = LabSharedCatalogKey(12345L)
        val trainingCutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val model = LabLatentFactorTrainer().train(buildLabCollaborativeTrainingCorpus(catalog, specs, trainingCutoff))
        val frozen = LabFactorArtifactCodec.encode(model)
        val start = trainingCutoff + 7 * SyntheticListeningScenario.DAY
        val end = SyntheticListeningScenario.END
        for (key in LabMatrixPlan(LabSplit.CALIBRATION, listOf(350)).keys()) {
            val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
            val credits = scenario.catalog.associate { it.recordingId to it.artistId }
            val observed = scenario.observedBefore(end)
            val actions = mutableListOf<LabRatingAction>()
            observed.forEachIndexed { index, event ->
                scenario.ratingAfter(event, observed.take(index), actions, key.ratingMode)?.let(actions::add)
            }
            val context = RuntimeEnvironment.getApplication()
            val reference = LabRoomBaselineArm.open(context, credits)
            try {
                val challenger = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS, factorModel = model)
                try {
                    val pair = LabManualReplay.compare(observed, actions, credits.keys, start, end,
                        reference = reference::rank, challenger = challenger::rank)
                    val a = pair.reference
                    val b = pair.challenger
                    assertEquals(a.observedChoices, b.observedChoices)
                    assertEquals(a.observedChoices, a.rankedChoices)
                    assertEquals(b.observedChoices, b.rankedChoices)
                    assertEquals(a.unselectedAutomatic, b.unselectedAutomatic)
                    assertEquals(a.unselectedIncomplete, b.unselectedIncomplete)
                    assertEquals(28, a.observedChoices + a.unselectedAutomatic + a.unselectedIncomplete)
                    println(listOf("ARIA_MANUAL_REPLAY_V1", key.ordinal, key.profile, key.ratingMode,
                        a.observedChoices, a.rankedChoices, b.rankedChoices, a.hitRateAtK, b.hitRateAtK,
                        a.reciprocalRankAtK, b.reciprocalRankAtK, a.discountedHitAtK, b.discountedHitAtK,
                        a.unselectedAutomatic, a.unselectedIncomplete).joinToString(",") { it?.toString() ?: "" })
                    pair.strataMetricLines(key).forEach(::println)
                    println(pair.discovery.metricLine(key, catalog))
                } finally { challenger.close() }
            } finally { reference.close() }
        }
        assertArrayEquals(frozen, LabFactorArtifactCodec.encode(model))
    }

    @Test
    fun temporalExposureRotationIsComparedAcrossCalibrationProfiles() = runTest {
        val catalog = LabSharedCatalogKey(12345L)
        val trainingCutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val model = LabLatentFactorTrainer().train(buildLabCollaborativeTrainingCorpus(catalog, specs, trainingCutoff))
        val frozen = LabFactorArtifactCodec.encode(model)
        val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(340, 341))
        val start = trainingCutoff + 7 * SyntheticListeningScenario.DAY
        val evaluator = LabPairedEvaluator()
        val diagnostics = mutableListOf<LabDiversityComparison>()
        val report = LabMatrixEvaluator().run(plan) { key ->
            val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
            val credits = scenario.catalog.associate { it.recordingId to it.artistId }
            val context = RuntimeEnvironment.getApplication()
            val reference = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS, factorModel = model)
            try {
                val challenger = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS, factorModel = model,
                    rotateExposureArtist = true)
                try {
                    val paired = evaluator.compareSharedCatalogWithDiversity(key, catalog, start, 8,
                        reference = { reference::rank }, challenger = { challenger::rank })
                    diagnostics.add(paired)
                    paired.relevance
                } finally { challenger.close() }
            } finally { reference.close() }
        }
        assertEquals(30, report.rows.size)
        assertEquals(30, diagnostics.size)
        assertArrayEquals(frozen, LabFactorArtifactCodec.encode(model))
        assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
        report.metricLines("temporal-vs-exposure-rotation", start, 8).forEach(::println)
        for (pair in diagnostics) {
            val key = pair.relevance.key
            val a = pair.reference
            val b = pair.challenger
            assertEquals(pair.relevance.reference.exposures, a.exposures)
            assertEquals(pair.relevance.challenger.exposures, b.exposures)
            println(listOf("ARIA_LAB_DIVERSITY_V1", key.ordinal, key.profile, key.ratingMode,
                a.uniqueRecordings, b.uniqueRecordings, a.uniqueArtists, b.uniqueArtists,
                a.normalizedArtistEntropy, b.normalizedArtistEntropy,
                a.consecutiveArtistRepeatRate, b.consecutiveArtistRepeatRate,
                a.meanTopKArtistCoverage, b.meanTopKArtistCoverage).joinToString(",") { it?.toString() ?: "" })
        }
    }

    @Test
    fun acousticColdProjectionIsComparedWithFrozenFactorsAndMeanVectorControl() = runTest {
        val catalog = LabSharedCatalogKey(12345L)
        val trainingCutoff = SyntheticListeningScenario.DRIFT_AT
        val specs = (0 until 50).map { index ->
            LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + index,
                LabProfile.values()[index % LabProfile.values().size],
                LabRatingMode.values()[index % LabRatingMode.values().size])
        }
        val original = buildLabCollaborativeTrainingCorpus(catalog, specs, trainingCutoff)
        val withheld = original.recordingIds.sortedBy { id ->
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(("aria-acoustic-cold-v1|" + id).toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }.take(12).toSet()
        val corpus = original.copy(listeners = original.listeners.map { history ->
            history.copy(observations = history.observations.filterNot { it.recordingId in withheld },
                ratings = history.ratings.filterNot { it.recordingId in withheld })
        })
        val model = LabLatentFactorTrainer().train(corpus)
        assertTrue(withheld.none { it in model.itemFactors })
        val fixture = SyntheticListeningScenario.generateSharedCatalog(
            LabSplit.CALIBRATION, 320, LabProfile.FOCUSED, catalog)
        // Explicitly stylized fixture: synthesize tones from the catalog style.
        // The projection learner receives PCM descriptors and trained item vectors only.
        val descriptors = fixture.catalog.associate { track ->
            val rate = LabAcousticDescriptorExtractor.SAMPLE_RATE
            val hz = listOf(180.0, 650.0, 1400.0, 2800.0)[track.style] +
                (track.recordingId.hashCode().toLong() and 31L)
            val pcm = FloatArray(rate) { (0.4 * kotlin.math.sin(2 * kotlin.math.PI * hz * it / rate)).toFloat() }
            track.recordingId to requireNotNull(LabAcousticDescriptorExtractor.extract(pcm, rate))
        }
        val training = descriptors.filterKeys { it in model.itemFactors }
        val projection = requireNotNull(LabAcousticFactorProjection.fit(model, training))
        assertTrue(projection.trainingIds.intersect(withheld).isEmpty())
        val projected = projection.project(model, original.recordingIds, descriptors)
        assertTrue(projected.keys.intersect(withheld).isNotEmpty())
        assertTrue(projected.keys.none { it in model.itemFactors })
        // Matched support: mean control scores exactly the same projected IDs.
        val mean = List(model.policy.dimensions) { dim ->
            projection.trainingIds.sorted().map { model.itemFactors.getValue(it)[dim] }.average()
        }
        val meanProjected = projected.keys.associateWith { mean }
        // Negative control: destroy the correspondence between acoustic observations
        // and item vectors while retaining the training feature distribution.
        val ids = training.keys.sorted()
        val shuffled = ids.map { training.getValue(it) }.toMutableList()
        java.util.Collections.shuffle(shuffled, java.util.Random(320_12345L))
        val scrambled = ids.zip(shuffled).toMap()
        val shuffledProjection = requireNotNull(LabAcousticFactorProjection.fit(model, scrambled))
            .project(model, original.recordingIds, descriptors)
        assertEquals(projected.keys, shuffledProjection.keys)
        val plan = LabMatrixPlan(LabSplit.CALIBRATION, listOf(320))
        val start = trainingCutoff + 7 * SyntheticListeningScenario.DAY
        val evaluator = LabPairedEvaluator()
        val frozen = model.itemFactors.mapValues { it.value.toList() }
        for ((control, label) in listOf(
            emptyMap<String, List<Double>>() to "temporal-vs-acoustic-cold",
            meanProjected to "mean-vs-acoustic-cold",
            shuffledProjection to "shuffled-vs-acoustic-cold",
        )) {
            val targetRows = mutableListOf<LabPairedComparison>()
            val report = LabMatrixEvaluator().run(plan) { key ->
                val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalog)
                val credits = scenario.catalog.associate { it.recordingId to it.artistId }
                val context = RuntimeEnvironment.getApplication()
                val reference = LabRoomBaselineArm.open(context, credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS,
                    factorModel = model, projectedFactors = control)
                try {
                    val challenger = LabRoomBaselineArm.open(context, credits,
                        policyMode = LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS,
                        factorModel = model, projectedFactors = projected)
                    try {
                        val (overall, target) = evaluator.compareSharedCatalogWithTarget(key, catalog, start, 8,
                            targetSubset = withheld, reference = { reference::rank }, challenger = { challenger::rank })
                        targetRows.add(target)
                        overall
                    } finally { challenger.close() }
                } finally { reference.close() }
            }
            assertEquals(15, report.rows.size)
            assertTrue(report.rows.all { it.reference.exposures == 8 && it.challenger.exposures == 8 })
            assertEquals(frozen, model.itemFactors)
            report.metricLines(label, start, 8).forEach(::println)
            LabMatrixReport(plan, targetRows).metricLines(label + "-target", start, 8).forEach(::println)
        }
    }

    @Test
    fun sparseSingleListenerHistoryScalesAcrossVersioned4096TrackLibrary() = runTest {
        val fixture = labPersonalSparseLibraryFixtureV1()
        assertEquals(1, fixture.version)
        assertEquals(4_096, fixture.tracks.size)
        assertEquals(4_096, fixture.credits.size)
        assertEquals(140, fixture.metadata.size)
        assertEquals(3_956, fixture.credits.size - fixture.metadata.size)
        assertEquals(8, fixture.seedRecordingIds.size)
        assertEquals(4, fixture.targetRecordingIds.size)
        assertEquals(12, fixture.history.size)
        assertEquals(8, fixture.ratings.size)
        assertTrue(fixture.targetRecordingIds.none { it in fixture.seedRecordingIds })

        val metadataBatches = mutableListOf<List<String>>()
        var referenceCalls = 0
        var personalCalls = 0
        var measured: LabManualReplayPair? = null
        val context = RuntimeEnvironment.getApplication()
        val reference = LabRoomBaselineArm.open(context, fixture.credits, metadata = fixture.metadata)
        try {
            val challenger = LabRoomBaselineArm.open(
                context,
                fixture.credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES,
                metadata = fixture.metadata,
                onPersonalMetadataBatch = { metadataBatches.add(it.toList()) },
            )
            try {
                measured = LabManualReplay.compare(
                    history = fixture.history,
                    ratings = fixture.ratings,
                    eligible = fixture.credits.keys,
                    start = fixture.replayStart,
                    endExclusive = fixture.replayEndExclusive,
                    k = 10,
                    reference = { request ->
                        referenceCalls++
                        reference.rank(request).also { assertEquals(fixture.credits.size, it.size) }
                    },
                    challenger = { request ->
                        personalCalls++
                        val firstBatch = metadataBatches.size
                        challenger.rank(request).also { ranking ->
                            assertEquals(fixture.credits.size, ranking.size)
                            assertEquals(fixture.credits.keys, ranking.toSet())
                            val decisionBatches = metadataBatches.drop(firstBatch)
                            val decisionIds = decisionBatches.flatten()
                            assertTrue(decisionBatches.all { it.isNotEmpty() && it.size <= 400 })
                            assertEquals(fixture.credits.size, decisionIds.size)
                            assertEquals(fixture.credits.keys, decisionIds.toSet())
                        }
                    },
                )
            } finally {
                challenger.close()
            }
        } finally {
            reference.close()
        }

        val pair = requireNotNull(measured)
        assertEquals(4, referenceCalls)
        assertEquals(4, personalCalls)
        assertEquals(4, pair.reference.observedChoices)
        assertEquals(4, pair.reference.rankedChoices)
        assertEquals(4, pair.challenger.observedChoices)
        assertEquals(4, pair.challenger.rankedChoices)
        assertEquals(0.0, requireNotNull(pair.reference.hitRateAtK), 0.0)
        assertEquals(1.0, requireNotNull(pair.challenger.hitRateAtK), 0.0)
        assertTrue(requireNotNull(pair.challenger.reciprocalRankAtK) >
            requireNotNull(pair.reference.reciprocalRankAtK))
        assertEquals(4, pair.transitions.gainedHit)
        assertEquals(0, pair.transitions.lostHit)
        assertEquals(4, pair.transitions.rankWins)

        // Each decision reads all 4096 eligible identities exactly once, with the
        // native adapter's bounded 400-ID batches; no top-K truncation or omission.
        assertEquals(48, metadataBatches.size)
        assertEquals(400, metadataBatches.maxOf { it.size })
        assertTrue(metadataBatches.all { it.isNotEmpty() && it.size <= 400 })
        val readIds = metadataBatches.flatten()
        assertEquals(fixture.credits.size * personalCalls, readIds.size)
        assertEquals(fixture.credits.keys, readIds.toSet())
        assertTrue(readIds.groupingBy { it }.eachCount().values.all { it == personalCalls })

        val transitions = pair.transitions
        println(listOf(
            "ARIA_PERSONAL_SPARSE_LIBRARY_V1",
            fixture.version,
            fixture.credits.size,
            fixture.history.size,
            fixture.seedRecordingIds.size,
            pair.reference.observedChoices,
            fixture.ratings.size,
            fixture.metadata.size,
            fixture.credits.size - fixture.metadata.size,
            metadataBatches.size,
            metadataBatches.maxOf { it.size },
            readIds.size,
            fixture.history.size.toDouble() / fixture.credits.size,
            pair.reference.hitRateAtK,
            pair.challenger.hitRateAtK,
            pair.reference.reciprocalRankAtK,
            pair.challenger.reciprocalRankAtK,
            pair.reference.discountedHitAtK,
            pair.challenger.discountedHitAtK,
            transitions.bothHit,
            transitions.gainedHit,
            transitions.lostHit,
            transitions.bothMiss,
            transitions.rankWins,
            transitions.rankTies,
            transitions.rankLosses,
        ).joinToString(",") { it?.toString() ?: "" })
    }

    @Test
    fun sparsePersonalLibraryAbstainsWithoutDonorEvidence() = runTest {
        val fixture = labPersonalSparseLibraryFixtureV1()
        val request = LabDecisionRequest(
            fixture.replayStart,
            fixture.credits.keys,
            fixture.history.take(fixture.seedRecordingIds.size),
            fixture.ratings,
        )
        val context = RuntimeEnvironment.getApplication()
        val baseline = LabRoomBaselineArm.open(context, fixture.credits, metadata = fixture.metadata)
        val expected = try {
            baseline.rank(request)
        } finally {
            baseline.close()
        }
        assertEquals(fixture.credits.size, expected.size)
        assertEquals(fixture.credits.keys, expected.toSet())

        // Neither complete metadata absence nor candidate-only metadata supplies
        // corroborated evidence about this listener's taste. Both must preserve
        // the native full ranking, not penalize unknown recordings.
        val withoutDonors = fixture.metadata.filterKeys { it !in fixture.seedRecordingIds }
        assertEquals(132, withoutDonors.size)
        // One complete donor per horizon is still insufficient; never pool
        // unrelated windows merely to cross the two-donor threshold.
        val singlePerHorizon = setOf(fixture.history[0].recordingId, fixture.history[4].recordingId)
        val splitDonors = withoutDonors + fixture.metadata.filterKeys { it in singlePerHorizon }
        assertEquals(134, splitDonors.size)
        for (metadata in listOf(emptyMap<String, MusicSemanticEvidence>(), withoutDonors, splitDonors)) {
            val reads = mutableListOf<String>()
            val challenger = LabRoomBaselineArm.open(
                context,
                fixture.credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES,
                metadata = metadata,
                onPersonalMetadataBatch = { reads.addAll(it) },
            )
            try {
                assertEquals(expected, challenger.rank(request))
                assertEquals(fixture.seedRecordingIds.size, reads.size)
                assertEquals(fixture.seedRecordingIds, reads.toSet())
            } finally {
                challenger.close()
            }
        }
    }
    @Test
    fun sparseLibraryMixedTasteReplayReportsMetadataRobustnessWithoutAssumingWinner() = runTest {
        val fixture = labPersonalSparseLibraryFixtureV2()
        assertEquals(2, fixture.version)
        assertEquals(1_024, fixture.credits.size)
        assertEquals(16, fixture.history.size)
        assertEquals(8, fixture.ratings.size)
        assertEquals(8, fixture.seedRecordingIds.size)
        assertEquals(8, fixture.targetRecordingIds.size)
        assertTrue(fixture.seedRecordingIds.intersect(fixture.targetRecordingIds).isEmpty())
        assertEquals(listOf(256, 256, 256, 256),
            fixture.tracks.groupingBy { it.style }.eachCount().toSortedMap().values.toList())
        val choices = fixture.history.filter { it.manual }
        val styleById = fixture.tracks.associate { it.recordingId to it.style }
        assertEquals(listOf(0, 2, 0, 3, 0, 2, 0, 3), choices.map { styleById.getValue(it.recordingId) })
        val context = RuntimeEnvironment.getApplication()
        val baseline = LabRoomBaselineArm.open(context, fixture.credits, metadata = fixture.metadata)
        val baselineCache = linkedMapOf<Long, Pair<LabDecisionRequest, List<String>>>()
        try {
            for (condition in listOf(
            LabMetadataCondition.CLEAN, LabMetadataCondition.SPARSE,
            LabMetadataCondition.NOISY, LabMetadataCondition.ABSENT,
        )) {
                // The corruption stream is independent of the oracle's history.
                val metadata = labCatalogMetadata(fixture.tracks, 2026120203L, condition)
                assertEquals(fixture.credits.keys, metadata.keys)
                val usable = metadata.values.count { evidence ->
                    evidence.labels.values.count {
                        it.coverage == MusicSemanticCoverage.COMPLETE && it.values.isNotEmpty()
                    } >= 2
                }
                val reads = mutableListOf<List<String>>()
                var donorOnly = 0
                val personalRanks = linkedMapOf<Long, List<String>>()
                val opportunities = linkedMapOf<Long, LabPersonalOpportunity>()
                val personal = LabRoomBaselineArm.open(
                    context, fixture.credits,
                    policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES,
                    metadata = metadata,
                    captureDiscoveryLane = true,
                    onPersonalMetadataBatch = { reads.add(it.toList()) },
                )
                val result = try {
                    LabManualReplay.compare(
                        history = fixture.history, ratings = fixture.ratings,
                        eligible = fixture.credits.keys, start = fixture.replayStart,
                        endExclusive = fixture.replayEndExclusive, k = 10,
                        reference = { request ->
                            val cached = baselineCache[request.cutoff]
                            if (cached != null) {
                                assertEquals(cached.first.eligible, request.eligible)
                                assertEquals(cached.first.observed, request.observed)
                                assertEquals(cached.first.ratingActions, request.ratingActions)
                                cached.second
                            } else {
                                baseline.rank(request).also {
                                    assertEquals(fixture.credits.size, it.size)
                                    assertEquals(fixture.credits.keys, it.toSet())
                                    baselineCache[request.cutoff] = request to it
                                }
                            }
                        },
                        challenger = { request ->
                            val start = reads.size
                            personal.rank(request).also { ranking ->
                                assertEquals(fixture.credits.size, ranking.size)
                                assertEquals(fixture.credits.keys, ranking.toSet())
                                val batches = reads.drop(start)
                                assertTrue(batches.all { it.isNotEmpty() && it.size <= 400 })
                                val ids = batches.flatten()
                                when (ids.size) {
                                    fixture.seedRecordingIds.size -> {
                                        assertEquals(fixture.seedRecordingIds, ids.toSet())
                                        donorOnly++
                                    }
                                    fixture.credits.size -> assertEquals(fixture.credits.keys, ids.toSet())
                                    else -> fail("Unexpected per-decision metadata coverage")
                                }
                                assertNull(personalRanks.put(request.cutoff, ranking))
                                val opportunity = requireNotNull(personal.personalDiscoveryOpportunity)
                                val observed = request.observed.mapTo(hashSetOf()) { it.recordingId }
                                val rated = request.ratingActions.associate { it.recordingId to it.value }
                                    .filterValues { it != null }.keys
                                assertEquals(ranking.filterNot { it in observed || it in rated }, opportunity.original)
                                assertNull(opportunities.put(request.cutoff, opportunity))
                            }
                        },
                    )
                } finally {
                    personal.close()
                }
                assertEquals(8, result.reference.observedChoices)
                assertEquals(8, result.challenger.rankedChoices)
                assertEquals(choices.map { it.startedAt }.toSet(), baselineCache.keys)
                assertEquals(baselineCache.keys, personalRanks.keys)
                if (condition == LabMetadataCondition.CLEAN) {
                    assertEquals(1_024, usable)
                    assertEquals(0, donorOnly)
                }
                if (condition == LabMetadataCondition.ABSENT) {
                    assertEquals(0, usable)
                    assertEquals(8, donorOnly)
                    assertEquals(baselineCache.mapValues { it.value.second }, personalRanks)
                    assertEquals(result.reference, result.challenger)
                }
                fun hit(choice: LabObservation, personalized: Boolean): Boolean {
                    val rank = if (personalized) personalRanks.getValue(choice.startedAt)
                        else baselineCache.getValue(choice.startedAt).second
                    return choice.recordingId in rank.take(10)
                }
                val familiar = choices.filter { styleById.getValue(it.recordingId) == 0 }
                val unseeded = choices.filter { styleById.getValue(it.recordingId) != 0 }
                val baselineRanks = baselineCache.mapValues { it.value.second }
                val usableIds = metadata.filterValues { evidence ->
                    evidence.labels.values.count {
                        it.coverage == MusicSemanticCoverage.COMPLETE && it.values.isNotEmpty()
                    } >= 2
                }.keys
                assertEquals(usable, usableIds.size)
                val decisionTimes = choices.mapTo(linkedSetOf()) { it.startedAt }
                val baselineExposure = labSparseExposure(baselineRanks, decisionTimes, fixture.tracks, usableIds)
                val personalExposure = labSparseExposure(personalRanks, decisionTimes, fixture.tracks, usableIds)
                assertEquals(80, baselineExposure.styleSlots.sum())
                assertEquals(80, personalExposure.styleSlots.sum())
                if (condition == LabMetadataCondition.ABSENT) assertEquals(baselineExposure, personalExposure)
                println((listOf("ARIA_PERSONAL_SPARSE_EXPOSURE_V2", fixture.version, condition.name,
                    fixture.credits.size, choices.size, 10) +
                    listOf(baselineExposure, personalExposure).flatMap {
                        it.styleSlots + listOf(it.distinctRecordings, it.distinctArtists, it.unknownMetadataSlots)
                    }).joinToString(","))
                for ((label, targets) in listOf("SEEDED_STYLE" to familiar, "UNSEEDED_STYLE" to unseeded)) {
                    val depth = labSparseRankDepth(targets, fixture.credits.keys, baselineRanks, personalRanks)
                    assertEquals(targets.count { hit(it, false) }, depth.referenceTop10)
                    assertEquals(targets.count { hit(it, true) }, depth.personalTop10)
                    println(listOf(
                        "ARIA_PERSONAL_SPARSE_DEPTH_V2", fixture.version, condition.name, label,
                        fixture.credits.size, depth.choices,
                        depth.referenceRankSum, depth.personalRankSum,
                        depth.referenceTop10, depth.personalTop10,
                        depth.referenceTop100, depth.personalTop100,
                        depth.wins, depth.ties, depth.losses,
                    ).joinToString(","))
                }
                assertEquals(baselineCache.keys, opportunities.keys)
                val opportunityPairs = choices.mapIndexed { index, choice ->
                    val opportunity = opportunities.getValue(choice.startedAt)
                    assertEquals(1016 - index, opportunity.original.size)
                    val before = opportunity.original.indexOf(choice.recordingId) + 1
                    val after = opportunity.projected.indexOf(choice.recordingId) + 1
                    assertTrue(before > 0 && after > 0)
                    before to after
                }
                val promoted = opportunities.values.mapNotNull { opportunity ->
                    opportunity.promotedFromRank?.let { sourceRank ->
                        styleById.getValue(opportunity.original[sourceRank - 1])
                    }
                }
                val promotedByStyle = (0..3).map { style -> promoted.count { it == style } }
                assertEquals(promoted.size, promotedByStyle.sum())
                if (condition == LabMetadataCondition.ABSENT) assertTrue(promoted.isEmpty())
                println(listOf("ARIA_PERSONAL_OPPORTUNITY_V1", 1, condition.name, 1024, 8,
                    promoted.size, opportunities.values.mapNotNull { it.promotedFromRank }.sum(),
                    promotedByStyle,
                    opportunityPairs.sumOf { it.first }, opportunityPairs.sumOf { it.second },
                    opportunityPairs.count { it.first <= 10 }, opportunityPairs.count { it.second <= 10 },
                    opportunityPairs.count { it.second < it.first }, opportunityPairs.count { it.second == it.first },
                    opportunityPairs.count { it.second > it.first })
                    .flatMap { value -> if (value is List<*>) value else listOf(value) }
                    .joinToString(","))
                val transitions = result.transitions
                println(listOf(
                    "ARIA_PERSONAL_SPARSE_NOISE_V2", fixture.version, condition.name,
                    fixture.credits.size, fixture.history.size, fixture.seedRecordingIds.size,
                    choices.size, usable, reads.sumOf { it.size }, donorOnly,
                    result.reference.hitRateAtK, result.challenger.hitRateAtK,
                    result.reference.reciprocalRankAtK, result.challenger.reciprocalRankAtK,
                    result.reference.discountedHitAtK, result.challenger.discountedHitAtK,
                    familiar.size, familiar.count { hit(it, false) }, familiar.count { hit(it, true) },
                    unseeded.size, unseeded.count { hit(it, false) }, unseeded.count { hit(it, true) },
                    transitions.bothHit, transitions.gainedHit, transitions.lostHit, transitions.bothMiss,
                    transitions.rankWins, transitions.rankTies, transitions.rankLosses,
                ).joinToString(",") { it?.toString() ?: "" })
            }
        } finally {
            baseline.close()
        }
    }
}
