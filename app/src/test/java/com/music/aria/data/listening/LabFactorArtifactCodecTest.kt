package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class LabFactorArtifactCodecTest {
    private val catalog = LabSharedCatalogKey(12345L)
    private val cutoff = SyntheticListeningScenario.DRIFT_AT
    private val model = LabLatentFactorModel(
        catalog, cutoff, LabLatentFactorPolicy(dimensions = 2),
        linkedMapOf("b" to listOf(0.25, -0.5), "a" to listOf(1.0, 0.5)),
        linkedMapOf("b" to 3, "a" to 2), 5, 0.8, 0.05,
    )

    @Test
    fun roundTripIsCanonicalAndPreservesFrozenPredictions() {
        val encoded = LabFactorArtifactCodec.encode(model)
        val restored = LabFactorArtifactCodec.decode(encoded, catalog, cutoff)
        assertEquals(model, restored)
        assertArrayEquals(encoded, LabFactorArtifactCodec.encode(model.copy(
            itemFactors = model.itemFactors.toSortedMap(), itemSupport = model.itemSupport.toSortedMap())))
        val history = LabCollaborativeHistory("unseen", emptyList(),
            listOf(LabRatingAction("a", cutoff, 5.0)))
        val eligible = setOf("a", "b", "cold")
        assertEquals(model.predict(catalog, cutoff + 1, history, eligible),
            restored.predict(catalog, cutoff + 1, history, eligible))
        assertFalse(restored.itemFactors.containsKey("cold"))
    }

    @Test
    fun malformedCorruptWrongWorldAndFutureArtifactsAreRejected() {
        val encoded = LabFactorArtifactCodec.encode(model)
        rejected { LabFactorArtifactCodec.decode(encoded, LabSharedCatalogKey(12346L), cutoff) }
        rejected { LabFactorArtifactCodec.decode(encoded, catalog, cutoff - 1) }
        rejected { LabFactorArtifactCodec.decode(encoded.copyOf(encoded.size - 1), catalog, cutoff) }
        val corrupt = encoded.copyOf()
        corrupt[0] = (corrupt[0].toInt() xor 1).toByte()
        rejected { LabFactorArtifactCodec.decode(corrupt, catalog, cutoff) }
        val body = encoded.copyOfRange(0, encoded.size - 32)
        body[7] = 2 // Unsupported format, with otherwise valid digest.
        rejected { LabFactorArtifactCodec.decode(withDigest(body), catalog, cutoff) }
        val trailing = encoded.copyOfRange(0, encoded.size - 32) + byteArrayOf(0)
        rejected { LabFactorArtifactCodec.decode(withDigest(trailing), catalog, cutoff) }
        rejected { LabFactorArtifactCodec.encode(model.copy(observedSamples = 1)) }
        rejected { LabFactorArtifactCodec.decode(ByteArray(8 * 1024 * 1024 + 1), catalog, cutoff) }
    }

    @Test
    fun emptyModelRemainsAnAbstainingModel() {
        val empty = model.copy(itemFactors = emptyMap(), itemSupport = emptyMap(),
            observedSamples = 0, initialWeightedMse = null, finalWeightedMse = null)
        val decoded = LabFactorArtifactCodec.decode(LabFactorArtifactCodec.encode(empty), catalog, cutoff)
        assertEquals(empty, decoded)
        assertTrue(decoded.predict(catalog, cutoff + 1,
            LabCollaborativeHistory("unseen", emptyList(), listOf(LabRatingAction("a", cutoff, 5.0))),
            setOf("a")).isEmpty())
    }

    private fun rejected(action: () -> Unit) {
        try {
            action()
            fail("Expected invalid artifact to be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    private fun withDigest(body: ByteArray): ByteArray =
        body + MessageDigest.getInstance("SHA-256").digest(body)
}
