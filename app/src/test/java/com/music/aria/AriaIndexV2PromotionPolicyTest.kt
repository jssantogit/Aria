package com.music.aria

import com.music.aria.ui.ariaIndexV2AdmitRows
import com.music.aria.ui.ariaIndexV2Promoted
import com.music.aria.ui.parseAriaIndexV2Promotion
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AriaIndexV2PromotionPolicyTest {
    private fun recordFile(): File {
        val starts = listOf(File("."), File(".."), File("../.."))
        return starts.map { File(it, "docs/aria-index-v2-promotion.json") }.first { it.isFile }
    }

    private fun assetFile(): File {
        val starts = listOf(File("."), File(".."), File("../.."))
        return starts.map { File(it, "app/src/main/assets/aria-index-v2-promotion.json") }
            .firstOrNull { it.isFile }
            ?: starts.map { File(it, "src/main/assets/aria-index-v2-promotion.json") }.first { it.isFile }
    }

    @Test fun onlyElevenVpopAEntriesArePromoted() {
        val record = parseAriaIndexV2Promotion(recordFile().readText())
        assertTrue(record.enabled)
        assertEquals(11, record.promoted.size)
        assertTrue(record.promoted.all { it.route == "v-pop" && it.tier == "A" })
        record.promoted.forEach { entry ->
            assertTrue(ariaIndexV2Promoted("v-pop", "A", entry.mbid, record))
            assertFalse(ariaIndexV2Promoted("v-pop", "B", entry.mbid, record))
            assertFalse(ariaIndexV2Promoted("djent", "A", entry.mbid, record))
        }
        assertFalse(ariaIndexV2Promoted("v-pop", "A", "00000000-0000-4000-8000-000000000001", record))
    }

    @Test fun vpopAdmissionKeepsOnlyPromotedRecordings() {
        val record = parseAriaIndexV2Promotion(recordFile().readText())
        val promoted = record.promoted.first().mbid
        val rows = listOf(
            CanonicalCatalogSearchRow(promoted, CanonicalSearchKind.RECORDING, "Promoted", "Artist"),
            CanonicalCatalogSearchRow("00000000-0000-4000-8000-000000000099", CanonicalSearchKind.RECORDING, "Pending", "Artist"),
        )
        assertEquals(listOf(promoted), ariaIndexV2AdmitRows("v-pop", rows, record).map { it.musicBrainzId })
        assertEquals(rows.map { it.musicBrainzId }, ariaIndexV2AdmitRows("djent", rows, record).map { it.musicBrainzId })
        val disabled = record.copy(enabled = false)
        assertTrue(ariaIndexV2AdmitRows("v-pop", rows, disabled).isEmpty())
    }

    @Test fun runtimeAssetMatchesPromotionRecord() {
        assertEquals(recordFile().readText(), assetFile().readText())
        assertEquals(recordFile().readText(), com.music.aria.ui.ARIA_INDEX_V2_PROMOTION_JSON)
    }
}
