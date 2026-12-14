package com.music.aria.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class DiagnosticExtendedRetentionTest {
    @Test fun retainsSixteenSegmentsInOrderAndPreservesCrash() {
        val dir = Files.createTempDirectory("aria-retention").toFile()
        try {
            val store = DiagnosticFileStore(dir, 8L, 16)
            store.writeLastCrash("retained")
            repeat(20) { store.appendCapture("row%03d".format(java.util.Locale.ROOT, it)) }
            assertEquals(16, store.captureFiles().size)
            assertEquals((4..19).map { "row%03d".format(java.util.Locale.ROOT, it) },
                store.captureFiles().flatMap { it.readLines() })
            assertTrue(store.captureFiles().sumOf { it.length() } <= 128L)
            assertEquals("retained", store.lastCrashFile().readText())
            assertEquals(19L, store.captureRotationsSinceOpen)
            assertEquals(4L, store.captureEvictionsSinceOpen)
        } finally { dir.deleteRecursively() }
    }
}
