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
        val opportunities = linkedMapOf<Long, LabPersonalOpportunity>()
        val previouslyProjected = linkedSetOf<String>()
        val reads = mutableListOf<List<String>>()
        try {
            val personal = LabRoomBaselineArm.open(context, credits,
                policyMode = LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES,
                metadata = metadata, captureDiscoveryLane = true,
                onPersonalMetadataBatch = { reads.add(it.toList()) },
                excludedDiscoveryIds = { previouslyProjected.toSet() })
            try {
                val result = LabManualReplay.compare(
                    history = history, ratings = ratings, eligible = ids,
                    start = start, endExclusive = start + 3 * day, k = 10,
                    reference = { request ->
                        baseline.rank(request).also { ranking ->
                            assertEquals(ids.size, ranking.size)
                            assertEquals(ids, ranking.toSet())
                            assertNull(baselineRanks.put(request.cutoff, ranking))
                        }
                    },
                    challenger = { request ->
                        personal.rank(request).also { ranking ->
                            assertEquals(ids.size, ranking.size)
                            assertEquals(ids, ranking.toSet())
                            val observed = request.observed.mapTo(hashSetOf()) { it.recordingId }
                            val rated = request.ratingActions.filter { it.value != null }
                                .mapTo(hashSetOf()) { it.recordingId }
                            val opportunity = requireNotNull(personal.personalDiscoveryOpportunity)
                            assertEquals(ranking.filterNot { it in observed || it in rated || it in previouslyProjected },
                                opportunity.original)
                            assertNull(opportunities.put(request.cutoff, opportunity))
                            opportunity.promotedFromRank?.let { sourceRank ->
                                assertTrue(previouslyProjected.add(opportunity.original[sourceRank - 1]))
                            }
                        }
                    },
                )
                assertEquals(8, result.reference.observedChoices)
                assertEquals(8, result.challenger.rankedChoices)
                assertEquals(choices.map { it.startedAt }.toSet(), baselineRanks.keys)
                assertEquals(baselineRanks.keys, opportunities.keys)
                assertEquals(8_192, reads.sumOf { it.size })
                assertTrue(reads.all { it.isNotEmpty() && it.size <= 400 })
                assertEquals(ids, reads.flatten().toSet())
                assertEquals(32, reads.size)
                val pairs = choices.mapIndexed { index, choice ->
                    val opportunity = opportunities.getValue(choice.startedAt)
                    assertEquals(1008 - index, opportunity.original.size)
                    val before = opportunity.original.indexOf(choice.recordingId) + 1
                    val after = opportunity.projected.indexOf(choice.recordingId) + 1
                    assertTrue(before in 1..opportunity.original.size)
                    assertTrue(after in 1..opportunity.projected.size)
                    before to after
                }
                val sourceRanks = opportunities.values.mapNotNull { it.promotedFromRank }
                val promotedIds = opportunities.values.mapNotNull { opportunity ->
                    opportunity.promotedFromRank?.let { rank -> opportunity.original[rank - 1] }
                }
                val promotedStyles = promotedIds.map { styleById.getValue(it) }
                assertEquals(promotedIds.size, promotedIds.toSet().size)
                val promotedStyleCounts = (0..3).map { style -> promotedStyles.count { it == style } }
                assertEquals(8, sourceRanks.size)
                assertEquals(sourceRanks.size, promotedStyles.size)
                assertEquals(sourceRanks.size, promotedStyleCounts.sum())
                val beforeTop = opportunities.values.flatMap { it.original.take(10) }
                val afterTop = opportunities.values.flatMap { it.projected.take(10) }
                val beforeTopStyles = (0..3).map { style -> beforeTop.count { styleById.getValue(it) == style } }
                val afterTopStyles = (0..3).map { style -> afterTop.count { styleById.getValue(it) == style } }
                assertEquals(80, beforeTopStyles.sum())
                assertEquals(80, afterTopStyles.sum())
                assertEquals(listOf(80, 0, 0, 0), beforeTopStyles)
                assertEquals(listOf(72, 0, promotedStyleCounts[2], promotedStyleCounts[3]), afterTopStyles)
                assertEquals(0, promotedStyleCounts[0])
                assertEquals(0, promotedStyleCounts[1])
                assertTrue(afterTopStyles[0] <= beforeTopStyles[0])
                assertTrue(afterTopStyles[2] + afterTopStyles[3] >= beforeTopStyles[2] + beforeTopStyles[3])
                val beforeHits = pairs.count { it.first <= 10 }
                val afterHits = pairs.count { it.second <= 10 }
                val wins = pairs.count { it.second < it.first }
                val ties = pairs.count { it.second == it.first }
                val losses = pairs.count { it.second > it.first }
                println((listOf("ARIA_PERSONAL_OPPORTUNITY_CAL_V1", 1, "CLEAN", 1024, 8,
                    sourceRanks.size, sourceRanks.sum()) + promotedStyleCounts +
                    listOf(pairs.sumOf { it.first }, pairs.sumOf { it.second }, beforeHits, afterHits,
                        wins, ties, losses) + beforeTopStyles + afterTopStyles).joinToString(","))
            } finally {
                personal.close()
            }
        } finally {
            baseline.close()
        }
    }
}
