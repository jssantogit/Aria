package com.music.aria.data.listening

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LabPersonalContentLearnerTest {
    private val cutoff = SyntheticListeningScenario.END
    private val day = SyntheticListeningScenario.DAY
    private fun row(id: String, group: String = "a", coverage: MusicSemanticCoverage = MusicSemanticCoverage.COMPLETE) =
        MusicSemanticEvidence(id, mapOf(
            MusicSemanticField.GENRE to MusicSemanticLabels(setOf("genre-$group"), coverage),
            MusicSemanticField.STYLE to MusicSemanticLabels(setOf("style-$group"), coverage),
        ), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN))
    private fun rating(id: String, daysAgo: Long, value: Double?) =
        LabRatingAction(id, cutoff - daysAgo * day, value)
    private fun event(id: String, at: Long, outcome: LabOutcome) =
        LabObservation(id, at, at + 180_000L, true, outcome)

    @Test fun learnsFromOneListenerAndAbstainsOnUnknownOrUncorroboratedMetadata() = runTest {
        val metadata = listOf(row("a"), row("b"), row("new"), row("other", "b"),
            row("partial", coverage = MusicSemanticCoverage.PARTIAL),
            MusicSemanticEvidence("unknown", emptyMap(), MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN)))
            .associateBy { it.recordingId }
        val learner = LabPersonalContentLearner()
        val ratings = listOf(rating("a", 10, 5.0), rating("b", 9, 5.0))
        val result = learner.predict(cutoff, emptyList(), ratings, metadata)
        assertEquals(setOf("new"), result.keys)
        assertEquals(2.0 / 3.0, result.getValue("new").affinity, 1e-12)
        assertEquals(2, result.getValue("new").olderSupport)
        assertNull(result.getValue("new").recentAffinity)
        assertEquals(result, learner.predict(cutoff, emptyList(), ratings, metadata.entries.reversed().associate { it.toPair() }))
        assertTrue(learner.predict(cutoff, emptyList(), emptyList(), metadata).isEmpty())
        assertTrue(learner.predict(cutoff, emptyList(), ratings.take(1), metadata).isEmpty())
    }

    @Test fun recentTasteShiftAndLatestRatingClearDoNotResurrectOldPreference() = runTest {
        val metadata = listOf("a", "b", "c", "d", "new").associateWith { row(it) }
        val learner = LabPersonalContentLearner()
        val history = listOf(rating("a", 10, 5.0), rating("b", 9, 5.0),
            rating("c", 3, 1.0), rating("d", 2, 1.0))
        val changed = learner.predict(cutoff, emptyList(), history, metadata).getValue("new")
        assertTrue(requireNotNull(changed.olderAffinity) > 0.0)
        assertTrue(requireNotNull(changed.recentAffinity) < 0.0)
        assertTrue(changed.affinity < 0.0)
        val cleared = history + rating("a", 1, null)
        val result = learner.predict(cutoff, emptyList(), cleared, metadata).getValue("new")
        assertNull(result.olderAffinity)
        assertEquals(2, result.recentSupport)
        assertTrue(result.affinity < 0.0)
    }

    @Test fun interruptionAndSingleCompletionAreNotSeedsAndCurrentStarsOverrideBehavior() = runTest {
        val metadata = listOf("a", "b", "new").associateWith { row(it) }
        val learner = LabPersonalContentLearner()
        val at = cutoff - 2 * day
        val events = listOf(event("a", at, LabOutcome.COMPLETED), event("a", at + 200_000, LabOutcome.INTERRUPTED),
            event("b", at + 400_000, LabOutcome.COMPLETED), event("b", at + 600_000, LabOutcome.COMPLETED))
        assertTrue(learner.predict(cutoff, events, emptyList(), metadata).isEmpty())
        val positive = events + event("a", at + 800_000, LabOutcome.COMPLETED)
        assertTrue(learner.predict(cutoff, positive, emptyList(), metadata).getValue("new").affinity > 0.0)
        val negative = listOf(rating("a", 1, 1.0), rating("b", 1, 1.0))
        assertTrue(learner.predict(cutoff, positive, negative, metadata).getValue("new").affinity < 0.0)
        try {
            learner.predict(cutoff, positive + event("a", cutoff, LabOutcome.COMPLETED), emptyList(), metadata)
            fail("Future observation accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun potentialSupportAgreesWithExhaustiveLabelCoveragePatterns() {
        val fields = MusicSemanticField.values()
        val unknown = MusicSemanticLabels(emptySet(), MusicSemanticCoverage.UNKNOWN)
        val partial = MusicSemanticLabels(setOf("shared"), MusicSemanticCoverage.PARTIAL)
        val empty = MusicSemanticLabels(emptySet(), MusicSemanticCoverage.COMPLETE)
        val complete = MusicSemanticLabels(setOf("shared"), MusicSemanticCoverage.COMPLETE)
        val states = listOf(unknown, partial, empty, complete)
        val patterns = states.flatMap { genre -> states.flatMap { style -> states.map { mood ->
            fields.zip(listOf(genre, style, mood)).toMap()
        } } }
        val tempo = MusicSemanticTempo(setOf(120.0), MusicSemanticCoverage.COMPLETE)
        val candidate = MusicSemanticEvidence("candidate", fields.associateWith { complete }, tempo)
        val a = LabPersonalEvidenceSeed("a", 1.0, 1.0, true)
        val b = LabPersonalEvidenceSeed("b", 1.0, 1.0, true)
        val contextA = a.copy(weight = 0.25, explicit = false)
        val contextB = b.copy(weight = 0.25, explicit = false)
        var supported = 0
        for (left in patterns) for (right in patterns) {
            val metadata = mapOf(
                "a" to MusicSemanticEvidence("a", left, tempo),
                "b" to MusicSemanticEvidence("b", right, tempo),
            )
            val profile = LabPersonalContentProfile(listOf(a, b), emptyList(), metadata)
            assertEquals(profile.predict(candidate) != null, profile.hasPotentialSupport)
            if (profile.hasPotentialSupport) supported++
            val split = LabPersonalContentProfile(listOf(a), listOf(b), metadata)
            assertFalse(split.hasPotentialSupport)
            assertNull(split.predict(candidate))
            val context = LabPersonalContentProfile(emptyList(), emptyList(), metadata, listOf(contextA, contextB))
            assertEquals(context.predict(candidate) != null, context.hasPotentialSupport)
        }
        assertEquals(64 * 64, patterns.size * patterns.size)
        // Nine patterns with exactly two complete fields plus one with all three.
        assertEquals(100, supported)
    }

    @Test fun learnerAndRoomSeedAdaptersUseTheNativeNonlinearStarScale() {
        val cutoff = SyntheticListeningScenario.END
        for (stars in listOf(1.0, 2.0, 3.0, 4.0, 4.5, 5.0)) {
            val at = cutoff - 20 * day
            val action = LabRatingAction("rated", at, stars)
            val sample = labFactorSamples(LabCollaborativeHistory("local", emptyList(), listOf(action)),
                setOf("rated"), cutoff).single()
            val expected = labNativeStarTarget(stars)
            assertEquals(expected, sample.target, 1e-12)
            val roomSeed = labPersonalWindowSeed("rated", cutoff, false, TasteWindowEvidence(0, 0, 0),
                MusicTasteDirectRating("rated", stars, at))
            if (expected == 0.0) assertNull(roomSeed)
            else assertEquals(expected, requireNotNull(roomSeed).target, 1e-12)
        }
    }

    @Test fun boundedDistinctSeedsKeepDeterministicSupport() = runTest {
        val metadata = (0 until 140).associate { "s$it" to row("s$it") } + ("new" to row("new"))
        val ratings = (0 until 140).map { LabRatingAction("s$it", cutoff - day + it, 5.0) }
        val result = LabPersonalContentLearner().predict(cutoff, emptyList(), ratings, metadata)
        assertEquals(128, result.getValue("new").recentSupport)
        assertTrue(result.values.all { it.recentSupport <= 128 })
        assertEquals(128.0 / 129.0, result.getValue("new").affinity, 1e-12)
    }

    @Test fun multipleTracksFromOneArtistCountAsOneIndependentTasteSource() {
        val seeds = listOf(
            LabPersonalEvidenceSeed("artist-a-1", 1.0, 1.0, true),
            LabPersonalEvidenceSeed("artist-a-2", 1.0, 1.0, true),
            LabPersonalEvidenceSeed("artist-b-1", -1.0, 1.0, true),
        )
        val metadata = seeds.associate { it.recordingId to row(it.recordingId) }
        val artistIds = mapOf(
            "artist-a-1" to "artist-a",
            "artist-a-2" to "artist-a",
            "artist-b-1" to "artist-b",
        )
        val candidate = row("candidate")
        val sameArtistSeeds = seeds.take(2)
        val sameArtistIds = sameArtistSeeds.mapTo(hashSetOf()) { it.recordingId }
        val oneArtist = LabPersonalContentProfile(
            sameArtistSeeds, emptyList(), metadata.filterKeys { it in sameArtistIds },
            artistIds = artistIds.filterKeys { it in sameArtistIds },
        )
        assertFalse(oneArtist.hasPotentialSupport)
        assertNull(oneArtist.predict(candidate))

        val independent = LabPersonalContentProfile(seeds, emptyList(), metadata, artistIds = artistIds)
        val prediction = requireNotNull(independent.predict(candidate))
        assertEquals(2, prediction.olderSupport)
        assertEquals(0.0, prediction.affinity, 1e-12)

        // Without canonical artist identity, the duplicate positive recordings
        // would count as two sources and outweigh the single negative artist.
        val ungrouped = requireNotNull(LabPersonalContentProfile(seeds, emptyList(), metadata).predict(candidate))
        assertEquals(3, ungrouped.olderSupport)
        assertEquals(0.25, ungrouped.affinity, 1e-12)

        val extraSameArtist = seeds + LabPersonalEvidenceSeed("artist-a-3", 1.0, 1.0, true)
        val expandedMetadata = metadata + ("artist-a-3" to row("artist-a-3"))
        val expandedArtistIds = artistIds + ("artist-a-3" to "artist-a")
        val expanded = requireNotNull(LabPersonalContentProfile(
            extraSameArtist, emptyList(), expandedMetadata, artistIds = expandedArtistIds,
        ).predict(candidate))
        assertEquals(2, expanded.olderSupport)
        assertEquals(prediction.affinity, expanded.affinity, 1e-12)
    }

    @Test fun learnerUsesDistinctArtistsRatherThanDuplicateRecordingsAsIndependentVotes() = runTest {
        val metadata = listOf("a1", "a2", "b1", "candidate").associateWith { row(it) }
        val ratings = listOf(rating("a1", 10, 5.0), rating("a2", 9, 5.0), rating("b1", 8, 1.0))
        val learner = LabPersonalContentLearner()
        val grouped = learner.predict(cutoff, emptyList(), ratings, metadata,
            mapOf("a1" to "artist-a", "a2" to "artist-a", "b1" to "artist-b"))
        val positive = labNativeStarTarget(5.0)
        val negative = labNativeStarTarget(1.0)
        assertEquals(2, grouped.getValue("candidate").olderSupport)
        // Native 1-star preference is -42.6667/55, not a symmetric -1.
        assertEquals((positive + negative) / 3.0, grouped.getValue("candidate").affinity, 1e-12)
        val ungrouped = learner.predict(cutoff, emptyList(), ratings, metadata)
        assertEquals(3, ungrouped.getValue("candidate").olderSupport)
        assertTrue(ungrouped.getValue("candidate").affinity > grouped.getValue("candidate").affinity)
        val incomplete = learner.predict(cutoff, emptyList(), ratings, metadata,
            mapOf("a1" to "artist-a"))
        assertTrue(incomplete.isEmpty())
    }

    @Test fun saturatedLearnerWindowSelectsIndependentArtistsBeforeTheRecordingCap() = runTest {
        val positive = (0 until 160).map { "a-positive-${it.toString().padStart(3, '0')}" }
        val negative = listOf("z-negative-b", "z-negative-c")
        val candidate = "zz-candidate"
        val ids = positive + negative + candidate
        val metadata = ids.associateWith { row(it) }
        val ratings = positive.map { rating(it, 10, 5.0) } +
            negative.map { rating(it, 10, 1.0) }
        val artistIds = positive.associateWith { "artist-a" } +
            mapOf("z-negative-b" to "artist-b", "z-negative-c" to "artist-c", candidate to "artist-new")
        val learner = LabPersonalContentLearner()
        val raw = learner.predict(cutoff, emptyList(), ratings, metadata)
        val balanced = learner.predict(cutoff, emptyList(), ratings, metadata, artistIds)
        assertEquals(128, raw.getValue(candidate).olderSupport)
        assertTrue(raw.getValue(candidate).affinity > 0.99)
        val positive = labNativeStarTarget(5.0)
        val negative = labNativeStarTarget(1.0)
        assertEquals(3, balanced.getValue(candidate).olderSupport)
        assertEquals((positive + 2.0 * negative) / 4.0,
            balanced.getValue(candidate).affinity, 1e-12)
    }

    @Test(expected = IllegalArgumentException::class)
    fun explicitEmptyArtistMapCannotTreatEachRecordingAsAnIndependentArtist() {
        val seeds = listOf(
            LabPersonalEvidenceSeed("a", 1.0, 1.0, true),
            LabPersonalEvidenceSeed("b", -1.0, 1.0, true),
        )
        val metadata = seeds.associate { it.recordingId to row(it.recordingId) }
        LabPersonalContentProfile(seeds, emptyList(), metadata, artistIds = emptyMap())
    }

    @Test fun neutralNetArtistDoesNotCountAsDirectionalCorroboration() {
        val seeds = listOf(
            LabPersonalEvidenceSeed("a-positive", 1.0, 1.0, true),
            LabPersonalEvidenceSeed("b-positive", 1.0, 1.0, true),
            LabPersonalEvidenceSeed("b-negative", -1.0, 1.0, true),
        )
        val metadata = seeds.associate { it.recordingId to row(it.recordingId) }
        val artistIds = mapOf(
            "a-positive" to "artist-a",
            "b-positive" to "artist-b",
            "b-negative" to "artist-b",
        )
        val candidate = row("candidate")
        val profile = LabPersonalContentProfile(seeds, emptyList(), metadata, artistIds = artistIds)
        assertTrue(profile.hasPotentialSupport)
        assertNull(profile.predict(candidate))

        val expandedSeeds = seeds + LabPersonalEvidenceSeed("c-positive", 1.0, 1.0, true)
        val expandedMetadata = metadata + ("c-positive" to row("c-positive"))
        val expandedArtists = artistIds + ("c-positive" to "artist-c")
        val expanded = requireNotNull(LabPersonalContentProfile(
            expandedSeeds, emptyList(), expandedMetadata, artistIds = expandedArtists,
        ).predict(candidate))
        assertEquals(2, expanded.olderSupport)
        assertEquals(2.0 / 3.0, expanded.affinity, 1e-12)
    }

    @Test fun saturatedLearnerRetainsMixedFeedbackFromTheSameArtist() = runTest {
        val positive = (0 until 160).map { "a-positive-${it.toString().padStart(3, '0')}" }
        val negative = (0 until 160).map { "z-negative-${it.toString().padStart(3, '0')}" }
        val candidate = "zz-candidate"
        val ids = positive + negative + listOf("b-positive", "c-positive", candidate)
        val metadata = ids.associateWith { row(it) }
        val ratings = positive.map { rating(it, 10, 5.0) } +
            negative.map { rating(it, 10, 1.0) } +
            listOf(rating("b-positive", 10, 5.0), rating("c-positive", 10, 5.0))
        val artistIds = positive.associateWith { "artist-a" } +
            negative.associateWith { "artist-a" } +
            mapOf("b-positive" to "artist-b", "c-positive" to "artist-c", candidate to "artist-new")
        val learner = LabPersonalContentLearner()
        val raw = learner.predict(cutoff, emptyList(), ratings, metadata)
        val balanced = learner.predict(cutoff, emptyList(), ratings, metadata, artistIds)
        assertTrue(raw.getValue(candidate).affinity > 0.99)
        val positive = labNativeStarTarget(5.0)
        val negative = labNativeStarTarget(1.0)
        val artistAMean = (2.0 * positive + 2.0 * negative) / 4.0
        assertEquals(3, balanced.getValue(candidate).olderSupport)
        assertEquals((artistAMean + 2.0 * positive) / 4.0,
            balanced.getValue(candidate).affinity, 1e-12)
    }
}
