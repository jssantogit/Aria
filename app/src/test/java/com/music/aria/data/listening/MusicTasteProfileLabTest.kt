package com.music.aria.data.listening

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.test.runTest

/** Synthetic feature replay: only canonical metadata, voluntary stars and observed outcomes reach the model. */
class MusicTasteProfileLabTest {
    private val cutoff = SyntheticListeningScenario.DRIFT_AT + 7 * SyntheticListeningScenario.DAY

    private fun semantics(track: LabTrack): MusicSemanticEvidence {
        val (genre, style, mood) = when (track.style) {
            0 -> Triple("pop", "dance-pop", "upbeat")
            1 -> Triple("ambient", "dark-ambient", "introspective")
            2 -> Triple("jazz", "jazz-fusion", "relaxed")
            else -> Triple("alternative-rock", "post-punk", "melancholic")
        }
        fun channel(value: String) = MusicSemanticLabels(setOf(value), MusicSemanticCoverage.COMPLETE)
        return MusicSemanticEvidence(
            recordingId = track.recordingId,
            labels = mapOf(
                MusicSemanticField.GENRE to channel(genre),
                MusicSemanticField.STYLE to channel(style),
                MusicSemanticField.MOOD to channel(mood),
            ),
            tempo = MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN),
        )
    }

    private fun window(
        observations: List<LabObservation>,
        recordingId: String,
        start: Long,
        end: Long,
    ): TasteWindowEvidence {
        val rows = observations.filter {
            it.recordingId == recordingId && it.endedAt >= start && it.endedAt < end
        }
        return TasteWindowEvidence(
            completions = rows.count { it.outcome == LabOutcome.COMPLETED }.toLong(),
            earlySkips = rows.count { it.outcome == LabOutcome.EARLY_SKIP }.toLong(),
            lateSkips = rows.count { it.outcome == LabOutcome.LATE_SKIP }.toLong(),
        )
    }

    private data class Prepared(
        val scenario: SyntheticListeningScenario,
        val observations: List<LabObservation>,
        val ratings: List<LabRatingAction>,
        val evidence: Map<String, MusicSemanticEvidence>,
        val profiles: List<MusicTasteProfile>,
        val builder: MusicTasteProfileBuilder,
    )

    private fun prepare(key: LabComparisonKey): Prepared {
        val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
        val observations = scenario.observedBefore(cutoff)
        val ratings = mutableListOf<LabRatingAction>()
        observations.forEachIndexed { index, observation ->
            scenario.ratingAfter(observation, observations.subList(0, index), ratings, key.ratingMode)
                ?.let(ratings::add)
        }
        val evidence = scenario.catalog.associate { it.recordingId to semantics(it) }
        val seeds = mutableListOf<MusicTasteSeed>()
        for (track in scenario.catalog) {
            val id = track.recordingId
            val semantic = evidence.getValue(id)
            // Current explicit track rating belongs to the horizon of its latest SET.
            // A latest CLEAR removes that direct seed; older values are not resurrected.
            val currentAction = ratings.lastOrNull { it.recordingId == id }
            if (currentAction?.value != null) {
                val horizon = if (currentAction.at >= SyntheticListeningScenario.DRIFT_AT)
                    MusicTasteHorizon.RECENT else MusicTasteHorizon.LONG_TERM
                MusicTasteSeedFactory.explicitRating(
                    semantic, currentAction.value, horizon = horizon,
                )?.let(seeds::add)
            }
            val older = window(
                observations, id, cutoff - 28 * SyntheticListeningScenario.DAY,
                cutoff - 7 * SyntheticListeningScenario.DAY,
            )
            val recent = window(
                observations, id, cutoff - 7 * SyntheticListeningScenario.DAY, cutoff,
            )
            MusicTasteSeedFactory.listeningBehavior(semantic, older, MusicTasteHorizon.LONG_TERM)
                ?.let(seeds::add)
            MusicTasteSeedFactory.listeningBehavior(semantic, recent, MusicTasteHorizon.RECENT)
                ?.let(seeds::add)
        }
        val builder = MusicTasteProfileBuilder()
        return Prepared(scenario, observations, ratings, evidence, builder.build(seeds).profiles, builder)
    }

    private fun ranking(prepared: Prepared): List<String> {
        val latestRatings = prepared.ratings.groupBy { it.recordingId }.mapValues { (_, actions) -> actions.last().value }
        val policy = PersonalRankerPolicy()
        return prepared.scenario.catalog.map { it.recordingId }.sortedWith(
            compareByDescending<String> { id ->
                val direct = latestRatings[id]
                val directScore = policy.explicitPreference(direct)
                if (direct != null && directScore != 0.0) {
                    // Non-neutral direct stars are first-class and are not adjusted by a semantic profile.
                    directScore
                } else {
                    val affinity = prepared.builder.match(prepared.evidence.getValue(id), prepared.profiles)
                    24.0 * (affinity.recentPositive?.affinity ?: 0.0) -
                        24.0 * (affinity.recentNegative?.affinity ?: 0.0) +
                        10.0 * (affinity.longTermPositive?.affinity ?: 0.0) -
                        10.0 * (affinity.longTermNegative?.affinity ?: 0.0)
                }
            }.thenBy { it },
        )
    }

    private fun summary(
        ranking: List<String>,
        prepared: Prepared,
    ): LabPolicySummary {
        val metrics = labRankingMetrics(
            ranking, ranking.toSet(), prepared.scenario.relevantAt(cutoff), 10,
        )
        return LabPolicySummary(
            meanPrecision = metrics.precision,
            meanRecall = metrics.recall,
            meanNdcg = metrics.ndcg,
            definedRecallCount = if (metrics.recall == null) 0 else 1,
            definedNdcgCount = if (metrics.ndcg == null) 0 else 1,
            coverage = 1.0 / ranking.size, // one top-ranked item is exposed in this one-shot replay
            completionRate = null,
            skipRate = null,
            exposures = 1,
            abstentions = 0,
            interruptions = 0,
            ratingActions = prepared.ratings.size,
        )
    }

    @Test
    fun syntheticCatalogReplayComparesMultiInterestAgainstNativeStarsAcrossProfiles() = runTest {
        val plan = LabMatrixPlan(
            split = LabSplit.CALIBRATION,
            ordinals = listOf(80, 81, 82),
        )
        val comparisons = plan.keys().map { key ->
            val prepared = prepare(key)
            val explicitStars = LabControlPolicies.explicitStars()(LabDecisionRequest(
                cutoff = cutoff,
                eligible = prepared.scenario.catalog.mapTo(linkedSetOf()) { it.recordingId },
                observed = prepared.observations,
                ratingActions = prepared.ratings,
            ))
            val tasteProfiles = ranking(prepared)
            LabPairedComparison(
                key = key,
                reference = summary(explicitStars, prepared),
                challenger = summary(tasteProfiles, prepared),
            )
        }
        val report = LabMatrixReport(plan, comparisons)
        assertEquals(45, report.rows.size)
        assertEquals(15, report.strata.size)
        assertTrue(report.rows.all {
            it.reference.exposures == 1 && it.challenger.exposures == 1 &&
                it.reference.meanNdcg != null && it.challenger.meanNdcg != null
        })
        report.metricLines("stars-vs-multi-interest", cutoff, 1).forEach(::println)
    }

    @Test
    fun driftProfileBuildsIndependentOldAndRecentInterestsWithoutOracleAccess() {
        val key = LabComparisonKey(LabSplit.CALIBRATION, 90, LabProfile.DRIFT, LabRatingMode.ACTIVE)
        val prepared = prepare(key)
        assertTrue(prepared.profiles.any { it.horizon == MusicTasteHorizon.LONG_TERM })
        assertTrue(prepared.profiles.any { it.horizon == MusicTasteHorizon.RECENT })
        val recentStyles = prepared.profiles.filter {
            it.horizon == MusicTasteHorizon.RECENT && it.polarity == MusicTastePolarity.POSITIVE
        }
        assertTrue(recentStyles.isNotEmpty())
        assertTrue(recentStyles.all { it.centroid.keys.any { token -> token.contains("ambient") } })
        // The latent profile and relevance oracle are used only by the evaluator, never the builder.
        assertTrue(prepared.scenario.relevantAt(cutoff).isNotEmpty())
        assertTrue(prepared.profiles.all { it.confidence.isFinite() && it.confidence in 0.0..1.0 })
    }
}
