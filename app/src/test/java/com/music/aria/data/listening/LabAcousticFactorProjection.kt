package com.music.aria.data.listening

import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Lab-only supervised ridge mapping from observable PCM descriptors to the exact
 * frozen collaborative item space. Inferred vectors are not observations.
 */
internal class LabAcousticFactorProjection private constructor(
    private val modelDigest: ByteArray,
    private val coefficients: List<List<Double>>,
    private val meanFeatures: List<Double>,
    private val meanFactors: List<Double>,
    private val trainingFeatures: List<List<Double>>,
    private val normLimit: Double,
    val trainingIds: Set<String>,
) {
    /** Only unknown, eligible recordings may receive an inferred vector. */
    fun project(model: LabLatentFactorModel, eligible: Set<String>,
        descriptors: Map<String, LabAcousticDescriptorV1>): Map<String, List<Double>> {
        require(MessageDigest.isEqual(modelDigest, digest(model)))
        require(eligible.size <= MAX_ITEMS && descriptors.keys.all { it in eligible })
        return descriptors.toSortedMap().mapNotNull { (id, descriptor) ->
            if (id in model.itemFactors || descriptor.activeFrameFraction < MIN_ACTIVITY) return@mapNotNull null
            val x = features(descriptor)
            // Abstain far from the observed descriptor domain. Distance is a heuristic,
            // not an acoustic identity or calibrated uncertainty claim.
            if (trainingFeatures.none { row -> row.indices.sumOf { abs(row[it] - x[it]) } <= MAX_DISTANCE })
                return@mapNotNull null
            val estimate = meanFactors.indices.map { d ->
                meanFactors[d] + x.indices.sumOf { j -> (x[j] - meanFeatures[j]) * coefficients[d][j] }
            }
            val norm = sqrt(estimate.sumOf { it * it })
            require(norm.isFinite())
            val scale = if (norm > normLimit) normLimit / norm else 1.0
            id to estimate.map { it * scale }
        }.toMap()
    }

    companion object {
        private const val FEATURE_COUNT = 9
        private const val MIN_ITEMS = 12
        private const val MAX_ITEMS = 2_000
        private const val MIN_ACTIVITY = 0.5
        private const val MAX_DISTANCE = 0.75
        private const val RIDGE = 0.1

        private fun features(row: LabAcousticDescriptorV1): List<Double> =
            row.bandFractions + row.normalizedCentroid

        private fun digest(model: LabLatentFactorModel): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(LabFactorArtifactCodec.encode(model))

        /** Uses only explicitly supplied descriptors of trained items; no target or user history. */
        fun fit(model: LabLatentFactorModel,
            descriptors: Map<String, LabAcousticDescriptorV1>): LabAcousticFactorProjection? {
            require(descriptors.size <= MAX_ITEMS && descriptors.keys.all { it in model.itemFactors })
            val rows = descriptors.toSortedMap().filterValues { it.activeFrameFraction >= MIN_ACTIVITY }
            if (rows.size < MIN_ITEMS) return null
            val x = rows.values.map(::features)
            if (x.distinct().size < 2) return null
            val y = rows.keys.map { model.itemFactors.getValue(it) }
            val p = model.policy.dimensions
            val meanX = List(FEATURE_COUNT) { d -> x.map { it[d] }.average() }
            val meanY = List(p) { d -> y.map { it[d] }.average() }
            val gram = Array(FEATURE_COUNT) { DoubleArray(FEATURE_COUNT) }
            val cross = Array(p) { DoubleArray(FEATURE_COUNT) }
            for (i in x.indices) {
                val dx = DoubleArray(FEATURE_COUNT) { x[i][it] - meanX[it] }
                for (j in dx.indices) {
                    for (k in dx.indices) gram[j][k] += dx[j] * dx[k]
                    for (d in 0 until p) cross[d][j] += dx[j] * (y[i][d] - meanY[d])
                }
            }
            for (j in 0 until FEATURE_COUNT) gram[j][j] += RIDGE
            val coefficients = cross.map { solve(gram, it).toList() }
            val norm = y.maxOf { sqrt(it.sumOf { v -> v * v }) }
            return LabAcousticFactorProjection(digest(model), coefficients, meanX, meanY, x,
                norm, rows.keys.toSet())
        }

        /** Positive definite normal equations; ridge makes this valid for collinear bands. */
        private fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
            val n = b.size
            val l = Array(n) { DoubleArray(n) }
            for (i in 0 until n) for (j in 0..i) {
                var value = a[i][j]
                for (k in 0 until j) value -= l[i][k] * l[j][k]
                l[i][j] = if (i == j) {
                    require(value.isFinite() && value > 0.0)
                    sqrt(value)
                } else value / l[j][j]
            }
            val z = DoubleArray(n)
            for (i in 0 until n) {
                var value = b[i]
                for (k in 0 until i) value -= l[i][k] * z[k]
                z[i] = value / l[i][i]
            }
            val result = DoubleArray(n)
            for (i in n - 1 downTo 0) {
                var value = z[i]
                for (k in i + 1 until n) value -= l[k][i] * result[k]
                result[i] = value / l[i][i]
            }
            require(result.all { it.isFinite() })
            return result
        }
    }
}
