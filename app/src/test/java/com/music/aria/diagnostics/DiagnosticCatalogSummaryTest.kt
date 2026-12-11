package com.music.aria.diagnostics

import org.junit.Assert.*
import org.junit.Test

class DiagnosticCatalogSummaryTest {
    @Test fun separatesGenresAndRetainsTypedSubcounts() {
        val summary = DiagnosticCatalogSummary()
        for ((genre, n) in listOf("indie_pop" to "4", "trap" to "8", "indie_pop" to "2")) {
            summary.observe("catalog_decision_v1", mapOf("catalogProvider" to "ams", "surface" to "GENRE",
                "genreLabel" to genre, "operation" to "acquire", "stage" to "parser", "reason" to "decoded",
                "inputCount" to "10", "outputCount" to n, "count_invalidRows" to "1"))
        }
        val lines = summary.render().lineSequence().filter { it.startsWith("provider=") }.toList()
        assertEquals(2, lines.size)
        val indie = lines.single { "scope=indie_pop" in it }
        assertTrue("input_sum=20 output_sum=6" in indie)
        assertTrue("count_invalidRows_sum=2" in indie)
        assertTrue("scope=trap" in lines.single { "scope=trap" in it })
    }
}
