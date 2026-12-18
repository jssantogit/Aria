package com.music.aria.data.listening

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** Independent horizons and polarities prevent a single averaged taste vector. */
internal enum class MusicTasteHorizon { LONG_TERM, RECENT }
internal enum class MusicTastePolarity { POSITIVE, NEGATIVE }
internal enum class MusicTasteSignalSource { EXPLICIT_RATING, LISTENING_BEHAVIOR }

/**
 * One canonical recording's observed preference signal and catalog semantics.
 * Strength is signed, normalized evidence; it is neither a star value nor a probability.
 */
internal data class MusicTasteSeed(
    val recordingId: String,
    val evidence: MusicSemanticEvidence,
    val strength: Double,
    val confidence: Double,
    val horizon: MusicTasteHorizon,
    val source: MusicTasteSignalSource,
) {
    init {
        require(recordingId.isNotBlank() && evidence.recordingId == recordingId)
        require(strength.isFinite() && strength in -1.0..1.0 && strength != 0.0)
        require(confidence.isFinite() && confidence in 0.0..1.0 && confidence > 0.0)
    }

    val polarity: MusicTastePolarity
        get() = if (strength > 0.0) MusicTastePolarity.POSITIVE else MusicTastePolarity.NEGATIVE
}

/** Explicit ratings and terminal listening outcomes remain different evidence sources. */
internal object MusicTasteSeedFactory {
    fun explicitRating(
        evidence: MusicSemanticEvidence,
        rating: Double?,
        policy: PersonalRankerPolicy = PersonalRankerPolicy(),
        horizon: MusicTasteHorizon = MusicTasteHorizon.LONG_TERM,
    ): MusicTasteSeed? {
        if (rating == null || !rating.isFinite()) return null
        val raw = policy.explicitPreference(rating)
        if (raw == 0.0) return null
        val bound = if (raw > 0.0) policy.favoriteExplicitScore else -policy.minimumExplicitScore
        if (!bound.isFinite() || bound <= 0.0) return null
        return MusicTasteSeed(
            recordingId = evidence.recordingId,
            evidence = evidence,
            strength = (raw / bound).coerceIn(-1.0, 1.0),
            confidence = 1.0,
            horizon = horizon,
            source = MusicTasteSignalSource.EXPLICIT_RATING,
        )
    }

    fun listeningBehavior(
        evidence: MusicSemanticEvidence,
        window: TasteWindowEvidence,
        horizon: MusicTasteHorizon,
    ): MusicTasteSeed? {
        if (window.observations < 2.0) return null
        val balance = window.balance ?: return null
        val strength = (balance * 2.0).coerceIn(-1.0, 1.0)
        if (abs(strength) < 0.05) return null
        val confidence = (window.observations / (window.observations + 4.0)).coerceIn(0.0, 1.0)
        if (confidence <= 0.0) return null
        return MusicTasteSeed(
            recordingId = evidence.recordingId,
            evidence = evidence,
            strength = strength,
            confidence = confidence,
            horizon = horizon,
            source = MusicTasteSignalSource.LISTENING_BEHAVIOR,
        )
    }
}

/** Sufficient statistics for removing one contributor from a fixed cluster at scoring time. */
internal data class MusicTasteContribution(
    val vector: Map<String, Double>,
    val weight: Double,
    val confidence: Double,
    val source: MusicTasteSignalSource,
)

internal data class MusicTasteProfile(
    /** Ephemeral deterministic ID; never persisted as user identity. */
    val id: String,
    val horizon: MusicTasteHorizon,
    val polarity: MusicTastePolarity,
    val centroid: Map<String, Double>,
    val supportCount: Int,
    val effectiveSupport: Double,
    val confidence: Double,
    val explicitSeedCount: Int,
    val behaviorSeedCount: Int,
    /** Single, fully reported BPM observations only; never inferred from playback duration. */
    val reportedTempoCenterBpm: Double? = null,
    val tempoSupportCount: Int = 0,
    val tempoConfidence: Double = 0.0,
    val contributions: Map<String, MusicTasteContribution> = emptyMap(),
    val contributorConfidenceSum: Double = 0.0,
    val centroidNormSquared: Double = centroid.values.sumOf { it * it },
)

internal data class MusicTasteProfileBuildResult(
    val profiles: List<MusicTasteProfile>,
    val duplicateSeedsCollapsed: Int,
    val seedsWithoutSemanticEvidence: Int,
    val seedsBeyondProfileLimit: Int,
)

/** A conservative opt-in gate; corroboration is not proof of metadata correctness. */
internal data class MusicTasteMatchGuard(
    val minimumSharedFields: Int = 1,
    val minimumRemainingSupport: Int = 1,
) {
    init {
        require(minimumSharedFields in 1..MusicSemanticField.values().size)
        require(minimumRemainingSupport in 1..2_000)
    }
}

internal data class MusicTasteProfileMatch(
    val profileId: String,
    val similarity: Double,
    val profileConfidence: Double,
    /** Similarity damped by evidence maturity; not a final rank score. */
    val affinity: Double,
    /** Independent auxiliary channel; null for absent or conflicting reported BPM. */
    val tempoSimilarity: Double? = null,
    val candidateEvidenceConfidence: Double = 1.0,
)

internal data class MusicTasteAffinity(
    val longTermPositive: MusicTasteProfileMatch?,
    val longTermNegative: MusicTasteProfileMatch?,
    val recentPositive: MusicTasteProfileMatch?,
    val recentNegative: MusicTasteProfileMatch?,
)

internal data class MusicTasteProfileScore(
    val adjustment: Double,
    val longTermPositive: Double,
    val longTermNegative: Double,
    val recentPositive: Double,
    val recentNegative: Double,
    val protectedByDirectRating: Boolean,
)

internal data class MusicTasteProfilePolicy(
    val longTermPositiveWeight: Double = 10.0,
    val longTermNegativeWeight: Double = 10.0,
    val recentPositiveWeight: Double = 24.0,
    val recentNegativeWeight: Double = 24.0,
    val maximumAdjustment: Double = 24.0,
) {
    init {
        require(listOf(longTermPositiveWeight, longTermNegativeWeight, recentPositiveWeight,
            recentNegativeWeight, maximumAdjustment).all { it.isFinite() && it >= 0.0 })
        require(maximumAdjustment <= 60.0)
    }
}

/** Separate bounded prior; a non-neutral explicit track rating always wins. */
internal class MusicTasteProfileScorer(
    private val policy: MusicTasteProfilePolicy = MusicTasteProfilePolicy(),
    private val ratingPolicy: PersonalRankerPolicy = PersonalRankerPolicy(),
) {
    fun score(affinity: MusicTasteAffinity, directRating: Double?): MusicTasteProfileScore {
        val protected = directRating != null &&
            ratingPolicy.explicitPreference(directRating) != 0.0
        fun value(match: MusicTasteProfileMatch?): Double = match?.affinity ?: 0.0
        val longPositive = value(affinity.longTermPositive)
        val longNegative = value(affinity.longTermNegative)
        val recentPositive = value(affinity.recentPositive)
        val recentNegative = value(affinity.recentNegative)
        val raw = if (protected) 0.0 else
            policy.longTermPositiveWeight * longPositive -
                policy.longTermNegativeWeight * longNegative +
                policy.recentPositiveWeight * recentPositive -
                policy.recentNegativeWeight * recentNegative
        return MusicTasteProfileScore(
            adjustment = raw.coerceIn(-policy.maximumAdjustment, policy.maximumAdjustment),
            longTermPositive = longPositive,
            longTermNegative = longNegative,
            recentPositive = recentPositive,
            recentNegative = recentNegative,
            protectedByDirectRating = protected,
        )
    }
}

/**
 * Deterministic sparse multi-interest clustering, informed by slow/fast-interest research.
 * This is not a reproduction of Spotify's neural representation models. Genre/style/mood remain separate weighted channels. No acoustic
 * claims, taxonomy inference, provider requests, persistence, or production rank changes.
 *
 * Each recording contributes at most once per horizon. Explicit track stars take precedence
 * over behavioral evidence for that same recording/window; recent and long-term observations
 * remain separate. Unknown labels abstain rather than becoming negative dimensions.
 */
internal class MusicTasteProfileBuilder(
    private val maximumProfilesPerGroup: Int = 4,
    private val minimumClusterSimilarity: Double = 0.48,
) {
    init {
        require(maximumProfilesPerGroup in 1..12)
        require(minimumClusterSimilarity.isFinite() && minimumClusterSimilarity in 0.0..1.0)
    }

    fun build(seeds: List<MusicTasteSeed>): MusicTasteProfileBuildResult {
        require(seeds.all { it.recordingId == it.evidence.recordingId })
        val selected = collapseDuplicateRecordingWindows(seeds)
        var noSemantics = 0
        var overflow = 0
        val profiles = mutableListOf<MusicTasteProfile>()

        for (horizon in MusicTasteHorizon.values()) {
            for (polarity in MusicTastePolarity.values()) {
                val group = selected.filter { it.horizon == horizon && it.polarity == polarity }
                    .sortedWith(
                        compareByDescending<MusicTasteSeed> { abs(it.strength) * it.confidence }
                            .thenBy { it.recordingId },
                    )
                val clusters = mutableListOf<MutableTasteCluster>()
                for (seed in group) {
                    val vector = semanticVector(seed.evidence)
                    val semanticConfidence = semanticEvidenceConfidence(seed.evidence)
                    if (vector.isEmpty() || semanticConfidence <= 0.0) {
                        noSemantics++
                        continue
                    }
                    val nearest = clusters.mapIndexedNotNull { index, cluster ->
                        cosine(vector, cluster.centroid())?.let { index to it }
                    }.maxWithOrNull(compareBy<Pair<Int, Double>> { it.second }.thenBy { -it.first })
                    if (nearest != null && nearest.second >= minimumClusterSimilarity) {
                        clusters[nearest.first].add(seed, vector, semanticConfidence)
                    } else if (clusters.size < maximumProfilesPerGroup) {
                        clusters += MutableTasteCluster().also { it.add(seed, vector, semanticConfidence) }
                    } else {
                        // Never force unrelated interests into an arbitrary existing profile.
                        overflow++
                    }
                }
                val ordered = clusters.map { it.snapshot(horizon, polarity) }.sortedWith(
                    compareByDescending<MusicTasteProfile> { it.supportCount }
                        .thenByDescending { it.effectiveSupport }
                        .thenBy { it.centroid.keys.sorted().joinToString("|") },
                )
                ordered.forEachIndexed { index, profile ->
                    profiles += profile.copy(
                        id = "${horizon.name.lowercase(Locale.ROOT)}-${polarity.name.lowercase(Locale.ROOT)}-$index",
                    )
                }
            }
        }
        return MusicTasteProfileBuildResult(
            profiles = profiles,
            duplicateSeedsCollapsed = seeds.size - selected.size,
            seedsWithoutSemanticEvidence = noSemantics,
            seedsBeyondProfileLimit = overflow,
        )
    }

    fun match(
        evidence: MusicSemanticEvidence,
        profiles: List<MusicTasteProfile>,
        excludeOwnContribution: Boolean = false,
        guard: MusicTasteMatchGuard = MusicTasteMatchGuard(),
    ): MusicTasteAffinity {
        val vector = semanticVector(evidence)
        val candidateConfidence = semanticEvidenceConfidence(evidence)
        if (vector.isEmpty() || candidateConfidence <= 0.0) return MusicTasteAffinity(null, null, null, null)
        val vectorNorm = sqrt(vector.values.sumOf { it * it })
        fun best(horizon: MusicTasteHorizon, polarity: MusicTastePolarity): MusicTasteProfileMatch? =
            profiles.asSequence()
                .filter { it.horizon == horizon && it.polarity == polarity }
                .mapNotNull { profile ->
                    val own = if (excludeOwnContribution) profile.contributions[evidence.recordingId] else null
                    val remainingSupport = profile.supportCount - if (own == null) 0 else 1
                    if (remainingSupport < guard.minimumRemainingSupport) return@mapNotNull null
                    if (guard.minimumSharedFields > 1) {
                        val scale = if (own == null) 0.0 else own.weight / profile.effectiveSupport
                        val sharedFields = vector.keys.filter { token ->
                            (profile.centroid[token] ?: 0.0) - scale * (own?.vector?.get(token) ?: 0.0) > 1e-12
                        }.map { it.substringBefore(':') }.distinct().size
                        if (sharedFields < guard.minimumSharedFields) return@mapNotNull null
                    }
                    val similarity: Double
                    val confidence: Double
                    if (own == null) {
                        val dot = vector.entries.sumOf { (token, value) -> value * (profile.centroid[token] ?: 0.0) }
                        if (dot <= 0.0 || profile.centroidNormSquared <= 0.0) return@mapNotNull null
                        similarity = (dot / (vectorNorm * sqrt(profile.centroidNormSquared))).coerceIn(0.0, 1.0)
                        confidence = profile.confidence
                    } else {
                        val remaining = profile.effectiveSupport - own.weight
                        if (profile.supportCount <= 1 || remaining <= 1e-12) return@mapNotNull null
                        // Cosine is invariant to the common positive centroid divisor.
                        // Subtract the candidate's weighted unit vector without copying
                        // the centroid or traversing the full contributor list.
                        val scale = own.weight / profile.effectiveSupport
                        val dot = vector.entries.sumOf { (token, value) ->
                            value * ((profile.centroid[token] ?: 0.0) - scale * (own.vector[token] ?: 0.0))
                        }
                        val cross = own.vector.entries.sumOf { (token, value) ->
                            value * (profile.centroid[token] ?: 0.0)
                        }
                        val ownNorm = own.vector.values.sumOf { it * it }
                        val normSquared = profile.centroidNormSquared - 2.0 * scale * cross + scale * scale * ownNorm
                        if (dot <= 1e-12 || normSquared <= 1e-24) return@mapNotNull null
                        similarity = (dot / (vectorNorm * sqrt(normSquared))).coerceIn(0.0, 1.0)
                        val meanConfidence = ((profile.contributorConfidenceSum - own.confidence) /
                            (profile.supportCount - 1)).coerceIn(0.0, 1.0)
                        confidence = (meanConfidence * (1.0 - exp(-remaining))).coerceIn(0.0, 1.0)
                    }
                    MusicTasteProfileMatch(
                        profileId = profile.id,
                        similarity = similarity,
                        profileConfidence = confidence,
                        tempoSimilarity = if (own == null) reportedTempoSimilarity(evidence, profile) else null,
                        affinity = (similarity * confidence * candidateConfidence).coerceIn(0.0, 1.0),
                        candidateEvidenceConfidence = candidateConfidence,
                    )
                }
                .maxWithOrNull(compareBy<MusicTasteProfileMatch> { it.affinity }.thenBy { it.profileId })
        return MusicTasteAffinity(
            longTermPositive = best(MusicTasteHorizon.LONG_TERM, MusicTastePolarity.POSITIVE),
            longTermNegative = best(MusicTasteHorizon.LONG_TERM, MusicTastePolarity.NEGATIVE),
            recentPositive = best(MusicTasteHorizon.RECENT, MusicTastePolarity.POSITIVE),
            recentNegative = best(MusicTasteHorizon.RECENT, MusicTastePolarity.NEGATIVE),
        )
    }

    private fun collapseDuplicateRecordingWindows(seeds: List<MusicTasteSeed>): List<MusicTasteSeed> {
        val groups = seeds.groupBy { it.horizon to it.recordingId }
        return groups.toSortedMap(compareBy<Pair<MusicTasteHorizon, String>> { it.first.ordinal }.thenBy { it.second })
            .values.map { group ->
                val explicit = group.filter { it.source == MusicTasteSignalSource.EXPLICIT_RATING }
                val preferred = if (explicit.isNotEmpty()) explicit else group
                require(preferred.distinct().size == 1) {
                    "Conflicting taste signals for one recording and horizon"
                }
                preferred.first()
            }
    }

    private class MutableTasteCluster {
        private val sums = sortedMapOf<String, Double>()
        private var support = 0
        private var effectiveSupport = 0.0
        private var confidenceSum = 0.0
        private var explicit = 0
        private var behavior = 0
        private var tempoWeightedSum = 0.0
        private var tempoWeightedSquaredSum = 0.0
        private var tempoWeight = 0.0
        private var tempoSupport = 0
        private val contributions = linkedMapOf<String, MusicTasteContribution>()

        fun add(seed: MusicTasteSeed, vector: Map<String, Double>, semanticConfidence: Double) {
            val weight = abs(seed.strength) * seed.confidence * semanticConfidence
            require(weight.isFinite() && weight > 0.0)
            vector.forEach { (token, value) -> sums[token] = (sums[token] ?: 0.0) + value * weight }
            check(contributions.put(seed.recordingId, MusicTasteContribution(vector.toMap(), weight,
                seed.confidence * semanticConfidence, seed.source)) == null)
            support++
            effectiveSupport += weight
            confidenceSum += seed.confidence * semanticConfidence
            when (seed.source) {
                MusicTasteSignalSource.EXPLICIT_RATING -> explicit++
                MusicTasteSignalSource.LISTENING_BEHAVIOR -> behavior++
            }
            val reportedBpm = seed.evidence.tempo.reportedBpms.singleOrNull()
                ?.takeIf { seed.evidence.tempo.coverage == MusicSemanticCoverage.COMPLETE }
            if (reportedBpm != null && reportedBpm.isFinite() && reportedBpm > 0.0 && reportedBpm <= 999.0) {
                tempoWeightedSum += reportedBpm * weight
                tempoWeightedSquaredSum += reportedBpm * reportedBpm * weight
                tempoWeight += weight
                tempoSupport++
            }
        }

        fun centroid(): Map<String, Double> =
            if (effectiveSupport <= 0.0) emptyMap() else sums.mapValues { it.value / effectiveSupport }

        fun snapshot(horizon: MusicTasteHorizon, polarity: MusicTastePolarity): MusicTasteProfile {
            val confidence = (confidenceSum / support) * (1.0 - exp(-effectiveSupport))
            val tempoMean = if (tempoWeight > 0.0) tempoWeightedSum / tempoWeight else null
            val tempoVariance = if (tempoMean != null)
                (tempoWeightedSquaredSum / tempoWeight - tempoMean * tempoMean).coerceAtLeast(0.0)
            else null
            val tempoVariation = if (tempoMean != null && tempoMean > 0.0 && tempoVariance != null)
                sqrt(tempoVariance) / tempoMean else Double.POSITIVE_INFINITY
            // A single BPM or a multimodal half/double-time cluster is not a stable tempo profile.
            val stableTempo = tempoMean?.takeIf { tempoSupport >= 2 && tempoVariation <= 0.25 }
            val stableTempoConfidence = if (stableTempo != null)
                ((tempoSupport.toDouble() / support) * (1.0 - exp(-tempoWeight))).coerceIn(0.0, 1.0)
            else 0.0
            return MusicTasteProfile(
                id = "",
                horizon = horizon,
                polarity = polarity,
                centroid = centroid(),
                supportCount = support,
                effectiveSupport = effectiveSupport,
                confidence = confidence.coerceIn(0.0, 1.0),
                explicitSeedCount = explicit,
                behaviorSeedCount = behavior,
                reportedTempoCenterBpm = stableTempo,
                tempoSupportCount = tempoSupport,
                tempoConfidence = stableTempoConfidence,
                contributions = contributions.toMap(),
                contributorConfidenceSum = confidenceSum,
            )
        }
    }

    private fun reportedTempoSimilarity(
        evidence: MusicSemanticEvidence,
        profile: MusicTasteProfile,
    ): Double? {
        val candidate = evidence.tempo.reportedBpms.singleOrNull()
            ?.takeIf { evidence.tempo.coverage == MusicSemanticCoverage.COMPLETE }
            ?: return null
        val center = profile.reportedTempoCenterBpm ?: return null
        if (profile.tempoConfidence <= 0.0 || !candidate.isFinite() || candidate <= 0.0 || candidate > 999.0) return null
        return (minOf(candidate, center) / maxOf(candidate, center)).coerceIn(0.0, 1.0)
    }

    private fun semanticEvidenceConfidence(evidence: MusicSemanticEvidence): Double {
        // Unknown dimensions reduce confidence but never act as negative features.
        val coverage = MusicSemanticField.values().map { field ->
            when (evidence.labels[field]?.coverage ?: MusicSemanticCoverage.UNKNOWN) {
                MusicSemanticCoverage.UNKNOWN -> 0.0
                MusicSemanticCoverage.PARTIAL -> 0.5
                MusicSemanticCoverage.COMPLETE -> 1.0
            }
        }
        return coverage.average().coerceIn(0.0, 1.0)
    }

    private fun semanticVector(evidence: MusicSemanticEvidence): Map<String, Double> {
        val weights = mapOf(
            MusicSemanticField.GENRE to 1.0,
            MusicSemanticField.STYLE to 1.2,
            MusicSemanticField.MOOD to 0.7,
        )
        val raw = sortedMapOf<String, Double>()
        for ((field, channelWeight) in weights) {
            val labels = evidence.labels[field] ?: continue
            val coverageWeight = when (labels.coverage) {
                MusicSemanticCoverage.UNKNOWN -> 0.0
                MusicSemanticCoverage.PARTIAL -> 0.5
                MusicSemanticCoverage.COMPLETE -> 1.0
            }
            val values = labels.values.map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotBlank() && it.length <= 128 }.distinct().sorted()
            if (values.isEmpty() || coverageWeight == 0.0) continue
            val perLabel = channelWeight * coverageWeight / sqrt(values.size.toDouble())
            values.forEach { value ->
                val token = "${field.name.lowercase(Locale.ROOT)}:$value"
                raw[token] = perLabel
            }
        }
        val norm = sqrt(raw.values.sumOf { it * it })
        if (norm <= 0.0 || !norm.isFinite()) return emptyMap()
        return raw.mapValues { it.value / norm }
    }

    private fun cosine(a: Map<String, Double>, b: Map<String, Double>): Double? {
        if (a.isEmpty() || b.isEmpty()) return null
        val dot = a.entries.sumOf { (token, value) -> value * (b[token] ?: 0.0) }
        if (dot <= 0.0) return null
        val normA = sqrt(a.values.sumOf { it * it })
        val normB = sqrt(b.values.sumOf { it * it })
        if (!normA.isFinite() || !normB.isFinite() || normA <= 0.0 || normB <= 0.0) return null
        return (dot / (normA * normB)).coerceIn(0.0, 1.0)
    }
}
