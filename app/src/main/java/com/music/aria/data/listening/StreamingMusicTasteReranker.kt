package com.music.aria.data.listening

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Experimental scalable path: build profiles from evidence-bearing recordings,
 * then score eligible candidates in bounded metadata batches under one opaque
 * authorized scope. No candidate truncation, persistence, or production wiring.
 * A scope invalidation observed at any boundary discards the entire adjustment.
 * The scope is not a cross-database transaction or a historical catalog snapshot.
 */
internal class StreamingMusicTasteReranker(
    private val readPlan: suspend (List<String>) -> MusicTasteSeedPlan,
    private val openScope: () -> MusicSemanticReadScope?,
    private val builder: MusicTasteProfileBuilder = MusicTasteProfileBuilder(),
    private val scorer: MusicTasteProfileScorer = MusicTasteProfileScorer(),
    private val scorePolicy: PersonalRankerPolicy = PersonalRankerPolicy(),
    private val chunkSize: Int = 400,
    private val excludeOwnContribution: Boolean = true,
    private val guard: MusicTasteMatchGuard = MusicTasteMatchGuard(),
) : ExperimentalPersonalReranker {
    init { require(chunkSize in 1..500) }

    override suspend fun rerank(base: List<RankedRecordingCandidate>): List<RankedRecordingCandidate> {
        if (base.isEmpty()) return base
        val ids = base.validateTasteBase()
        val eligible = ids.toHashSet()
        val scope = openScope() ?: return base
        if (!scope.isCurrent()) return base
        val plan = readPlan(ids)
        require(plan.candidateCount == ids.size)
        if (plan.status != MusicTasteSeedPlanStatus.COMPLETE || !scope.isCurrent()) return base
        require(plan.inputs.keys.all { it in eligible } && plan.directRatings.keys.all { it in eligible })
        require(plan.inputs.all { (id, input) ->
            input.temporal.recordingId == id && input.rating == plan.directRatings[id]
        })
        if (!base.matchesTasteRatings(plan.directRatings) || plan.inputs.isEmpty()) return base
        val seedRows = linkedMapOf<String, MusicSemanticEvidence>()
        for (chunk in plan.inputs.keys.sorted().chunked(chunkSize)) {
            currentCoroutineContext().ensureActive()
            if (!scope.isCurrent()) return base
            val rows = scope.read(chunk)
            if (!scope.isCurrent()) return base
            require(rows.keys == chunk.toSet() && rows.all { (id, row) -> id == row.recordingId })
            seedRows.putAll(rows)
        }
        val seeds = plan.inputs.toSortedMap().flatMap { (id, input) ->
            musicTasteSeedsForRecording(plan.cutoff, seedRows.getValue(id), input.temporal, input.rating)
        }
        val profiles = builder.build(seeds).profiles
        if (profiles.isEmpty()) return base
        val result = ArrayList<RankedRecordingCandidate>(base.size)
        for (batch in base.chunked(chunkSize)) {
            currentCoroutineContext().ensureActive()
            if (!scope.isCurrent()) return base
            val missing = batch.map { it.recordingId }.filterNot(seedRows::containsKey)
            val rows = if (missing.isEmpty()) emptyMap() else scope.read(missing)
            if (!scope.isCurrent()) return base
            require(rows.keys == missing.toSet() && rows.all { (id, row) -> id == row.recordingId })
            for (candidate in batch) {
                val evidence = seedRows[candidate.recordingId] ?: rows.getValue(candidate.recordingId)
                val affinity = builder.match(evidence, profiles, excludeOwnContribution, guard)
                result += candidate.withTasteAdjustment(
                    scorer.score(affinity, candidate.features.explicitRating), scorePolicy,
                )
            }
        }
        if (!scope.isCurrent()) return base
        return result.sortedWith(compareByDescending<RankedRecordingCandidate> { it.score }.thenBy { it.recordingId })
    }
}
