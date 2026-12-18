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
    private val featureVersion: Int,
) {
    /** Only unknown, eligible recordings may receive an inferred vector. */
    fun project(model: LabLatentFactorModel, eligible: Set<String>,
        descriptors: Map<String, LabAcousticDescriptorV1>): Map<String, List<Double>> {
        require(featureVersion == 1 && eligible.size <= MAX_ITEMS && descriptors.size <= MAX_ITEMS)
        return projectRows(model, eligible, descriptors.mapValues { (_, row) -> FeatureRow(features(row), row.activeFrameFraction) })
    }

    fun projectV2(model: LabLatentFactorModel, eligible: Set<String>,
        descriptors: Map<String, LabAcousticDescriptorV2>): Map<String, List<Double>> {
        require(featureVersion == 2 && eligible.size <= MAX_ITEMS && descriptors.size <= MAX_ITEMS)
        return projectRows(model, eligible, descriptors.mapValues { (_, row) -> FeatureRow(featuresV2(row), row.static.activeFrameFraction) })
    }

    private fun projectRows(model: LabLatentFactorModel, eligible: Set<String>,
        descriptors: Map<String, FeatureRow>): Map<String, List<Double>> {
        require(MessageDigest.isEqual(modelDigest, digest(model)))
        require(eligible.size <= MAX_ITEMS && descriptors.keys.all { it in eligible })
        return descriptors.toSortedMap().mapNotNull { (id, descriptor) ->
            if (id in model.itemFactors || descriptor.activeFrameFraction < MIN_ACTIVITY) return@mapNotNull null
            val x = descriptor.values
            // Preserve the original V1 domain gate for both arms. V2 cannot gain
            // an advantage merely from changing the set of predicted IDs.
            // Abstain far from the observed descriptor domain. Distance is a heuristic,
            // not an acoustic identity or calibrated uncertainty claim.
            if (trainingFeatures.none { row -> (0 until STATIC_FEATURE_COUNT).sumOf { abs(row[it] - x[it]) } <= MAX_DISTANCE })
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
        private const val STATIC_FEATURE_COUNT = 9
        private const val DYNAMIC_FEATURE_COUNT = 20
        private data class FeatureRow(val values: List<Double>, val activeFrameFraction: Double)
        private const val MIN_ITEMS = 12
        private const val MAX_ITEMS = 2_000
        private const val MIN_ACTIVITY = 0.5
        private const val MAX_DISTANCE = 0.75
        private const val RIDGE = 0.1

        private fun features(row: LabAcousticDescriptorV1): List<Double> =
            row.bandFractions + row.normalizedCentroid

        private fun featuresV2(row: LabAcousticDescriptorV2): List<Double> =
            features(row.static) + row.bandTemporalDeviation +
                listOf(row.meanSpectralChange, row.envelopeVariation, row.activityTransitionFraction)

        private fun digest(model: LabLatentFactorModel): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(LabFactorArtifactCodec.encode(model))

        /** Uses only explicitly supplied descriptors of trained items; no target or user history. */
        fun fit(model: LabLatentFactorModel,
            descriptors: Map<String, LabAcousticDescriptorV1>): LabAcousticFactorProjection? {
            require(descriptors.size <= MAX_ITEMS)
            return fitRows(model, descriptors.mapValues { (_, row) -> FeatureRow(features(row), row.activeFrameFraction) }, 1)
        }

        fun fitV2(model: LabLatentFactorModel,
            descriptors: Map<String, LabAcousticDescriptorV2>): LabAcousticFactorProjection? {
            require(descriptors.size <= MAX_ITEMS)
            return fitRows(model, descriptors.mapValues { (_, row) -> FeatureRow(featuresV2(row), row.static.activeFrameFraction) }, 2)
        }

        private fun fitRows(model: LabLatentFactorModel, descriptors: Map<String, FeatureRow>,
            version: Int): LabAcousticFactorProjection? {
            require(descriptors.size <= MAX_ITEMS && descriptors.keys.all { it in model.itemFactors })
            val rows = descriptors.toSortedMap().filterValues { it.activeFrameFraction >= MIN_ACTIVITY }
            if (rows.size < MIN_ITEMS) return null
            val x = rows.values.map { it.values }
            // Keep the original V1 fit eligibility in both arms.
            if (x.map { it.take(STATIC_FEATURE_COUNT) }.distinct().size < 2) return null
            val featureCount = if (version == 1) STATIC_FEATURE_COUNT else DYNAMIC_FEATURE_COUNT
            check(x.all { it.size == featureCount })
            val y = rows.keys.map { model.itemFactors.getValue(it) }
            val p = model.policy.dimensions
            val meanX = List(featureCount) { d -> x.map { it[d] }.average() }
            val meanY = List(p) { d -> y.map { it[d] }.average() }
            val gram = Array(featureCount) { DoubleArray(featureCount) }
            val cross = Array(p) { DoubleArray(featureCount) }
            for (i in x.indices) {
                val dx = DoubleArray(featureCount) { x[i][it] - meanX[it] }
                for (j in dx.indices) {
                    for (k in dx.indices) gram[j][k] += dx[j] * dx[k]
                    for (d in 0 until p) cross[d][j] += dx[j] * (y[i][d] - meanY[d])
                }
            }
            for (j in 0 until featureCount) gram[j][j] += RIDGE
            val coefficients = cross.map { solve(gram, it).toList() }
            val norm = y.maxOf { sqrt(it.sumOf { v -> v * v }) }
            return LabAcousticFactorProjection(digest(model), coefficients, meanX, meanY, x,
                norm, rows.keys.toSet(), version)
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
