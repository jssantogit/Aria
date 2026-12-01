package com.music.aria.data.listening

/**
 * Grouped acoustic evaluation contract. Metadata here is caller-declared, not
 * an automated determination of legal permission, identity or audio similarity.
 */
internal data class LabAcousticCorpusEntry(
    val recordingId: String,
    val artistGroup: String,
    val sourceRevisionSha256: String,
    val clipSha256: Set<String>,
    val rightsEvidenceRef: String,
) {
    init {
        require(recordingId.isNotBlank() && recordingId.length <= 512)
        require(artistGroup.isNotBlank() && artistGroup.length <= 512)
        require(sourceRevisionSha256.matches(Regex("[0-9a-f]{64}")))
        require(clipSha256.size in 2..5 && clipSha256.all { it.matches(Regex("[0-9a-f]{64}")) })
        require(rightsEvidenceRef.isNotBlank() && rightsEvidenceRef.length <= 1024)
    }
}

internal data class LabAcousticCorpusAssignment(val entry: LabAcousticCorpusEntry, val split: LabSplit)

internal object LabAcousticCorpusSplitGate {
    private const val MAX_RECORDINGS = 2_000

    /**
     * All groups are disjoint across phases. Repeated source or clip bytes under
     * different canonical IDs are ambiguous even within a phase and are rejected.
     * Artist groups must already incorporate known aliases/collaborations.
     */
    fun verify(assignments: List<LabAcousticCorpusAssignment>) {
        require(assignments.size in 1..MAX_RECORDINGS)
        val entries = assignments.map { it.entry }
        require(entries.map { it.recordingId }.distinct().size == entries.size)
        require(entries.map { it.sourceRevisionSha256 }.distinct().size == entries.size)
        val clips = entries.flatMap { it.clipSha256 }
        require(clips.distinct().size == clips.size)
        require(assignments.groupBy { it.entry.artistGroup }.values.all { rows ->
            rows.map { it.split }.distinct().size == 1
        })
    }

    /**
     * Bind each audio fixture to the predeclared recording/revision and clip
     * set before extracting. A manifest mismatch is a rejection, not a skip.
     */
    fun describe(assignment: LabAcousticCorpusAssignment,
        clips: List<LabPcmWavClip>, includeDynamics: Boolean = false): LabAcousticRecordingEvidence? {
        val entry = assignment.entry
        require(clips.size == entry.clipSha256.size)
        require(clips.map { it.manifest.clipSha256 }.toSet() == entry.clipSha256)
        return LabAcousticCorpusReader.describe(entry.recordingId, entry.sourceRevisionSha256, clips, includeDynamics)
    }

    /** No validation or holdout descriptors can enter fitting through this seam. */
    fun fitCalibration(model: LabLatentFactorModel,
        assignments: List<LabAcousticCorpusAssignment>,
        evidence: Map<String, LabAcousticRecordingEvidence>, includeDynamics: Boolean = false): LabAcousticFactorProjection? {
        verify(assignments)
        val calibration = assignments.filter { it.split == LabSplit.CALIBRATION }
            .associateBy { it.entry.recordingId }
        require(evidence.all { (id, row) ->
            val entry = calibration[id]?.entry
            entry != null && id == row.recordingId && row.sourceRevisionSha256 == entry.sourceRevisionSha256 &&
                row.clipSha256 == entry.clipSha256 && row.submittedClips == entry.clipSha256.size &&
                row.usableClips in 2..row.submittedClips
        })
        require(evidence.keys.all { it in model.itemFactors })
        return if (includeDynamics) LabAcousticFactorProjection.fitV2(model, evidence.mapValues { requireNotNull(it.value.dynamics) })
        else LabAcousticFactorProjection.fit(model, evidence.mapValues { it.value.descriptor })
    }
}
