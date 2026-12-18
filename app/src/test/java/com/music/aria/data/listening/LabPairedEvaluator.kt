package com.music.aria.data.listening

/** Paired results use the same synthetic profile, seed, timing and evaluation policy. */
internal data class LabComparisonKey(
    val split: LabSplit,
    val ordinal: Int,
    val profile: LabProfile,
    val ratingMode: LabRatingMode,
    val includeEntityRatings: Boolean = false,
)

internal data class LabPolicySummary(
    val meanPrecision: Double,
    val meanRecall: Double?,
    val meanNdcg: Double?,
    val definedRecallCount: Int,
    val definedNdcgCount: Int,
    val coverage: Double,
    val completionRate: Double?,
    val skipRate: Double?,
    val exposures: Int,
    val abstentions: Int,
    val interruptions: Int,
    val ratingActions: Int,
    val entityRatingActions: Int = 0,
)

internal data class LabPairedComparison(
    val key: LabComparisonKey,
    val reference: LabPolicySummary,
    val challenger: LabPolicySummary,
) {
    val precisionDelta: Double get() = challenger.meanPrecision - reference.meanPrecision
    val ndcgDelta: Double? get() {
        val base = reference.meanNdcg ?: return null
        val next = challenger.meanNdcg ?: return null
        return next - base
    }
}

/**
 * Each factory creates an independent policy for a single run. State must not be shared
 * across arms or scenarios; both arms get the same warmup and simulator parameters.
 */
internal class LabPairedEvaluator {
    suspend fun compare(
        key: LabComparisonKey,
        start: Long,
        steps: Int,
        reference: () -> (suspend (LabDecisionRequest) -> List<String>),
        challenger: () -> (suspend (LabDecisionRequest) -> List<String>),
    ): LabPairedComparison {
        val scenario = SyntheticListeningScenario.generate(key.split, key.ordinal, key.profile)
        return compareScenario(key, scenario, start, steps, reference, challenger)
    }

    /** Explicit shared-catalog experiment; legacy pairs retain their frozen generator. */
    suspend fun compareSharedCatalog(
        key: LabComparisonKey,
        catalogKey: LabSharedCatalogKey,
        start: Long,
        steps: Int,
        reference: () -> (suspend (LabDecisionRequest) -> List<String>),
        challenger: () -> (suspend (LabDecisionRequest) -> List<String>),
    ): LabPairedComparison {
        val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalogKey)
        return compareScenario(key, scenario, start, steps, reference, challenger)
    }

    /** Same closed-loop exposures supply relevance and artist diagnostics. */
    suspend fun compareSharedCatalogWithDiversity(
        key: LabComparisonKey, catalogKey: LabSharedCatalogKey, start: Long, steps: Int,
        reference: () -> (suspend (LabDecisionRequest) -> List<String>),
        challenger: () -> (suspend (LabDecisionRequest) -> List<String>),
    ): LabDiversityComparison {
        val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalogKey)
        val credits = scenario.catalog.associate { it.recordingId to it.artistId }
        val loop = LabClosedLoop(scenario)
        val base = loop.run(start, steps, ratingMode = key.ratingMode, includeEntityRatings = key.includeEntityRatings, policy = reference())
        val next = loop.run(start, steps, ratingMode = key.ratingMode, includeEntityRatings = key.includeEntityRatings, policy = challenger())
        return LabDiversityComparison(LabPairedComparison(key, summarize(base), summarize(next)),
            labExposureDiversity(base, credits), labExposureDiversity(next, credits))
    }

    /** Derive adaptation diagnostics from the very same paired runs and causal warmup. */
    suspend fun compareSharedCatalogWithPersonalDiagnostics(
        key: LabComparisonKey, catalogKey: LabSharedCatalogKey, start: Long, steps: Int,
        reference: () -> (suspend (LabDecisionRequest) -> List<String>),
        challenger: () -> (suspend (LabDecisionRequest) -> List<String>),
    ): LabPersonalSessionComparison {
        val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalogKey)
        val eligible = scenario.catalog.mapTo(hashSetOf()) { it.recordingId }
        val prior = scenario.observedBefore(start)
        val loop = LabClosedLoop(scenario)
        val base = loop.run(start, steps, ratingMode = key.ratingMode, includeEntityRatings = key.includeEntityRatings, policy = reference())
        val next = loop.run(start, steps, ratingMode = key.ratingMode, includeEntityRatings = key.includeEntityRatings, policy = challenger())
        return LabPersonalSessionComparison(LabPairedComparison(key, summarize(base), summarize(next)),
            labPersonalSessionDiagnostics(base, eligible, prior, scenario::relevantAt),
            labPersonalSessionDiagnostics(next, eligible, prior, scenario::relevantAt))
    }

    /** Two summaries of the same exposures, not a second counterfactual simulation. */
    suspend fun compareSharedCatalogWithTarget(
        key: LabComparisonKey, catalogKey: LabSharedCatalogKey, start: Long, steps: Int,
        targetSubset: Set<String>,
        reference: () -> (suspend (LabDecisionRequest) -> List<String>),
        challenger: () -> (suspend (LabDecisionRequest) -> List<String>),
    ): Pair<LabPairedComparison, LabPairedComparison> {
        val scenario = SyntheticListeningScenario.generateSharedCatalog(key.split, key.ordinal, key.profile, catalogKey)
        val loop = LabClosedLoop(scenario)
        val base = loop.run(start, steps, ratingMode = key.ratingMode, includeEntityRatings = key.includeEntityRatings,
            targetSubset = targetSubset, policy = reference())
        val next = loop.run(start, steps, ratingMode = key.ratingMode, includeEntityRatings = key.includeEntityRatings,
            targetSubset = targetSubset, policy = challenger())
        return LabPairedComparison(key, summarize(base), summarize(next)) to
            LabPairedComparison(key, summarize(base, true), summarize(next, true))
    }

    private suspend fun compareScenario(
        key: LabComparisonKey,
        scenario: SyntheticListeningScenario,
        start: Long,
        steps: Int,
        reference: () -> (suspend (LabDecisionRequest) -> List<String>),
        challenger: () -> (suspend (LabDecisionRequest) -> List<String>),
    ): LabPairedComparison {
        val loop = LabClosedLoop(scenario)
        val base = loop.run(start, steps, ratingMode = key.ratingMode, includeEntityRatings = key.includeEntityRatings, policy = reference())
        val next = loop.run(start, steps, ratingMode = key.ratingMode, includeEntityRatings = key.includeEntityRatings, policy = challenger())
        return LabPairedComparison(key, summarize(base), summarize(next))
    }

    private fun summarize(report: LabSimulationReport, targeted: Boolean = false): LabPolicySummary {
        val relevance = report.decisions.map { if (targeted) requireNotNull(it.targetRelevance) else it.relevance }
        val recall = relevance.mapNotNull { it.recall }
        val ndcg = relevance.mapNotNull { it.ndcg }
        return LabPolicySummary(
            meanPrecision = relevance.map { it.precision }.average(),
            meanRecall = recall.takeIf { it.isNotEmpty() }?.average(),
            meanNdcg = ndcg.takeIf { it.isNotEmpty() }?.average(),
            definedRecallCount = recall.size,
            definedNdcgCount = ndcg.size,
            coverage = report.coverage,
            completionRate = report.completionRate,
            skipRate = report.skipRate,
            exposures = report.exposures,
            abstentions = report.abstentions,
            interruptions = report.interruptions,
            ratingActions = report.decisions.count { it.ratingAction != null },
            entityRatingActions = report.decisions.sumOf { it.entityRatingActions.size },
        )
    }
}

/** Deliberately simple controls; neither is the actual Aria engine. */
internal object LabControlPolicies {
    fun lexical(): suspend (LabDecisionRequest) -> List<String> = { request ->
        request.eligible.sorted()
    }

    fun rotation(): suspend (LabDecisionRequest) -> List<String> {
        var index = 0
        return { request ->
            val sorted = request.eligible.sorted()
            val pivot = index++ % sorted.size
            sorted.drop(pivot) + sorted.take(pivot)
        }
    }

    fun explicitStars(): suspend (LabDecisionRequest) -> List<String> = { request ->
        val ratings = request.ratingActions.associate { it.recordingId to it.value }
        // Clear means unknown again, not a current zero-star value.
        request.eligible.sortedWith(
            compareByDescending<String> { ratings[it] ?: 3.0 }.thenBy { it },
        )
    }
}
