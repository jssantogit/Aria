package com.music.aria.data.listening

/**
 * Experimental, bounded evidence for unrated recordings. Values are ranking
 * adjustments, NOT stars or learned probabilities. Direct track feedback is
 * never reinterpreted by the artist/album or neighbor channels.
 */
internal data class MusicRelationshipPriorScore(
    val recordingId: String,
    val entityAdjustment: Double,
    val neighborAdjustment: Double,
    val adjustment: Double,
    val entityCount: Int,
    val positiveSeedCount: Int,
    val negativeSeedCount: Int,
    val protectedByDirectRating: Boolean,
    val neighborEvidenceComplete: Boolean,
)

/** Initial calibration hypothesis; not a production tuning decision. */
internal class MusicRelationshipPrior(
    private val policy: PersonalRankerPolicy = PersonalRankerPolicy(),
    private val maximumEntityAdjustment: Double = 4.0,
    private val maximumNeighborAdjustment: Double = 4.0,
    private val maximumTotalAdjustment: Double = 6.0,
) {
    init {
        require(maximumEntityAdjustment.isFinite() && maximumEntityAdjustment in 0.0..10.0)
        require(maximumNeighborAdjustment.isFinite() && maximumNeighborAdjustment in 0.0..10.0)
        require(maximumTotalAdjustment.isFinite() && maximumTotalAdjustment in 0.0..10.0)
    }

    fun score(
        preference: MusicPreferenceEvidence,
        neighborhood: MusicNeighborhoodEvidence,
    ): MusicRelationshipPriorScore {
        require(preference.recordingId == neighborhood.recordingId)
        require(preference.direct == null || preference.direct.recordingId == preference.recordingId)
        require(preference.related.map { it.key }.distinct().size == preference.related.size)
        val seeds = neighborhood.positiveSeeds + neighborhood.negativeSeeds
        require(neighborhood.complete || seeds.isEmpty()) { "Incomplete neighborhoods cannot carry partial evidence" }
        require(seeds.map { it.recordingId }.distinct().size == seeds.size)
        require(seeds.none { it.recordingId == preference.recordingId })
        require(neighborhood.positiveSeeds.all { it.stars > 3.0 && it.stars <= 5.0 })
        require(neighborhood.negativeSeeds.all { it.stars >= 1.0 && it.stars < 3.0 })

        val protected = preference.direct?.currentRating != null
        val entity = if (protected || preference.related.isEmpty()) 0.0 else
            maximumEntityAdjustment * preference.related.map { unitPreference(it.stars) }.average()
        // Shrink sparse neighbor evidence; shared artist/release/group edges
        // never turn one seed into three independent votes.
        val neighbor = if (protected || !neighborhood.complete || seeds.isEmpty()) 0.0 else
            maximumNeighborAdjustment * seeds.sumOf { unitPreference(it.stars) } / (seeds.size + 2.0)
        return MusicRelationshipPriorScore(
            recordingId = preference.recordingId,
            entityAdjustment = entity,
            neighborAdjustment = neighbor,
            adjustment = (entity + neighbor).coerceIn(-maximumTotalAdjustment, maximumTotalAdjustment),
            entityCount = preference.related.size,
            positiveSeedCount = neighborhood.positiveSeeds.size,
            negativeSeedCount = neighborhood.negativeSeeds.size,
            protectedByDirectRating = protected,
            neighborEvidenceComplete = neighborhood.complete,
        )
    }

    private fun unitPreference(stars: Double): Double {
        val raw = policy.explicitPreference(stars)
        val bound = if (raw >= 0.0) policy.favoriteExplicitScore else -policy.minimumExplicitScore
        return if (bound > 0.0 && bound.isFinite()) (raw / bound).coerceIn(-1.0, 1.0) else 0.0
    }
}
