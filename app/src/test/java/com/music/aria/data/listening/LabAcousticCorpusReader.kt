package com.music.aria.data.listening

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * Strict lab fixture boundary. The caller supplies clips from an authorized recording.
 * The source digest/offset are caller assertions; clip digest checks integrity, not rights or identity.
 */
internal data class LabPcmClipManifest(
    val recordingId: String,
    val sourceRevisionSha256: String,
    val startSample: Long,
    val clipSha256: String,
) {
    init {
        require(recordingId.isNotBlank() && recordingId.length <= 512)
        require(sourceRevisionSha256.matches(Regex("[0-9a-f]{64}")))
        require(clipSha256.matches(Regex("[0-9a-f]{64}")))
        require(startSample >= 0)
    }
}

internal data class LabPcmWavClip(val manifest: LabPcmClipManifest, val wav: ByteArray)

internal data class LabAcousticRecordingEvidence(
    val recordingId: String,
    val sourceRevisionSha256: String,
    val descriptor: LabAcousticDescriptorV1,
    val usableClips: Int,
    val submittedClips: Int,
    val clipSha256: Set<String>,
    val dynamics: LabAcousticDescriptorV2? = null,
) {
    init { require(dynamics == null || dynamics.static == descriptor) }
}

internal object LabAcousticCorpusReader {
    private const val RATE = LabAcousticDescriptorExtractor.SAMPLE_RATE
    private const val HEADER = 44
    private const val MIN_SAMPLES = RATE / 2
    private const val MAX_SAMPLES = RATE * 10

    /** Deliberately accepts canonical 44-byte-header PCM16 WAV only. No arbitrary RIFF chunk scanner. */
    fun decode(clip: LabPcmWavClip): FloatArray {
        require(clip.wav.size in (HEADER + 2 * MIN_SAMPLES)..(HEADER + 2 * MAX_SAMPLES))
        val bytes = clip.wav.copyOf()
        require(sha256(bytes) == clip.manifest.clipSha256)
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(expected: String) {
            val four = ByteArray(4)
            input.get(four)
            require(four.contentEquals(expected.toByteArray(Charsets.US_ASCII)))
        }
        tag("RIFF")
        require(input.int == bytes.size - 8)
        tag("WAVE")
        tag("fmt ")
        require(input.int == 16)
        require(input.short.toInt() == 1 && input.short.toInt() == 1)
        require(input.int == RATE && input.int == RATE * 2)
        require(input.short.toInt() == 2 && input.short.toInt() == 16)
        tag("data")
        val size = input.int
        require(size == input.remaining() && size % 2 == 0)
        require(size / 2 in MIN_SAMPLES..MAX_SAMPLES)
        return FloatArray(size / 2) { input.short.toInt() / 32768.0f }
    }

    /**
     * Aggregate separate nonoverlapping clips from one declared source revision.
     * Equal clip weights avoid overweighting a single long excerpt.
     * At least two distinct usable clips are required; no descriptor for insufficient evidence.
     */
    fun describe(recordingId: String, sourceRevisionSha256: String,
        clips: List<LabPcmWavClip>, includeDynamics: Boolean = false): LabAcousticRecordingEvidence? {
        require(clips.size in 2..5)
        require(clips.all { it.manifest.recordingId == recordingId &&
            it.manifest.sourceRevisionSha256 == sourceRevisionSha256 })
        require(clips.map { it.manifest.clipSha256 }.distinct().size == clips.size)
        val sorted = clips.sortedBy { it.manifest.startSample }
        var previousEnd = 0L
        val descriptors = mutableListOf<LabAcousticDescriptorV1>()
        val dynamicDescriptors = mutableListOf<LabAcousticDescriptorV2>()
        for (clip in sorted) {
            val samples = decode(clip)
            require(clip.manifest.startSample >= previousEnd)
            require(clip.manifest.startSample <= Long.MAX_VALUE - samples.size)
            previousEnd = clip.manifest.startSample + samples.size
            val dynamic = if (includeDynamics) LabAcousticDescriptorExtractor.extractV2(samples, RATE) else null
            val descriptor = if (includeDynamics) dynamic?.static else LabAcousticDescriptorExtractor.extract(samples, RATE)
            if (descriptor != null && descriptor.activeFrameFraction >= 0.5) {
                descriptors.add(descriptor)
                if (dynamic != null) dynamicDescriptors.add(dynamic)
            }
        }
        if (descriptors.size < 2) return null
        val descriptor = LabAcousticDescriptorV1(
            List(8) { index -> descriptors.map { it.bandFractions[index] }.average() },
            descriptors.map { it.normalizedCentroid }.average(),
            sqrt(descriptors.map { it.rmsActive * it.rmsActive }.average()),
            descriptors.map { it.activeFrameFraction }.average(),
        )
        val dynamics = if (includeDynamics) {
            check(dynamicDescriptors.size == descriptors.size)
            val pairs = dynamicDescriptors.sumOf { it.adjacentActivePairs }
            LabAcousticDescriptorV2(
                descriptor,
                List(8) { i -> dynamicDescriptors.map { it.bandTemporalDeviation[i] }.average() },
                if (pairs == 0) 0.0 else dynamicDescriptors.sumOf { it.meanSpectralChange * it.adjacentActivePairs } / pairs,
                dynamicDescriptors.map { it.envelopeVariation }.average(),
                dynamicDescriptors.map { it.activityTransitionFraction }.average(),
                pairs,
            )
        } else null
        return LabAcousticRecordingEvidence(recordingId, sourceRevisionSha256,
            descriptor, descriptors.size, clips.size, clips.map { it.manifest.clipSha256 }.toSet(), dynamics)
    }

    internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
