package com.music.aria.data.listening

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLibraryAvailabilityRepository
import com.music.aria.data.catalog.CanonicalLibraryProviderConfigurationReader
import com.music.aria.data.catalog.CanonicalLocalLibrary
import com.music.aria.data.catalog.CanonicalRecordingArtistGroupingRepository
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.RoomCanonicalLibraryAvailabilityStore
import com.music.aria.data.catalog.RoomCanonicalRecordingArtistGroupingStore
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import kotlin.math.ln

/**
 * Aria Lab baseline: synthetic inputs through actual Room and production ranking.
 * Relevance labels belong only to evaluation, not the candidate or ranker interfaces.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RecommendationLabBaselineTest {
    private lateinit var catalog: CanonicalCatalogDatabase
    private lateinit var listening: ListeningEventDatabase
    private lateinit var events: RoomListeningEventStore
    private lateinit var ratings: RoomRecordingRatingStore
    private lateinit var pipeline: LibraryRecommendationPipeline
    private val clock = VirtualClock()
    private var nextId = 0

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        catalog = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java)
            .allowMainThreadQueries().build()
        listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java)
            .allowMainThreadQueries().build()
        events = RoomListeningEventStore(
            dao = listening.listeningEventDao(),
            clock = clock,
            idGenerator = object : ListeningIdGenerator {
                override fun nextId(): String = "lab-${++nextId}"
            },
        )
        ratings = RoomRecordingRatingStore(
            dao = listening.recordingRatingDao(),
            nowEpochMs = { clock.now },
        )
        val dao = catalog.catalogDao()
        val availability = CanonicalLibraryAvailabilityRepository(
            RoomCanonicalLibraryAvailabilityStore(dao),
            CanonicalLibraryProviderConfigurationReader { setOf(CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER) },
        )
        pipeline = LibraryRecommendationPipeline(
            LibraryRecommendationCandidateSource(availability),
            PersonalRanker(events, ratings, nowEpochMs = { clock.now }),
            SessionContextReranker(events, nowEpochMs = { clock.now }),
            ArtistAwareDiversityReranker(
                CanonicalRecordingArtistGroupingRepository(RoomCanonicalRecordingArtistGroupingStore(dao)),
            ),
        )
    }

    @After
    fun tearDown() {
        if (::listening.isInitialized) listening.close()
        if (::catalog.isInitialized) catalog.close()
    }

    @Test
    fun explicitTasteShiftAcrossVirtualMonthsUsesProductionPipeline() = runTest {
        val available = listOf("a", "b", "c", "d", "e", "f")
        for (id in available) addRecording(id)
        addRecording("unavailable", available = false)
        for ((id, rating) in mapOf(
            "a" to 5.0, "b" to 4.5, "c" to 4.0, "d" to 3.5,
            "e" to 2.0, "f" to 1.0, "unavailable" to 5.0,
        )) ratings.setRecordingRating(id, rating)
        clock.advance(30 * DAY)
        val initial = rankedIds()
        assertEquals(listOf("a", "b", "c"), initial.take(3))
        assertEquals(available.toSet(), initial.toSet())
        assertEquals(available.size, initial.size)
        assertEquals(initial, rankedIds())
        val before = evaluate(initial, setOf("a", "b"), 2)
        assertEquals(1.0, before.precision, 1e-12)
        assertEquals(1.0, before.recall, 1e-12)
        assertEquals(1.0, before.ndcg, 1e-12)

        // Explicitly observed preference changes; this is not proof of implicit learning.
        ratings.setRecordingRating("a", 2.0)
        ratings.setRecordingRating("b", 2.5)
        ratings.setRecordingRating("e", 5.0)
        ratings.setRecordingRating("f", 4.5)
        clock.advance(30 * DAY)
        val changed = rankedIds()
        assertEquals(listOf("e", "f"), changed.take(2))
        assertEquals(changed.take(2), rankedIds(2))
        assertEquals(1.0, evaluate(changed, setOf("e", "f"), 2).ndcg, 1e-12)
        assertEquals(0.0, evaluate(initial, setOf("e", "f"), 2).recall, 1e-12)
        assertEquals(2.0, pipeline.rank().single { it.base.base.recordingId == "a" }.base.base.features.explicitRating ?: error("Missing rating"), 1e-12)
    }

    @Test
    fun audibleSaturationDecaysWithoutRewritingPreference() = runTest {
        addRecording("a-recent")
        addRecording("z-old")
        ratings.setRecordingRating("a-recent", 4.5)
        ratings.setRecordingRating("z-old", 4.5)
        complete("z-old")
        clock.advance(30 * DAY)
        complete("a-recent")

        val recent = pipeline.rank()
        assertEquals("z-old", recent.first().base.base.recordingId)
        val recentScore = recent.single { it.base.base.recordingId == "a-recent" }.base.base
        assertTrue(recentScore.components.recentListeningCooldown < 0.0)
        val oldScore = recent.single { it.base.base.recordingId == "z-old" }.base.base
        assertEquals(0.0, oldScore.components.recentListeningCooldown, 1e-12)

        clock.advance(2 * DAY)
        val recovered = pipeline.rank().single { it.base.base.recordingId == "a-recent" }.base.base
        assertEquals(0.0, recovered.components.recentListeningCooldown, 1e-12)
        assertTrue(recovered.score > recentScore.score)
        assertEquals(4.5, recovered.features.explicitRating ?: error("Missing rating"), 1e-12)
    }

    @Test
    fun coldStartIsDeterministicAndNeverFabricatesAvailability() = runTest {
        addRecording("b")
        addRecording("a")
        addRecording("external", available = false)
        assertEquals(listOf("a", "b"), rankedIds())
        assertEquals(listOf("a"), rankedIds(1))
        assertEquals(listOf("a", "b"), rankedIds())
    }

    @Test
    fun metricNegativeControlDetectsReversedOrdering() {
        val correct = evaluate(listOf("relevant", "other"), setOf("relevant"), 2)
        val reversed = evaluate(listOf("other", "relevant"), setOf("relevant"), 2)
        assertEquals(correct.precision, reversed.precision, 1e-12)
        assertEquals(correct.recall, reversed.recall, 1e-12)
        assertTrue(correct.ndcg > reversed.ndcg)
        assertEquals(ln(2.0) / ln(3.0), reversed.ndcg, 1e-12)
    }

    @Test
    fun seededDriftReplayReportsBaselineWithoutExposingOracleToRanker() = runTest {
        val scenario = SyntheticListeningScenario.generate(LabSplit.VALIDATION, 11, LabProfile.DRIFT)
        for (track in scenario.catalog) addRecording(track.recordingId)
        val eligible = scenario.catalog.map { it.recordingId }.toSet()
        var consumed = 0
        val checkpoints = listOf(
            SyntheticListeningScenario.DRIFT_AT - 1,
            SyntheticListeningScenario.DRIFT_AT,
            SyntheticListeningScenario.END,
        )
        for (cutoff in checkpoints) {
            val observed = scenario.observedBefore(cutoff)
            for (observation in observed.drop(consumed)) replay(observation)
            consumed = observed.size
            clock.advance(cutoff - clock.now)
            val ranking = rankedIds()
            assertEquals(eligible, ranking.toSet())
            assertEquals(eligible.size, ranking.size)
            assertEquals(ranking, rankedIds())
            assertEquals(ranking.take(10), rankedIds(10))
            // The oracle is evaluated only after the ranker returns.
            val relevant = scenario.relevantAt(cutoff)
            val metrics = evaluate(ranking, relevant, 10)
            assertTrue(listOf(metrics.precision, metrics.recall, metrics.ndcg).all { it in 0.0..1.0 })
            println("RecommendationLab baseline profile=${scenario.profile} seed=${scenario.seed} cutoff=$cutoff " +
                "observations=$consumed precision10=${metrics.precision} recall10=${metrics.recall} ndcg10=${metrics.ndcg}")
        }
        assertEquals(112, consumed)
    }

    @Test
    fun closedLoopRefeedsObservedResponsesThroughRealProductionPipeline() = runTest {
        val scenario = SyntheticListeningScenario.generate(LabSplit.VALIDATION, 19, LabProfile.DRIFT)
        for (track in scenario.catalog) addRecording(track.recordingId)
        var consumed = 0
        val report = LabClosedLoop(scenario).run(
            start = SyntheticListeningScenario.DRIFT_AT,
            steps = 8,
        ) { request ->
            assertTrue(request.observed.all { it.endedAt < request.cutoff })
            for (observation in request.observed.drop(consumed)) replay(observation)
            consumed = request.observed.size
            clock.advance(request.cutoff - clock.now)
            val rank = rankedIds(10)
            assertEquals(rank, rankedIds(10))
            assertTrue(rank.all { it in request.eligible })
            rank
        }
        assertEquals(8, report.exposures)
        assertEquals(0, report.abstentions)
        assertEquals(56 + 7, consumed)
        val finalResponse = requireNotNull(report.decisions.last().response)
        replay(finalResponse)
        assertEquals(56 + 8, consumed + 1)
        assertTrue(report.coverage in 0.0..1.0)
        assertTrue(report.decisions.all { it.relevance.precision in 0.0..1.0 })
        assertTrue(pipeline.rank().all { it.base.base.features.explicitRating == null })
        println("RecommendationLab closed-loop profile=${scenario.profile} seed=${scenario.seed} " +
            "steps=${report.decisions.size} coverage=${report.coverage} completions=${report.completions} " +
            "skips=${report.skips} interruptions=${report.interruptions} abstentions=${report.abstentions}")
    }

    @Test
    fun explicitStarsSurviveContradictoryListeningAndPreserveChangeHistory() = runTest {
        addRecording("favorite")
        addRecording("always-four-five")
        addRecording("disliked")
        ratings.setRecordingRating("favorite", 5.0)
        ratings.setRecordingRating("always-four-five", 4.5)
        ratings.setRecordingRating("disliked", 1.5)
        clock.advance(30 * DAY)
        // Explicitly chosen rating remains the authority, even when a listener skips
        // a favorite or repeatedly completes a track they rated poorly.
        val start = clock.now
        replay(LabObservation("favorite", start, start + 15_000L, true, LabOutcome.EARLY_SKIP))
        repeat(8) { complete("disliked") }
        assertEquals(5.0, requireNotNull(ratings.currentRating("favorite")).value, 0.0)
        assertEquals(1.5, requireNotNull(ratings.currentRating("disliked")).value, 0.0)
        assertTrue(rankedIds().indexOf("favorite") < rankedIds().indexOf("disliked"))
        clock.advance(2 * DAY)
        ratings.setRecordingRating("favorite", 4.5)
        val changed = ratings.explicitRatingSignal("favorite")
        assertEquals(RecordingRatingDirection.DECREASED, changed.lastChangeDirection)
        assertEquals(RecordingRatingDirection.INITIAL_SET,
            ratings.explicitRatingSignal("always-four-five").lastChangeDirection)
        assertEquals(4.5, requireNotNull(changed.currentRating), 0.0)
        val history = ratings.ratingHistory("favorite")
        assertEquals(2, history.size)
        assertTrue(history.any { it.previousValue == 5.0 && it.newValue == 4.5 })
        clock.advance(DAY)
        ratings.clearRecordingRating("favorite")
        val cleared = ratings.explicitRatingSignal("favorite")
        assertEquals(null, cleared.currentRating)
        assertEquals(RecordingRatingDirection.CLEARED, cleared.lastChangeDirection)
        assertTrue(cleared.hasExplicitFeedback)
        val result = pipeline.rank().single { it.base.base.recordingId == "favorite" }.base.base
        assertEquals(0.0, result.components.explicitPreference, 0.0)
        assertEquals(3, ratings.ratingHistory("favorite").size)
    }

    @Test
    fun closedLoopWithVoluntaryStarsReplaysNativeRatingWritesInTemporalOrder() = runTest {
        val scenario = SyntheticListeningScenario.generate(LabSplit.VALIDATION, 19, LabProfile.DRIFT)
        for (track in scenario.catalog) addRecording(track.recordingId)
        var consumed = 0
        var ratingCount = 0
        val expected = mutableMapOf<String, Double?>()
        val report = LabClosedLoop(scenario).run(
            start = SyntheticListeningScenario.DRIFT_AT,
            steps = 8,
            ratingMode = LabRatingMode.ACTIVE,
        ) { request ->
            val newActions = request.ratingActions.drop(ratingCount)
            val newObservations = request.observed.drop(consumed)
            // A rating after an observation must be applied after the terminal event
            // and before a later observation. No future actions may enter the store.
            val actionsByTime = newActions.groupBy { it.at }
            for (observation in newObservations) {
                replay(observation)
                for (action in actionsByTime[observation.endedAt].orEmpty()) {
                    if (action.value == null) ratings.clearRecordingRating(action.recordingId)
                    else ratings.setRecordingRating(action.recordingId, action.value)
                    expected[action.recordingId] = action.value
                }
            }
            assertTrue(newActions.all { action -> newObservations.any { it.endedAt == action.at && it.recordingId == action.recordingId } })
            consumed = request.observed.size
            ratingCount = request.ratingActions.size
            clock.advance(request.cutoff - clock.now)
            val before = expected.keys.associateWith { ratings.ratingHistory(it) }
            val ranked = pipeline.rank(10)
            for ((id, value) in expected) assertEquals(value, ratings.currentRating(id)?.value)
            assertEquals(before, expected.keys.associateWith { ratings.ratingHistory(it) })
            ranked.map { it.base.base.recordingId }
        }
        assertEquals(8, report.exposures)
        assertTrue(ratingCount > 0)
        assertTrue(expected.values.any { it != null })
        assertEquals(56 + 7, consumed)
        println("RecommendationLab rating-aware profile=${scenario.profile} seed=${scenario.seed} " +
            "ratingActions=$ratingCount completionRate=${report.completionRate} coverage=${report.coverage}")
    }

    private suspend fun replay(observation: LabObservation) {
        clock.advance(observation.startedAt - clock.now)
        events.recordPlaybackStarted(
            PlaybackStart(
                recordingId = observation.recordingId,
                selectionIntent = if (observation.manual) SelectionIntent.MANUAL else SelectionIntent.AUTOMATIC,
                selectionOrigin = SelectionOrigin.LIBRARY,
            ),
        )
        clock.advance(observation.endedAt - clock.now)
        val cause = when (observation.outcome) {
            LabOutcome.COMPLETED -> PlaybackEndCause.ENDED
            LabOutcome.EARLY_SKIP, LabOutcome.LATE_SKIP -> PlaybackEndCause.NEXT
            LabOutcome.INTERRUPTED -> PlaybackEndCause.STOPPED
        }
        val expected = when (observation.outcome) {
            LabOutcome.COMPLETED -> ListeningEventType.PLAYBACK_COMPLETED
            LabOutcome.EARLY_SKIP -> ListeningEventType.PLAYBACK_SKIPPED_EARLY
            LabOutcome.LATE_SKIP -> ListeningEventType.PLAYBACK_SKIPPED_LATE
            LabOutcome.INTERRUPTED -> ListeningEventType.PLAYBACK_INTERRUPTED
        }
        val end = events.recordPlaybackEnded(
            PlaybackEnd(
                recordingId = observation.recordingId,
                listenedDurationMs = observation.endedAt - observation.startedAt,
                recordingDurationMs = 180_000L,
                endCause = cause,
            ),
        )
        assertEquals(expected, end.type)
        assertEquals(observation.endedAt, end.occurredAtEpochMs)
    }

    private suspend fun rankedIds(limit: Int? = null): List<String> =
        pipeline.rank(limit).map { it.base.base.recordingId }

    private suspend fun addRecording(id: String, available: Boolean = true) {
        val dao = catalog.catalogDao()
        dao.upsertRecording(RecordingEntity(id = id, title = id, artistDisplay = "Synthetic", durationMs = 180_000L))
        if (available) dao.upsertMediaAsset(
            MediaAssetEntity(
                id = "asset:$id",
                recordingId = id,
                provider = CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER,
                sourceKey = "content://media/external/audio/$id",
                uri = "content://media/external/audio/$id",
                path = null, dateAddedSeconds = null, dateModifiedSeconds = null, artworkUri = null,
            ),
        )
    }

    private suspend fun complete(id: String) {
        events.recordPlaybackStarted(
            PlaybackStart(recordingId = id, selectionIntent = SelectionIntent.MANUAL, selectionOrigin = SelectionOrigin.LIBRARY),
        )
        clock.advance(180_000L)
        events.recordPlaybackEnded(
            PlaybackEnd(recordingId = id, listenedDurationMs = 180_000L, recordingDurationMs = 180_000L, endCause = PlaybackEndCause.ENDED),
        )
    }

    private class VirtualClock : ListeningClock {
        var now: Long = 1_000L
            private set
        override fun nowEpochMs(): Long = now
        fun advance(delta: Long) {
            require(delta >= 0L)
            now = Math.addExact(now, delta)
        }
    }

    private data class Metrics(val precision: Double, val recall: Double, val ndcg: Double)

    private fun evaluate(ranked: List<String>, relevant: Set<String>, k: Int): Metrics {
        require(k > 0 && relevant.isNotEmpty() && ranked.distinct().size == ranked.size)
        val top = ranked.take(k)
        val hits = top.count { it in relevant }
        fun discount(index: Int) = ln(2.0) / ln(index + 2.0)
        val dcg = top.mapIndexed { index, id -> if (id in relevant) discount(index) else 0.0 }.sum()
        val ideal = (0 until minOf(k, relevant.size)).sumOf { discount(it) }
        return Metrics(hits.toDouble() / k, hits.toDouble() / relevant.size, dcg / ideal)
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
