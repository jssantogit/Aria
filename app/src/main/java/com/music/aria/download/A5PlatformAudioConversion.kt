package com.music.aria.download

import android.media.MediaExtractor
import android.media.MediaFormat
import com.music.aria.acquisition.a0.A0ObservedTransferLimits
import com.music.aria.data.settings.DownloadConversionFormat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** FFmpeg-backed encoder. A format is offered only when its bundled encoder exists. */
internal object A5PlatformAudioConversion {
    data class Output(val file: File, val bytes: Long, val sha256: String, val extension: String)
    enum class Stage { STARTED, ENCODED, VERIFIED, DIGESTED, TAGGED }

    private fun encoderName(target: DownloadConversionFormat): String = when (target) {
        DownloadConversionFormat.MP3 -> "libmp3lame"
        DownloadConversionFormat.AAC_M4A -> "aac"
        DownloadConversionFormat.VORBIS_OGG -> "libvorbis"
        DownloadConversionFormat.OPUS -> "libopus"
    }

    private fun muxerName(target: DownloadConversionFormat): String = when (target) {
        DownloadConversionFormat.MP3 -> "mp3"
        DownloadConversionFormat.AAC_M4A -> "ipod"
        DownloadConversionFormat.VORBIS_OGG, DownloadConversionFormat.OPUS -> "ogg"
    }

    fun availableFormats(): List<DownloadConversionFormat> = DownloadConversionFormat.entries
        .filter { A5FfmpegTranscoder.hasEncoder(encoderName(it)) }

    fun supportedBitrates(target: DownloadConversionFormat): List<Int> =
        if (target in availableFormats()) target.bitrateChoices else emptyList()

    /** Decode a local, already verified lossless receipt and encode to a private temporary file. */
    fun convert(
        source: File,
        outputDirectory: File,
        format: DownloadConversionFormat,
        bitrateKbps: Int,
        onStage: (Stage, Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): Output {
        require(format in availableFormats()) { "No compatible Android encoder is available" }
        require(bitrateKbps in supportedBitrates(format)) { "Selected encoder does not support this bitrate" }
        if (!source.isFile || source.length() !in A0ObservedTransferLimits.MIN_AUDIO_BYTES..
            A0ObservedTransferLimits.MAX_AUDIO_BYTES) throw IOException("Invalid private audio source")
        if (!hasLosslessAudioHeader(source))
            throw IOException("Only verified FLAC or PCM WAV sources can be converted")
        if (!outputDirectory.isDirectory && !outputDirectory.mkdirs())
            throw IOException("Private conversion directory unavailable")
        val output = File.createTempFile("aria-convert-", ".partial", outputDirectory)
        try {
            var stageStartedAt = android.os.SystemClock.elapsedRealtime()
            encode(source, output, format, bitrateKbps, isCancelled)
            onStage(Stage.ENCODED, android.os.SystemClock.elapsedRealtime() - stageStartedAt)
            stageStartedAt = android.os.SystemClock.elapsedRealtime()
            active(isCancelled)
            val size = output.length()
            if (size !in A0ObservedTransferLimits.MIN_AUDIO_BYTES..A0ObservedTransferLimits.MAX_AUDIO_BYTES)
                throw IOException("Encoded audio size is invalid")
            verifyEncodedOutput(output,format,isCancelled)
            onStage(Stage.VERIFIED, android.os.SystemClock.elapsedRealtime() - stageStartedAt)
            stageStartedAt = android.os.SystemClock.elapsedRealtime()
            val digest = MessageDigest.getInstance("SHA-256")
            output.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    active(isCancelled)
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > 0) digest.update(buffer, 0, count)
                }
            }
            onStage(Stage.DIGESTED, android.os.SystemClock.elapsedRealtime() - stageStartedAt)
            return Output(output, size, digest.digest().joinToString("") { "%02x".format(it) }, format.extension)
        } catch (error: Exception) {
            output.delete()
            throw error
        }
    }

    /** Reopen the actual container and walk its encoded samples before it can reach A2. */
    private fun verifyEncodedOutput(
        file:File,
        format:DownloadConversionFormat,
        isCancelled:()->Boolean,
    ) {
        val expectedMime=format.encoderMime
        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track=(0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                    ?.equals(expectedMime,true)==true
            } ?:throw IOException("Encoded output container/codec does not match selection")
            val trackFormat=extractor.getTrackFormat(track)
            if(!trackFormat.containsKey(MediaFormat.KEY_DURATION) ||
                trackFormat.getLong(MediaFormat.KEY_DURATION)<=0L)
                throw IOException("Encoded output duration is unavailable")
            extractor.selectTrack(track)
            val buffer=ByteBuffer.allocate(1024*1024)
            var samples=0
            var previousTime: Long? = null
            var hasPresentationSample=false
            while(true) {
                active(isCancelled)
                buffer.clear()
                val size=extractor.readSampleData(buffer,0)
                if(size<0)break
                if(size==0 || size>buffer.capacity() || extractor.sampleTrackIndex!=track)
                    throw IOException("Encoded output sample is invalid")
                val time=extractor.sampleTime
                if(previousTime!=null && time<previousTime)
                    throw IOException("Encoded output timestamps are not monotonic for ${format.id}")
                // Lossy encoders may expose a short leading priming interval.
                // Require monotonic timestamps, bound preroll to 200 ms, and
                // require actual presentation samples at or after time zero.
                if(time<0) {
                    if(time < -200_000L || hasPresentationSample)
                        throw IOException("Encoded output ${format.id} timestamp $time is outside valid preroll")
                } else {
                    hasPresentationSample=true
                }
                previousTime=time
                if(++samples>400_000)throw IOException("Encoded output sample count exceeds safety limit")
                extractor.advance()
            }
            if(samples==0 || !hasPresentationSample)
                throw IOException("Encoded output contains no presentation samples")
        } finally {
            runCatching { extractor.release() }
        }
    }

    /** Apply canonical text and cover to the encoded derivative before publication. */
    fun tag(
        output: Output,
        format: DownloadConversionFormat,
        reference: A4CatalogAcquisitionReference,
        artwork: MediaTagger.Artwork?,
        lyrics: LyricsTag.Embeddable? = null,
        onStage: (Stage, Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean,
    ): Output {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val receipt=com.music.aria.acquisition.a0.A0VerifiedByteStager.Receipt(
            output.file,output.bytes,output.sha256,output.extension)
        val prepared=when(format) {
            DownloadConversionFormat.MP3 -> A4PrivateMp3Tags.prepare(
                receipt,output.extension,reference,artwork?.bytes,artwork?.mime,lyrics,isCancelled)
            DownloadConversionFormat.VORBIS_OGG,DownloadConversionFormat.OPUS ->
                A4PrivateOggTags.prepare(receipt,output.extension,reference,
                    artwork?.bytes,artwork?.mime,lyrics,isCancelled)
            DownloadConversionFormat.AAC_M4A -> tagM4a(output,reference,artwork,lyrics,isCancelled)
        } ?: throw IOException("Canonical metadata could not be written to converted audio")
        onStage(Stage.TAGGED, android.os.SystemClock.elapsedRealtime() - startedAt)
        return Output(prepared.file,prepared.byteCount,prepared.sha256Hex,output.extension)
    }

    private fun tagM4a(
        output: Output,
        reference: A4CatalogAcquisitionReference,
        artwork: MediaTagger.Artwork?,
        lyrics: LyricsTag.Embeddable?,
        isCancelled: () -> Boolean,
    ): A4PrivateFlacTags.Prepared? {
        // Mp4Tagger's current structural rewrite is byte-array based. Bound its
        // peak heap use and retain the lossless source when a larger file arrives.
        if (output.bytes > 24L * 1024 * 1024) return null
        active(isCancelled)
        val original=output.file.readBytes()
        val rewritten=Mp4Tagger.tag(
            Mp4Sidx.ensure(original),reference.title,reference.artist,reference.album,
            lyrics?.plain,artwork?.bytes,coverIsPng=artwork?.mime=="image/png",
            wordLyrics=lyrics?.enhanced)
        if (rewritten === original || rewritten.contentEquals(original)) return null
        val file=File.createTempFile("aria-m4a-tag-",".partial",output.file.parentFile)
        try {
            FileOutputStream(file).use { stream -> stream.write(rewritten);stream.fd.sync() }
            val digest=MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer=ByteArray(64*1024)
                while(true) {
                    active(isCancelled)
                    val count=input.read(buffer)
                    if(count<0)break
                    if(count>0)digest.update(buffer,0,count)
                }
            }
            return A4PrivateFlacTags.Prepared(file,file.length(),
                digest.digest().joinToString("") { "%02x".format(it) })
        } catch (error:Exception) {
            file.delete()
            throw error
        }
    }

    private fun encode(
        source: File,
        output: File,
        target: DownloadConversionFormat,
        bitrateKbps: Int,
        isCancelled: () -> Boolean,
    ) {
        A5FfmpegTranscoder.transcode(
            source = source,
            output = output,
            encoder = encoderName(target),
            muxer = muxerName(target),
            bitrateKbps = bitrateKbps,
            isCancelled = isCancelled,
        )
        active(isCancelled)
    }

    /** The scratch-file suffix is not authoritative; inspect the actual lossless header. */
    private fun hasLosslessAudioHeader(file: File): Boolean = runCatching {
        val bytes = file.inputStream().use { input ->
            val header = ByteArray(minOf(file.length(), 64L * 1024L).toInt())
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                if (count <= 0) break
                offset += count
            }
            if (offset == header.size) header else header.copyOf(offset)
        }
        fun ascii(at: Int, value: String) = at >= 0 && at + value.length <= bytes.size &&
            value.indices.all { bytes[at + it].toInt().toChar() == value[it] }
        fun u8(at: Int) = bytes[at].toInt() and 0xff
        fun le16(at: Int) = u8(at) or (u8(at + 1) shl 8)
        fun le32(at: Int) = u8(at).toLong() or (u8(at + 1).toLong() shl 8) or
            (u8(at + 2).toLong() shl 16) or (u8(at + 3).toLong() shl 24)
        if (ascii(0, "fLaC")) {
            if (bytes.size < 42 || (u8(4) and 0x7f) != 0 || u8(5) != 0 ||
                u8(6) != 0 || u8(7) != 34) return@runCatching false
            val sampleRate = (u8(18) shl 12) or (u8(19) shl 4) or (u8(20) ushr 4)
            val channels = ((u8(20) ushr 1) and 7) + 1
            val bitDepth = (((u8(20) and 1) shl 4) or (u8(21) ushr 4)) + 1
            sampleRate in 8_000..384_000 && channels in 1..8 && bitDepth in 8..32
        } else if (ascii(0, "RIFF") && ascii(8, "WAVE")) {
            var offset = 12
            var found = false
            while (!found && offset + 8 <= bytes.size) {
                val size = le32(offset + 4)
                if (size > bytes.size - offset - 8L) break
                if (ascii(offset, "fmt ")) {
                    if (size < 16) break
                    val encoding = le16(offset + 8)
                    val channels = le16(offset + 10)
                    val sampleRate = le32(offset + 12)
                    val bitDepth = le16(offset + 22)
                    found = encoding == 1 && channels in 1..8 &&
                        sampleRate in 8_000L..384_000L && bitDepth in setOf(16, 24, 32)
                    break
                }
                offset += (8L + size + (size and 1L)).toInt()
            }
            found
        } else false
    }.getOrDefault(false)

    private fun active(isCancelled: () -> Boolean) {
        if (isCancelled() || Thread.currentThread().isInterrupted)
            throw IOException("Audio conversion cancelled")
    }
}
