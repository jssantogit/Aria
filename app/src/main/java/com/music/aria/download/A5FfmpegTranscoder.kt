package com.music.aria.download

import java.io.File
import java.util.function.BooleanSupplier

/** JNI interface to the FFmpeg encoders bundled with the application. */
internal object A5FfmpegTranscoder {
    private val loaded: Boolean = runCatching {
        System.loadLibrary("ffmpegJNI")
    }.isSuccess

    fun hasEncoder(name: String): Boolean = loaded && runCatching {
        nativeHasEncoder(name)
    }.getOrDefault(false)

    fun transcode(
        source: File,
        output: File,
        encoder: String,
        muxer: String,
        bitrateKbps: Int,
        isCancelled: () -> Boolean,
    ) {
        check(loaded) { "Bundled FFmpeg conversion library is unavailable" }
        nativeTranscode(
            source.absolutePath,
            output.absolutePath,
            encoder,
            muxer,
            bitrateKbps,
            BooleanSupplier { isCancelled() },
        )
    }

    private external fun nativeHasEncoder(name: String): Boolean

    private external fun nativeTranscode(
        inputPath: String,
        outputPath: String,
        encoder: String,
        muxer: String,
        bitrateKbps: Int,
        cancellation: BooleanSupplier,
    )
}
