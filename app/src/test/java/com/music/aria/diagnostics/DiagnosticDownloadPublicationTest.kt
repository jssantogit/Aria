package com.music.aria.diagnostics

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DiagnosticDownloadPublicationTest {
    @Test fun publishesOnlyAfterSuccessfulCopy() {
        val actions = mutableListOf<String>()
        assertEquals("download", publishDiagnosticDownload("download", { actions += "copy" },
            { actions += "publish" }, { actions += "delete" }))
        assertEquals(listOf("copy", "publish"), actions)
    }

    @Test fun failedCopyRollsBackWithoutPublishing() {
        val actions = mutableListOf<String>()
        val failure = IOException("copy failed")
        try {
            publishDiagnosticDownload("download", { actions += "copy"; throw failure },
                { actions += "publish" }, { actions += "delete" })
            fail("expected failure")
        } catch (error: IOException) { assertSame(failure, error) }
        assertEquals(listOf("copy", "delete"), actions)
    }

    @Test fun failedPublishRollsBack() {
        val actions = mutableListOf<String>()
        try {
            publishDiagnosticDownload("download", { actions += "copy" },
                { actions += "publish"; error("publish failed") }, { actions += "delete" })
            fail("expected failure")
        } catch (error: IllegalStateException) { assertEquals("publish failed", error.message) }
        assertEquals(listOf("copy", "publish", "delete"), actions)
    }
}
