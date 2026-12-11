package com.music.aria.diagnostics

import java.io.File
import java.io.FileOutputStream

/**
 * Bounded on-device storage for an explicitly enabled diagnostic capture.
 *
 * Retains a bounded number of chronological capture segments. Crash and export files are separate so a crash survives a
 * capture rotation and an export is stable while Android's sharesheet reads it.
 */
class DiagnosticFileStore(
    private val rootDir: File,
    private val maxCaptureBytes: Long,
    private val maxCaptureSegments: Int = 2,
) {
    init {
        require(maxCaptureBytes > 0L) { "maxCaptureBytes must be greater than zero" }
        require(maxCaptureSegments in 2..64)
    }

    private val lock = Any()
    private var rotationsSinceOpen = 0L

    /** Observable known rotation count since store construction, not across restarts. */
    val captureRotationsSinceOpen: Long
        get() = synchronized(lock) { rotationsSinceOpen }

    fun appendCapture(line: String) {
        synchronized(lock) {
            ensureRoot()
            val current = currentCaptureFile()
            val bytes = boundedLineBytes(line)
            if (current.exists() && current.length() + bytes.size > maxCaptureBytes) {
                rotateCaptureLocked()
            }
            FileOutputStream(current, true).use { output -> output.write(bytes) }
        }
    }

    fun writeLastCrash(contents: String) {
        synchronized(lock) {
            ensureRoot()
            val target = lastCrashFile()
            val temp = rootDir.resolve("last-crash.tmp")
            temp.writeText(contents)
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
    }

    fun createExport(
        metadataLines: List<String>,
        recentEventLines: List<String>,
        fileName: String,
        reportV2Input: DiagnosticReportV2Input? = null,
        includeJsonl: Boolean = false,
        incidentReport: DiagnosticIncidentTriage? = null,
        performanceReport: List<DiagnosticBottleneckSummary> = emptyList(),
        catalogCoverReport: List<String> = emptyList(),
    ): File = synchronized(lock) {
        ensureRoot()
        val exports = exportsDir().apply { mkdirs() }
        val export = exports.resolve(safeFileName(fileName))
        export.bufferedWriter().use { writer ->
            writer.appendLine("Aria diagnostics report")
            writer.appendLine()
            writer.appendLine("[metadata]")
            metadataLines.forEach { writer.appendLine(safeSharedText(it)) }
            writer.appendLine()
            writer.appendLine("[recent-events]")
            recentEventLines.forEach { writer.appendLine(safeSharedText(it)) }

            val capture = captureFilesLocked()
            val capturedLines = ArrayList<String>()
            var reportInputChars = 0L
            var reportOmittedLines = 0L
            writer.appendLine()
            writer.appendLine("[persisted-capture]")
            if (capture.isEmpty()) {
                writer.appendLine("<none>")
            } else {
                capture.forEach { file ->
                    writer.appendLine("--- ${file.name} ---")
                    file.forEachLine { raw ->
                        // Old persisted logs may predate D1's ingress sanitization.
                        val safe = safeSharedText(raw)
                        writer.appendLine(safe)
                        if (reportV2Input != null) {
                            // The full sanitized capture is streamed to disk; the derived
                            // report must not materialize the entire 128 MiB capture in RAM.
                            if (reportInputChars + safe.length <= MAX_REPORT_INPUT_CHARS && capturedLines.size < MAX_REPORT_INPUT_LINES) {
                                capturedLines.add(safe)
                                reportInputChars += safe.length
                            } else reportOmittedLines++
                        }
                    }
                }
            }

            writer.appendLine()
            writer.appendLine("[last-crash]")
            val crash = lastCrashFile()
            if (crash.isFile) {
                crash.forEachLine { writer.appendLine(safeSharedText(it)) }
            } else {
                writer.appendLine("<none>")
            }

            // Existing TXT section layout remains intact; v2 is an additive
            // deterministic, bounded audit view of the same locked file snapshot.
            reportV2Input?.let { input ->
                val report = DiagnosticReportV2.build(input, capturedLines)
                writer.appendLine()
                writer.appendLine("[report-v2]")
                writer.append(report.toHumanText())
                writer.appendLine("derived_report_omitted_capture_lines=$reportOmittedLines")
                writer.appendLine("derived_report_scope=" + if (reportOmittedLines == 0L) "all_retained" else "bounded_prefix_plus_recent_memory")
                if (includeJsonl) {
                    writer.appendLine()
                    writer.appendLine("[events-jsonl-v2]")
                    writer.append(report.toJsonl())
                }
            }
            incidentReport?.let { report ->
                writer.appendLine()
                writer.appendLine("[incident-triage-v3]")
                report.toHumanLines().forEach { writer.appendLine(safeSharedText(it)) }
                writer.appendLine()
                writer.appendLine("[incidents-jsonl-v3]")
                report.toJsonl().lineSequence().filter(String::isNotBlank).forEach {
                    writer.appendLine(safeSharedText(it))
                }
            }
            if (catalogCoverReport.isNotEmpty()) {
                writer.appendLine()
                writer.appendLine("[catalog-cover-art-v1]")
                catalogCoverReport.take(12).forEach { writer.appendLine(safeSharedText(it)) }
            }
            if (performanceReport.isNotEmpty()) {
                writer.appendLine()
                writer.appendLine("[measured-bottlenecks-v0]")
                writer.appendLine("source=observed_trace_spans_only")
                writer.appendLine("critical_path_proven=false")
                performanceReport.take(32).forEach { sample ->
                    writer.appendLine(safeSharedText(
                        "feature=${sample.feature} operation=${sample.operation} phase=${sample.phase}" +
                            " count=${sample.sampleCount} max_ns=${sample.maxObservedNanos}" +
                            " p50_ns=${sample.p50Nanos?.toString() ?: "insufficient"}" +
                            " p95_ns=${sample.p95Nanos?.toString() ?: "insufficient"}" +
                            " percentile_evidence=${sample.percentileEvidence.name.lowercase()}" +
                            " samples_dropped=${sample.samplesDropped}"
                    ))
                }
            }
        }
        pruneExportsLocked()
        export
    }

    fun clear() {
        synchronized(lock) {
            if (!rootDir.exists()) return
            rootDir.listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    fun captureFiles(): List<File> = synchronized(lock) { captureFilesLocked() }

    fun exportFiles(): List<File> = synchronized(lock) {
        exportsDir().listFiles()?.filter(File::isFile)?.sortedBy(File::getName).orEmpty()
    }

    fun currentCaptureFile(): File = rootDir.resolve("capture.log")

    fun lastCrashFile(): File = rootDir.resolve("last-crash.log")

    private fun archivedCaptureFile(age: Int): File = if (age == 1) {
        rootDir.resolve("capture.previous.log")
    } else rootDir.resolve("capture.previous.$age.log")

    private fun exportsDir(): File = rootDir.resolve("exports")

    private fun ensureRoot() {
        if (!rootDir.exists() && !rootDir.mkdirs() && !rootDir.isDirectory) {
            error("Unable to create diagnostics directory: ${rootDir.absolutePath}")
        }
    }

    private fun rotateCaptureLocked() {
        val current = currentCaptureFile()
        if (!current.exists()) return
        rotationsSinceOpen++
        val oldest = archivedCaptureFile(maxCaptureSegments - 1)
        if (oldest.exists()) check(oldest.delete()) { "Cannot remove oldest diagnostic segment" }
        for (age in (maxCaptureSegments - 2) downTo 1) {
            val source = archivedCaptureFile(age)
            if (source.exists()) moveSegment(source, archivedCaptureFile(age + 1))
        }
        moveSegment(current, archivedCaptureFile(1))
    }

    private fun moveSegment(source: File, target: File) {
        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
            check(source.delete()) { "Cannot remove rotated diagnostic segment" }
        }
    }

    private fun captureFilesLocked(): List<File> =
        ((maxCaptureSegments - 1 downTo 1).map(::archivedCaptureFile) + currentCaptureFile())
            .filter(File::isFile)

    private fun pruneExportsLocked() {
        val reports = exportsDir().listFiles()?.filter(File::isFile).orEmpty()
        reports
            .sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            .dropLast(MAX_EXPORT_FILES)
            .forEach(File::delete)
    }

    private fun boundedLineBytes(line: String): ByteArray {
        val terminated = if (line.endsWith('\n')) line else "$line\n"
        val bytes = terminated.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxCaptureBytes) return bytes
        // Reserve a newline and stop before any incomplete UTF-8 codepoint.
        // The old byte slice could leave an invalid multibyte suffix and
        // produce an unterminated, unparsable forensic event.
        var end = (maxCaptureBytes - 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return bytes.copyOf(end) + byteArrayOf('\n'.code.toByte())
    }

    /**
     * Last outbound boundary, including legacy on-disk content recorded before D1.
     * This intentionally favors privacy over preserving historic unsalted UUID
     * trace identifiers; current causal flowId/parentSpanId use safe ref_ tokens.
     */
    private fun safeSharedText(line: String): String =
        DiagnosticSanitizer.freeText(line)
            .replace("\r", "\\r")
            .replace("\n", "\\n")

    private fun safeFileName(requested: String): String {
        val sanitized = requested
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.')
        return sanitized.ifBlank { "diagnostics.txt" }
    }

    private companion object {
        const val MAX_EXPORT_FILES = 3
        const val MAX_REPORT_INPUT_CHARS = 4L * 1024L * 1024L
        const val MAX_REPORT_INPUT_LINES = 16_384
    }
}
