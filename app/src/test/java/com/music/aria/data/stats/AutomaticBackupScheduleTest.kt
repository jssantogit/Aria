package com.music.aria.data.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class AutomaticBackupScheduleTest {
    @Test fun defaultsDailyAndKeepsLegacyOrSavedFrequency() {
        assertEquals(24, AutomaticBackupSchedule.frequency(0, null))
        assertEquals(12, AutomaticBackupSchedule.frequency(12, null))
        assertEquals(168, AutomaticBackupSchedule.frequency(0, 168))
        assertEquals(24, AutomaticBackupSchedule.frequency(9, 6))
    }

    @Test fun onlyAnEnabledScheduleWithAValidFolderRuns() {
        assertEquals(0, AutomaticBackupSchedule.activeHours(false, true, 12))
        assertEquals(0, AutomaticBackupSchedule.activeHours(true, false, 24))
        assertEquals(168, AutomaticBackupSchedule.activeHours(true, true, 168))
    }
}
