package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class LabAcousticCorpusSplitGateTest {
    private fun hash(n: Int) = n.toString(16).padStart(64, '0')
    private fun entry(n: Int, artist: String = "artist-$n") = LabAcousticCorpusEntry(
        "recording-$n", artist, hash(n), setOf(hash(100 + n * 2), hash(101 + n * 2)), "fixture:rights-$n")
    private fun assignment(n: Int, split: LabSplit, artist: String = "artist-$n") =
        LabAcousticCorpusAssignment(entry(n, artist), split)

    @Test
    fun artistGroupsAndByteIdentitiesCannotCrossPhases() {
        val a = assignment(1, LabSplit.CALIBRATION)
        val b = assignment(2, LabSplit.VALIDATION)
        val c = assignment(3, LabSplit.HOLDOUT)
        LabAcousticCorpusSplitGate.verify(listOf(a, b, c))
        LabAcousticCorpusSplitGate.verify(listOf(a, assignment(4, LabSplit.CALIBRATION, a.entry.artistGroup), b, c))
        rejected { LabAcousticCorpusSplitGate.verify(listOf(a, b.copy(entry = b.entry.copy(artistGroup = a.entry.artistGroup)))) }
        rejected { LabAcousticCorpusSplitGate.verify(listOf(a, b.copy(entry = b.entry.copy(recordingId = a.entry.recordingId)))) }
        rejected { LabAcousticCorpusSplitGate.verify(listOf(a, b.copy(entry = b.entry.copy(sourceRevisionSha256 = a.entry.sourceRevisionSha256)))) }
        rejected { LabAcousticCorpusSplitGate.verify(listOf(a, b.copy(entry = b.entry.copy(clipSha256 = a.entry.clipSha256)))) }
        rejected { LabAcousticCorpusSplitGate.verify(listOf(a, a.copy(split = LabSplit.HOLDOUT))) }
        rejected { a.entry.copy(rightsEvidenceRef = "") }
    }

    @Test
    fun onlyDeclaredCalibrationEvidenceCanFit() {
        val a = assignment(1, LabSplit.CALIBRATION)
        val b = assignment(2, LabSplit.VALIDATION)
        val c = assignment(3, LabSplit.HOLDOUT)
        val plan = listOf(a, b, c)
        val model = LabLatentFactorModel(LabSharedCatalogKey(1L), SyntheticListeningScenario.DRIFT_AT,
            LabLatentFactorPolicy(dimensions = 2),
            plan.associate { it.entry.recordingId to listOf(0.2, 0.1) },
            plan.associate { it.entry.recordingId to 2 }, 6, null, null)
        val descriptor = LabAcousticDescriptorV1(listOf(1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            0.02, 0.2, 1.0)
        fun evidence(row: LabAcousticCorpusAssignment) = LabAcousticRecordingEvidence(
            row.entry.recordingId, row.entry.sourceRevisionSha256, descriptor, 2, 2, row.entry.clipSha256)
        val good = mapOf(a.entry.recordingId to evidence(a))
        assertNull(LabAcousticCorpusSplitGate.fitCalibration(model, plan, good)) // fewer than 12
        rejected { LabAcousticCorpusSplitGate.fitCalibration(model, plan, good + (b.entry.recordingId to evidence(b))) }
        rejected { LabAcousticCorpusSplitGate.fitCalibration(model, plan, good + (c.entry.recordingId to evidence(c))) }
        rejected { LabAcousticCorpusSplitGate.fitCalibration(model, plan, mapOf(a.entry.recordingId to evidence(b))) }
        rejected { LabAcousticCorpusSplitGate.fitCalibration(model, plan, mapOf(a.entry.recordingId to evidence(a).copy(sourceRevisionSha256 = hash(500)))) }
        rejected { LabAcousticCorpusSplitGate.fitCalibration(model, plan, mapOf(a.entry.recordingId to evidence(a).copy(usableClips = 1))) }
        rejected { LabAcousticCorpusSplitGate.fitCalibration(model, plan, mapOf(a.entry.recordingId to evidence(a).copy(submittedClips = 3))) }
        rejected { LabAcousticCorpusSplitGate.fitCalibration(model, plan, mapOf(a.entry.recordingId to evidence(a).copy(clipSha256 = b.entry.clipSha256))) }
        rejected { LabAcousticCorpusSplitGate.describe(a, emptyList()) }
    }

    private fun rejected(action: () -> Unit) {
        try { action(); fail("Invalid corpus accepted") } catch (_: IllegalArgumentException) { }
    }
}
