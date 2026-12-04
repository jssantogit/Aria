package com.music.aria.data.listening

/** Full-list diagnostic, not a new ranking objective or a satisfaction metric. */
internal data class LabSparseRankDepth(
    val choices: Int,
    val referenceRankSum: Long,
    val personalRankSum: Long,
    val referenceTop10: Int,
    val personalTop10: Int,
    val referenceTop100: Int,
    val personalTop100: Int,
    val wins: Int,
    val ties: Int,
    val losses: Int,
) {
    init {
        require(choices > 0)
        require(wins + ties + losses == choices)
    }
}

internal fun labSparseRankDepth(
    targets: List<LabObservation>,
    eligible: Set<String>,
    reference: Map<Long, List<String>>,
    personal: Map<Long, List<String>>,
): LabSparseRankDepth {
    require(eligible.size >= 100 && targets.isNotEmpty())
    require(targets.map { it.startedAt }.distinct().size == targets.size)
    var referenceSum = 0L
    var personalSum = 0L
    var reference10 = 0
    var personal10 = 0
    var reference100 = 0
    var personal100 = 0
    var wins = 0
    var ties = 0
    var losses = 0
    for (target in targets) {
        require(target.recordingId in eligible)
        fun position(rows: Map<Long, List<String>>): Int {
            val ranking = rows.getValue(target.startedAt)
            require(ranking.size == eligible.size && ranking.toSet() == eligible)
            return (ranking.indexOf(target.recordingId) + 1).also { require(it in 1..eligible.size) }
        }
        val before = position(reference)
        val after = position(personal)
        referenceSum += before
        personalSum += after
        if (before <= 10) reference10++
        if (after <= 10) personal10++
        if (before <= 100) reference100++
        if (after <= 100) personal100++
        when {
            after < before -> wins++
            after > before -> losses++
            else -> ties++
        }
    }
    return LabSparseRankDepth(targets.size, referenceSum, personalSum,
        reference10, personal10, reference100, personal100, wins, ties, losses)
}
