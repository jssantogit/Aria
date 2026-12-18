package com.music.aria.data.listening

/** Stable synthetic-only protocol. One row per marginal slice, never per recording. */
internal fun LabManualReplayPair.strataMetricLines(key: LabComparisonKey): List<String> {
    require(key.split == LabSplit.CALIBRATION && key.ordinal == 350)
    val slices = familiarity.map { (group, slice) -> Triple("FAMILIARITY", group.name, slice) } +
        currentRating.map { (group, slice) -> Triple("RATING", group.name, slice) }
    require(familiarity.keys == LabManualChoiceFamiliarity.values().toSet())
    require(currentRating.keys == LabManualChoiceRating.values().toSet())
    require(reference.observedChoices == challenger.observedChoices)
    for (partition in listOf(familiarity.values, currentRating.values)) {
        require(partition.sumOf { it.reference.choices } == reference.observedChoices)
        require(partition.sumOf { it.challenger.choices } == challenger.observedChoices)
        require(partition.sumOf { it.transitions.gainedHit } == transitions.gainedHit)
        require(partition.sumOf { it.transitions.lostHit } == transitions.lostHit)
    }
    return slices.map { (axis, group, row) ->
        val a = row.reference
        val b = row.challenger
        val t = row.transitions
        require(a.choices == b.choices && a.choices in 0..112)
        require(a.rankedChoices in 0..a.choices && b.rankedChoices in 0..b.choices)
        val metrics = listOf(a.hitRateAtK, b.hitRateAtK, a.reciprocalRankAtK, b.reciprocalRankAtK,
            a.discountedHitAtK, b.discountedHitAtK)
        require(metrics.all { if (a.choices == 0) it == null else it != null && it.isFinite() && it in 0.0..1.0 })
        val counts = listOf(t.bothHit, t.gainedHit, t.lostHit, t.bothMiss, t.rankWins, t.rankTies, t.rankLosses)
        require(counts.all { it in 0..a.choices })
        require(counts.take(4).sum() == a.choices && counts.drop(4).sum() == a.choices)
        if (a.choices > 0) {
            require(kotlin.math.abs(requireNotNull(a.hitRateAtK) - (t.bothHit + t.lostHit).toDouble() / a.choices) <= 1e-12)
            require(kotlin.math.abs(requireNotNull(b.hitRateAtK) - (t.bothHit + t.gainedHit).toDouble() / a.choices) <= 1e-12)
        }
        (listOf("ARIA_MANUAL_STRATA_V1", key.ordinal, key.profile, key.ratingMode, axis, group,
            a.choices, a.rankedChoices, b.rankedChoices) + metrics + counts)
            .joinToString(",") { it?.toString() ?: "" }
    }
}
