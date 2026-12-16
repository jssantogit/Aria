package com.music.aria.data.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCenterFormatTest {
    private val rating = PortableRating("RECORDING", 4.5, id = "recording-1")
    private val month = StoredBucket(month = "2026-12")

    @Test fun fullBackupPreservesAllThreeIndependentComponents() {
        val decoded = BackupCenterFormat.decode(BackupCenterFormat.encode(ModularBackupFile(
            settings = mapOf("custom" to Backup.PrefValue.of(true)!!),
            listening = listOf(month),
            ratings = listOf(rating),
        )))
        assertEquals(BackupComponent.all, decoded.available)
        assertEquals(true, decoded.settings?.get("custom")?.decoded())
        assertEquals(listOf(month), decoded.listening)
        assertEquals(listOf(rating), decoded.ratings?.ratings)
    }

    @Test fun ratingsOnlyCannotReplaceSettingsOrReplay() {
        val decoded = BackupCenterFormat.decode(BackupCenterFormat.encode(ModularBackupFile(ratings = listOf(rating))))
        assertEquals(setOf(BackupComponent.RATINGS), decoded.available)
        assertEquals(null, decoded.settings)
        assertEquals(null, decoded.listening)
        assertEquals(1, decoded.count(BackupComponent.RATINGS))
    }

    @Test fun explicitlyEmptyComponentIsNotAnOmittedComponent() {
        val decoded = BackupCenterFormat.decode(BackupCenterFormat.encode(ModularBackupFile(listening = emptyList())))
        assertEquals(setOf(BackupComponent.REPLAY), decoded.available)
        assertEquals(emptyList<StoredBucket>(), decoded.listening)
        assertEquals(null, decoded.ratings)
    }

    @Test fun oldAriaAndBitChordBackupsRemainSelectable() {
        for (app in listOf("aria", "bitchord")) {
            val decoded = BackupCenterFormat.decode("""{"app":"$app","version":1,"settings":{},"listening":[]}""")
            assertEquals(setOf(BackupComponent.SETTINGS, BackupComponent.REPLAY), decoded.available)
            assertEquals(BackupSource.ARIA, decoded.source)
        }
    }

    @Test fun nativeRatingsDocumentsStillImport() {
        val decoded = BackupCenterFormat.decode(RatingsBackupFormat.encode(listOf(rating)))
        assertEquals(setOf(BackupComponent.RATINGS), decoded.available)
        assertEquals(listOf(rating), decoded.ratings?.ratings)
    }

    @Test fun SymfoniumIsRatingsOnlyAndReportsOriginalSource() {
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
            """{"app":"aria","kind":"backup","version":3,"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":2}""",
            """{"app":"aria","kind":"backup","version":2,"settings":null,"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":2,"settings":{"a":{"type":"int","value":"bad"}},"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":2,"listening":[{"month":"bad"}],"ratings":[]}""",
            """{"app":"aria","kind":"backup","version":2,"listening":[{"month":"2026-12"},{"month":"2026-12"}],"settings":{}}""",
            """{"app":"aria","kind":"backup","version":2,"ratings":[{"type":"RECORDING","value":0,"id":"example"}],"settings":{}}""",
        )
        invalid.forEach { assertTrue(it, runCatching { BackupCenterFormat.decode(it) }.isFailure) }
    }

    @Test fun emptySelectionIsNotAnExportAndMaskDoesNotSelectUnknownComponents() {
        assertTrue(runCatching { BackupCenterFormat.encode(ModularBackupFile()) }.isFailure)
        assertTrue(BackupComponent.selection(0).isEmpty())
        assertEquals(BackupComponent.all, BackupComponent.selection(BackupComponent.allMask))
        assertEquals(setOf(BackupComponent.RATINGS), BackupComponent.selection(BackupComponent.RATINGS.bit or 128))
        assertFalse(BackupComponent.SETTINGS in BackupComponent.selection(BackupComponent.RATINGS.bit))
    }
}
