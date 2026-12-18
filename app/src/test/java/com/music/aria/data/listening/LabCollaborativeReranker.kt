package com.music.aria.data.listening

/** Lab-only adapter; native score composition and other pipeline stages remain unchanged. */
internal class LabCollaborativeReranker(
    private val model: LabLatentFactorModel,
    private val temporal: Boolean,
    private val history: () -> LabCollaborativeHistory,
    private val now: () -> Long,
    private val policy: PersonalRankerPolicy = PersonalRankerPolicy(),
    private val temporalPolicy: LabTemporalFactorPolicy = LabTemporalFactorPolicy(),
    private val openColdScope: (() -> MusicSemanticReadScope?)? = null,
    private val projectedFactors: Map<String, List<Double>> = emptyMap(),
) : ExperimentalPersonalReranker {
    override suspend fun rerank(base: List<RankedRecordingCandidate>): List<RankedRecordingCandidate> {
        require(projectedFactors.isEmpty() || (temporal && openColdScope == null))
        if (base.isEmpty()) return base
        val eligible = base.validateTasteBase().toSet()
        require(base.all { it.components.collaborativeFactorAdjustment == 0.0 })
        val snapshot = history()
        val cutoff = now()
        val direct = snapshot.ratings.associate { it.recordingId to
            MusicTasteDirectRating(it.recordingId, it.value, it.at) }
        if (!base.matchesTasteRatings(direct)) return base
        val predictions = if (temporal)
            LabTemporalFactorPredictor(model, temporalPolicy).predict(model.catalogKey, cutoff, snapshot, eligible,
                projectedFactors.filterKeys { it in eligible }).combined
        else model.predict(model.catalogKey, cutoff, snapshot, eligible)
        if (predictions.isEmpty()) return base
        val extended = if (openColdScope != null && eligible.size <= 2_000 && eligible.any { it !in model.itemFactors }) {
            val scope = openColdScope()
            if (scope == null || !scope.isCurrent()) predictions else {
                val metadata = scope.read(eligible.sorted())
                if (!scope.isCurrent()) predictions else {
                    val projected = LabColdItemPrior.extend(model, predictions, eligible, metadata)
                    if (scope.isCurrent()) projected else predictions
                }
            }
        } else predictions
        return base.map { candidate ->
            val prediction = extended[candidate.recordingId]
            val delta = if (candidate.components.explicitPreference != 0.0 || prediction == null) 0.0
            else 12.0 * prediction
            require(delta.isFinite() && delta in -12.0..12.0)
            if (delta == 0.0) candidate else {
                val total = (candidate.score + delta).coerceIn(policy.minimumScore, policy.maximumScore)
                candidate.copy(score = total, components = candidate.components.copy(
                    total = total, collaborativeFactorAdjustment = total - candidate.score))
            }
        }.sortedWith(compareByDescending<RankedRecordingCandidate> { it.score }.thenBy { it.recordingId })
    }
}
