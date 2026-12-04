package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class LabAcousticDescriptorExtractorTest {
    private val rate = LabAcousticDescriptorExtractor.SAMPLE_RATE
    private fun tone(hz: Double, amplitude: Double = 0.5, dc: Double = 0.0): FloatArray =
        FloatArray(rate) { (dc + amplitude * sin(2.0 * PI * hz * it / rate)).toFloat() }

    @Test
    fun distinctFrequenciesProduceDistinctEnergyBandsAndCentroids() {
        val low = requireNotNull(LabAcousticDescriptorExtractor.extract(tone(440.0), rate))
        val high = requireNotNull(LabAcousticDescriptorExtractor.extract(tone(2200.0), rate))
        assertTrue(low.bandFractions[2] > 0.95)
        assertTrue(high.bandFractions[5] > 0.95)
        assertEquals(440.0 / 8000.0, low.normalizedCentroid, 0.002)
        assertEquals(2200.0 / 8000.0, high.normalizedCentroid, 0.002)
        assertTrue(low.normalizedCentroid < high.normalizedCentroid)
        assertEquals(1.0, low.activeFrameFraction, 0.0)
    }

    @Test
    fun spectralDistributionIsStableUnderGainAndDcWhileRmsRemainsObservable() {
        val raw = tone(440.0)
        val before = raw.copyOf()
        val a = requireNotNull(LabAcousticDescriptorExtractor.extract(raw, rate))
        val b = requireNotNull(LabAcousticDescriptorExtractor.extract(tone(440.0, 0.2, 0.3), rate))
        assertArrayEquals(before, raw, 0.0f)
        assertEquals(a, LabAcousticDescriptorExtractor.extract(raw, rate))
        for (i in a.bandFractions.indices) assertEquals(a.bandFractions[i], b.bandFractions[i], 1e-6)
        assertEquals(a.normalizedCentroid, b.normalizedCentroid, 1e-6)
        assertTrue(a.rmsActive > b.rmsActive)
    }

    @Test
    fun silenceAndConstantSignalAbstainAndIntermittentSignalReportsPartialActivity() {
        assertNull(LabAcousticDescriptorExtractor.extract(FloatArray(rate), rate))
        assertNull(LabAcousticDescriptorExtractor.extract(FloatArray(rate) { 0.4f }, rate))
        val samples = tone(440.0)
        for (i in rate / 2 until rate) samples[i] = 0.0f
        val signal = requireNotNull(LabAcousticDescriptorExtractor.extract(samples, rate))
        assertTrue(signal.activeFrameFraction in 0.45..0.55)
    }

    @Test
    fun invalidSampleRateLengthAndNonfiniteOrOutOfRangeSamplesAreRejected() {
        fun rejected(action: () -> Unit) {
            try { action(); fail("Invalid PCM accepted") } catch (_: IllegalArgumentException) { }
        }
        rejected { LabAcousticDescriptorExtractor.extract(tone(440.0), 44_100) }
        rejected { LabAcousticDescriptorExtractor.extract(FloatArray(rate / 2 - 1), rate) }
        rejected { LabAcousticDescriptorExtractor.extract(FloatArray(rate * 10 + 1), rate) }
        rejected { LabAcousticDescriptorExtractor.extract(tone(440.0).also { it[0] = Float.NaN }, rate) }
        rejected { LabAcousticDescriptorExtractor.extract(tone(440.0).also { it[0] = 1.01f }, rate) }
    }
}
