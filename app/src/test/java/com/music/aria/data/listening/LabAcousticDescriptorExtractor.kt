package com.music.aria.data.listening

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lab-only observable PCM descriptor, not a learned acoustic embedding, fingerprint,
 * genre classifier or loudness/tempo measurement. Caller supplies authorized PCM.
 */
internal data class LabAcousticDescriptorV1(
    val bandFractions: List<Double>,
    val normalizedCentroid: Double,
    val rmsActive: Double,
    val activeFrameFraction: Double,
) {
    init {
        require(bandFractions.size == 8 && bandFractions.all { it.isFinite() && it in 0.0..1.0 })
        require(kotlin.math.abs(bandFractions.sum() - 1.0) <= 1e-9)
        require(listOf(normalizedCentroid, rmsActive, activeFrameFraction).all { it.isFinite() && it in 0.0..1.0 })
    }
}

/** Versioned extension; dynamics are descriptive, not beat or genre estimates. */
internal data class LabAcousticDescriptorV2(
    val static: LabAcousticDescriptorV1,
    val bandTemporalDeviation: List<Double>,
    val meanSpectralChange: Double,
    val envelopeVariation: Double,
    val activityTransitionFraction: Double,
    val adjacentActivePairs: Int,
) {
    init {
        require(bandTemporalDeviation.size == 8 && bandTemporalDeviation.all { it.isFinite() && it in 0.0..0.5 })
        require(listOf(meanSpectralChange, envelopeVariation, activityTransitionFraction).all { it.isFinite() && it in 0.0..1.0 })
        require(adjacentActivePairs >= 0)
    }
}

internal object LabAcousticDescriptorExtractor {
    const val SAMPLE_RATE = 16_000
    private const val FRAME = 512
    private const val HOP = 256
    private const val MIN_SAMPLES = SAMPLE_RATE / 2
    private const val MAX_SAMPLES = SAMPLE_RATE * 10
    private const val ACTIVE_RMS = 0.0001
    private val bandEnds = intArrayOf(125, 250, 500, 1000, 2000, 4000, 6000, 8000)
    private val window = DoubleArray(FRAME) { i -> 0.5 - 0.5 * cos(2.0 * PI * i / (FRAME - 1)) }

    /** Fixed mono normalized samples; no implicit resampling, path/URI, decoder or network. */
    fun extract(samples: FloatArray, sampleRate: Int): LabAcousticDescriptorV1? = analyze(samples, sampleRate, null)

    fun extractV2(samples: FloatArray, sampleRate: Int): LabAcousticDescriptorV2? {
        val dynamics = Dynamics()
        val static = analyze(samples, sampleRate, dynamics) ?: return null
        return dynamics.finish(static)
    }

    private fun analyze(samples: FloatArray, sampleRate: Int, dynamics: Dynamics?): LabAcousticDescriptorV1? {
        require(sampleRate == SAMPLE_RATE)
        require(samples.size in MIN_SAMPLES..MAX_SAMPLES)
        require(samples.all { it.isFinite() && it in -1.0f..1.0f })
        val bands = DoubleArray(bandEnds.size)
        var weightedFrequency = 0.0
        var totalPower = 0.0
        var totalActiveMeanSquare = 0.0
        var active = 0
        var frames = 0
        val real = DoubleArray(FRAME)
        val imag = DoubleArray(FRAME)
        for (offset in 0..samples.size - FRAME step HOP) {
            frames++
            var mean = 0.0
            for (i in 0 until FRAME) mean += samples[offset + i]
            mean /= FRAME
            var square = 0.0
            for (i in 0 until FRAME) {
                val centered = samples[offset + i].toDouble() - mean
                square += centered * centered
                real[i] = centered * window[i]
                imag[i] = 0.0
            }
            val meanSquare = square / FRAME
            if (meanSquare < ACTIVE_RMS * ACTIVE_RMS) {
                dynamics?.frame(null, 0.0)
                continue
            }
            active++
            totalActiveMeanSquare += meanSquare
            fft(real, imag)
            val frameBands = if (dynamics != null) DoubleArray(8) else null
            for (bin in 1..FRAME / 2) {
                val frequency = bin.toDouble() * SAMPLE_RATE / FRAME
                val power = (real[bin] * real[bin] + imag[bin] * imag[bin]) *
                    if (bin == FRAME / 2) 1.0 else 2.0
                val band = bandEnds.indexOfFirst { frequency < it }.let { if (it < 0) bandEnds.lastIndex else it }
                bands[band] += power
                if (frameBands != null) frameBands[band] += power
                totalPower += power
                weightedFrequency += frequency * power
            }
            if (frameBands != null) {
                val framePower = frameBands.sum()
                if (framePower > 0.0) dynamics?.frame(frameBands.map { it / framePower }, sqrt(meanSquare))
                else dynamics?.frame(null, 0.0)
            }
        }
        if (active == 0 || totalPower <= 0.0) return null
        return LabAcousticDescriptorV1(
            bands.map { (it / totalPower).coerceIn(0.0, 1.0) },
            (weightedFrequency / totalPower / (SAMPLE_RATE / 2.0)).coerceIn(0.0, 1.0),
            sqrt(totalActiveMeanSquare / active).coerceIn(0.0, 1.0),
            active.toDouble() / frames,
        )
    }

    /** Bounded online statistics; silence breaks spectral adjacency. */
    private class Dynamics {
        private val sums = DoubleArray(8)
        private val squares = DoubleArray(8)
        private var active = 0
        private var frames = 0
        private var transitions = 0
        private var previous: List<Double>? = null
        private var flux = 0.0
        private var pairs = 0
        private var rmsSum = 0.0
        private var rmsSquareSum = 0.0

        fun frame(bands: List<Double>?, rms: Double) {
            if (frames > 0 && (previous == null) != (bands == null)) transitions++
            frames++
            if (bands != null) {
                active++
                for (i in bands.indices) {
                    sums[i] += bands[i]
                    squares[i] += bands[i] * bands[i]
                }
                previous?.let { before ->
                    flux += bands.indices.sumOf { kotlin.math.abs(bands[it] - before[it]) } / 2.0
                    pairs++
                }
                rmsSum += rms
                rmsSquareSum += rms * rms
            }
            previous = bands
        }

        fun finish(static: LabAcousticDescriptorV1): LabAcousticDescriptorV2 {
            check(active > 0 && frames > 0)
            val mean = rmsSum / active
            val deviation = sqrt((rmsSquareSum / active - mean * mean).coerceAtLeast(0.0))
            return LabAcousticDescriptorV2(static,
                List(8) { i -> sqrt((squares[i] / active - (sums[i] / active) * (sums[i] / active))
                    .coerceAtLeast(0.0)).coerceAtMost(0.5) },
                if (pairs == 0) 0.0 else (flux / pairs).coerceIn(0.0, 1.0),
                (deviation / (mean + deviation)).coerceIn(0.0, 1.0),
                if (frames <= 1) 0.0 else transitions.toDouble() / (frames - 1),
                pairs)
        }
    }

    private fun fft(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val a = real[i]; real[i] = real[j]; real[j] = a
                val b = imag[i]; imag[i] = imag[j]; imag[j] = b
            }
        }
        var length = 2
        while (length <= n) {
            val half = length / 2
            val theta = -2.0 * PI / length
            val stepReal = cos(theta)
            val stepImag = sin(theta)
            for (start in 0 until n step length) {
                var wr = 1.0
                var wi = 0.0
                for (k in 0 until half) {
                    val a = start + k
                    val b = a + half
                    val tr = wr * real[b] - wi * imag[b]
                    val ti = wr * imag[b] + wi * real[b]
                    real[b] = real[a] - tr
                    imag[b] = imag[a] - ti
                    real[a] += tr
                    imag[a] += ti
                    val nextReal = wr * stepReal - wi * stepImag
                    wi = wr * stepImag + wi * stepReal
                    wr = nextReal
                }
            }
            length *= 2
        }
    }
}
