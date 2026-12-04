package com.music.aria.data.listening

/** A matched seed is independent recording evidence, even across multiple shared relations. */
internal data class MusicNeighborSeed(
    val recordingId: String,
    val stars: Double,
    val overlap: MusicIdentityOverlap,
)

internal data class MusicNeighborhoodEvidence(
    val recordingId: String,
    val positiveSeeds: List<MusicNeighborSeed>,
    val negativeSeeds: List<MusicNeighborSeed>,
    /** False means a high-degree neighborhood exceeded the safety budget. */
    val complete: Boolean = true,
)

/**
 * Sparse inverted index over rated recordings, not all recording pairs.
 * Only known, valid direct track ratings seed the index. Keep positive and
 * negative evidence separate; no inferred ratings, no artist-star propagation.
 * This is a candidate feature, not the final score or an embedding.
 */
internal class MusicIdentityNeighborhood(
    identities: Map<String, MusicIdentityEvidence>,
    ratings: Map<String, ExplicitRecordingRatingSignal>,
    private val maximumMatchedSeeds: Int = 500,
) {
    private val seeds: Map<String, Pair<MusicIdentityEvidence, Double>>
    private val postings: Map<MusicIdentityKey, List<String>>

    init {
        require(maximumMatchedSeeds in 1..5_000)
        require(identities.all { (id, row) -> id == row.recordingId })
        require(ratings.all { (id, row) -> id == row.recordingId })
        seeds = identities.mapNotNull { (id, identity) ->
            val stars = ratings[id]?.currentRating ?: return@mapNotNull null
            if (!stars.isFinite() || stars !in 1.0..5.0 || stars * 2 != kotlin.math.floor(stars * 2) ||
                stars == 3.0) return@mapNotNull null
            id to (identity to stars)
        }.toMap()
        val index = mutableMapOf<MusicIdentityKey, MutableList<String>>()
        for ((id, seed) in seeds.toSortedMap()) {
            for (key in seed.first.keys()) index.getOrPut(key) { mutableListOf() }.add(id)
        }
        postings = index.mapValues { it.value.toList() }
    }

    fun evidence(candidate: MusicIdentityEvidence): MusicNeighborhoodEvidence {
        val matchedIds = sortedSetOf<String>()
        for (key in candidate.keys()) {
            for (id in postings[key].orEmpty()) {
                if (id == candidate.recordingId) continue
                matchedIds.add(id)
                if (matchedIds.size > maximumMatchedSeeds) {
                    // Do not turn the first N lexicographic IDs into biased evidence.
                    return MusicNeighborhoodEvidence(candidate.recordingId, emptyList(), emptyList(), complete = false)
                }
            }
        }
        val matches = matchedIds.map { id ->
            val (identity, stars) = seeds.getValue(id)
            MusicNeighborSeed(id, stars, candidate.overlap(identity))
        }
        return MusicNeighborhoodEvidence(
            recordingId = candidate.recordingId,
            positiveSeeds = matches.filter { it.stars > 3.0 },
            negativeSeeds = matches.filter { it.stars < 3.0 },
        )
    }
}
