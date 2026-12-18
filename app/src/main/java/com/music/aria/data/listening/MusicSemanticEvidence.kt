package com.music.aria.data.listening

import com.music.aria.data.catalog.CanonicalAvailableRecordingTags
import com.music.aria.data.catalog.CanonicalLibraryAvailabilityReader
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** V0: reported metadata, not measured acoustic features or learned embeddings. */
internal enum class MusicSemanticField { GENRE, STYLE, MOOD }
internal enum class MusicSemanticCoverage { UNKNOWN, PARTIAL, COMPLETE }

internal data class MusicSemanticLabels(
    val values: Set<String>,
    val coverage: MusicSemanticCoverage,
)

internal data class MusicSemanticTempo(
    val reportedBpms: Set<Double>,
    val coverage: MusicSemanticCoverage,
)

internal data class MusicSemanticEvidence(
    val recordingId: String,
    val labels: Map<MusicSemanticField, MusicSemanticLabels>,
    val tempo: MusicSemanticTempo,
)

/**
 * Reuse the canonical availability projection and its account revocation check.
 * No asset paths, account keys, URIs or composer names cross into the model.
 * Scope is a transient read, never a cached Recording-wide truth. Reading all
 * requested IDs in one invocation preserves the repository's scope-change guard.
 */
internal interface MusicSemanticReadScope {
    fun isCurrent(): Boolean
    suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence>
}

internal class MusicSemanticEvidenceReader(private val availability: CanonicalLibraryAvailabilityReader) {
    fun openReadScope(conservativeCopies: Boolean = false): MusicSemanticReadScope? {
        val scope = (if (conservativeCopies) availability.openConservativeTagReadScope()
            else availability.openTagReadScope()) ?: return null
        return object : MusicSemanticReadScope {
            override fun isCurrent() = scope.isCurrent()
            override suspend fun read(recordingIds: List<String>) =
                readProjected(recordingIds, scope::read)
        }
    }

    suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence> =
        readProjected(recordingIds, availability::availableRecordingTags)

    private suspend fun readProjected(
        recordingIds: List<String>,
        readRows: suspend (List<String>) -> List<CanonicalAvailableRecordingTags>,
    ): Map<String, MusicSemanticEvidence> {
        require(recordingIds.none { it.isBlank() })
        val ids = recordingIds.distinct()
        if (ids.isEmpty()) return emptyMap()
        val rows = readRows(ids)
        currentCoroutineContext().ensureActive()
        require(rows.map { it.recordingId }.distinct().size == rows.size)
        val byId = rows.associateBy { it.recordingId }
        require(byId.keys.all { it in ids })
        return ids.associateWith { id -> project(byId[id] ?: CanonicalAvailableRecordingTags(id)) }
    }

    private fun project(row: CanonicalAvailableRecordingTags) = MusicSemanticEvidence(
        row.recordingId,
        mapOf(
            MusicSemanticField.GENRE to labels(row.genres, row.genreEvidenceUnknown),
            MusicSemanticField.STYLE to labels(row.styles, row.styleEvidenceUnknown),
            MusicSemanticField.MOOD to labels(row.moods, row.moodEvidenceUnknown),
        ),
        tempo(row.bpms, row.bpmEvidenceUnknown),
    )

    private fun labels(values: List<String>, unknown: Boolean): MusicSemanticLabels {
        // Conservative lexical normalization only, no speculative taxonomy aliases.
        if (values.size > 128 || values.any { it.isBlank() || it.length > 128 })
            return MusicSemanticLabels(emptySet(), MusicSemanticCoverage.UNKNOWN)
        val normalized = values.mapTo(sortedSetOf()) { it.trim().lowercase(Locale.ROOT) }
        return MusicSemanticLabels(normalized, coverage(normalized.isNotEmpty(), unknown))
    }

    private fun tempo(values: List<Double>, unknown: Boolean): MusicSemanticTempo {
        if (values.size > 16 || values.any { !it.isFinite() || it <= 0.0 || it > 999.0 })
            return MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN)
        val bpms = values.toSortedSet()
        return MusicSemanticTempo(bpms, coverage(bpms.isNotEmpty(), unknown))
    }

    private fun coverage(hasValues: Boolean, unknown: Boolean) = when {
        !unknown -> MusicSemanticCoverage.COMPLETE
        hasValues -> MusicSemanticCoverage.PARTIAL
        else -> MusicSemanticCoverage.UNKNOWN
    }
}

internal data class MusicLabelSimilarity(
    val shared: Set<String>,
    /** Null if the observed tags cannot support a comparison. */
    val overlap: Double?,
    val complete: Boolean,
)

internal data class MusicSemanticSimilarity(
    val fields: Map<MusicSemanticField, MusicLabelSimilarity>,
    /** A single reported tempo per side; conflicts abstain. Not a beat match claim. */
    val tempoSimilarity: Double?,
)

/** Keep channels independent. Unknown or empty metadata is not musical dissimilarity. */
internal fun MusicSemanticEvidence.compareTo(other: MusicSemanticEvidence): MusicSemanticSimilarity {
    val fields = MusicSemanticField.values().associateWith { field ->
        val a = labels[field] ?: MusicSemanticLabels(emptySet(), MusicSemanticCoverage.UNKNOWN)
        val b = other.labels[field] ?: MusicSemanticLabels(emptySet(), MusicSemanticCoverage.UNKNOWN)
        val shared = a.values.intersect(b.values)
        val complete = a.coverage == MusicSemanticCoverage.COMPLETE && b.coverage == MusicSemanticCoverage.COMPLETE
        val score = when {
            a.values.isEmpty() || b.values.isEmpty() -> null
            !complete && shared.isEmpty() -> null
            else -> shared.size.toDouble() / (a.values + b.values).size
        }
        MusicLabelSimilarity(shared, score, complete)
    }
    val a = tempo.reportedBpms.singleOrNull()
    val b = other.tempo.reportedBpms.singleOrNull()
    val tempoScore = if (a != null && b != null &&
        tempo.coverage == MusicSemanticCoverage.COMPLETE &&
        other.tempo.coverage == MusicSemanticCoverage.COMPLETE) {
        minOf(a, b) / maxOf(a, b)
    } else null
    return MusicSemanticSimilarity(fields, tempoScore)
}
