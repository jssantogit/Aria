package com.music.aria.data.listening

import android.content.Context
import android.os.SystemClock
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Physical-device diagnostic only. Uses synthetic Room rows and never reads the user's library,
 * audio files, provider accounts or listening history.
 *
 * Run on a real Android device after installing the matching dev and androidTest APKs. The test
 * compares the unchanged point-read ranker with the explicitly injected grouped Room reader.
 */
@RunWith(AndroidJUnit4::class)
class RecommendationRoomDeviceBenchmarkTest {
    @Test(timeout = 600_000)
    fun comparePointAndGroupedRoomReadsOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        listOf(
            Scenario(candidateCount = 500, eventStride = 1),
            Scenario(candidateCount = 2_000, eventStride = 16),
            Scenario(candidateCount = 10_000, eventStride = 16),
        ).forEach { scenario ->
            runScenario(context, scenario)
        }
    }

    private suspend fun runScenario(context: Context, scenario: Scenario) {
        val database = Room.inMemoryDatabaseBuilder(
            context,
            ListeningEventDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            val now = 1_700_000_000_000L
            val ids = List(scenario.candidateCount) { index ->
                "device-benchmark-${scenario.candidateCount}-${index.toString().padStart(5, '0')}"
            }
            val sequence = AtomicInteger()
            val events = RoomListeningEventStore(
                dao = database.listeningEventDao(),
                clock = ListeningClock { now },
                idGenerator = ListeningIdGenerator {
                    "device-benchmark-row-${sequence.incrementAndGet()}"
                },
            )
            val ratings = RoomRecordingRatingStore(
                dao = database.recordingRatingDao(),
                nowEpochMs = { now },
            )

            ids.forEachIndexed { index, recordingId ->
                if (index % scenario.eventStride == 0) {
                    events.recordPlaybackStarted(
                        PlaybackStart(
                            recordingId = recordingId,
                            selectionIntent = SelectionIntent.MANUAL,
                            selectionOrigin = SelectionOrigin.LIBRARY,
                        ),
                    )
                    events.recordPlaybackEnded(
                        PlaybackEnd(
                            recordingId = recordingId,
                            listenedDurationMs = 180_000L,
                            recordingDurationMs = 180_000L,
                            endCause = PlaybackEndCause.ENDED,
                        ),
                    )
                }
                if (index % 32 == 0) {
                    ratings.setRecordingRating(
                        recordingId,
                        if (index % 64 == 0) 5.0 else 4.5,
                    )
                }
            }

            val ranker = PersonalRanker(
                behaviorReader = events,
                ratingReader = ratings,
                nowEpochMs = { now },
            )
            val candidates = ids.map(::RecommendationCandidate)
            val groupedReader = RoomRecommendationEvidenceReader(database, chunkSize = 500)

            // Warm both paths and prove complete result parity before recording timings.
            val reference = ranker.rank(candidates)
            assertEquals(reference, ranker.rankWithEvidence(candidates, groupedReader))

            val pointReadNanos = ArrayList<Long>(3)
            val groupedReadNanos = ArrayList<Long>(3)
            repeat(3) { iteration ->
                if (iteration % 2 == 0) {
                    measurePointRead(ranker, candidates, reference, pointReadNanos)
                    measureGroupedRead(ranker, candidates, groupedReader, reference, groupedReadNanos)
                } else {
                    measureGroupedRead(ranker, candidates, groupedReader, reference, groupedReadNanos)
                    measurePointRead(ranker, candidates, reference, pointReadNanos)
                }
            }

            val pointMedianMs = medianMillis(pointReadNanos)
            val groupedMedianMs = medianMillis(groupedReadNanos)
            val speedup = pointMedianMs / groupedMedianMs
            val eventfulCount = (scenario.candidateCount + scenario.eventStride - 1) /
                scenario.eventStride
            println(
                String.format(
                    Locale.US,
                    "ARIA_DEVICE_BENCHMARK candidates=%d eventful=%d pointMedianMs=%.2f " +
                        "groupedMedianMs=%.2f pointOverGrouped=%.2fx",
                    scenario.candidateCount,
                    eventfulCount,
                    pointMedianMs,
                    groupedMedianMs,
                    speedup,
                ),
            )
        } finally {
            database.close()
        }
    }

    private suspend fun measurePointRead(
        ranker: PersonalRanker,
        candidates: List<RecommendationCandidate>,
        reference: List<RankedRecordingCandidate>,
        samples: MutableList<Long>,
    ) {
        val started = SystemClock.elapsedRealtimeNanos()
        val result = ranker.rank(candidates)
        samples += SystemClock.elapsedRealtimeNanos() - started
        assertEquals(reference, result)
    }

    private suspend fun measureGroupedRead(
        ranker: PersonalRanker,
        candidates: List<RecommendationCandidate>,
        reader: RecommendationEvidenceReader,
        reference: List<RankedRecordingCandidate>,
        samples: MutableList<Long>,
    ) {
        val started = SystemClock.elapsedRealtimeNanos()
        val result = ranker.rankWithEvidence(candidates, reader)
        samples += SystemClock.elapsedRealtimeNanos() - started
        assertEquals(reference, result)
    }

    private fun medianMillis(samples: List<Long>): Double =
        samples.sorted()[samples.size / 2] / 1_000_000.0

    private data class Scenario(
        val candidateCount: Int,
        val eventStride: Int,
    )
}
