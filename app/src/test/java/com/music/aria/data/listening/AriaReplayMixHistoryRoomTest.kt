package com.music.aria.data.listening

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
class AriaReplayMixHistoryRoomTest {
    @Test fun onlyAudibleCompletionsCountAndLastActivityRemainsIndependent() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(), ListeningEventDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            val dao = db.listeningEventDao()
            dao.insertSession(ListeningSessionEntity("session", 0L, 80L, null))
            suspend fun event(time: Long, type: String = "PLAYBACK_COMPLETED", ms: Long = 1000L) {
                dao.insertEvent(ListeningEventEntity(
                    id = "event-$time", sessionId = "session", recordingId = "track",
                    mediaAssetId = null, assetProvider = null, occurredAtEpochMs = time,
                    type = type, listenedDurationMs = ms, recordingDurationMs = 1000L,
                    endCause = null, selectionIntent = null, selectionOrigin = null,
                    recommendationOrigin = null,
                ))
            }
            event(10)
            event(20)
            event(30)
            event(40)
            event(50, ms = 0)
            event(60, "PLAYBACK_SKIPPED_EARLY")
            event(70)
            assertEquals(listOf(ReplayGrowth("track", 2, 2)), db.mixHistoryDao().growth(10, 30, 70))
            assertEquals(listOf(ReplayGrowth("track", 1, 1)), db.mixHistoryDao().growth(20, 30, 40))
            assertEquals(emptyList<ReplayGrowth>(), db.mixHistoryDao().growth(50, 60, 70))
            val rows = db.mixHistoryDao().read(0, 10, 20, 30, 40, 60)
            assertEquals(listOf(MixHistory("track", 2, 1, 1, 2, 40, 60)), rows)
        } finally {
            db.close()
        }
    }
}
