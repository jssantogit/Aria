package com.music.aria.data.listening

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class LabPersonalContextDiagnostics(
    val supportedCandidates: Int,
    val scoreChangedCandidates: Int,
    val rankingChanged: Boolean,
) {
    init {
        require(supportedCandidates >= 0 && scoreChangedCandidates in 0..supportedCandidates)
        require(!rankingChanged || scoreChangedCandidates > 0)
    }
}

/** Lab-only streaming consumer: hold donor semantics and one candidate batch. */
internal class LabPersonalAggregateReranker(
    private val readPlan: suspend (List<String>, Long) -> LabPersonalAggregatePlan,
    private val now: () -> Long,
    private val openScope: () -> MusicSemanticReadScope?,
    private val policy: PersonalRankerPolicy = PersonalRankerPolicy(),
    private val chunkSize: Int = 400,
    private val contextHistory: (() -> List<LabObservation>)? = null,
    private val onContextDiagnostics: (LabPersonalContextDiagnostics) -> Unit = {},
    private val artistIds: (() -> Map<String, String>)? = null,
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
        val suppliedArtistIds = artistIds?.invoke()
        fun hasCanonicalArtist(id: String): Boolean =
            suppliedArtistIds == null || suppliedArtistIds[id]?.isNotBlank() == true
        // When the Room arm supplies canonical credits, an unidentifiable donor
        // is excluded rather than treated as an independent artist.
        val olderSeeds = plan.older.filter { hasCanonicalArtist(it.recordingId) }
        val recentSeeds = plan.recent.filter { hasCanonicalArtist(it.recordingId) }
        val context = contextHistory?.let { labPersonalContextSeeds(it(), plan.directRatings, eligible, cutoff) }
            .orEmpty().takeIf { it.size >= 2 }.orEmpty().filter { hasCanonicalArtist(it.recordingId) }
        val donorIds = (olderSeeds + recentSeeds + context).map { it.recordingId }.distinct().sorted()
        require(donorIds.all { it in eligible })
        if (donorIds.isEmpty()) return base
        val donorArtistIds = if (suppliedArtistIds == null) emptyMap() else
            donorIds.associateWith { suppliedArtistIds.getValue(it) }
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
        val durableProfile = if (context.isEmpty()) null else {
            val durableIds = (olderSeeds + recentSeeds).mapTo(hashSetOf()) { it.recordingId }
            LabPersonalContentProfile(olderSeeds, recentSeeds, donors.filterKeys { it in durableIds },
                artistIds = donorArtistIds.filterKeys { it in durableIds })
        }
        val profile = LabPersonalContentProfile(olderSeeds, recentSeeds, donors, context, donorArtistIds)
        if (!profile.hasPotentialSupport) {
            // No candidate can obtain the required two independent artist
            // contributions in any horizon. Keep the native ranking without scanning candidates.
            if (contextHistory != null && scope.isCurrent()) {
                onContextDiagnostics(LabPersonalContextDiagnostics(0, 0, false))
            }
            return base
        }
        val output = ArrayList<RankedRecordingCandidate>(base.size)
        val durableOutput = if (durableProfile == null) null else ArrayList<RankedRecordingCandidate>(base.size)
        var contextSupported = 0
        var contextScoreChanges = 0
        for (batch in base.chunked(chunkSize)) {
            val missing = batch.map { it.recordingId }.filterNot(donors::containsKey)
            val rows = readBatch(missing) ?: return base
            for (candidate in batch) {
                currentCoroutineContext().ensureActive()
                val evidence = donors[candidate.recordingId] ?: rows.getValue(candidate.recordingId)
                val prediction = profile.predict(evidence)
                val contextCandidate = candidate.withPersonalContentPrediction(prediction, policy)
                if (durableProfile != null && durableOutput != null) {
                    val durablePrediction = durableProfile.predict(evidence)
                    val durableCandidate = candidate.withPersonalContentPrediction(durablePrediction, policy)
                    if (prediction != null && prediction.contextSupport >= 2 && candidate.components.explicitPreference == 0.0) {
                        contextSupported++
                        require(contextCandidate.score + 1e-12 >= durableCandidate.score) {
                            "Positive-only context lowered a durable candidate score: ${candidate.recordingId}"
                        }
                        if (contextCandidate.score != durableCandidate.score) contextScoreChanges++
                    }
                    durableOutput.add(durableCandidate)
                }
                output.add(contextCandidate)
            }
        }
        if (!scope.isCurrent()) return base
        val sorted = output.sortedWith(compareByDescending<RankedRecordingCandidate> { it.score }.thenBy { it.recordingId })
        if (!scope.isCurrent()) return base
        if (durableOutput == null) {
            if (contextHistory != null) onContextDiagnostics(LabPersonalContextDiagnostics(0, 0, false))
            return sorted
        }
        val durableSorted = durableOutput.sortedWith(
            compareByDescending<RankedRecordingCandidate> { it.score }.thenBy { it.recordingId },
        )
        if (!scope.isCurrent()) return base
        onContextDiagnostics(LabPersonalContextDiagnostics(
            supportedCandidates = contextSupported,
            scoreChangedCandidates = contextScoreChanges,
            rankingChanged = sorted.map { it.recordingId } != durableSorted.map { it.recordingId },
        ))
        return sorted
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
