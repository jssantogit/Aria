package com.music.aria.data.listening

/** Local evidence only: no listener identifier, population vector or inferred stars. */
internal data class LabPersonalEvidenceSeed(
    val recordingId: String,
    val target: Double,
    val weight: Double,
    val explicit: Boolean,
) {
    init {
        require(recordingId.isNotBlank())
        require(target.isFinite() && target in -1.0..1.0 && target != 0.0)
        require(weight.isFinite() && weight > 0.0 && weight <= 1.0)
    }
}

/** Same shrinkage and native star normalization as the raw-history reference. */
internal fun labPersonalWindowSeed(
    id: String,
    cutoff: Long,
    recent: Boolean,
    window: TasteWindowEvidence,
    rating: MusicTasteDirectRating?,
    policy: PersonalRankerPolicy = PersonalRankerPolicy(),
): LabPersonalEvidenceSeed? {
    require(cutoff >= 7 * 86_400_000L)
    require(rating == null || (rating.recordingId == id && rating.changedAtEpochMs in 0 until cutoff))
    val stars = rating?.stars
    if (stars != null) {
        require(stars.isFinite() && stars in 1.0..5.0)
        if ((rating.changedAtEpochMs >= cutoff - 7 * 86_400_000L) != recent) return null
        val score = policy.explicitPreference(stars)
        val bound = if (score >= 0.0) policy.favoriteExplicitScore else -policy.minimumExplicitScore
        if (score == 0.0) return null
        return LabPersonalEvidenceSeed(id, (score / bound).coerceIn(-1.0, 1.0), 1.0, true)
    }
    val n = window.observations
    if (n < 2.0) return null
    val target = requireNotNull(window.balance)
    if (target == 0.0) return null
    return LabPersonalEvidenceSeed(id, target, n / (n + 4.0), false)
}

/** Shared scoring kernel. The bounded profile keeps only donor semantics. */
internal class LabPersonalContentProfile(
    older: List<LabPersonalEvidenceSeed>,
    recent: List<LabPersonalEvidenceSeed>,
    donorMetadata: Map<String, MusicSemanticEvidence>,
    context: List<LabPersonalEvidenceSeed> = emptyList(),
    artistIds: Map<String, String> = emptyMap(),
) {
    private data class Donor(
        val seed: LabPersonalEvidenceSeed,
        val evidence: MusicSemanticEvidence,
        val artistId: String,
    )
    private val fields = MusicSemanticField.values()
    private fun bind(rows: List<LabPersonalEvidenceSeed>, donorMetadata: Map<String, MusicSemanticEvidence>): List<Donor> {
        require(rows.size <= 128 && rows.map { it.recordingId }.distinct().size == rows.size)
        return rows.sortedBy { it.recordingId }.map {
            Donor(it, donorMetadata.getValue(it.recordingId), artistIds[it.recordingId] ?: it.recordingId)
        }.filter { hasUsableFields(it.evidence) }
    }
    private val olderDonors = bind(older, donorMetadata)
    private val recentDonors = bind(recent, donorMetadata)
    private val contextDonors = bind(context, donorMetadata)
    init {
        require(context.size <= 16 && context.all { !it.explicit && it.target == 1.0 && it.weight <= 0.5 })
        val donorIds = (older + recent + context).mapTo(hashSetOf()) { it.recordingId }
        require(donorMetadata.keys == donorIds)
        require(donorMetadata.all { (id, row) -> id == row.recordingId })
        require(artistIds.isEmpty() || artistIds.keys == donorIds)
        require(artistIds.values.all { it.isNotBlank() })
    }

    private fun independentArtistCount(rows: List<Donor>): Int = rows.map { it.artistId }.distinct().size

    /**
     * Necessary (not sufficient) support for any prediction. A donor can match
     * two channels only if it has two complete, nonempty label fields itself.
     * Each horizon requires two independent artists, not merely two recordings.
     * Multiple recordings from one artist share one capped contribution.
     */
    val hasPotentialSupport: Boolean =
        independentArtistCount(olderDonors) >= 2 ||
            independentArtistCount(recentDonors) >= 2 ||
            independentArtistCount(contextDonors) >= 2

    private fun hasUsableFields(evidence: MusicSemanticEvidence): Boolean =
        fields.count { field ->
            evidence.labels[field]?.let {
                it.coverage == MusicSemanticCoverage.COMPLETE && it.values.isNotEmpty()
            } == true
        } >= 2

    private fun similarity(a: MusicSemanticEvidence, b: MusicSemanticEvidence): Double? {
        var count = 0
        var sum = 0.0
        for (field in fields) {
            val left = a.labels[field] ?: continue
            val right = b.labels[field] ?: continue
            if (left.coverage != MusicSemanticCoverage.COMPLETE ||
                right.coverage != MusicSemanticCoverage.COMPLETE ||
                left.values.isEmpty() || right.values.isEmpty()) continue
            val intersection = left.values.count { it in right.values }
            val overlap = intersection.toDouble() / (left.values.size + right.values.size - intersection)
            if (overlap >= 0.5) {
                count++
                sum += overlap
            }
        }
        return if (count < 2) null else sum / count
    }

    private data class Window(val affinity: Double, val support: Int)

    private fun window(candidate: MusicSemanticEvidence, rows: List<Donor>): Window? {
        if (independentArtistCount(rows) < 2) return null
        var numerator = 0.0
        var mass = 0.0
        var support = 0
        for ((_, donors) in rows.groupBy { it.artistId }.toSortedMap()) {
            var artistNumerator = 0.0
            var artistMass = 0.0
            for ((seed, evidence, _) in donors) {
                if (seed.recordingId == candidate.recordingId) continue
                val match = similarity(candidate, evidence) ?: continue
                val weight = match * seed.weight
                artistNumerator += weight * seed.target
                artistMass += weight
            }
            if (artistMass <= 0.0) continue
            val cappedMass = artistMass.coerceAtMost(1.0)
            numerator += cappedMass * (artistNumerator / artistMass)
            mass += cappedMass
            support++
        }
        if (support < 2) return null
        return Window((numerator / (1.0 + mass)).coerceIn(-1.0, 1.0), support)
    }

    fun predict(candidate: MusicSemanticEvidence): LabPersonalContentPrediction? {
        if (!hasPotentialSupport || !hasUsableFields(candidate)) return null
        val a = window(candidate, olderDonors)
        val b = window(candidate, recentDonors)
        val c = window(candidate, contextDonors)
        if (a == null && b == null && c == null) return null
        val durable = when {
            a == null -> b?.affinity
            b == null -> a.affinity
            else -> 0.35 * a.affinity + 0.65 * b.affinity
        }
        // The short intent can refine a matching candidate, not erase unrelated
        // durable preferences. Without corroboration, preserve exact reference.
        val affinity = when {
            c == null -> requireNotNull(durable)
            durable == null -> c.affinity
            c.affinity <= durable -> durable
            else -> durable + 0.65 * (c.affinity - durable)
        }
        return LabPersonalContentPrediction(affinity, a?.affinity, b?.affinity, a?.support ?: 0, b?.support ?: 0,
            c?.affinity, c?.support ?: 0)
    }
}
