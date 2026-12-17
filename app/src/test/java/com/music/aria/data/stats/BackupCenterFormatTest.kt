package com.music.aria.data.stats

import com.music.aria.data.listening.ListeningEventType
import com.music.aria.data.listening.PlaybackEndCause
import com.music.aria.data.listening.SelectionIntent
import com.music.aria.data.listening.SelectionOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCenterFormatTest {
    private val rating = PortableRating("RECORDING", 4.5, id = "recording-1")
    private val repeat = PortableListeningEvent("repeat-id", "session-1", 0, 5, "recording-1", 1,
        ListeningEventType.PLAYBACK_STARTED, null, 20, null, SelectionIntent.REPLAY, SelectionOrigin.QUEUE)
    private val skip = repeat.copy(id = "skip-id", occurredAt = 2, type = ListeningEventType.PLAYBACK_SKIPPED_EARLY,
        endCause = PlaybackEndCause.NEXT, listenedDurationMs = 1)
    private fun pref(value: Any) = requireNotNull(Backup.PrefValue.of(value))

    @Test fun allSevenPortableComponentsRoundTripAndReplayIsNeverWritten() {
        val file = ModularBackupFile(
            playlists = PortablePlaylists(normal = listOf(PortableNormalPlaylist("list-1", "Example", listOf("recording-1")))),
            ratings = listOf(rating), repeats = listOf(repeat), skips = listOf(skip),
            appearance = mapOf("theme_mode" to pref("DARK")),
            playback = mapOf("repeat_mode" to pref(1)),
            downloads = mapOf("wifi_only_downloads" to pref(true)),
        )
        val raw = BackupCenterFormat.encode(file)
        assertFalse(raw.contains("\"listening\""))
        assertFalse(raw.contains("\"settings\""))
        val decoded = BackupCenterFormat.decode(raw)
        assertEquals(BackupComponent.all, decoded.available)
        assertEquals(file.playlists, decoded.playlists)
        assertEquals(listOf(rating), decoded.ratings?.ratings)
        assertEquals(listOf(repeat), decoded.repeats)
        assertEquals(listOf(skip), decoded.skips)
        assertEquals(mapOf(BackupComponent.APPEARANCE to file.appearance, BackupComponent.PLAYBACK to file.playback,
            BackupComponent.DOWNLOADS to file.downloads), decoded.settings)
    }

    @Test fun onlyPresentComponentsAreSelectableEvenIfEmpty() {
        val decoded = BackupCenterFormat.decode(BackupCenterFormat.encode(ModularBackupFile(
            ratings = listOf(rating), skips = emptyList(),
        )))
        assertEquals(setOf(BackupComponent.RATINGS, BackupComponent.SKIPS), decoded.available)
        assertTrue(decoded.settings.isEmpty())
        assertEquals(null, decoded.repeats)
        assertEquals(emptyList<PortableListeningEvent>(), decoded.skips)
        assertEquals(1, decoded.count(BackupComponent.RATINGS))
    }

    @Test fun oldAriaAndBitChordBackupsKeepReplayReadableWithoutFabricatingEvents() {
        for (app in listOf("aria", "bitchord")) {
            val decoded = BackupCenterFormat.decode("""{"app":"$app","version":1,
                "settings":{"theme_mode":{"type":"string","value":"LIGHT"},"listenbrainz_token":{"type":"string","value":"not-portable"},
                   "audio_quality":{"type":"string","value":"HIGH"}},
                "listening":[{"month":"2026-12","tracks":[{"id":"legacy","plays":4}]}]}""")
            assertEquals(setOf(BackupComponent.APPEARANCE, BackupComponent.PLAYBACK), decoded.available)
            assertEquals(mapOf("audio_quality_wifi" to pref("HIGH"), "audio_quality_cellular" to pref("HIGH")),
                decoded.settings[BackupComponent.PLAYBACK])
            assertEquals(4, decoded.listening?.single()?.tracks?.single()?.plays)
            assertEquals(setOf("theme_mode"), decoded.settings[BackupComponent.APPEARANCE]?.keys)
            assertEquals(null, decoded.repeats)
            assertEquals(null, decoded.skips)
        }
        val listeningOnly = BackupCenterFormat.decode("""{"app":"aria","version":2,"kind":"backup","listening":[{"month":"2026-12"}]}""")
        assertTrue(listeningOnly.available.isEmpty())
        assertEquals("2026-12", listeningOnly.listening?.single()?.month)
    }

    @Test fun nativeRatingsAndSymfoniumDocumentsStillImportAsRatingsOnly() {
        val native = BackupCenterFormat.decode(RatingsBackupFormat.encode(listOf(rating)))
        assertEquals(setOf(BackupComponent.RATINGS), native.available)
        assertEquals(listOf(rating), native.ratings?.ratings)
        val decoded = BackupCenterFormat.decode("""[
            {"providerId":1,"providerUuid":"example",
             "songs":[{"file":"Music/Album/Track.mp3","externalId":"content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2FAlbum%2FTrack.mp3","userRating":9}],
             "albums":[],"artists":[],"genres":[]}
        ]""")
        assertEquals(BackupSource.SYMFONIUM, decoded.source)
        assertEquals(setOf(BackupComponent.RATINGS), decoded.available)
        assertEquals(listOf(PortableRating("RECORDING", 4.5, paths = listOf("Music/Album/Track.mp3"))), decoded.ratings?.ratings)
    }

    @Test fun entireFileIsValidatedBeforeAnySelection() {
        val invalid = listOf(
            """{"app":"aria","kind":"backup","version":4,"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":2}""",
            """{"app":"aria","kind":"backup","version":2,"settings":null,"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":2,"settings":{"a":{"type":"int","value":"bad"}},"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":2,"listening":[{"month":"bad"}],"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":2,"listening":[{"month":"2026-12"},{"month":"2026-12"}],"settings":{}}""",
            """{"app":"aria","kind":"backup","version":2,"ratings":[{"type":"RECORDING","value":0,"id":"example"}],"settings":{}}""",
            """{"app":"aria","kind":"backup","version":3,"playback":{"listenbrainz_token":{"type":"string","value":"excluded"}},"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":3,"playback":{"repeat_mode":{"type":"int","value":"42"}},"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":3,"listening":[],"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":3,"appearance":{"theme_mode":{"type":"string","value":"NOT_A_THEME"}}}""",
        )
        invalid.forEach { assertTrue(it, runCatching { BackupCenterFormat.decode(it) }.isFailure) }
        assertTrue(runCatching { BackupCenterFormat.encode(ModularBackupFile(repeats = listOf(skip))) }.isFailure)
        assertTrue(runCatching { BackupCenterFormat.encode(ModularBackupFile(
            repeats = listOf(repeat), skips = listOf(skip.copy(id = repeat.id)),
        )) }.isFailure)
    }

    @Test fun emptySelectionIsNotAnExportAndMaskDoesNotSelectUnknownComponents() {
        assertTrue(runCatching { BackupCenterFormat.encode(ModularBackupFile()) }.isFailure)
        assertTrue(BackupComponent.selection(0).isEmpty())
        assertEquals(BackupComponent.all, BackupComponent.selection(BackupComponent.allMask))
        assertEquals(setOf(BackupComponent.RATINGS), BackupComponent.selection(BackupComponent.RATINGS.bit or 1 or 2 or (1 shl 20)))
    }
}
