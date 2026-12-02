package com.music.aria.data.listening

/**
 * Lab-only factor probe. Distinguish a recording new to this listener from an
 * item missing a trained vector. Do not use unknown items as negative evidence.
 */
internal data class LabDiscoveryFactorRanking(
    val unseenCount: Int,
    val supportOrder: List<String>,
    val factorOrder: List<String>,
)

internal class LabDiscoveryFactorProbe(private val model: LabLatentFactorModel) {
    fun rank(request: LabDecisionRequest): LabDiscoveryFactorRanking {
        require(request.eligible.size <= 2_000)
        require(request.observed.all { it.recordingId in request.eligible && it.endedAt < request.cutoff })
        require(request.ratingActions.all { it.recordingId in request.eligible && it.at < request.cutoff })
        require(request.entityRatingActions.isEmpty())
        val unseen = request.eligible - request.observed.mapTo(hashSetOf()) { it.recordingId }
        val rated = request.ratingActions.associate { it.recordingId to it.value }
        // Independent of the target; an explicit rating without playback is not an
        // unpersonalized discovery candidate. Current CLEAR is not a rating.
        val pool = unseen.filterNot { rated[it] != null }.toSet()
        val prediction = LabTemporalFactorPredictor(model).predict(model.catalogKey, request.cutoff,
            LabCollaborativeHistory("discovery-probe", request.observed, request.ratingActions), request.eligible).combined
        val matched = pool.intersect(prediction.keys).intersect(model.itemSupport.keys)
        // Support is training listener count, not a public popularity estimate.
        val support = matched.sortedWith(compareByDescending<String> { model.itemSupport.getValue(it) }.thenBy { it })
        val factors = matched.sortedWith(compareByDescending<String> { prediction.getValue(it) }.thenBy { it })
        check(support.toSet() == factors.toSet())
        return LabDiscoveryFactorRanking(pool.size, support, factors)
    }
}

internal data class LabDiscoveryFactorReport(
    val unseenTargets: Int,
    val supportedTargets: Int,
    val noSupportedPool: Int,
    val unsupportedTarget: Int,
    val meanUnseenPool: Double?,
    val matched: LabDiscoverySummary,
)

/** Fixed positive-only replay; no future target enters the ranking request. */
internal fun labDiscoveryFactorReplay(
    history: List<LabObservation>,
    ratings: List<LabRatingAction>,
    eligible: Set<String>,
    start: Long,
    endExclusive: Long,
    k: Int = 10,
    rank: (LabDecisionRequest) -> LabDiscoveryFactorRanking,
): LabDiscoveryFactorReport {
    require(start >= 0 && endExclusive > start && eligible.isNotEmpty() && eligible.size <= 2_000)
    require(history.size <= 10_000 && ratings.size <= 10_000 && k in 1..100)
    require(history.all { it.recordingId in eligible && it.startedAt >= 0 && it.startedAt < it.endedAt && it.endedAt < endExclusive })
    require(history.zipWithNext().all { (a, b) -> a.endedAt < b.startedAt })
    val ends = history.map { it.recordingId to it.endedAt }.toSet()
    require(ratings.all { (it.recordingId to it.at) in ends })
    require(ratings.zipWithNext().all { (a, b) -> a.at <= b.at })
    require(ratings.map { it.recordingId to it.at }.distinct().size == ratings.size)
    val matched = mutableListOf<LabDiscoveryChoice>()
    val pools = mutableListOf<Int>()
    var noPool = 0
    var missing = 0
    for ((index, target) in history.withIndex()) {
        if (target.startedAt < start || !target.manual || target.outcome != LabOutcome.COMPLETED) continue
        val prior = history.take(index)
        val unseen = eligible - prior.mapTo(hashSetOf()) { it.recordingId }
        if (target.recordingId !in unseen) continue
        val request = LabDecisionRequest(target.startedAt, eligible.toSet(), prior,
            ratings.filter { it.at < target.startedAt })
        val result = rank(request)
        require(result.unseenCount == unseen.size)
        val a = result.supportOrder
        val b = result.factorOrder
        require(a.size == a.toSet().size && b.size == b.toSet().size && a.toSet() == b.toSet())
        require(a.all { it in unseen })
        pools.add(unseen.size)
        when {
            a.isEmpty() -> noPool++
            target.recordingId !in a -> missing++
            else -> matched.add(LabDiscoveryChoice(a.size, a.indexOf(target.recordingId) + 1,
                b.indexOf(target.recordingId) + 1))
        }
    }
    require(pools.size <= 112)
    check(pools.size == matched.size + noPool + missing)
    return LabDiscoveryFactorReport(pools.size, matched.size, noPool, missing,
        pools.takeIf { it.isNotEmpty() }?.average(), labSummarizeDiscovery(matched, k))
}
