package com.music.aria.diagnostics

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

internal enum class MainThreadStallSeverity(val wireName: String) {
    MODERATE("moderate"),
    SEVERE("severe"),
    CRITICAL("critical"),
}

internal data class MainThreadStallObservation(
    val durationNanos: Long,
    val severity: MainThreadStallSeverity,
)

/**
 * Pure bounded state machine: one continuous above-threshold episode produces one
 * observation, emitted only after the main thread recovers. Sampling a long stall
 * therefore never creates an event storm.
 */
internal class MainThreadStallState(
    private val thresholdNanos: Long,
) {
    init {
        require(thresholdNanos > 0L) { "thresholdNanos must be greater than zero" }
    }

    private var worstDelayNanos: Long? = null

    fun sample(delayNanos: Long): MainThreadStallObservation? {
        require(delayNanos >= 0L) { "delayNanos must not be negative" }
        if (delayNanos >= thresholdNanos) {
            worstDelayNanos = maxOf(worstDelayNanos ?: 0L, delayNanos)
            return null
        }

        val recoveredDelay = worstDelayNanos ?: return null
        worstDelayNanos = null
        return MainThreadStallObservation(
            durationNanos = recoveredDelay,
            severity = severityFor(recoveredDelay),
        )
    }

    companion object {
        fun severityFor(durationNanos: Long): MainThreadStallSeverity = when {
            durationNanos >= CRITICAL_NANOS -> MainThreadStallSeverity.CRITICAL
            durationNanos >= SEVERE_NANOS -> MainThreadStallSeverity.SEVERE
            else -> MainThreadStallSeverity.MODERATE
        }

        private const val SEVERE_NANOS = 500_000_000L
        private const val CRITICAL_NANOS = 1_000_000_000L
    }
}

/** A bounded symbolic stack, never arguments, file paths or user payloads. */
internal fun stallStackSummary(frames: Array<StackTraceElement>): String =
    frames.take(12).joinToString(" | ") { frame -> "${frame.className}.${frame.methodName}" }
        .take(1200)

/**
 * Capture-aware process watchdog. A main-thread heartbeat is observed from a dedicated
 * lightweight worker. Diagnostics are emitted only when a stalled episode recovers,
 * never from the main thread and never once per heartbeat while it remains blocked.
 */
internal object MainThreadStallDetector {
    private const val HEARTBEAT_INTERVAL_MILLIS = 100L
    private const val STALL_THRESHOLD_NANOS = 250_000_000L

    private val installLock = Any()
    private class Run(val worker: HandlerThread, val main: Handler, val samplerHandler: Handler,
                      val captureOnly: Boolean) {
        lateinit var heartbeat: Runnable
        lateinit var sampler: Runnable
    }
    @Volatile private var running: Run? = null

    /** Debug preserves its existing always-on watchdog; release is opt-in. */
    fun install() = start(captureOnly = false)

    fun captureChanged(active: Boolean) {
        if (active) {
            start(captureOnly = true)
        } else synchronized(installLock) {
            running?.takeIf { it.captureOnly }?.let(::stopLocked)
        }
    }

    private fun stopLocked(run: Run) {
        if (running !== run) return
        running = null
        run.main.removeCallbacks(run.heartbeat)
        run.samplerHandler.removeCallbacks(run.sampler)
        run.worker.quitSafely()
    }

    private fun start(captureOnly: Boolean) = synchronized(installLock) {
        if (running != null) return@synchronized
        val mainHandler = Handler(Looper.getMainLooper())
        val workerThread = HandlerThread("main-thread-stall-watchdog").apply { start() }
        val workerHandler = Handler(workerThread.looper)
        val run = Run(workerThread, mainHandler, workerHandler, captureOnly)
        val state = MainThreadStallState(STALL_THRESHOLD_NANOS)
        val lastMainHeartbeatNanos = AtomicLong(SystemClock.elapsedRealtimeNanos())
        run.heartbeat = object : Runnable {
            override fun run() {
                if (running !== run) return
                lastMainHeartbeatNanos.set(SystemClock.elapsedRealtimeNanos())
                if (running === run) mainHandler.postDelayed(this, HEARTBEAT_INTERVAL_MILLIS)
            }
        }
        run.sampler = object : Runnable {
            private var capturedStack: String? = null
            override fun run() {
                if (running !== run) return
                if (run.captureOnly && !Diagnostics.captureStatus().active) {
                    synchronized(installLock) { stopLocked(run) }
                    return
                }
                val now = SystemClock.elapsedRealtimeNanos()
                val delay = (now - lastMainHeartbeatNanos.get()).coerceAtLeast(0L)
                if (delay >= STALL_THRESHOLD_NANOS && capturedStack == null) {
                    capturedStack = runCatching {
                        stallStackSummary(Looper.getMainLooper().thread.stackTrace)
                    }.getOrDefault("")
                }
                state.sample(delay)?.let { observation ->
                    if (running === run) Diagnostics.event(
                        category = DiagnosticCategory.UI,
                        name = "main_thread_stall",
                        level = DiagnosticLevel.WARN,
                        durationNanos = observation.durationNanos,
                        metadata = mapOf("severity" to observation.severity.wireName) +
                            RuntimeUiStallCorrelation.metadata(now) +
                            mapOf("mainStack" to capturedStack.orEmpty()),
                    )
                    capturedStack = null
                }
                if (running === run) workerHandler.postDelayed(this, HEARTBEAT_INTERVAL_MILLIS)
            }
        }
        running = run
        mainHandler.post(run.heartbeat)
        workerHandler.postDelayed(run.sampler, HEARTBEAT_INTERVAL_MILLIS)
    }
}
