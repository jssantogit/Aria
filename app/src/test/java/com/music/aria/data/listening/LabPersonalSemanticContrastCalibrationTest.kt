package com.music.aria.data.listening

import org.junit.Assert.assertEquals
import org.junit.Test

/** Fixed synthetic calibration: latent style is evaluation-only, never passed to the lane. */
class LabPersonalSemanticContrastCalibrationTest {
    private data class Counts(
        val candidateCases: Int,
        val latentUnseeded: Int,
        val knownStyle: Int,
        val supported: Int,
        val familiar: Int,
        val unknown: Int,
        val truePositive: Int,
        val falsePositive: Int,
        val falseNegative: Int,
        val trueNegative: Int,
    )

    @Test fun semanticContrastRequiresEvidenceAcrossCleanSparseAdjacentRandomizedAndAbsentMetadata() {
        val tracks = (0 until 64).map { index ->
            val suffix = index.toString().padStart(3, '0')
            LabTrack("contrast-$suffix", "artist-$suffix", index / 16, "release-$suffix")
        }
        val observed = tracks.filterIndexed { index, track ->
            (track.style == 0 && index in 0..7) || (track.style == 1 && index in 16..23)
        }
        val candidates = tracks.filterIndexed { index, track ->
            (track.style == 0 && index in 8..9) ||
                (track.style == 1 && index in 24..25) ||
                (track.style == 2 && index in 32..35) ||
                (track.style == 3 && index in 48..51)
        }
        assertEquals(16, observed.size)
        assertEquals(12, candidates.size)

        val rows = observed.map { LabPersonalDiscoveryCandidate(it.recordingId, true, null, 0.0) } +
            candidates.map { LabPersonalDiscoveryCandidate(it.recordingId, false, null, 0.0) }
        val rowIds = rows.mapTo(hashSetOf()) { it.recordingId }
        val canonicalArtistIds = (observed + candidates).associate { it.recordingId to it.artistId }
        val styleById = tracks.associate { it.recordingId to it.style }
        val primarySurfaceIds = setOf("contrast-032")

        val expected = mapOf(
            LabMetadataCondition.CLEAN to Counts(1100, 700, 400, 700, 400, 0, 700, 0, 0, 400),
            LabMetadataCondition.SPARSE to Counts(1100, 700, 400, 204, 95, 801, 195, 9, 505, 391),
            LabMetadataCondition.NOISY to Counts(1100, 700, 400, 410, 511, 179, 385, 25, 315, 375),
            LabMetadataCondition.RANDOMIZED_NOISY to Counts(1100, 700, 400, 352, 569, 179, 287, 65, 413, 335),
            LabMetadataCondition.ABSENT to Counts(1100, 700, 400, 0, 0, 1100, 0, 0, 700, 400),
        )

        for (condition in LabMetadataCondition.values()) {
            var candidateCases = 0
            var latentUnseeded = 0
            var knownStyle = 0
            var supported = 0
            var familiar = 0
            var unknown = 0
            var truePositive = 0
            var falsePositive = 0
            var falseNegative = 0
            var trueNegative = 0

            repeat(100) { ordinal ->
                val seed = 2_026_120_300L + ordinal
                val metadata = labCatalogMetadata(tracks, seed, condition).filterKeys { it in rowIds }
                val results = labPersonalSemanticContrastResults(
                    rows, metadata, canonicalArtistIds, primarySurfaceIds,
                )
                assertEquals(11, results.size)
                candidateCases += results.size

                for (result in results) {
                    val unseeded = styleById.getValue(result.recordingId) >= 2
                    if (unseeded) latentUnseeded++ else knownStyle++
                    when (result.status) {
                        LabPersonalSemanticContrastStatus.SUPPORTED -> {
                            supported++
                            if (unseeded) truePositive++ else falsePositive++
                        }
                        LabPersonalSemanticContrastStatus.FAMILIAR -> {
                            familiar++
                            if (unseeded) falseNegative++ else trueNegative++
                        }
                        LabPersonalSemanticContrastStatus.UNKNOWN -> {
                            unknown++
                            if (unseeded) falseNegative++ else trueNegative++
                        }
                    }
                }
            }

            val actual = Counts(candidateCases, latentUnseeded, knownStyle, supported, familiar,
                unknown, truePositive, falsePositive, falseNegative, trueNegative)
            assertEquals(condition.name, expected.getValue(condition), actual)
            println(listOf(
                "ARIA_PERSONAL_SEMANTIC_CONTRAST_V1", 1, condition.name,
                100, candidateCases, latentUnseeded, knownStyle,
                supported, familiar, unknown,
                truePositive, falsePositive, falseNegative, trueNegative,
            ).joinToString(","))
        }
    }

    @Test fun overlappingTaxonomyUsesCleanSemanticOracle() {
        val tracks = (0 until 64).map { index ->
            val suffix = index.toString().padStart(3, '0')
            LabTrack("contrast-$suffix", "artist-$suffix", index / 16, "release-$suffix")
        }
        val observed = tracks.filterIndexed { index, track ->
            (track.style == 0 && index in 0..7) || (track.style == 1 && index in 16..23)
        }
        val candidates = tracks.filterIndexed { index, track ->
            (track.style == 0 && index in 8..9) ||
                (track.style == 1 && index in 24..25) ||
                (track.style == 2 && index in 32..35) ||
                (track.style == 3 && index in 48..51)
        }
        val rows = observed.map { LabPersonalDiscoveryCandidate(it.recordingId, true, null, 0.0) } +
            candidates.map { LabPersonalDiscoveryCandidate(it.recordingId, false, null, 0.0) }
        val rowIds = rows.mapTo(hashSetOf()) { it.recordingId }
        val canonicalArtistIds = (observed + candidates).associate { it.recordingId to it.artistId }
        val primarySurfaceIds = setOf("contrast-032")
        val cleanMetadata = tracks.associate {
            it.recordingId to labOverlappingSemanticEvidence(it)
        }.filterKeys { it in rowIds }
        val cleanOracle = labPersonalSemanticContrastResults(
            rows, cleanMetadata, canonicalArtistIds, primarySurfaceIds,
        ).associateBy { it.recordingId }
        assertEquals(3, cleanOracle.values.count {
            it.status == LabPersonalSemanticContrastStatus.SUPPORTED
        })
        assertEquals(8, cleanOracle.values.count {
            it.status == LabPersonalSemanticContrastStatus.FAMILIAR
        })
        assertEquals(0, cleanOracle.values.count {
            it.status == LabPersonalSemanticContrastStatus.UNKNOWN
        })

        var candidateCases = 0
        var supported = 0
        var familiar = 0
        var unknown = 0
        var truePositive = 0
        var falsePositive = 0
        var falseNegative = 0
        var trueNegative = 0
        repeat(100) { ordinal ->
            val seed = 2_026_120_300L + ordinal
            val metadata = labCatalogMetadata(
                tracks, seed, LabMetadataCondition.RANDOMIZED_NOISY, overlappingTaxonomy = true,
            ).filterKeys { it in rowIds }
            val results = labPersonalSemanticContrastResults(
                rows, metadata, canonicalArtistIds, primarySurfaceIds,
            )
            assertEquals(11, results.size)
            candidateCases += results.size
            for (result in results) {
                val contrastive = cleanOracle.getValue(result.recordingId).status ==
                    LabPersonalSemanticContrastStatus.SUPPORTED
                when (result.status) {
                    LabPersonalSemanticContrastStatus.SUPPORTED -> {
                        supported++
                        if (contrastive) truePositive++ else falsePositive++
                    }
                    LabPersonalSemanticContrastStatus.FAMILIAR -> {
                        familiar++
                        if (contrastive) falseNegative++ else trueNegative++
                    }
                    LabPersonalSemanticContrastStatus.UNKNOWN -> {
                        unknown++
                        if (contrastive) falseNegative++ else trueNegative++
                    }
                }
            }
        }
        assertEquals(1_100, candidateCases)
        assertEquals(204, supported)
        assertEquals(717, familiar)
        assertEquals(179, unknown)
        assertEquals(96, truePositive)
        assertEquals(108, falsePositive)
        assertEquals(204, falseNegative)
        assertEquals(692, trueNegative)
        println(listOf(
            "ARIA_PERSONAL_SEMANTIC_OVERLAP_V1", 1, "BRIDGED_DARKWAVE_RANDOMIZED_NOISY",
            100, candidateCases, 300, 800, supported, familiar, unknown,
            truePositive, falsePositive, falseNegative, trueNegative,
        ).joinToString(","))
    }

}
