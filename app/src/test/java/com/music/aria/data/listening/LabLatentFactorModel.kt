package com.music.aria.data.listening

import java.util.Random

/** One observed listener-item target. Missing interactions are not negative samples. */
internal data class LabFactorSample(
    val listenerId: String,
    val recordingId: String,
    val target: Double,
    val weight: Double,
) {
    init {
        require(listenerId.isNotBlank() && recordingId.isNotBlank())
        require(target.isFinite() && target in -1.0..1.0)
        require(weight.isFinite() && weight > 0.0 && weight <= 1.0)
    }
}

/** Same native star semantics, but normalized into a training target, not a rating mutation. */
internal fun labFactorSamples(
    history: LabCollaborativeHistory,
    eligible: Set<String>,
    cutoff: Long,
): List<LabFactorSample> {
    require(history.observations.all { it.recordingId in eligible && it.endedAt < cutoff })
    require(history.ratings.all { it.recordingId in eligible && it.at < cutoff })
    require(history.ratings.zipWithNext().all { (a, b) -> a.at <= b.at })
    val direct = history.ratings.associate { it.recordingId to it.value }
    val outcomes = history.observations.filter { it.outcome != LabOutcome.INTERRUPTED }.groupBy { it.recordingId }
    val policy = PersonalRankerPolicy()
    return (direct.keys + outcomes.keys).sorted().mapNotNull { id ->
        val rating = direct[id]
        if (rating != null) {
            val raw = policy.explicitPreference(rating)
            val bound = if (raw >= 0.0) policy.favoriteExplicitScore else -policy.minimumExplicitScore
            LabFactorSample(history.listenerId, id, (raw / bound).coerceIn(-1.0, 1.0), 1.0)
        } else {
            val events = outcomes[id].orEmpty()
            if (events.size < 2) return@mapNotNull null
            val balance = events.sumOf { observation ->
                when (observation.outcome) {
                    LabOutcome.COMPLETED -> 1.0
                    LabOutcome.EARLY_SKIP -> -1.0
                    LabOutcome.LATE_SKIP -> -0.5
                    LabOutcome.INTERRUPTED -> 0.0
                }
            } / (events.size + 2.0)
            LabFactorSample(history.listenerId, id, balance, events.size / (events.size + 4.0))
        }
    }
}

internal data class LabLatentFactorPolicy(
    val dimensions: Int = 8,
    val epochs: Int = 60,
    val foldInEpochs: Int = 40,
    val learningRate: Double = 0.04,
    val regularization: Double = 0.02,
    val minimumListeners: Int = 2,
    val seed: Long = 918273L,
) {
    init {
        require(dimensions in 2..32 && epochs in 1..200 && foldInEpochs in 1..200)
        require(learningRate.isFinite() && learningRate in 0.001..0.1)
        require(regularization.isFinite() && regularization in 0.0..0.2)
        require(minimumListeners in 1..200)
    }
}

internal data class LabLatentFactorModel(
    val catalogKey: LabSharedCatalogKey,
    val trainedBefore: Long,
    val policy: LabLatentFactorPolicy,
    val itemFactors: Map<String, List<Double>>,
    val itemSupport: Map<String, Int>,
    val observedSamples: Int,
    val initialWeightedMse: Double?,
    val finalWeightedMse: Double?,
    val algorithmVersion: Int = 1,
) {
    init {
        require(algorithmVersion == 1)
        require(itemFactors.keys == itemSupport.keys)
        require(itemFactors.values.all { it.size == policy.dimensions && it.all(Double::isFinite) })
        require(itemSupport.values.all { it >= policy.minimumListeners })
        require(observedSamples >= 0)
        require(listOfNotNull(initialWeightedMse, finalWeightedMse).all { it.isFinite() && it >= 0.0 })
    }

    /** Fold an unseen listener into the frozen item space, without changing any item factor. */
    fun predict(
        catalogKey: LabSharedCatalogKey,
        cutoff: Long,
        history: LabCollaborativeHistory,
        eligible: Set<String>,
    ): Map<String, Double> {
        require(catalogKey == this.catalogKey)
        require(cutoff >= trainedBefore)
        return predictSamples(labFactorSamples(history, eligible, cutoff), eligible)
    }

    /** Shared frozen fold-in for causal temporal experiments; item space never changes. */
    internal fun predictSamples(input: List<LabFactorSample>, eligible: Set<String>,
        projectedFactors: Map<String, List<Double>> = emptyMap()): Map<String, Double> {
        require(input.map { it.listenerId }.distinct().size <= 1)
        require(input.map { it.recordingId }.distinct().size == input.size)
        require(input.all { it.recordingId in eligible })
        require(projectedFactors.all { (id, vector) ->
            id in eligible && id !in itemFactors && vector.size == policy.dimensions &&
                vector.all(Double::isFinite) &&
                policy.learningRate * (vector.sumOf { it * it } + policy.regularization) <= 1.0
        })
        val samples = input.filter { it.recordingId in itemFactors }.sortedBy { it.recordingId }
        if (samples.isEmpty()) return emptyMap()
        val user = DoubleArray(policy.dimensions)
        repeat(policy.foldInEpochs) {
            for (sample in samples) {
                val item = itemFactors.getValue(sample.recordingId)
                val error = sample.target - user.indices.sumOf { user[it] * item[it] }
                for (d in user.indices) {
                    user[d] += policy.learningRate * (sample.weight * error * item[d] - policy.regularization * user[d])
                }
            }
        }
        require(user.all(Double::isFinite))
        val trained = itemFactors.filterKeys { it in eligible }.mapValues { (_, item) ->
            user.indices.sumOf { user[it] * item[it] }.coerceIn(-1.0, 1.0)
        }
        // Cold vectors are score-only; never use them to fold in the listener.
        return if (projectedFactors.isEmpty()) trained else trained + projectedFactors.mapValues { (_, item) ->
            0.5 * user.indices.sumOf { user[it] * item[it] }.coerceIn(-1.0, 1.0)
        }
    }
}

/**
 * Test-only regularized matrix factorization. Learns dense item factors from
 * observed, weighted first-party feedback across synthetic calibration listeners.
 * No genre/style, hidden preferences, future events or evaluation listeners enter training.
 */
internal class LabLatentFactorTrainer(private val policy: LabLatentFactorPolicy = LabLatentFactorPolicy()) {
    fun train(corpus: LabCollaborativeTrainingCorpus): LabLatentFactorModel {
        val observed = corpus.listeners.sortedBy { it.listenerId }.flatMap {
            labFactorSamples(it, corpus.recordingIds, corpus.cutoff)
        }
        val support = observed.groupBy { it.recordingId }.mapValues { (_, rows) -> rows.map { it.listenerId }.distinct().size }
            .filterValues { it >= policy.minimumListeners }.toSortedMap()
        val samples = observed.filter { it.recordingId in support }
            .sortedWith(compareBy<LabFactorSample> { it.listenerId }.thenBy { it.recordingId })
        val random = Random(policy.seed)
        fun vector() = DoubleArray(policy.dimensions) { (random.nextDouble() - 0.5) * 0.2 }
        val users = samples.map { it.listenerId }.distinct().sorted().associateWith { vector() }
        val items = support.keys.associateWith { vector() }
        fun mse(): Double? {
            if (samples.isEmpty()) return null
            val weightedError = samples.sumOf { sample ->
                val u = users.getValue(sample.listenerId)
                val v = items.getValue(sample.recordingId)
                val error = sample.target - u.indices.sumOf { u[it] * v[it] }
                sample.weight * error * error
            }
            return weightedError / samples.sumOf { it.weight }
        }
        val initial = mse()
        val order = samples.toMutableList()
        val shuffle = Random(policy.seed xor 0x464143544F5253L)
        repeat(policy.epochs) {
            java.util.Collections.shuffle(order, shuffle)
            for (sample in order) {
                val u = users.getValue(sample.listenerId)
                val v = items.getValue(sample.recordingId)
                val error = sample.target - u.indices.sumOf { u[it] * v[it] }
                for (d in u.indices) {
                    val oldUser = u[d]
                    u[d] += policy.learningRate * (sample.weight * error * v[d] - policy.regularization * oldUser)
                    v[d] += policy.learningRate * (sample.weight * error * oldUser - policy.regularization * v[d])
                }
            }
        }
        return LabLatentFactorModel(
            catalogKey = corpus.catalogKey,
            trainedBefore = corpus.cutoff,
            policy = policy,
            itemFactors = items.mapValues { it.value.toList() },
            itemSupport = support,
            observedSamples = samples.size,
            initialWeightedMse = initial,
            finalWeightedMse = mse(),
        )
    }
}
