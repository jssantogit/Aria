package com.music.aria.acquisition.a0

import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaFormat
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.aria.data.settings.DownloadConversionFormat
import com.music.aria.download.A4CatalogAcquisitionReference
import com.music.aria.download.A5PlatformAudioConversion
import com.music.aria.download.A5FfmpegTranscoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest

/** Exercises the encoders actually linked into the installed APK, using synthetic PCM only. */
@RunWith(AndroidJUnit4::class)
class A5FfmpegConversionSmokeTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun bundledEncodersTranscodeLosslessPcmAndRetainCanonicalTags() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val original = File.createTempFile("aria-a5-source-", ".wav", context.cacheDir)
        val sourceBytes = assets.open("acquisition-tag-fixtures/tone.wav").use { it.readBytes() }
        original.writeBytes(sourceBytes)
        val sourceDigest = sha256(sourceBytes)
        val cover = ByteArrayOutputStream().use { output ->
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
                eraseColor(android.graphics.Color.MAGENTA)
                compress(Bitmap.CompressFormat.PNG, 100, output)
                recycle()
            }
            output.toByteArray()
        }
        val artwork = com.music.aria.download.MediaTagger.Artwork(cover, "image/png")
        val reference = A4CatalogAcquisitionReference(
            "FFmpeg conversion tone", "Aria fixture", "Synthetic test", "Aria fixture",
            2000L, 2, 1, false, "EP", "2024", null, genres = listOf("Test"),
        )
        val expected = DownloadConversionFormat.entries.toSet()
        assertEquals("Every selected format must have a bundled encoder; ${A5FfmpegTranscoder.diagnosticSummary()}", expected,
            A5PlatformAudioConversion.availableFormats().toSet())

        val stages = mutableMapOf<DownloadConversionFormat, MutableSet<A5PlatformAudioConversion.Stage>>()
        try {
            for (format in DownloadConversionFormat.entries) {
                val encoded = A5PlatformAudioConversion.convert(
                    source = original,
                    outputDirectory = context.cacheDir,
                    format = format,
                    bitrateKbps = format.defaultBitrateKbps,
                    onStage = { stage, _ -> stages.getOrPut(format) { mutableSetOf() }.add(stage) },
                )
                var tagged: A5PlatformAudioConversion.Output? = null
                try {
                    tagged = A5PlatformAudioConversion.tag(
                        encoded, format, reference, artwork = artwork, isCancelled = { false },
                    )
                    assertEquals(format.extension, tagged.extension)
                    assertNotEquals(sourceDigest, tagged.sha256)
                    assertEquals(sourceDigest, sha256(original.readBytes()))
                    val extractor = MediaExtractor()
                    try {
                        extractor.setDataSource(tagged.file.absolutePath)
                        val track = (0 until extractor.trackCount).firstOrNull { index ->
                            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                                ?.equals(format.encoderMime, ignoreCase = true) == true
                        }
                        assertTrue("${format.id}: expected MIME ${format.encoderMime}", track != null)
                        val mediaFormat = extractor.getTrackFormat(checkNotNull(track))
                        assertEquals(48_000, mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                        assertEquals(2, mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        assertTrue(mediaFormat.getLong(MediaFormat.KEY_DURATION) > 0L)
                    } finally {
                        extractor.release()
                    }
                    val metadata = MediaMetadataRetriever()
                    try {
                        metadata.setDataSource(tagged.file.absolutePath)
                        assertEquals(format.id, "FFmpeg conversion tone", metadata.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_TITLE))
                        when (format) {
                            DownloadConversionFormat.MP3, DownloadConversionFormat.AAC_M4A ->
                                assertTrue("${format.id}: embedded cover is missing",
                                    metadata.embeddedPicture != null)
                            DownloadConversionFormat.VORBIS_OGG, DownloadConversionFormat.OPUS ->
                                assertTrue("${format.id}: Ogg cover metadata is missing",
                                    tagged.file.readBytes().containsBytes("METADATA_BLOCK_PICTURE".toByteArray()))
                        }
                    } finally {
                        metadata.release()
                    }
                } finally {
                    tagged?.file?.delete()
                    encoded.file.delete()
                }
            }
            for (format in DownloadConversionFormat.entries) {
                assertTrue(stages[format].orEmpty().containsAll(setOf(
                    A5PlatformAudioConversion.Stage.ENCODED,
                    A5PlatformAudioConversion.Stage.VERIFIED,
                    A5PlatformAudioConversion.Stage.DIGESTED,
                )))
            }
            assertFalse("source fixture must remain untouched", sha256(original.readBytes()) != sourceDigest)
        } finally {
            original.delete()
        }
    }

    @Test fun lossyInputIsRejectedWithoutChangingSourceOrLeavingOutput() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val source = File.createTempFile("aria-a5-lossy-", ".mp3", context.cacheDir)
        source.writeBytes(assets.open("acquisition-tag-fixtures/tone.mp3").use { it.readBytes() })
        val before = sha256(source.readBytes())
        val conversionFilesBefore = context.cacheDir.listFiles()
            .orEmpty().count { it.name.startsWith("aria-convert-") }
        try {
            var rejected = false
            try {
                A5PlatformAudioConversion.convert(
                    source, context.cacheDir, DownloadConversionFormat.AAC_M4A, 256,
                )
            } catch (_: IOException) {
                rejected = true
            }
            assertTrue("lossy input must not be transcoded", rejected)
            assertEquals(before, sha256(source.readBytes()))
            assertEquals(conversionFilesBefore, context.cacheDir.listFiles()
                .orEmpty().count { it.name.startsWith("aria-convert-") })
        } finally {
            source.delete()
        }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun ByteArray.containsBytes(needle: ByteArray): Boolean =
        indices.any { start -> start + needle.size <= size &&
            needle.indices.all { offset -> this[start + offset] == needle[offset] } }
}
