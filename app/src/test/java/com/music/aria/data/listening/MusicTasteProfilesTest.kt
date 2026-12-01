package com.music.aria.data.listening

import org.junit.Assert.*
import org.junit.Test

class MusicTasteProfilesTest {
    private fun semantic(
        id: String,
        genre: String? = null,
        style: String? = null,
        mood: String? = null,
        coverage: MusicSemanticCoverage = MusicSemanticCoverage.COMPLETE,
        bpms: Set<Double> = emptySet(),
        bpmCoverage: MusicSemanticCoverage = MusicSemanticCoverage.UNKNOWN,
    ): MusicSemanticEvidence {
        fun values(value: String?): Set<String> = if (value == null) emptySet() else setOf(value)
        return MusicSemanticEvidence(
            recordingId = id,
            labels = mapOf(
                MusicSemanticField.GENRE to MusicSemanticLabels(
                    values(genre), if (genre == null) MusicSemanticCoverage.UNKNOWN else coverage,
                ),
                MusicSemanticField.STYLE to MusicSemanticLabels(
                    values(style), if (style == null) MusicSemanticCoverage.UNKNOWN else coverage,
                ),
                MusicSemanticField.MOOD to MusicSemanticLabels(
                    values(mood), if (mood == null) MusicSemanticCoverage.UNKNOWN else coverage,
                ),
            ),
            tempo = MusicSemanticTempo(bpms, bpmCoverage),
        )
    }

    private fun seed(
        id: String,
        genre: String,
        style: String,
        strength: Double = 1.0,
        horizon: MusicTasteHorizon = MusicTasteHorizon.LONG_TERM,
        source: MusicTasteSignalSource = MusicTasteSignalSource.EXPLICIT_RATING,
        confidence: Double = 1.0,
    ) = MusicTasteSeed(
        recordingId = id,
        evidence = semantic(id, genre, style),
        strength = strength,
        confidence = confidence,
        horizon = horizon,
        source = source,
    )

    @Test
    fun multipleInterestsNegativeTasteAndTemporalHorizonsRemainSeparate() {
        val seeds = listOf(
            seed("pop-1", "pop", "dance"),
            seed("pop-2", "pop", "dance"),
            seed("ambient-1", "ambient", "drone"),
            seed("ambient-2", "ambient", "drone"),
            seed("avoid-pop", "pop", "dance", strength = -1.0),
            seed("recent-ambient", "ambient", "drone", horizon = MusicTasteHorizon.RECENT,
                source = MusicTasteSignalSource.LISTENING_BEHAVIOR, confidence = 0.5),
        )
        val builder = MusicTasteProfileBuilder()
        val result = builder.build(seeds)
        assertEquals(4, result.profiles.size)
        assertEquals(0, result.seedsWithoutSemanticEvidence)
        assertEquals(0, result.seedsBeyondProfileLimit)
        assertEquals(2, result.profiles.count {
            it.horizon == MusicTasteHorizon.LONG_TERM && it.polarity == MusicTastePolarity.POSITIVE
        })
        assertEquals(1, result.profiles.count {
            it.horizon == MusicTasteHorizon.LONG_TERM && it.polarity == MusicTastePolarity.NEGATIVE
        })
        assertEquals(1, result.profiles.count {
            it.horizon == MusicTasteHorizon.RECENT && it.polarity == MusicTastePolarity.POSITIVE
        })
        val pop = builder.match(semantic("candidate-pop", "pop", "dance"), result.profiles)
        assertNotNull(pop.longTermPositive)
        assertNotNull(pop.longTermNegative)
        assertNull(pop.recentPositive)
        val ambient = builder.match(semantic("candidate-ambient", "ambient", "drone"), result.profiles)
        assertNotNull(ambient.longTermPositive)
        assertNotNull(ambient.recentPositive)
        assertNull(ambient.longTermNegative)
        val unknown = builder.match(semantic("candidate-unknown"), result.profiles)
        assertNull(unknown.longTermPositive)
        assertNull(unknown.longTermNegative)
        assertNull(unknown.recentPositive)
        assertNull(unknown.recentNegative)
    }

    @Test
    fun directRatingWinsOverBehaviorForTheSameRecordingAndHorizon() {
        val directDislike = seed("same", "jazz", "fusion", strength = -1.0)
        val behaviorLike = seed("same", "jazz", "fusion", strength = 1.0,
            source = MusicTasteSignalSource.LISTENING_BEHAVIOR, confidence = 0.8)
        val result = MusicTasteProfileBuilder().build(listOf(behaviorLike, directDislike))
        assertEquals(1, result.duplicateSeedsCollapsed)
        assertEquals(1, result.profiles.size)
        assertEquals(MusicTastePolarity.NEGATIVE, result.profiles.single().polarity)
        assertEquals(1, result.profiles.single().explicitSeedCount)
        assertEquals(0, result.profiles.single().behaviorSeedCount)
    }

    @Test
    fun conflictingSignalsFromTheSameSourceAreRejectedInsteadOfArbitrarilyChosen() {
        val positive = seed("same", "jazz", "fusion", strength = 1.0)
        val negative = seed("same", "jazz", "fusion", strength = -1.0)
        try {
            MusicTasteProfileBuilder().build(listOf(positive, negative))
            fail("Conflicting explicit evidence must not be silently resolved")
        } catch (_: IllegalArgumentException) { }
    }

    @Test
    fun factoryPreservesExplicitStarsAndBehaviorAsDistinctSignals() {
        val evidence = semantic("recording", "pop", "dance")
        val policy = PersonalRankerPolicy()
        assertEquals(1.0, requireNotNull(MusicTasteSeedFactory.explicitRating(evidence, 5.0, policy)).strength, 0.0)
        assertEquals(policy.explicitPreference(1.0) / -policy.minimumExplicitScore,
            requireNotNull(MusicTasteSeedFactory.explicitRating(evidence, 1.0, policy)).strength, 1e-12)
        assertNull(MusicTasteSeedFactory.explicitRating(evidence, 3.0, policy))
        assertNull(MusicTasteSeedFactory.explicitRating(evidence, null, policy))
        val recent = MusicTasteSeedFactory.listeningBehavior(
            evidence, TasteWindowEvidence(4, 0, 0), MusicTasteHorizon.RECENT,
        )
        assertNotNull(recent)
        assertEquals(MusicTasteSignalSource.LISTENING_BEHAVIOR, recent?.source)
        assertEquals(MusicTasteHorizon.RECENT, recent?.horizon)
        assertTrue(requireNotNull(recent).strength > 0.0)
        assertNull(MusicTasteSeedFactory.listeningBehavior(
            evidence, TasteWindowEvidence(1, 0, 0), MusicTasteHorizon.RECENT,
        ))
        assertNull(MusicTasteSeedFactory.listeningBehavior(
            evidence, TasteWindowEvidence(2, 1, 2), MusicTasteHorizon.RECENT,
        ))
    }

    @Test
    fun unrelatedInterestsAreNotForcedIntoTheMaximumProfileCount() {
        val seeds = (0 until 5).map { index ->
            seed("isolated-$index", "genre-$index", "style-$index", strength = 1.0 - index * 0.1)
        }
        val result = MusicTasteProfileBuilder(maximumProfilesPerGroup = 2).build(seeds)
        assertEquals(2, result.profiles.size)
        assertEquals(3, result.seedsBeyondProfileLimit)
        assertEquals(2, result.profiles.sumOf { it.supportCount })
    }

    @Test
    fun incompleteEvidenceIsUsefulButUnknownEvidenceDoesNotCreateAProfile() {
        val partial = seed("partial", "dream pop", "shoegaze", confidence = 0.6).copy(
            evidence = semantic("partial", "dream pop", "shoegaze", coverage = MusicSemanticCoverage.PARTIAL),
        )
        val unknown = MusicTasteSeed(
            recordingId = "unknown",
            evidence = semantic("unknown"),
            strength = 1.0,
            confidence = 1.0,
            horizon = MusicTasteHorizon.LONG_TERM,
            source = MusicTasteSignalSource.EXPLICIT_RATING,
        )
        val result = MusicTasteProfileBuilder().build(listOf(partial, unknown))
        assertEquals(1, result.profiles.size)
        assertEquals(1, result.seedsWithoutSemanticEvidence)
        assertEquals(1, result.profiles.single().supportCount)
        assertTrue(result.profiles.single().confidence < 0.6)
        val partialMatch = requireNotNull(MusicTasteProfileBuilder().match(partial.evidence, result.profiles).longTermPositive)
        assertEquals(1.0 / 3.0, partialMatch.candidateEvidenceConfidence, 1e-12)
        val completeMatch = requireNotNull(MusicTasteProfileBuilder().match(
            semantic("complete", "dream pop", "shoegaze"), result.profiles,
        ).longTermPositive)
        assertTrue(completeMatch.affinity > partialMatch.affinity)
    }

    @Test
    fun profileScoringKeepsDirectNonNeutralStarsAndBoundsSemanticAdjustments() {
        val match = MusicTasteProfileMatch("profile", 0.9, 0.8, 0.8)
        val affinity = MusicTasteAffinity(
            longTermPositive = match,
            longTermNegative = match.copy(profileId = "avoid-long", affinity = 0.1),
            recentPositive = match.copy(profileId = "recent", affinity = 0.9),
            recentNegative = match.copy(profileId = "avoid-recent", affinity = 0.2),
        )
        val scorer = MusicTasteProfileScorer()
        val unrated = scorer.score(affinity, null)
        assertEquals(23.8, unrated.adjustment, 1e-12)
        assertFalse(unrated.protectedByDirectRating)
        assertEquals(0.9, unrated.recentPositive, 0.0)
        val neutral = scorer.score(affinity, 3.0)
        assertEquals(unrated.adjustment, neutral.adjustment, 0.0)
        assertFalse(neutral.protectedByDirectRating)
        for (stars in listOf(1.0, 2.5, 3.5, 4.0, 4.5, 5.0)) {
            val protected = scorer.score(affinity, stars)
            assertEquals(0.0, protected.adjustment, 0.0)
            assertTrue(protected.protectedByDirectRating)
        }
        val extreme = scorer.score(affinity.copy(
            longTermNegative = null,
            recentNegative = null,
        ), null)
        assertEquals(24.0, extreme.adjustment, 0.0)
        assertEquals(0.0, scorer.score(
            MusicTasteAffinity(null, null, null, null), null,
        ).adjustment, 0.0)
    }

    @Test
    fun reportedTempoIsASeparateOptionalChannelAndConflictsAbstain() {
        val seeds = listOf(
            seed("tempo-a", "house", "deep-house").copy(evidence = semantic(
                "tempo-a", "house", "deep-house", bpms = setOf(100.0),
                bpmCoverage = MusicSemanticCoverage.COMPLETE,
            )),
            seed("tempo-b", "house", "deep-house").copy(evidence = semantic(
                "tempo-b", "house", "deep-house", bpms = setOf(120.0),
                bpmCoverage = MusicSemanticCoverage.COMPLETE,
            )),
            seed("tempo-conflict", "house", "deep-house").copy(evidence = semantic(
                "tempo-conflict", "house", "deep-house", bpms = setOf(80.0, 160.0),
                bpmCoverage = MusicSemanticCoverage.COMPLETE,
            )),
        )
        val builder = MusicTasteProfileBuilder()
        val result = builder.build(seeds)
        val profile = result.profiles.single()
        assertEquals(3, profile.supportCount)
        assertEquals(2, profile.tempoSupportCount)
        assertEquals(110.0, requireNotNull(profile.reportedTempoCenterBpm), 1e-12)
        val candidate = semantic("candidate", "house", "deep-house", bpms = setOf(110.0),
            bpmCoverage = MusicSemanticCoverage.COMPLETE)
        assertEquals(1.0, requireNotNull(builder.match(candidate, result.profiles)
            .longTermPositive?.tempoSimilarity), 1e-12)
        val ambiguous = candidate.copy(tempo = MusicSemanticTempo(
            setOf(110.0, 220.0), MusicSemanticCoverage.COMPLETE,
        ))
        assertNull(builder.match(ambiguous, result.profiles).longTermPositive?.tempoSimilarity)
        val missing = semantic("missing", "house", "deep-house")
        assertNull(builder.match(missing, result.profiles).longTermPositive?.tempoSimilarity)
        val spread = builder.build(listOf(
            seed("slow", "house", "deep-house").copy(evidence = semantic(
                "slow", "house", "deep-house", bpms = setOf(80.0),
                bpmCoverage = MusicSemanticCoverage.COMPLETE,
            )),
            seed("fast", "house", "deep-house").copy(evidence = semantic(
                "fast", "house", "deep-house", bpms = setOf(160.0),
                bpmCoverage = MusicSemanticCoverage.COMPLETE,
            )),
        ))
        assertNull(spread.profiles.single().reportedTempoCenterBpm)
        assertEquals(0.0, spread.profiles.single().tempoConfidence, 0.0)
    }

    @Test
    fun clusteringAndProfileIdsAreIndependentOfInputOrder() {
        val seeds = listOf(
            seed("a", "pop", "dance"),
            seed("b", "pop", "dance"),
            seed("c", "jazz", "fusion"),
            seed("d", "jazz", "fusion"),
            seed("e", "ambient", "drone", strength = -1.0),
        )
        val builder = MusicTasteProfileBuilder()
        assertEquals(builder.build(seeds), builder.build(seeds.reversed()))
    }

    @Test
    fun leaveOneOutRejectsSingletonSelfEvidenceButKeepsIndependentNeighbors() {
        val builder = MusicTasteProfileBuilder()
        val own = seed("own", "pop", "dance", source = MusicTasteSignalSource.LISTENING_BEHAVIOR)
        val singleton = builder.build(listOf(own)).profiles
        assertNotNull(builder.match(own.evidence, singleton).longTermPositive)
        assertNull(builder.match(own.evidence, singleton, excludeOwnContribution = true).longTermPositive)
        val other = seed("other", "pop", "dance", strength = 0.8, confidence = 0.6)
        val combined = builder.build(listOf(own, other)).profiles
        val expected = requireNotNull(builder.match(own.evidence, builder.build(listOf(other)).profiles).longTermPositive)
        val actual = requireNotNull(builder.match(own.evidence, combined, excludeOwnContribution = true).longTermPositive)
        assertEquals(expected.similarity, actual.similarity, 1e-10)
        assertEquals(expected.profileConfidence, actual.profileConfidence, 1e-10)
        assertEquals(expected.affinity, actual.affinity, 1e-10)
        assertEquals(builder.match(other.evidence.copy(recordingId = "cold"), combined),
            builder.match(other.evidence.copy(recordingId = "cold"), combined, excludeOwnContribution = true))
        assertEquals(2, combined.single().supportCount)
        assertEquals(setOf("own", "other"), combined.single().contributions.keys)
    }

    @Test
    fun leaveOneOutRemovesContributionAcrossBothHorizonsAndPolarity() {
        val builder = MusicTasteProfileBuilder()
        val old = seed("same", "jazz", "fusion")
        val recent = seed("same", "jazz", "fusion", strength = -1.0,
            horizon = MusicTasteHorizon.RECENT, source = MusicTasteSignalSource.LISTENING_BEHAVIOR)
        val profiles = builder.build(listOf(old, recent)).profiles
        val inclusive = builder.match(old.evidence, profiles)
        assertNotNull(inclusive.longTermPositive)
        assertNotNull(inclusive.recentNegative)
        val independent = builder.match(old.evidence, profiles, excludeOwnContribution = true)
        assertEquals(MusicTasteAffinity(null, null, null, null), independent)
    }

    @Test
    fun sparseSubtractionMatchesRebuiltFixedClusterWithPartiallySharedFeatures() {
        val builder = MusicTasteProfileBuilder(minimumClusterSimilarity = 0.25)
        val own = seed("own", "pop", "dance")
        val other = seed("other", "pop", "indie", strength = 0.8, confidence = 0.7)
        val profiles = builder.build(listOf(own, other)).profiles
        assertEquals(1, profiles.size)
        val actual = requireNotNull(builder.match(own.evidence, profiles,
            excludeOwnContribution = true).longTermPositive)
        val expected = requireNotNull(builder.match(own.evidence,
            builder.build(listOf(other)).profiles).longTermPositive)
        assertEquals(expected.similarity, actual.similarity, 1e-10)
        assertEquals(expected.affinity, actual.affinity, 1e-10)
    }


    @Test
    fun corroborationGuardRequiresMultipleFieldsAndRemainingDistinctRecordings() {
        val builder = MusicTasteProfileBuilder()
        val own = seed("own", "pop", "dance")
        val other = seed("other", "pop", "dance")
        val third = seed("third", "pop", "dance")
        val guard = MusicTasteMatchGuard(minimumSharedFields = 2, minimumRemainingSupport = 2)
        val profiles = builder.build(listOf(own, other)).profiles
        assertNotNull(builder.match(own.evidence, profiles, guard = guard).longTermPositive)
        assertNull(builder.match(own.evidence, profiles, excludeOwnContribution = true,
            guard = guard).longTermPositive)
        val expanded = builder.build(listOf(own, other, third)).profiles
        assertNotNull(builder.match(own.evidence, expanded, excludeOwnContribution = true,
            guard = guard).longTermPositive)
        val genreOnly = semantic("genre-only", "pop")
        assertNotNull(builder.match(genreOnly, expanded).longTermPositive)
        assertNull(builder.match(genreOnly, expanded, guard = guard).longTermPositive)
        val disjoint = semantic("disjoint", "jazz", "fusion")
        assertNull(builder.match(disjoint, expanded, guard = guard).longTermPositive)
    }

}
