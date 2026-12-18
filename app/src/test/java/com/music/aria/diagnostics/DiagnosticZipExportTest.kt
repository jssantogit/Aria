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

    @Test fun capturedAmsProjectionKeepsOnlyAggregateFieldsInJsonl() {
        val dir = Files.createTempDirectory("aria-rating-zip").toFile()
        try {
            val store = DiagnosticFileStore(dir, 8192, 16)
            val event = DiagnosticEvent(
                epochMillis = 1_700_000_000_000, monotonicNanos = 100, sessionId = "s1",
                level = DiagnosticLevel.INFO, category = DiagnosticCategory.CATALOG,
                name = "ams_prepared_rating_projection_v1", message = null, threadName = "test",
                durationNanos = null, metadata = DiagnosticSanitizer.metadata(mapOf(
                    "surface" to "detail", "state" to "projection_complete", "projectionRef" to "run_8899aabbccdd",
                    "preparedMatched" to "2", "missingAlbum" to "1", "noPreparedTriplet" to "4",
                    "trackPositionConflict" to "not_a_number", "discPositionConflict" to "-7",
                    "recordingId" to "apple_music_web:br:song:123", "score" to "4.5",
                )), error = null, sequence = 1,
            )
            val line = DiagnosticFormatter.format(event)
            store.appendCapture(line)
            val file = store.createZipExport(emptyList(), listOf(line), "ratings.zip",
                DiagnosticReportV2Input(listOf(event), true, 0, 0))
            ZipFile(file).use { zip ->
                val json = zip.getInputStream(zip.getEntry("events.jsonl")).bufferedReader().use { it.readText() }
                assertEquals(1, json.lineSequence().count { it.isNotBlank() })
                assertTrue(json.contains("\"origin\":\"capture\""))
                assertTrue(json.contains("\"projectionRef\":\"run_8899aabbccdd\""))
                assertTrue(json.contains("\"state\":\"projection_complete\""))
                assertTrue(json.contains("\"preparedMatched\":\"2\""))
                assertTrue(json.contains("\"missingAlbum\":\"1\""))
                assertTrue(json.contains("\"noPreparedTriplet\":\"4\""))
                assertFalse(json.contains("trackPositionConflict"))
                assertFalse(json.contains("discPositionConflict"))
                assertFalse(json.contains("apple_music_web:br:song:123"))
                assertFalse(json.contains("\"score\""))
            }
        } finally { dir.deleteRecursively() }
    }
}
