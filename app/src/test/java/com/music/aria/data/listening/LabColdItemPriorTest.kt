package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabColdItemPriorTest {
    private val model = LabLatentFactorModel(
        LabSharedCatalogKey(12345L), SyntheticListeningScenario.DRIFT_AT,
        LabLatentFactorPolicy(dimensions = 2),
        mapOf("a" to listOf(1.0, 0.0), "b" to listOf(1.0, 0.0),
            "conflict" to listOf(-1.0, 0.0), "silent" to listOf(0.0, 1.0)),
        mapOf("a" to 2, "b" to 2, "conflict" to 2, "silent" to 2), 8, null, null,
    )
    private val scores = mapOf("a" to 0.8, "b" to 0.4, "conflict" to -1.0)
    private fun row(id: String, mood: String = "upbeat", style: String = "dance-pop",
        coverage: MusicSemanticCoverage = MusicSemanticCoverage.COMPLETE) = MusicSemanticEvidence(
        id, mapOf(
            MusicSemanticField.GENRE to MusicSemanticLabels(setOf("pop"), coverage),
            MusicSemanticField.STYLE to MusicSemanticLabels(setOf(style), coverage),
            MusicSemanticField.MOOD to MusicSemanticLabels(setOf(mood), coverage),
        ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN),
    )

    @Test
    fun coldPredictionsUseOnlyCorroboratingKnownDonorsAndNeverOverwriteTrainedItems() {
        val ids = setOf("a", "b", "conflict", "silent", "cold", "unknown", "partial", "different")
        val metadata = mapOf(
            "a" to row("a"), "b" to row("b"), "conflict" to row("conflict", mood = "sad"),
            "silent" to row("silent"), "cold" to row("cold"),
            "partial" to row("partial", coverage = MusicSemanticCoverage.PARTIAL),
            "different" to row("different", style = "other"),
        )
        val result = LabColdItemPrior.extend(model, scores, ids, metadata)
        assertEquals(0.3, result.getValue("cold"), 1e-12)
        assertEquals(scores, result.filterKeys { it in model.itemFactors })
        assertFalse(result.containsKey("silent"))
        assertFalse(result.containsKey("unknown"))
        assertFalse(result.containsKey("partial"))
        assertFalse(result.containsKey("different"))
        assertEquals(result, LabColdItemPrior.extend(model, scores, ids.reversed().toSet(),
            metadata.toList().reversed().toMap()))
    }

    @Test
    fun unsupportedAndAmbiguousEvidenceAbstainsRatherThanRecursivelyPropagating() {
        val ids = setOf("a", "b", "conflict", "silent", "cold", "other")
        val metadata = mapOf("a" to row("a"), "cold" to row("cold"), "other" to row("other"))
        assertEquals(scores, LabColdItemPrior.extend(model, scores, ids, metadata))
        assertTrue(LabColdItemPrior.extend(model, emptyMap(), ids, metadata).isEmpty())
        val ambiguous = row("cold").copy(labels = row("cold").labels.mapValues {
            MusicSemanticLabels(it.value.values + "ambiguous", MusicSemanticCoverage.COMPLETE)
        })
        val extended = LabColdItemPrior.extend(model, scores, ids,
            metadata + ("b" to row("b")) + ("cold" to ambiguous))
        assertFalse(extended.containsKey("cold"))
        assertEquals(0.3, extended.getValue("other"), 1e-12)
    }
}
