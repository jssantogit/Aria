package com.music.aria.data.listening

import android.app.Application
import androidx.room.Room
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
class MusicTasteSeedPlanTest {
    @Test
    fun sparseEvidenceSelectionScansBeyondPreviousCandidateLimitWithoutTruncatingLateIds() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val cutoff = SyntheticListeningScenario.END
            val day = 86_400_000L
            var now = cutoff - 20 * day
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { now })
            val events = RoomListeningEventStore(db.listeningEventDao(), clock = ListeningClock { now })
            val ids = List(2_501) { "cold-" + it.toString().padStart(5, '0') } +
                listOf("z-old", "z-new", "z-cleared", "z-neutral", "z-heard", "z-once", "z-future")
            ratings.setRecordingRating("z-old", 5.0)
            ratings.setRecordingRating("z-cleared", 5.0)
            ratings.setRecordingRating("outside", 5.0)
            now = cutoff - 2 * day
            ratings.clearRecordingRating("z-cleared")
            ratings.setRecordingRating("z-neutral", 3.0)
            ratings.setRecordingRating("z-new", 4.5)
            suspend fun complete(id: String) {
                now += 180_000L
                events.recordPlaybackStarted(PlaybackStart(recordingId = id,
                    selectionIntent = SelectionIntent.MANUAL, selectionOrigin = SelectionOrigin.LIBRARY))
                now += 180_000L
                events.recordPlaybackEnded(PlaybackEnd(recordingId = id,
                    listenedDurationMs = 180_000L, recordingDurationMs = 180_000L, endCause = PlaybackEndCause.ENDED))
            }
            repeat(2) { complete("z-heard") }
            complete("z-once")
            now = cutoff
            ratings.setRecordingRating("z-future", 5.0)
            ratings.setRecordingRating("z-old", 1.0)
            val reader = RoomMusicTasteSeedPlanReader(db, seedLimit = 3)
            val plan = reader.read(ids + ids.first(), cutoff)
            assertEquals(MusicTasteSeedPlanStatus.COMPLETE, plan.status)
            assertEquals(ids.size, plan.candidateCount)
            assertEquals(setOf("z-old", "z-new", "z-heard"), plan.inputs.keys)
            assertEquals(5.0, requireNotNull(plan.inputs.getValue("z-old").rating?.stars), 0.0)
            assertEquals(2L, plan.inputs.getValue("z-heard").temporal.recent.completions)
            assertEquals(plan, reader.read(ids.reversed(), cutoff))
            val overflow = RoomMusicTasteSeedPlanReader(db, seedLimit = 2).read(ids, cutoff)
            assertEquals(MusicTasteSeedPlanStatus.SEED_LIMIT, overflow.status)
            assertTrue(overflow.inputs.isEmpty())
            val oversized = RoomMusicTasteSeedPlanReader(db, scanLimit = 2_000).read(ids, cutoff)
            assertEquals(MusicTasteSeedPlanStatus.SCAN_LIMIT, oversized.status)
            assertTrue(oversized.inputs.isEmpty())
            assertEquals(1.0, requireNotNull(ratings.currentRating("z-old")).value, 0.0)
        } finally { db.close() }
    }

    @Test
    fun fiftyThousandColdCandidatesDoNotBecomeFiftyThousandTasteSeeds() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            ListeningEventDatabase::class.java).allowMainThreadQueries().build()
        try {
            val cutoff = SyntheticListeningScenario.END
            val ids = List(50_000) { "large-" + it.toString().padStart(5, '0') }
            val ratings = RoomRecordingRatingStore(db.recordingRatingDao(), nowEpochMs = { cutoff - 1 })
            ratings.setRecordingRating(ids.last(), 5.0)
            val started = System.nanoTime()
            val plan = RoomMusicTasteSeedPlanReader(db).read(ids, cutoff)
            val elapsed = System.nanoTime() - started
            assertEquals(MusicTasteSeedPlanStatus.COMPLETE, plan.status)
            assertEquals(50_000, plan.candidateCount)
            assertEquals(setOf(ids.last()), plan.inputs.keys)
            // Host diagnostic only. No latency threshold or claim about physical Android hardware.
            println("RecommendationLab seed-scan candidates=50000 retained=1 hostElapsedNs=$elapsed")
        } finally { db.close() }
    }
}
