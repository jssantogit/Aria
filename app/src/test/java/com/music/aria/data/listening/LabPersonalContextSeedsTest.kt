package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabPersonalContextSeedsTest {
    private val cutoff = SyntheticListeningScenario.DRIFT_AT
    private val day = SyntheticListeningScenario.DAY

    private fun observed(id: String, offset: Long, manual: Boolean = true,
        outcome: LabOutcome = LabOutcome.COMPLETED) =
        LabObservation(id, cutoff - offset - 180_000L, cutoff - offset, manual, outcome)

    private fun row(id: String, group: String = "a") = MusicSemanticEvidence(id, mapOf(
        MusicSemanticField.GENRE to MusicSemanticLabels(setOf("g-$group"), MusicSemanticCoverage.COMPLETE),
        MusicSemanticField.STYLE to MusicSemanticLabels(setOf("s-$group"), MusicSemanticCoverage.COMPLETE),
    ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))

    @Test fun onlyLatestCorroboratedManualCompletionsCanBecomeContext() {
        val history = listOf(observed("expired", 2 * day), observed("a", day),
            observed("b", day - 1_000_000), observed("c", day - 2_000_000),
            observed("a", day - 3_000_000, outcome = LabOutcome.EARLY_SKIP),
            observed("d", day - 4_000_000, manual = false),
            observed("b", day - 5_000_000, outcome = LabOutcome.INTERRUPTED),
            LabObservation("unavailable", cutoff - day + 91 * 60_000L, cutoff - day + 90 * 60_000L,
                true, LabOutcome.COMPLETED),
            observed("e", day - 6_000_000),
            observed("f", day - 7_000_000),
            observed("f", day - 8_000_000, manual = false))
        val ids = history.mapTo(hashSetOf()) { it.recordingId }
        val eligible = ids - "unavailable"
        val ratings = mapOf("c" to MusicTasteDirectRating("c", 3.0, cutoff - day))
        val seeds = labPersonalContextSeeds(history, ratings, eligible, cutoff)
        assertEquals(listOf("e", "b"), seeds.map { it.recordingId })
        assertFalse(seeds.any { it.recordingId == "f" || it.recordingId == "unavailable" })
        assertTrue(seeds.all { it.target == 1.0 && it.weight in 0.0..0.5 && !it.explicit })
        assertTrue(seeds.first().weight > seeds.last().weight)
        assertTrue(labPersonalContextSeeds(history, ratings, eligible, cutoff + 2 * day).isEmpty())
        val clear = ratings.mapValues { (_, r) -> r.copy(stars = null) }
        assertEquals(setOf("b", "c", "e"), labPersonalContextSeeds(history, clear, eligible, cutoff)
            .map { it.recordingId }.toSet())
    }

    @Test fun corroborationDoesNotEraseUnrelatedDurablePreferenceOrUseOwnContribution() {
        val old = listOf(LabPersonalEvidenceSeed("a", 1.0, 1.0, true),
            LabPersonalEvidenceSeed("b", 1.0, 1.0, true))
        val context = listOf(LabPersonalEvidenceSeed("c", 1.0, 0.5, false),
            LabPersonalEvidenceSeed("d", 1.0, 0.5, false))
        val metadata = mapOf("a" to row("a"), "b" to row("b"), "c" to row("c", "b"), "d" to row("d", "b"))
        val baseline = LabPersonalContentProfile(old, emptyList(), metadata.filterKeys { it in setOf("a", "b") })
        val contextual = LabPersonalContentProfile(old, emptyList(), metadata, context)
        assertEquals(baseline.predict(row("old-match")), contextual.predict(row("old-match")))
        val result = requireNotNull(contextual.predict(row("new-match", "b")))
        assertNull(result.olderAffinity)
        assertNull(result.recentAffinity)
        assertEquals(0.5, result.affinity, 1e-12)
        assertEquals(2, result.contextSupport)
        assertNull(contextual.predict(row("c", "b")))
        assertNull(contextual.predict(row("unknown", "other")))
        assertNull(baseline.predict(row("new-match", "b")))
    }

    @Test fun contextAbstainsWhenMetadataIsIncompleteOrSupportIsOnlyOneTrack() {
        val seeds = listOf(LabPersonalEvidenceSeed("c", 1.0, 0.5, false),
            LabPersonalEvidenceSeed("d", 1.0, 0.5, false))
        val metadata = mapOf("c" to row("c", "b"), "d" to row("d", "b"))
        val profile = LabPersonalContentProfile(emptyList(), emptyList(), metadata, seeds)
        val candidate = row("new", "b")
        assertEquals(0.5, requireNotNull(profile.predict(candidate)).affinity, 1e-12)
        val oneField = MusicSemanticEvidence("one-field", mapOf(
            MusicSemanticField.GENRE to MusicSemanticLabels(setOf("g-b"), MusicSemanticCoverage.COMPLETE),
            MusicSemanticField.STYLE to MusicSemanticLabels(setOf("s-b"), MusicSemanticCoverage.PARTIAL),
        ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
        assertNull(profile.predict(oneField))
        val unknown = MusicSemanticEvidence("unknown", mapOf(
            MusicSemanticField.GENRE to MusicSemanticLabels(setOf("g-b"), MusicSemanticCoverage.UNKNOWN),
            MusicSemanticField.STYLE to MusicSemanticLabels(setOf("s-b"), MusicSemanticCoverage.UNKNOWN),
        ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
        assertNull(profile.predict(unknown))
        val oneDonor = LabPersonalContentProfile(emptyList(), emptyList(), metadata.filterKeys { it == "c" }, seeds.take(1))
        assertNull(oneDonor.predict(candidate))
    }

    @Test fun weakerPositiveContextCannotDiminishDurableAffinity() {
        fun evidence(id: String, style: String) = MusicSemanticEvidence(id, mapOf(
            MusicSemanticField.GENRE to MusicSemanticLabels(setOf("shared"), MusicSemanticCoverage.COMPLETE),
            MusicSemanticField.STYLE to MusicSemanticLabels(setOf(style), MusicSemanticCoverage.COMPLETE),
        ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
        val durable = listOf(
            LabPersonalEvidenceSeed("old-1", 1.0, 1.0, true),
            LabPersonalEvidenceSeed("old-2", 1.0, 1.0, true),
        )
        val context = listOf(
            LabPersonalEvidenceSeed("new-1", 1.0, 0.25, false),
            LabPersonalEvidenceSeed("new-2", 1.0, 0.25, false),
        )
        val metadata = mapOf(
            "old-1" to evidence("old-1", "old"),
            "old-2" to evidence("old-2", "old"),
            "new-1" to evidence("new-1", "old"),
            "new-2" to evidence("new-2", "old"),
        )
        val candidate = evidence("candidate", "old")
        val durableOnly = LabPersonalContentProfile(durable, emptyList(), metadata.filterKeys { it.startsWith("old-") })
        val withContext = LabPersonalContentProfile(durable, emptyList(), metadata, context)
        val baseline = requireNotNull(durableOnly.predict(candidate))
        val contextual = requireNotNull(withContext.predict(candidate))
        assertEquals(2, contextual.contextSupport)
        assertEquals(2.0 / 3.0, baseline.affinity, 1e-12)
        assertEquals(1.0 / 3.0, requireNotNull(contextual.contextAffinity), 1e-12)
        assertTrue(contextual.contextAffinity!! < baseline.affinity)
        assertEquals(baseline.affinity, contextual.affinity, 1e-12)
    }

    @Test fun contextSelectionIsBoundedAndIgnoresOutOfWindowHistoryButRejectsEligibleCorruption() {
        val history = (0 until 30).map { i -> observed("r$i", (30 - i) * 1_000_000L) }
        val ids = history.mapTo(hashSetOf()) { it.recordingId }
        val selected = labPersonalContextSeeds(history, emptyMap(), ids, cutoff)
        assertEquals(history.takeLast(16).asReversed().map { it.recordingId }, selected.map { it.recordingId })
        assertEquals(selected, labPersonalContextSeeds(history + observed("r0", 0), emptyMap(), ids, cutoff))
        val malformed = history + LabObservation("bad", cutoff - 1_000_000L, cutoff - 2_000_000L,
            true, LabOutcome.COMPLETED)
        try {
            labPersonalContextSeeds(malformed, emptyMap(), ids + "bad", cutoff)
            fail("Eligible malformed recent history accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
