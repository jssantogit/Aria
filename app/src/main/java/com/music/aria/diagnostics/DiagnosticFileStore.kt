package com.music.aria.diagnostics

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
    private val crashLock = Any()
    private val exportLock = Any()
    private var rotationsSinceOpen = 0L
    private var evictionsSinceOpen = 0L
    val captureEvictionsSinceOpen: Long get() = synchronized(lock) { evictionsSinceOpen }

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
        synchronized(crashLock) {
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
        prune: Boolean = true,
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
            synchronized(crashLock) {
                val crash = lastCrashFile()
                if (crash.isFile) {
                    crash.forEachLine { writer.appendLine(safeSharedText(it)) }
                } else {
                    writer.appendLine("<none>")
                }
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
        if (prune) pruneExportsLocked()
        export
    }

    /**
     * Hold a single bounded snapshot while streaming the report and JSONL.
     * Only the recent ring's keys are kept in memory to remove its overlap
     * with the persisted stream. No full-capture JSON array or string.
     */
    fun createZipExport(
        metadataLines: List<String>,
        recentEventLines: List<String>,
        fileName: String,
        reportV2Input: DiagnosticReportV2Input,
        incidentReport: DiagnosticIncidentTriage? = null,
        performanceReport: List<DiagnosticBottleneckSummary> = emptyList(),
        catalogCoverReport: List<String> = emptyList(),
        acquisitionEventLines:List<String> = emptyList(),
    ): File = synchronized(exportLock) {
        // Rotated segments are immutable and can be hard-linked into a private
        // snapshot. Copy the active segment (at most one segment of bytes).
        // Compression then runs without holding the live writer or crash lock.
        val snapshotRoot = rootDir.resolve("export-snapshot")
        check(!snapshotRoot.exists() || snapshotRoot.deleteRecursively()) { "Cannot remove stale export snapshot" }
        val snapshot = DiagnosticFileStore(snapshotRoot, maxCaptureBytes, maxCaptureSegments)
        try {
            synchronized(lock) {
                snapshot.ensureRoot()
                for (source in captureFilesLocked()) {
                    val target = snapshotRoot.resolve(source.name)
                    if (source == currentCaptureFile()) source.copyTo(target)
                    else {
                        try {
                            Files.createLink(target.toPath(), source.toPath())
                        } catch (_: java.io.IOException) {
                            source.copyTo(target, overwrite = true)
                        } catch (_: UnsupportedOperationException) {
                            source.copyTo(target, overwrite = true)
                        } catch (_: SecurityException) {
                            source.copyTo(target, overwrite = true)
                        }
                    }
                }
                snapshot.rotationsSinceOpen = rotationsSinceOpen
                snapshot.evictionsSinceOpen = evictionsSinceOpen
                synchronized(crashLock) {
                    if (lastCrashFile().isFile) lastCrashFile().copyTo(snapshot.lastCrashFile())
                }
            }
            val archive = snapshot.writeSnapshotZip(metadataLines, recentEventLines, fileName,
                reportV2Input.copy(captureRotations = snapshot.rotationsSinceOpen,
                    captureEvictions = snapshot.evictionsSinceOpen),
                incidentReport, performanceReport, catalogCoverReport, acquisitionEventLines)
            synchronized(lock) {
                val target = exportsDir().apply { mkdirs() }.resolve(safeFileName(fileName))
                check(archive.renameTo(target)) { "Could not publish diagnostics ZIP" }
                pruneExportsLocked()
                target
            }
        } finally {
            snapshotRoot.deleteRecursively()
        }
    }

    private fun writeSnapshotZip(
        metadataLines: List<String>,
        recentEventLines: List<String>,
        fileName: String,
        reportV2Input: DiagnosticReportV2Input,
        incidentReport: DiagnosticIncidentTriage?,
        performanceReport: List<DiagnosticBottleneckSummary>,
        catalogCoverReport: List<String>,
        acquisitionEventLines:List<String>,
    ): File = synchronized(lock) {
        ensureRoot()
        val target = exportsDir().apply { mkdirs() }.resolve(safeFileName(fileName))
        val tempZip = rootDir.resolve("diagnostics-export.tmp")
        val reportName = "export-" + java.util.UUID.randomUUID() + ".txt"
        val txt = exportsDir().resolve(reportName)
        try {
            createExport(metadataLines, recentEventLines, reportName, reportV2Input,
                incidentReport = incidentReport, performanceReport = performanceReport,
                catalogCoverReport = catalogCoverReport, prune = false)
            ZipOutputStream(tempZip.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("report.txt"))
                txt.inputStream().buffered().use { it.copyTo(zip) }
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("events.jsonl"))
                val recentKeys = reportV2Input.recentEvents.map { it.sessionId to it.sequence }.toHashSet()
                val observedRecent = hashSetOf<Pair<String, Long>>()
                var unparsed = 0L
                var capturedEvents = 0L
                var memoryOnlyEvents = 0L
                var overlap = 0L
                val summary = DiagnosticCatalogSummary()
                fun writeEvent(raw: String, recent: Boolean) {
                    val safe = safeSharedText(raw)
                    val parsed = DiagnosticReportV2.parseCapture(safe)
                    if (parsed == null) {
                        unparsed++
                        return
                    }
                    val key = parsed.sessionId to parsed.sequence
                    if (recent && key in observedRecent) { overlap++; return }
                    if (recent) memoryOnlyEvents++ else capturedEvents++
                    if (!recent && key in recentKeys) observedRecent.add(key)
                    val event = if (recent) parsed.copy(source = "memory") else parsed
                    val attributes = catalogDecisionAttributes(safe, event.name)
                    summary.observe(event.name, attributes)
                    val line = event.toJsonLine(attributes)
                    zip.write((line + "\n").toByteArray(Charsets.UTF_8))
                }
                captureFilesLocked().forEach { file -> file.forEachLine { writeEvent(it, false) } }
                recentEventLines.forEach { writeEvent(it, true) }
                zip.closeEntry()
                // Independent, bounded recent acquisition history plus all
                // retained persisted acquisition events. No generic log
                // traffic can obscure the original tap/queue failure.
                zip.putNextEntry(ZipEntry("acquisition-trace.txt"))
                val acquisitionKeys=acquisitionEventLines.mapNotNull {
                    DiagnosticReportV2.parseCapture(safeSharedText(it))?.let { row -> row.sessionId to row.sequence }
                }.toHashSet()
                val observedAcquisition=hashSetOf<Pair<String,Long>>()
                fun writeAcquisition(raw:String,recent:Boolean) {
                    val safe=safeSharedText(raw)
                    val row=DiagnosticReportV2.parseCapture(safe) ?:return
                    if(row.name!="soulseek_acquisition_v1")return
                    val key=row.sessionId to row.sequence
                    if(recent && key in observedAcquisition)return
                    if(!recent && key in acquisitionKeys)observedAcquisition.add(key)
                    zip.write((safe+"\n").toByteArray(Charsets.UTF_8))
                }
                captureFilesLocked().forEach { file -> file.forEachLine { line ->
                    if(line.contains("soulseek_acquisition_v1"))writeAcquisition(line,false)
                } }
                acquisitionEventLines.forEach { writeAcquisition(it,true) }
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("catalog-summary.txt"))
                zip.write(summary.render().toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("integrity.txt"))
                zip.write(("unparsed_jsonl_lines=$unparsed\n" +
                    "capture_segments_evicted_since_process_start=$evictionsSinceOpen\n" +
                    "capture_rotations_since_process_start=$rotationsSinceOpen\n" +
                    "writer_rejected_before_snapshot=${reportV2Input.rejectedWrites}\n" +
                    "writer_failures_before_snapshot=${reportV2Input.ioFailures ?: "unknown"}\n" +
                    "flush_complete_before_snapshot=${reportV2Input.flushComplete}\n" +
                    "recent_ring_evictions=${reportV2Input.evictedMemoryEvents}\n" +
                    "persisted_events=$capturedEvents\n" +
                    "memory_only_events=$memoryOnlyEvents\n" +
                    "deduplicated_memory_overlap=$overlap\n" +
                    "note=ring evictions alone do not establish persisted-capture loss\n" +
                    "note=report.txt contains retained lines including unparsed legacy events\n")
                    .toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            check(tempZip.renameTo(target)) { "Could not publish diagnostics ZIP" }
            txt.delete()
            pruneExportsLocked()
            target
        } finally {
            txt.delete()
            tempZip.delete()
        }
    }

    fun clear() {
        synchronized(exportLock) {
            synchronized(lock) {
                synchronized(crashLock) {
                    if (!rootDir.exists()) return
                    rootDir.listFiles()?.forEach { it.deleteRecursively() }
                }
            }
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
        if (oldest.exists()) {
            check(oldest.delete()) { "Cannot remove oldest diagnostic segment" }
            evictionsSinceOpen++
        }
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
