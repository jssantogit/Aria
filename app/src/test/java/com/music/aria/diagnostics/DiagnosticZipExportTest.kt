package com.music.aria.diagnostics

import java.nio.file.Files
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test

class DiagnosticZipExportTest {
    @Test fun fullCaptureKeepsTypedCountsAndDeduplicatesRecentSnapshot() {
        val dir = Files.createTempDirectory("aria-zip").toFile()
        try {
            val store = DiagnosticFileStore(dir, 8192, 16)
            val e = DiagnosticEvent(
                epochMillis = 1_700_000_000_000, monotonicNanos = 100, sessionId = "s1",
                level = DiagnosticLevel.INFO, category = DiagnosticCategory.CATALOG,
                name = "catalog_decision_v1", message = "uri=https://private.invalid/token",
                threadName = "test", durationNanos = null,
                metadata = mapOf("catalogProvider" to "ams", "stage" to "fragment",
                    "reason" to "new_fragment", "inputCount" to "12", "outputCount" to "9"),
                error = null, sequence = 1,
            )
            val line = DiagnosticFormatter.format(e)
            store.appendCapture(line)
            store.writeLastCrash("retained crash")
            val file = store.createZipExport(emptyList(), listOf(line), "capture.zip",
                DiagnosticReportV2Input(listOf(e), true, 0, 0))
            ZipFile(file).use { zip ->
                fun read(name: String) = zip.getInputStream(zip.getEntry(name)).bufferedReader().use { it.readText() }
                val json = read("events.jsonl")
                assertEquals(1, json.lineSequence().count { it.isNotBlank() })
                assertTrue(json.contains("\"catalogProvider\":\"ams\""))
                assertTrue(json.contains("\"inputCount\":\"12\""))
                assertFalse(json.contains("private.invalid"))
                assertTrue(read("catalog-summary.txt").contains("input_sum=12 output_sum=9"))
                assertTrue(read("report.txt").contains("retained crash"))
                assertTrue(read("integrity.txt").contains("unparsed_jsonl_lines=0"))
            }
            assertEquals(listOf("capture.zip"), store.exportFiles().map { it.name })
        } finally { dir.deleteRecursively() }
    }
    @Test fun acquisitionFunnelAndConversionStagesSurviveZipExport() {
        val dir=Files.createTempDirectory("aria-acquisition-zip").toFile()
        try {
            val store=DiagnosticFileStore(dir,8192,16)
            val e=DiagnosticEvent(
                epochMillis=1_700_000_000_000,monotonicNanos=200,sessionId="s2",
                level=DiagnosticLevel.INFO,category=DiagnosticCategory.APP,
                name="soulseek_acquisition_v1",message="",threadName="test",
                durationNanos=null,metadata=mapOf(
                    "phase" to "CONVERSION_STAGE","scope" to "3",
                    "stage" to "VERIFIED","format" to "MP3","source" to "FLAC",
                    "bitrate_kbps" to "320","elapsed_ms" to "42","bytes" to "4096",
                    "cover" to "PRESENT","reason" to "NONE"),
                error=null,sequence=2)
            val line=DiagnosticFormatter.format(e)
            store.appendCapture(line)
            val file=store.createZipExport(emptyList(),listOf(line),"acquisition.zip",
                DiagnosticReportV2Input(listOf(e),true,0,0))
            ZipFile(file).use { zip ->
                val trace=zip.getInputStream(zip.getEntry("acquisition-trace.txt"))
                    .bufferedReader().use { it.readText() }
                assertTrue(trace.contains("\"phase\":\"CONVERSION_STAGE\""))
                assertTrue(trace.contains("\"format\":\"MP3\""))
                assertTrue(trace.contains("\"bitrate_kbps\":\"320\""))
                assertTrue(trace.contains("\"cover\":\"PRESENT\""))
                assertFalse(trace.contains("content://"))
            }
        } finally { dir.deleteRecursively() }
    }


}
