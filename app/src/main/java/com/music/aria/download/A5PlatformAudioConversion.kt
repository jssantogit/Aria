package com.music.aria.download

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.music.aria.acquisition.a0.A0ObservedTransferLimits
import com.music.aria.data.settings.DownloadConversionFormat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Device-backed encoder. A format is offered only when Android advertises a matching encoder. */
internal object A5PlatformAudioConversion {
    data class Output(val file: File, val bytes: Long, val sha256: String, val extension: String)

    fun availableFormats(): List<DownloadConversionFormat> {
        return DownloadConversionFormat.entries.filter { target ->
            (target != DownloadConversionFormat.OPUS && target != DownloadConversionFormat.VORBIS_OGG ||
                Build.VERSION.SDK_INT >= 29) && supportedBitrates(target).isNotEmpty()
        }
    }

    fun supportedBitrates(target: DownloadConversionFormat): List<Int> {
        if ((target==DownloadConversionFormat.OPUS || target==DownloadConversionFormat.VORBIS_OGG) &&
            Build.VERSION.SDK_INT<29) return emptyList()
        val infos=runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }
            .getOrDefault(emptyArray())
        val ranges=infos.filter { info -> info.isEncoder && info.supportedTypes.any {
            it.equals(target.encoderMime,true)
        } }.mapNotNull { info -> runCatching {
            info.getCapabilitiesForType(target.encoderMime).encoderCapabilities.bitrateRange
        }.getOrNull() }
        return target.bitrateChoices.filter { bitrate -> ranges.any { it.contains(bitrate*1000) } }
    }

    /** Decode a local, already verified lossless receipt and encode to a private temporary file. */
    fun convert(
        source: File,
        outputDirectory: File,
        format: DownloadConversionFormat,
        bitrateKbps: Int,
        isCancelled: () -> Boolean = { false },
    ): Output {
        require(format in availableFormats()) { "No compatible Android encoder is available" }
        require(bitrateKbps in supportedBitrates(format)) { "Selected encoder does not support this bitrate" }
        if (!source.isFile || source.length() !in A0ObservedTransferLimits.MIN_AUDIO_BYTES..
            A0ObservedTransferLimits.MAX_AUDIO_BYTES) throw IOException("Invalid private audio source")
        if (!outputDirectory.isDirectory && !outputDirectory.mkdirs())
            throw IOException("Private conversion directory unavailable")
        val output = File.createTempFile("aria-convert-", ".partial", outputDirectory)
        try {
            encode(source, output, format, bitrateKbps, isCancelled)
            active(isCancelled)
            val size = output.length()
            if (size !in A0ObservedTransferLimits.MIN_AUDIO_BYTES..A0ObservedTransferLimits.MAX_AUDIO_BYTES)
                throw IOException("Encoded audio size is invalid")
            verifyEncodedOutput(output,format,isCancelled)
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
            var previousTime=-1L
            while(true) {
                active(isCancelled)
                buffer.clear()
                val size=extractor.readSampleData(buffer,0)
                if(size<0)break
                if(size==0 || size>buffer.capacity() || extractor.sampleTrackIndex!=track)
                    throw IOException("Encoded output sample is invalid")
                val time=extractor.sampleTime
                if(time<0 || (previousTime>=0 && time<previousTime))
                    throw IOException("Encoded output timestamps are invalid")
                previousTime=time
                if(++samples>400_000)throw IOException("Encoded output sample count exceeds safety limit")
                extractor.advance()
            }
            if(samples==0)throw IOException("Encoded output contains no samples")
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
        isCancelled: () -> Boolean,
    ): Output {
        val receipt=com.music.aria.acquisition.a0.A0VerifiedByteStager.Receipt(
            output.file,output.bytes,output.sha256,output.extension)
        val prepared=when(format) {
            DownloadConversionFormat.MP3 -> A4PrivateMp3Tags.prepare(
                receipt,output.extension,reference,isCancelled,artwork?.bytes,artwork?.mime)
            DownloadConversionFormat.VORBIS_OGG,DownloadConversionFormat.OPUS ->
                A4PrivateOggTags.prepare(receipt,output.extension,reference,isCancelled,
                    artwork?.bytes,artwork?.mime)
            DownloadConversionFormat.AAC_M4A -> tagM4a(output,reference,artwork,isCancelled)
        } ?: throw IOException("Canonical metadata could not be written to converted audio")
        return Output(prepared.file,prepared.byteCount,prepared.sha256Hex,output.extension)
    }

    private fun tagM4a(
        output: Output,
        reference: A4CatalogAcquisitionReference,
        artwork: MediaTagger.Artwork?,
        isCancelled: () -> Boolean,
    ): A4PrivateFlacTags.Prepared? {
        // Mp4Tagger's current structural rewrite is byte-array based. Bound its
        // peak heap use and retain the lossless source when a larger file arrives.
        if (output.bytes > 24L * 1024 * 1024) return null
        active(isCancelled)
        val original=output.file.readBytes()
        val rewritten=Mp4Tagger.tag(
            Mp4Sidx.ensure(original),reference.title,reference.artist,reference.album,null,
            artwork?.bytes,coverIsPng=artwork?.mime=="image/png")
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
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var outputTrack = -1
        var rawOutput: FileOutputStream? = null
        try {
            extractor.setDataSource(source.absolutePath)
            val inputTrack = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No decodable audio track")
            extractor.selectTrack(inputTrack)
            val inputFormat = extractor.getTrackFormat(inputTrack)
            val inputMime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("Audio source format missing")
            val prefix=source.inputStream().use { input ->
                val bytes=ByteArray(12)
                var count=0
                while(count<bytes.size) {
                    val read=input.read(bytes,count,bytes.size-count)
                    if(read<0)break
                    if(read>0)count+=read
                }
                bytes.copyOf(count)
            }
            val flac=inputMime.equals("audio/flac",true) &&
                prefix.size>=4 && prefix.copyOfRange(0,4).contentEquals("fLaC".toByteArray())
            val pcmWav=inputMime.equals("audio/raw",true) && prefix.size>=12 &&
                prefix.copyOfRange(0,4).contentEquals("RIFF".toByteArray()) &&
                prefix.copyOfRange(8,12).contentEquals("WAVE".toByteArray())
            if (!flac && !pcmWav) throw IOException("Only verified FLAC or PCM WAV sources can be converted")
            val rate = inputFormat.intOrNull(MediaFormat.KEY_SAMPLE_RATE)
                ?: throw IOException("Audio source sample rate missing")
            val channels = inputFormat.intOrNull(MediaFormat.KEY_CHANNEL_COUNT)
                ?: throw IOException("Audio source channel count missing")
            if(channels !in 1..2)throw IOException("Only mono or stereo sources can be converted safely")

            decoder = MediaCodec.createDecoderByType(inputMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val encodedFormat = MediaFormat.createAudioFormat(target.encoderMime, rate, channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024)
                if (target == DownloadConversionFormat.AAC_M4A)
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }
            encoder = MediaCodec.createEncoderByType(target.encoderMime)
            encoder.configure(encodedFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

            when (target) {
                DownloadConversionFormat.MP3 -> rawOutput = FileOutputStream(output)
                DownloadConversionFormat.AAC_M4A -> muxer = MediaMuxer(
                    output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                DownloadConversionFormat.OPUS, DownloadConversionFormat.VORBIS_OGG -> {
                    if (Build.VERSION.SDK_INT < 29) throw IOException("Ogg muxing requires Android 10 or newer")
                    muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
                }
            }
            encoder.start()

            val decoderInfo = MediaCodec.BufferInfo()
            val encoderInfo = MediaCodec.BufferInfo()
            var extractorDone = false
            var decoderDone = false
            var encoderInputDone = false
            var encoderDone = false
            var pendingPcm: ByteArray? = null
            var pendingTimeUs = 0L
            var writtenSamples = 0
            var idleLoops = 0
            var decodedPcmFormatVerified = false

            while (!encoderDone) {
                active(isCancelled)
                var progressed = false
                if (!extractorDone) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index)
                            ?: throw IOException("Decoder input buffer unavailable")
                        buffer.clear()
                        val count = extractor.readSampleData(buffer, 0)
                        if (count < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            extractorDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, count, extractor.sampleTime.coerceAtLeast(0), 0)
                            extractor.advance()
                        }
                        progressed = true
                    }
                }
                if (pendingPcm != null) {
                    val index = encoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = encoder.getInputBuffer(index)
                            ?: throw IOException("Encoder input buffer unavailable")
                        val pcm = requireNotNull(pendingPcm)
                        if (pcm.size > buffer.capacity()) throw IOException("Decoded PCM buffer exceeds encoder input")
                        buffer.clear()
                        buffer.put(pcm)
                        encoder.queueInputBuffer(index, 0, pcm.size, pendingTimeUs, 0)
                        pendingPcm = null
                        progressed = true
                    }
                } else if (decoderDone && !encoderInputDone) {
                    val index = encoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        encoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        encoderInputDone = true
                        progressed = true
                    }
                } else if (!decoderDone) {
                    val index = decoder.dequeueOutputBuffer(decoderInfo, 10_000)
                    when {
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val pcmFormat=decoder.outputFormat
                            val decodedRate=pcmFormat.intOrNull(MediaFormat.KEY_SAMPLE_RATE)
                            val decodedChannels=pcmFormat.intOrNull(MediaFormat.KEY_CHANNEL_COUNT)
                            val encoding=pcmFormat.intOrNull(MediaFormat.KEY_PCM_ENCODING)
                                ?:android.media.AudioFormat.ENCODING_PCM_16BIT
                            if(encoding!=android.media.AudioFormat.ENCODING_PCM_16BIT ||
                                decodedRate!=rate || decodedChannels!=channels)
                                throw IOException("Decoder PCM format would require an unsupported conversion")
                            decodedPcmFormatVerified=true
                            progressed = true
                        }
                        index >= 0 -> {
                            if (decoderInfo.size > 0) {
                                if(!decodedPcmFormatVerified || decoderInfo.size%(channels*2)!=0)
                                    throw IOException("Decoder PCM output format is not verified")
                                val buffer = decoder.getOutputBuffer(index)
                                    ?: throw IOException("Decoder output buffer unavailable")
                                val copy = buffer.duplicate().apply {
                                    position(decoderInfo.offset)
                                    limit(decoderInfo.offset + decoderInfo.size)
                                }
                                pendingPcm = ByteArray(copy.remaining()).also(copy::get)
                                pendingTimeUs = decoderInfo.presentationTimeUs.coerceAtLeast(0)
                            }
                            if (decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decoderDone = true
                            decoder.releaseOutputBuffer(index, false)
                            progressed = true
                        }
                    }
                }

                val encoded = encoder.dequeueOutputBuffer(encoderInfo, 10_000)
                when {
                    encoded == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = encoder.outputFormat
                        muxer?.let { writer ->
                            outputTrack = writer.addTrack(outputFormat)
                            writer.start()
                            muxerStarted = true
                        }
                        progressed = true
                    }
                    encoded >= 0 -> {
                        val data = encoder.getOutputBuffer(encoded)
                        if (encoderInfo.size > 0 && encoderInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val encodedData=data ?: throw IOException("Encoder output buffer unavailable")
                            if (muxer != null) {
                                if (!muxerStarted || outputTrack < 0) throw IOException("Muxer track was not initialized")
                                muxer.writeSampleData(outputTrack, encodedData, encoderInfo)
                            } else {
                                val bytes=encodedData.duplicate().apply {
                                    position(encoderInfo.offset)
                                    limit(encoderInfo.offset+encoderInfo.size)
                                }
                                val chunk = ByteArray(bytes.remaining()).also(bytes::get)
                                rawOutput?.write(chunk)
                            }
                            writtenSamples++
                        }
                        encoderDone = encoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        encoder.releaseOutputBuffer(encoded, false)
                        progressed = true
                    }
                }
                if (progressed) idleLoops = 0 else if (++idleLoops > 5000)
                    throw IOException("Audio conversion stalled")
            }
            if (writtenSamples == 0) throw IOException("Encoder produced no audio samples")
        } catch (error: Exception) {
            throw if (error is IOException) error else IOException("Audio conversion failed", error)
        } finally {
            runCatching { decoder?.stop() }
            runCatching { encoder?.stop() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { rawOutput?.fd?.sync() }
            runCatching { rawOutput?.close() }
            runCatching { muxer?.release() }
            runCatching { encoder?.release() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun MediaFormat.intOrNull(key: String): Int? =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

    private fun active(isCancelled: () -> Boolean) {
        if (isCancelled() || Thread.currentThread().isInterrupted)
            throw IOException("Audio conversion cancelled")
    }
}
