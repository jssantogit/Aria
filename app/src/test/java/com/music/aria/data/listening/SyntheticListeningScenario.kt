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

internal enum class LabProfile {
    FOCUSED, MULTI_CLUSTER, DRIFT, ECLECTIC, PASSIVE,
}

internal enum class LabOutcome {
    COMPLETED, EARLY_SKIP, LATE_SKIP, INTERRUPTED,
}

internal data class LabTrack(val recordingId: String, val artistId: String, val style: Int)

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

    companion object {
        const val DAY = 86_400_000L
        const val START = 1_700_000_000_000L
        const val DRIFT_AT = START + 14 * DAY
        const val END = START + 28 * DAY

        fun generate(split: LabSplit, ordinal: Int, profile: LabProfile): SyntheticListeningScenario {
            val seed = split.seed(ordinal)
            val random = Random(seed)
            // Shuffle identity assignment so lexical IDs are not an oracle for style.
            val ids = (0 until 48).map { "lab-recording-$it" }.toMutableList()
            java.util.Collections.shuffle(ids, random)
            val catalog = ids.mapIndexed { index, id ->
                LabTrack(id, "lab-artist-${index / 3}", index / 12)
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
