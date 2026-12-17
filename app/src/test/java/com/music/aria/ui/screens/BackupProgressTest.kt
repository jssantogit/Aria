package com.music.aria.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupProgressTest {
    @Test fun progressCountsOnlyDurableSuccessesOfSelectedItems() {
        val original = BackupProgress.selected(listOf("a", "b", "c", "d"))
        val started = original.started("a").started("not-selected")
        assertEquals(0, started.percent)
        assertEquals(BackupItemState.RUNNING, started.items["a"])
        assertEquals(BackupItemState.WAITING, started.items["b"])
        val partial = started.completed("not-selected", true)
            .completed("a", true).completed("a", false).completed("b", false)
            .completed("c", true).completed("d", true)
        assertEquals(75, partial.percent)
        assertEquals(4, partial.items.size)
        assertEquals(BackupItemState.FAILED, partial.items["b"])
        assertFalse(partial.finished)
        assertTrue(partial.finish().finished)
        assertEquals(75, partial.finish().percent)
    }

    @Test fun finishingWithoutPersistenceCallbackCannotReportSuccess() {
        val transfer = BackupProgress.selected(listOf(1, 2)).started(2).completed(1, true).finish()
        assertEquals(50, transfer.percent)
        assertEquals(BackupItemState.FAILED, transfer.items[2])
        assertEquals(transfer, transfer.completed(2, true))
        val notStarted = BackupProgress.selected(listOf(1)).finish()
        assertEquals(0, notStarted.percent)
    }
}
