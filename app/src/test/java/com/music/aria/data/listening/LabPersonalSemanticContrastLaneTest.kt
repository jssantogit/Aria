package com.music.aria.data.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A separate diagnostic lane for unheard, unrated items with no directional
 * taste signal. "No preference evidence" alone is never semantic contrast.
 *
 * SUPPORTED means only that complete catalog labels contrast with observations
 * from at least two canonical artists. It is not a positive preference, a
 * relevance estimate, an acoustic novelty claim, or a production ranking.
 */
internal enum class LabPersonalSemanticContrastStatus { SUPPORTED, FAMILIAR, UNKNOWN }

internal data class LabPersonalSemanticContrastResult(
    val recordingId: String,
    val status: LabPersonalSemanticContrastStatus,
    val comparableArtistGroups: Int,
    val similarArtistGroups: Int,
) {
    init {
        require(recordingId.isNotBlank())
        require(comparableArtistGroups >= 0 && similarArtistGroups in 0..comparableArtistGroups)
        require(status != LabPersonalSemanticContrastStatus.SUPPORTED ||
            (comparableArtistGroups >= 2 && similarArtistGroups == 0))
        require(status != LabPersonalSemanticContrastStatus.FAMILIAR || similarArtistGroups > 0)
        require(status != LabPersonalSemanticContrastStatus.UNKNOWN ||
            (comparableArtistGroups < 2 && similarArtistGroups == 0))
    }
}

/** Compatibility adapter for the original single-credit fixtures. */
internal fun labPersonalSemanticContrastResults(
    rows: List<LabPersonalDiscoveryCandidate>,
    semanticEvidence: Map<String, MusicSemanticEvidence>,
    canonicalArtistIds: Map<String, String>,
    primarySurfaceIds: Set<String> = emptySet(),
): List<LabPersonalSemanticContrastResult> =
    labPersonalSemanticContrastResultsByArtists(
        rows, semanticEvidence, canonicalArtistIds.mapValues { setOf(it.value) }, primarySurfaceIds,
    )

/**
 * Evaluate only unheard, unrated and directionally neutral candidates.
 * Multi-artist credits remain a set. Observed recordings that share any credited
 * artist are one connected reference group, so one collaboration cannot create
 * multiple independent votes (including through a solo recording by one partner).
 */
internal fun labPersonalSemanticContrastResultsByArtists(
    rows: List<LabPersonalDiscoveryCandidate>,
    semanticEvidence: Map<String, MusicSemanticEvidence>,
    canonicalArtistIds: Map<String, Set<String>>,
    primarySurfaceIds: Set<String> = emptySet(),
): List<LabPersonalSemanticContrastResult> {
    val ids = rows.map { it.recordingId }
    require(ids.none { it.isBlank() } && ids.distinct().size == ids.size)
    require(rows.all {
        it.personalAdjustment.isFinite() &&
            (it.stars == null || (it.stars.isFinite() && it.stars in 1.0..5.0))
    })
    require(semanticEvidence.keys.all { it in ids })
    require(semanticEvidence.all { (id, evidence) -> id == evidence.recordingId })
    require(canonicalArtistIds.keys.all { it in ids })
    require(canonicalArtistIds.values.all { artists ->
        artists.isNotEmpty() && artists.none { it.isBlank() }
    })
    require(primarySurfaceIds.all { it in ids && it in canonicalArtistIds })
    val primaryArtistIds = primarySurfaceIds.flatMapTo(hashSetOf()) { canonicalArtistIds.getValue(it) }

    val observedRows = rows.filter {
        it.observed && it.recordingId in canonicalArtistIds && it.recordingId in semanticEvidence
    }

    // Connected components collapse overlapping artist credits into one independent
    // reference group. A multi-artist recording can therefore never count twice.
    val parent = mutableMapOf<String, String>()
    fun findRoot(artistId: String): String {
        var current = artistId
        while (parent.getValue(current) != current) current = parent.getValue(current)
        val root = current
        current = artistId
        while (parent.getValue(current) != current) {
            val next = parent.getValue(current)
            parent[current] = root
            current = next
        }
        return root
    }
    fun union(left: String, right: String) {
        val leftRoot = findRoot(left)
        val rightRoot = findRoot(right)
        if (leftRoot != rightRoot) {
            parent[maxOf(leftRoot, rightRoot)] = minOf(leftRoot, rightRoot)
        }
    }
    observedRows.forEach { row ->
        val artists = canonicalArtistIds.getValue(row.recordingId).sorted()
        artists.forEach { artistId ->
            if (artistId !in parent) parent[artistId] = artistId
        }
        artists.drop(1).forEach { artistId -> union(artists.first(), artistId) }
    }
    val referencesByGroup = observedRows.groupBy { row ->
        findRoot(canonicalArtistIds.getValue(row.recordingId).minOrNull()!!)
    }

    return rows.mapNotNull { row ->
        if (row.observed || row.stars != null || row.personalAdjustment != 0.0 ||
            row.recordingId in primarySurfaceIds) return@mapNotNull null

        val candidateArtistIds = canonicalArtistIds[row.recordingId]
            ?: return@mapNotNull LabPersonalSemanticContrastResult(
                row.recordingId, LabPersonalSemanticContrastStatus.UNKNOWN, 0, 0,
            )
        if (candidateArtistIds.any { it in primaryArtistIds }) return@mapNotNull null

        val candidate = semanticEvidence[row.recordingId]
        val comparableArtistGroups = linkedSetOf<String>()
        val similarArtistGroups = linkedSetOf<String>()
        if (candidate != null && completeFieldCount(candidate) >= 2) {
            for ((artistGroup, artistRows) in referencesByGroup) {
                for (reference in artistRows) {
                    val observed = semanticEvidence.getValue(reference.recordingId)
                    if (comparableFieldCount(candidate, observed) < 2) continue
                    comparableArtistGroups.add(artistGroup)
                    if (semanticSimilarity(candidate, observed) != null) {
                        similarArtistGroups.add(artistGroup)
                    }
                }
            }
        }

        val status = when {
            similarArtistGroups.isNotEmpty() -> LabPersonalSemanticContrastStatus.FAMILIAR
            comparableArtistGroups.size >= 2 -> LabPersonalSemanticContrastStatus.SUPPORTED
            else -> LabPersonalSemanticContrastStatus.UNKNOWN
        }
        LabPersonalSemanticContrastResult(
            row.recordingId, status, comparableArtistGroups.size, similarArtistGroups.size,
        )
    }
}

/** Return supported contrast candidates without reordering or duplicating artists. */
internal fun labPersonalSemanticContrastLane(
    rows: List<LabPersonalDiscoveryCandidate>,
    semanticEvidence: Map<String, MusicSemanticEvidence>,
    canonicalArtistIds: Map<String, String>,
    primarySurfaceIds: Set<String> = emptySet(),
): List<String> =
    labPersonalSemanticContrastLaneByArtists(
        rows, semanticEvidence, canonicalArtistIds.mapValues { setOf(it.value) }, primarySurfaceIds,
    )

internal fun labPersonalSemanticContrastLaneByArtists(
    rows: List<LabPersonalDiscoveryCandidate>,
    semanticEvidence: Map<String, MusicSemanticEvidence>,
    canonicalArtistIds: Map<String, Set<String>>,
    primarySurfaceIds: Set<String> = emptySet(),
): List<String> {
    val occupiedArtists = primarySurfaceIds.flatMapTo(hashSetOf()) { canonicalArtistIds.getValue(it) }
    return labPersonalSemanticContrastResultsByArtists(
        rows, semanticEvidence, canonicalArtistIds, primarySurfaceIds,
    ).asSequence()
        .filter { it.status == LabPersonalSemanticContrastStatus.SUPPORTED }
        .mapNotNull { result ->
            val artistIds = canonicalArtistIds[result.recordingId] ?: return@mapNotNull null
            if (artistIds.any { it in occupiedArtists }) {
                null
            } else {
                occupiedArtists.addAll(artistIds)
                result.recordingId
            }
        }
        .toList()
}

private fun completeFieldCount(evidence: MusicSemanticEvidence): Int =
    MusicSemanticField.values().count { field ->
        evidence.labels[field]?.let {
            it.coverage == MusicSemanticCoverage.COMPLETE && it.values.isNotEmpty()
        } == true
    }

private fun comparableFieldCount(a: MusicSemanticEvidence, b: MusicSemanticEvidence): Int =
    MusicSemanticField.values().count { field ->
        val left = a.labels[field]
        val right = b.labels[field]
        left != null && right != null &&
            left.coverage == MusicSemanticCoverage.COMPLETE &&
            right.coverage == MusicSemanticCoverage.COMPLETE &&
            left.values.isNotEmpty() && right.values.isNotEmpty()
    }

/** Match the existing content-profile rule: two complete channels must each overlap by >= 0.5. */
private fun semanticSimilarity(a: MusicSemanticEvidence, b: MusicSemanticEvidence): Double? {
    var matchingFields = 0
    var total = 0.0
    for (field in MusicSemanticField.values()) {
        val left = a.labels[field] ?: continue
        val right = b.labels[field] ?: continue
        if (left.coverage != MusicSemanticCoverage.COMPLETE ||
            right.coverage != MusicSemanticCoverage.COMPLETE ||
            left.values.isEmpty() || right.values.isEmpty()) continue
        val intersection = left.values.count { it in right.values }
        val union = left.values.size + right.values.size - intersection
        if (union == 0) continue
        val overlap = intersection.toDouble() / union
        if (overlap >= 0.5) {
            matchingFields++
            total += overlap
        }
    }
    return if (matchingFields < 2) null else total / matchingFields
}

class LabPersonalSemanticContrastLaneTest {
    private fun row(
        id: String,
        observed: Boolean = false,
        stars: Double? = null,
        adjustment: Double = 0.0,
    ) = LabPersonalDiscoveryCandidate(id, observed, stars, adjustment)

    private fun evidence(id: String, style: Int, partial: Boolean = false): MusicSemanticEvidence {
        val values = when (style) {
            0 -> listOf("pop", "dance-pop", "upbeat")
            1 -> listOf("ambient", "dark-ambient", "introspective")
            2 -> listOf("jazz", "jazz-fusion", "relaxed")
            else -> listOf("alternative-rock", "post-punk", "melancholic")
        }
        val fields = MusicSemanticField.values()
        val labels = fields.mapIndexed { index, field ->
            field to MusicSemanticLabels(
                setOf(values[index]),
                when {
                    partial && index > 0 -> MusicSemanticCoverage.PARTIAL
                    else -> MusicSemanticCoverage.COMPLETE
                },
            )
        }.toMap()
        return MusicSemanticEvidence(id, labels, MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
    }

    private fun evidenceWithLabels(
        id: String,
        genre: Set<String>,
        style: Set<String>,
        mood: Set<String>,
    ) = MusicSemanticEvidence(
        id,
        mapOf(
            MusicSemanticField.GENRE to MusicSemanticLabels(genre, MusicSemanticCoverage.COMPLETE),
            MusicSemanticField.STYLE to MusicSemanticLabels(style, MusicSemanticCoverage.COMPLETE),
            MusicSemanticField.MOOD to MusicSemanticLabels(mood, MusicSemanticCoverage.COMPLETE),
        ),
        MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN),
    )

    @Test fun familiarityRequiresTwoCompleteChannelsAtOrAboveJaccardHalf() {
        val rows = listOf(
            row("heard-a", observed = true),
            row("heard-b", observed = true),
            row("at-boundary"),
            row("below-boundary"),
            row("single-channel"),
        )
        val metadata = mapOf(
            "heard-a" to evidenceWithLabels(
                "heard-a", setOf("g1", "g2", "g3", "g4"),
                setOf("s1", "s2", "s3", "s4"), setOf("m1"),
            ),
            "heard-b" to evidenceWithLabels(
                "heard-b", setOf("x1", "x2"), setOf("y1", "y2"), setOf("z1"),
            ),
            "at-boundary" to evidenceWithLabels(
                "at-boundary", setOf("g1", "g2"), setOf("s1", "s2"), setOf("other-mood"),
            ),
            "below-boundary" to evidenceWithLabels(
                "below-boundary", setOf("g1", "gx"), setOf("s1", "sx"), setOf("other-mood"),
            ),
            "single-channel" to evidenceWithLabels(
                "single-channel", setOf("g1", "g2", "g3", "g4"),
                setOf("other-style"), setOf("other-mood"),
            ),
        )
        val artists = mapOf(
            "heard-a" to "artist-a", "heard-b" to "artist-b",
            "at-boundary" to "artist-c", "below-boundary" to "artist-d",
            "single-channel" to "artist-e",
        )
        val results = labPersonalSemanticContrastResults(rows, metadata, artists)
            .associateBy { it.recordingId }

        val boundary = results.getValue("at-boundary")
        assertEquals(LabPersonalSemanticContrastStatus.FAMILIAR, boundary.status)
        assertEquals(2, boundary.comparableArtistGroups)
        assertEquals(1, boundary.similarArtistGroups)

        val below = results.getValue("below-boundary")
        assertEquals(LabPersonalSemanticContrastStatus.SUPPORTED, below.status)
        assertEquals(2, below.comparableArtistGroups)
        assertEquals(0, below.similarArtistGroups)

        val single = results.getValue("single-channel")
        assertEquals(LabPersonalSemanticContrastStatus.SUPPORTED, single.status)
        assertEquals(2, single.comparableArtistGroups)
        assertEquals(0, single.similarArtistGroups)
    }

    @Test fun zeroAdjustmentNeedsIndependentCompleteSemanticContrast() {
        val rows = listOf(row("heard-a", observed = true), row("heard-b", observed = true),
            row("contrast"), row("familiar"), row("no-metadata"))
        val metadata = mapOf(
            "heard-a" to evidence("heard-a", 0),
            "heard-b" to evidence("heard-b", 0),
            "contrast" to evidence("contrast", 2),
            "familiar" to evidence("familiar", 0),
        )
        val artists = mapOf(
            "heard-a" to "artist-a", "heard-b" to "artist-b", "contrast" to "artist-c",
            "familiar" to "artist-d", "no-metadata" to "artist-e",
        )
        val results = labPersonalSemanticContrastResults(rows, metadata, artists).associateBy { it.recordingId }

        assertEquals(LabPersonalSemanticContrastStatus.SUPPORTED, results.getValue("contrast").status)
        assertEquals(2, results.getValue("contrast").comparableArtistGroups)
        assertEquals(0, results.getValue("contrast").similarArtistGroups)
        assertEquals(LabPersonalSemanticContrastStatus.FAMILIAR, results.getValue("familiar").status)
        assertEquals(2, results.getValue("familiar").similarArtistGroups)
        assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN, results.getValue("no-metadata").status)
        assertEquals(listOf("contrast"), labPersonalSemanticContrastLane(rows, metadata, artists))
    }

    @Test fun multipleRecordingsFromOneArtistCannotManufactureIndependentSupport() {
        val rows = listOf(row("heard-a1", observed = true), row("heard-a2", observed = true), row("contrast"))
        val metadata = mapOf(
            "heard-a1" to evidence("heard-a1", 0),
            "heard-a2" to evidence("heard-a2", 0),
            "contrast" to evidence("contrast", 2),
        )
        val artists = mapOf(
            "heard-a1" to "artist-a", "heard-a2" to "artist-a", "contrast" to "artist-c",
        )
        val result = labPersonalSemanticContrastResults(rows, metadata, artists).single()
        assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN, result.status)
        assertEquals(1, result.comparableArtistGroups)
        assertTrue(labPersonalSemanticContrastLane(rows, metadata, artists).isEmpty())
    }

    @Test fun missingCanonicalArtistIdentityDoesNotCountAsAnIndependentReference() {
        val rows = listOf(row("heard-a", observed = true), row("heard-b", observed = true), row("contrast"))
        val metadata = mapOf(
            "heard-a" to evidence("heard-a", 0),
            "heard-b" to evidence("heard-b", 0),
            "contrast" to evidence("contrast", 2),
        )
        val result = labPersonalSemanticContrastResults(rows, metadata,
            mapOf("heard-a" to "artist-a", "contrast" to "artist-c")).single()
        assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN, result.status)
        assertEquals(1, result.comparableArtistGroups)
    }

    @Test fun missingCandidateArtistIdentityAlsoAbstains() {
        val rows = listOf(row("heard-a", observed = true), row("heard-b", observed = true), row("contrast"))
        val metadata = mapOf(
            "heard-a" to evidence("heard-a", 0),
            "heard-b" to evidence("heard-b", 0),
            "contrast" to evidence("contrast", 2),
        )
        val artists = mapOf("heard-a" to "artist-a", "heard-b" to "artist-b")
        val result = labPersonalSemanticContrastResults(rows, metadata, artists).single()
        assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN, result.status)
        assertEquals(0, result.comparableArtistGroups)
        assertTrue(labPersonalSemanticContrastLane(rows, metadata, artists).isEmpty())
    }

    @Test fun oneSimilarObservedArtistVetoesContrastEvenWithOtherIndependentReferences() {
        val rows = listOf(row("heard-a", observed = true), row("heard-b", observed = true), row("contrast"))
        val metadata = mapOf(
            "heard-a" to evidence("heard-a", 0),
            "heard-b" to evidence("heard-b", 2),
            "contrast" to evidence("contrast", 2),
        )
        val artists = mapOf(
            "heard-a" to "artist-a", "heard-b" to "artist-b", "contrast" to "artist-c",
        )
        val result = labPersonalSemanticContrastResults(rows, metadata, artists).single()
        assertEquals(LabPersonalSemanticContrastStatus.FAMILIAR, result.status)
        assertEquals(2, result.comparableArtistGroups)
        assertEquals(1, result.similarArtistGroups)
        assertTrue(labPersonalSemanticContrastLane(rows, metadata, artists).isEmpty())
    }

    @Test fun partialMetadataAndInsufficientComparableChannelsRemainUnknown() {
        val rows = listOf(row("heard-a", observed = true), row("heard-b", observed = true),
            row("partial-candidate"))
        val metadata = mapOf(
            "heard-a" to evidence("heard-a", 0),
            "heard-b" to evidence("heard-b", 0),
            "partial-candidate" to evidence("partial-candidate", 2, partial = true),
        )
        val artists = mapOf(
            "heard-a" to "artist-a", "heard-b" to "artist-b", "partial-candidate" to "artist-c",
        )
        val result = labPersonalSemanticContrastResults(rows, metadata, artists).single()
        assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN, result.status)
        assertEquals(0, result.comparableArtistGroups)
        assertTrue(labPersonalSemanticContrastLane(rows, metadata, artists).isEmpty())
    }

    @Test fun primarySurfaceAndDirectionalOrExplicitEvidenceAreNeverDisplacedOrRelabeled() {
        val rows = listOf(
            row("heard-a", observed = true), row("heard-b", observed = true),
            row("contrast"), row("already-primary"), row("positive", adjustment = 1.0),
            row("negative", adjustment = -1.0), row("rated", stars = 4.0),
            row("heard", observed = true),
        )
        val metadata = rows.associate { it.recordingId to evidence(it.recordingId,
            if (it.recordingId == "heard-a" || it.recordingId == "heard-b" || it.recordingId == "heard") 0 else 2) }
        val artists = rows.associate { row -> row.recordingId to when (row.recordingId) {
            "heard-a" -> "artist-a"
            "heard-b" -> "artist-b"
            "already-primary" -> "artist-primary"
            else -> "artist-" + row.recordingId
        } }
        val primary = setOf("already-primary")
        val originalRows = rows.toList()
        val originalPrimary = primary.toSet()

        assertEquals(listOf("contrast"), labPersonalSemanticContrastLane(rows, metadata, artists, primary))
        assertEquals(originalRows, rows)
        assertEquals(originalPrimary, primary)
        assertFalse(labPersonalSemanticContrastLane(rows, metadata, artists, primary).contains("already-primary"))
    }

    @Test fun primaryArtistIsNotDuplicatedAndCandidateArtistsAreCappedToOne() {
        val rows = listOf(
            row("heard-a", observed = true), row("heard-b", observed = true),
            row("primary"), row("same-primary-artist"), row("candidate-first"), row("candidate-second"),
        )
        val metadata = rows.associate { it.recordingId to evidence(it.recordingId,
            if (it.recordingId == "heard-a" || it.recordingId == "heard-b") 0 else 2) }
        val artists = mapOf(
            "heard-a" to "artist-a", "heard-b" to "artist-b",
            "primary" to "artist-primary", "same-primary-artist" to "artist-primary",
            "candidate-first" to "artist-candidate", "candidate-second" to "artist-candidate",
        )
        val primary = setOf("primary")
        val results = labPersonalSemanticContrastResults(rows, metadata, artists, primary)

        assertEquals(listOf("candidate-first", "candidate-second"),
            results.map { it.recordingId })
        assertEquals(listOf("candidate-first"),
            labPersonalSemanticContrastLane(rows, metadata, artists, primary))
    }

    @Test fun contrastResultsPreserveCandidateOrder() {
        val rows = listOf(row("heard-a", observed = true), row("heard-b", observed = true),
            row("contrast-b"), row("contrast-a"))
        val metadata = rows.associate { it.recordingId to evidence(it.recordingId,
            if (it.recordingId == "heard-a" || it.recordingId == "heard-b") 0 else 2) }
        val artists = mapOf(
            "heard-a" to "artist-a", "heard-b" to "artist-b",
            "contrast-b" to "artist-b-candidate", "contrast-a" to "artist-a-candidate",
        )
        assertEquals(listOf("contrast-b", "contrast-a"),
            labPersonalSemanticContrastLane(rows, metadata, artists))
    }


    @Test fun observedCollaborationCreditsShareOneIndependentArtistGroup() {
        val rows = listOf(
            row("heard-a", observed = true),
            row("heard-collab", observed = true),
            row("contrast"),
        )
        val metadata = mapOf(
            "heard-a" to evidence("heard-a", 0),
            "heard-collab" to evidence("heard-collab", 1),
            "contrast" to evidence("contrast", 2),
        )
        val artists = mapOf(
            "heard-a" to setOf("artist-a"),
            "heard-collab" to setOf("artist-a", "artist-b"),
            "contrast" to setOf("artist-c"),
        )

        val result = labPersonalSemanticContrastResultsByArtists(rows, metadata, artists).single()
        assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN, result.status)
        assertEquals(1, result.comparableArtistGroups)

        val onlyCollaborationObserved = rows.map {
            it.copy(observed = it.recordingId == "heard-collab")
        }
        val collaborationOnlyResult = labPersonalSemanticContrastResultsByArtists(
            onlyCollaborationObserved, metadata, artists,
        ).single { it.recordingId == "contrast" }
        assertEquals(LabPersonalSemanticContrastStatus.UNKNOWN, collaborationOnlyResult.status)
        assertEquals(1, collaborationOnlyResult.comparableArtistGroups)
    }

    @Test fun candidateCollaborationReservesEveryArtistAndAnyPrimaryCreditVetoesIt() {
        val rows = listOf(
            row("heard-a", observed = true),
            row("heard-b", observed = true),
            row("primary"),
            row("collab-first"),
            row("collab-overlap"),
            row("collab-primary"),
            row("unique"),
        )
        val metadata = rows.associate { row ->
            row.recordingId to evidence(row.recordingId,
                if (row.observed) 0 else 2)
        }
        val artists = mapOf(
            "heard-a" to setOf("artist-a"),
            "heard-b" to setOf("artist-b"),
            "primary" to setOf("artist-primary"),
            "collab-first" to setOf("artist-x", "artist-y"),
            "collab-overlap" to setOf("artist-y", "artist-z"),
            "collab-primary" to setOf("artist-primary", "artist-new"),
            "unique" to setOf("artist-unique"),
        )
        val primary = setOf("primary")
        val results = labPersonalSemanticContrastResultsByArtists(rows, metadata, artists, primary)
            .associateBy { it.recordingId }

        assertEquals(LabPersonalSemanticContrastStatus.SUPPORTED, results.getValue("collab-first").status)
        assertEquals(LabPersonalSemanticContrastStatus.SUPPORTED, results.getValue("collab-overlap").status)
        assertEquals(LabPersonalSemanticContrastStatus.SUPPORTED, results.getValue("unique").status)
        assertFalse("collab-primary" in results)
        assertEquals(listOf("collab-first", "unique"),
            labPersonalSemanticContrastLaneByArtists(rows, metadata, artists, primary))
    }

    @Test fun duplicateIdentityAndInvalidEvidenceFailClosed() {
        val duplicate = listOf(row("same"), row("same"))
        try {
            labPersonalSemanticContrastResults(duplicate, emptyMap(), emptyMap())
            throw AssertionError("Duplicate recording identity was accepted")
        } catch (_: IllegalArgumentException) { }

        val invalid = listOf(row("bad", stars = Double.NaN))
        try {
            labPersonalSemanticContrastResults(invalid, emptyMap(), emptyMap())
            throw AssertionError("Non-finite rating was accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
