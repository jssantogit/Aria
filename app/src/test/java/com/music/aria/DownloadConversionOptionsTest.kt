package com.music.aria

import com.music.aria.data.settings.DownloadConversionFormat
import com.music.aria.data.settings.DownloadConversionOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadConversionOptionsTest {
    @Test fun conversionIsOptInAndPreservesOriginalByDefault() {
        val defaults = DownloadConversionOptions()

        assertFalse(defaults.enabled)
        assertTrue(defaults.keepOriginal)
        assertEquals(DownloadConversionFormat.AAC_M4A, defaults.format)
        assertEquals(256, defaults.bitrateKbps)
    }

    @Test fun eachOutputUsesItsOwnSupportedBitrateSetAndDefault() {
        DownloadConversionFormat.entries.forEach { format ->
            val options = DownloadConversionOptions().withFormat(format)

            assertEquals(format.defaultBitrateKbps, options.bitrateKbps)
            assertTrue(format.bitrateChoices.contains(options.bitrateKbps))
            assertTrue(format.extension.isNotBlank())
            assertTrue(format.encoderMime.startsWith("audio/"))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun unsupportedBitrateCannotBePersistedAsAnOption() {
        DownloadConversionOptions(
            enabled = true,
            format = DownloadConversionFormat.OPUS,
            bitrateKbps = 320,
        )
    }

    @Test fun unknownStoredFormatFallsBackToAACM4A() {
        assertEquals(DownloadConversionFormat.AAC_M4A, DownloadConversionFormat.parse("unknown"))
    }
}
