package com.music.aria.download

import com.music.aria.data.lyrics.EmbeddedLyrics
import com.music.aria.data.lyrics.LrcLib
import com.music.aria.data.lyrics.toEnhancedLrc
import com.music.aria.data.lyrics.toLrc
import com.music.aria.data.remote.EmbeddedArt
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/** Reads only bounded metadata regions from the verified lossless source. */
internal object A5SourceMediaMetadata {
    private const val MAX_LYRIC_HEADER = 8 * 1024 * 1024

    fun artwork(file: File): MediaTagger.Artwork? {
        if (!file.isFile || file.length() < 12L) return null
        val reader = object : EmbeddedArt.Reader {
            override val size: Long get() = file.length()
            override fun read(offset: Long, length: Int): ByteArray {
                if (offset < 0L || length !in 1..EmbeddedArt.MAX_PICTURE_BYTES || offset >= size)
                    return ByteArray(0)
                val count = minOf(length.toLong(), size - offset).toInt()
                return RandomAccessFile(file, "r").use { input ->
                    input.seek(offset)
                    ByteArray(count).also(input::readFully)
                }
            }
        }
        val picture = EmbeddedArt.extract(reader) ?: return null
        return MediaTagger.Artwork(picture.bytes, picture.mime)
    }

    /** Prefer fresh opted-in lyrics; source LRC is the offline fallback. */
    fun embeddedLyrics(file: File): LyricsTag.Embeddable? {
        if (!file.isFile || file.length() <= 0L) return null
        val bytes = runCatching { file.inputStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var remaining = MAX_LYRIC_HEADER
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (count <= 0) break
                output.write(buffer, 0, count)
                remaining -= count
            }
            output.toByteArray()
        } }.getOrNull() ?: return null
        val raw = EmbeddedLyrics.fromBytes(bytes)?.takeIf(String::isNotBlank) ?: return null
        val lines = LrcLib.parseLrc(raw).filter { it.text.isNotBlank() }
        val plain = lines.toLrc().takeIf(String::isNotBlank) ?: return null
        val enhanced = lines.toEnhancedLrc().takeIf { it.isNotBlank() && it != plain }
        return LyricsTag.Embeddable(plain, enhanced)
    }
}
