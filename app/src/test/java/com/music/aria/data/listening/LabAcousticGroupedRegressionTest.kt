package com.music.aria.data.listening

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

/** Synthetic stress test only: no human recordings, no real-world genre classifier. */
class LabAcousticGroupedRegressionTest {
    @Test
    fun groupedRegressionOnTrainedFactorsSeparatesAlignedAndIndependentWaveforms() {
        runGrouped(false)
    }

    @Test
    fun groupedDynamicAblationOnMatchedWaveforms() {
        runGrouped(true)
    }

    private fun runGrouped(compareDynamics: Boolean) {
        for (seed in listOf(12345L, 67890L)) {
            val key = LabSharedCatalogKey(seed)
            val cutoff = SyntheticListeningScenario.DRIFT_AT
            val specs = (0 until 50).map { i ->
                LabCollaborativeListenerSpec(LabSplit.CALIBRATION, 200 + i,
                    LabProfile.values()[i % LabProfile.values().size],
                    LabRatingMode.values()[i % LabRatingMode.values().size])
            }
            val model = LabLatentFactorTrainer().train(buildLabCollaborativeTrainingCorpus(key, specs, cutoff))
            val fixture = SyntheticListeningScenario.generateSharedCatalog(LabSplit.CALIBRATION, 330, LabProfile.FOCUSED, key)
            val tracks = fixture.catalog.filter { it.recordingId in model.itemFactors }.sortedBy { it.recordingId }
            val artists = tracks.map { it.artistId }.distinct().sortedBy { digest("aria-group-v1|$seed|$it") }
            require(artists.size >= 8)
            val heldArtists = artists.take(artists.size / 4).toSet()
            val known = tracks.count { it.artistId !in heldArtists }
            assertTrue(known >= 12)
            assertTrue(tracks.any { it.artistId in heldArtists })
            // Same waveform distribution; independent condition permutes recording-to-waveform mapping.
            val scrambled = tracks.toMutableList()
            java.util.Collections.shuffle(scrambled, Random(seed xor 330L))
            for ((label, audioTracks) in listOf("aligned" to tracks, "independent" to scrambled)) {
                val assignments = mutableListOf<LabAcousticCorpusAssignment>()
                val evidence = mutableMapOf<String, LabAcousticRecordingEvidence>()
                for ((i, track) in tracks.withIndex()) {
                    val audio = audioTracks[i]
                    val source = digest("aria-synthetic-pcm-v1|$seed|${audio.recordingId}")
                    val clips = (0..1).map { excerpt ->
                        val wav = waveform(audio, excerpt, seed)
                        LabPcmWavClip(LabPcmClipManifest(track.recordingId, source,
                            excerpt * LabAcousticDescriptorExtractor.SAMPLE_RATE.toLong(),
                            LabAcousticCorpusReader.sha256(wav)), wav)
                    }
                    val split = if (track.artistId in heldArtists) LabSplit.VALIDATION else LabSplit.CALIBRATION
                    val assignment = LabAcousticCorpusAssignment(LabAcousticCorpusEntry(
                        track.recordingId, track.artistId, source, clips.map { it.manifest.clipSha256 }.toSet(),
                        "synthetic:aria-lab-waveform-v1"), split)
                    assignments.add(assignment)
                    val descriptor = requireNotNull(LabAcousticCorpusSplitGate.describe(assignment, clips, compareDynamics))
                    evidence[track.recordingId] = descriptor
                }
                val train = evidence.filterKeys { id -> assignments.any { it.entry.recordingId == id && it.split == LabSplit.CALIBRATION } }
                val eval = evidence - train.keys
                val result = LabAcousticRegressionBenchmark.evaluateValidation(model, assignments, train, eval)
                assertEquals(eval.size, result.eligible)
                assertTrue(result.predicted in 0..result.eligible)
                assertEquals(if (result.predicted > 0) 31 else 0, result.permutationCount)
                assertTrue(result.permutationsAtLeastAsGood in 0..result.permutationCount)
                // Only aggregate bounded numeric fixture output, no actual IDs or source bytes.
                if (!compareDynamics) println(listOf("ARIA_ACOUSTIC_REGRESSION_V1", seed, label, known, result.eligible,
                    result.predicted, result.meanSquaredError, result.meanControlSquaredError,
                    result.meanPermutedMse, result.bestPermutedMse, result.permutationCount,
                    result.permutationsAtLeastAsGood, result.definedCosinePairs).joinToString(",") { it?.toString() ?: "" })
                if (compareDynamics) {
                    val dynamic = LabAcousticRegressionBenchmark.evaluateValidation(model, assignments, train, eval, includeDynamics = true)
                    assertEquals(result.eligible, dynamic.eligible)
                    assertEquals(result.predicted, dynamic.predicted)
                    assertEquals(result.fittedIds, dynamic.fittedIds)
                    assertEquals(result.predictedIds, dynamic.predictedIds)
                    assertEquals(result.meanControlSquaredError, dynamic.meanControlSquaredError)
                    assertEquals(result.permutationCount, dynamic.permutationCount)
                    println(listOf("ARIA_ACOUSTIC_ABLATION_V2", seed, label, result.eligible, result.predicted,
                        result.meanSquaredError, dynamic.meanSquaredError, dynamic.meanControlSquaredError,
                        result.meanPermutedMse, dynamic.meanPermutedMse, dynamic.permutationCount,
                        dynamic.permutationsAtLeastAsGood).joinToString(",") { it?.toString() ?: "" })
                }
            }
        }
    }

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    /** Harmonic tone, amplitude envelope, clip-dependent frequency and deterministic noise. */
    private fun waveform(track: LabTrack, excerpt: Int, seed: Long): ByteArray {
        val rate = LabAcousticDescriptorExtractor.SAMPLE_RATE
        val rng = Random(seed xor track.recordingId.hashCode().toLong() xor (excerpt.toLong() shl 32))
        val base = listOf(190.0, 470.0, 1150.0, 2400.0)[track.style] * (0.9 + 0.2 * rng.nextDouble())
        val phase = rng.nextDouble() * 2.0 * PI
        val out = ByteBuffer.allocate(44 + rate * 2).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(s: String) { out.put(s.toByteArray(Charsets.US_ASCII)) }
        tag("RIFF"); out.putInt(out.capacity() - 8); tag("WAVE"); tag("fmt ")
        out.putInt(16); out.putShort(1); out.putShort(1); out.putInt(rate); out.putInt(rate * 2)
        out.putShort(2); out.putShort(16); tag("data"); out.putInt(rate * 2)
        repeat(rate) { i ->
            val t = i.toDouble() / rate
            val envelope = 0.65 + 0.25 * sin(2 * PI * (2 + excerpt) * t + phase)
            val sample = envelope * (0.38 * sin(2 * PI * base * t + phase) +
                0.12 * sin(4 * PI * base * t) + 0.04 * sin(6 * PI * base * t)) +
                0.025 * (rng.nextDouble() * 2.0 - 1.0)
            out.putShort((32767 * sample).toInt().toShort())
        }
        return out.array()
    }
}
