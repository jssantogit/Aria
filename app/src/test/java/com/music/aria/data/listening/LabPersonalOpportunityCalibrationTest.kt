package com.music.aria.data.listening

import android.app.Application
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LabPersonalOpportunityCalibrationTest {
    @Test fun independentCleanCatalogMeasuresUnsignedOpportunityAgainstExistingExplorationStage() = runTest {
        val slots = (0 until 1_024).toMutableList()
        java.util.Collections.shuffle(slots, java.util.Random(2026120301L))
        val tracks = slots.mapIndexed { index, slot ->
            val id = "opportunity-v1-${slot.toString().padStart(4, '0')}"
            LabTrack(id, "artist:$id", index % 4, "release:$id")
        }
        val shuffled = tracks.toMutableList()
        java.util.Collections.shuffle(shuffled, java.util.Random(2026120302L))
        val styles = shuffled.groupBy { it.style }
        val positive = styles.getValue(0).take(8)
        val negative = styles.getValue(1).take(8)
        val targets = (0 until 2).flatMap { offset ->
            (0..3).map { style -> styles.getValue(style)[8 + offset] }
        }
        assertEquals(16, positive.size + negative.size)
        assertEquals(8, targets.size)
        assertEquals(listOf(0, 1, 2, 3, 0, 1, 2, 3), targets.map { it.style })
        val ids = tracks.mapTo(linkedSetOf()) { it.recordingId }
        val credits = tracks.associate { it.recordingId to it.artistId }
        val metadata = tracks.associate { it.recordingId to labSemanticEvidence(it) }
        val day = SyntheticListeningScenario.DAY
        val start = SyntheticListeningScenario.END + 40 * day
        val seedRows = buildList {
            positive.take(4).forEachIndexed { i, track -> add(track to (24 - i) * day) }
            negative.take(4).forEachIndexed { i, track -> add(track to (20 - i) * day) }
            positive.drop(4).forEachIndexed { i, track -> add(track to (6 - i) * day) }
            negative.drop(4).forEachIndexed { i, track -> add(track to ((5L - i) * day) / 2L) }
        }
        val seedHistory = seedRows.map { (track, offset) ->
            val endedAt = start - offset
            LabObservation(track.recordingId, endedAt - 180_000L, endedAt, false, LabOutcome.COMPLETED)
        }
        val choices = targets.mapIndexed { index, track ->
            val at = start + index * 6L * 60L * 60L * 1_000L
            LabObservation(track.recordingId, at, at + 180_000L, true, LabOutcome.COMPLETED)
        }
        val history = seedHistory + choices
        val ratings = seedRows.zip(seedHistory).map { (row, event) ->
            LabRatingAction(row.first.recordingId, event.endedAt, if (row.first.style == 0) 5.0 else 1.0)
        }
        assertEquals(16, seedRows.size)
        assertEquals(16, ratings.size)
        assertTrue(seedRows.map { it.first.recordingId }.toSet().intersect(targets.map { it.recordingId }.toSet()).isEmpty())
        val styleById = tracks.associate { it.recordingId to it.style }
        val context = RuntimeEnvironment.getApplication()
        val baseline = LabRoomBaselineArm.open(context, credits, metadata = metadata)
        val baselineRanks = linkedMapOf<Long, List<String>>()
        val baselineOpportunityPools = linkedMapOf<Long, List<String>>()
        val opportunities = linkedMapOf<Long, LabPersonalOpportunity>()
        val reads = mutableListOf<List<String>>()
        try {
            val personal = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES,
                metadata = metadata, captureDiscoveryLane = true,
                onPersonalMetadataBatch = { reads.add(it.toList()) })
            try {
                val result = LabManualReplay.compare(
                    history = history, ratings = ratings, eligible = ids,
                    start = start, endExclusive = start + 3 * day, k = 10,
                    reference = { request ->
                        baseline.rank(request).also { ranking ->
                            assertEquals(ids.size, ranking.size)
                            assertEquals(ids, ranking.toSet())
                            assertNull(baselineRanks.put(request.cutoff, ranking))
                            val observed = request.observed.mapTo(hashSetOf()) { it.recordingId }
                            val rated = labCurrentlyRatedRecordingIds(request.ratingActions)
                            assertNull(baselineOpportunityPools.put(request.cutoff,
                                ranking.filterNot { it in observed || it in rated }))
                        }
                    },
                    challenger = { request ->
                        personal.rank(request).also { ranking ->
                            assertEquals(ids.size, ranking.size)
                            assertEquals(ids, ranking.toSet())
                            val observed = request.observed.mapTo(hashSetOf()) { it.recordingId }
                            val rated = labCurrentlyRatedRecordingIds(request.ratingActions)
                            val opportunity = requireNotNull(personal.personalDiscoveryOpportunity)
                            assertEquals(ranking.filterNot { it in observed || it in rated }, opportunity.original)
                            assertNull(opportunities.put(request.cutoff, opportunity))
                        }
                    },
                )
                assertEquals(8, result.reference.observedChoices)
                assertEquals(8, result.challenger.rankedChoices)
                assertEquals(choices.map { it.startedAt }.toSet(), baselineRanks.keys)
                assertEquals(baselineRanks.keys, baselineOpportunityPools.keys)
                assertEquals(baselineRanks.keys, opportunities.keys)
                assertEquals(8_192, reads.sumOf { it.size })
                assertTrue(reads.all { it.isNotEmpty() && it.size <= 400 })
                assertEquals(ids, reads.flatten().toSet())
                assertEquals(32, reads.size)
                val ranks = choices.mapIndexed { index, choice ->
                    val baselinePool = baselineOpportunityPools.getValue(choice.startedAt)
                    val baselineRank = baselinePool.indexOf(choice.recordingId) + 1
                    val opportunity = opportunities.getValue(choice.startedAt)
                    assertEquals(1008 - index, baselinePool.size)
                    assertEquals(baselinePool.size, opportunity.original.size)
                    assertEquals(baselinePool.toSet(), opportunity.original.toSet())
                    val personalRank = opportunity.original.indexOf(choice.recordingId) + 1
                    val projectedRank = opportunity.projected.indexOf(choice.recordingId) + 1
                    assertTrue(baselineRank in 1..ids.size)
                    assertTrue(personalRank in 1..opportunity.original.size)
                    assertTrue(projectedRank in 1..opportunity.projected.size)
                    Triple(baselineRank, personalRank, projectedRank)
                }
                // Per-choice audit: keep all three rankings separate and identify
                // the exact unsigned promotion responsible for any CLEAN displacement.
                val genreNames = listOf("Indie Pop", "Alternative Rock", "House", "Jazz Fusion")
                val trackById = tracks.associateBy { it.recordingId }
                val caseRows = choices.mapIndexed { index, choice ->
                    val opportunity = opportunities.getValue(choice.startedAt)
                    val baseRank = baselineOpportunityPools.getValue(choice.startedAt).indexOf(choice.recordingId) + 1
                    val personalRank = opportunity.original.indexOf(choice.recordingId) + 1
                    val projectedRank = opportunity.projected.indexOf(choice.recordingId) + 1
                    val promotedFromRank = opportunity.promotedFromRank
                    val promotedId = promotedFromRank?.let { opportunity.original[it - 1] }
                    val promoted = promotedId?.let(trackById::get)
                    // Verify the entire projected sequence, not only each target's
                    // rank delta. This rejects unrelated reorderings, missing items,
                    // duplicate promotions and changes outside the insertion interval.
                    val expectedProjection = opportunity.original.toMutableList()
                    if (promotedFromRank != null) {
                        val candidate = expectedProjection.removeAt(promotedFromRank - 1)
                        expectedProjection.add(4, candidate)
                    }
                    assertEquals(expectedProjection, opportunity.projected)
                    if (promotedId != null && promotedId != choice.recordingId &&
                        personalRank in 5 until requireNotNull(promotedFromRank)) {
                        assertEquals(personalRank + 1, projectedRank)
                    } else if (promotedId == choice.recordingId) {
                        assertEquals(promotedFromRank, personalRank)
                        assertEquals(5, projectedRank)
                    } else {
                        assertEquals(personalRank, projectedRank)
                    }
                    val track = trackById.getValue(choice.recordingId)
                    println(listOf("ARIA_PERSONAL_CLEAN_CASE_V1", 1, index + 1,
                        choice.recordingId, track.artistId, genreNames[track.style],
                        baseRank, personalRank, projectedRank,
                        promotedId ?: "", promoted?.artistId ?: "",
                        promoted?.let { genreNames[it.style] } ?: "",
                        opportunity.promotedFromRank ?: 0,
                        if (projectedRank > personalRank) "DISPLACED_BY_SLOT_5_INSERTION" else "UNCHANGED_OR_PROMOTED"
                    ).joinToString(","))
                    Triple(baseRank, personalRank, projectedRank)
                }
                val firstLoss = caseRows.indexOfFirst { it.third > it.second }
                assertTrue("CLEAN fixture must expose at least one individually attributable projection loss", firstLoss >= 0)
                val firstLossRow = caseRows[firstLoss]
                assertEquals(firstLossRow.second + 1, firstLossRow.third)
                println("ARIA_PERSONAL_CLEAN_FIRST_LOSS_V1,1,${firstLoss + 1},${choices[firstLoss].recordingId},${firstLossRow.first},${firstLossRow.second},${firstLossRow.third}")
                val sourceRanks = opportunities.values.mapNotNull { it.promotedFromRank }
                val promotedStyles = opportunities.values.mapNotNull { opportunity ->
                    opportunity.promotedFromRank?.let { rank ->
                        styleById.getValue(opportunity.original[rank - 1])
                    }
                }
                val promotedStyleCounts = (0..3).map { style -> promotedStyles.count { it == style } }
                assertEquals(8, sourceRanks.size)
                assertEquals(sourceRanks.size, promotedStyles.size)
                assertEquals(sourceRanks.size, promotedStyleCounts.sum())
                val baselineTop = baselineOpportunityPools.values.flatMap { it.take(10) }
                val personalTop = opportunities.values.flatMap { it.original.take(10) }
                val projectedTop = opportunities.values.flatMap { it.projected.take(10) }
                val baselineTopStyles = (0..3).map { style -> baselineTop.count { styleById.getValue(it) == style } }
                val personalTopStyles = (0..3).map { style -> personalTop.count { styleById.getValue(it) == style } }
                val projectedTopStyles = (0..3).map { style -> projectedTop.count { styleById.getValue(it) == style } }
                assertEquals(80, baselineTopStyles.sum())
                assertEquals(80, personalTopStyles.sum())
                assertEquals(80, projectedTopStyles.sum())
                assertEquals(listOf(80, 0, 0, 0), personalTopStyles)
                assertEquals(listOf(72, 0, promotedStyleCounts[2], promotedStyleCounts[3]), projectedTopStyles)
                assertEquals(0, promotedStyleCounts[0])
                assertEquals(0, promotedStyleCounts[1])
                assertTrue(projectedTopStyles[0] <= personalTopStyles[0])
                assertTrue(projectedTopStyles[2] + projectedTopStyles[3] >= personalTopStyles[2] + personalTopStyles[3])
                val baselineHits = ranks.count { it.first <= 10 }
                val personalHits = ranks.count { it.second <= 10 }
                val projectedHits = ranks.count { it.third <= 10 }
                val projectionWins = ranks.count { it.third < it.second }
                val projectionTies = ranks.count { it.third == it.second }
                val projectionLosses = ranks.count { it.third > it.second }
                println((listOf("ARIA_PERSONAL_OPPORTUNITY_CAL_V2", 1, "CLEAN", 1024, 8,
                    sourceRanks.size, sourceRanks.sum()) + promotedStyleCounts +
                    listOf(ranks.sumOf { it.first }, ranks.sumOf { it.second }, ranks.sumOf { it.third },
                        baselineHits, personalHits, projectedHits, projectionWins, projectionTies, projectionLosses) +
                    baselineTopStyles + personalTopStyles + projectedTopStyles).joinToString(","))
            } finally {
                personal.close()
            }
        } finally {
            baseline.close()
        }
    }
}
