package com.music.aria.diagnostics

import java.nio.file.Files
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test

class DiagnosticSnapshotExportTest {
    @Test fun rotatedSnapshotPreservesAllSegmentsAndDoesNotChangeLiveCapture() {
        val dir = Files.createTempDirectory("aria-snapshot").toFile()
        try {
            val store = DiagnosticFileStore(dir, 8L, 4)
            repeat(6) { store.appendCapture("row%03d".format(java.util.Locale.ROOT, it)) }
            store.writeLastCrash("last crash")
            val before = store.captureFiles().map { it.name to it.readText() }
            val zip = store.createZipExport(emptyList(), emptyList(), "snapshot.zip",
                DiagnosticReportV2Input(emptyList(), true, 0, 0))
            ZipFile(zip).use { archive ->
                val report = archive.getInputStream(archive.getEntry("report.txt")).bufferedReader().use { it.readText() }
                val integrity = archive.getInputStream(archive.getEntry("integrity.txt")).bufferedReader().use { it.readText() }
                for (i in 2..5) assertTrue(report.contains("row%03d".format(java.util.Locale.ROOT, i)))
                assertFalse(report.contains("row000"))
                assertTrue(report.contains("last crash"))
                assertTrue(integrity.contains("capture_segments_evicted_since_process_start=2"))
            }
            assertEquals(before, store.captureFiles().map { it.name to it.readText() })
            assertFalse(dir.resolve("export-snapshot").exists())
            store.appendCapture("row006")
            assertEquals("row006", store.currentCaptureFile().readLines().single())
        } finally { dir.deleteRecursively() }
    }
}
