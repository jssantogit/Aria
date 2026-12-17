package com.music.aria.download

import java.io.File
import java.util.function.BooleanSupplier

/** JNI interface to the FFmpeg encoders bundled with the application. */
internal object A5FfmpegTranscoder {
    private val loadAttempt = runCatching { System.loadLibrary("ffmpegJNI") }
    private val loaded: Boolean = loadAttempt.isSuccess
    private val loadFailure: Throwable? = loadAttempt.exceptionOrNull()
    @Volatile private var nativeLookupFailure: Throwable? = null
    private val encoderChecks = mutableListOf<String>()

    fun hasEncoder(name: String): Boolean {
        if (!loaded) {
            recordCheck("$name=library-unavailable")
            return false
        }
        return try {
            nativeHasEncoder(name).also { recordCheck("$name=$it") }
        } catch (error: Throwable) {
            nativeLookupFailure = error
            recordCheck("$name=error:${error.javaClass.simpleName}:${error.message}")
            false
        }
    }

    @Synchronized
    private fun recordCheck(value: String) {
        encoderChecks += value
    }

    @Synchronized
    fun diagnosticSummary(): String {
        val loadError = loadFailure
        if (loadError != null) {
            return "FFmpeg library load failed: ${loadError.javaClass.simpleName}: ${loadError.message}"
        }
        val lookupError = nativeLookupFailure
        if (lookupError != null) {
            return "FFmpeg JNI encoder lookup failed: ${lookupError.javaClass.simpleName}: ${lookupError.message}; checks=${encoderChecks.joinToString()}"
        }
        return "FFmpeg library loaded; encoder checks=${encoderChecks.joinToString()}"
    }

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
