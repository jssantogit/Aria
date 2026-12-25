package com.music.aria

import com.music.aria.ui.ariaIndexV2SupplementRows
import com.music.aria.ui.ariaIndexV2Promoted
import com.music.aria.ui.ariaIndexV2SupplementalMbids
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
        assertEquals(listOf(promoted), ariaIndexV2SupplementRows("v-pop", rows, record).map { it.musicBrainzId })
        assertTrue(ariaIndexV2SupplementRows("djent", rows, record).isEmpty())
        assertTrue(ariaIndexV2SupplementalMbids("v-pop", "pop", record).isEmpty())
        assertEquals(11, ariaIndexV2SupplementalMbids("v-pop", "v-pop", record).size)
        val disabled = record.copy(enabled = false)
        assertTrue(ariaIndexV2SupplementRows("v-pop", rows, disabled).isEmpty())
    }

    @Test fun proofAndSourceMustAgreeWithApprovedRecord() {
        val raw = recordFile().readText()
        for (invalid in listOf(
            raw.replaceFirst("\"proof\": \"isrc\"", "\"proof\": \"apple_link\""),
            raw.replaceFirst("51521921283", "1"),
            raw.replaceFirst("\"ams_isrc\": \"QT6E92690475\"", "\"ams_isrc\": \"invalid\""),
        )) {
            assertTrue(runCatching { parseAriaIndexV2Promotion(invalid) }.isFailure)
        }
    }

    @Test fun runtimeAssetMatchesPromotionRecord() {
        assertEquals(recordFile().readText(), assetFile().readText())
        assertEquals(recordFile().readText(), com.music.aria.ui.ARIA_INDEX_V2_PROMOTION_JSON)
    }
}
