package com.music.aria.data.listening

import kotlin.math.ln

/** Conditional discovery metric, not a change to the normal recommendation list. */
internal data class LabDiscoveryChoice(
    val poolSize: Int,
    val referenceRank: Int?,
    val challengerRank: Int?,
) {
    init {
        require(poolSize > 0)
        require(referenceRank == null || referenceRank in 1..poolSize)
        require(challengerRank == null || challengerRank in 1..poolSize)
    }
}

internal data class LabDiscoverySummary(
    val choices: Int,
    val meanPoolSize: Double?,
    val uniformHitAtK: Double?,
    val uniformMrrAtK: Double?,
    val uniformDiscountedHitAtK: Double?,
    val poolsAtMostK: Int,
    val referenceHitAtK: Double?,
    val challengerHitAtK: Double?,
    val referenceMrrAtK: Double?,
    val challengerMrrAtK: Double?,
    val referenceDiscountedHitAtK: Double?,
    val challengerDiscountedHitAtK: Double?,
    val transitions: LabManualChoiceTransitions,
)

/**
 * Rank only within the same causally unobserved candidate pool. Scope is
 * constructed without the next choice; the target is used solely by evaluation.
 * An observed interruption also means the item is no longer never-observed.
 */
internal fun labUnobservedChoice(
    eligible: Set<String>,
    observed: List<LabObservation>,
    target: String,
    reference: List<String>,
    challenger: List<String>,
): LabDiscoveryChoice? {
    require(target in eligible && observed.all { it.recordingId in eligible })
    require(listOf(reference, challenger).all { rows ->
        rows.size == rows.toSet().size && rows.all { it in eligible }
    })
    val pool = eligible - observed.mapTo(hashSetOf()) { it.recordingId }
    if (target !in pool) return null
    fun rank(rows: List<String>): Int? =
        rows.filter { it in pool }.indexOf(target).takeIf { it >= 0 }?.plus(1)
    return LabDiscoveryChoice(pool.size, rank(reference), rank(challenger))
}

internal fun labSummarizeDiscovery(choices: List<LabDiscoveryChoice>, k: Int): LabDiscoverySummary {
    require(k in 1..100)
    val n = choices.size
    val pairs = choices.map { (it.referenceRank?.coerceAtMost(k + 1) ?: k + 1) to
        (it.challengerRank?.coerceAtMost(k + 1) ?: k + 1) }
    val t = LabManualChoiceTransitions(
        pairs.count { (a, b) -> a <= k && b <= k },
        pairs.count { (a, b) -> a > k && b <= k },
        pairs.count { (a, b) -> a <= k && b > k },
        pairs.count { (a, b) -> a > k && b > k },
        pairs.count { (a, b) -> b < a },
        pairs.count { (a, b) -> b == a },
        pairs.count { (a, b) -> b > a },
    )
    if (n == 0) return LabDiscoverySummary(0, null, null, null, null, 0, null, null, null, null, null, null, t)
    fun metric(reference: Boolean, score: (Int) -> Double): Double =
        pairs.map { (a, b) -> (if (reference) a else b).let { if (it <= k) score(it) else 0.0 } }.average()
    return LabDiscoverySummary(
        n, choices.map { it.poolSize }.average(),
        choices.map { minOf(k, it.poolSize).toDouble() / it.poolSize }.average(),
        choices.map { row -> (1..minOf(k, row.poolSize)).sumOf { 1.0 / it } / row.poolSize }.average(),
        choices.map { row -> (1..minOf(k, row.poolSize)).sumOf { ln(2.0) / ln(it + 1.0) } / row.poolSize }.average(),
        choices.count { it.poolSize <= k },
        metric(true) { 1.0 }, metric(false) { 1.0 },
        metric(true) { 1.0 / it }, metric(false) { 1.0 / it },
        metric(true) { ln(2.0) / ln(it + 1.0) }, metric(false) { ln(2.0) / ln(it + 1.0) }, t,
    )
}
