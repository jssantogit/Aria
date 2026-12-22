package com.music.aria.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class CatalogMetadataRecordingLabelTest {
    private val id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    @Test fun offlineMetadataLabelDoesNotClaimPlayableAsset() {
        val label = CatalogMetadataRecordingLabel(id, "UFO (ATTENTION)", "SAY MY NAME")
        assertTrue(validCatalogMetadataRecordingLabel(label))
        assertEquals(listOf(label),
            decodeCatalogMetadataRecordingLabels(encodeCatalogMetadataRecordingLabels(listOf(label))))
        val unavailable = metadataOnlyUnavailablePlaylistRow(id, label)
        assertEquals("UFO (ATTENTION)", unavailable.title)
        assertFalse(unavailable.isAvailablePlaylistMember())
        assertTrue(V2DisplayRow(id, "Local recording", "Artist").isAvailablePlaylistMember())
    }

    @Test fun savedUnavailableMembershipKeepsLabelUnderOriginalRequestedId() {
        val other = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        val labels = mapOf(id to CatalogMetadataRecordingLabel(id, "Saved title", "Saved artist"),
            other to CatalogMetadataRecordingLabel(other, "Other title", "Other artist"))
        val row = savedPlaylistUnavailableRow(id, labels)
        assertEquals(id, row.id)
        assertEquals("Saved title", row.title)
        assertFalse(row.isAvailablePlaylistMember())
        assertEquals("Gravação indisponível", savedPlaylistUnavailableRow(id, labels - id).title)
    }

    @Test fun fabricatedIdsOrIncorrectLabelKeyCannotImpersonateVerifiedCatalog() {
        assertFalse(validCatalogMetadataRecordingLabel(
            CatalogMetadataRecordingLabel("https://musicbrainz.org/recording/$id", "Song", "Artist")))
        assertEquals("Gravação indisponível",
            metadataOnlyUnavailablePlaylistRow(id, CatalogMetadataRecordingLabel(
                "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "Wrong", "Artist")).title)
    }
    @Test fun singleAndBatchWritesUseTheSameValidatedMerge() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val first = CatalogMetadataRecordingLabel(id, "First", "Artist")
        val updated = first.copy(title = "Updated")
        val other = CatalogMetadataRecordingLabel("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "Other", "Artist")
        val a = CatalogMetadataRecordingLabelRepository(context.getSharedPreferences("single-label-test", 0))
        val b = CatalogMetadataRecordingLabelRepository(context.getSharedPreferences("batch-label-test", 0))
        assertTrue(a.rememberLabel(first))
        assertTrue(a.rememberLabel(other))
        assertTrue(a.rememberLabel(updated))
        assertTrue(b.rememberLabels(listOf(first, other)))
        assertTrue(b.rememberLabels(listOf(updated)))
        assertEquals(listOf(other, updated), a.labels.value)
        assertEquals(a.labels.value, b.labels.value)
        assertFalse(a.rememberLabel(updated.copy(title = "")))
        assertEquals(b.labels.value, a.labels.value)
    }
}
