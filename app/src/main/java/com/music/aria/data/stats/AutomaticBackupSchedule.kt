package com.music.aria.data.stats

internal object AutomaticBackupSchedule {
    const val DAILY = 24
    val frequencies = listOf(12, DAILY, 168)

    fun frequency(legacyHours: Int, savedHours: Int?): Int =
        savedHours?.takeIf { it in frequencies } ?: legacyHours.takeIf { it in frequencies } ?: DAILY

    fun activeHours(enabled: Boolean, grantValid: Boolean, preferredHours: Int): Int =
        if (enabled && grantValid && preferredHours in frequencies) preferredHours else 0
}
