package com.music.aria.data.listening

import java.util.Random

/** Test-only fixture; no oracle data may enter a production reader or ranking request. */
internal enum class LabSplit(private val offset: Int) {
    CALIBRATION(0), VALIDATION(1000), HOLDOUT(2000);

    fun seed(ordinal: Int): Long {
        require(ordinal in 0..999)
        return (offset + ordinal).toLong()
    }
}

/** Versioned identity world, independent from listener seed and data split. */
internal data class LabSharedCatalogKey(val seed: Long, val version: Int = 1) {
    init { require(seed >= 0 && version == 1) }
}

internal enum class LabProfile {
    FOCUSED, MULTI_CLUSTER, DRIFT, ECLECTIC, PASSIVE,
}

internal enum class LabOutcome {
    COMPLETED, EARLY_SKIP, LATE_SKIP, INTERRUPTED,
}

internal enum class LabRatingMode { NONE, SPARSE, ACTIVE }

/** Null is a deliberate clear operation, not a missing observation. */
internal data class LabRatingAction(val recordingId: String, val at: Long, val value: Double?) {
    init {
        require(recordingId.isNotBlank())
        require(value == null || (value.isFinite() && value in 1.0..5.0 && value * 2 == kotlin.math.floor(value * 2)))
    }
}

internal enum class LabEntityKind { ARTIST, ALBUM }

/** Typed voluntary action; null clears only the entity's explicit rating. */
internal data class LabEntityRatingAction(
    val kind: LabEntityKind,
    val entityId: String,
    val recordingId: String,
    val at: Long,
    val value: Double?,
) {
    init {
        require(entityId.isNotBlank() && recordingId.isNotBlank())
        require(value == null || (value.isFinite() && value in 1.0..5.0 && value * 2 == kotlin.math.floor(value * 2)))
    }
}

internal data class LabTrack(
    val recordingId: String,
    val artistId: String,
    val style: Int,
    val releaseId: String,
)

internal data class LabObservation(
    val recordingId: String,
    val startedAt: Long,
    val endedAt: Long,
    val manual: Boolean,
    val outcome: LabOutcome,
)

/**
 * Separate observable inputs from the evaluation-only latent preference.
 * Fixed-policy open-loop replay, not a closed-loop learner or human-behavior estimate.
 */
internal class SyntheticListeningScenario private constructor(
    val seed: Long,
    val profile: LabProfile,
    val catalog: List<LabTrack>,
    private val observations: List<LabObservation>,
    private val affinities: Map<String, Double>,
) {
    fun observedBefore(cutoff: Long): List<LabObservation> {
        require(cutoff in START..END)
        // Only completed observations belong to a snapshot. Do not leak terminal
        // outcomes for interactions that cross the cutoff.
        return observations.filter { it.endedAt < cutoff }
    }

    /** Independent oracle; never pass the output to the recommender. */
    fun relevantAt(cutoff: Long): Set<String> {
        require(cutoff in START..END)
        return catalog.filter {
            utility(profile, it, affinities.getValue(it.recordingId), cutoff) >= 0.72
        }.mapTo(linkedSetOf()) { it.recordingId }
    }

    /** Counterfactual response to an exposed track; common random numbers across policies. */
    fun react(recordingId: String, at: Long, prior: List<LabObservation>): LabObservation {
        require(at in START..(END - 180_000L))
        require(prior.all { it.endedAt < at })
        val track = catalog.single { it.recordingId == recordingId }
        // Familiarity fatigue is an independent simulator assumption, not a ranker feature.
        val recent = prior.count {
            it.recordingId == recordingId && at - it.endedAt <= 2 * DAY &&
                it.outcome != LabOutcome.INTERRUPTED
        }
        val u = (utility(profile, track, affinities.getValue(recordingId), at) -
            0.12 * recent.coerceAtMost(4)).coerceIn(0.0, 1.0)
        // Same seed, time and track get the same draw across compared policies.
        val draw = Random(seed xor at xor recordingId.hashCode().toLong() xor 0x4C41424CL).nextDouble()
        val outcome = when {
            draw < 0.08 -> LabOutcome.INTERRUPTED
            draw < 0.08 + 0.80 * u -> LabOutcome.COMPLETED
            draw < 0.08 + 0.80 * u + 0.65 * (1 - u) -> LabOutcome.EARLY_SKIP
            else -> LabOutcome.LATE_SKIP
        }
        val elapsed = when (outcome) {
            LabOutcome.COMPLETED -> 180_000L
            LabOutcome.EARLY_SKIP -> 15_000L
            LabOutcome.LATE_SKIP -> 100_000L
            LabOutcome.INTERRUPTED -> 35_000L
        }
        return LabObservation(recordingId, at, at + elapsed, false, outcome)
    }

    /**
     * Simulated deliberate rating action, not a playback-derived automatic rating.
     * Uses a separate random stream and latent durable utility, not outcome or rank score.
     * A missing action is not a neutral rating; CLEAR is a distinct explicit action.
     */
    fun ratingAfter(
        observation: LabObservation,
        history: List<LabObservation>,
        ratings: List<LabRatingAction>,
        mode: LabRatingMode,
    ): LabRatingAction? {
        if (mode == LabRatingMode.NONE || observation.outcome == LabOutcome.INTERRUPTED) return null
        require(history.all { it.endedAt <= observation.startedAt })
        require(ratings.all { it.at <= observation.startedAt })
        val id = observation.recordingId
        val track = catalog.single { it.recordingId == id }
        val at = observation.endedAt
        val random = Random(seed xor at xor id.hashCode().toLong() xor 0x52415445L)
        val participation = if (mode == LabRatingMode.ACTIVE) 0.80 else 0.18
        if (random.nextDouble() >= participation) return null
        val previous = ratings.lastOrNull { it.recordingId == id }?.value
        if (previous != null && random.nextDouble() < 0.06) return LabRatingAction(id, at, null)

        val durable = utility(profile, track, affinities.getValue(id), at)
        val recent = history.count {
            it.recordingId == id && at - it.endedAt <= 2 * DAY && it.outcome != LabOutcome.INTERRUPTED
        }
        val value = when {
            durable >= 0.90 && previous != null && previous >= 4.5 && recent >= 3 -> 4.5
            durable >= 0.90 -> 5.0
            durable >= 0.78 -> 4.5
            durable >= 0.65 -> 4.0
            durable >= 0.55 -> 3.5
            durable >= 0.45 -> 3.0
            durable >= 0.35 -> 2.5
            durable >= 0.25 -> 2.0
            durable >= 0.15 -> 1.5
            else -> 1.0
        }
        return if (previous == value) null else LabRatingAction(id, at, value)
    }

    /**
     * Voluntary entity-level preference, separate from both track stars and playback.
     * The hidden evaluator may use durable taste; only the resulting deliberate action
     * crosses the policy boundary. Require listening to multiple distinct members.
     */
    fun entityRatingsAfter(
        observation: LabObservation,
        history: List<LabObservation>,
        previousActions: List<LabEntityRatingAction>,
        mode: LabRatingMode,
    ): List<LabEntityRatingAction> {
        if (mode == LabRatingMode.NONE || observation.outcome == LabOutcome.INTERRUPTED) return emptyList()
        require(history.all { it.endedAt < observation.startedAt })
        require(previousActions.all { it.at < observation.startedAt })
        val track = catalog.single { it.recordingId == observation.recordingId }
        val at = observation.endedAt
        val heard = (history + observation).filter { it.outcome != LabOutcome.INTERRUPTED }
            .mapTo(hashSetOf()) { it.recordingId }
        val participation = if (mode == LabRatingMode.ACTIVE) 0.35 else 0.08
        return LabEntityKind.values().mapNotNull { kind ->
            val entityId = if (kind == LabEntityKind.ARTIST) track.artistId else track.releaseId
            val members = catalog.filter {
                if (kind == LabEntityKind.ARTIST) it.artistId == entityId else it.releaseId == entityId
            }
            if (members.count { it.recordingId in heard } < 2) return@mapNotNull null
            val random = Random(seed xor at xor entityId.hashCode().toLong() xor
                (0x454E54495459L + kind.ordinal.toLong()))
            if (random.nextDouble() >= participation) return@mapNotNull null
            val previous = previousActions.lastOrNull { it.kind == kind && it.entityId == entityId }?.value
            if (previous != null && random.nextDouble() < 0.06) {
                return@mapNotNull LabEntityRatingAction(kind, entityId, track.recordingId, at, null)
            }
            // Separate entity preference includes a small stable entity bias. It is
            // deliberately NOT a mean of the user's already-published track ratings.
            val bias = Random(seed xor entityId.hashCode().toLong() xor 0x454E5442494153L)
                .nextDouble() * 0.24 - 0.12
            val durable = (members.map {
                utility(profile, it, affinities.getValue(it.recordingId), at)
            }.average() + bias).coerceIn(0.0, 1.0)
            val value = (kotlin.math.round((1.0 + 4.0 * durable) * 2.0) / 2.0).coerceIn(1.0, 5.0)
            if (previous == value) null else LabEntityRatingAction(kind, entityId, track.recordingId, at, value)
        }
    }

    companion object {
        const val DAY = 86_400_000L
        const val START = 1_700_000_000_000L
        const val DRIFT_AT = START + 14 * DAY
        const val END = START + 28 * DAY

        fun generate(split: LabSplit, ordinal: Int, profile: LabProfile): SyntheticListeningScenario =
            generateInternal(split, ordinal, profile, null)

        /** Shared catalog world for collaborative training; listener randomness remains split-specific. */
        fun generateSharedCatalog(
            split: LabSplit, ordinal: Int, profile: LabProfile, catalogKey: LabSharedCatalogKey,
        ): SyntheticListeningScenario = generateInternal(split, ordinal, profile, catalogKey)

        private fun generateInternal(
            split: LabSplit, ordinal: Int, profile: LabProfile, catalogKey: LabSharedCatalogKey?,
        ): SyntheticListeningScenario {
            val seed = split.seed(ordinal)
            val random = Random(seed)
            // Frozen single-listener experiments keep the original shuffle and random stream.
            // A shared world has its own catalog stream; IDs cannot collide with legacy worlds.
            val namespace = if (catalogKey == null) "lab" else
                "lab-shared-v${catalogKey.version}-${catalogKey.seed}"
            val ids = (0 until 48).map { "$namespace-recording-$it" }.toMutableList()
            val catalogRandom = if (catalogKey == null) random else Random(catalogKey.seed xor 0x434154414C4F47L)
            java.util.Collections.shuffle(ids, catalogRandom)
            val catalog = ids.mapIndexed { index, id ->
                LabTrack(id, "$namespace-artist-${index / 3}", index / 12, "$namespace-release-${index / 2}")
            }.sortedBy { it.recordingId }
            val affinities = catalog.associate { it.recordingId to (random.nextDouble() - 0.5) * 0.20 }
            val observations = buildList {
                repeat(28) { day ->
                    repeat(4) { slot ->
                        val time = START + day * DAY + slot * 6 * 3_600_000L
                        val manual = random.nextDouble() < if (profile == LabProfile.PASSIVE) 0.10 else 0.65
                        val track = if (manual) {
                            // Weighted choice from independent latent taste, not the ranker's score.
                            val weights = catalog.map { candidate ->
                                0.05 + utility(profile, candidate, affinities.getValue(candidate.recordingId), time)
                            }
                            var draw = random.nextDouble() * weights.sum()
                            var index = 0
                            while (index < weights.lastIndex && draw >= weights[index]) {
                                draw -= weights[index++]
                            }
                            catalog[index]
                        } else catalog[random.nextInt(catalog.size)]
                        val u = utility(profile, track, affinities.getValue(track.recordingId), time)
                        val outcomeDraw = random.nextDouble()
                        val outcome = when {
                            outcomeDraw < 0.08 -> LabOutcome.INTERRUPTED
                            outcomeDraw < 0.08 + 0.80 * u -> LabOutcome.COMPLETED
                            outcomeDraw < 0.08 + 0.80 * u + 0.65 * (1 - u) -> LabOutcome.EARLY_SKIP
                            else -> LabOutcome.LATE_SKIP
                        }
                        val elapsed = when (outcome) {
                            LabOutcome.COMPLETED -> 180_000L
                            LabOutcome.EARLY_SKIP -> 15_000L
                            LabOutcome.LATE_SKIP -> 100_000L
                            LabOutcome.INTERRUPTED -> 35_000L
                        }
                        add(LabObservation(track.recordingId, time, time + elapsed, manual, outcome))
                    }
                }
            }
            return SyntheticListeningScenario(seed, profile, catalog, observations, affinities)
        }

        private fun utility(profile: LabProfile, track: LabTrack, affinity: Double, at: Long): Double {
            val styles = when (profile) {
                LabProfile.FOCUSED -> listOf(0.90, 0.20, 0.30, 0.40)
                LabProfile.MULTI_CLUSTER -> listOf(0.90, 0.25, 0.85, 0.30)
                LabProfile.DRIFT -> if (at < DRIFT_AT) listOf(0.90, 0.15, 0.30, 0.20)
                    else listOf(0.20, 0.90, 0.25, 0.30)
                LabProfile.ECLECTIC -> listOf(0.76, 0.78, 0.80, 0.75)
                LabProfile.PASSIVE -> listOf(0.30, 0.80, 0.25, 0.40)
            }
            return (styles[track.style] + affinity).coerceIn(0.0, 1.0)
        }
    }
}
