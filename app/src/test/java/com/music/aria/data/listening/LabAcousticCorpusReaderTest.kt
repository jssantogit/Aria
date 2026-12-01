package com.music.aria.data.listening

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class LabAcousticCorpusReaderTest {
    private val rate = LabAcousticDescriptorExtractor.SAMPLE_RATE
    private val source = "a".repeat(64)
    private fun wav(hz: Double, gain: Double = 0.4): ByteArray {
        val out = ByteBuffer.allocate(44 + rate * 2).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(s: String) { out.put(s.toByteArray(Charsets.US_ASCII)) }
        tag("RIFF"); out.putInt(out.capacity() - 8); tag("WAVE"); tag("fmt ")
        out.putInt(16); out.putShort(1); out.putShort(1)
        out.putInt(rate); out.putInt(rate * 2); out.putShort(2); out.putShort(16)
        tag("data"); out.putInt(rate * 2)
        repeat(rate) { out.putShort((32767 * gain * sin(2 * PI * hz * it / rate)).toInt().toShort()) }
        return out.array()
    }
    private fun clip(hz: Double, start: Long, gain: Double = 0.4): LabPcmWavClip {
        val bytes = wav(hz, gain)
        return LabPcmWavClip(LabPcmClipManifest("recording:a", source, start,
            LabAcousticCorpusReader.sha256(bytes)), bytes)
    }

    @Test
    fun canonicalWavAndSeparateClipsProduceDeterministicRecordingEvidence() {
        val a = clip(440.0, 0L)
        val b = clip(2200.0, rate.toLong())
        val c = clip(0.0, 2L * rate)
        val decoded = LabAcousticCorpusReader.decode(a)
        assertEquals(rate, decoded.size)
        assertTrue(decoded.all { it in -1.0f..1.0f })
        val result = requireNotNull(LabAcousticCorpusReader.describe("recording:a", source, listOf(a, b, c)))
        assertEquals(2, result.usableClips)
        assertEquals(3, result.submittedClips)
        assertEquals(setOf(a.manifest.clipSha256, b.manifest.clipSha256, c.manifest.clipSha256), result.clipSha256)
        assertEquals(result, LabAcousticCorpusReader.describe("recording:a", source, listOf(c, b, a)))
        assertEquals((440.0 + 2200.0) / (2.0 * 8000.0), result.descriptor.normalizedCentroid, 0.002)
        assertEquals(0.5, result.descriptor.bandFractions[2], 0.02)
        assertEquals(0.5, result.descriptor.bandFractions[5], 0.02)
        assertNull(LabAcousticCorpusReader.describe("recording:a", source, listOf(a, c)))
    }

    @Test
    fun refusesTamperNoncanonicalFormatOverlapAndConflictingSources() {
        val a = clip(440.0, 0L)
        val b = clip(2200.0, rate.toLong())
        rejected { LabAcousticCorpusReader.decode(a.copy(wav = a.wav.copyOf().also { it[100] = (it[100].toInt() xor 1).toByte() })) }
        val wrongRate = a.wav.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(24, 44100) }
        rejected { LabAcousticCorpusReader.decode(a.copy(wav = wrongRate,
            manifest = a.manifest.copy(clipSha256 = LabAcousticCorpusReader.sha256(wrongRate)))) }
        rejected { LabAcousticCorpusReader.describe("recording:a", source, listOf(a, b.copy(manifest = b.manifest.copy(startSample = 1)))) }
        rejected { LabAcousticCorpusReader.describe("recording:a", source, listOf(a, b.copy(manifest = b.manifest.copy(sourceRevisionSha256 = "b".repeat(64))))) }
        rejected { LabAcousticCorpusReader.describe("recording:a", source, listOf(a, b.copy(manifest = b.manifest.copy(recordingId = "recording:b")))) }
        rejected { LabAcousticCorpusReader.describe("recording:a", source, listOf(a, a.copy(manifest = a.manifest.copy(startSample = 2L * rate)))) }
        rejected { LabAcousticCorpusReader.describe("recording:a", source, listOf(a, b.copy(manifest = b.manifest.copy(startSample = Long.MAX_VALUE)))) }
    }

    @Test
    fun dynamicAggregationPreservesStaticEvidenceWithoutCrossClipSpectralChange() {
        val a = clip(440.0, 0)
        val b = clip(2200.0, rate.toLong())
        val clips = listOf(a, b)
        val legacy = requireNotNull(LabAcousticCorpusReader.describe("recording:a", source, clips))
        val extended = requireNotNull(LabAcousticCorpusReader.describe("recording:a", source, clips, true))
        assertEquals(legacy, extended.copy(dynamics = null))
        val dynamic = requireNotNull(extended.dynamics)
        assertEquals(legacy.descriptor, dynamic.static)
        val individual = clips.map {
            requireNotNull(LabAcousticDescriptorExtractor.extractV2(LabAcousticCorpusReader.decode(it), rate))
        }
        assertEquals(individual.sumOf { it.adjacentActivePairs }, dynamic.adjacentActivePairs)
        assertTrue(dynamic.meanSpectralChange < 0.01)
        assertEquals(extended, LabAcousticCorpusReader.describe("recording:a", source, clips.reversed(), true))
        assertNull(LabAcousticCorpusReader.describe("recording:a", source, listOf(a, clip(0.0, rate.toLong())), true))
    }

    private fun rejected(action: () -> Unit) {
        try { action(); fail("Invalid corpus input accepted") } catch (_: IllegalArgumentException) { }
    }
}
