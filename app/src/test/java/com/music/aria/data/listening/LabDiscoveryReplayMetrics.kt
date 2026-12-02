package com.music.aria.data.listening

/** One aggregate row per predeclared synthetic cell; no recording identifiers. */
internal fun LabDiscoverySummary.metricLine(key: LabComparisonKey, catalog: LabSharedCatalogKey): String {
    require(key.split == LabSplit.CALIBRATION)
    require((key.ordinal == 350 && catalog.seed == 12345L) ||
        (key.ordinal in 370..371 && catalog.seed == 12345L) ||
        (key.ordinal in 372..373 && catalog.seed == 67890L))
    require(choices in 0..112)
    val rates = listOf(uniformHitAtK, uniformMrrAtK, uniformDiscountedHitAtK, referenceHitAtK, challengerHitAtK, referenceMrrAtK,
        challengerMrrAtK, referenceDiscountedHitAtK, challengerDiscountedHitAtK)
    require(rates.all { if (choices == 0) it == null else it != null && it.isFinite() && it in 0.0..1.0 })
    require(if (choices == 0) meanPoolSize == null else meanPoolSize != null && meanPoolSize.isFinite() && meanPoolSize in 1.0..48.0)
    require(poolsAtMostK in 0..choices)
    val t = transitions
    val counts = listOf(t.bothHit, t.gainedHit, t.lostHit, t.bothMiss, t.rankWins, t.rankTies, t.rankLosses)
    require(counts.all { it in 0..choices } && counts.take(4).sum() == choices && counts.drop(4).sum() == choices)
    if (choices > 0) {
        require(kotlin.math.abs(requireNotNull(referenceHitAtK) - (t.bothHit + t.lostHit).toDouble() / choices) <= 1e-12)
        require(kotlin.math.abs(requireNotNull(challengerHitAtK) - (t.bothHit + t.gainedHit).toDouble() / choices) <= 1e-12)
    }
    return (listOf("ARIA_DISCOVERY_REPLAY_V1", catalog.seed, key.ordinal, key.profile, key.ratingMode, choices, poolsAtMostK, meanPoolSize)
        + rates + counts).joinToString(",") { it?.toString() ?: "" }
}
