package com.music.aria.data.listening

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class LabAcousticDynamicsTest {
    private val rate = LabAcousticDescriptorExtractor.SAMPLE_RATE

    @Test
    fun v2KeepsV1ExactlyAndDistinguishesTemporalChange() {
        val stationary = FloatArray(rate * 2) { i ->
            (0.25 * sin(2 * PI * 440.0 * i / rate) + 0.25 * sin(2 * PI * 2200.0 * i / rate)).toFloat()
        }
        val alternating = FloatArray(rate * 2) { i ->
            val hz = if ((i / (rate / 4)) % 2 == 0) 440.0 else 2200.0
            (0.35 * sin(2 * PI * hz * i / rate)).toFloat()
        }
        val fixed = requireNotNull(LabAcousticDescriptorExtractor.extractV2(stationary, rate))
        val changing = requireNotNull(LabAcousticDescriptorExtractor.extractV2(alternating, rate))
        assertEquals(LabAcousticDescriptorExtractor.extract(stationary, rate), fixed.static)
        assertEquals(LabAcousticDescriptorExtractor.extract(alternating, rate), changing.static)
        assertTrue(changing.bandTemporalDeviation[2] > fixed.bandTemporalDeviation[2] + 0.25)
        assertTrue(changing.bandTemporalDeviation[5] > fixed.bandTemporalDeviation[5] + 0.25)
        assertTrue(changing.meanSpectralChange > fixed.meanSpectralChange + 0.01)
        assertEquals(0.0, fixed.activityTransitionFraction, 0.0)
        assertEquals(fixed, LabAcousticDescriptorExtractor.extractV2(stationary, rate))
    }

    @Test
    fun envelopeGainAndSilenceHaveSeparateEvidence() {
        val steady = FloatArray(rate * 2) { i -> (0.4 * sin(2 * PI * 440.0 * i / rate)).toFloat() }
        val pulsing = FloatArray(rate * 2) { i ->
            ((0.25 + 0.2 * sin(2 * PI * 3.0 * i / rate)) * sin(2 * PI * 440.0 * i / rate)).toFloat()
        }
        val a = requireNotNull(LabAcousticDescriptorExtractor.extractV2(steady, rate))
        val b = requireNotNull(LabAcousticDescriptorExtractor.extractV2(pulsing, rate))
        val gain = requireNotNull(LabAcousticDescriptorExtractor.extractV2(FloatArray(pulsing.size) { pulsing[it] * 0.5f }, rate))
        assertTrue(b.envelopeVariation > a.envelopeVariation + 0.1)
        assertEquals(b.envelopeVariation, gain.envelopeVariation, 1e-8)
        assertEquals(b.meanSpectralChange, gain.meanSpectralChange, 1e-8)
        val gated = steady.copyOf().also { for (i in rate / 2 until rate + rate / 2) it[i] = 0.0f }
        val c = requireNotNull(LabAcousticDescriptorExtractor.extractV2(gated, rate))
        assertTrue(c.activityTransitionFraction > 0.0)
        assertTrue(c.adjacentActivePairs < a.adjacentActivePairs)
        assertNull(LabAcousticDescriptorExtractor.extractV2(FloatArray(rate), rate))
    }
}
