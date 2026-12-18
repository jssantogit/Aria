package com.music.aria.ui.screens

import com.music.aria.data.stats.BackupComponent
import com.music.aria.data.stats.BackupSource
import com.music.aria.data.stats.ParsedRatings
import com.music.aria.data.stats.PortableRating
import com.music.aria.data.stats.PreparedBackup
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAmsSearchOptInTest {
    private val source = PreparedBackup(
        BackupSource.SYMFONIUM,
        ratings = ParsedRatings(listOf(PortableRating("RECORDING", 4.0)), symfonium = true),
    )

    @Test fun offerRequiresSelectedSymfoniumRatingsAndStartsUnchecked() {
        val restore = BackupOperationState(
            operation = BackupOperation.RESTORE,
            selectedMask = BackupComponent.RATINGS.bit,
            document = source,
        )
        assertTrue(restore.canOfferAmsSearch)
        assertFalse(restore.searchUnknownAmsReleases)
        assertFalse(restore.copy(selectedMask = 0).canOfferAmsSearch)
        assertFalse(restore.copy(document = source.copy(source = BackupSource.ARIA)).canOfferAmsSearch)
        assertFalse(restore.copy(document = null).canOfferAmsSearch)
        assertFalse(restore.copy(operation = BackupOperation.CREATE).canOfferAmsSearch)
    }
}
