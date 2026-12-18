package com.music.aria.data.listening

/** Predeclared, bounded experiment plan. Holdout execution must be explicitly selected. */
internal data class LabMatrixPlan(
    val split: LabSplit,
    val ordinals: List<Int>,
    val profiles: List<LabProfile> = LabProfile.values().toList(),
    val ratingModes: List<LabRatingMode> = LabRatingMode.values().toList(),
    val includeEntityRatings: Boolean = false,
) {
    init {
        require(ordinals.isNotEmpty() && ordinals.size <= 20)
        require(ordinals.distinct().size == ordinals.size)
        require(ordinals.all { it in 0..999 })
        require(profiles.isNotEmpty() && profiles.distinct().size == profiles.size)
        require(ratingModes.isNotEmpty() && ratingModes.distinct().size == ratingModes.size)
    }

    fun keys(): List<LabComparisonKey> = profiles.flatMap { profile ->
        ratingModes.flatMap { mode ->
            ordinals.map { ordinal -> LabComparisonKey(split, ordinal, profile, mode, includeEntityRatings) }
        }
    }
}

internal data class LabMatrixStratum(
    val profile: LabProfile,
    val ratingMode: LabRatingMode,
    val pairs: Int,
    val meanPrecisionDelta: Double,
    val meanNdcgDelta: Double?,
    val definedNdcgPairs: Int,
    val worstNdcgDelta: Double?,
    val ndcgWins: Int,
    val ndcgTies: Int,
    val ndcgLosses: Int,
    val meanCoverageDelta: Double,
    val meanCompletionDelta: Double?,
    val definedCompletionPairs: Int,
    val meanSkipDelta: Double?,
    val definedSkipPairs: Int,
    val referenceAbstentions: Int,
    val challengerAbstentions: Int,
    val referenceRatingActions: Int,
    val challengerRatingActions: Int,
    val referenceEntityRatingActions: Int,
    val challengerEntityRatingActions: Int,
)

internal class LabMatrixReport(plan: LabMatrixPlan, comparisons: List<LabPairedComparison>) {
    val rows = comparisons.toList()
    val strata: List<LabMatrixStratum>

    init {
        val expected = plan.keys()
        require(rows.size == expected.size && rows.map { it.key }.toSet() == expected.toSet()) {
            "Missing, duplicate or unexpected experimental pairs"
        }
        strata = rows.groupBy { it.key.profile to it.key.ratingMode }.map { (key, group) ->
            val ndcg = group.mapNotNull { it.ndcgDelta }
            val completion = group.mapNotNull { pair ->
                val a = pair.reference.completionRate
                val b = pair.challenger.completionRate
                if (a == null || b == null) null else b - a
            }
            val skip = group.mapNotNull { pair ->
                val a = pair.reference.skipRate
                val b = pair.challenger.skipRate
                if (a == null || b == null) null else b - a
            }
            val epsilon = 1e-12
            LabMatrixStratum(
                profile = key.first,
                ratingMode = key.second,
                pairs = group.size,
                meanPrecisionDelta = group.map { it.precisionDelta }.average(),
                meanNdcgDelta = ndcg.takeIf { it.isNotEmpty() }?.average(),
                definedNdcgPairs = ndcg.size,
                worstNdcgDelta = ndcg.minOrNull(),
                ndcgWins = ndcg.count { it > epsilon },
                ndcgTies = ndcg.count { kotlin.math.abs(it) <= epsilon },
                ndcgLosses = ndcg.count { it < -epsilon },
                meanCoverageDelta = group.map { it.challenger.coverage - it.reference.coverage }.average(),
                meanCompletionDelta = completion.takeIf { it.isNotEmpty() }?.average(),
                definedCompletionPairs = completion.size,
                meanSkipDelta = skip.takeIf { it.isNotEmpty() }?.average(),
                definedSkipPairs = skip.size,
                referenceAbstentions = group.sumOf { it.reference.abstentions },
                challengerAbstentions = group.sumOf { it.challenger.abstentions },
                referenceRatingActions = group.sumOf { it.reference.ratingActions },
                challengerRatingActions = group.sumOf { it.challenger.ratingActions },
                referenceEntityRatingActions = group.sumOf { it.reference.entityRatingActions },
                challengerEntityRatingActions = group.sumOf { it.challenger.entityRatingActions },
            )
        }
    }

    /** Narrow synthetic-only stdout protocol; rows contain no user or catalog identities. */
    fun metricLines(experiment: String, start: Long, steps: Int): List<String> {
        require(experiment in setOf("stars-vs-production", "lexical-vs-rotation", "stars-vs-relationships", "stars-vs-production-drift", "stars-vs-multi-interest", "stars-vs-taste-drift", "production-vs-taste-clean", "production-vs-taste-sparse", "production-vs-taste-noisy", "production-vs-taste-absent", "taste-inclusive-vs-independent", "taste-guard-sparse", "taste-guard-noisy", "taste-union-vs-consensus", "stars-vs-collaborative-factors", "production-vs-collaborative-factors", "collaborative-vs-temporal-factors", "item-mean-vs-collaborative-factors", "temporal-vs-support-weighted-factors", "production-vs-temporal-validation-world1", "production-vs-temporal-validation-world2", "temporal-vs-cold-prior-clean", "temporal-vs-cold-prior-noisy", "temporal-vs-cold-prior-absent", "temporal-vs-cold-target-clean", "temporal-vs-cold-target-noisy", "temporal-vs-cold-target-absent", "temporal-vs-acoustic-cold", "mean-vs-acoustic-cold", "temporal-vs-acoustic-cold-target", "mean-vs-acoustic-cold-target", "shuffled-vs-acoustic-cold", "shuffled-vs-acoustic-cold-target", "temporal-vs-exposure-rotation", "temporal-vs-manual-completion", "production-vs-personal-content-clean", "production-vs-personal-content-sparse", "production-vs-personal-content-noisy", "production-vs-personal-content-absent", "taste-vs-personal-content-clean", "personal-aggregate-vs-recovery", "personal-aggregate-vs-manual-context"))
        require(start in SyntheticListeningScenario.START..SyntheticListeningScenario.END)
        require(steps in 1..112)
        return csv().trimEnd().lines().drop(1).map { row ->
            "ARIA_LAB_METRIC_V2,$experiment,$start,$steps,10,$row"
        }
    }

    /** Machine-readable paired rows, including nulls instead of silently imputing zero. */
    fun csv(): String = buildString {
        appendLine("split,ordinal,profile,ratingMode,referencePrecision,challengerPrecision,referenceRecall,challengerRecall,referenceNdcg,challengerNdcg,ndcgDelta,referenceCoverage,challengerCoverage,referenceCompletionRate,challengerCompletionRate,referenceSkipRate,challengerSkipRate,referenceExposures,challengerExposures,referenceAbstentions,challengerAbstentions,referenceInterruptions,challengerInterruptions,referenceRatingActions,challengerRatingActions,includeEntityRatings,referenceEntityRatingActions,challengerEntityRatingActions")
        for (row in rows) {
            val a = row.reference
            val b = row.challenger
            appendLine(listOf(
                row.key.split, row.key.ordinal, row.key.profile, row.key.ratingMode,
                a.meanPrecision, b.meanPrecision, a.meanRecall, b.meanRecall,
                a.meanNdcg, b.meanNdcg, row.ndcgDelta, a.coverage, b.coverage,
                a.completionRate, b.completionRate, a.skipRate, b.skipRate,
                a.exposures, b.exposures, a.abstentions, b.abstentions,
                a.interruptions, b.interruptions, a.ratingActions, b.ratingActions,
                if (row.key.includeEntityRatings) 1 else 0, a.entityRatingActions, b.entityRatingActions,
            ).joinToString(",") { it?.toString().orEmpty() })
        }
    }
}

internal class LabMatrixEvaluator {
    suspend fun run(
        plan: LabMatrixPlan,
        compare: suspend (LabComparisonKey) -> LabPairedComparison,
    ): LabMatrixReport {
        val comparisons = plan.keys().map { key ->
            compare(key).also { require(it.key == key) { "Comparison key differs from declared plan" } }
        }
        return LabMatrixReport(plan, comparisons)
    }
}
