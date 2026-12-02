package com.music.aria.data.listening

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Lab-only streaming consumer: hold donor semantics and one candidate batch. */
internal class LabPersonalAggregateReranker(
    private val readPlan: suspend (List<String>, Long) -> LabPersonalAggregatePlan,
    private val now: () -> Long,
    private val openScope: () -> MusicSemanticReadScope?,
    private val policy: PersonalRankerPolicy = PersonalRankerPolicy(),
    private val chunkSize: Int = 400,
    private val contextHistory: (() -> List<LabObservation>)? = null,
    private val onContextSupport: (Int) -> Unit = {},
) : ExperimentalPersonalReranker {
    init { require(chunkSize in 1..500) }

    override suspend fun rerank(base: List<RankedRecordingCandidate>): List<RankedRecordingCandidate> {
        if (base.isEmpty()) return base
        val ids = base.validateTasteBase()
        val eligible = ids.toHashSet()
        val scope = openScope() ?: return base
        if (!scope.isCurrent()) return base
        val cutoff = now()
        val plan = readPlan(ids, cutoff)
        require(plan.cutoff == cutoff && plan.candidateCount == ids.size)
        if (!plan.complete || !scope.isCurrent() || !base.matchesTasteRatings(plan.directRatings)) return base
        require(plan.directRatings.keys.all { it in eligible })
        val context = contextHistory?.let { labPersonalContextSeeds(it(), plan.directRatings, eligible, cutoff) }.orEmpty()
            .takeIf { it.size >= 2 }.orEmpty()
        val donorIds = (plan.older + plan.recent + context).map { it.recordingId }.distinct().sorted()
        require(donorIds.all { it in eligible })
        if (donorIds.isEmpty()) return base
        val donors = linkedMapOf<String, MusicSemanticEvidence>()
        suspend fun readBatch(batch: List<String>): Map<String, MusicSemanticEvidence>? {
            currentCoroutineContext().ensureActive()
            if (!scope.isCurrent()) return null
            if (batch.isEmpty()) return emptyMap()
            val rows = scope.read(batch)
            if (!scope.isCurrent()) return null
            require(rows.keys == batch.toSet() && rows.all { (id, row) -> id == row.recordingId })
            return rows
        }
        for (batch in donorIds.chunked(chunkSize)) {
            donors.putAll(readBatch(batch) ?: return base)
        }
        val profile = LabPersonalContentProfile(plan.older, plan.recent, donors, context)
        val output = ArrayList<RankedRecordingCandidate>(base.size)
        var contextSupported = 0
        for (batch in base.chunked(chunkSize)) {
            val missing = batch.map { it.recordingId }.filterNot(donors::containsKey)
            val rows = readBatch(missing) ?: return base
            for (candidate in batch) {
                currentCoroutineContext().ensureActive()
                val prediction = profile.predict(donors[candidate.recordingId] ?: rows.getValue(candidate.recordingId))
                if (prediction != null && prediction.contextSupport >= 2 && candidate.components.explicitPreference == 0.0) {
                    contextSupported++
                }
                output.add(candidate.withPersonalContentPrediction(prediction, policy))
            }
        }
        if (!scope.isCurrent()) return base
        onContextSupport(contextSupported)
        return output.sortedWith(compareByDescending<RankedRecordingCandidate> { it.score }.thenBy { it.recordingId })
    }
}

internal fun RankedRecordingCandidate.withPersonalContentPrediction(
    prediction: LabPersonalContentPrediction?,
    policy: PersonalRankerPolicy,
): RankedRecordingCandidate {
    if (prediction == null || components.explicitPreference != 0.0) return this
    val older = prediction.olderAffinity ?: 0.0
    val recent = prediction.recentAffinity ?: 0.0
    return withTasteAdjustment(MusicTasteProfileScore(
        adjustment = 12.0 * prediction.affinity,
        longTermPositive = older.coerceAtLeast(0.0),
        longTermNegative = (-older).coerceAtLeast(0.0),
        recentPositive = recent.coerceAtLeast(0.0),
        recentNegative = (-recent).coerceAtLeast(0.0),
        protectedByDirectRating = false,
    ), policy)
}
