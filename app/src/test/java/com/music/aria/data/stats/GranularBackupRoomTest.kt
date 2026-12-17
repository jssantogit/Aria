package com.music.aria.data.stats

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.room.Room
import com.music.aria.auth.AuthStore
import com.music.aria.data.listening.CanonicalStaticPlaylistRepository
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.ListeningEventEntity
import com.music.aria.data.listening.ListeningSessionEntity
import com.music.aria.data.listening.SmartPlaylistDefinitionDatabase
import com.music.aria.data.settings.AppSettings
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class GranularBackupRoomTest {
    @Test fun realRepeatAndSkipStoresMergeWithoutTouchingUnselectedEventsOrDuplicating() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val source = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        val target = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java).build()
        try {
            val sourceDao = source.listeningEventDao()
            val targetDao = target.listeningEventDao()
            sourceDao.insertSession(ListeningSessionEntity("source", 10, 20, 20))
            targetDao.insertSession(ListeningSessionEntity("active", 1, 2, null))
            fun event(id: String, session: String, type: String, intent: String, at: Long) =
                ListeningEventEntity(id, session, "recording-1", "source-asset", "private-account", at,
                    type, 1, 10, null, intent, "QUEUE", "do-not-export")
            sourceDao.insertEvent(event("manual", "source", "PLAYBACK_STARTED", "MANUAL", 11))
            sourceDao.insertEvent(event("repeat", "source", "PLAYBACK_STARTED", "REPLAY", 12))
            sourceDao.insertEvent(event("replayed-completion", "source", "PLAYBACK_COMPLETED", "REPLAY", 13))
            sourceDao.insertEvent(event("overlap", "source", "PLAYBACK_SKIPPED_EARLY", "REPLAY", 14))
            sourceDao.insertEvent(event("skip", "source", "PLAYBACK_SKIPPED_LATE", "MANUAL", 15))
            sourceDao.insertEvent(event("interruption", "source", "PLAYBACK_INTERRUPTED", "REPLAY", 16))
            targetDao.insertEvent(event("existing", "active", "PLAYBACK_COMPLETED", "MANUAL", 2))
            val repeats = BackupListeningEvents.snapshot(source, BackupComponent.REPEATS)
            val skips = BackupListeningEvents.snapshot(source, BackupComponent.SKIPS)
            assertEquals(listOf("repeat", "replayed-completion"), repeats.map { it.id })
            assertEquals(listOf("overlap", "skip"), skips.map { it.id })
            BackupListeningEvents.restore(target, BackupComponent.SKIPS, skips)
            BackupListeningEvents.restore(target, BackupComponent.SKIPS, skips)
            assertEquals(listOf("existing"), targetDao.eventsForSession("active").map { it.id })
            assertEquals(listOf("overlap", "skip"), targetDao.eventsForSession("backup-session:source").map { it.id })
            assertEquals("active", targetDao.activeSession()?.id)
            BackupListeningEvents.restore(target, BackupComponent.REPEATS, repeats)
            val imported = targetDao.eventsForSession("backup-session:source")
            assertEquals(listOf("repeat", "replayed-completion", "overlap", "skip"), imported.map { it.id })
            assertTrue(imported.all { it.mediaAssetId == null && it.assetProvider == null && it.recommendationOrigin == null })
            assertEquals(repeats, BackupListeningEvents.snapshot(target, BackupComponent.REPEATS))
        } finally {
            source.close()
            target.close()
        }
    }

    @Test fun canonicalPlaylistRestoreIsIdempotentAndRollsBackOnIdentityConflict() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), SmartPlaylistDefinitionDatabase::class.java).build()
        try {
            val repo = CanonicalStaticPlaylistRepository(db.staticPlaylistDao())
            val payload = PortablePlaylists(normal = listOf(PortableNormalPlaylist("example", "Example", listOf("r2", "r1"))))
            BackupPlaylists.restore(db, payload)
            BackupPlaylists.restore(db, payload)
            assertEquals(payload, BackupPlaylists.snapshot(db))
            assertEquals(listOf("r2", "r1"), repo.list().single().recordingIds)
            assertTrue(runCatching {
                BackupPlaylists.restore(db, PortablePlaylists(normal = listOf(
                    PortableNormalPlaylist("new", "New", emptyList()),
                    PortableNormalPlaylist("example", "Conflicting", emptyList()),
                )))
            }.isFailure)
            assertEquals("example", repo.list().single().id)
        } finally {
            db.close()
        }
    }

    @Test fun createPrepareRestoreRealDocumentReportsOnlySelectedCommittedComponents() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val document = File.createTempFile("aria-granular", ".json", context.cacheDir)
        val prefs = context.getSharedPreferences("bitchord_settings", Context.MODE_PRIVATE)
        val auth = AuthStore(context.getSharedPreferences("aria-test-backup-auth", Context.MODE_PRIVATE))
        try {
            prefs.edit().clear().putString("theme_mode", "DARK").putBoolean("wifi_only_downloads", false)
                .putBoolean("autoplay", false).putString("downloaded_tracks", "untouched-media").commit()
            AppSettings.init(context, auth)
            val uri = Uri.fromFile(document)
            val export = setOf(BackupComponent.APPEARANCE, BackupComponent.DOWNLOADS)
            val timeline = mutableListOf<Pair<BackupComponent, String>>()
            assertEquals(2, BackupCenter.create(context, export, uri,
                onComponentStarted = { timeline += it to "started" },
                onComponentResult = { item, ok -> timeline += item to "done:$ok" },
            ).getOrThrow())
            assertEquals(listOf(BackupComponent.APPEARANCE to "started", BackupComponent.DOWNLOADS to "started",
                BackupComponent.APPEARANCE to "done:true", BackupComponent.DOWNLOADS to "done:true"), timeline)
            assertFalseMediaInDocument(document.readText())
            prefs.edit().putString("theme_mode", "LIGHT").putBoolean("wifi_only_downloads", true).commit()
            AppSettings.reload()
            val prepared = BackupCenter.prepare(context, uri).getOrThrow()
            assertEquals(export, prepared.available)
            val events = mutableListOf<Pair<BackupComponent, Boolean>>()
            val restored = BackupCenter.restore(context, prepared, setOf(BackupComponent.APPEARANCE),
                onComponentResult = { item, ok ->
                    assertEquals("DARK", prefs.getString("theme_mode", null))
                    events += item to ok
                })
            assertEquals(setOf(BackupComponent.APPEARANCE), restored.restored)
            assertEquals(listOf(BackupComponent.APPEARANCE to true), events)
            assertTrue(prefs.getBoolean("wifi_only_downloads", false))
            assertEquals(false, prefs.getBoolean("autoplay", true))
            assertEquals("untouched-media", prefs.getString("downloaded_tracks", null))
            assertNull(restored.ratingSummary)
        } finally {
            document.delete()
        }
    }

    private fun assertFalseMediaInDocument(text: String) {
        assertTrue("downloaded_tracks" !in text && "untouched-media" !in text)
    }
}
